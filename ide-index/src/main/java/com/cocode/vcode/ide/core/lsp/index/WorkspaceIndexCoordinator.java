package com.cocode.vcode.ide.core.lsp.index;

import com.cocode.vcode.ide.core.autocomplete.SymbolScope;
import com.cocode.vcode.ide.core.events.IdeEventBus;
import com.cocode.vcode.ide.core.events.ProjectEvent;
import com.cocode.vcode.ide.core.language.api.ExtractedFileSymbols;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.lsp.LspEditorBridge;
import com.cocode.vcode.ide.core.lsp.SymbolEntry;
import com.cocode.vcode.ide.core.lsp.SymbolExtractor;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.platform.PlatformFileOps;
import com.cocode.vcode.ide.core.platform.VfsUri;
import com.cocode.vcode.ide.core.platform.WorkspaceStoragePaths;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.platform.concurrency.DebouncedJob;
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Authoritative coordinator uniting {@link LiveOverlayIndex}, {@link SegmentedDiskIndex},
 * {@link DependencyTypeIndex}, and {@link WorkspaceIndexQueryHelper} behind {@link WorkspaceIndex}.
 */
public final class WorkspaceIndexCoordinator implements WorkspaceIndex {

    public static final long LIVE_BUFFER_DEBOUNCE_MS = 150L;

    private final LiveOverlayIndex live = new LiveOverlayIndex();
    private final SegmentedDiskIndex disk = new SegmentedDiskIndex();
    private final DependencyTypeIndex dependencies = new DependencyTypeIndex();
    private final CrossFileUsageGraph crossFileGraph = new CrossFileUsageGraph();
    private final ReentrantReadWriteLock indexLock = new ReentrantReadWriteLock();
    private final WorkspaceIndexQueryHelper queries = new WorkspaceIndexQueryHelper(this, live, disk, dependencies, indexLock);

    private final List<IndexingProgressListener> progressListeners = new CopyOnWriteArrayList<>();
    private final List<CrossFileInvalidationListener> crossFileInvalidationListeners = new CopyOnWriteArrayList<>();
    private final AtomicBoolean isBuilding = new AtomicBoolean(false);
    private final AtomicBoolean isIncrementalScanRunning = new AtomicBoolean(false);
    private final AtomicBoolean needsIncrementalRescan = new AtomicBoolean(false);
    private final AtomicInteger activeDeltaTasks = new AtomicInteger(0);
    private final AtomicLong indexGeneration = new AtomicLong(0L);
    private final IdeScheduler scheduler;
    private final DebouncedJob<String> liveBufferDebouncer;
    private volatile String projectRoot;

    public WorkspaceIndexCoordinator(@NonNull IdeScheduler scheduler, @NonNull IdeEventBus eventBus) {
        this.scheduler = scheduler;
        this.liveBufferDebouncer = new DebouncedJob<>(scheduler, IdeScheduler.Lane.INDEX);
        eventBus.subscribe(ProjectEvent.DependencyChangedEvent.class, event -> invalidateScope(SymbolScope.LIBRARIES));
    }

    WorkspaceIndexCoordinator() {
        this(IdeScheduler.getInstance(), IdeEventBus.getInstance());
    }

    @Nullable @Override public String getProjectRoot() { return projectRoot; }
    @Override public void setProjectRoot(@Nullable String root) { this.projectRoot = root; }
    @Nullable public SegmentedSymbolStore getSegmentedStore() { return disk.getStore(); }
    @Nullable public SegmentedSymbolStore getSymbolStore() { return disk.getStore(); }
    public void setSegmentedStoreForTesting(@Nullable SegmentedSymbolStore store, @Nullable String root) {
        disk.setStore(store);
        this.projectRoot = root;
    }
    @Nullable public IndexCatalog getCatalog() { return disk.getCatalog(); }
    @NonNull @Override public java.util.Set<String> getTrackedFiles() {
        IndexCatalog catalog = disk.getCatalog();
        return catalog != null ? catalog.getTrackedFiles() : java.util.Collections.emptySet();
    }
    @NonNull @Override public ReentrantReadWriteLock getIndexLock() { return indexLock; }
    @NonNull @Override public InvertedSymbolIndex getInvertedIndex() { return live.invertedIndex; }

    @Override
    public void addProgressListener(@Nullable IndexingProgressListener listener) {
        if (listener != null && !progressListeners.contains(listener)) progressListeners.add(listener);
    }

    @Override
    public void removeProgressListener(@Nullable IndexingProgressListener listener) {
        if (listener != null) progressListeners.remove(listener);
    }

    @Override public boolean isBuilding() { return isBuilding.get(); }
    @Override public boolean isIncrementalScanRunning() { return isIncrementalScanRunning.get(); }
    @Override public boolean isIndexing() {
        return isBuilding.get() || isIncrementalScanRunning.get() || needsIncrementalRescan.get() || activeDeltaTasks.get() > 0;
    }

    @NonNull @Override public List<IndexSymbolEntry> queryPrefix(@Nullable String keyPrefix) { return queryPrefix(keyPrefix, 200); }
    @NonNull @Override public List<IndexSymbolEntry> queryPrefix(@Nullable String keyPrefix, int limit) { return queries.queryPrefix(keyPrefix, limit); }
    @NonNull @Override public List<IndexSymbolEntry> queryExact(@Nullable String exactKey) { return queries.queryExact(exactKey); }

    // -------------------------------------------------------------------------
    // Project Lifecycle & Delta Indexing
    // -------------------------------------------------------------------------

    @Override public void initialize(@Nullable File rootDir) { buildIndex(rootDir, null); }
    @Override public void indexProject(@Nullable File root) { buildIndex(root, null); }
    @Override public void indexProject(@Nullable File root, @Nullable Runnable onComplete) { buildIndex(root, onComplete); }
    @Override public void buildIndex(@Nullable File rootDir) { buildIndex(rootDir, null); }

    @Override
    public void buildIndex(@Nullable File rootDir, @Nullable Runnable onComplete) {
        if (rootDir == null) {
            if (onComplete != null) scheduler.runOnUi(onComplete);
            return;
        }
        if (isIncrementalScanRunning.get() || !isBuilding.compareAndSet(false, true)) {
            if (onComplete != null) scheduler.runOnUi(onComplete);
            return;
        }

        final long gen = indexGeneration.get();
        scheduler.runOnIndex(() -> {
            try {
                if (gen != indexGeneration.get()) return;
                if (disk.ensureStoreForRoot(rootDir)) {
                    clearInMemorySymbols();
                }
                if (gen != indexGeneration.get()) {
                    disk.close();
                    return;
                }
                projectRoot = rootDir.getAbsolutePath();

                List<File> candidateFiles = new ArrayList<>();
                queries.collectCandidateFiles(rootDir, candidateFiles);
                queries.pruneDeletedFiles();

                if (disk.isIndexUpToDate(rootDir, candidateFiles)) {
                    boolean allHydrated = true;
                    for (File f : candidateFiles) {
                        String abs = f.getAbsolutePath();
                        if (!live.fileSymbols.containsKey(abs) && !live.persistentRecords.containsKey(abs)) {
                            allHydrated = false;
                            break;
                        }
                    }
                    if (!allHydrated) {
                        boolean snapshotMatched = LiveSymbolSnapshotCache.tryHydrate(rootDir, candidateFiles, live);
                        if (!snapshotMatched) {
                            for (File f : candidateFiles) {
                                String abs = f.getAbsolutePath();
                                if (!live.fileSymbols.containsKey(abs) && !live.persistentRecords.containsKey(abs)) {
                                    indexFile(f);
                                }
                            }
                            LiveSymbolSnapshotCache.save(rootDir, candidateFiles, live);
                        }
                        queries.loadCachedSymbolsIntoMemory();
                    }
                    disk.cleanStrayTmpFiles(WorkspaceStoragePaths.indexCacheDir(rootDir));
                    if (onComplete != null) scheduler.runOnUi(onComplete);
                    return;
                }

                LiveSymbolSnapshotCache.tryHydrate(rootDir, candidateFiles, live);
                IndexingProgressListener forwarder = WorkspaceIndexQueryHelper.createProgressForwarder(progressListeners);
                disk.addProgressListener(forwarder);
                disk.indexFiles(rootDir, candidateFiles, false, live::hasLiveModifiedDocument,
                        (file, relPath, fileId, extracted) -> applyDiskExtractedToLive(file, fileId, extracted));
                for (File f : candidateFiles) {
                    if (!live.fileSymbols.containsKey(f.getAbsolutePath())
                            && !live.persistentRecords.containsKey(f.getAbsolutePath())) {
                        indexFile(f);
                    }
                }
                disk.removeProgressListener(forwarder);
                LiveSymbolSnapshotCache.save(rootDir, candidateFiles, live);
                disk.cleanStrayTmpFiles(WorkspaceStoragePaths.indexCacheDir(rootDir));
                queries.loadCachedSymbolsIntoMemory();
                if (onComplete != null) scheduler.runOnUi(onComplete);
            } catch (Throwable t) {
                for (IndexingProgressListener l : progressListeners) {
                    try { l.onIndexingError(t); } catch (Exception ignored) {}
                }
            } finally {
                isBuilding.set(false);
            }
        });
    }

    @Override public void indexProjectIncremental(@Nullable File root) { indexProjectIncremental(root, null); }

    @Override
    public void indexProjectIncremental(@Nullable File root, @Nullable Runnable onComplete) {
        if (root == null) {
            if (onComplete != null) scheduler.runOnUi(onComplete);
            return;
        }
        if (isBuilding.get()) {
            if (onComplete != null) scheduler.runOnUi(onComplete);
            return;
        }
        if (!isIncrementalScanRunning.compareAndSet(false, true)) {
            needsIncrementalRescan.set(true);
            if (onComplete != null) scheduler.runOnUi(onComplete);
            return;
        }
        projectRoot = root.getAbsolutePath();
        final long gen = indexGeneration.get();

        scheduler.runOnIndex(() -> {
            try {
                if (gen != indexGeneration.get()) return;
                ensureSegmentedStoreUnderWriteLock(root);
                if (gen != indexGeneration.get()) {
                    disk.close();
                    return;
                }
                List<File> candidateFiles = new ArrayList<>();
                queries.collectCandidateFiles(root, candidateFiles);
                queries.pruneDeletedFiles();

                if (gen != indexGeneration.get()) return;
                disk.indexFiles(root, candidateFiles, true, live::hasLiveModifiedDocument,
                        (file, relPath, fileId, extracted) -> applyDiskExtractedToLive(file, fileId, extracted));
                for (File f : candidateFiles) {
                    if (gen != indexGeneration.get()) return;
                    if (!live.fileSymbols.containsKey(f.getAbsolutePath())
                            && !live.persistentRecords.containsKey(f.getAbsolutePath())) {
                        indexFile(f);
                    }
                }
                if (gen != indexGeneration.get()) return;
                LiveSymbolSnapshotCache.save(root, candidateFiles, live);
                disk.cleanStrayTmpFiles(WorkspaceStoragePaths.indexCacheDir(root));
                queries.loadCachedSymbolsIntoMemory();
                if (onComplete != null) scheduler.runOnUi(onComplete);
            } catch (Throwable ignored) {
            } finally {
                if (gen == indexGeneration.get()) {
                    isIncrementalScanRunning.set(false);
                    if (needsIncrementalRescan.getAndSet(false)) {
                        indexProjectIncremental(root, null);
                    }
                }
            }
        });
    }

    @Override
    public void indexFilesDelta(@Nullable File root, @Nullable Collection<File> dirtyFiles, @Nullable Collection<File> deletedFiles) {
        indexFilesDelta(root, dirtyFiles, deletedFiles, null);
    }

    @Override
    public void indexFilesDelta(@Nullable File root,
                                @Nullable Collection<File> dirtyFiles,
                                @Nullable Collection<File> deletedFiles,
                                @Nullable Runnable onComplete) {
        if (root == null || ((dirtyFiles == null || dirtyFiles.isEmpty()) && (deletedFiles == null || deletedFiles.isEmpty()))) {
            if (onComplete != null) scheduler.runOnUi(onComplete);
            return;
        }
        projectRoot = root.getAbsolutePath();

        activeDeltaTasks.incrementAndGet();
        try {
            scheduler.runOnIndex(() -> {
                try {
                    ensureSegmentedStoreUnderWriteLock(root);
                    if (deletedFiles != null) {
                        for (File deleted : deletedFiles) {
                            if (deleted != null) {
                                if (deleted.isDirectory()) onDirectoryDeleted(deleted);
                                else removeFileFromIndex(deleted);
                            }
                        }
                    }
                    List<File> supportedDirty = new ArrayList<>();
                    if (dirtyFiles != null) {
                        for (File f : dirtyFiles) {
                            if (f != null && f.exists()) {
                                if (f.isDirectory()) queries.collectCandidateFiles(f, supportedDirty);
                                else if (WorkspaceIndexQueryHelper.isSupportedFile(f)) supportedDirty.add(f);
                            }
                        }
                    }
                    if (!supportedDirty.isEmpty() && indexLock.getReadHoldCount() == 0) {
                        boolean acquired = !indexLock.isWriteLockedByCurrentThread();
                        if (acquired) indexLock.writeLock().lock();
                        try {
                            disk.indexDirtyFiles(root, supportedDirty, deletedFiles,
                                    (file, relPath, fileId, extracted) -> applyDiskExtractedToLive(file, fileId, extracted));
                            for (File f : supportedDirty) indexFile(f);
                            live.rebuildInMemorySelectorLists();
                        } finally {
                            if (acquired) indexLock.writeLock().unlock();
                        }
                    }
                    if (onComplete != null) scheduler.runOnUi(onComplete);
                } catch (Throwable ignored) {
                } finally {
                    activeDeltaTasks.decrementAndGet();
                }
            });
        } catch (Throwable t) {
            activeDeltaTasks.decrementAndGet();
            throw t;
        }
    }

    private void ensureSegmentedStoreUnderWriteLock(@NonNull File rootDir) {
        if (indexLock.getReadHoldCount() > 0) return;
        indexLock.writeLock().lock();
        try {
            if (disk.ensureStoreForRoot(rootDir)) {
                projectRoot = rootDir.getAbsolutePath();
            }
        } finally {
            indexLock.writeLock().unlock();
        }
    }

    @Override
    public void close() {
        indexGeneration.incrementAndGet();
        liveBufferDebouncer.cancelAll();
        disk.close();
    }

    @Override public void reset() { clear(); }

    @Override
    public void clear() {
        if (indexLock.getReadHoldCount() > 0) return;
        boolean acquired = !indexLock.isWriteLockedByCurrentThread();
        if (acquired) indexLock.writeLock().lock();
        try {
            indexGeneration.incrementAndGet();
            projectRoot = null;
            isBuilding.set(false);
            isIncrementalScanRunning.set(false);
            needsIncrementalRescan.set(false);
            liveBufferDebouncer.cancelAll();
            live.clearAll();
            dependencies.clearAll();
            crossFileGraph.clear();
            DefaultVirtualFileSystem.getInstance().clearCache();
            disk.close();
            LspEditorBridge.resetProjectSession();
        } finally {
            if (acquired) indexLock.writeLock().unlock();
        }
    }

    @Override
    public void clearInMemorySymbols() {
        if (indexLock.getReadHoldCount() > 0) return;
        boolean acquired = !indexLock.isWriteLockedByCurrentThread();
        if (acquired) indexLock.writeLock().lock();
        try {
            dependencies.clearAll();
            live.clearInMemoryMaps();
        } finally {
            if (acquired) indexLock.writeLock().unlock();
        }
    }

    // -------------------------------------------------------------------------
    // Live Document Updates & 150ms Debounced Swaps
    // -------------------------------------------------------------------------

    @Override
    public void updateDocument(@Nullable TextSnapshot doc) {
        if (doc == null) return;
        String docUri = doc.getUri();
        String docText = doc.getText();
        String canon = LiveOverlayIndex.canonicalize(docUri);
        TextSnapshot prev = live.documents.get(docUri);
        if (prev == null && canon != null) prev = live.documents.get(canon);

        boolean textChanged = (prev != null && !docText.equals(prev.getText()));
        live.documents.put(docUri, doc);
        if (canon != null && !canon.equals(docUri)) live.documents.put(canon, doc);

        if (textChanged || prev == null) {
            live.markDocumentHashesStale(docUri, canon);
            scheduleLiveBufferSymbolUpdate(doc);
        }
    }

    @Override
    public void updateDocument(@Nullable File file) {
        if (file == null) return;
        String text = live.readFileText(file);
        if (text != null) {
            updateDocument(new TextSnapshot(file.getAbsolutePath(), 0,
                    WorkspaceIndexQueryHelper.getLanguageId(file.getName()), text));
        }
    }

    @Override
    public void updateDocumentSnapshot(@Nullable String uri, @Nullable String text, @Nullable String languageId) {
        if (uri == null || text == null) return;
        TextSnapshot oldDoc = getDocument(uri);
        int version = oldDoc != null ? oldDoc.getVersion() + 1 : 1;
        TextSnapshot doc = new TextSnapshot(uri, version, languageId != null ? languageId : "javascript", text);
        live.documents.put(uri, doc);
        String canon = LiveOverlayIndex.canonicalize(uri);
        if (canon != null && !canon.equals(uri)) live.documents.put(canon, doc);

        if (oldDoc == null || !text.equals(oldDoc.getText())) {
            live.markDocumentHashesStale(uri, canon);
            scheduleLiveBufferSymbolUpdate(doc);
        }
        evictStaleParseResult(uri, text);
        if (canon != null && !canon.equals(uri)) evictStaleParseResult(canon, text);
    }

    private void evictStaleParseResult(@NonNull String key, @NonNull String text) {
        IndexedParseState cachedPr = live.parseResults.get(key);
        if (cachedPr != null && !text.equals(cachedPr.getSourceText())) {
            live.parseResults.remove(key);
            live.exportTables.remove(key);
        }
    }

    private void scheduleLiveBufferSymbolUpdate(@NonNull TextSnapshot doc) {
        String docUri = doc.getUri();
        String canon = LiveOverlayIndex.canonicalize(docUri);
        String taskKey = (canon != null && !canon.isEmpty()) ? canon : docUri;
        liveBufferDebouncer.schedule(taskKey, LIVE_BUFFER_DEBOUNCE_MS, token -> {
            if (!token.isCancelled()) {
                scheduler.runOnCompute(() -> extractAndSwapLiveDocumentSymbols(doc));
            }
        });
    }

    private void extractAndSwapLiveDocumentSymbols(@NonNull TextSnapshot doc) {
        String docUri = doc.getUri();
        String docText = doc.getText();
        String canon = LiveOverlayIndex.canonicalize(docUri);
        TextSnapshot latest = live.documents.get(docUri);
        if (latest == null && canon != null) latest = live.documents.get(canon);
        if (latest != null && !latest.getText().equals(docText)) return;

        File file = new File(LiveOverlayIndex.stripFileScheme(docUri));
        String relPath = (projectRoot != null && !projectRoot.isEmpty())
                ? SegmentedSymbolStore.getRelativePath(new File(projectRoot), file).replace('\\', '/')
                : file.getName();
        ExtractedFileSymbols extracted = live.extractWithSharedCst(docUri, relPath, doc);

        if (indexLock.getReadHoldCount() > 0) return;
        Set<String> affectedUris = Collections.emptySet();
        indexLock.writeLock().lock();
        try {
            TextSnapshot currentDoc = live.documents.get(docUri);
            if (currentDoc == null && canon != null) currentDoc = live.documents.get(canon);
            if (currentDoc != null && !currentDoc.getText().equals(docText)) return;
            live.applyExtractedUnderWriteLock(doc, file, projectRoot, disk.getStore(), extracted);
            affectedUris = updateCrossFileGraphForExtracted(docUri, extracted);
        } finally {
            indexLock.writeLock().unlock();
        }
        notifyCrossFileInvalidation(affectedUris);
    }

    @Override
    public void onFileSaved(@Nullable String uriOrPath) {
        if (uriOrPath == null || uriOrPath.isEmpty()) return;
        flushFileSegmentToDisk(new File(LiveOverlayIndex.stripFileScheme(uriOrPath)));
    }

    @Override
    public void flushFileSegmentToDisk(@Nullable File file) {
        if (file == null || !file.exists() || !file.isFile() || !WorkspaceIndexQueryHelper.isSupportedFile(file)) return;
        updateFileSilently(file);
    }

    @Override
    public void updateFileSilently(@Nullable File file) {
        if (file == null || !WorkspaceIndexQueryHelper.isSupportedFile(file)) return;
        scheduler.runOnIndex(() -> {
            try {
                indexFile(file);
                if (disk.getStore() != null && projectRoot != null) {
                    disk.indexSingleFileSilently(new File(projectRoot), file,
                            (f, relPath, fileId, extracted) -> applyDiskExtractedToLive(f, fileId, extracted));
                }
            } catch (Exception ignored) {
            }
        });
    }

    @Override public void updateFileFromIndex(@Nullable File file) { updateFileSilently(file); }
    public void indexFileSyncForTest(@Nullable File file) { if (file != null) indexFile(file); }

    @Override
    public void indexFile(@Nullable File file) {
        if (file == null || indexLock.getReadHoldCount() > 0) return;
        String uri = file.getAbsolutePath();
        String canon = LiveOverlayIndex.canonicalize(uri);
        TextSnapshot existing = live.documents.get(uri);
        if (existing == null && canon != null) existing = live.documents.get(canon);

        String rel = (projectRoot != null && !projectRoot.isEmpty())
                ? SegmentedSymbolStore.getRelativePath(new File(projectRoot), file).replace('\\', '/')
                : file.getName();

        // Perform disk reads and symbol extraction outside indexLock.writeLock() so background
        // indexing never stalls foreground readers on priority-inverted locks.
        TextSnapshot docToApply = null;
        ExtractedFileSymbols extractedToApply = null;
        boolean removeUnopenedDoc = false;
        if (existing == null || existing.getVersion() <= 0) {
            String text = live.readFileText(file);
            if (text == null) return;
            docToApply = new TextSnapshot(uri, 0, WorkspaceIndexQueryHelper.getLanguageId(file.getName()), text);
            extractedToApply = LanguageHub.getInstance().extractIndexSymbols(
                    VfsUri.fromFile(file), rel, docToApply, null);
            removeUnopenedDoc = !DocumentStore.getInstance().isDocumentOpen(uri);
        }

        Set<String> affectedUris = Collections.emptySet();
        boolean acquired = !indexLock.isWriteLockedByCurrentThread();
        if (acquired) indexLock.writeLock().lock();
        try {
            if (extractedToApply != null) {
                live.applyExtractedUnderWriteLock(docToApply, file, projectRoot, disk.getStore(), extractedToApply);
                affectedUris = updateCrossFileGraphForExtracted(uri, extractedToApply);
                if (removeUnopenedDoc) {
                    live.documents.remove(uri);
                    if (canon != null) live.documents.remove(canon);
                }
            } else {
                TextSnapshot latest = live.documents.get(uri);
                if (latest == null && canon != null) latest = live.documents.get(canon);
                if (latest != null && latest.getVersion() > 0) {
                    ExtractedFileSymbols extracted = live.extractWithSharedCst(uri, rel, latest);
                    live.applyExtractedUnderWriteLock(latest, file, projectRoot, disk.getStore(), extracted);
                    affectedUris = updateCrossFileGraphForExtracted(uri, extracted);
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (acquired) indexLock.writeLock().unlock();
        }
        if (acquired) {
            notifyCrossFileInvalidation(affectedUris);
        }
    }

    private void applyDiskExtractedToLive(@NonNull File file, int fileId, @NonNull ExtractedFileSymbols extracted) {
        if (live.hasLiveModifiedDocument(file)) return;
        String uri = file.getAbsolutePath();
        TextSnapshot snap = live.documents.get(uri);
        if (snap == null) {
            snap = new TextSnapshot(uri, 0, WorkspaceIndexQueryHelper.getLanguageId(file.getName()), "");
        }
        live.applyOverlayMapsWithoutLock(snap, file, uri,
                LiveOverlayIndex.canonicalizeFilePath(file), LiveOverlayIndex.canonicalize(uri), extracted);
        Set<String> affected = updateCrossFileGraphForExtracted(uri, extracted);
        notifyCrossFileInvalidation(affected);
    }

    @NonNull
    private Set<String> updateCrossFileGraphForExtracted(@NonNull String uri, @NonNull ExtractedFileSymbols extracted) {
        FileExports exports = extracted.getCrossFileExports();
        FileImports imports = extracted.getCrossFileImports();
        if (exports == null && imports == null) {
            return Collections.emptySet();
        }
        return crossFileGraph.updateFile(uri, exports, imports, (fromUri, rawSpecifier) ->
                CrossFileUsageGraph.resolveRelativeModule(fromUri, rawSpecifier, candidate -> {
                    if (live.documents.containsKey(candidate)) return true;
                    String canon = LiveOverlayIndex.canonicalize(candidate);
                    if (canon != null && live.documents.containsKey(canon)) return true;
                    return new File(candidate).exists();
                }));
    }

    private void notifyCrossFileInvalidation(@Nullable Set<String> affectedUris) {
        if (affectedUris == null || affectedUris.isEmpty() || crossFileInvalidationListeners.isEmpty()) {
            return;
        }
        for (CrossFileInvalidationListener listener : crossFileInvalidationListeners) {
            try {
                listener.onDependentUrisInvalidated(affectedUris);
            } catch (Throwable ignored) {
            }
        }
    }

    // -------------------------------------------------------------------------
    // Deletion, Invalidation & Rename Migration
    // -------------------------------------------------------------------------

    @Override
    public void removeFileFromIndex(@Nullable String pathOrUri) {
        if (pathOrUri != null && !pathOrUri.isEmpty()) {
            removeFileFromIndex(new File(LiveOverlayIndex.stripFileScheme(pathOrUri)));
        }
    }

    @Override public void onFileDeleted(@Nullable File file) { removeFileFromIndex(file); }

    @Override
    public void removeFileFromIndex(@Nullable File file) {
        if (file == null) return;
        if (file.isDirectory()) {
            onDirectoryDeleted(file);
            return;
        }
        if (indexLock.getReadHoldCount() > 0) return;
        Set<String> affected = Collections.emptySet();
        indexLock.writeLock().lock();
        try {
            String absPath = file.getAbsolutePath();
            String canonPath = LiveOverlayIndex.canonicalizeFilePath(file);
            String uri = file.toURI().toString();
            String cleanUri = "file://" + absPath;
            String canonUri = LiveOverlayIndex.canonicalize(absPath);

            if (queries.hasChildEntries(absPath, canonPath)) {
                onDirectoryDeleted(file);
                return;
            }
            live.removeFileKeys(uri, cleanUri, absPath, canonPath, canonUri);
            dependencies.purgePathKeys(absPath, canonPath, uri, canonUri);
            affected = crossFileGraph.removeFile(absPath);
            disk.invalidateFile(projectRoot, file);
            try {
                LanguageServiceFacade.getInstance().didClose(absPath);
            } catch (Throwable ignored) {}
            if (file.getParentFile() != null) DefaultVirtualFileSystem.getInstance().invalidateDirectory(file.getParentFile());
        } finally {
            indexLock.writeLock().unlock();
        }
        notifyCrossFileInvalidation(affected);
    }

    @Override
    public void onDirectoryDeleted(@Nullable File dir) {
        if (dir == null || indexLock.getReadHoldCount() > 0) return;
        indexLock.writeLock().lock();
        try {
            String dirPath = dir.getAbsolutePath();
            String dirCanon = LiveOverlayIndex.canonicalizeFilePath(dir);
            String dirUri = dir.toURI().toString();
            String dirUriPrefix = dirUri.endsWith("/") ? dirUri : dirUri + "/";

            live.removeDirectoryKeys(dirPath, dirCanon, dirUriPrefix);
            for (Map<String, List<CompletionItem>> map : dependencies.getAllScopeMaps()) {
                LiveOverlayIndex.purgeMapDirectoryEntries(map, dirPath, dirCanon, dirUriPrefix);
            }
            live.rebuildClassMembersAggregate();
            live.rebuildInMemorySelectorLists();
            disk.invalidateDirectory(projectRoot, dir);
            DefaultVirtualFileSystem.getInstance().invalidateDirectory(dir);
            if (dir.getParentFile() != null) DefaultVirtualFileSystem.getInstance().invalidateDirectory(dir.getParentFile());
        } finally {
            indexLock.writeLock().unlock();
        }
    }

    @Override
    public void onPathRenamed(@Nullable String oldPathOrUri, @Nullable String newPathOrUri) {
        if (oldPathOrUri == null || newPathOrUri == null || oldPathOrUri.isEmpty() || newPathOrUri.isEmpty()) return;
        String oldCanon = LiveOverlayIndex.canonicalize(oldPathOrUri);
        String newCanon = LiveOverlayIndex.canonicalize(newPathOrUri);
        if (oldCanon == null || newCanon == null || oldCanon.equals(newCanon) || indexLock.getReadHoldCount() > 0) return;

        indexLock.writeLock().lock();
        try {
            File oldFile = new File(oldCanon);
            File newFile = new File(newCanon);
            String oldAbs = oldFile.getAbsolutePath();
            String newAbs = newFile.getAbsolutePath();
            liveBufferDebouncer.cancelMatching(key -> LiveOverlayIndex.remapKey(key, oldAbs, newAbs, oldCanon, newCanon) != null);

            live.remapOnPathRenamed(oldAbs, newAbs, oldCanon, newCanon, projectRoot, DocumentStore.getInstance());
            for (Map<String, List<CompletionItem>> map : dependencies.getAllScopeMaps()) {
                LiveOverlayIndex.remapEntries(map, oldAbs, newAbs, oldCanon, newCanon);
            }
            live.rebuildClassMembersAggregate();
            live.rebuildInMemorySelectorLists();
            disk.onPathRenamed(projectRoot, oldFile, newFile,
                    (file, relPath, fileId, extracted) -> applyDiskExtractedToLive(file, fileId, extracted));
        } finally {
            indexLock.writeLock().unlock();
        }
    }

    @Override
    public void invalidateFile(@Nullable String absolutePath) {
        if (absolutePath == null || indexLock.getReadHoldCount() > 0) return;
        indexLock.writeLock().lock();
        try {
            File f = new File(absolutePath);
            live.invalidateDerivedCachesForPath(absolutePath, "file://" + absolutePath, absolutePath,
                    LiveOverlayIndex.canonicalizeFilePath(f), LiveOverlayIndex.canonicalize(absolutePath));
            disk.invalidateFile(projectRoot, f);
        } finally {
            indexLock.writeLock().unlock();
        }
    }

    @Override
    public void invalidateSymbols(@Nullable String uri) {
        if (uri == null || indexLock.getReadHoldCount() > 0) return;
        indexLock.writeLock().lock();
        try {
            String canon = LiveOverlayIndex.canonicalize(uri);
            String fileCanon = LiveOverlayIndex.canonicalizeFilePath(new File(LiveOverlayIndex.stripFileScheme(uri)));
            LiveOverlayPathHelper.removeAllKeys(live.fileSymbols, uri, canon);
            LiveOverlayPathHelper.removeAllKeys(live.persistentRecords, uri, canon);
            LiveOverlayPathHelper.removeAllKeys(live.fileJsGlobals, uri, canon, fileCanon);
            LiveOverlayPathHelper.removeAllKeys(live.docExtractedHashes, uri, canon, fileCanon);
        } finally {
            indexLock.writeLock().unlock();
        }
    }

    // -------------------------------------------------------------------------
    // Documents, Delegated Queries & Dependency Bindings
    // -------------------------------------------------------------------------

    @Nullable @Override public TextSnapshot getDocument(@Nullable String uri) { return queries.getDocument(uri); }
    @NonNull @Override public Collection<TextSnapshot> getDocuments() { return Collections.unmodifiableCollection(live.documents.values()); }

    @Override
    public boolean hasDocument(@Nullable File file) {
        if (file == null) return false;
        if (live.documents.containsKey(file.getAbsolutePath())) return true;
        String canon = LiveOverlayIndex.canonicalizeFilePath(file);
        return canon != null && live.documents.containsKey(canon);
    }

    @Override
    public void closeDocument(@Nullable String uri) {
        if (uri == null) return;
        live.documents.remove(uri);
        String canon = LiveOverlayIndex.canonicalize(uri);
        if (canon != null) live.documents.remove(canon);
        liveBufferDebouncer.cancel((canon != null && !canon.isEmpty()) ? canon : uri);
        live.markDocumentHashesStale(uri, canon);
    }

    @Override public void removeDocument(@Nullable String uri) { closeDocument(uri); invalidateFile(uri); }

    @Override
    public void revertToDisk(@Nullable File file) {
        if (file == null) return;
        closeDocument(file.getAbsolutePath());
        scheduler.runOnIndex(() -> { indexFile(file); updateFileSilently(file); });
    }

    @Override
    public void reindexFile(@Nullable File file) {
        if (file == null) return;
        String uri = file.getAbsolutePath();
        TextSnapshot existing = live.documents.get(uri);
        if (existing != null) scheduler.runOnCompute(() -> updateFileSymbols(uri, SymbolExtractor.extractSymbols(existing)));
        else scheduler.runOnIndex(() -> indexFile(file));
    }

    @Override
    public void reindexFile(@Nullable File file, @Nullable String content) {
        if (file == null || content == null) return;
        updateDocument(new TextSnapshot(file.getAbsolutePath(), 1,
                WorkspaceIndexQueryHelper.getLanguageId(file.getName()), content));
        updateFileSilently(file);
    }

    @Override
    public void updateFileSymbols(@Nullable String uri, @Nullable List<SymbolEntry> symbols) {
        if (uri == null || symbols == null || indexLock.getReadHoldCount() > 0) return;
        boolean acquired = !indexLock.isWriteLockedByCurrentThread();
        if (acquired) indexLock.writeLock().lock();
        try {
            live.fileSymbols.put(uri, symbols);
            live.invertedIndex.indexFile(uri, symbols);
            String canon = LiveOverlayIndex.canonicalize(uri);
            if (canon != null && !canon.equals(uri)) {
                live.fileSymbols.put(canon, symbols);
                live.invertedIndex.indexFile(canon, symbols);
            }
        } finally {
            if (acquired) indexLock.writeLock().unlock();
        }
    }

    @Override
    public void updateParseResult(@Nullable String uri, @Nullable IndexedParseState result) {
        if (uri == null) return;
        String key = LiveOverlayIndex.canonicalize(uri);
        if (result == null) {
            live.parseResults.remove(key);
            live.exportTables.remove(key);
        } else {
            live.parseResults.put(key, result);
            live.exportTables.put(key, result.buildExportTable(key));
        }
    }

    @Nullable @Override public IndexedParseState getParseResult(@Nullable String uri) { return uri != null ? live.parseResults.get(LiveOverlayIndex.canonicalize(uri)) : null; }
    @Nullable @Override public IndexedParseState getOrParseJsFile(@Nullable String uri) { return uri != null ? getOrParseJsFile(new File(LiveOverlayIndex.stripFileScheme(uri))) : null; }
    @Nullable @Override public IndexedParseState getOrParseJsFile(@Nullable File file) { return queries.getOrParseJsFile(file); }
    @Nullable @Override public ExportTableSnapshot getExportTable(@Nullable String uri) { return uri != null ? live.exportTables.get(LiveOverlayIndex.canonicalize(uri)) : null; }
    @NonNull @Override public List<ExportRef> getExportsByPrefix(@Nullable String prefix) { return queries.getExportsByPrefix(prefix); }

    @NonNull @Override public List<SymbolEntry> searchSymbols(@Nullable String query, int maxResults) { return queries.searchSymbols(query, maxResults); }
    @NonNull @Override public List<SymbolEntry> findSymbolsByPrefix(@Nullable String prefix) { return queries.findSymbolsByPrefix(prefix); }

    @NonNull @Override public List<SymbolEntry> getFileSymbols(@Nullable String uri) { return queries.getFileSymbols(uri); }

    @Nullable @Override public LspLocation findDefinition(@Nullable String name) {
        List<LspLocation> defs = findDefinitions(name);
        return defs.isEmpty() ? null : defs.get(0);
    }
    @NonNull @Override public List<LspLocation> findDefinitions(@Nullable String name) { return queries.findDefinitions(name); }
    @NonNull @Override public List<LspLocation> findReferences(@Nullable String name) { return findDefinitions(name); }
    @NonNull @Override public List<LspLocation> findFileUsages(@Nullable String filename) { return queries.findFileUsages(filename); }
    @NonNull @Override public List<String> getAllUris() { return queries.getAllUris(); }
    @Override public boolean isClassicScriptFile(@Nullable File jsFile) { return queries.isClassicScriptFile(jsFile); }
    @Override public boolean isExplicitModuleScriptFile(@Nullable File jsFile) { return queries.isExplicitModuleScriptFile(jsFile); }

    @Override
    public boolean isExportedSymbolConsumedExternally(@Nullable String originUri,
                                                      @Nullable String symbolName,
                                                      boolean isDefault) {
        return crossFileGraph.isExportedSymbolConsumedExternally(originUri, symbolName, isDefault);
    }

    @Override
    public void addCrossFileInvalidationListener(@Nullable CrossFileInvalidationListener listener) {
        if (listener != null && !crossFileInvalidationListeners.contains(listener)) {
            crossFileInvalidationListeners.add(listener);
        }
    }

    @Override
    public void removeCrossFileInvalidationListener(@Nullable CrossFileInvalidationListener listener) {
        if (listener != null) {
            crossFileInvalidationListeners.remove(listener);
        }
    }

    @NonNull
    public CrossFileUsageGraph getCrossFileUsageGraph() {
        return crossFileGraph;
    }

    @NonNull @Override public List<CompletionItem> getCssClassItems() { return live.cssClassItems; }
    @NonNull @Override public List<CompletionItem> getCssIdItems() { return live.cssIdItems; }
    @NonNull @Override public List<CompletionItem> getHtmlIdItems() { return live.htmlIdItems; }
    @NonNull @Override public List<CompletionItem> getHtmlClassItems() { return live.htmlClassItems; }
    @NonNull @Override public List<CompletionItem> getCssVariableItems() { return live.cssVariableItems; }

    @NonNull @Override public List<CompletionItem> getClassMembers(@Nullable String className) {
        if (className == null) return Collections.emptyList();
        List<CompletionItem> members = live.classMembers.get(className);
        return members != null ? new ArrayList<>(members) : Collections.emptyList();
    }

    @NonNull @Override public Set<String> getAllClassNames() { return new HashSet<>(live.classMembers.keySet()); }

    @Override
    public void registerDependencySymbols(@Nullable String packageName, @Nullable List<CompletionItem> members, @Nullable List<CompletionItem> exports) {
        if (packageName == null || packageName.isEmpty() || indexLock.getReadHoldCount() > 0) return;
        indexLock.writeLock().lock();
        try { dependencies.registerDependencySymbols(packageName, members, exports, live.classMembers); }
        finally { indexLock.writeLock().unlock(); }
    }

    @Override
    public void unregisterDependencySymbols(@Nullable String packageName) {
        if (packageName == null || packageName.isEmpty() || indexLock.getReadHoldCount() > 0) return;
        indexLock.writeLock().lock();
        try { dependencies.unregisterDependencySymbols(packageName, live.classMembers); }
        finally { indexLock.writeLock().unlock(); }
    }

    @Override
    public void ensureDependencyLoaded(@Nullable File currentFile, @Nullable String packageName) {
        if (packageName == null || packageName.isEmpty() || dependencies.hasPackageLoaded(packageName)) return;
        File root = currentFile != null ? PlatformFileOps.findProjectRoot(currentFile)
                : (projectRoot != null ? new File(projectRoot) : null);
        dependencies.ensureDependencyLoaded(root, packageName);
    }

    @NonNull @Override public Map<String, List<CompletionItem>> getDependencyExports() {
        indexLock.readLock().lock();
        try { return dependencies.getDependencyExportsSnapshot(); } finally { indexLock.readLock().unlock(); }
    }

    @NonNull @Override public Map<String, List<CompletionItem>> getDependencyMembers() {
        indexLock.readLock().lock();
        try { return dependencies.getDependencyMembersSnapshot(); } finally { indexLock.readLock().unlock(); }
    }

    @NonNull @Override public List<CompletionItem> getDependencyMembers(@Nullable String packageName) { return getDependencyMembers(null, packageName); }

    @NonNull
    @Override
    public List<CompletionItem> getDependencyMembers(@Nullable File currentFile, @Nullable String packageName) {
        if (packageName == null) return Collections.emptyList();
        ensureDependencyLoaded(currentFile, packageName);
        indexLock.readLock().lock();
        try { return dependencies.getPackageMembers(packageName); } finally { indexLock.readLock().unlock(); }
    }

    @NonNull @Override public List<CompletionItem> getExportsForPath(@Nullable String importPath) { return getExportsForPath(null, importPath); }
    @NonNull @Override public List<CompletionItem> getExportsForPath(@Nullable File currentFile, @Nullable String importPath) { return queries.getExportsForPath(currentFile, importPath); }

    @Override
    public void invalidateScope(@Nullable SymbolScope scope) {
        if (scope == null || indexLock.getReadHoldCount() > 0) return;
        indexLock.writeLock().lock();
        try {
            dependencies.invalidateScope(scope);
            if (scope == SymbolScope.PROJECT) live.clearInMemoryMaps();
        } finally {
            indexLock.writeLock().unlock();
        }
    }

    @Override public void putScopedSymbols(@Nullable SymbolScope scope, @Nullable String key, @Nullable List<CompletionItem> items) { dependencies.putScopedSymbols(scope, key, items); }
    @NonNull @Override public List<CompletionItem> getScopedSymbols(@Nullable SymbolScope scope, @Nullable String key) { return dependencies.getScopedSymbols(scope, key); }
    @NonNull @Override public List<CompletionItem> getAllScopedSymbols(@Nullable SymbolScope scope) { return dependencies.getAllScopedSymbols(scope); }

    @NonNull @Override public Set<String> getCssClassesForFile(@Nullable File file) { return queries.getOrLazyIndexCssMap(file, live.fileCssClasses); }
    @NonNull @Override public Set<String> getCssIdsForFile(@Nullable File file) { return queries.getOrLazyIndexCssMap(file, live.fileCssIds); }
    @NonNull @Override public Map<String, String> getCssVariablesForFile(@Nullable File file) { return queries.getCssVariablesForFile(file); }
    @Override public void collectCssSelectorsRecursively(@Nullable File file, @NonNull Set<String> classNames, @NonNull Set<String> cssIds, @Nullable Set<String> visited) { queries.collectCssSelectorsRecursively(file, classNames, cssIds, null, visited); }
    @Override public void collectCssSelectorsRecursively(@Nullable File file, @NonNull Set<String> classNames, @NonNull Set<String> cssIds, @Nullable Map<String, String> cssVars, @Nullable Set<String> visited) { queries.collectCssSelectorsRecursively(file, classNames, cssIds, cssVars, visited); }
    @Override public void collectJsSymbolsRecursively(@Nullable File file, @NonNull Map<String, CompletionItem> targetSymbols, @Nullable Set<String> visited) { queries.collectJsSymbolsRecursively(file, targetSymbols, visited); }
    @NonNull @Override public Map<String, CompletionItem> getJsSymbolsForFile(@Nullable File file) { return queries.getJsSymbolsForFile(file); }
    @NonNull @Override public Map<String, CompletionItem> getJsSymbolsForFile(@Nullable String uri) { return queries.getJsSymbolsForFile(uri); }
    @NonNull @Override public List<CompletionItem> getJsFileExports(@Nullable String uri) { return queries.getJsFileExports(uri); }
    @Nullable @Override public String readLiveOrDiskText(@Nullable File file) { return live.readFileText(file); }

    @NonNull
    List<IndexSymbolEntry> extractSegmentSymbolsForFile(@NonNull File file, @NonNull String relPath, int fileId,
                                                        @NonNull Set<String> classNames, @NonNull Set<String> cssIds,
                                                        @NonNull Set<String> htmlIds) {
        return queries.extractSegmentSymbolsForFile(file, relPath, fileId, classNames, cssIds, htmlIds);
    }

    void setFileSelectorsForTest(@Nullable String absolutePath, @Nullable Set<String> cssClasses,
                                 @Nullable Set<String> cssIds, @Nullable Set<String> htmlClasses,
                                 @Nullable Set<String> htmlIds, @Nullable Map<String, String> cssVars) {
        queries.setFileSelectorsForTest(absolutePath, cssClasses, cssIds, htmlClasses, htmlIds, cssVars);
    }
}
