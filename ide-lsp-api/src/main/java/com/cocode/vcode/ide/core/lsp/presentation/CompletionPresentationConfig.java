package com.cocode.vcode.ide.core.lsp.presentation;

import com.cocode.vcode.ide.core.completion.staticdata.StaticAssetReader;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import org.json.JSONObject;

import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Declarative presentation configuration loaded from {@code data/completion_presentation.json}.
 */
public final class CompletionPresentationConfig {

    public static final String ASSET_PATH = "data/completion_presentation.json";
    public static final int DEFAULT_MAX_INLINE_DETAIL_CHARS = 20;
    public static final int DEFAULT_MAX_DESCRIPTION_CHARS = 28;
    public static final String DEFAULT_AUTO_IMPORT_PREFIX = "+ ";

    private static volatile CompletionPresentationConfig instance;

    private final int version;
    private final int maxInlineDetailChars;
    private final int maxDescriptionChars;
    private final Map<String, String> kindLabels;
    private final String autoImportPrefix;
    private final boolean suppressWhenEqualsLabel;
    private final boolean loadedFromAsset;

    private CompletionPresentationConfig(int version,
                                         int maxInlineDetailChars,
                                         int maxDescriptionChars,
                                         @NonNull Map<String, String> kindLabels,
                                         @NonNull String autoImportPrefix,
                                         boolean suppressWhenEqualsLabel,
                                         boolean loadedFromAsset) {
        this.version = version;
        this.maxInlineDetailChars = Math.max(4, maxInlineDetailChars);
        this.maxDescriptionChars = Math.max(4, maxDescriptionChars);
        this.kindLabels = Collections.unmodifiableMap(new HashMap<>(kindLabels));
        this.autoImportPrefix = autoImportPrefix;
        this.suppressWhenEqualsLabel = suppressWhenEqualsLabel;
        this.loadedFromAsset = loadedFromAsset;
    }

    @NonNull
    public static CompletionPresentationConfig getInstance() {
        CompletionPresentationConfig current = instance;
        if (current != null && current.loadedFromAsset && !StaticAssetReader.hasAssetOverride(ASSET_PATH)) {
            return current;
        }
        synchronized (CompletionPresentationConfig.class) {
            current = instance;
            boolean hasProviderOrOverride =
                    StaticAssetReader.getAssetProvider() != null || StaticAssetReader.hasAssetOverride(ASSET_PATH);
            if (current == null || (!current.loadedFromAsset && hasProviderOrOverride)) {
                current = loadFromAssets();
                instance = current;
            } else if (StaticAssetReader.hasAssetOverride(ASSET_PATH)) {
                current = loadFromAssets();
                instance = current;
            }
            return current;
        }
    }

    public static synchronized void reloadForTest() {
        instance = loadFromAssets();
    }

    public static synchronized void resetForTest() {
        instance = null;
    }

    @NonNull
    private static CompletionPresentationConfig loadFromAssets() {
        String raw = StaticAssetReader.readAsset(ASSET_PATH);
        if (raw == null || raw.trim().isEmpty()) {
            return createDefaults();
        }
        return parse(raw);
    }

    @NonNull
    public static CompletionPresentationConfig parse(@Nullable String jsonText) {
        if (jsonText == null || jsonText.trim().isEmpty()) {
            return createDefaults();
        }
        try {
            JSONObject root = new JSONObject(jsonText);
            int version = root.optInt("version", 1);
            JSONObject limits = root.optJSONObject("limits");
            int maxInline = limits != null
                    ? limits.optInt("maxInlineDetailChars", DEFAULT_MAX_INLINE_DETAIL_CHARS)
                    : DEFAULT_MAX_INLINE_DETAIL_CHARS;
            int maxDesc = limits != null
                    ? limits.optInt("maxDescriptionChars", DEFAULT_MAX_DESCRIPTION_CHARS)
                    : DEFAULT_MAX_DESCRIPTION_CHARS;

            Map<String, String> labels = new HashMap<>();
            JSONObject kindObj = root.optJSONObject("kindLabels");
            if (kindObj != null) {
                Iterator<String> keys = kindObj.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    String val = kindObj.optString(key, "");
                    if (!val.isEmpty()) {
                        labels.put(key, val);
                    }
                }
            }
            String autoImportPrefix = root.optString("autoImportPrefix", DEFAULT_AUTO_IMPORT_PREFIX);
            boolean suppressEqual = root.optBoolean("suppressWhenEqualsLabel", true);
            return new CompletionPresentationConfig(
                    version, maxInline, maxDesc, labels, autoImportPrefix, suppressEqual, true);
        } catch (Exception ignored) {
            return createDefaults();
        }
    }

    @NonNull
    public static CompletionPresentationConfig createDefaults() {
        return new CompletionPresentationConfig(
                1,
                DEFAULT_MAX_INLINE_DETAIL_CHARS,
                DEFAULT_MAX_DESCRIPTION_CHARS,
                Collections.emptyMap(),
                DEFAULT_AUTO_IMPORT_PREFIX,
                true,
                false
        );
    }

    public boolean isLoadedFromAsset() {
        return loadedFromAsset;
    }

    public int getVersion() {
        return version;
    }

    public int getMaxInlineDetailChars() {
        return maxInlineDetailChars;
    }

    public int getMaxDescriptionChars() {
        return maxDescriptionChars;
    }

    @NonNull
    public Map<String, String> getKindLabels() {
        return kindLabels;
    }

    @NonNull
    public String getKindLabel(@Nullable String kindKey) {
        if (kindKey == null || kindKey.isEmpty()) {
            return "";
        }
        String mapped = kindLabels.get(kindKey);
        if (mapped != null) {
            return mapped;
        }
        int dot = kindKey.lastIndexOf('.');
        return (dot >= 0 && dot + 1 < kindKey.length()) ? kindKey.substring(dot + 1) : kindKey;
    }

    @NonNull
    public String getAutoImportPrefix() {
        return autoImportPrefix;
    }

    public boolean isSuppressWhenEqualsLabel() {
        return suppressWhenEqualsLabel;
    }
}
