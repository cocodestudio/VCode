package com.cocode.vcode.ide.core.lsp.index;

import com.cocode.vcode.ide.core.language.api.ExtractedFileSymbols;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.platform.PlatformFileOps;
import com.cocode.vcode.ide.core.platform.VfsUri;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Coordinates on-disk 8KB binary segment storage ({@link SegmentedSymbolStore}), catalog lifecycle,
 * delta persistence, rename re-indexing, and unified {@link LanguageHub#extractIndexSymbols} calls.
 */
public final class SegmentedDiskIndex {

    public interface OnFileExtractedCallback {
        void onExtracted(@NonNull File file, @NonNull String relPath, int fileId, @NonNull ExtractedFileSymbols symbols);
    }

    private final Object storeLock = new Object();
    private volatile SegmentedSymbolStore segmentedStore;

    @Nullable
    public SegmentedSymbolStore getStore() {
        return segmentedStore;
    }

    public void setStore(@Nullable SegmentedSymbolStore store) {
        this.segmentedStore = store;
    }

    @Nullable
    public IndexCatalog getCatalog() {
        SegmentedSymbolStore store = this.segmentedStore;
        return store != null ? store.getCatalog() : null;
    }

    @Nullable
    public File getProjectRoot() {
        SegmentedSymbolStore store = this.segmentedStore;
        return store != null ? store.getProjectRoot() : null;
    }

    /**
     * Switches or initializes the active {@link SegmentedSymbolStore} for {@code rootDir},
     * closing any previous project store first so file channels are released immediately.
     */
    public boolean ensureStoreForRoot(@NonNull File rootDir) {
        synchronized (storeLock) {
            String newRootCanon = canonicalPathOrAbs(rootDir);
            SegmentedSymbolStore current = this.segmentedStore;
            File existingRoot = current != null ? current.getProjectRoot() : null;
            String existingCanon = existingRoot != null ? canonicalPathOrAbs(existingRoot) : null;
            boolean sameStoreRoot = current != null
                    && ((newRootCanon != null && newRootCanon.equals(existingCanon))
                    || (existingRoot != null && existingRoot.getAbsolutePath().equals(rootDir.getAbsolutePath())));
            if (!sameStoreRoot) {
                if (current != null) {
                    current.close();
                }
                this.segmentedStore = new SegmentedSymbolStore(rootDir);
                return true;
            }
            return false;
        }
    }

    public boolean isIndexUpToDate(@NonNull File rootDir, @NonNull List<File> candidateFiles) {
        SegmentedSymbolStore store = this.segmentedStore;
        return store != null && store.isIndexUpToDate(rootDir, candidateFiles);
    }

    public void addProgressListener(@Nullable IndexingProgressListener listener) {
        SegmentedSymbolStore store = this.segmentedStore;
        if (store != null && listener != null) {
            store.addProgressListener(listener);
        }
    }

    public void removeProgressListener(@Nullable IndexingProgressListener listener) {
        SegmentedSymbolStore store = this.segmentedStore;
        if (store != null && listener != null) {
            store.removeProgressListener(listener);
        }
    }

    public void indexFiles(@NonNull File rootDir,
                           @NonNull List<File> candidateFiles,
                           boolean silent,
                           @Nullable Predicate<File> liveDocLookup,
                           @Nullable OnFileExtractedCallback callback) {
        SegmentedSymbolStore store = this.segmentedStore;
        if (store == null) return;
        store.indexFiles(rootDir, candidateFiles, (file, relPath, fileId) -> {
            ExtractedFileSymbols extracted = extractFileWithLanguageHub(file, relPath);
            if (callback != null) {
                callback.onExtracted(file, relPath, fileId, extracted);
            }
            return extracted.entriesWithFileId(fileId);
        }, silent);
    }

    public void indexDirtyFiles(@NonNull File rootDir,
                                @Nullable Collection<File> dirtyFiles,
                                @Nullable Collection<File> deletedFiles,
                                @Nullable OnFileExtractedCallback callback) {
        SegmentedSymbolStore store = this.segmentedStore;
        if (store == null) return;
        store.indexDirtyFiles(rootDir, dirtyFiles, deletedFiles, (file, relPath, fileId) -> {
            ExtractedFileSymbols extracted = extractFileWithLanguageHub(file, relPath);
            if (callback != null) {
                callback.onExtracted(file, relPath, fileId, extracted);
            }
            return extracted.entriesWithFileId(fileId);
        });
    }

    public void indexSingleFileSilently(@NonNull File rootDir,
                                        @NonNull File file,
                                        @Nullable OnFileExtractedCallback callback) {
        SegmentedSymbolStore store = this.segmentedStore;
        if (store == null) return;
        store.indexSingleFileSilently(rootDir, file, (f, relPath, fileId) -> {
            ExtractedFileSymbols extracted = extractFileWithLanguageHub(f, relPath);
            if (callback != null) {
                callback.onExtracted(f, relPath, fileId, extracted);
            }
            return extracted.entriesWithFileId(fileId);
        });
    }

    @NonNull
    public List<IndexSymbolEntry> extractSegmentSymbolsForFile(@NonNull File file,
                                                               @NonNull String relPath,
                                                               int fileId) {
        return extractFileWithLanguageHub(file, relPath).entriesWithFileId(fileId);
    }

    @NonNull
    public ExtractedFileSymbols extractFileWithLanguageHub(@NonNull File file, @NonNull String relPath) {
        if (!file.exists() || !file.isFile() || file.length() > 1024 * 1024) {
            return ExtractedFileSymbols.EMPTY;
        }
        String text;
        try {
            text = PlatformFileOps.readFile(file);
        } catch (Exception e) {
            return ExtractedFileSymbols.EMPTY;
        }
        if (text == null || text.isEmpty()) {
            return ExtractedFileSymbols.EMPTY;
        }
        String langId = FileType.fromFileName(file.getName()).getLspLanguageId();
        TextSnapshot snapshot = new TextSnapshot(file.getAbsolutePath(), 0, langId, text);
        return LanguageHub.getInstance().extractIndexSymbols(
                VfsUri.fromFile(file), relPath, snapshot, null);
    }

    @NonNull
    public List<IndexSymbolEntry> query(@NonNull SegmentSearchQuery query) {
        SegmentedSymbolStore store = this.segmentedStore;
        if (store == null) return Collections.emptyList();
        return store.query(query);
    }

    public void invalidateFile(@Nullable String projectRoot, @Nullable File file) {
        SegmentedSymbolStore store = this.segmentedStore;
        if (store == null || projectRoot == null || file == null) return;
        String rel = SegmentedSymbolStore.getRelativePath(new File(projectRoot), file);
        if (rel != null && !rel.isEmpty()) {
            store.invalidateFile(rel);
        }
    }

    public void invalidateDirectory(@Nullable String projectRoot, @Nullable File dir) {
        SegmentedSymbolStore store = this.segmentedStore;
        if (store == null || projectRoot == null || dir == null) return;
        String relDir = SegmentedSymbolStore.getRelativePath(new File(projectRoot), dir);
        if (relDir != null && !relDir.isEmpty()) {
            store.invalidateDirectory(relDir);
        }
    }

    public void onPathRenamed(@Nullable String projectRoot,
                              @NonNull File oldFile,
                              @NonNull File newFile,
                              @Nullable OnFileExtractedCallback callback) {
        SegmentedSymbolStore store = this.segmentedStore;
        if (store == null || projectRoot == null) return;
        File prFile = new File(projectRoot);
        String relOld = SegmentedSymbolStore.getRelativePath(prFile, oldFile);
        if (relOld != null && !relOld.isEmpty()) {
            if (oldFile.isDirectory()) {
                store.invalidateDirectory(relOld);
            } else {
                store.invalidateFile(relOld);
            }
        }

        List<File> filesToIndex = new ArrayList<>();
        if (newFile.exists()) {
            if (newFile.isDirectory()) {
                collectSupportedFilesForSegment(newFile, filesToIndex);
            } else if (isSupportedSegmentFile(newFile)) {
                filesToIndex.add(newFile);
            }
        }
        if (!filesToIndex.isEmpty()) {
            indexDirtyFiles(prFile, filesToIndex, null, callback);
        }
    }

    public void cleanStrayTmpFiles(@NonNull File cacheDir) {
        if (!cacheDir.exists() || !cacheDir.isDirectory()) return;
        File[] tmpFiles = cacheDir.listFiles((dir, name) -> name.endsWith(".tmp"));
        if (tmpFiles != null) {
            for (File tmp : tmpFiles) {
                tmp.delete();
            }
        }
    }

    public void close() {
        SegmentedSymbolStore store;
        synchronized (storeLock) {
            store = this.segmentedStore;
            this.segmentedStore = null;
        }
        if (store != null) {
            store.close();
        }
    }

    public static boolean isSupportedSegmentFile(@NonNull File file) {
        String name = file.getName().toLowerCase(Locale.US);
        return name.endsWith(".js") || name.endsWith(".ts") || name.endsWith(".jsx")
                || name.endsWith(".tsx") || name.endsWith(".mjs") || name.endsWith(".css")
                || name.endsWith(".scss") || name.endsWith(".html") || name.endsWith(".htm");
    }

    public static void collectSupportedFilesForSegment(@NonNull File dir, @NonNull List<File> out) {
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (child.isDirectory()) {
                String name = child.getName();
                if (!".git".equals(name) && !"node_modules".equals(name) && !".vcode".equals(name)) {
                    collectSupportedFilesForSegment(child, out);
                }
            } else if (isSupportedSegmentFile(child)) {
                out.add(child);
            }
        }
    }

    @Nullable
    private static String canonicalPathOrAbs(@NonNull File file) {
        try {
            return file.getCanonicalPath();
        } catch (Exception ignored) {
            return file.getAbsolutePath();
        }
    }
}
