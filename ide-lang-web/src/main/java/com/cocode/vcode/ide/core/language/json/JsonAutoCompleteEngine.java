package com.cocode.vcode.ide.core.language.json;

import com.cocode.vcode.ide.core.autocomplete.AutoCompleteEngine;
import com.cocode.vcode.ide.core.autocomplete.PathAutoCompleteEngine;
import com.cocode.vcode.ide.core.completion.staticdata.JsonSchemaSpec;
import com.cocode.vcode.ide.core.completion.staticdata.JsonStaticCompletionDispatcher;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.language.api.CompletionRanker;
import com.cocode.vcode.ide.core.language.treesitter.CstContextResolver;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.InsertTextFormat;
import com.cocode.vcode.ide.core.lsp.presentation.CompletionPresentationNormalizer;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Context-aware JSON/JSONC autocomplete engine backed by {@link JsonSchemaSpec}.
 */
public class JsonAutoCompleteEngine extends AutoCompleteEngine {

    private static final int SCHEMA_KEY_BOOST = 100;
    private static final int SCHEMA_VALUE_BOOST = 120;
    private static final int DEPRECATED_PENALTY = -1000;
    // Allow full JSON schema objects (e.g. 40 tsconfig compilerOptions, 38 package.json keys) without truncation.
    private static final int MAX_KEY_SUGGESTIONS = 64;

    private static final List<CompletionItem> VALUE_ITEMS;

    static {
        VALUE_ITEMS = new ArrayList<>(7);
        VALUE_ITEMS.add(CompletionPresentationNormalizer.applyOrigin(
                new CompletionItem("\"\"", "\"$0\"", "", CompletionItem.Type.SNIPPET, 0), null, "string"));
        VALUE_ITEMS.add(CompletionPresentationNormalizer.applyOrigin(
                new CompletionItem("0", "0", "", CompletionItem.Type.VALUE, 0), null, "number"));
        VALUE_ITEMS.add(CompletionPresentationNormalizer.applyKind(
                new CompletionItem("true", "true", "", CompletionItem.Type.VALUE, 0), "json.boolean"));
        VALUE_ITEMS.add(CompletionPresentationNormalizer.applyKind(
                new CompletionItem("false", "false", "", CompletionItem.Type.VALUE, 0), "json.boolean"));
        VALUE_ITEMS.add(CompletionPresentationNormalizer.applyOrigin(
                new CompletionItem("null", "null", "", CompletionItem.Type.VALUE, 0), null, "null"));
        VALUE_ITEMS.add(CompletionPresentationNormalizer.applyOrigin(
                new CompletionItem("{}", "{\n  $0\n}", "", CompletionItem.Type.SNIPPET, 0), null, "object"));
        VALUE_ITEMS.add(CompletionPresentationNormalizer.applyOrigin(
                new CompletionItem("[]", "[\n  $0\n]", "", CompletionItem.Type.SNIPPET, 0), null, "array"));
    }

    private final List<CompletionItem> snippetItems = new ArrayList<>();
    private final List<CompletionItem> cachedDocKeys = new ArrayList<>();
    private int lastTextHash = 0;
    private PathAutoCompleteEngine pathEngine;

    public JsonAutoCompleteEngine() {
        super();
        loadSnippets();
    }

    /** Kept for caller compatibility while the JSON engine is pure Java. */
    public JsonAutoCompleteEngine(Object ignoredContext) {
        this();
    }

    @Override
    protected String getLanguageId() {
        return "json";
    }

    @Override
    public String getTriggerCharacters() {
        return "\"':{[/\\.";
    }

    @Override
    public void setCurrentFile(File file) {
        super.setCurrentFile(file);
        if (pathEngine != null) {
            pathEngine.setCurrentFile(file);
        }
    }

    private String getCurrentFilePath() {
        return currentFile != null ? currentFile.getPath() : null;
    }

    private String getCurrentFileName() {
        String path = getCurrentFilePath();
        if (path == null) {
            return null;
        }
        int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return slash >= 0 ? path.substring(slash + 1) : path;
    }

    private void loadSnippets() {
        snippetItems.addAll(StaticCompletionLoader.getJsonSnippetCompletionItems());
    }

    private void ensureDocKeysIndexed(String text) {
        int hash = text.hashCode();
        if (hash == lastTextHash) {
            return;
        }
        lastTextHash = hash;
        cachedDocKeys.clear();

        Set<String> seen = new HashSet<>();
        JsonTokenStream stream = JsonLexer.tokenize(text);
        JsonSyntaxTree tree = JsonParser.parse(stream, text);
        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == JsonSyntaxTree.N_KEY) {
                String cleanKey = JsonSchemaManager.cleanKey(tree.nodeName[i]);
                if (!cleanKey.isEmpty() && seen.add(cleanKey)) {
                    CompletionItem item = new CompletionItem(
                            "\"" + cleanKey + "\"",
                            "\"" + cleanKey + "\": $0",
                            "Document key",
                            CompletionItem.Type.SNIPPET, 0);
                    item.setSnippet(true);
                    item.setInsertTextFormat(InsertTextFormat.SNIPPET);
                    cachedDocKeys.add(item);
                }
            }
        }
    }

    @Override
    public List<CompletionItem> getSuggestions(String fullText, int cursorPos) {
        if (fullText == null || cursorPos < 0 || cursorPos > fullText.length()) {
            return new ArrayList<>();
        }

        JsonContextScanner.JsonContext ctx;
        try (CstLease lease = acquireActiveCstLease(fullText, "json")) {
            ctx = CstContextResolver.resolveJsonContextFromLease(lease, fullText, cursorPos);
        }
        if (ctx.type == JsonContextScanner.ContextType.COMMENT || ctx.type == JsonContextScanner.ContextType.NONE) {
            return new ArrayList<>();
        }

        String filePath = getCurrentFilePath();
        String fileName = getCurrentFileName();
        if (ctx.type == JsonContextScanner.ContextType.FILE_EMPTY) {
            return JsonStaticCompletionDispatcher.buildCompletions(
                    JsonStaticCompletionDispatcher.Position.FILE_EMPTY, fileName);
        }

        ensureDocKeysIndexed(fullText);

        String query = ctx.word;
        int replaceLen = ctx.replaceLength;
        boolean hasTrailingQuote = ctx.inQuotes && cursorPos < fullText.length() && fullText.charAt(cursorPos) == '"';

        if (query.isEmpty() && !ctx.inQuotes) {
            String trimmed = getLineBeforeCursor(fullText, cursorPos).trim();
            if (trimmed.endsWith("{") || trimmed.endsWith("}")) {
                return new ArrayList<>();
            }
            if (cursorPos > 0 && fullText.charAt(cursorPos - 1) == '(') {
                return new ArrayList<>();
            }
        }

        JsonSchemaSpec.SchemaDefinition schema = JsonSchemaManager.resolveSchema(filePath, fullText);

        // 1. Value position completions
        if (ctx.type == JsonContextScanner.ContextType.OBJECT_VALUE) {
            List<CompletionItem> candidates = new ArrayList<>();
            JsonSchemaSpec.PropertySpec prop = JsonSchemaManager.resolveProperty(schema, ctx.propertyPath, ctx.activeKey);
            if (prop != null) {
                addPropertyValueCandidates(prop, ctx, hasTrailingQuote, candidates);
            }
            appendGenericValueItems(candidates);

            List<CompletionItem> filtered = fuzzyFilter(candidates, query);
            for (CompletionItem ci : filtered) {
                if (ci.getReplaceLength() < 0) {
                    ci.setReplaceLength(replaceLen);
                }
            }

            boolean isPathKey = prop != null && prop.isPath;
            if (isPathKey || query.startsWith(".") || query.startsWith("/") || query.contains("/")) {
                List<CompletionItem> fileCompletions = buildFileCompletions(query);
                if (fileCompletions != null && !fileCompletions.isEmpty()) {
                    filtered.addAll(fileCompletions);
                }
            }
            return filtered;
        }

        // 2. Array element position completions
        if (ctx.type == JsonContextScanner.ContextType.ARRAY_ELEMENT) {
            List<CompletionItem> candidates = new ArrayList<>();
            JsonSchemaSpec.PropertySpec arrayProp = schema != null
                    ? JsonSchemaSpec.resolvePath(schema, ctx.propertyPath)
                    : null;
            JsonSchemaSpec.PropertySpec itemProp = arrayProp != null ? arrayProp.items : null;
            if (itemProp != null) {
                addPropertyValueCandidates(itemProp, ctx, hasTrailingQuote, candidates);
            }
            appendGenericValueItems(candidates);

            List<CompletionItem> filtered = fuzzyFilter(candidates, query);
            for (CompletionItem ci : filtered) {
                if (ci.getReplaceLength() < 0) {
                    ci.setReplaceLength(replaceLen);
                }
            }

            boolean isPathKey = (arrayProp != null && arrayProp.isPath) || (itemProp != null && itemProp.isPath);
            if (isPathKey || query.startsWith(".") || query.startsWith("/") || query.contains("/")) {
                List<CompletionItem> fileCompletions = buildFileCompletions(query);
                if (fileCompletions != null && !fileCompletions.isEmpty()) {
                    filtered.addAll(fileCompletions);
                }
            }
            return filtered;
        }

        // 3. Key position completions (OBJECT_KEY)
        List<CompletionItem> keyCandidates = new ArrayList<>();
        if (schema != null) {
            Map<String, JsonSchemaSpec.PropertySpec> props =
                    JsonSchemaManager.resolveContainerProperties(schema, ctx.propertyPath);
            for (JsonSchemaSpec.PropertySpec prop : props.values()) {
                if (!ctx.existingKeys.contains(prop.name)) {
                    keyCandidates.add(buildKeyCompletionItem(prop));
                }
            }
        }

        for (CompletionItem dk : cachedDocKeys) {
            String clean = JsonSchemaManager.cleanKey(dk.getLabel());
            if (!ctx.existingKeys.contains(clean)) {
                keyCandidates.add(new CompletionItem(dk));
            }
        }

        if (keyCandidates.isEmpty()) {
            for (CompletionItem si : snippetItems) {
                String clean = JsonSchemaManager.cleanKey(si.getLabel());
                if (!ctx.existingKeys.contains(clean)) {
                    keyCandidates.add(new CompletionItem(si));
                }
            }
        }

        List<CompletionItem> filteredKeys = CompletionRanker.filterAndRank(keyCandidates, query, MAX_KEY_SUGGESTIONS);
        boolean colonFollows = (hasTrailingQuote && hasColonAfterQuote(fullText, cursorPos + 1))
                || (!ctx.inQuotes && hasColonAfterQuote(fullText, cursorPos));
        if (colonFollows) {
            // Avoid duplicating `: value` when renaming an existing key that already has a colon.
            List<CompletionItem> renamedKeys = new ArrayList<>(filteredKeys.size());
            for (CompletionItem ci : filteredKeys) {
                String cleanKey = JsonSchemaManager.cleanKey(ci.getLabel());
                String replacement = ctx.inQuotes ? cleanKey : ("\"" + cleanKey + "\"");
                CompletionItem copy = ci.toBuilder()
                        .setInsertText(replacement)
                        .setInsertTextFormat(InsertTextFormat.PLAIN_TEXT)
                        .setSnippet(false)
                        .setType(CompletionItem.Type.JSON_KEY)
                        .setReplaceLength(query.length())
                        .setReplaceAfterLength(0)
                        .build();
                renamedKeys.add(copy);
            }
            return renamedKeys;
        }
        int keyReplaceLen = (ctx.inQuotes ? 1 : 0) + query.length();
        // Consume an auto-closed trailing quote when inserting a full `"key": value` pair.
        int keyReplaceAfter = hasTrailingQuote ? 1 : 0;
        for (CompletionItem ci : filteredKeys) {
            ci.setReplaceLength(keyReplaceLen);
            ci.setReplaceAfterLength(keyReplaceAfter);
        }
        return filteredKeys;
    }

    private void addPropertyValueCandidates(JsonSchemaSpec.PropertySpec prop,
                                            JsonContextScanner.JsonContext ctx,
                                            boolean hasTrailingQuote,
                                            List<CompletionItem> out) {
        Set<String> emitted = new HashSet<>();
        if (!prop.enumValues.isEmpty()) {
            for (String ev : prop.enumValues) {
                String insert = ctx.inQuotes ? ev : ("\"" + ev + "\"");
                CompletionItem ci = new CompletionItem(ev, insert, "", CompletionItem.Type.VALUE, 0);
                CompletionPresentationNormalizer.applyKind(ci, "json.enum");
                String enumDoc = prop.enumDescriptions.get(ev);
                if (enumDoc != null && !enumDoc.isEmpty()) {
                    ci.setDocumentation("### `" + ev + "`\n\n" + enumDoc + "\n\n*Allowed value for `" + prop.name + "`*");
                } else {
                    ci.setDocumentation("### `" + ev + "`\n\nAllowed value for `" + prop.name + "`.");
                }
                ci.setProximityBoost(SCHEMA_VALUE_BOOST);
                ci.setReplaceLength(ctx.word.length());
                out.add(ci);
                emitted.add(ev.toLowerCase(Locale.ROOT));
            }
        }

        String lowerType = prop.type.toLowerCase(Locale.ROOT);
        if (lowerType.contains("boolean")) {
            int rLen = (ctx.inQuotes ? 1 : 0) + ctx.word.length();
            int rAfter = hasTrailingQuote ? 1 : 0;
            for (String boolVal : new String[]{"true", "false"}) {
                CompletionItem bi = new CompletionItem(boolVal, boolVal, "", CompletionItem.Type.VALUE, 0);
                CompletionPresentationNormalizer.applyKind(bi, "json.boolean");
                bi.setProximityBoost(SCHEMA_VALUE_BOOST);
                bi.setReplaceLength(rLen);
                bi.setReplaceAfterLength(rAfter);
                out.add(bi);
                emitted.add(boolVal);
            }
        }

        if (prop.defaultValue != null && !prop.defaultValue.isEmpty()
                && !emitted.contains(prop.defaultValue.toLowerCase(Locale.ROOT))) {
            boolean isStringLike = lowerType.contains("string");
            String insert = (isStringLike && !ctx.inQuotes)
                    ? ("\"" + prop.defaultValue + "\"")
                    : prop.defaultValue;
            CompletionItem di = new CompletionItem(prop.defaultValue, insert, "", CompletionItem.Type.VALUE, 0);
            CompletionPresentationNormalizer.applyOrigin(di, null, "default");
            di.setDocumentation("Default value for `" + prop.name + "`.");
            di.setProximityBoost(SCHEMA_VALUE_BOOST - 10);
            di.setReplaceLength(isStringLike ? ctx.word.length() : (ctx.inQuotes ? 1 : 0) + ctx.word.length());
            if (!isStringLike && hasTrailingQuote) {
                di.setReplaceAfterLength(1);
            }
            out.add(di);
        }
    }

    private static void appendGenericValueItems(List<CompletionItem> candidates) {
        for (CompletionItem vi : VALUE_ITEMS) {
            CompletionItem copy = new CompletionItem(vi);
            if (copy.getInsertText().contains("$")) {
                copy.setSnippet(true);
                copy.setInsertTextFormat(InsertTextFormat.SNIPPET);
            }
            candidates.add(copy);
        }
    }

    private static CompletionItem buildKeyCompletionItem(JsonSchemaSpec.PropertySpec prop) {
        String insert = buildPropertyInsertText(prop);
        CompletionItem.Type type = insert.contains("$")
                ? CompletionItem.Type.SNIPPET
                : CompletionItem.Type.JSON_KEY;
        CompletionItem ci = new CompletionItem(prop.name, insert, "", type, 0);
        if (type == CompletionItem.Type.SNIPPET) {
            ci.setSnippet(true);
            ci.setInsertTextFormat(InsertTextFormat.SNIPPET);
        }
        String desc = !prop.type.isEmpty()
                ? prop.type
                : CompletionPresentationNormalizer.formatKindLabel("json.key");
        CompletionPresentationNormalizer.applyOrigin(ci, null, desc);
        ci.setDocumentation(JsonSchemaSpec.toMarkdown(prop));
        ci.setProximityBoost(prop.deprecated ? DEPRECATED_PENALTY : SCHEMA_KEY_BOOST);
        return ci;
    }

    private static String buildPropertyInsertText(JsonSchemaSpec.PropertySpec prop) {
        if (prop.insertText != null && !prop.insertText.isEmpty()) {
            return prop.insertText;
        }
        if ("object".equals(prop.type)) {
            return "\"" + prop.name + "\": {\n  $0\n}";
        }
        if ("array".equals(prop.type)) {
            return "\"" + prop.name + "\": [$0]";
        }
        if ("boolean".equals(prop.type)) {
            String def = prop.defaultValue != null ? prop.defaultValue : "true";
            return "\"" + prop.name + "\": ${1:" + def + "}";
        }
        if ("integer".equals(prop.type) || "number".equals(prop.type)) {
            String def = prop.defaultValue != null ? prop.defaultValue : "0";
            return "\"" + prop.name + "\": ${1:" + def + "}";
        }
        if (prop.defaultValue != null && !prop.defaultValue.isEmpty()) {
            return "\"" + prop.name + "\": \"${1:" + prop.defaultValue + "}\"";
        }
        return "\"" + prop.name + "\": \"$0\"";
    }

    private static boolean hasColonAfterQuote(String text, int startIdx) {
        int len = text.length();
        int i = startIdx;
        while (i < len) {
            char c = text.charAt(i);
            if (c == ' ' || c == '\t') {
                i++;
                continue;
            }
            return c == ':';
        }
        return false;
    }

    public List<CompletionItem> buildFileCompletions(String typedPath) {
        if (pathEngine == null) {
            pathEngine = new PathAutoCompleteEngine();
        }
        pathEngine.setCurrentFile(currentFile);
        return pathEngine.getSuggestionsForPath(typedPath, null);
    }
}
