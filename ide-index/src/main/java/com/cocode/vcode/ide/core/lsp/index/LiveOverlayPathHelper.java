package com.cocode.vcode.ide.core.lsp.index;

import com.cocode.vcode.ide.core.lsp.SymbolEntry;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure-Java path canonicalization, directory boundary checks, and two-phase rename
 * migration helpers for {@link LiveOverlayIndex}.
 */
final class LiveOverlayPathHelper {

    private LiveOverlayPathHelper() {
    }

    /**
     * Two-phase path migration safe against case-only renames (e.g. {@code math.js -> Math.js}).
     */
    static void remapOnPathRenamed(@NonNull LiveOverlayIndex live,
                                   @NonNull String oldAbs, @NonNull String newAbs,
                                   @NonNull String oldCanon, @NonNull String newCanon,
                                   @Nullable String projectRoot,
                                   @NonNull DocumentStore docStore) {
        remapDocs(live, oldAbs, newAbs, oldCanon, newCanon, docStore);
        remapFileSymbols(live, oldAbs, newAbs, oldCanon, newCanon);

        live.invertedIndex.removeDirectory(oldAbs);
        if (!oldCanon.equals(oldAbs)) live.invertedIndex.removeDirectory(oldCanon);

        remapEntries(live.persistentRecords, oldAbs, newAbs, oldCanon, newCanon);
        remapEntries(live.parseResults, oldAbs, newAbs, oldCanon, newCanon);
        remapEntries(live.exportTables, oldAbs, newAbs, oldCanon, newCanon);
        remapEntries(live.fileClassMembers, oldAbs, newAbs, oldCanon, newCanon);
        remapEntries(live.fileCssClasses, oldAbs, newAbs, oldCanon, newCanon);
        remapEntries(live.fileCssIds, oldAbs, newAbs, oldCanon, newCanon);
        remapEntries(live.fileHtmlClasses, oldAbs, newAbs, oldCanon, newCanon);
        remapEntries(live.fileHtmlIds, oldAbs, newAbs, oldCanon, newCanon);
        remapEntries(live.fileCssVariables, oldAbs, newAbs, oldCanon, newCanon);
        remapEntries(live.fileJsSymbols, oldAbs, newAbs, oldCanon, newCanon);
        remapEntries(live.docExtractedHashes, oldAbs, newAbs, oldCanon, newCanon);

        remapIndexedEntriesMap(live.fileJsGlobals, oldAbs, newAbs, oldCanon, newCanon, projectRoot);
        remapIndexedEntriesMap(live.fileLiveIndexEntries, oldAbs, newAbs, oldCanon, newCanon, projectRoot);
        remapExportsMap(live, oldAbs, newAbs, oldCanon, newCanon, projectRoot);
    }

    private static void remapDocs(LiveOverlayIndex live, String oldAbs, String newAbs,
                                  String oldCanon, String newCanon, DocumentStore docStore) {
        List<String> keys = collectMatchedKeys(live.documents.keySet(), oldAbs, newAbs, oldCanon, newCanon);
        Map<String, TextSnapshot> migrated = new LinkedHashMap<>();
        for (String oldKey : keys) {
            TextSnapshot oldDoc = live.documents.remove(oldKey);
            if (oldDoc != null) {
                String newKey = remapKey(oldKey, oldAbs, newAbs, oldCanon, newCanon);
                if (newKey != null) {
                    TextSnapshot fresh = docStore.getSnapshot(newKey);
                    migrated.put(newKey, fresh != null ? fresh : new TextSnapshot(
                            newKey, oldDoc.getVersion(), oldDoc.getLanguageId(), oldDoc.getText(), oldDoc.getOffsetIndexCache()));
                }
            }
        }
        live.documents.putAll(migrated);
    }

    private static void remapFileSymbols(LiveOverlayIndex live, String oldAbs, String newAbs,
                                         String oldCanon, String newCanon) {
        List<String> keys = collectMatchedKeys(live.fileSymbols.keySet(), oldAbs, newAbs, oldCanon, newCanon);
        Map<String, List<SymbolEntry>> migrated = new LinkedHashMap<>();
        for (String oldKey : keys) {
            List<SymbolEntry> symbols = live.fileSymbols.remove(oldKey);
            live.invertedIndex.removeFile(oldKey);
            if (symbols != null) {
                String newKey = remapKey(oldKey, oldAbs, newAbs, oldCanon, newCanon);
                if (newKey != null) {
                    List<SymbolEntry> remapped = new ArrayList<>(symbols.size());
                    for (SymbolEntry se : symbols) {
                        remapped.add(new SymbolEntry(se.name, newKey, se.range, se.kind, se.detail));
                    }
                    migrated.put(newKey, remapped);
                }
            }
        }
        for (Map.Entry<String, List<SymbolEntry>> entry : migrated.entrySet()) {
            live.fileSymbols.put(entry.getKey(), entry.getValue());
            live.invertedIndex.indexFile(entry.getKey(), entry.getValue());
        }
    }

    private static void remapIndexedEntriesMap(Map<String, List<IndexSymbolEntry>> map, String oldAbs, String newAbs,
                                               String oldCanon, String newCanon, @Nullable String projectRoot) {
        List<String> keys = collectMatchedKeys(map.keySet(), oldAbs, newAbs, oldCanon, newCanon);
        Map<String, List<IndexSymbolEntry>> migrated = new LinkedHashMap<>();
        for (String oldKey : keys) {
            List<IndexSymbolEntry> list = map.remove(oldKey);
            if (list != null) {
                String newKey = remapKey(oldKey, oldAbs, newAbs, oldCanon, newCanon);
                if (newKey != null) {
                    String oldRel = relForPath(stripFileScheme(oldKey), projectRoot);
                    String newRel = relForPath(stripFileScheme(newKey), projectRoot);
                    List<IndexSymbolEntry> remapped = new ArrayList<>(list.size());
                    for (IndexSymbolEntry entry : list) {
                        remapped.add(new IndexSymbolEntry(
                                rewriteIndexSymbolKey(entry.getKey(), oldRel, newRel),
                                entry.getName(), entry.getKind(), entry.getFlags(),
                                entry.getFileId(), entry.getLine(), entry.getDetail(), entry.getDocSummary()));
                    }
                    migrated.put(newKey, Collections.unmodifiableList(remapped));
                }
            }
        }
        map.putAll(migrated);
    }

    private static void remapExportsMap(LiveOverlayIndex live, String oldAbs, String newAbs,
                                        String oldCanon, String newCanon, @Nullable String projectRoot) {
        List<String> keys = collectMatchedKeys(live.jsFileExports.keySet(), oldAbs, newAbs, oldCanon, newCanon);
        Map<String, List<CompletionItem>> migrated = new LinkedHashMap<>();
        for (String oldKey : keys) {
            List<CompletionItem> exports = live.jsFileExports.remove(oldKey);
            if (exports != null) {
                String newKey = remapKey(oldKey, oldAbs, newAbs, oldCanon, newCanon);
                if (newKey != null) {
                    String oldRel = relForPath(stripFileScheme(oldKey), projectRoot);
                    String newRel = relForPath(stripFileScheme(newKey), projectRoot);
                    for (CompletionItem item : exports) {
                        if (item.getAutoImportPath() != null) {
                            String autoImport = item.getAutoImportPath().replace('\\', '/');
                            if (autoImport.equals(oldRel)) item.setAutoImportPath(newRel);
                            else if (autoImport.startsWith(oldRel + "/")) {
                                item.setAutoImportPath(newRel + autoImport.substring(oldRel.length()));
                            }
                        }
                        if (item.getDetail() != null && item.getDetail().contains(oldRel)) {
                            item.setDetail(item.getDetail().replace(oldRel, newRel));
                        }
                    }
                    migrated.put(newKey, exports);
                }
            }
        }
        live.jsFileExports.putAll(migrated);
    }

    static <V> void remapEntries(Map<String, V> map, String oldAbs, String newAbs, String oldCanon, String newCanon) {
        if (map == null || map.isEmpty()) return;
        List<String> matched = collectMatchedKeys(map.keySet(), oldAbs, newAbs, oldCanon, newCanon);
        Map<String, V> migrated = new LinkedHashMap<>();
        for (String oldKey : matched) {
            V val = map.remove(oldKey);
            if (val != null) {
                String newKey = remapKey(oldKey, oldAbs, newAbs, oldCanon, newCanon);
                if (newKey != null) migrated.put(newKey, val);
            }
        }
        map.putAll(migrated);
    }

    private static List<String> collectMatchedKeys(Collection<String> keySet, String oldAbs, String newAbs,
                                                     String oldCanon, String newCanon) {
        List<String> matched = new ArrayList<>();
        for (String key : keySet) {
            if (remapKey(key, oldAbs, newAbs, oldCanon, newCanon) != null) matched.add(key);
        }
        return matched;
    }

    @Nullable
    static String remapKey(@Nullable String key, String oldAbs, String newAbs, String oldCanon, String newCanon) {
        if (key == null) return null;
        boolean isFileUri = key.startsWith("file://");
        String testKey = isFileUri ? key.substring(7) : key;
        String mapped = null;
        if (oldCanon != null && newCanon != null) mapped = computeMappedPath(testKey, oldCanon, newCanon);
        if (mapped == null && oldAbs != null && newAbs != null) mapped = computeMappedPath(testKey, oldAbs, newAbs);
        if (mapped == null && oldAbs != null && newAbs != null) mapped = computeMappedPath(key, oldAbs, newAbs);
        if (mapped == null) return null;
        if (isFileUri) return "file://" + mapped;
        if (!mapped.startsWith("content://")) {
            try { return new File(mapped).getAbsolutePath(); } catch (Exception ignored) {}
        }
        return mapped;
    }

    @Nullable
    private static String computeMappedPath(String key, String oldBase, String newBase) {
        if (key == null || oldBase == null || newBase == null) return null;
        String normKey = key.replace('\\', '/');
        String normOld = oldBase.replace('\\', '/');
        String normNew = newBase.replace('\\', '/');
        if (normOld.endsWith("/")) normOld = normOld.substring(0, normOld.length() - 1);
        if (normNew.endsWith("/")) normNew = normNew.substring(0, normNew.length() - 1);
        if (normKey.equals(normOld)) return normNew;
        String prefix = normOld + "/";
        return normKey.startsWith(prefix) ? normNew + "/" + normKey.substring(prefix.length()) : null;
    }

    static String rewriteIndexSymbolKey(String key, String oldRel, String newRel) {
        if (key == null || oldRel == null || newRel == null || key.isEmpty()) return key;
        String cleanOld = oldRel.replace('\\', '/');
        String cleanNew = newRel.replace('\\', '/');
        int hashIdx = key.indexOf('#');
        if (hashIdx >= 0) {
            String pathPart = key.substring(hashIdx + 1);
            if (pathPart.equals(cleanOld)) return key.substring(0, hashIdx + 1) + cleanNew;
            if (pathPart.startsWith(cleanOld + "/")) return key.substring(0, hashIdx + 1) + cleanNew + pathPart.substring(cleanOld.length());
        }
        int oldRelIdx = key.indexOf(cleanOld + "#");
        if (oldRelIdx >= 0) return key.substring(0, oldRelIdx) + cleanNew + "#" + key.substring(oldRelIdx + cleanOld.length() + 1);
        int oldSlashIdx = key.indexOf(cleanOld + "/");
        if (oldSlashIdx >= 0) return key.substring(0, oldSlashIdx) + cleanNew + "/" + key.substring(oldSlashIdx + cleanOld.length() + 1);
        return key;
    }

    static void removeAllKeys(Map<String, ?> map, String... keys) {
        for (String k : keys) {
            if (k != null) map.remove(k);
        }
    }

    static <V> void putForAllPathKeys(Map<String, V> map, V value, String... keys) {
        for (String key : keys) {
            if (key != null && !key.isEmpty()) map.put(key, value);
        }
    }

    static <V> void purgeMapDirectoryEntries(Map<String, V> map, String dirPath, @Nullable String dirCanon, @Nullable String dirUriPrefix) {
        if (map == null || map.isEmpty()) return;
        List<String> toRemove = new ArrayList<>();
        for (String key : map.keySet()) {
            if (pathBelongsToDirectory(key, dirPath, dirCanon, dirUriPrefix)) toRemove.add(key);
        }
        for (String k : toRemove) map.remove(k);
    }

    static String relForPath(@NonNull String filePath, @Nullable String root) {
        return (root != null && !root.isEmpty())
                ? SegmentedSymbolStore.getRelativePath(new File(root), new File(filePath)).replace('\\', '/')
                : new File(filePath).getName();
    }

    @Nullable
    static String canonicalize(@Nullable String uri) {
        if (uri == null) return null;
        String clean = stripFileScheme(uri);
        try {
            return new File(clean).getAbsolutePath();
        } catch (Exception e) {
            return clean;
        }
    }

    @Nullable
    static String canonicalizeFilePath(@Nullable File file) {
        if (file == null) return null;
        try {
            return file.getCanonicalPath();
        } catch (Exception ignored) {
            return file.getAbsolutePath();
        }
    }

    @Nullable
    static String normalizeCanonicalRoot(@Nullable String root) {
        if (root == null || root.isEmpty()) return null;
        try {
            return new File(root).getCanonicalPath();
        } catch (Exception ignored) {
            return root;
        }
    }

    static String stripFileScheme(@Nullable String uri) {
        return (uri != null && uri.startsWith("file://")) ? uri.substring(7) : uri;
    }

    static boolean belongsToProject(@Nullable String pathKey, @Nullable String root, @Nullable String canonRoot) {
        if (root == null || root.isEmpty()) return true;
        if (pathKey == null || pathKey.isEmpty()) return false;
        return pathBelongsToDirectory(pathKey, root, canonRoot, null);
    }

    static boolean pathBelongsToDirectory(@Nullable String key, @NonNull String dirPath,
                                          @Nullable String dirCanon, @Nullable String dirUriPrefix) {
        if (key == null) return false;
        if (dirUriPrefix != null && key.startsWith(dirUriPrefix)) return true;
        String norm = key.replace('\\', '/');
        String normDir = dirPath.replace('\\', '/');
        if (!normDir.endsWith("/")) normDir += "/";
        if (norm.startsWith(normDir) || norm.equals(normDir.substring(0, normDir.length() - 1))) return true;
        if (dirCanon != null) {
            String normCanon = dirCanon.replace('\\', '/');
            if (!normCanon.endsWith("/")) normCanon += "/";
            return norm.startsWith(normCanon) || norm.equals(normCanon.substring(0, normCanon.length() - 1));
        }
        return false;
    }
}
