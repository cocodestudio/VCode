package com.cocode.vcode.ide.core.hover;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.completion.staticdata.StaticAssetReader;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.language.api.LanguagePlugin;
import com.cocode.vcode.ide.core.language.json.JsonDocumentationProvider;
import com.cocode.vcode.ide.core.snippet.TextMateSnippetParser;
import com.cocode.vcode.ide.core.language.json.JsonSchemaManager;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.model.Hover;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Rich documentation hover provider for JSON configuration files (package.json, tsconfig.json).
 * Reads schema descriptions, parameter types, and code snippets from schema catalogs.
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
        if (token != null && token.isCancelled()) return null;
        int offset = snapshot.toOffset(position);
        if (offset < 0 || offset > snapshot.length()) return null;

        String text = snapshot.getText();
        int len = text.length();
        if (len == 0) return null;

        // Find string literal under caret
        int start = offset;
        while (start > 0 && text.charAt(start - 1) != '"' && text.charAt(start - 1) != '\n') {
            start--;
        }
        if (start <= 0 || text.charAt(start - 1) != '"') return null;

        int end = offset;
        while (end < len && text.charAt(end) != '"' && text.charAt(end) != '\n') {
            end++;
        }
        if (end >= len || text.charAt(end) != '"') return null;

        String key = text.substring(start, end);
        if (key.isEmpty()) return null;

        String uri = snapshot.getUri();
        String fileName = uri.contains("/") ? uri.substring(uri.lastIndexOf('/') + 1) : uri;
        if (fileName.contains("\\")) {
            fileName = fileName.substring(fileName.lastIndexOf('\\') + 1);
        }
        String lowerFile = fileName.toLowerCase(Locale.ROOT);

        // 1. Check loaded json_schemas.json catalog
        Map<String, Map<String, SchemaDoc>> schemas = getSchemaDocs();
        String md = null;

        if (lowerFile.endsWith("package.json")) {
            Map<String, SchemaDoc> pkgSchema = schemas.get("package.json");
            if (pkgSchema != null && pkgSchema.containsKey(key)) {
                md = pkgSchema.get(key).toMarkdown();
            }
        } else if (lowerFile.endsWith("tsconfig.json") || lowerFile.endsWith("jsconfig.json")) {
            Map<String, SchemaDoc> tsSchema = schemas.get("tsconfig.json");
            if (tsSchema != null && tsSchema.containsKey(key)) {
                md = tsSchema.get(key).toMarkdown();
            }
            if (md == null) {
                Map<String, SchemaDoc> optSchema = schemas.get("tsconfig_compilerOptions");
                if (optSchema != null && optSchema.containsKey(key)) {
                    md = optSchema.get(key).toMarkdown();
                }
            }
        }

        // 2. Fallback to JsonDocumentationProvider
        if (md == null) {
            md = JsonDocumentationProvider.getPropertyDoc(fileName, key);
        }

        // 3. Fallback to JsonSchemaManager
        if (md == null) {
            File docFile = new File(uri);
            md = JsonSchemaManager.getHoverDocumentation(docFile, uri, key, null);
        }

        if (md != null) {
            LspRange range = snapshot.toRange(start - 1, end + 1);
            return new Hover(range, md);
        }

        return null;
    }

    @NonNull
    public static Map<String, Map<String, SchemaDoc>> getSchemaDocs() {
        if (sSchemaDocCache == null) {
            synchronized (LOCK) {
                if (sSchemaDocCache == null) {
                    Map<String, Map<String, SchemaDoc>> rootMap = new HashMap<>();
                    String jsonStr = StaticAssetReader.readAsset(StaticCompletionLoader.JSON_SCHEMAS_ASSET);
                    if (jsonStr != null && !jsonStr.trim().isEmpty()) {
                        try {
                            JSONObject root = new JSONObject(jsonStr);
                            java.util.Iterator<String> keys = root.keys();
                            while (keys.hasNext()) {
                                String schemaName = keys.next();
                                JSONArray arr = root.getJSONArray(schemaName);
                                Map<String, SchemaDoc> docMap = new HashMap<>(arr.length());
                                for (int i = 0; i < arr.length(); i++) {
                                    JSONArray entry = arr.getJSONArray(i);
                                    String k = entry.getString(0);
                                    String insertSnippet = entry.getString(1);
                                    String detail = entry.getString(2);
                                    docMap.put(k, new SchemaDoc(k, insertSnippet, detail));
                                }
                                rootMap.put(schemaName, Collections.unmodifiableMap(docMap));
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                    sSchemaDocCache = Collections.unmodifiableMap(rootMap);
                }
            }
        }
        return sSchemaDocCache;
    }
}
