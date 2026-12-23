package com.cocode.vcode.ide.core.completion.staticdata;

import com.cocode.vcode.ide.core.platform.IdeLogger;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Immutable pure-JVM model for {@code data/typescript.json}.
 * Parsed once by {@link StaticCompletionLoader} and shared across TypeScript
 * completion, hover, and syntax highlighting callers.
 */
public final class TsSpecification {

    private static final String TAG = "TsSpecification";

    public static final TsSpecification EMPTY = new TsSpecification(
            0,
            Collections.emptyList(),
            Collections.emptyList(),
            Collections.emptyList(),
            Collections.emptyList(),
            Collections.emptyList());

    public static final class KeywordEntry {
        @NonNull public final String name;
        @NonNull public final String category;
        @NonNull public final String signature;
        @NonNull public final String description;
        @NonNull public final String docUrl;

        public KeywordEntry(@NonNull String name,
                            @NonNull String category,
                            @NonNull String signature,
                            @NonNull String description,
                            @NonNull String docUrl) {
            this.name = name;
            this.category = category;
            this.signature = signature;
            this.description = description;
            this.docUrl = docUrl;
        }
    }

    public static final class PrimitiveTypeEntry {
        @NonNull public final String name;
        @NonNull public final String detail;
        @NonNull public final String description;
        @NonNull public final String docUrl;

        public PrimitiveTypeEntry(@NonNull String name,
                                  @NonNull String detail,
                                  @NonNull String description,
                                  @NonNull String docUrl) {
            this.name = name;
            this.detail = detail;
            this.description = description;
            this.docUrl = docUrl;
        }
    }

    public static final class UtilityTypeEntry {
        @NonNull public final String name;
        @NonNull public final String snippet;
        @NonNull public final String signature;
        @NonNull public final String description;
        @NonNull public final String docUrl;

        public UtilityTypeEntry(@NonNull String name,
                                @NonNull String snippet,
                                @NonNull String signature,
                                @NonNull String description,
                                @NonNull String docUrl) {
            this.name = name;
            this.snippet = snippet;
            this.signature = signature;
            this.description = description;
            this.docUrl = docUrl;
        }
    }

    public static final class BuiltinTypeEntry {
        @NonNull public final String name;
        @Nullable public final String snippet;
        @NonNull public final String detail;
        @NonNull public final String description;
        @NonNull public final String docUrl;

        public BuiltinTypeEntry(@NonNull String name,
                                @Nullable String snippet,
                                @NonNull String detail,
                                @NonNull String description,
                                @NonNull String docUrl) {
            this.name = name;
            this.snippet = snippet;
            this.detail = detail;
            this.description = description;
            this.docUrl = docUrl;
        }
    }

    public static final class DirectiveEntry {
        @NonNull public final String name;
        @NonNull public final String kind;
        @NonNull public final String snippet;
        @NonNull public final String description;
        @NonNull public final String docUrl;

        public DirectiveEntry(@NonNull String name,
                              @NonNull String kind,
                              @NonNull String snippet,
                              @NonNull String description,
                              @NonNull String docUrl) {
            this.name = name;
            this.kind = kind;
            this.snippet = snippet;
            this.description = description;
            this.docUrl = docUrl;
        }
    }

    public final int version;
    @NonNull public final List<KeywordEntry> keywords;
    @NonNull public final List<PrimitiveTypeEntry> primitiveTypes;
    @NonNull public final List<UtilityTypeEntry> utilityTypes;
    @NonNull public final List<BuiltinTypeEntry> builtinTypes;
    @NonNull public final List<DirectiveEntry> directives;

    private final Map<String, KeywordEntry> keywordByName;
    private final Map<String, PrimitiveTypeEntry> primitiveByName;
    private final Map<String, UtilityTypeEntry> utilityByName;
    private final Map<String, BuiltinTypeEntry> builtinByName;
    private final Map<String, DirectiveEntry> directiveByKey;
    private final Set<String> keywordNames;
    private final Set<String> primitiveTypeNames;
    private final Set<String> utilityTypeNames;

    public TsSpecification(int version,
                           @NonNull List<KeywordEntry> keywords,
                           @NonNull List<PrimitiveTypeEntry> primitiveTypes,
                           @NonNull List<UtilityTypeEntry> utilityTypes,
                           @NonNull List<BuiltinTypeEntry> builtinTypes,
                           @NonNull List<DirectiveEntry> directives) {
        this.version = version;
        this.keywords = Collections.unmodifiableList(new ArrayList<>(keywords));
        this.primitiveTypes = Collections.unmodifiableList(new ArrayList<>(primitiveTypes));
        this.utilityTypes = Collections.unmodifiableList(new ArrayList<>(utilityTypes));
        this.builtinTypes = Collections.unmodifiableList(new ArrayList<>(builtinTypes));
        this.directives = Collections.unmodifiableList(new ArrayList<>(directives));

        Map<String, KeywordEntry> kwMap = new LinkedHashMap<>(this.keywords.size());
        Set<String> kwNames = new LinkedHashSet<>(this.keywords.size());
        for (KeywordEntry entry : this.keywords) {
            kwMap.put(entry.name, entry);
            kwNames.add(entry.name);
        }
        this.keywordByName = Collections.unmodifiableMap(kwMap);
        this.keywordNames = Collections.unmodifiableSet(kwNames);

        Map<String, PrimitiveTypeEntry> primMap = new LinkedHashMap<>(this.primitiveTypes.size());
        Set<String> primNames = new LinkedHashSet<>(this.primitiveTypes.size());
        for (PrimitiveTypeEntry entry : this.primitiveTypes) {
            primMap.put(entry.name, entry);
            primNames.add(entry.name);
        }
        this.primitiveByName = Collections.unmodifiableMap(primMap);
        this.primitiveTypeNames = Collections.unmodifiableSet(primNames);

        Map<String, UtilityTypeEntry> utilMap = new LinkedHashMap<>(this.utilityTypes.size());
        Set<String> utilNames = new LinkedHashSet<>(this.utilityTypes.size());
        for (UtilityTypeEntry entry : this.utilityTypes) {
            utilMap.put(entry.name, entry);
            utilNames.add(entry.name);
        }
        this.utilityByName = Collections.unmodifiableMap(utilMap);
        this.utilityTypeNames = Collections.unmodifiableSet(utilNames);

        Map<String, BuiltinTypeEntry> builtinMap = new LinkedHashMap<>(this.builtinTypes.size());
        for (BuiltinTypeEntry entry : this.builtinTypes) {
            builtinMap.put(entry.name, entry);
        }
        this.builtinByName = Collections.unmodifiableMap(builtinMap);

        Map<String, DirectiveEntry> dirMap = new LinkedHashMap<>(this.directives.size() * 2);
        for (DirectiveEntry entry : this.directives) {
            String lowerName = entry.name.toLowerCase(Locale.ROOT);
            dirMap.put(lowerName, entry);
            if (lowerName.startsWith("@")) {
                dirMap.put(lowerName.substring(1), entry);
            }
            // Also index triple-slash directive attribute names (path, types, lib, no-default-lib)
            if ("tripleSlash".equals(entry.kind)) {
                String attr = extractTripleSlashAttr(lowerName);
                if (attr != null) {
                    dirMap.put(attr, entry);
                }
            }
        }
        this.directiveByKey = Collections.unmodifiableMap(dirMap);
    }

    public boolean isEmpty() {
        return keywords.isEmpty()
                && primitiveTypes.isEmpty()
                && utilityTypes.isEmpty()
                && builtinTypes.isEmpty()
                && directives.isEmpty();
    }

    @Nullable
    public KeywordEntry findKeyword(@Nullable String name) {
        if (name == null || name.isEmpty()) {
            return null;
        }
        return keywordByName.get(name);
    }

    @Nullable
    public PrimitiveTypeEntry findPrimitiveType(@Nullable String name) {
        if (name == null || name.isEmpty()) {
            return null;
        }
        return primitiveByName.get(name);
    }

    @Nullable
    public UtilityTypeEntry findUtilityType(@Nullable String name) {
        if (name == null || name.isEmpty()) {
            return null;
        }
        return utilityByName.get(name);
    }

    @Nullable
    public BuiltinTypeEntry findBuiltinType(@Nullable String name) {
        if (name == null || name.isEmpty()) {
            return null;
        }
        return builtinByName.get(name);
    }

    /**
     * Looks up a directive by full name (e.g. {@code @ts-expect-error}), bare comment name,
     * or triple-slash attribute key ({@code path}, {@code types}, {@code lib}, {@code no-default-lib}).
     */
    @Nullable
    public DirectiveEntry findDirective(@Nullable String name) {
        if (name == null || name.isEmpty()) {
            return null;
        }
        return directiveByKey.get(name.trim().toLowerCase(Locale.ROOT));
    }

    @NonNull
    public Set<String> getKeywordNames() {
        return keywordNames;
    }

    @NonNull
    public Set<String> getPrimitiveTypeNames() {
        return primitiveTypeNames;
    }

    @NonNull
    public Set<String> getUtilityTypeNames() {
        return utilityTypeNames;
    }

    @NonNull
    public static String formatKeywordMarkdown(@NonNull KeywordEntry entry) {
        return formatMarkdown(entry.signature, entry.description, entry.docUrl);
    }

    @NonNull
    public static String formatPrimitiveMarkdown(@NonNull PrimitiveTypeEntry entry) {
        String sig = "type " + entry.name + "  // " + entry.detail;
        return formatMarkdown(sig, entry.description, entry.docUrl);
    }

    @NonNull
    public static String formatUtilityTypeMarkdown(@NonNull UtilityTypeEntry entry) {
        return formatMarkdown(entry.signature, entry.description, entry.docUrl);
    }

    @NonNull
    public static String formatBuiltinTypeMarkdown(@NonNull BuiltinTypeEntry entry) {
        String sig = "interface " + entry.name + "  // " + entry.detail;
        return formatMarkdown(sig, entry.description, entry.docUrl);
    }

    @NonNull
    public static String formatDirectiveMarkdown(@NonNull DirectiveEntry entry) {
        String prefix = "tripleSlash".equals(entry.kind) ? "" : "// ";
        return formatMarkdown(prefix + entry.name, entry.description, entry.docUrl);
    }

    private static String formatMarkdown(@NonNull String signature,
                                         @NonNull String description,
                                         @NonNull String docUrl) {
        StringBuilder sb = new StringBuilder();
        if (!signature.isEmpty()) {
            sb.append("```ts\n").append(signature).append("\n```\n\n");
        }
        if (!description.isEmpty()) {
            sb.append(description).append("\n\n");
        }
        if (!docUrl.isEmpty()) {
            String label = docUrl.contains("developer.mozilla.org")
                    ? "MDN Reference"
                    : "TypeScript Handbook";
            sb.append('[').append(label).append("](").append(docUrl).append(')');
        }
        return sb.toString().trim();
    }

    @Nullable
    private static String extractTripleSlashAttr(@NonNull String lowerName) {
        int refIdx = lowerName.indexOf("reference ");
        if (refIdx < 0) {
            return null;
        }
        int start = refIdx + "reference ".length();
        int eqIdx = lowerName.indexOf('=', start);
        if (eqIdx <= start) {
            return null;
        }
        return lowerName.substring(start, eqIdx).trim();
    }

    @NonNull
    public static TsSpecification fromJson(@Nullable String json) {
        if (json == null || json.trim().isEmpty()) {
            return EMPTY;
        }
        try {
            JSONObject root = new JSONObject(json);
            int version = root.optInt("version", 0);
            List<KeywordEntry> keywords = parseKeywords(root.optJSONArray("keywords"));
            List<PrimitiveTypeEntry> primitives = parsePrimitives(root.optJSONArray("primitiveTypes"));
            List<UtilityTypeEntry> utilities = parseUtilities(root.optJSONArray("utilityTypes"));
            List<BuiltinTypeEntry> builtins = parseBuiltins(root.optJSONArray("builtinTypes"));
            List<DirectiveEntry> directives = parseDirectives(root.optJSONArray("directives"));
            return new TsSpecification(version, keywords, primitives, utilities, builtins, directives);
        } catch (Exception e) {
            IdeLogger.Global.w(TAG, "Failed to parse typescript.json", e);
            return EMPTY;
        }
    }

    private static List<KeywordEntry> parseKeywords(@Nullable JSONArray arr) {
        if (arr == null || arr.length() == 0) {
            return Collections.emptyList();
        }
        List<KeywordEntry> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) continue;
            String name = obj.optString("name", "").trim();
            if (name.isEmpty()) continue;
            String category = obj.optString("category", "keyword").trim();
            String signature = obj.optString("signature", name).trim();
            String description = obj.optString("description", "").trim();
            String docUrl = obj.optString("docUrl", "").trim();
            out.add(new KeywordEntry(name, category, signature, description, docUrl));
        }
        return out;
    }

    private static List<PrimitiveTypeEntry> parsePrimitives(@Nullable JSONArray arr) {
        if (arr == null || arr.length() == 0) {
            return Collections.emptyList();
        }
        List<PrimitiveTypeEntry> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) continue;
            String name = obj.optString("name", "").trim();
            if (name.isEmpty()) continue;
            String detail = obj.optString("detail", "primitive").trim();
            String description = obj.optString("description", "").trim();
            String docUrl = obj.optString("docUrl", "").trim();
            out.add(new PrimitiveTypeEntry(name, detail, description, docUrl));
        }
        return out;
    }

    private static List<UtilityTypeEntry> parseUtilities(@Nullable JSONArray arr) {
        if (arr == null || arr.length() == 0) {
            return Collections.emptyList();
        }
        List<UtilityTypeEntry> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) continue;
            String name = obj.optString("name", "").trim();
            if (name.isEmpty()) continue;
            String snippet = obj.optString("snippet", name).trim();
            String signature = obj.optString("signature", "type " + name).trim();
            String description = obj.optString("description", "").trim();
            String docUrl = obj.optString("docUrl", "").trim();
            out.add(new UtilityTypeEntry(name, snippet, signature, description, docUrl));
        }
        return out;
    }

    private static List<BuiltinTypeEntry> parseBuiltins(@Nullable JSONArray arr) {
        if (arr == null || arr.length() == 0) {
            return Collections.emptyList();
        }
        List<BuiltinTypeEntry> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) continue;
            String name = obj.optString("name", "").trim();
            if (name.isEmpty()) continue;
            String rawSnippet = obj.optString("snippet", "").trim();
            String snippet = rawSnippet.isEmpty() ? null : rawSnippet;
            String detail = obj.optString("detail", "built-in").trim();
            String description = obj.optString("description", "").trim();
            String docUrl = obj.optString("docUrl", "").trim();
            out.add(new BuiltinTypeEntry(name, snippet, detail, description, docUrl));
        }
        return out;
    }

    private static List<DirectiveEntry> parseDirectives(@Nullable JSONArray arr) {
        if (arr == null || arr.length() == 0) {
            return Collections.emptyList();
        }
        List<DirectiveEntry> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) continue;
            String name = obj.optString("name", "").trim();
            if (name.isEmpty()) continue;
            String kind = obj.optString("kind", "comment").trim();
            String snippet = obj.optString("snippet", name).trim();
            String description = obj.optString("description", "").trim();
            String docUrl = obj.optString("docUrl", "").trim();
            out.add(new DirectiveEntry(name, kind, snippet, description, docUrl));
        }
        return out;
    }
}
