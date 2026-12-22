package com.cocode.vcode.ide.core.lsp.index;

import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.platform.WorkspaceStoragePaths;
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Segmented symbol store for workspace indexing with on-disk binary segments
 * and bounded LRU block caching.
 */
public class SegmentedSymbolStore {

    public static final int MAX_ACTIVE_SEGMENTS = 16;

    private final File projectRoot;
    private final File cacheDir;
    private final File catalogFile;
    private final BoundedBlockCache blockCache;
    private final IndexCatalog catalog;
    private final Map<Integer, SegmentReader> segmentReaders = new HashMap<>();
    private final List<IndexingProgressListener> listeners = new CopyOnWriteArrayList<>();
    private final Object indexLock = new Object();
    private final AtomicBoolean isCompacting = new AtomicBoolean(false);
    private final Set<Integer> pinnedCompactingSegments = ConcurrentHashMap.newKeySet();
    private volatile boolean closed = false;
    volatile Runnable onCompactionBeforeCommitForTest = null;

    public interface SymbolExtractor {
        List<IndexSymbolEntry> extractSymbols(File file, String relativePath, int fileId);
    }

    public SegmentedSymbolStore(File projectRoot) {
        this(projectRoot, new BoundedBlockCache());
    }

    public SegmentedSymbolStore(File projectRoot, BoundedBlockCache blockCache) {
        this.projectRoot = projectRoot;
        this.cacheDir = WorkspaceStoragePaths.symbolStoreDir(projectRoot);
        if (!cacheDir.exists()) {
            cacheDir.mkdirs();
        }
        this.catalogFile = new File(cacheDir, "catalog.bin");
        this.blockCache = blockCache != null ? blockCache : new BoundedBlockCache();
        this.catalog = IndexCatalog.load(catalogFile);
        openExistingSegments();
    }

    public File getProjectRoot() {
        return projectRoot;
    }

    public IndexCatalog getCatalog() {
        return catalog;
    }

    private void openExistingSegments() {
        synchronized (indexLock) {
            // 1. Clean up stray temporary files (.tmp) left behind by aborted writes or crashes
            File[] tmpFiles = cacheDir.listFiles((dir, name) -> name.endsWith(".tmp"));
            if (tmpFiles != null) {
                for (File tmp : tmpFiles) {
                    tmp.delete();
                }
            }
            File parentCache = cacheDir.getParentFile();
            if (parentCache != null && parentCache.exists()) {
                File[] parentTmp = parentCache.listFiles((dir, name) -> name.endsWith(".tmp"));
                if (parentTmp != null) {
                    for (File tmp : parentTmp) {
                        tmp.delete();
                    }
                }
            }

            File[] files = cacheDir.listFiles((dir, name) -> name.startsWith("seg_") && name.endsWith(".bin"));
            if (files == null) return;

            Set<Integer> activeSegmentIds = catalog.getTrackedSegmentIds();

            // 2. If the catalog tracks no files (e.g. empty or reset catalog), any existing seg_*.bin is an orphan
            if (activeSegmentIds.isEmpty()) {
                for (File f : files) {
                    f.delete();
                }
                return;
            }

            // 3. Purge orphan segments not referenced by the catalog, and open active segments
            for (File f : files) {
                int segId = parseSegmentId(f.getName());
                if (segId <= 0 || !activeSegmentIds.contains(segId)) {
                    f.delete(); // Delete orphan segment dumped or abandoned by prior compaction/crash
                    continue;
                }
                try {
                    SegmentReader reader = new SegmentReader(f, blockCache);
                    segmentReaders.put(reader.getSegmentId(), reader);
                } catch (IOException e) {
                    // Segment corrupted on disk; delete corrupt file
                    f.delete();
                }
            }

            // 4. If any tracked files in catalog reference missing/corrupt segments, prune them from catalog
            boolean catalogModified = false;
            for (String tracked : new ArrayList<>(catalog.getTrackedFiles())) {
                IndexCatalog.FileFingerprint fp = catalog.getFingerprint(tracked);
                if (fp != null && !segmentReaders.containsKey(fp.segmentId)) {
                    catalog.removeFile(tracked);
                    catalogModified = true;
                }
            }
            if (catalogModified) {
                try {
                    catalog.save(catalogFile);
                } catch (IOException ignored) {
                }
            }
        }
    }

    private static int parseSegmentId(String name) {
        if (name == null || !name.startsWith("seg_") || !name.endsWith(".bin")) return -1;
        try {
            String numStr = name.substring(4, name.length() - 4);
            return Integer.parseInt(numStr);
        } catch (Exception e) {
            return -1;
        }
    }

    public void addProgressListener(IndexingProgressListener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeProgressListener(IndexingProgressListener listener) {
        if (listener != null) {
            listeners.remove(listener);
        }
    }

    public void notifyIndexingStarted(int totalFiles) {
        for (IndexingProgressListener l : listeners) {
            try {
                l.onIndexingStarted(totalFiles);
            } catch (Exception ignored) {
            }
        }
    }

    public void notifyIndexingProgress(int processed, int total, String fileName) {
        for (IndexingProgressListener l : listeners) {
            try {
                l.onIndexingProgress(processed, total, fileName);
            } catch (Exception ignored) {
            }
        }
    }

    public void notifyIndexingCompleted(int totalSymbols, long durationMs) {
        for (IndexingProgressListener l : listeners) {
            try {
                l.onIndexingCompleted(totalSymbols, durationMs);
            } catch (Exception ignored) {
            }
        }
    }

    public void notifyIndexingError(Throwable error) {
        for (IndexingProgressListener l : listeners) {
            try {
                l.onIndexingError(error);
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * Checks if the index for candidate files is already completely up-to-date.
     * Returns true only if the project was already indexed and no files were modified, added, or deleted.
     */
    public boolean isIndexUpToDate(File projectRoot, List<File> candidateFiles) {
        synchronized (indexLock) {
            if (candidateFiles == null || candidateFiles.isEmpty()) {
                return true;
            }
            if (segmentReaders.isEmpty() || catalog.getTrackedFiles().isEmpty()) {
                return false; // Not indexed yet
            }
            if (catalog.getTrackedFiles().size() != candidateFiles.size()) {
                return false; // Files added or deleted
            }
            for (File file : candidateFiles) {
                String relPath = getRelativePath(projectRoot, file);
                if (!catalog.isFileUpToDate(file, relPath)) {
                    return false; // File modified or new
                }
            }
            return true;
        }
    }

    /**
     * Incrementally indexes candidate files using the provided symbol extractor.
     */
    public void indexFiles(File projectRoot, List<File> candidateFiles, SymbolExtractor extractor) {
        indexFiles(projectRoot, candidateFiles, extractor, false);
    }

    /**
     * Incrementally indexes candidate files using the provided symbol extractor, optionally suppressing UI progress notifications.
     */
    public void indexFiles(File projectRoot, List<File> candidateFiles, SymbolExtractor extractor, boolean silent) {
        if (candidateFiles == null || extractor == null) return;
        long startTime = System.currentTimeMillis();

        List<File> dirtyFiles = new ArrayList<>();
        Set<String> currentRelPaths = new HashSet<>();
        for (File file : candidateFiles) {
            String relPath = getRelativePath(projectRoot, file);
            currentRelPaths.add(relPath);
            if (!catalog.isFileUpToDate(file, relPath)) {
                dirtyFiles.add(file);
            }
        }

        // Prune deleted files from the catalog if candidates have changed
        boolean catalogPruned = false;
        synchronized (indexLock) {
            Set<Integer> affectedSegments = new HashSet<>();
            for (String tracked : new ArrayList<>(catalog.getTrackedFiles())) {
                if (!currentRelPaths.contains(tracked)) {
                    int prevSegId = catalog.removeFile(tracked);
                    if (prevSegId > 0) {
                        affectedSegments.add(prevSegId);
                    }
                    catalogPruned = true;
                }
            }
            if (!affectedSegments.isEmpty()) {
                releaseUnreferencedSegments(affectedSegments);
            }
            if (catalogPruned && dirtyFiles.isEmpty()) {
                try {
                    catalog.save(catalogFile);
                } catch (IOException ignored) {
                }
            }
        }

        // If no files are dirty, the index is already completely up to date. Do not show progress.
        if (dirtyFiles.isEmpty()) {
            return;
        }

        int totalDirty = dirtyFiles.size();
        if (!silent) {
            notifyIndexingStarted(totalDirty);
        }

        List<IndexSymbolEntry> dirtyEntries = new ArrayList<>();
        Map<String, File> processedDirtyFiles = new HashMap<>();
        int processedCount = 0;

        try {
            for (File file : dirtyFiles) {
                processedCount++;
                String relPath = getRelativePath(projectRoot, file);
                if (!silent) {
                    notifyIndexingProgress(processedCount, totalDirty, file.getName());
                }

                int fileId = catalog.getOrAssignFileId(relPath);
                List<IndexSymbolEntry> symbols = extractor.extractSymbols(file, relPath, fileId);
                if (symbols != null && !symbols.isEmpty()) {
                    dirtyEntries.addAll(symbols);
                }
                processedDirtyFiles.put(relPath, file);
            }

            if (!processedDirtyFiles.isEmpty()) {
                synchronized (indexLock) {
                    if (closed) return;
                    int segId = catalog.allocateNextSegmentId();
                    File segFile = new File(cacheDir, String.format(Locale.US, "seg_%04d.bin", segId));

                    SegmentWriter.writeSegment(segFile, segId, dirtyEntries);

                    SegmentReader newReader = new SegmentReader(segFile, blockCache);
                    segmentReaders.put(segId, newReader);

                    Set<Integer> affectedSegments = new HashSet<>();
                    for (Map.Entry<String, File> entry : processedDirtyFiles.entrySet()) {
                        int prevSegId = catalog.recordFile(entry.getKey(), entry.getValue(), segId);
                        if (prevSegId > 0 && prevSegId != segId) {
                            affectedSegments.add(prevSegId);
                        }
                    }
                    releaseUnreferencedSegments(affectedSegments);
                    catalog.save(catalogFile);

                    // Trigger background compaction when active segments exceed 16
                    if (segmentReaders.size() > MAX_ACTIVE_SEGMENTS) {
                        triggerBackgroundCompaction();
                    }
                }
            }

            if (!silent) {
                int totalSymbols = getTotalIndexedSymbolsCount();
                long duration = System.currentTimeMillis() - startTime;
                notifyIndexingCompleted(totalSymbols, duration);
            }
        } catch (Throwable t) {
            if (!silent) {
                notifyIndexingError(t);
            }
        }
    }

    /**
     * Incrementally indexes only the specified dirty or modified files and removes deleted files
     * from the catalog, avoiding any directory traversals or stat calls on unchanged project files.
     */
    public void indexDirtyFiles(File projectRoot, Collection<File> dirtyFiles, Collection<File> deletedFiles, SymbolExtractor extractor) {
        if (closed || projectRoot == null || extractor == null) return;
        synchronized (indexLock) {
            if (closed) return;
            boolean catalogModified = false;
            Set<Integer> affectedSegments = new HashSet<>();
            if (deletedFiles != null && !deletedFiles.isEmpty()) {
                for (File deleted : deletedFiles) {
                    if (deleted != null) {
                        String relPath = getRelativePath(projectRoot, deleted);
                        if (relPath != null) {
                            int prevSegId = catalog.removeFile(relPath);
                            if (prevSegId > 0) {
                                affectedSegments.add(prevSegId);
                            }
                            catalogModified = true;
                        }
                    }
                }
            }

            List<File> actuallyDirty = new ArrayList<>();
            if (dirtyFiles != null && !dirtyFiles.isEmpty()) {
                for (File file : dirtyFiles) {
                    if (file != null && file.exists()) {
                        String relPath = getRelativePath(projectRoot, file);
                        if (!catalog.isFileUpToDate(file, relPath)) {
                            actuallyDirty.add(file);
                        }
                    }
                }
            }

            if (actuallyDirty.isEmpty()) {
                if (!affectedSegments.isEmpty()) {
                    releaseUnreferencedSegments(affectedSegments);
                }
                if (catalogModified) {
                    try {
                        catalog.save(catalogFile);
                    } catch (IOException ignored) {
                    }
                }
                return;
            }

            List<IndexSymbolEntry> dirtyEntries = new ArrayList<>();
            Map<String, File> processedDirtyFiles = new HashMap<>();

            for (File file : actuallyDirty) {
                String relPath = getRelativePath(projectRoot, file);
                int fileId = catalog.getOrAssignFileId(relPath);
                List<IndexSymbolEntry> symbols = extractor.extractSymbols(file, relPath, fileId);
                if (symbols != null && !symbols.isEmpty()) {
                    dirtyEntries.addAll(symbols);
                }
                processedDirtyFiles.put(relPath, file);
            }

            if (!processedDirtyFiles.isEmpty()) {
                int segId = catalog.allocateNextSegmentId();
                File segFile = new File(cacheDir, String.format(Locale.US, "seg_%04d.bin", segId));
                try {
                    SegmentWriter.writeSegment(segFile, segId, dirtyEntries);
                    SegmentReader newReader = new SegmentReader(segFile, blockCache);
                    segmentReaders.put(segId, newReader);

                    for (Map.Entry<String, File> entry : processedDirtyFiles.entrySet()) {
                        int prevSegId = catalog.recordFile(entry.getKey(), entry.getValue(), segId);
                        if (prevSegId > 0 && prevSegId != segId) {
                            affectedSegments.add(prevSegId);
                        }
                    }
                    releaseUnreferencedSegments(affectedSegments);
                    catalog.save(catalogFile);

                    if (segmentReaders.size() > MAX_ACTIVE_SEGMENTS) {
                        triggerBackgroundCompaction();
                    }
                } catch (IOException ignored) {
                }
            } else if (!affectedSegments.isEmpty()) {
                releaseUnreferencedSegments(affectedSegments);
            }
        }
    }

    /**
     * Silently indexes a single modified file in the background without firing any progress events.
     */
    public void indexSingleFileSilently(File projectRoot, File file, SymbolExtractor extractor) {
        if (projectRoot == null || file == null || extractor == null) return;
        indexDirtyFiles(projectRoot, Collections.singletonList(file), null, extractor);
    }

    /**
     * Releases any segment whose active file reference count has reached zero:
     * closes its {@link SegmentReader}, evicts its blocks from {@link BoundedBlockCache},
     * removes it from {@link IndexCatalog}, and deletes {@code seg_XXXX.bin} from disk.
     */
    private void releaseUnreferencedSegments(Collection<Integer> candidateSegmentIds) {
        if (candidateSegmentIds == null || candidateSegmentIds.isEmpty()) return;
        for (Integer oldSegId : candidateSegmentIds) {
            if (oldSegId == null || oldSegId <= 0) continue;
            if (pinnedCompactingSegments.contains(oldSegId)) {
                continue; // Skip closing/deleting pinned segment while compaction is in flight
            }
            if (catalog.getSegmentRefCount(oldSegId) <= 0) {
                catalog.removeSegment(oldSegId);
                SegmentReader oldReader = segmentReaders.remove(oldSegId);
                if (oldReader != null) {
                    oldReader.close();
                }
                blockCache.invalidateSegment(oldSegId);
                File oldSegFile = new File(cacheDir, String.format(Locale.US, "seg_%04d.bin", oldSegId));
                if (oldSegFile.exists()) {
                    oldSegFile.delete();
                }
            }
        }
    }

    /**
     * Returns the number of currently active on-disk segment readers.
     */
    public int getActiveSegmentCount() {
        synchronized (indexLock) {
            return segmentReaders.size();
        }
    }

    /**
     * Schedules a single background compaction merge when active segment files exceed {@link #MAX_ACTIVE_SEGMENTS}.
     */
    private void triggerBackgroundCompaction() {
        if (closed) return;
        if (isCompacting.compareAndSet(false, true)) {
            IdeScheduler.getInstance().runOnIndex(() -> {
                try {
                    if (!closed) {
                        compactSegments();
                    }
                } finally {
                    isCompacting.set(false);
                }
            });
        }
    }

    /**
     * Merges live entries across active segments into a single consolidated segment without
     * overwriting files that were concurrently re-indexed into newer segments while compaction was in flight.
     */
    public void compactSegments() {
        final Set<Integer> compactingSegIds;
        final Map<String, Integer> expectedFileSegIds;
        final List<SegmentReader> oldReaders;
        final int consolidatedSegId;

        synchronized (indexLock) {
            if (closed || segmentReaders.size() <= 1) return;

            compactingSegIds = new HashSet<>(segmentReaders.keySet());
            pinnedCompactingSegments.addAll(compactingSegIds);
            expectedFileSegIds = new HashMap<>();
            for (String path : catalog.getTrackedFiles()) {
                int segId = catalog.getSegmentId(path);
                if (compactingSegIds.contains(segId)) {
                    expectedFileSegIds.put(path, segId);
                }
            }
            consolidatedSegId = catalog.allocateNextSegmentId();
            oldReaders = new ArrayList<>();
            for (int segId : compactingSegIds) {
                SegmentReader r = segmentReaders.get(segId);
                if (r != null) {
                    oldReaders.add(r);
                }
            }
        }

        try {
            oldReaders.sort(Comparator.comparingInt(SegmentReader::getSegmentId));
            Map<String, IndexSymbolEntry> mergedMap = new LinkedHashMap<>();

            for (SegmentReader reader : oldReaders) {
                int readerSegId = reader.getSegmentId();
                List<IndexSymbolEntry> entries = reader.readAllEntries();
                for (IndexSymbolEntry e : entries) {
                    int fileId = e.getFileId();
                    if (fileId > 0) {
                        String path = catalog.getPathForFileId(fileId);
                        if (path == null) {
                            continue; // File was removed from catalog
                        }
                        IndexCatalog.FileFingerprint fp = catalog.getFingerprint(path);
                        if (fp != null && fp.segmentId != readerSegId) {
                            continue; // Entry belongs to an older superseded segment
                        }
                    }
                    mergedMap.put(e.getKey(), e);
                }
            }

            File consolidatedFile = new File(cacheDir, String.format(Locale.US, "seg_%04d.bin", consolidatedSegId));

            try {
                SegmentWriter.writeSegment(consolidatedFile, consolidatedSegId, new ArrayList<>(mergedMap.values()));
            } catch (IOException e) {
                if (consolidatedFile.exists()) {
                    consolidatedFile.delete();
                }
                return;
            }

            if (onCompactionBeforeCommitForTest != null) {
                onCompactionBeforeCommitForTest.run();
            }

            synchronized (indexLock) {
                pinnedCompactingSegments.clear();
                if (closed) {
                    if (consolidatedFile.exists()) {
                        consolidatedFile.delete();
                    }
                    return;
                }

                try {
                    // a) Only repoint files whose segmentId in the catalog has not changed since compaction started
                    for (Map.Entry<String, Integer> entry : expectedFileSegIds.entrySet()) {
                        String path = entry.getKey();
                        Integer expectedSegId = entry.getValue();
                        int currentSegId = catalog.getSegmentId(path);
                        if (expectedSegId != null && currentSegId == expectedSegId) {
                            File file = new File(projectRoot, path);
                            if (file.exists()) {
                                catalog.recordFile(path, file, consolidatedSegId);
                            } else {
                                catalog.removeFile(path);
                            }
                        }
                        // b) If the file moved to a newer segment during compaction, its mapping remains on the newer segment
                    }

                    // Close and prune readers that were merged during compaction
                    for (SegmentReader r : oldReaders) {
                        int oldId = r.getSegmentId();
                        r.close();
                        segmentReaders.remove(oldId);
                        blockCache.invalidateSegment(oldId);
                        catalog.removeSegment(oldId);
                    }

                    // Delete only the compacted segment files from disk, preserving any newer segments
                    for (int oldId : compactingSegIds) {
                        File oldFile = new File(cacheDir, String.format(Locale.US, "seg_%04d.bin", oldId));
                        if (oldFile.exists()) {
                            oldFile.delete();
                        }
                    }

                    // If no live files were repointed to consolidatedSegId (e.g. all were updated or deleted concurrently)
                    if (catalog.getSegmentRefCount(consolidatedSegId) <= 0) {
                        catalog.removeSegment(consolidatedSegId);
                        segmentReaders.remove(consolidatedSegId);
                        blockCache.invalidateSegment(consolidatedSegId);
                        if (consolidatedFile.exists()) {
                            consolidatedFile.delete();
                        }
                    } else {
                        // Register consolidated reader
                        SegmentReader consolidatedReader = new SegmentReader(consolidatedFile, blockCache);
                        segmentReaders.put(consolidatedSegId, consolidatedReader);
                    }

                    catalog.save(catalogFile);
                } catch (IOException ignored) {
                    if (consolidatedFile.exists()) {
                        consolidatedFile.delete();
                    }
                }
            }
        } finally {
            pinnedCompactingSegments.clear();
        }
    }

    public List<IndexSymbolEntry> query(SegmentSearchQuery query) {
        if (query == null) return Collections.emptyList();
        synchronized (indexLock) {
            Map<String, IndexSymbolEntry> deduplicated = new LinkedHashMap<>();
            int limit = query.getLimit() > 0 ? query.getLimit() : Integer.MAX_VALUE;

            for (SegmentReader reader : segmentReaders.values()) {
                int readerSegId = reader.getSegmentId();
                List<IndexSymbolEntry> entries;
                if (query.isExact()) {
                    entries = reader.queryExact(query.getQuery());
                } else {
                    entries = reader.queryPrefix(query.getQuery(), limit);
                }

                for (IndexSymbolEntry entry : entries) {
                    if (entry == null) continue;
                    if (SegmentSearchQuery.shouldSkipSupercededEntry(entry, readerSegId, catalog)) {
                        continue;
                    }
                    if (query.matchesKind(entry.getKind())) {
                        deduplicated.put(entry.getKey(), entry);
                        if (deduplicated.size() >= limit) {
                            return new ArrayList<>(deduplicated.values());
                        }
                    }
                }
            }
            return new ArrayList<>(deduplicated.values());
        }
    }

    public List<CompletionItem> queryCompletions(SegmentSearchQuery query, String sourceUri) {
        List<IndexSymbolEntry> entries = query(query);
        List<CompletionItem> items = new ArrayList<>(entries.size());
        for (IndexSymbolEntry entry : entries) {
            items.add(entry.toCompletionItem(sourceUri));
        }
        return items;
    }

    public int getTotalIndexedSymbolsCount() {
        synchronized (indexLock) {
            int count = 0;
            for (SegmentReader r : segmentReaders.values()) {
                count += r.getTotalEntryCount();
            }
            return count;
        }
    }

    public void invalidateFile(String relativePath) {
        if (relativePath == null) return;
        synchronized (indexLock) {
            int prevSegId = catalog.removeFile(relativePath);
            if (prevSegId > 0) {
                releaseUnreferencedSegments(Collections.singletonList(prevSegId));
            }
            try {
                catalog.save(catalogFile);
            } catch (IOException ignored) {
            }
        }
    }

    /**
     * Evicts a file from the active catalog in memory so unsaved live edits
     * immediately supersede stale binary segments without forcing disk fsync per keystroke.
     */
    public void invalidateFileInMemory(String relativePath) {
        if (relativePath == null) return;
        synchronized (indexLock) {
            int prevSegId = catalog.removeFile(relativePath);
            if (prevSegId > 0) {
                releaseUnreferencedSegments(Collections.singletonList(prevSegId));
            }
        }
    }

    public void invalidateDirectory(String relativePath) {
        if (relativePath == null) return;
        synchronized (indexLock) {
            Set<Integer> affected = catalog.removeDirectory(relativePath);
            if (!affected.isEmpty()) {
                releaseUnreferencedSegments(affected);
            }
            try {
                catalog.save(catalogFile);
            } catch (IOException ignored) {
            }
        }
    }

    public void close() {
        closed = true;
        synchronized (indexLock) {
            for (SegmentReader r : segmentReaders.values()) {
                r.close();
            }
            segmentReaders.clear();
            blockCache.clear();
        }
    }

    public static String getRelativePath(File base, File file) {
        if (base == null || file == null) return file != null ? file.getName() : "";
        String basePath = base.getAbsolutePath().replace('\\', '/');
        String filePath = file.getAbsolutePath().replace('\\', '/');
        if (filePath.equalsIgnoreCase(basePath)) {
            return "";
        }
        if (filePath.toLowerCase(Locale.US).startsWith(basePath.toLowerCase(Locale.US))) {
            String rel = filePath.substring(basePath.length());
            while (rel.startsWith("/")) {
                rel = rel.substring(1);
            }
            return rel;
        }
        try {
            String canonBase = base.getCanonicalPath().replace('\\', '/');
            String canonFile = file.getCanonicalPath().replace('\\', '/');
            if (canonFile.toLowerCase(Locale.US).startsWith(canonBase.toLowerCase(Locale.US))) {
                String rel = canonFile.substring(canonBase.length());
                while (rel.startsWith("/")) {
                    rel = rel.substring(1);
                }
                return rel;
            }
        } catch (Exception ignored) {
        }
        return file.getName();
    }
}
