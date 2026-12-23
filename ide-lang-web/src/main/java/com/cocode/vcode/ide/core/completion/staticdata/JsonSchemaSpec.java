package com.cocode.vcode.ide.core.completion.staticdata;

import com.cocode.vcode.ide.core.platform.IdeLogger;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Immutable pure-JVM model for {@code data/json_schemas.json} (v2 format).
 * Parsed once by {@link StaticCompletionLoader} and shared across completion and hover callers.
 */
public final class JsonSchemaSpec {

    private static final String TAG = "JsonSchemaSpec";
    private static final String DEFS_REF_PREFIX = "$defs.";
    private static final int MAX_PREVIEW_ENUMS = 12;

    public static final JsonSchemaSpec EMPTY = new JsonSchemaSpec(
            0,
            Collections.emptyMap(),
            Collections.emptyMap());

    public static final class PropertySpec {
        @NonNull public final String name;
        @NonNull public final String type;
        @NonNull public final String description;
        @Nullable public final String defaultValue;
        public final boolean required;
        public final boolean isPath;
        public final boolean deprecated;
        @Nullable public final String insertText;
        @NonNull public final List<String> enumValues;
        @NonNull public final Map<String, String> enumDescriptions;
        @NonNull public final Map<String, PropertySpec> properties;
        @Nullable public final PropertySpec items;

        public PropertySpec(@NonNull String name,
                            @NonNull String type,
                            @NonNull String description,
                            @Nullable String defaultValue,
                            boolean required,
                            boolean isPath,
                            boolean deprecated,
                            @Nullable String insertText,
                            @Nullable List<String> enumValues,
                            @Nullable Map<String, String> enumDescriptions,
                            @Nullable Map<String, PropertySpec> properties,
                            @Nullable PropertySpec items) {
            this.name = name;
            this.type = type;
            this.description = description;
            this.defaultValue = defaultValue;
            this.required = required;
            this.isPath = isPath;
            this.deprecated = deprecated;
            this.insertText = insertText;
            this.enumValues = enumValues != null
                    ? Collections.unmodifiableList(new ArrayList<>(enumValues))
                    : Collections.emptyList();
            this.enumDescriptions = enumDescriptions != null
                    ? Collections.unmodifiableMap(new LinkedHashMap<>(enumDescriptions))
                    : Collections.emptyMap();
            this.properties = properties != null
                    ? Collections.unmodifiableMap(new LinkedHashMap<>(properties))
                    : Collections.emptyMap();
            this.items = items;
        }
    }

    public static final class SchemaDefinition {
        @NonNull public final String id;
        @NonNull public final List<String> fileMatch;
        @NonNull public final List<String> schemaUrls;
        public final boolean jsonc;
        @Nullable public final String matchHint;
        @Nullable public final String legacyKey;
        @NonNull public final Map<String, PropertySpec> properties;

        public SchemaDefinition(@NonNull String id,
                                @Nullable List<String> fileMatch,
                                @Nullable List<String> schemaUrls,
                                boolean jsonc,
                                @Nullable String matchHint,
                                @Nullable String legacyKey,
                                @Nullable Map<String, PropertySpec> properties) {
            this.id = id;
            this.fileMatch = fileMatch != null
                    ? Collections.unmodifiableList(new ArrayList<>(fileMatch))
                    : Collections.emptyList();
            this.schemaUrls = schemaUrls != null
                    ? Collections.unmodifiableList(new ArrayList<>(schemaUrls))
                    : Collections.emptyList();
            this.jsonc = jsonc;
            this.matchHint = matchHint;
            this.legacyKey = legacyKey;
            this.properties = properties != null
                    ? Collections.unmodifiableMap(new LinkedHashMap<>(properties))
                    : Collections.emptyMap();
        }

        @Nullable
        public PropertySpec getProperty(@Nullable String name) {
            if (name == null || name.isEmpty()) {
                return null;
            }
            return properties.get(name);
        }

        @Nullable
        public PropertySpec findPropertyIgnoreCase(@Nullable String name) {
            if (name == null || name.isEmpty()) {
                return null;
            }
            PropertySpec exact = properties.get(name);
            if (exact != null) {
                return exact;
            }
            for (Map.Entry<String, PropertySpec> entry : properties.entrySet()) {
                if (entry.getKey().equalsIgnoreCase(name)) {
                    return entry.getValue();
                }
            }
            return null;
        }
    }

    public final int version;
    @NonNull public final Map<String, SchemaDefinition> schemas;
    @NonNull public final Map<String, Map<String, PropertySpec>> definitions;

    public JsonSchemaSpec(int version,
                          @NonNull Map<String, SchemaDefinition> schemas,
                          @NonNull Map<String, Map<String, PropertySpec>> definitions) {
        this.version = version;
        this.schemas = Collections.unmodifiableMap(new LinkedHashMap<>(schemas));
        Map<String, Map<String, PropertySpec>> frozenDefs = new LinkedHashMap<>(definitions.size());
        for (Map.Entry<String, Map<String, PropertySpec>> entry : definitions.entrySet()) {
            frozenDefs.put(entry.getKey(), Collections.unmodifiableMap(new LinkedHashMap<>(entry.getValue())));
        }
        this.definitions = Collections.unmodifiableMap(frozenDefs);
    }

    public boolean isEmpty() {
        return schemas.isEmpty();
    }

    @Nullable
    public SchemaDefinition getSchema(@Nullable String id) {
        if (id == null || id.isEmpty()) {
            return null;
        }
        return schemas.get(id);
    }

    /** Matches a filename or full path against schema {@code fileMatch} patterns, checking exact names before globs. */
    @Nullable
    public SchemaDefinition findSchemaForFile(@Nullable String fileNameOrPath) {
        if (fileNameOrPath == null || fileNameOrPath.isEmpty()) {
            return null;
        }
        String baseName = extractBaseName(fileNameOrPath).toLowerCase(Locale.ROOT);
        if (baseName.isEmpty()) {
            return null;
        }

        SchemaDefinition globMatch = null;
        for (SchemaDefinition schema : schemas.values()) {
            for (String pattern : schema.fileMatch) {
                String lowerPattern = pattern.toLowerCase(Locale.ROOT);
                if (lowerPattern.indexOf('*') < 0) {
                    if (baseName.equals(lowerPattern)) {
                        return schema;
                    }
                } else if (globMatch == null && matchesSimpleGlob(baseName, lowerPattern)) {
                    globMatch = schema;
                }
            }
        }
        return globMatch;
    }

    /** Matches a document's {@code $schema} URI against registered {@code schemaUrls} fragments. */
    @Nullable
    public SchemaDefinition findSchemaByUrl(@Nullable String schemaUrl) {
        if (schemaUrl == null || schemaUrl.isEmpty()) {
            return null;
        }
        String lowerUrl = schemaUrl.toLowerCase(Locale.ROOT);
        for (SchemaDefinition schema : schemas.values()) {
            for (String fragment : schema.schemaUrls) {
                if (!fragment.isEmpty() && lowerUrl.contains(fragment.toLowerCase(Locale.ROOT))) {
                    return schema;
                }
            }
        }
        return null;
    }

    /**
     * Resolves a nested property path inside {@code schema}, descending through object
     * {@code properties} and array {@code items.properties} (with or without explicit {@code "[]"} markers).
     */
    @Nullable
    public static PropertySpec resolvePath(@Nullable SchemaDefinition schema, @Nullable List<String> path) {
        if (schema == null || path == null || path.isEmpty()) {
            return null;
        }
        Map<String, PropertySpec> currentMap = schema.properties;
        PropertySpec currentProp = null;

        for (String segment : path) {
            if (segment == null || segment.isEmpty()) {
                continue;
            }
            if ("[]".equals(segment)) {
                if (currentProp != null && currentProp.items != null) {
                    currentProp = currentProp.items;
                    currentMap = currentProp.properties;
                } else {
                    return null;
                }
                continue;
            }
            PropertySpec next = currentMap.get(segment);
            if (next == null && currentProp != null && currentProp.items != null) {
                // Allow callers that omit explicit "[]" markers to step directly into array item objects.
                next = currentProp.items.properties.get(segment);
            }
            if (next == null) {
                return null;
            }
            currentProp = next;
            if (!next.properties.isEmpty()) {
                currentMap = next.properties;
            } else if (next.items != null && !next.items.properties.isEmpty()) {
                currentMap = next.items.properties;
            } else {
                currentMap = Collections.emptyMap();
            }
        }
        return currentProp;
    }

    @NonNull
    public static String toMarkdown(@NonNull PropertySpec prop) {
        StringBuilder sb = new StringBuilder();
        sb.append("### `").append(prop.name).append("`\n\n");
        if (prop.deprecated) {
            sb.append("**@deprecated** This property is deprecated or kept as a legacy alias.\n\n");
        }
        if (!prop.description.isEmpty()) {
            sb.append(prop.description).append("\n\n");
        }
        if (!prop.type.isEmpty()) {
            sb.append("**Type:** `").append(prop.type).append("`\n\n");
        }
        if (prop.defaultValue != null && !prop.defaultValue.isEmpty()) {
            sb.append("**Default:** `").append(prop.defaultValue).append("`\n\n");
        }
        List<String> previewValues = !prop.enumValues.isEmpty()
                ? prop.enumValues
                : (prop.items != null ? prop.items.enumValues : Collections.emptyList());
        if (!previewValues.isEmpty()) {
            sb.append("**Values:** ");
            int limit = Math.min(previewValues.size(), MAX_PREVIEW_ENUMS);
            for (int i = 0; i < limit; i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                sb.append('`').append(previewValues.get(i)).append('`');
            }
            if (previewValues.size() > MAX_PREVIEW_ENUMS) {
                sb.append(", ...");
            }
        }
        return sb.toString().trim();
    }

    @NonNull
    public static JsonSchemaSpec fromJson(@Nullable String json) {
        if (json == null || json.trim().isEmpty()) {
            return EMPTY;
        }
        try {
            JSONObject root = new JSONObject(json);
            int version = root.optInt("version", 0);
            JSONObject rawDefs = root.optJSONObject("$defs");
            Map<String, Map<String, PropertySpec>> parsedDefs = new LinkedHashMap<>();
            if (rawDefs != null) {
                Iterator<String> defKeys = rawDefs.keys();
                while (defKeys.hasNext()) {
                    String defName = defKeys.next();
                    if (!parsedDefs.containsKey(defName)) {
                        Set<String> active = new HashSet<>();
                        Map<String, PropertySpec> resolved = parseDefinition(defName, rawDefs, parsedDefs, active);
                        parsedDefs.put(defName, resolved);
                    }
                }
            }

            Map<String, SchemaDefinition> schemaMap = new LinkedHashMap<>();
            JSONObject schemasObj = root.optJSONObject("schemas");
            if (schemasObj != null) {
                Iterator<String> schemaKeys = schemasObj.keys();
                while (schemaKeys.hasNext()) {
                    String id = schemaKeys.next();
                    JSONObject schemaObj = schemasObj.optJSONObject(id);
                    if (schemaObj == null) {
                        continue;
                    }
                    List<String> fileMatch = readStringList(schemaObj.optJSONArray("fileMatch"));
                    List<String> schemaUrls = readStringList(schemaObj.optJSONArray("schemaUrls"));
                    boolean jsonc = schemaObj.optBoolean("jsonc", false);
                    String matchHint = readNullableString(schemaObj, "matchHint");
                    String legacyKey = readNullableString(schemaObj, "legacyKey");

                    Map<String, PropertySpec> props = resolveObjectProperties(
                            schemaObj, rawDefs, parsedDefs, new HashSet<>());
                    schemaMap.put(id, new SchemaDefinition(
                            id, fileMatch, schemaUrls, jsonc, matchHint, legacyKey, props));
                }
            }

            return new JsonSchemaSpec(version, schemaMap, parsedDefs);
        } catch (Exception e) {
            IdeLogger.Global.w(TAG, "Failed to parse json_schemas.json", e);
            return EMPTY;
        }
    }

    private static Map<String, PropertySpec> parseDefinition(String defName,
                                                             @Nullable JSONObject rawDefs,
                                                             Map<String, Map<String, PropertySpec>> parsedDefs,
                                                             Set<String> activeRefs) {
        Map<String, PropertySpec> existing = parsedDefs.get(defName);
        if (existing != null) {
            return existing;
        }
        if (rawDefs == null || !activeRefs.add(defName)) {
            if (rawDefs != null) {
                IdeLogger.Global.w(TAG, "Detected cyclic $ref involving $defs." + defName);
            }
            return Collections.emptyMap();
        }
        try {
            JSONObject defObj = rawDefs.optJSONObject(defName);
            if (defObj == null) {
                IdeLogger.Global.w(TAG, "Missing $ref target: $defs." + defName);
                return Collections.emptyMap();
            }
            return resolveObjectProperties(defObj, rawDefs, parsedDefs, activeRefs);
        } finally {
            activeRefs.remove(defName);
        }
    }

    private static Map<String, PropertySpec> resolveObjectProperties(@NonNull JSONObject container,
                                                                     @Nullable JSONObject rawDefs,
                                                                     Map<String, Map<String, PropertySpec>> parsedDefs,
                                                                     Set<String> activeRefs) {
        Map<String, PropertySpec> merged = new LinkedHashMap<>();
        String ref = readNullableString(container, "$ref");
        if (ref != null) {
            String defName = extractDefName(ref);
            if (defName != null) {
                merged.putAll(parseDefinition(defName, rawDefs, parsedDefs, activeRefs));
            } else {
                IdeLogger.Global.w(TAG, "Unsupported $ref syntax: " + ref);
            }
        }
        JSONObject propsObj = container.optJSONObject("properties");
        if (propsObj != null) {
            Iterator<String> propKeys = propsObj.keys();
            while (propKeys.hasNext()) {
                String propName = propKeys.next();
                JSONObject propObj = propsObj.optJSONObject(propName);
                if (propObj != null) {
                    merged.put(propName, parseProperty(propName, propObj, rawDefs, parsedDefs, activeRefs));
                }
            }
        }
        return merged;
    }

    private static PropertySpec parseProperty(String name,
                                              JSONObject obj,
                                              @Nullable JSONObject rawDefs,
                                              Map<String, Map<String, PropertySpec>> parsedDefs,
                                              Set<String> activeRefs) {
        String type = obj.optString("type", "");
        String description = obj.optString("description", "");
        String defaultValue = readDefaultValue(obj);
        boolean required = obj.optBoolean("required", false);
        boolean isPath = obj.optBoolean("isPath", false);
        boolean deprecated = obj.optBoolean("deprecated", false);
        String insertText = readNullableString(obj, "insertText");
        List<String> enumValues = readStringList(obj.optJSONArray("enum"));
        Map<String, String> enumDescriptions = readStringMap(obj.optJSONObject("enumDescriptions"));
        Map<String, PropertySpec> nestedProps = resolveObjectProperties(obj, rawDefs, parsedDefs, activeRefs);

        PropertySpec items = null;
        JSONObject itemsObj = obj.optJSONObject("items");
        if (itemsObj != null) {
            items = parseProperty(name + "[]", itemsObj, rawDefs, parsedDefs, activeRefs);
        }

        return new PropertySpec(
                name, type, description, defaultValue, required, isPath, deprecated,
                insertText, enumValues, enumDescriptions, nestedProps, items);
    }

    @Nullable
    private static String extractDefName(@NonNull String ref) {
        if (ref.startsWith(DEFS_REF_PREFIX)) {
            return ref.substring(DEFS_REF_PREFIX.length());
        }
        return null;
    }

    @Nullable
    private static String readNullableString(@NonNull JSONObject obj, @NonNull String key) {
        if (!obj.has(key) || obj.isNull(key)) {
            return null;
        }
        String value = obj.optString(key, "");
        return value.isEmpty() ? null : value;
    }

    @Nullable
    private static String readDefaultValue(@NonNull JSONObject obj) {
        if (!obj.has("default") || obj.isNull("default")) {
            return null;
        }
        Object raw = obj.opt("default");
        return raw != null ? String.valueOf(raw) : null;
    }

    private static List<String> readStringList(@Nullable JSONArray arr) {
        if (arr == null || arr.length() == 0) {
            return Collections.emptyList();
        }
        List<String> list = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            String value = arr.optString(i, "");
            if (!value.isEmpty()) {
                list.add(value);
            }
        }
        return list;
    }

    private static Map<String, String> readStringMap(@Nullable JSONObject obj) {
        if (obj == null || obj.length() == 0) {
            return Collections.emptyMap();
        }
        Map<String, String> map = new LinkedHashMap<>();
        Iterator<String> keys = obj.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            String value = obj.optString(key, "");
            if (!value.isEmpty()) {
                map.put(key, value);
            }
        }
        return map;
    }

    private static String extractBaseName(String path) {
        int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return slash >= 0 ? path.substring(slash + 1) : path;
    }

    private static boolean matchesSimpleGlob(String value, String pattern) {
        int vi = 0;
        int pi = 0;
        int starIdx = -1;
        int matchIdx = 0;
        while (vi < value.length()) {
            if (pi < pattern.length() && pattern.charAt(pi) == value.charAt(vi)) {
                vi++;
                pi++;
            } else if (pi < pattern.length() && pattern.charAt(pi) == '*') {
                starIdx = pi++;
                matchIdx = vi;
            } else if (starIdx >= 0) {
                pi = starIdx + 1;
                vi = ++matchIdx;
            } else {
                return false;
            }
        }
        while (pi < pattern.length() && pattern.charAt(pi) == '*') {
            pi++;
        }
        return pi == pattern.length();
    }
}
