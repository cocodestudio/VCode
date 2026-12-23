package com.cocode.vcode.ide.core.hover;

import com.cocode.vcode.ide.core.completion.staticdata.JsonSchemaSpec;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.language.api.LanguagePlugin;
import com.cocode.vcode.ide.core.language.json.JsonContextScanner;
import com.cocode.vcode.ide.core.language.json.JsonSchemaManager;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.model.Hover;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.core.snippet.TextMateSnippetParser;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Schema-aware hover documentation provider for JSON/JSONC documents backed by {@link JsonSchemaSpec}.
 * Returns {@code null} for unknown schemas, keys, or values to avoid false-positive docs.
 */
public final class JsonHoverProvider implements LanguagePlugin.HoverProvider {

    private static volatile Map<String, Map<String, SchemaDoc>> sSchemaDocCache;
    private static final Object LOCK = new Object();

    public static final class SchemaDoc {
        public final String key;
        public final String snippet;
        public final String description;

        public SchemaDoc(String key, String snippet, String description) {
            this.key = key;
            this.snippet = snippet;
            this.description = description;
        }

        public String toMarkdown() {
            StringBuilder sb = new StringBuilder();
            sb.append("### `\"").append(key).append("\"`\n\n");
            sb.append(description).append("\n\n");
            if (snippet != null && !snippet.isEmpty()) {
                String cleanSnippet = TextMateSnippetParser.renderPlain(snippet);
                sb.append("**Snippet:**\n```json\n").append(cleanSnippet).append("\n```");
            }
            return sb.toString().trim();
        }
    }

    @Nullable
    @Override
    public Hover provideHover(@NonNull TextSnapshot snapshot,
                              @NonNull LspPosition position,
                              @Nullable CancellationToken token) {
        if (token != null && token.isCancelled()) {
            return null;
        }
        int offset = snapshot.toOffset(position);
        if (offset < 0 || offset > snapshot.length()) {
            return null;
        }

        String text = snapshot.getText();
        int len = text.length();
        if (len == 0) {
            return null;
        }

        // Find enclosing single- or double-quoted literal under the caret.
        int start = offset;
        while (start > 0 && text.charAt(start - 1) != '"' && text.charAt(start - 1) != '\'' && text.charAt(start - 1) != '\n') {
            start--;
        }
        if (start <= 0) {
            return null;
        }
        char openQuote = text.charAt(start - 1);
        if (openQuote != '"' && openQuote != '\'') {
            return null;
        }

        int end = offset;
        while (end < len && text.charAt(end) != openQuote && text.charAt(end) != '\n') {
            end++;
        }
        if (end >= len || text.charAt(end) != openQuote) {
            return null;
        }

        String tokenText = text.substring(start, end);
        if (tokenText.isEmpty()) {
            return null;
        }

        JsonSchemaSpec.SchemaDefinition schema = JsonSchemaManager.resolveSchema(snapshot.getUri(), text);
        if (schema == null) {
            return null;
        }

        JsonContextScanner.JsonContext ctx = JsonContextScanner.scan(text, start);
        String md = null;
        if (ctx.type == JsonContextScanner.ContextType.OBJECT_KEY) {
            JsonSchemaSpec.PropertySpec prop = JsonSchemaManager.resolveProperty(schema, ctx.propertyPath, tokenText);
            if (prop != null) {
                md = JsonSchemaSpec.toMarkdown(prop);
            }
        } else if (ctx.type == JsonContextScanner.ContextType.OBJECT_VALUE) {
            JsonSchemaSpec.PropertySpec prop = JsonSchemaManager.resolveProperty(schema, ctx.propertyPath, ctx.activeKey);
            if (prop != null) {
                md = formatEnumValueMarkdown(prop, tokenText);
            }
        } else if (ctx.type == JsonContextScanner.ContextType.ARRAY_ELEMENT) {
            JsonSchemaSpec.PropertySpec arrayProp = JsonSchemaSpec.resolvePath(schema, ctx.propertyPath);
            JsonSchemaSpec.PropertySpec itemProp = arrayProp != null ? arrayProp.items : null;
            if (itemProp != null) {
                md = formatEnumValueMarkdown(itemProp, tokenText);
            }
        }

        if (md != null) {
            LspRange range = snapshot.toRange(start - 1, end + 1);
            return new Hover(range, md);
        }
        return null;
    }

    @Nullable
    private static String formatEnumValueMarkdown(@NonNull JsonSchemaSpec.PropertySpec prop, @NonNull String value) {
        String exactDesc = prop.enumDescriptions.get(value);
        if (exactDesc != null && !exactDesc.isEmpty()) {
            return "### `" + value + "`\n\n" + exactDesc + "\n\n*Allowed value for `" + prop.name + "`*";
        }
        for (Map.Entry<String, String> entry : prop.enumDescriptions.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(value) && !entry.getValue().isEmpty()) {
                return "### `" + entry.getKey() + "`\n\n" + entry.getValue() + "\n\n*Allowed value for `" + prop.name + "`*";
            }
        }
        for (String allowed : prop.enumValues) {
            if (allowed.equalsIgnoreCase(value)) {
                return "### `" + allowed + "`\n\nAllowed value for `" + prop.name + "`.";
            }
        }
        return null;
    }

    @NonNull
    public static Map<String, Map<String, SchemaDoc>> getSchemaDocs() {
        if (sSchemaDocCache == null) {
            JsonSchemaSpec spec = StaticCompletionLoader.getJsonSchemaSpec();
            synchronized (LOCK) {
                if (sSchemaDocCache == null) {
                    Map<String, Map<String, SchemaDoc>> rootMap = new HashMap<>();
                    for (JsonSchemaSpec.SchemaDefinition schema : spec.schemas.values()) {
                        rootMap.put(schema.id, buildSchemaDocMap(schema.properties));
                        if ("tsconfig.json".equals(schema.id)) {
                            JsonSchemaSpec.PropertySpec compilerOpts = schema.getProperty("compilerOptions");
                            if (compilerOpts != null && !compilerOpts.properties.isEmpty()) {
                                rootMap.put("tsconfig_compilerOptions", buildSchemaDocMap(compilerOpts.properties));
                            }
                        }
                    }
                    sSchemaDocCache = Collections.unmodifiableMap(rootMap);
                }
            }
        }
        return sSchemaDocCache;
    }

    private static Map<String, SchemaDoc> buildSchemaDocMap(Map<String, JsonSchemaSpec.PropertySpec> props) {
        Map<String, SchemaDoc> docMap = new HashMap<>(props.size());
        for (JsonSchemaSpec.PropertySpec prop : props.values()) {
            String snippet = prop.insertText != null ? prop.insertText : "";
            docMap.put(prop.name, new SchemaDoc(prop.name, snippet, prop.description));
        }
        return Collections.unmodifiableMap(docMap);
    }
}
