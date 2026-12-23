package com.cocode.vcode.ide.core.language.json;

import com.cocode.vcode.ide.core.completion.staticdata.JsonSchemaSpec;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.diagnostic.ProblemCode;
import com.cocode.vcode.ide.core.diagnostic.util.LinterUtils;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Single schema resolver and validator backed by {@link StaticCompletionLoader#getJsonSchemaSpec()}.
 * All property definitions, defaults, enums, and documentation originate from {@code data/json_schemas.json}.
 */
public final class JsonSchemaManager {

    private static final String VCODE_SETTINGS_HINT = "vcodeSettings";
    private static final Set<String> VCODE_SETTINGS_SECTIONS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList("editor", "appearance", "git", "general", "formatter")));

    /** Compatibility view for callers expecting {@code SchemaProperty} records. */
    public static final class SchemaProperty {
        public final String name;
        public final String type;
        public final String description;
        public final String defaultValue;
        public final boolean required;
        public final List<String> enumValues;
        public final boolean isPath;
        public final boolean deprecated;

        public SchemaProperty(@NonNull JsonSchemaSpec.PropertySpec spec) {
            this.name = spec.name;
            this.type = spec.type;
            this.description = spec.description;
            this.defaultValue = spec.defaultValue;
            this.required = spec.required;
            this.enumValues = spec.enumValues.isEmpty() ? null : spec.enumValues;
            this.isPath = spec.isPath;
            this.deprecated = spec.deprecated;
        }

        public String toMarkdown() {
            return JsonSchemaSpec.toMarkdown(new JsonSchemaSpec.PropertySpec(
                    name, type, description, defaultValue, required, isPath, deprecated,
                    null, enumValues, null, null, null));
        }
    }

    private JsonSchemaManager() {
    }

    @NonNull
    public static JsonSchemaSpec getSpec() {
        return StaticCompletionLoader.getJsonSchemaSpec();
    }

    /**
     * Resolves the active schema for a JSON document by top-level {@code $schema} URL first,
     * then by filename/glob pattern. Applies path and content guards for VCode {@code settings.json}
     * and returns {@code null} for unknown files rather than falling back to another schema.
     */
    @Nullable
    public static JsonSchemaSpec.SchemaDefinition resolveSchema(@Nullable String fileNameOrPath,
                                                                @Nullable String content) {
        JsonSchemaSpec spec = getSpec();
        if (spec.isEmpty()) {
            return null;
        }

        String schemaUrl = extractTopLevelSchemaUrl(content);
        if (schemaUrl != null) {
            JsonSchemaSpec.SchemaDefinition byUrl = spec.findSchemaByUrl(schemaUrl);
            if (byUrl != null) {
                return byUrl;
            }
        }

        JsonSchemaSpec.SchemaDefinition byFile = spec.findSchemaForFile(fileNameOrPath);
        if (byFile == null) {
            return null;
        }
        if (VCODE_SETTINGS_HINT.equals(byFile.matchHint)) {
            return matchesVCodeSettings(fileNameOrPath, content) ? byFile : null;
        }
        return byFile;
    }

    /** Returns the property map for an object container at {@code containerPath} (empty = root). */
    @NonNull
    public static Map<String, JsonSchemaSpec.PropertySpec> resolveContainerProperties(
            @Nullable JsonSchemaSpec.SchemaDefinition schema,
            @Nullable List<String> containerPath) {
        if (schema == null) {
            return Collections.emptyMap();
        }
        if (containerPath == null || containerPath.isEmpty()) {
            return schema.properties;
        }
        JsonSchemaSpec.PropertySpec container = JsonSchemaSpec.resolvePath(schema, containerPath);
        if (container == null) {
            return Collections.emptyMap();
        }
        if (!container.properties.isEmpty()) {
            return container.properties;
        }
        if (container.items != null && !container.items.properties.isEmpty()) {
            return container.items.properties;
        }
        return Collections.emptyMap();
    }

    /** Resolves a property key inside {@code containerPath}. */
    @Nullable
    public static JsonSchemaSpec.PropertySpec resolveProperty(
            @Nullable JsonSchemaSpec.SchemaDefinition schema,
            @Nullable List<String> containerPath,
            @Nullable String key) {
        if (schema == null || key == null || key.isEmpty()) {
            return null;
        }
        Map<String, JsonSchemaSpec.PropertySpec> container = resolveContainerProperties(schema, containerPath);
        return container.get(cleanKey(key));
    }

    @NonNull
    public static Map<String, SchemaProperty> getPackageProperties() {
        JsonSchemaSpec.SchemaDefinition schema = getSpec().getSchema("package.json");
        return schema != null ? wrapProperties(schema.properties) : Collections.emptyMap();
    }

    @NonNull
    public static Map<String, SchemaProperty> getTsConfigRootProperties() {
        JsonSchemaSpec.SchemaDefinition schema = getSpec().getSchema("tsconfig.json");
        return schema != null ? wrapProperties(schema.properties) : Collections.emptyMap();
    }

    @NonNull
    public static Map<String, SchemaProperty> getTsConfigCompilerOptions() {
        JsonSchemaSpec.SchemaDefinition schema = getSpec().getSchema("tsconfig.json");
        JsonSchemaSpec.PropertySpec opts = schema != null ? schema.getProperty("compilerOptions") : null;
        return opts != null ? wrapProperties(opts.properties) : Collections.emptyMap();
    }

    private static Map<String, SchemaProperty> wrapProperties(Map<String, JsonSchemaSpec.PropertySpec> source) {
        Map<String, SchemaProperty> out = new LinkedHashMap<>(source.size());
        for (Map.Entry<String, JsonSchemaSpec.PropertySpec> entry : source.entrySet()) {
            out.put(entry.getKey(), new SchemaProperty(entry.getValue()));
        }
        return Collections.unmodifiableMap(out);
    }

    public static boolean isPackageJson(@Nullable File file, @Nullable String uri) {
        String target = file != null ? file.getPath() : uri;
        JsonSchemaSpec.SchemaDefinition schema = getSpec().findSchemaForFile(target);
        return schema != null && "package.json".equals(schema.id);
    }

    public static boolean isTsConfig(@Nullable File file, @Nullable String uri) {
        String target = file != null ? file.getPath() : uri;
        JsonSchemaSpec.SchemaDefinition schema = getSpec().findSchemaForFile(target);
        return schema != null && ("tsconfig.json".equals(schema.id) || "jsconfig.json".equals(schema.id));
    }

    public static boolean isJsoncFile(@Nullable File file, @Nullable String uri, @Nullable String content) {
        String target = file != null ? file.getPath() : uri;
        JsonSchemaSpec.SchemaDefinition schema = resolveSchema(target, content);
        return schema != null && schema.jsonc;
    }

    /**
     * Validates known JSON manifests against their resolved {@link JsonSchemaSpec} rules.
     * Reports missing required properties, type mismatches, and invalid enum values.
     */
    @NonNull
    public static List<Problem> validate(@Nullable File file,
                                         @Nullable String uri,
                                         @Nullable String text,
                                         @Nullable JsonSyntaxTree tree) {
        if (tree == null || text == null || text.trim().isEmpty()) {
            return Collections.emptyList();
        }

        String target = file != null ? file.getPath() : uri;
        JsonSchemaSpec.SchemaDefinition schema = resolveSchema(target, text);
        if (schema == null) {
            return Collections.emptyList();
        }

        int rootObject = -1;
        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == JsonSyntaxTree.N_OBJECT && tree.nodeParent[i] == 0) {
                rootObject = i;
                break;
            }
        }
        if (rootObject <= 0) {
            return Collections.emptyList();
        }

        List<Problem> problems = new ArrayList<>();
        validateObject(file, text, tree, rootObject, schema.properties, schema.id, true, problems);
        return problems;
    }

    private static void validateObject(@Nullable File file,
                                       @NonNull String text,
                                       @NonNull JsonSyntaxTree tree,
                                       int objectNode,
                                       @NonNull Map<String, JsonSchemaSpec.PropertySpec> expectedProps,
                                       @NonNull String schemaId,
                                       boolean isRoot,
                                       @NonNull List<Problem> problems) {
        Set<String> declaredKeys = new HashSet<>();
        int child = tree.nodeChild[objectNode];
        int loopGuard = 0;

        while (child > 0 && child < tree.nodeCount && ++loopGuard <= tree.nodeCount) {
            if (tree.nodeType[child] == JsonSyntaxTree.N_KEY) {
                String key = cleanKey(tree.nodeName[child]);
                declaredKeys.add(key);

                JsonSchemaSpec.PropertySpec prop = expectedProps.get(key);
                if (prop != null) {
                    validatePropertyValue(file, text, tree, child, prop, schemaId, problems);
                }
            }
            child = tree.nodeSibling[child];
        }

        if (isRoot) {
            for (JsonSchemaSpec.PropertySpec prop : expectedProps.values()) {
                if (prop.required && !declaredKeys.contains(prop.name)) {
                    int line = LinterUtils.getLine(text, tree.nodeStart[objectNode]);
                    int col = LinterUtils.getColumn(text, tree.nodeStart[objectNode]);
                    problems.add(new Problem(file, line, col, 1,
                            "Missing required property '" + prop.name + "' in " + schemaId,
                            Problem.Severity.WARNING, ProblemCode.JSON_SCHEMA_VALIDATION));
                }
            }
        }
    }

    private static void validatePropertyValue(@Nullable File file,
                                              @NonNull String text,
                                              @NonNull JsonSyntaxTree tree,
                                              int keyNode,
                                              @NonNull JsonSchemaSpec.PropertySpec prop,
                                              @NonNull String schemaId,
                                              @NonNull List<Problem> problems) {
        int valNode = tree.nodeChild[keyNode];
        if (valNode <= 0 || valNode >= tree.nodeCount) {
            return;
        }

        byte valType = tree.nodeType[valNode];
        int start = tree.nodeStart[valNode];
        int end = tree.nodeEnd[valNode];
        int len = Math.max(1, end - start);
        int line = LinterUtils.getLine(text, start);
        int col = LinterUtils.getColumn(text, start);

        if (valType != JsonSyntaxTree.N_ERROR && valType != JsonSyntaxTree.N_VALUE_NULL
                && !matchesType(valType, prop.type)) {
            problems.add(new Problem(file, line, col, len,
                    "Type mismatch for '" + prop.name + "': expected " + prop.type + ", got " + describeNodeType(valType),
                    Problem.Severity.ERROR, ProblemCode.JSON_SCHEMA_VALIDATION));
            return;
        }

        if (!prop.enumValues.isEmpty() && valType == JsonSyntaxTree.N_VALUE_STRING) {
            String cleanVal = cleanKey(tree.nodeName[valNode]);
            boolean enumFound = false;
            for (String allowed : prop.enumValues) {
                if (allowed.equalsIgnoreCase(cleanVal)) {
                    enumFound = true;
                    break;
                }
            }
            if (!enumFound) {
                problems.add(new Problem(file, line, col, len,
                        "Value '" + cleanVal + "' is not accepted for '" + prop.name + "'. Allowed: " + prop.enumValues,
                        Problem.Severity.WARNING, ProblemCode.JSON_SCHEMA_VALIDATION));
            }
        }

        if (valType == JsonSyntaxTree.N_OBJECT && !prop.properties.isEmpty()) {
            validateObject(file, text, tree, valNode, prop.properties, schemaId, false, problems);
        }
    }

    private static boolean matchesType(byte nodeType, @NonNull String expectedType) {
        if (expectedType.isEmpty()) {
            return true;
        }
        String[] parts = expectedType.split("\\s+or\\s+");
        for (String raw : parts) {
            String t = raw.trim().toLowerCase(Locale.ROOT);
            if ("string".equals(t) && nodeType == JsonSyntaxTree.N_VALUE_STRING) return true;
            if ("boolean".equals(t) && nodeType == JsonSyntaxTree.N_VALUE_BOOL) return true;
            if ("object".equals(t) && nodeType == JsonSyntaxTree.N_OBJECT) return true;
            if ("array".equals(t) && nodeType == JsonSyntaxTree.N_ARRAY) return true;
            if (("number".equals(t) || "integer".equals(t)) && nodeType == JsonSyntaxTree.N_VALUE_NUMBER) return true;
            if ("null".equals(t) && nodeType == JsonSyntaxTree.N_VALUE_NULL) return true;
        }
        return false;
    }

    /**
     * Resolves hover Markdown for a property strictly inside its matched schema.
     * Returns {@code null} for unknown files or unrecognized keys.
     */
    @Nullable
    public static String getHoverDocumentation(@Nullable File file,
                                               @Nullable String uri,
                                               @Nullable String keyName,
                                               @Nullable String parentKey) {
        if (keyName == null || keyName.isEmpty()) {
            return null;
        }
        String target = file != null ? file.getPath() : uri;
        JsonSchemaSpec.SchemaDefinition schema = resolveSchema(target, null);
        if (schema == null) {
            return null;
        }
        String clean = cleanKey(keyName);
        JsonSchemaSpec.PropertySpec prop;
        if (parentKey != null && !parentKey.isEmpty()) {
            prop = JsonSchemaSpec.resolvePath(schema, Arrays.asList(cleanKey(parentKey), clean));
        } else {
            prop = schema.getProperty(clean);
        }
        return prop != null ? JsonSchemaSpec.toMarkdown(prop) : null;
    }

    @NonNull
    public static String cleanKey(@Nullable String key) {
        if (key == null) {
            return "";
        }
        String s = key.trim();
        if (s.startsWith("\"") && s.endsWith("\"") && s.length() >= 2) {
            return s.substring(1, s.length() - 1).trim();
        }
        if (s.startsWith("'") && s.endsWith("'") && s.length() >= 2) {
            return s.substring(1, s.length() - 1).trim();
        }
        return s;
    }

    private static boolean matchesVCodeSettings(@Nullable String fileNameOrPath, @Nullable String content) {
        if (fileNameOrPath != null) {
            String normalized = fileNameOrPath.replace('\\', '/').toLowerCase(Locale.ROOT);
            if (normalized.equals("vcodeprojects/settings.json")
                    || normalized.endsWith("/vcodeprojects/settings.json")
                    || normalized.equals(".vcode/settings.json")
                    || normalized.endsWith("/.vcode/settings.json")) {
                return true;
            }
        }
        if (content == null || content.isEmpty()) {
            return false;
        }
        Set<String> rootKeys = extractTopLevelKeys(content);
        boolean hasVCodeSection = false;
        for (String key : rootKeys) {
            if (key.indexOf('.') >= 0) {
                // Dot-notation keys (e.g. "editor.fontSize") indicate VS Code settings rather than VCode's hierarchy.
                return false;
            }
            if (VCODE_SETTINGS_SECTIONS.contains(key)) {
                hasVCodeSection = true;
            }
        }
        return hasVCodeSection;
    }

    @Nullable
    static String extractTopLevelSchemaUrl(@Nullable String content) {
        if (content == null || content.isEmpty()) {
            return null;
        }
        int len = content.length();
        int depth = 0;
        int i = 0;
        boolean expectKey = false;
        while (i < len) {
            char c = content.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if (c == '/' && i + 1 < len) {
                char next = content.charAt(i + 1);
                if (next == '/') {
                    i += 2;
                    while (i < len && content.charAt(i) != '\n' && content.charAt(i) != '\r') i++;
                    continue;
                }
                if (next == '*') {
                    i += 2;
                    while (i + 1 < len && !(content.charAt(i) == '*' && content.charAt(i + 1) == '/')) i++;
                    i = i + 1 < len ? i + 2 : len;
                    continue;
                }
            }
            if (c == '"' || c == '\'') {
                int[] endOut = new int[1];
                String value = readQuotedString(content, i, endOut);
                i = endOut[0];
                if (depth == 1 && expectKey && "$schema".equals(value)) {
                    int p = skipWhitespaceAndComments(content, i);
                    if (p < len && content.charAt(p) == ':') {
                        p = skipWhitespaceAndComments(content, p + 1);
                        if (p < len && (content.charAt(p) == '"' || content.charAt(p) == '\'')) {
                            int[] urlEnd = new int[1];
                            String url = readQuotedString(content, p, urlEnd);
                            return url.isEmpty() ? null : url;
                        }
                    }
                    return null;
                }
                expectKey = false;
                continue;
            }
            if (c == '{') {
                depth++;
                if (depth == 1) expectKey = true;
            } else if (c == '}') {
                depth--;
                if (depth <= 0 && i > 0) return null;
            } else if (c == '[') {
                depth++;
            } else if (c == ']') {
                depth--;
            } else if (c == ',' && depth == 1) {
                expectKey = true;
            }
            i++;
        }
        return null;
    }

    @NonNull
    private static Set<String> extractTopLevelKeys(@NonNull String content) {
        Set<String> keys = new HashSet<>();
        int len = content.length();
        int depth = 0;
        int i = 0;
        boolean expectKey = false;
        while (i < len) {
            char c = content.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if (c == '/' && i + 1 < len) {
                char next = content.charAt(i + 1);
                if (next == '/') {
                    i += 2;
                    while (i < len && content.charAt(i) != '\n' && content.charAt(i) != '\r') i++;
                    continue;
                }
                if (next == '*') {
                    i += 2;
                    while (i + 1 < len && !(content.charAt(i) == '*' && content.charAt(i + 1) == '/')) i++;
                    i = i + 1 < len ? i + 2 : len;
                    continue;
                }
            }
            if (c == '"' || c == '\'') {
                int[] endOut = new int[1];
                String value = readQuotedString(content, i, endOut);
                i = endOut[0];
                if (depth == 1 && expectKey && !value.isEmpty()) {
                    keys.add(value);
                }
                expectKey = false;
                continue;
            }
            if (c == '{') {
                depth++;
                if (depth == 1) expectKey = true;
            } else if (c == '}') {
                depth--;
                if (depth <= 0) break;
            } else if (c == '[') {
                depth++;
            } else if (c == ']') {
                depth--;
            } else if (c == ',' && depth == 1) {
                expectKey = true;
            }
            i++;
        }
        return keys;
    }

    private static int skipWhitespaceAndComments(String content, int start) {
        int len = content.length();
        int i = start;
        while (i < len) {
            char c = content.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if (c == '/' && i + 1 < len) {
                char next = content.charAt(i + 1);
                if (next == '/') {
                    i += 2;
                    while (i < len && content.charAt(i) != '\n' && content.charAt(i) != '\r') i++;
                    continue;
                }
                if (next == '*') {
                    i += 2;
                    while (i + 1 < len && !(content.charAt(i) == '*' && content.charAt(i + 1) == '/')) i++;
                    i = i + 1 < len ? i + 2 : len;
                    continue;
                }
            }
            break;
        }
        return i;
    }

    private static String readQuotedString(String content, int start, int[] endOut) {
        char quote = content.charAt(start);
        int len = content.length();
        StringBuilder sb = new StringBuilder();
        int i = start + 1;
        while (i < len) {
            char c = content.charAt(i);
            if (c == '\\' && i + 1 < len) {
                sb.append(content.charAt(i + 1));
                i += 2;
                continue;
            }
            if (c == quote) {
                i++;
                break;
            }
            if (c == '\n' || c == '\r') {
                break;
            }
            sb.append(c);
            i++;
        }
        endOut[0] = i;
        return sb.toString();
    }

    private static String describeNodeType(byte type) {
        switch (type) {
            case JsonSyntaxTree.N_VALUE_STRING: return "string";
            case JsonSyntaxTree.N_VALUE_NUMBER: return "number";
            case JsonSyntaxTree.N_VALUE_BOOL: return "boolean";
            case JsonSyntaxTree.N_VALUE_NULL: return "null";
            case JsonSyntaxTree.N_OBJECT: return "object";
            case JsonSyntaxTree.N_ARRAY: return "array";
            default: return "unknown";
        }
    }
}
