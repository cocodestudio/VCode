package com.cocode.vcode.ide.core.lsp.index;

import com.cocode.vcode.ide.core.autocomplete.SymbolScope;
import com.cocode.vcode.ide.core.events.IdeEventBus;
import com.cocode.vcode.ide.core.lsp.SymbolEntry;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.platform.PlatformFileOps;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.core.vfs.VfsLifecycleHooks;

import java.io.File;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Compatibility facade over {@link WorkspaceIndexCoordinator} implementing {@link WorkspaceIndex}.
 * Preserves existing singleton and {@code IdeAppGraph} wiring for callers not yet injecting {@link WorkspaceIndex}.
 */
public class WorkspaceIndexService implements WorkspaceIndex {

    public static final long LIVE_BUFFER_DEBOUNCE_MS = WorkspaceIndexCoordinator.LIVE_BUFFER_DEBOUNCE_MS;
    private static volatile WorkspaceIndexService sInstance;
    private final WorkspaceIndexCoordinator coordinator;

    public WorkspaceIndexService(@NonNull IdeScheduler scheduler, @NonNull IdeEventBus eventBus) {
        this.coordinator = new WorkspaceIndexCoordinator(scheduler, eventBus);
    }

    WorkspaceIndexService() {
        this.coordinator = new WorkspaceIndexCoordinator();
    }

    public static WorkspaceIndexService getInstance() {
        if (sInstance == null) {
            synchronized (WorkspaceIndexService.class) {
                if (sInstance == null) sInstance = new WorkspaceIndexService();
            }
        }
        WorkspaceIndex.Global.set(sInstance);
        return sInstance;
    }

    private static final VfsLifecycleHooks.Listener VFS_HOOK = new VfsLifecycleHooks.Listener() {
        @Override
        public void onDirectoryDeleted(@NonNull File dir) {
            getInstance().onDirectoryDeleted(dir);
        }

        @Override
        public void onFileDeleted(@NonNull File file) {
            getInstance().removeFileFromIndex(file);
        }

        @Override
        public void onPathRenamed(@NonNull String oldPath, @NonNull String newPath) {
            getInstance().onPathRenamed(oldPath, newPath);
        }
    };

    static {
        VfsLifecycleHooks.register(VFS_HOOK);
    }

    public static void installInstance(@NonNull WorkspaceIndexService custom) {
        VfsLifecycleHooks.register(VFS_HOOK);
        WorkspaceIndexService prev = sInstance;
        sInstance = custom;
        WorkspaceIndex.Global.set(custom);
        if (prev != null && prev != custom) {
            prev.close();
        }
    }

    public static void resetForTest() {
        WorkspaceIndexService prev = sInstance;
        sInstance = null;
        WorkspaceIndex.Global.set(null);
        if (prev != null) {
            prev.close();
        }
    }
    public static File getProjectRoot(@Nullable File file) { return PlatformFileOps.findProjectRoot(file); }

    @NonNull public WorkspaceIndexCoordinator getCoordinator() { return coordinator; }
    @Nullable @Override public String getProjectRoot() { return coordinator.getProjectRoot(); }
    @Override public void setProjectRoot(@Nullable String root) { coordinator.setProjectRoot(root); }
    @Nullable public SegmentedSymbolStore getSegmentedStore() { return coordinator.getSegmentedStore(); }
    @Nullable public SegmentedSymbolStore getSymbolStore() { return coordinator.getSymbolStore(); }
    public void setSegmentedStoreForTesting(@Nullable SegmentedSymbolStore store, @Nullable String root) { coordinator.setSegmentedStoreForTesting(store, root); }
    @Nullable public IndexCatalog getCatalog() { return coordinator.getCatalog(); }
    @NonNull @Override public java.util.Set<String> getTrackedFiles() { return coordinator.getTrackedFiles(); }
    @NonNull @Override public ReentrantReadWriteLock getIndexLock() { return coordinator.getIndexLock(); }
    @NonNull @Override public InvertedSymbolIndex getInvertedIndex() { return coordinator.getInvertedIndex(); }

    @NonNull @Override public List<IndexSymbolEntry> queryPrefix(@Nullable String keyPrefix) { return coordinator.queryPrefix(keyPrefix); }
    @NonNull @Override public List<IndexSymbolEntry> queryPrefix(@Nullable String keyPrefix, int limit) { return coordinator.queryPrefix(keyPrefix, limit); }
    @NonNull @Override public List<IndexSymbolEntry> queryExact(@Nullable String exactKey) { return coordinator.queryExact(exactKey); }
    @Override public boolean isClassicScriptFile(@Nullable File jsFile) { return coordinator.isClassicScriptFile(jsFile); }
    @Override public boolean isExplicitModuleScriptFile(@Nullable File jsFile) { return coordinator.isExplicitModuleScriptFile(jsFile); }
    @Override public boolean isExportedSymbolConsumedExternally(@Nullable String originUri, @Nullable String symbolName, boolean isDefault) { return coordinator.isExportedSymbolConsumedExternally(originUri, symbolName, isDefault); }
    @Override public void addCrossFileInvalidationListener(@Nullable CrossFileInvalidationListener listener) { coordinator.addCrossFileInvalidationListener(listener); }
    @Override public void removeCrossFileInvalidationListener(@Nullable CrossFileInvalidationListener listener) { coordinator.removeCrossFileInvalidationListener(listener); }
    @NonNull public CrossFileUsageGraph getCrossFileUsageGraph() { return coordinator.getCrossFileUsageGraph(); }

    @Override public void addProgressListener(@Nullable IndexingProgressListener listener) { coordinator.addProgressListener(listener); }
    @Override public void removeProgressListener(@Nullable IndexingProgressListener listener) { coordinator.removeProgressListener(listener); }
    @Override public boolean isBuilding() { return coordinator.isBuilding(); }
    @Override public boolean isIncrementalScanRunning() { return coordinator.isIncrementalScanRunning(); }
    @Override public boolean isIndexing() { return coordinator.isIndexing(); }

    @Override public void initialize(@Nullable File rootDir) { coordinator.initialize(rootDir); }
    @Override public void indexProject(@Nullable File root) { coordinator.indexProject(root); }
    @Override public void indexProject(@Nullable File root, @Nullable Runnable onComplete) { coordinator.indexProject(root, onComplete); }
    @Override public void buildIndex(@Nullable File rootDir) { coordinator.buildIndex(rootDir); }
    @Override public void buildIndex(@Nullable File rootDir, @Nullable Runnable onComplete) { coordinator.buildIndex(rootDir, onComplete); }
    @Override public void indexProjectIncremental(@Nullable File root) { coordinator.indexProjectIncremental(root); }
    @Override public void indexProjectIncremental(@Nullable File root, @Nullable Runnable onComplete) { coordinator.indexProjectIncremental(root, onComplete); }
    @Override public void indexFilesDelta(@Nullable File root, @Nullable Collection<File> dirtyFiles, @Nullable Collection<File> deletedFiles) { coordinator.indexFilesDelta(root, dirtyFiles, deletedFiles); }
    @Override public void indexFilesDelta(@Nullable File root, @Nullable Collection<File> dirtyFiles, @Nullable Collection<File> deletedFiles, @Nullable Runnable onComplete) { coordinator.indexFilesDelta(root, dirtyFiles, deletedFiles, onComplete); }

    @Override public void reset() { coordinator.reset(); }
    @Override public void clear() { coordinator.clear(); }
    @Override public void close() { coordinator.close(); }
    @Override public void clearInMemorySymbols() { coordinator.clearInMemorySymbols(); }

    @Override public void updateDocument(@Nullable TextSnapshot doc) { coordinator.updateDocument(doc); }
    @Override public void updateDocument(@Nullable File file) { coordinator.updateDocument(file); }
    @Override public void updateDocumentSnapshot(@Nullable String uri, @Nullable String text, @Nullable String languageId) { coordinator.updateDocumentSnapshot(uri, text, languageId); }
    @Override public void onFileSaved(@Nullable String uriOrPath) { coordinator.onFileSaved(uriOrPath); }
    @Override public void flushFileSegmentToDisk(@Nullable File file) { coordinator.flushFileSegmentToDisk(file); }
    @Nullable @Override public TextSnapshot getDocument(@Nullable String uri) { return coordinator.getDocument(uri); }
    @NonNull @Override public Collection<TextSnapshot> getDocuments() { return coordinator.getDocuments(); }
    @Override public boolean hasDocument(@Nullable File file) { return coordinator.hasDocument(file); }
    @Override public void closeDocument(@Nullable String uri) { coordinator.closeDocument(uri); }
    @Override public void removeDocument(@Nullable String uri) { coordinator.removeDocument(uri); }
    @Override public void revertToDisk(@Nullable File file) { coordinator.revertToDisk(file); }
    @Override public void reindexFile(@Nullable File file) { coordinator.reindexFile(file); }
    @Override public void reindexFile(@Nullable File file, @Nullable String content) { coordinator.reindexFile(file, content); }
    @Override public void updateFileSymbols(@Nullable String uri, @Nullable List<SymbolEntry> symbols) { coordinator.updateFileSymbols(uri, symbols); }
    @Override public void invalidateSymbols(@Nullable String uri) { coordinator.invalidateSymbols(uri); }
    @Override public void invalidateFile(@Nullable String absolutePath) { coordinator.invalidateFile(absolutePath); }
    @Override public void removeFileFromIndex(@Nullable String pathOrUri) { coordinator.removeFileFromIndex(pathOrUri); }
    @Override public void onFileDeleted(@Nullable File file) { coordinator.onFileDeleted(file); }
    @Override public void removeFileFromIndex(@Nullable File file) { coordinator.removeFileFromIndex(file); }
    @Override public void onPathRenamed(@Nullable String oldPathOrUri, @Nullable String newPathOrUri) { coordinator.onPathRenamed(oldPathOrUri, newPathOrUri); }
    @Override public void onDirectoryDeleted(@Nullable File dir) { coordinator.onDirectoryDeleted(dir); }
    @Override public void updateFileSilently(@Nullable File file) { coordinator.updateFileSilently(file); }
    @Override public void updateFileFromIndex(@Nullable File file) { coordinator.updateFileFromIndex(file); }
    public void indexFileSyncForTest(@Nullable File file) { coordinator.indexFileSyncForTest(file); }
    public void setFileSelectorsForTest(@Nullable String absolutePath, @Nullable Set<String> cssClasses, @Nullable Set<String> cssIds, @Nullable Set<String> htmlClasses, @Nullable Set<String> htmlIds, @Nullable Map<String, String> cssVars) { coordinator.setFileSelectorsForTest(absolutePath, cssClasses, cssIds, htmlClasses, htmlIds, cssVars); }
    @Override public void indexFile(@Nullable File file) { coordinator.indexFile(file); }
    @NonNull List<IndexSymbolEntry> extractSegmentSymbolsForFile(@NonNull File file, @NonNull String relPath, int fileId, @NonNull Set<String> classNames, @NonNull Set<String> cssIds, @NonNull Set<String> htmlIds) { return coordinator.extractSegmentSymbolsForFile(file, relPath, fileId, classNames, cssIds, htmlIds); }

    @Override public void updateParseResult(@Nullable String uri, @Nullable IndexedParseState result) { coordinator.updateParseResult(uri, result); }
    @Nullable @Override public IndexedParseState getParseResult(@Nullable String uri) { return coordinator.getParseResult(uri); }
    @Nullable @Override public IndexedParseState getOrParseJsFile(@Nullable String uri) { return coordinator.getOrParseJsFile(uri); }
    @Nullable @Override public IndexedParseState getOrParseJsFile(@Nullable File file) { return coordinator.getOrParseJsFile(file); }
    @Nullable @Override public ExportTableSnapshot getExportTable(@Nullable String uri) { return coordinator.getExportTable(uri); }
    @NonNull @Override public List<WorkspaceIndex.ExportRef> getExportsByPrefix(@Nullable String prefix) { return coordinator.getExportsByPrefix(prefix); }

    @NonNull @Override public List<SymbolEntry> searchSymbols(@Nullable String query, int maxResults) { return coordinator.searchSymbols(query, maxResults); }
    @NonNull @Override public List<SymbolEntry> findSymbolsByPrefix(@Nullable String prefix) { return coordinator.findSymbolsByPrefix(prefix); }
    @NonNull @Override public List<SymbolEntry> getFileSymbols(@Nullable String uri) { return coordinator.getFileSymbols(uri); }
    @Nullable @Override public LspLocation findDefinition(@Nullable String name) { return coordinator.findDefinition(name); }
    @NonNull @Override public List<LspLocation> findDefinitions(@Nullable String name) { return coordinator.findDefinitions(name); }
    @NonNull @Override public List<LspLocation> findReferences(@Nullable String name) { return coordinator.findReferences(name); }
    @NonNull @Override public List<LspLocation> findFileUsages(@Nullable String filename) { return coordinator.findFileUsages(filename); }
    @NonNull @Override public List<String> getAllUris() { return coordinator.getAllUris(); }

    @NonNull @Override public List<CompletionItem> getCssClassItems() { return coordinator.getCssClassItems(); }
    @NonNull @Override public List<CompletionItem> getCssIdItems() { return coordinator.getCssIdItems(); }
    @NonNull @Override public List<CompletionItem> getHtmlIdItems() { return coordinator.getHtmlIdItems(); }
    @NonNull @Override public List<CompletionItem> getHtmlClassItems() { return coordinator.getHtmlClassItems(); }
    @NonNull @Override public List<CompletionItem> getCssVariableItems() { return coordinator.getCssVariableItems(); }
    @NonNull @Override public List<CompletionItem> getClassMembers(@Nullable String className) { return coordinator.getClassMembers(className); }
    @NonNull @Override public Set<String> getAllClassNames() { return coordinator.getAllClassNames(); }

    @Override public void registerDependencySymbols(@Nullable String packageName, @Nullable List<CompletionItem> members, @Nullable List<CompletionItem> exports) { coordinator.registerDependencySymbols(packageName, members, exports); }
    @Override public void unregisterDependencySymbols(@Nullable String packageName) { coordinator.unregisterDependencySymbols(packageName); }
    @Override public void ensureDependencyLoaded(@Nullable File currentFile, @Nullable String packageName) { coordinator.ensureDependencyLoaded(currentFile, packageName); }
    @NonNull @Override public Map<String, List<CompletionItem>> getDependencyExports() { return coordinator.getDependencyExports(); }
    @NonNull @Override public Map<String, List<CompletionItem>> getDependencyMembers() { return coordinator.getDependencyMembers(); }
    @NonNull @Override public List<CompletionItem> getDependencyMembers(@Nullable String packageName) { return coordinator.getDependencyMembers(packageName); }
    @NonNull @Override public List<CompletionItem> getDependencyMembers(@Nullable File currentFile, @Nullable String packageName) { return coordinator.getDependencyMembers(currentFile, packageName); }
    @NonNull @Override public List<CompletionItem> getExportsForPath(@Nullable String importPath) { return coordinator.getExportsForPath(importPath); }
    @NonNull @Override public List<CompletionItem> getExportsForPath(@Nullable File currentFile, @Nullable String importPath) { return coordinator.getExportsForPath(currentFile, importPath); }

    @Override public void invalidateScope(@Nullable SymbolScope scope) { coordinator.invalidateScope(scope); }
    @Override public void putScopedSymbols(@Nullable SymbolScope scope, @Nullable String key, @Nullable List<CompletionItem> items) { coordinator.putScopedSymbols(scope, key, items); }
    @NonNull @Override public List<CompletionItem> getScopedSymbols(@Nullable SymbolScope scope, @Nullable String key) { return coordinator.getScopedSymbols(scope, key); }
    @NonNull @Override public List<CompletionItem> getAllScopedSymbols(@Nullable SymbolScope scope) { return coordinator.getAllScopedSymbols(scope); }

    @NonNull @Override public Set<String> getCssClassesForFile(@Nullable File file) { return coordinator.getCssClassesForFile(file); }
    @NonNull @Override public Set<String> getCssIdsForFile(@Nullable File file) { return coordinator.getCssIdsForFile(file); }
    @NonNull @Override public Map<String, String> getCssVariablesForFile(@Nullable File file) { return coordinator.getCssVariablesForFile(file); }
    @Override public void collectCssSelectorsRecursively(@Nullable File file, @NonNull Set<String> classNames, @NonNull Set<String> cssIds, @Nullable Set<String> visited) { coordinator.collectCssSelectorsRecursively(file, classNames, cssIds, visited); }
    @Override public void collectCssSelectorsRecursively(@Nullable File file, @NonNull Set<String> classNames, @NonNull Set<String> cssIds, @Nullable Map<String, String> cssVars, @Nullable Set<String> visited) { coordinator.collectCssSelectorsRecursively(file, classNames, cssIds, cssVars, visited); }
    @Override public void collectJsSymbolsRecursively(@Nullable File file, @NonNull Map<String, CompletionItem> targetSymbols, @Nullable Set<String> visited) { coordinator.collectJsSymbolsRecursively(file, targetSymbols, visited); }
    @NonNull @Override public Map<String, CompletionItem> getJsSymbolsForFile(@Nullable String uri) { return coordinator.getJsSymbolsForFile(uri); }
    @NonNull @Override public Map<String, CompletionItem> getJsSymbolsForFile(@Nullable File file) { return coordinator.getJsSymbolsForFile(file); }
    @NonNull @Override public List<CompletionItem> getJsFileExports(@Nullable String uri) { return coordinator.getJsFileExports(uri); }
    @Nullable @Override public String readLiveOrDiskText(@Nullable File file) { return coordinator.readLiveOrDiskText(file); }

    public static class ExportRef extends WorkspaceIndex.ExportRef {
        public ExportRef(String name, String sourceUri) { super(name, sourceUri); }
    }
}
