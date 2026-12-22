package com.cocode.vcode.ide.core.lsp.index;

import com.cocode.vcode.ide.core.autocomplete.SymbolScope;
import com.cocode.vcode.ide.core.lsp.SymbolEntry;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.io.File;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Unified contract for the workspace symbol index, combining live editor overlays,
 * segmented disk persistence, cross-file navigation queries, and dependency type lookups.
 */
public interface WorkspaceIndex {

    interface WorkspaceIndexProvider {
        @NonNull
        WorkspaceIndex getIndex();
    }

    final class Global {
        private static volatile WorkspaceIndex active;

        private Global() {
        }

        public static void set(@Nullable WorkspaceIndex index) {
            active = index;
        }

        @NonNull
        public static WorkspaceIndex get() {
            WorkspaceIndex current = active;
            if (current == null) {
                synchronized (Global.class) {
                    current = active;
                    if (current == null) {
                        for (WorkspaceIndexProvider provider : java.util.ServiceLoader.load(
                                WorkspaceIndexProvider.class, WorkspaceIndex.class.getClassLoader())) {
                            current = provider.getIndex();
                            if (current != null) {
                                active = current;
                                break;
                            }
                        }
                    }
                }
            }
            if (current == null) {
                throw new IllegalStateException("No WorkspaceIndex installed or registered via ServiceLoader");
            }
            return current;
        }
    }

    @NonNull
    static WorkspaceIndex getInstance() {
        return Global.get();
    }

    @Nullable
    String getProjectRoot();

    void setProjectRoot(@Nullable String root);

    void initialize(@Nullable File rootDir);

    void indexProject(@Nullable File root);

    void indexProject(@Nullable File root, @Nullable Runnable onComplete);

    void buildIndex(@Nullable File rootDir);

    void buildIndex(@Nullable File rootDir, @Nullable Runnable onComplete);

    void indexProjectIncremental(@Nullable File root);

    void indexProjectIncremental(@Nullable File root, @Nullable Runnable onComplete);

    void indexFilesDelta(@Nullable File root,
                         @Nullable Collection<File> dirtyFiles,
                         @Nullable Collection<File> deletedFiles);

    void indexFilesDelta(@Nullable File root,
                         @Nullable Collection<File> dirtyFiles,
                         @Nullable Collection<File> deletedFiles,
                         @Nullable Runnable onComplete);

    void onPathRenamed(@Nullable String oldPathOrUri, @Nullable String newPathOrUri);

    default void onFileRenamed(@Nullable String oldPathOrUri, @Nullable String newPathOrUri) {
        onPathRenamed(oldPathOrUri, newPathOrUri);
    }

    void onFileDeleted(@Nullable File file);

    void onDirectoryDeleted(@Nullable File dir);

    void removeFileFromIndex(@Nullable File file);

    void removeFileFromIndex(@Nullable String pathOrUri);

    void onFileSaved(@Nullable String uriOrPath);

    void flushFileSegmentToDisk(@Nullable File file);

    void invalidateFile(@Nullable String absolutePath);

    void updateFileSilently(@Nullable File file);

    void updateFileFromIndex(@Nullable File file);

    void clear();

    void reset();

    void close();

    void clearInMemorySymbols();

    boolean isBuilding();

    boolean isIncrementalScanRunning();

    boolean isIndexing();

    void addProgressListener(@Nullable IndexingProgressListener listener);

    void removeProgressListener(@Nullable IndexingProgressListener listener);

    @NonNull
    ReentrantReadWriteLock getIndexLock();

    @NonNull
    default Set<String> getTrackedFiles() {
        return java.util.Collections.emptySet();
    }

    @NonNull
    InvertedSymbolIndex getInvertedIndex();

    void updateDocument(@Nullable TextSnapshot doc);

    void updateDocument(@Nullable File file);

    void updateDocumentSnapshot(@Nullable String uri, @Nullable String text, @Nullable String languageId);

    @Nullable
    TextSnapshot getDocument(@Nullable String uri);

    @NonNull
    Collection<TextSnapshot> getDocuments();

    boolean hasDocument(@Nullable File file);

    void closeDocument(@Nullable String uri);

    void removeDocument(@Nullable String uri);

    void revertToDisk(@Nullable File file);

    void reindexFile(@Nullable File file);

    void reindexFile(@Nullable File file, @Nullable String content);

    void indexFile(@Nullable File file);

    void updateFileSymbols(@Nullable String uri, @Nullable List<SymbolEntry> symbols);

    void invalidateSymbols(@Nullable String uri);

    void updateParseResult(@Nullable String uri, @Nullable IndexedParseState result);

    @Nullable
    IndexedParseState getParseResult(@Nullable String uri);

    @Nullable
    IndexedParseState getOrParseJsFile(@Nullable String uri);

    @Nullable
    IndexedParseState getOrParseJsFile(@Nullable File file);

    @Nullable
    ExportTableSnapshot getExportTable(@Nullable String uri);

    @NonNull
    List<ExportRef> getExportsByPrefix(@Nullable String prefix);

    @NonNull
    List<IndexSymbolEntry> queryPrefix(@Nullable String keyPrefix);

    @NonNull
    List<IndexSymbolEntry> queryPrefix(@Nullable String keyPrefix, int limit);

    @NonNull
    List<IndexSymbolEntry> queryExact(@Nullable String exactKey);

    @NonNull
    List<SymbolEntry> searchSymbols(@Nullable String query, int maxResults);

    @NonNull
    List<SymbolEntry> findSymbolsByPrefix(@Nullable String prefix);

    @NonNull
    List<SymbolEntry> getFileSymbols(@Nullable String uri);

    @Nullable
    LspLocation findDefinition(@Nullable String name);

    @NonNull
    List<LspLocation> findDefinitions(@Nullable String name);

    @NonNull
    List<LspLocation> findReferences(@Nullable String name);

    @NonNull
    List<LspLocation> findFileUsages(@Nullable String filename);

    @NonNull
    List<String> getAllUris();

    boolean isClassicScriptFile(@Nullable File jsFile);

    boolean isExplicitModuleScriptFile(@Nullable File jsFile);

    @NonNull
    List<CompletionItem> getCssClassItems();

    @NonNull
    List<CompletionItem> getCssIdItems();

    @NonNull
    List<CompletionItem> getHtmlIdItems();

    @NonNull
    List<CompletionItem> getHtmlClassItems();

    @NonNull
    List<CompletionItem> getCssVariableItems();

    @NonNull
    List<CompletionItem> getClassMembers(@Nullable String className);

    @NonNull
    Set<String> getAllClassNames();

    void registerDependencySymbols(@Nullable String packageName,
                                   @Nullable List<CompletionItem> members,
                                   @Nullable List<CompletionItem> exports);

    void unregisterDependencySymbols(@Nullable String packageName);

    void ensureDependencyLoaded(@Nullable File currentFile, @Nullable String packageName);

    @NonNull
    Map<String, List<CompletionItem>> getDependencyExports();

    @NonNull
    Map<String, List<CompletionItem>> getDependencyMembers();

    @NonNull
    List<CompletionItem> getDependencyMembers(@Nullable String packageName);

    @NonNull
    List<CompletionItem> getDependencyMembers(@Nullable File currentFile, @Nullable String packageName);

    @NonNull
    List<CompletionItem> getExportsForPath(@Nullable String importPath);

    @NonNull
    List<CompletionItem> getExportsForPath(@Nullable File currentFile, @Nullable String importPath);

    void invalidateScope(@Nullable SymbolScope scope);

    void putScopedSymbols(@Nullable SymbolScope scope,
                          @Nullable String key,
                          @Nullable List<CompletionItem> items);

    @NonNull
    List<CompletionItem> getScopedSymbols(@Nullable SymbolScope scope, @Nullable String key);

    @NonNull
    List<CompletionItem> getAllScopedSymbols(@Nullable SymbolScope scope);

    @NonNull
    Set<String> getCssClassesForFile(@Nullable File file);

    @NonNull
    Set<String> getCssIdsForFile(@Nullable File file);

    @NonNull
    Map<String, String> getCssVariablesForFile(@Nullable File file);

    void collectCssSelectorsRecursively(@Nullable File file,
                                        @NonNull Set<String> classNames,
                                        @NonNull Set<String> cssIds,
                                        @Nullable Set<String> visited);

    void collectCssSelectorsRecursively(@Nullable File file,
                                        @NonNull Set<String> classNames,
                                        @NonNull Set<String> cssIds,
                                        @Nullable Map<String, String> cssVars,
                                        @Nullable Set<String> visited);

    void collectJsSymbolsRecursively(@Nullable File file,
                                     @NonNull Map<String, CompletionItem> targetSymbols,
                                     @Nullable Set<String> visited);

    @NonNull
    Map<String, CompletionItem> getJsSymbolsForFile(@Nullable String uri);

    @NonNull
    Map<String, CompletionItem> getJsSymbolsForFile(@Nullable File file);

    @NonNull
    List<CompletionItem> getJsFileExports(@Nullable String uri);

    @Nullable
    default String readLiveOrDiskText(@Nullable File file) {
        if (file == null) return null;
        TextSnapshot snap = getDocument(file.getAbsolutePath());
        return snap != null ? snap.getText() : null;
    }

    default boolean isExportedSymbolConsumedExternally(@Nullable String originUri,
                                                       @Nullable String symbolName,
                                                       boolean isDefault) {
        return false;
    }

    default void addCrossFileInvalidationListener(@Nullable CrossFileInvalidationListener listener) {
    }

    default void removeCrossFileInvalidationListener(@Nullable CrossFileInvalidationListener listener) {
    }

    class ExportRef {
        public final String name;
        public final String sourceUri;

        public ExportRef(String name, String sourceUri) {
            this.name = name;
            this.sourceUri = sourceUri;
        }
    }
}
