package com.cocode.vcode.ide.core.snippet;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import com.cocode.vcode.ide.core.model.CompletionItem;
import com.cocode.vcode.ide.core.completion.staticdata.StaticAssetReader;
import com.cocode.vcode.ide.utils.ExecutorProvider;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Centralized on-demand loader and binary serialization registry for official TextMate snippets.
 * Supports lazy loading, compact binary caching on disk (.bin) with sub-2ms deserialization,
 * and prefix matching for editor completions.
 */
public class TextMateSnippetRegistry {

    private static final int BINARY_MAGIC = 0x544D534E; // "TMSN"
    private static final int BINARY_VERSION = 3;

    private static final TextMateSnippetRegistry INSTANCE = new TextMateSnippetRegistry();

    public static TextMateSnippetRegistry getInstance() {
        return INSTANCE;
    }

    private final ConcurrentHashMap<String, List<TextMateSnippet>> snippetMap = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, List<CompletionItem>> completionItemMap = new ConcurrentHashMap<>();

    private TextMateSnippetRegistry() {
    }

    /**
     * Resolves the list of {@link TextMateSnippet} definitions for the given language.
     * Uses in-memory cache, falls back to fast binary cache deserialization, and finally
     * parses official JSON assets on demand.
     */
    @NonNull
    public List<TextMateSnippet> getSnippets(@Nullable String languageId) {
        if (languageId == null || languageId.isEmpty()) {
            return Collections.emptyList();
        }

        String lang = normalizeLanguageId(languageId);
        List<TextMateSnippet> existing = snippetMap.get(lang);
        if (existing != null) {
            return existing;
        }

        synchronized (this) {
            existing = snippetMap.get(lang);
            if (existing != null) {
                return existing;
            }

            List<TextMateSnippet> loaded = loadFromBinaryCache(lang);
            if (loaded == null || loaded.isEmpty()) {
                loaded = loadFromJsonAsset(lang);
                if (!loaded.isEmpty()) {
                    persistToBinaryCacheAsync(lang, loaded);
                }
            }

            List<TextMateSnippet> unmodifiable = Collections.unmodifiableList(loaded);
            snippetMap.put(lang, unmodifiable);
            return unmodifiable;
        }
    }

    /**
     * Returns editor {@link CompletionItem} instances for all snippets belonging to the language.
     */
    @NonNull
    public List<CompletionItem> getSnippetCompletionItems(@Nullable String languageId) {
        if (languageId == null || languageId.isEmpty()) {
            return Collections.emptyList();
        }

        String lang = normalizeLanguageId(languageId);
        List<CompletionItem> cachedItems = completionItemMap.get(lang);
        if (cachedItems != null) {
            return cachedItems;
        }

        List<TextMateSnippet> snippets = getSnippets(lang);
        List<CompletionItem> items = new ArrayList<>(snippets.size());
        for (TextMateSnippet s : snippets) {
            items.add(s.toCompletionItem());
        }

        List<CompletionItem> unmodifiable = Collections.unmodifiableList(items);
        completionItemMap.put(lang, unmodifiable);
        return unmodifiable;
    }

    /**
     * Returns completion items for snippets whose trigger prefix starts with the typed query.
     */
    @NonNull
    public List<CompletionItem> getMatchingSnippets(@Nullable String languageId, @Nullable String prefix) {
        List<CompletionItem> allItems = getSnippetCompletionItems(languageId);
        if (allItems.isEmpty() || prefix == null || prefix.isEmpty()) {
            return allItems;
        }

        String query = prefix.toLowerCase(Locale.US);
        List<CompletionItem> matched = new ArrayList<>();
        for (CompletionItem item : allItems) {
            boolean labelMatch = item.getLabel() != null && item.getLabel().toLowerCase(Locale.US).startsWith(query);
            boolean filterMatch = item.getFilterText() != null && item.getFilterText().toLowerCase(Locale.US).startsWith(query);
            if (labelMatch || filterMatch) {
                matched.add(item);
            }
        }
        return matched;
    }

    @Nullable
    private List<TextMateSnippet> loadFromBinaryCache(@NonNull String language) {
        File cacheFile = getBinaryCacheFile(language);
        if (cacheFile == null || !cacheFile.exists() || cacheFile.length() < 12) {
            return null;
        }

        try (DataInputStream dis = new DataInputStream(new BufferedInputStream(new FileInputStream(cacheFile)))) {
            int magic = dis.readInt();
            int version = dis.readInt();
            if (magic != BINARY_MAGIC || version != BINARY_VERSION) {
                return null;
            }

            int count = dis.readInt();
            List<TextMateSnippet> list = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                String name = dis.readUTF();
                String prefix = dis.readUTF();
                String body = dis.readUTF();
                String desc = dis.readUTF();
                String scope = dis.readUTF();
                list.add(new TextMateSnippet(name, prefix, body, desc, scope.isEmpty() ? null : scope));
            }
            return list;
        } catch (Exception ignored) {
            // If binary cache read encounters corruption, delete cache and rebuild from JSON
            if (cacheFile.exists()) {
                cacheFile.delete();
            }
            return null;
        }
    }

    private void persistToBinaryCacheAsync(@NonNull String language, @NonNull List<TextMateSnippet> snippets) {
        File cacheFile = getBinaryCacheFile(language);
        if (cacheFile == null) return;

        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                File parent = cacheFile.getParentFile();
                if (parent != null && !parent.exists()) {
                    parent.mkdirs();
                }
                File tempFile = new File(cacheFile.getAbsolutePath() + ".tmp");
                try (DataOutputStream dos = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tempFile)))) {
                    dos.writeInt(BINARY_MAGIC);
                    dos.writeInt(BINARY_VERSION);
                    dos.writeInt(snippets.size());
                    for (TextMateSnippet s : snippets) {
                        dos.writeUTF(s.getName());
                        dos.writeUTF(s.getPrefix());
                        dos.writeUTF(s.getBody());
                        dos.writeUTF(s.getDescription());
                        dos.writeUTF(s.getScope() != null ? s.getScope() : "");
                    }
                    dos.flush();
                }
                if (tempFile.exists()) {
                    if (cacheFile.exists()) {
                        cacheFile.delete();
                    }
                    tempFile.renameTo(cacheFile);
                }
            } catch (Exception ignored) {
            }
        });
    }

    @NonNull
    private List<TextMateSnippet> loadFromJsonAsset(@NonNull String language) {
        String assetPath = "snippets/" + language + ".json";
        String json = StaticAssetReader.readAsset(assetPath);
        if (json == null || json.isEmpty()) {
            return Collections.emptyList();
        }

        List<TextMateSnippet> list = new ArrayList<>();
        try {
            JSONObject root = new JSONObject(json);
            Iterator<String> keys = root.keys();
            while (keys.hasNext()) {
                String name = keys.next();
                JSONObject entry = root.getJSONObject(name);

                // Prefix can be a single String or JSONArray
                List<String> prefixes = new ArrayList<>();
                Object prefixObj = entry.opt("prefix");
                if (prefixObj instanceof JSONArray) {
                    JSONArray arr = (JSONArray) prefixObj;
                    for (int i = 0; i < arr.length(); i++) {
                        prefixes.add(arr.getString(i));
                    }
                } else if (prefixObj != null) {
                    prefixes.add(prefixObj.toString());
                } else {
                    prefixes.add(name);
                }

                // Body can be a single String or JSONArray joined with newline
                String body;
                Object bodyObj = entry.opt("body");
                if (bodyObj instanceof JSONArray) {
                    JSONArray arr = (JSONArray) bodyObj;
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < arr.length(); i++) {
                        if (i > 0) sb.append('\n');
                        sb.append(arr.getString(i));
                    }
                    body = sb.toString();
                } else if (bodyObj != null) {
                    body = bodyObj.toString();
                } else {
                    body = "";
                }

                String description = entry.optString("description", name);
                String scope = entry.optString("scope", null);

                for (String p : prefixes) {
                    list.add(new TextMateSnippet(name, p, body, description, scope));
                }
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    @Nullable
    private File getBinaryCacheFile(@NonNull String language) {
        Context ctx = StaticAssetReader.getAppContext();
        if (ctx != null) {
            File dir = new File(ctx.getCacheDir(), "snippets");
            if (!dir.exists()) {
                dir.mkdirs();
            }
            return new File(dir, "v1_" + language + ".bin");
        }

        // JVM Unit test environment fallback
        File dir = new File("build/cache/snippets");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return new File(dir, "v1_" + language + ".bin");
    }

    @NonNull
    public static String normalizeLanguageId(@NonNull String languageId) {
        String lang = languageId.toLowerCase(Locale.US).trim();
        switch (lang) {
            case "js":
            case "javascript":
                return "javascript";
            case "ts":
            case "typescript":
                return "typescript";
            case "html":
            case "htm":
                return "html";
            case "css":
            case "scss":
            case "less":
                return "css";
            case "json":
                return "json";
            case "md":
            case "markdown":
                return "markdown";
            default:
                return lang;
        }
    }

    /**
     * Checks if a valid compiled binary cache file exists on disk for the given language.
     */
    public boolean hasBinaryCache(@NonNull String languageId) {
        File cacheFile = getBinaryCacheFile(normalizeLanguageId(languageId));
        return cacheFile != null && cacheFile.exists() && cacheFile.length() >= 12;
    }

    /**
     * Clears all in-memory snippet caches.
     */
    @VisibleForTesting
    public void clearCache() {
        snippetMap.clear();
        completionItemMap.clear();
    }
}

