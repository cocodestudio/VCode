package com.cocode.vcode.ide.core.completion.staticdata;

import com.cocode.vcode.ide.core.platform.IdeLogger;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Immutable pure-JVM model for {@code data/markdown.json}.
 * Parsed once by {@link StaticCompletionLoader} and shared across Markdown completion and hover callers.
 */
public final class MarkdownSpec {

    private static final String TAG = "MarkdownSpec";

    public static final MarkdownSpec EMPTY = new MarkdownSpec(
            0,
            Collections.emptyList(),
            Collections.emptyList(),
            Collections.emptyList(),
            Collections.emptyList());

    public static final class CodeLanguage {
        @NonNull public final String id;
        @NonNull public final List<String> aliases;
        @NonNull public final String name;
        @NonNull public final String description;

        public CodeLanguage(@NonNull String id,
                            @Nullable List<String> aliases,
                            @NonNull String name,
                            @NonNull String description) {
            this.id = id;
            this.aliases = aliases != null
                    ? Collections.unmodifiableList(new ArrayList<>(aliases))
                    : Collections.emptyList();
            this.name = name;
            this.description = description;
        }
    }

    public static final class CodeLanguageTag {
        @NonNull public final String tag;
        @NonNull public final CodeLanguage language;
        public final boolean isCanonical;

        public CodeLanguageTag(@NonNull String tag, @NonNull CodeLanguage language) {
            this(tag, language, tag.equalsIgnoreCase(language.id));
        }

        public CodeLanguageTag(@NonNull String tag, @NonNull CodeLanguage language, boolean isCanonical) {
            this.tag = tag;
            this.language = language;
            this.isCanonical = isCanonical;
        }
    }

    public static final class GfmAlert {
        @NonNull public final String id;
        @NonNull public final String title;
        @NonNull public final String description;

        public GfmAlert(@NonNull String id, @NonNull String title, @NonNull String description) {
            this.id = id;
            this.title = title;
            this.description = description;
        }
    }

    public static final class FrontmatterKey {
        @NonNull public final String key;
        @NonNull public final String type;
        @NonNull public final String description;
        @NonNull public final String insertText;

        public FrontmatterKey(@NonNull String key,
                              @NonNull String type,
                              @NonNull String description,
                              @NonNull String insertText) {
            this.key = key;
            this.type = type;
            this.description = description;
            this.insertText = insertText;
        }
    }

    public static final class EmojiEntry {
        @NonNull public final String shortcode;
        @NonNull public final String glyph;
        @NonNull public final String description;

        public EmojiEntry(@NonNull String shortcode,
                          @NonNull String glyph,
                          @NonNull String description) {
            this.shortcode = shortcode;
            this.glyph = glyph;
            this.description = description;
        }
    }

    public final int version;
    @NonNull public final List<CodeLanguage> codeLanguages;
    @NonNull public final List<GfmAlert> gfmAlerts;
    @NonNull public final List<FrontmatterKey> frontmatterKeys;
    @NonNull public final List<EmojiEntry> emojis;

    private final List<CodeLanguageTag> allCodeLanguageTags;
    private final Map<String, CodeLanguage> codeLanguageByTag;
    private final Map<String, GfmAlert> gfmAlertById;
    private final Map<String, FrontmatterKey> frontmatterKeyByName;
    private final Map<String, EmojiEntry> emojiByShortcode;

    public MarkdownSpec(int version,
                        @NonNull List<CodeLanguage> codeLanguages,
                        @NonNull List<GfmAlert> gfmAlerts,
                        @NonNull List<FrontmatterKey> frontmatterKeys,
                        @NonNull List<EmojiEntry> emojis) {
        this.version = version;
        this.codeLanguages = Collections.unmodifiableList(new ArrayList<>(codeLanguages));
        this.gfmAlerts = Collections.unmodifiableList(new ArrayList<>(gfmAlerts));
        this.frontmatterKeys = Collections.unmodifiableList(new ArrayList<>(frontmatterKeys));
        this.emojis = Collections.unmodifiableList(new ArrayList<>(emojis));

        List<CodeLanguageTag> tags = new ArrayList<>();
        Map<String, CodeLanguage> langMap = new LinkedHashMap<>();
        for (CodeLanguage lang : this.codeLanguages) {
            String idKey = lang.id.toLowerCase(Locale.ROOT);
            if (!langMap.containsKey(idKey)) {
                langMap.put(idKey, lang);
                tags.add(new CodeLanguageTag(lang.id, lang, true));
            }
            for (String alias : lang.aliases) {
                String aliasKey = alias.toLowerCase(Locale.ROOT);
                if (!langMap.containsKey(aliasKey)) {
                    langMap.put(aliasKey, lang);
                    tags.add(new CodeLanguageTag(alias, lang, false));
                }
            }
        }
        this.allCodeLanguageTags = Collections.unmodifiableList(tags);
        this.codeLanguageByTag = Collections.unmodifiableMap(langMap);

        Map<String, GfmAlert> alertMap = new LinkedHashMap<>(this.gfmAlerts.size());
        for (GfmAlert alert : this.gfmAlerts) {
            alertMap.put(alert.id.toLowerCase(Locale.ROOT), alert);
        }
        this.gfmAlertById = Collections.unmodifiableMap(alertMap);

        Map<String, FrontmatterKey> fmMap = new LinkedHashMap<>(this.frontmatterKeys.size());
        for (FrontmatterKey fm : this.frontmatterKeys) {
            fmMap.put(fm.key.toLowerCase(Locale.ROOT), fm);
        }
        this.frontmatterKeyByName = Collections.unmodifiableMap(fmMap);

        Map<String, EmojiEntry> emojiMap = new LinkedHashMap<>(this.emojis.size());
        for (EmojiEntry emoji : this.emojis) {
            emojiMap.put(emoji.shortcode.toLowerCase(Locale.ROOT), emoji);
        }
        this.emojiByShortcode = Collections.unmodifiableMap(emojiMap);
    }

    public boolean isEmpty() {
        return codeLanguages.isEmpty() && gfmAlerts.isEmpty()
                && frontmatterKeys.isEmpty() && emojis.isEmpty();
    }

    /** Returns an ordered list of canonical IDs and aliases for fenced code-block autocomplete. */
    @NonNull
    public List<CodeLanguageTag> getAllCodeLanguageTags() {
        return allCodeLanguageTags;
    }

    /** Looks up a fenced code-block language by canonical ID or alias (case-insensitive). */
    @Nullable
    public CodeLanguage findCodeLanguage(@Nullable String tag) {
        if (tag == null || tag.isEmpty()) {
            return null;
        }
        return codeLanguageByTag.get(tag.trim().toLowerCase(Locale.ROOT));
    }

    @Nullable
    public GfmAlert findGfmAlert(@Nullable String id) {
        if (id == null || id.isEmpty()) {
            return null;
        }
        return gfmAlertById.get(id.trim().toLowerCase(Locale.ROOT));
    }

    @Nullable
    public FrontmatterKey findFrontmatterKey(@Nullable String key) {
        if (key == null || key.isEmpty()) {
            return null;
        }
        return frontmatterKeyByName.get(key.trim().toLowerCase(Locale.ROOT));
    }

    /** Looks up an emoji entry by shortcode, stripping optional surrounding colons. */
    @Nullable
    public EmojiEntry findEmoji(@Nullable String shortcode) {
        if (shortcode == null || shortcode.isEmpty()) {
            return null;
        }
        String normalized = shortcode.trim();
        if (normalized.startsWith(":")) {
            normalized = normalized.substring(1);
        }
        if (normalized.endsWith(":")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        if (normalized.isEmpty()) {
            return null;
        }
        return emojiByShortcode.get(normalized.toLowerCase(Locale.ROOT));
    }

    @NonNull
    public static String formatCodeLanguageMarkdown(@NonNull CodeLanguage lang, @Nullable String matchedTag) {
        StringBuilder sb = new StringBuilder();
        sb.append("### ").append(lang.name);
        if (matchedTag != null && !matchedTag.isEmpty() && !matchedTag.equalsIgnoreCase(lang.id)) {
            sb.append(" (`").append(matchedTag).append("` -> `").append(lang.id).append("`)");
        }
        sb.append("\n\n").append(lang.description);
        if (!lang.aliases.isEmpty()) {
            sb.append("\n\n**Aliases:** ");
            for (int i = 0; i < lang.aliases.size(); i++) {
                if (i > 0) sb.append(", ");
                sb.append('`').append(lang.aliases.get(i)).append('`');
            }
        }
        return sb.toString();
    }

    @NonNull
    public static String formatGfmAlertMarkdown(@NonNull GfmAlert alert) {
        return "### " + alert.title + " Alert (`[!" + alert.id + "]`)\n\n" + alert.description;
    }

    @NonNull
    public static String formatFrontmatterKeyMarkdown(@NonNull FrontmatterKey fm) {
        StringBuilder sb = new StringBuilder();
        sb.append("### `").append(fm.key).append("`\n\n");
        sb.append(fm.description).append("\n\n");
        sb.append("**Type:** `").append(fm.type).append('`');
        return sb.toString();
    }

    @NonNull
    public static String formatEmojiMarkdown(@NonNull EmojiEntry emoji) {
        return "### " + emoji.glyph + " `:" + emoji.shortcode + ":`\n\n" + emoji.description;
    }

    @NonNull
    public static MarkdownSpec fromJson(@Nullable String json) {
        if (json == null || json.trim().isEmpty()) {
            return EMPTY;
        }
        try {
            JSONObject root = new JSONObject(json);
            int version = root.optInt("version", 0);

            List<CodeLanguage> langs = parseCodeLanguages(root.optJSONArray("codeLanguages"));
            List<GfmAlert> alerts = parseGfmAlerts(root.optJSONArray("gfmAlerts"));
            List<FrontmatterKey> frontmatter = parseFrontmatterKeys(root.optJSONArray("frontmatterKeys"));
            List<EmojiEntry> emojis = parseEmojis(root.optJSONArray("emojis"));

            return new MarkdownSpec(version, langs, alerts, frontmatter, emojis);
        } catch (Exception e) {
            IdeLogger.Global.w(TAG, "Failed to parse markdown.json", e);
            return EMPTY;
        }
    }

    private static List<CodeLanguage> parseCodeLanguages(@Nullable JSONArray arr) {
        if (arr == null || arr.length() == 0) {
            return Collections.emptyList();
        }
        List<CodeLanguage> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) continue;
            String id = obj.optString("id", "").trim();
            if (id.isEmpty()) continue;
            String name = obj.optString("name", id).trim();
            String description = obj.optString("description", "").trim();
            List<String> aliases = readStringList(obj.optJSONArray("aliases"));
            out.add(new CodeLanguage(id, aliases, name, description));
        }
        return out;
    }

    private static List<GfmAlert> parseGfmAlerts(@Nullable JSONArray arr) {
        if (arr == null || arr.length() == 0) {
            return Collections.emptyList();
        }
        List<GfmAlert> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) continue;
            String id = obj.optString("id", "").trim();
            if (id.isEmpty()) continue;
            String title = obj.optString("title", id).trim();
            String description = obj.optString("description", "").trim();
            out.add(new GfmAlert(id, title, description));
        }
        return out;
    }

    private static List<FrontmatterKey> parseFrontmatterKeys(@Nullable JSONArray arr) {
        if (arr == null || arr.length() == 0) {
            return Collections.emptyList();
        }
        List<FrontmatterKey> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) continue;
            String key = obj.optString("key", "").trim();
            if (key.isEmpty()) continue;
            String type = obj.optString("type", "string").trim();
            String description = obj.optString("description", "").trim();
            String insertText = obj.optString("insertText", key + ": $0");
            out.add(new FrontmatterKey(key, type, description, insertText));
        }
        return out;
    }

    private static List<EmojiEntry> parseEmojis(@Nullable JSONArray arr) {
        if (arr == null || arr.length() == 0) {
            return Collections.emptyList();
        }
        List<EmojiEntry> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) continue;
            String shortcode = obj.optString("shortcode", "").trim();
            String glyph = obj.optString("glyph", "");
            if (shortcode.isEmpty() || glyph.isEmpty()) continue;
            String description = obj.optString("description", "").trim();
            out.add(new EmojiEntry(shortcode, glyph, description));
        }
        return out;
    }

    private static List<String> readStringList(@Nullable JSONArray arr) {
        if (arr == null || arr.length() == 0) {
            return Collections.emptyList();
        }
        List<String> list = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            String value = arr.optString(i, "").trim();
            if (!value.isEmpty()) {
                list.add(value);
            }
        }
        return list;
    }
}
