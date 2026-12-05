package com.cocode.vcode.ide.core.lsp.index;

import com.cocode.vcode.ide.core.editor.search.SearchEngine;
import com.cocode.vcode.ide.core.language.api.ExtractedFileSymbols;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.language.api.LanguagePlugin;
import com.cocode.vcode.ide.core.language.api.SymbolIndexExtractor;
import com.cocode.vcode.ide.core.language.api.SymbolSyntaxUtils;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.language.treesitter.SyntaxTreePort;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterNativePort;
import com.cocode.vcode.ide.core.lsp.SymbolEntry;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.presentation.CompletionPresentationNormalizer;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.model.SearchResult;
import com.cocode.vcode.ide.core.platform.PlatformFileOps;
import com.cocode.vcode.ide.core.platform.VfsUri;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Pure-Java query, navigation, segment hydration, and recursive selector/import lookup helper
 * extracted from {@link WorkspaceIndexCoordinator}.
 */
final class WorkspaceIndexQueryHelper {

    private final WorkspaceIndexCoordinator owner;
    private final LiveOverlayIndex live;
    private final SegmentedDiskIndex disk;
    private final DependencyTypeIndex dependencies;
    private final ReentrantReadWriteLock indexLock;

    WorkspaceIndexQueryHelper(@NonNull WorkspaceIndexCoordinator owner,
                              @NonNull LiveOverlayIndex live,
                              @NonNull SegmentedDiskIndex disk,
                              @NonNull DependencyTypeIndex dependencies,
                              @NonNull ReentrantReadWriteLock indexLock) {
        this.owner = owner;
        this.live = live;
        this.disk = disk;
        this.dependencies = dependencies;
        this.indexLock = indexLock;
    }

    @NonNull
    List<IndexSymbolEntry> queryPrefix(@Nullable String keyPrefix, int limit) {
        if (keyPrefix == null) return Collections.emptyList();

        boolean needsLiveRefresh = isLiveOverlayPrefix(keyPrefix);
        if (needsLiveRefresh) {
            // Refresh open docs strictly BEFORE acquiring readLock() to prevent read-to-write deadlocks
            live.refreshOpenDocumentsIfNeeded(owner.getProjectRoot());
        }

        indexLock.readLock().lock();
        try {
            String effectivePrefix = keyPrefix.startsWith(SymbolKey.PREFIX_CSS_CLASS_SCOPED)
                    ? SymbolKey.PREFIX_CSS_CLASS + keyPrefix.substring(SymbolKey.PREFIX_CSS_CLASS_SCOPED.length())
                    : keyPrefix;
            int maxLimit = limit > 0 ? limit : Integer.MAX_VALUE;
            Map<String, IndexSymbolEntry> merged = new LinkedHashMap<>();
            String root = owner.getProjectRoot();
            String canonRoot = LiveOverlayIndex.normalizeCanonicalRoot(root);

            if (needsLiveRefresh) {
                live.mergeIntoPrefixResults(merged, keyPrefix, effectivePrefix, maxLimit, root, canonRoot);
            }

            if (disk.getStore() != null && merged.size() < maxLimit) {
                Set<String> prefixes = buildDiskQueryPrefixes(keyPrefix, effectivePrefix);
                IndexCatalog catalog = disk.getCatalog();
                for (String qPrefix : prefixes) {
                    if (merged.size() >= maxLimit) break;
                    List<IndexSymbolEntry> storeEntries = disk.query(SegmentSearchQuery.prefix(qPrefix, limit));
                    for (IndexSymbolEntry entry : storeEntries) {
                        if (entry == null || !LiveOverlayIndex.matchesBroadenedQueryFilter(keyPrefix, entry)) continue;
                        if (shouldSkipCatalogOrLive(catalog, entry, root)) continue;
                        merged.putIfAbsent(entry.getKey(), entry);
                        if (merged.size() >= maxLimit) break;
                    }
                }
            }
            return merged.isEmpty() ? Collections.emptyList() : new ArrayList<>(merged.values());
        } finally {
            indexLock.readLock().unlock();
        }
    }

    @NonNull
    List<IndexSymbolEntry> queryExact(@Nullable String exactKey) {
        if (exactKey == null || exactKey.isEmpty()) return Collections.emptyList();
        live.refreshOpenDocumentsIfNeeded(owner.getProjectRoot());

        indexLock.readLock().lock();
        try {
            String root = owner.getProjectRoot();
            String canonRoot = LiveOverlayIndex.normalizeCanonicalRoot(root);
            Map<String, IndexSymbolEntry> matched = new LinkedHashMap<>();
            for (IndexSymbolEntry candidate : queryPrefix(exactKey, 200)) {
                if (exactKey.equals(candidate.getKey())) {
                    matched.putIfAbsent(candidate.getKey(), candidate);
                }
            }
            if (disk.getStore() != null && matched.isEmpty()) {
                IndexCatalog catalog = disk.getCatalog();
                for (IndexSymbolEntry entry : disk.query(SegmentSearchQuery.exact(exactKey))) {
                    if (entry != null && LiveOverlayIndex.belongsToProject(root, root, canonRoot)
                            && !shouldSkipCatalogOrLive(catalog, entry, root)) {
                        matched.putIfAbsent(entry.getKey(), entry);
                    }
                }
            }
            return matched.isEmpty() ? Collections.emptyList() : new ArrayList<>(matched.values());
        } finally {
            indexLock.readLock().unlock();
        }
    }

    private boolean shouldSkipCatalogOrLive(@Nullable IndexCatalog catalog, @NonNull IndexSymbolEntry entry, @Nullable String root) {
        if (catalog == null || entry.getFileId() <= 0) return false;
        String relPath = catalog.getPathForFileId(entry.getFileId());
        if (relPath == null || catalog.getSegmentIdForFileId(entry.getFileId()) <= 0) return true;
        return root != null && live.hasLiveModifiedDocument(new File(root, relPath));
    }

    private static boolean isLiveOverlayPrefix(@NonNull String p) {
        return p.startsWith(SymbolKey.PREFIX_HTML_ID)
                || p.startsWith(SymbolKey.PREFIX_CSS_CLASS)
                || p.startsWith(SymbolKey.PREFIX_CSS_CLASS_SCOPED)
                || p.startsWith(SymbolKey.PREFIX_CSS_ID)
                || p.startsWith(SymbolKey.PREFIX_CSS_VARIABLE)
                || p.startsWith(SymbolKey.PREFIX_JS_GLOBAL)
                || p.startsWith(SymbolKey.PREFIX_JS_SYMBOL)
                || p.startsWith(SymbolKey.PREFIX_JS_EXPORT)
                || p.startsWith(SymbolKey.PREFIX_JS_EXPORT_SCOPED);
    }

    private static Set<String> buildDiskQueryPrefixes(@NonNull String keyPrefix, @NonNull String effectivePrefix) {
        Set<String> prefixes = new LinkedHashSet<>();
        prefixes.add(keyPrefix);
        if (!effectivePrefix.equals(keyPrefix)) prefixes.add(effectivePrefix);

        if (keyPrefix.startsWith(SymbolKey.PREFIX_CSS_CLASS) || keyPrefix.startsWith(SymbolKey.PREFIX_CSS_CLASS_SCOPED)) {
            prefixes.add(SymbolKey.PREFIX_CSS_CLASS);
            prefixes.add(SymbolKey.PREFIX_CSS_CLASS_SCOPED);
        } else if (keyPrefix.startsWith(SymbolKey.PREFIX_JS_GLOBAL)) {
            prefixes.add(SymbolKey.PREFIX_JS_SYMBOL);
        } else if (keyPrefix.startsWith(SymbolKey.PREFIX_JS_SYMBOL)) {
            prefixes.add(SymbolKey.PREFIX_JS_EXPORT_SCOPED + keyPrefix.substring(SymbolKey.PREFIX_JS_SYMBOL.length()));
        } else if (keyPrefix.startsWith(SymbolKey.PREFIX_JS_EXPORT)) {
            String afterExp = keyPrefix.substring(SymbolKey.PREFIX_JS_EXPORT.length());
            int hashIdx = afterExp.indexOf('#');
            prefixes.add(SymbolKey.PREFIX_JS_EXPORT_SCOPED + (hashIdx >= 0 ? afterExp.substring(hashIdx + 1).toLowerCase(Locale.ROOT) : ""));
        } else if (keyPrefix.startsWith(SymbolKey.PREFIX_JS_EXPORT_SCOPED)) {
            String afterScoped = keyPrefix.substring(SymbolKey.PREFIX_JS_EXPORT_SCOPED.length());
            int hashIdx = afterScoped.indexOf('#');
            prefixes.add(SymbolKey.PREFIX_JS_EXPORT + (hashIdx >= 0 ? afterScoped.substring(hashIdx + 1) : ""));
        }
        return prefixes;
    }

    @Nullable
    IndexedParseState getOrParseJsFile(@Nullable File file) {
        if (file == null) return null;
        if (file.getPath().startsWith("file://")) file = new File(file.getPath().substring(7));
        if (file.exists() && file.length() > 500 * 1024) return null;

        String uri = file.getAbsolutePath();
        IndexedParseState cached = owner.getParseResult(uri);
        TextSnapshot doc = live.documents.get(uri);
        if (doc == null) doc = live.documents.get(LiveOverlayIndex.canonicalize(uri));
        String currentContent = doc != null ? doc.getText() : null;

        if (cached != null && cached.hasSyntaxTree()) {
            if (currentContent != null && currentContent.equals(cached.getSourceText())) return cached;
            if (currentContent == null && cached.getSourceFile() != null && file.lastModified() <= cached.getFileLastModified()) {
                return cached;
            }
        }

        try {
            String content = currentContent != null ? currentContent : PlatformFileOps.readFile(file);
            if (content == null) return null;
            String lower = file.getName().toLowerCase(Locale.ROOT);
            String langId = (lower.endsWith(".ts") || lower.endsWith(".tsx")) ? "typescript" : "javascript";
            TextSnapshot parseSnap = new TextSnapshot(uri, Math.max(1, doc != null ? doc.getVersion() : 1), langId, content);
            LanguagePlugin plugin = LanguageHub.getInstance().getPlugin(langId);
            SymbolIndexExtractor extractor = plugin != null ? plugin.indexExtractor() : null;
            if (extractor == null) return null;
            String rel = owner.getProjectRoot() != null
                    ? SegmentedSymbolStore.getRelativePath(new File(owner.getProjectRoot()), file)
                    : file.getName();
            ExtractedFileSymbols bundle;
            if (TreeSitterNativePort.Global.get().isAvailable()) {
                try (CstLease lease = SyntaxTreePort.Global.get().acquireOrParse(uri, parseSnap, null)) {
                    bundle = extractor.extract(VfsUri.fromFile(file), rel, parseSnap, lease);
                }
            } else {
                bundle = extractor.extract(VfsUri.fromFile(file), rel, parseSnap, null);
            }
            IndexedParseState pr = bundle.getParseResult();
            if (pr != null) {
                owner.updateParseResult(uri, pr);
            }
            if (!bundle.getSymbolEntries().isEmpty()) {
                owner.updateFileSymbols(uri, bundle.getSymbolEntries());
            }
            return pr;
        } catch (Throwable ignored) {
            return null;
        }
    }

    @NonNull
    List<WorkspaceIndex.ExportRef> getExportsByPrefix(@Nullable String prefix) {
        String clean = prefix != null ? prefix : "";
        List<WorkspaceIndex.ExportRef> out = new ArrayList<>();
        for (ExportTableSnapshot table : live.exportTables.values()) {
            for (int i = 0; i < table.count; i++) {
                String name = table.exportName[i];
                if (name != null && name.startsWith(clean)) {
                    out.add(new WorkspaceIndex.ExportRef(name, table.exportSourceUri[i]));
                    if (out.size() >= 50) return out;
                }
            }
        }
        return out;
    }

    @NonNull
    List<SymbolEntry> searchSymbols(@Nullable String query, int maxResults) {
        if (query == null || query.isEmpty()) return Collections.emptyList();
        String lower = query.toLowerCase(Locale.US);
        List<SymbolEntry> results = new ArrayList<>();
        int limit = maxResults > 0 ? maxResults : 50;
        for (List<SymbolEntry> symbols : live.fileSymbols.values()) {
            for (SymbolEntry s : symbols) {
                if (s.name != null && s.name.toLowerCase(Locale.US).contains(lower)) {
                    results.add(s);
                    if (results.size() >= limit) return results;
                }
            }
        }
        return results;
    }

    @NonNull
    List<SymbolEntry> findSymbolsByPrefix(@Nullable String prefix) {
        if (prefix == null || prefix.isEmpty()) return Collections.emptyList();
        String lower = prefix.toLowerCase(Locale.US);
        List<SymbolEntry> results = new ArrayList<>();
        for (List<SymbolEntry> symbols : live.fileSymbols.values()) {
            for (SymbolEntry s : symbols) {
                if (s.name != null && s.name.toLowerCase(Locale.US).startsWith(lower)) {
                    results.add(s);
                    if (results.size() >= 50) return results;
                }
            }
        }
        return results;
    }

    @NonNull
    List<LspLocation> findDefinitions(@Nullable String name) {
        if (name == null || name.isEmpty()) return Collections.emptyList();
        List<LspLocation> locations = new ArrayList<>();
        List<InvertedSymbolIndex.Location> occs = live.invertedIndex.findOccurrences(name);
        if (!occs.isEmpty()) {
            for (InvertedSymbolIndex.Location loc : occs) {
                if (loc.uri == null || loc.uri.isEmpty()) continue;
                List<SymbolEntry> symbols = live.fileSymbols.get(loc.uri);
                if (symbols != null) {
                    for (SymbolEntry s : symbols) {
                        if (name.equals(s.name)) locations.add(new LspLocation(s.uri, s.range));
                    }
                } else if (new File(LiveOverlayIndex.stripFileScheme(loc.uri)).exists()) {
                    locations.add(loc.toLspLocation());
                }
            }
            if (!locations.isEmpty()) return locations;
        }
        for (List<SymbolEntry> symbols : live.fileSymbols.values()) {
            for (SymbolEntry s : symbols) {
                if (name.equals(s.name)) locations.add(new LspLocation(s.uri, s.range));
            }
        }
        return locations;
    }

    @NonNull
    List<LspLocation> findFileUsages(@Nullable String filename) {
        List<LspLocation> locations = new ArrayList<>();
        if (filename == null || filename.isEmpty()) return locations;
        SearchEngine searchEngine = new SearchEngine();
        String root = owner.getProjectRoot();
        if (root != null) {
            for (SearchEngine.WorkspaceMatch wm : searchEngine.searchWorkspace(
                    new File(root), filename, false, false, false, live.invertedIndex, DefaultVirtualFileSystem.getInstance())) {
                addSearchMatches(locations, wm.uri, filename.length(), wm.matches);
            }
            return locations;
        }
        for (TextSnapshot doc : live.documents.values()) {
            String docText = doc.getText();
            if (docText.contains(filename)) {
                addSearchMatches(locations, doc.getUri(), filename.length(), searchEngine.find(filename, docText, false, false, false));
            }
        }
        return locations;
    }

    private static void addSearchMatches(List<LspLocation> out, String uri, int len, List<SearchResult> results) {
        for (SearchResult r : results) {
            out.add(new LspLocation(uri, new LspRange(
                    new LspPosition(r.lineNumber - 1, r.columnStart - 1),
                    new LspPosition(r.lineNumber - 1, r.columnStart - 1 + len))));
        }
    }

    @NonNull
    List<String> getAllUris() {
        Set<String> set = new LinkedHashSet<>();
        Set<String> seenCanonical = new HashSet<>();
        for (String uri : live.documents.keySet()) addCanonicalUri(uri, set, seenCanonical);
        for (String uri : live.fileSymbols.keySet()) addCanonicalUri(uri, set, seenCanonical);
        return new ArrayList<>(set);
    }

    private static void addCanonicalUri(String uri, Set<String> out, Set<String> seenCanonical) {
        String canon = LiveOverlayIndex.canonicalize(uri);
        if (canon != null) {
            String resolved = LiveOverlayIndex.canonicalizeFilePath(new File(canon));
            if (seenCanonical.add(resolved != null ? resolved : canon)) out.add(canon);
        }
    }

    boolean isClassicScriptFile(@Nullable File jsFile) {
        if (jsFile == null) return false;
        String lowerName = jsFile.getName().toLowerCase(Locale.US);
        if (lowerName.endsWith(".mjs") || lowerName.endsWith(".ts") || lowerName.endsWith(".tsx")) return false;
        int flags = getHtmlScriptRefFlags(jsFile);
        return (flags & 2) == 0 && (flags & 1) != 0;
    }

    boolean isExplicitModuleScriptFile(@Nullable File jsFile) {
        if (jsFile == null) return false;
        String lowerName = jsFile.getName().toLowerCase(Locale.US);
        if (lowerName.endsWith(".mjs") || lowerName.endsWith(".ts") || lowerName.endsWith(".tsx")) return true;
        return (getHtmlScriptRefFlags(jsFile) & 2) != 0;
    }

    private int getHtmlScriptRefFlags(@NonNull File jsFile) {
        String targetCanon = LiveOverlayIndex.canonicalizeFilePath(jsFile);
        if (targetCanon == null) return 0;
        int flags = 0;
        String root = owner.getProjectRoot();
        String canonRoot = LiveOverlayIndex.normalizeCanonicalRoot(root);
        Set<String> checkedHtml = new HashSet<>();

        for (TextSnapshot doc : new ArrayList<>(live.documents.values())) {
            if (doc == null) continue;
            String clean = LiveOverlayIndex.stripFileScheme(doc.getUri());
            if (!isHtmlFileName(clean) || !LiveOverlayIndex.belongsToProject(clean, root, canonRoot)) continue;
            File htmlFile = new File(clean);
            String htmlCanon = LiveOverlayIndex.canonicalizeFilePath(htmlFile);
            if (htmlCanon != null && !checkedHtml.add(htmlCanon)) continue;
            flags |= inspectHtmlScriptRefs(doc.getText(), htmlFile, targetCanon);
            if ((flags & 2) != 0) return flags;
        }

        List<File> diskCandidates = new ArrayList<>();
        if (disk.getCatalog() != null && root != null) {
            for (String rel : disk.getCatalog().getTrackedFiles()) {
                if (isHtmlFileName(rel)) diskCandidates.add(new File(root, rel));
            }
        }
        File parentDir = jsFile.getParentFile();
        addHtmlFilesInDirectory(parentDir, diskCandidates);
        if (parentDir != null) addHtmlFilesInDirectory(parentDir.getParentFile(), diskCandidates);
        addHtmlFilesInDirectory(root != null && !root.isEmpty() ? new File(root) : PlatformFileOps.findProjectRoot(jsFile), diskCandidates);

        for (File htmlFile : diskCandidates) {
            if (htmlFile == null || !htmlFile.exists() || !htmlFile.isFile() || htmlFile.length() > 512 * 1024) continue;
            String htmlCanon = LiveOverlayIndex.canonicalizeFilePath(htmlFile);
            if (htmlCanon == null || !checkedHtml.add(htmlCanon)) continue;
            String htmlText = live.readFileText(htmlFile);
            if (htmlText == null || !htmlText.contains("<script")) continue;
            flags |= inspectHtmlScriptRefs(htmlText, htmlFile, targetCanon);
            if ((flags & 2) != 0) return flags;
        }
        return flags;
    }

    private static int inspectHtmlScriptRefs(String html, File htmlFile, String targetCanon) {
        int flags = 0;
        LanguagePlugin htmlPlugin = LanguageHub.getInstance().getPlugin("html");
        SymbolIndexExtractor htmlExtractor = htmlPlugin != null ? htmlPlugin.indexExtractor() : null;
        if (htmlExtractor == null) return 0;
        for (SymbolIndexExtractor.LinkedScriptRef script : htmlExtractor.extractLinkedScriptRefs(htmlFile, html)) {
            String canon = LiveOverlayIndex.canonicalizeFilePath(script.file);
            if (canon != null && canon.equalsIgnoreCase(targetCanon)) flags |= script.isModule ? 2 : 1;
        }
        return flags;
    }

    @NonNull
    List<CompletionItem> getExportsForPath(@Nullable File currentFile, @Nullable String importPath) {
        if (importPath == null) return Collections.emptyList();
        if (!importPath.startsWith(".") && !importPath.startsWith("/")) {
            owner.ensureDependencyLoaded(currentFile, importPath);
            indexLock.readLock().lock();
            try {
                List<CompletionItem> depItems = dependencies.getPackageExportsOrMembers(importPath);
                if (!depItems.isEmpty()) return depItems;
            } finally {
                indexLock.readLock().unlock();
            }
        }
        if (currentFile == null || currentFile.getParentFile() == null) return Collections.emptyList();
        File parent = currentFile.getParentFile();
        File targetFile = resolveRelativeImportFile(parent, importPath);
        String key = LiveOverlayIndex.canonicalizeFilePath(targetFile);
        List<CompletionItem> exports = key != null ? live.jsFileExports.get(key) : null;
        if ((exports == null || exports.isEmpty()) && (targetFile.exists() || owner.hasDocument(targetFile))) {
            owner.indexFile(targetFile);
            exports = key != null ? live.jsFileExports.get(key) : null;
        }
        return exports != null ? new ArrayList<>(exports) : Collections.emptyList();
    }

    private File resolveRelativeImportFile(@NonNull File parent, @NonNull String importPath) {
        File targetFile = new File(parent, importPath);
        if (!targetFile.exists() && !owner.hasDocument(targetFile) && !importPath.endsWith(".js") && !importPath.endsWith(".ts")) {
            File jsTarget = new File(parent, importPath + ".js");
            targetFile = (jsTarget.exists() || owner.hasDocument(jsTarget)) ? jsTarget : new File(parent, importPath + ".ts");
        }
        return targetFile;
    }

    @NonNull
    Set<String> getOrLazyIndexCssMap(@Nullable File file, Map<String, Set<String>> map) {
        if (file == null) return Collections.emptySet();
        String pathKey = LiveOverlayIndex.canonicalizeFilePath(file);
        Set<String> set = pathKey != null ? map.get(pathKey) : null;
        if (set == null) {
            if (file.exists() || owner.hasDocument(file)) {
                owner.indexFile(file);
                set = pathKey != null ? map.get(pathKey) : null;
            } else if (pathKey != null) {
                map.put(pathKey, Collections.emptySet());
            }
        }
        return set != null ? new HashSet<>(set) : Collections.emptySet();
    }

    @NonNull
    Map<String, String> getCssVariablesForFile(@Nullable File file) {
        if (file == null) return Collections.emptyMap();
        String pathKey = LiveOverlayIndex.canonicalizeFilePath(file);
        Map<String, String> vars = pathKey != null ? live.fileCssVariables.get(pathKey) : null;
        if (vars == null) {
            if (file.exists() || owner.hasDocument(file)) {
                owner.indexFile(file);
                vars = pathKey != null ? live.fileCssVariables.get(pathKey) : null;
            } else if (pathKey != null) {
                live.fileCssVariables.put(pathKey, Collections.emptyMap());
            }
        }
        return vars != null ? new HashMap<>(vars) : Collections.emptyMap();
    }

    void collectCssSelectorsRecursively(@Nullable File file, @NonNull Set<String> classNames,
                                        @NonNull Set<String> cssIds, @Nullable Map<String, String> cssVars,
                                        @Nullable Set<String> visited) {
        if (file == null) return;
        String pathKey = LiveOverlayIndex.canonicalizeFilePath(file);
        if (visited != null && pathKey != null && !visited.add(pathKey)) return;
        classNames.addAll(owner.getCssClassesForFile(file));
        cssIds.addAll(owner.getCssIdsForFile(file));
        if (cssVars != null) cssVars.putAll(getCssVariablesForFile(file));
        String content = live.readFileText(file);
        if (content != null && content.contains("@import")) {
            LanguagePlugin cssPlugin = LanguageHub.getInstance().getPlugin("css");
            SymbolIndexExtractor cssExtractor = cssPlugin != null ? cssPlugin.indexExtractor() : null;
            if (cssExtractor != null) {
                for (File imp : cssExtractor.extractReferencedImports(file, content, null, null)) {
                    collectCssSelectorsRecursively(imp, classNames, cssIds, cssVars, visited);
                }
            }
        }
    }

    void collectJsSymbolsRecursively(@Nullable File file, @NonNull Map<String, CompletionItem> targetSymbols, @Nullable Set<String> visited) {
        if (file == null) return;
        String pathKey = LiveOverlayIndex.canonicalizeFilePath(file);
        if (visited != null && pathKey != null && !visited.add(pathKey)) return;
        Map<String, CompletionItem> fileSyms = getJsSymbolsForFile(file);
        String origin = file.getName();
        for (Map.Entry<String, CompletionItem> entry : fileSyms.entrySet()) {
            CompletionItem item = entry.getValue();
            String itemOrigin = (item.getDetail() != null && !item.getDetail().isEmpty()) ? item.getDetail() : origin;
            SymbolSyntaxUtils.addOrMergeJsSymbol(targetSymbols, entry.getKey(), item.getLabel(), item.getEffectiveInsertText(), itemOrigin, item.getType());
        }
        String content = live.readFileText(file);
        if (content != null && (content.contains("import") || content.contains("require"))) {
            String root = owner.getProjectRoot();
            File rootDir = root != null ? new File(root) : PlatformFileOps.findProjectRoot(file);
            LanguagePlugin jsPlugin = LanguageHub.getInstance().getPlugin("javascript");
            SymbolIndexExtractor jsExtractor = jsPlugin != null ? jsPlugin.indexExtractor() : null;
            if (jsExtractor != null) {
                for (File imp : jsExtractor.extractReferencedImports(file, content, rootDir, owner::hasDocument)) {
                    collectJsSymbolsRecursively(imp, targetSymbols, visited);
                }
            }
        }
    }

    @NonNull
    Map<String, CompletionItem> getJsSymbolsForFile(@Nullable File file) {
        if (file == null) return Collections.emptyMap();
        String pathKey = LiveOverlayIndex.canonicalizeFilePath(file);
        Map<String, CompletionItem> map = pathKey != null ? live.fileJsSymbols.get(pathKey) : null;
        if (map == null && (file.exists() || owner.hasDocument(file))) {
            owner.indexFile(file);
            map = pathKey != null ? live.fileJsSymbols.get(pathKey) : null;
        }
        return map != null ? new LinkedHashMap<>(map) : Collections.emptyMap();
    }

    void loadCachedSymbolsIntoMemory() {
        SegmentedSymbolStore store = disk.getStore();
        if (store == null) return;
        String root = owner.getProjectRoot();
        Set<String> classNames = new HashSet<>();
        Set<String> cssIds = new HashSet<>();
        Set<String> htmlIds = new HashSet<>();
        Set<String> htmlClasses = new HashSet<>();
        List<IndexSymbolEntry> allEntries = new ArrayList<>();

        for (IndexSymbolEntry e : store.query(SegmentSearchQuery.prefix(SymbolKey.PREFIX_CSS_CLASS, 0))) { classNames.add(e.getName()); allEntries.add(e); }
        for (IndexSymbolEntry e : store.query(SegmentSearchQuery.prefix(SymbolKey.PREFIX_CSS_CLASS_SCOPED, 0))) { classNames.add(e.getName()); htmlClasses.add(e.getName()); allEntries.add(e); }
        for (IndexSymbolEntry e : store.query(SegmentSearchQuery.prefix(SymbolKey.PREFIX_CSS_ID, 0))) { cssIds.add(e.getName()); allEntries.add(e); }
        for (IndexSymbolEntry e : store.query(SegmentSearchQuery.prefix(SymbolKey.PREFIX_HTML_ID, 0))) { htmlIds.add(e.getName()); allEntries.add(e); }

        Map<String, List<CompletionItem>> exportsMap = new HashMap<>();
        for (IndexSymbolEntry e : store.query(SegmentSearchQuery.prefix(SymbolKey.PREFIX_JS_EXPORT, 0))) {
            allEntries.add(e);
            String key = e.getKey();
            if (key != null && key.startsWith(SymbolKey.PREFIX_JS_EXPORT)) {
                int hashIdx = key.indexOf('#');
                if (hashIdx > SymbolKey.PREFIX_JS_EXPORT.length()) {
                    String relPath = key.substring(SymbolKey.PREFIX_JS_EXPORT.length(), hashIdx);
                    File f = new File(root != null ? root : "", relPath);
                    String sig = IndexSymbolEntry.extractSignature(e.getDetail());
                    String shape = IndexSymbolEntry.extractReturnShape(e.getDetail());
                    boolean isFn = sig.startsWith("(") || sig.contains("=>") || sig.contains("function");
                    CompletionItem item = new CompletionItem(
                            e.getName(), e.getName(), e.getDetail(),
                            isFn ? CompletionItem.Type.FUNCTION : CompletionItem.Type.VALUE, 0);
                    String inline = sig.startsWith("(")
                            ? CompletionPresentationNormalizer.extractInlineParams(sig, e.getName())
                            : (!shape.isEmpty() ? ": " + shape : null);
                    CompletionPresentationNormalizer.applyPathOrigin(item, inline, relPath);
                    exportsMap.computeIfAbsent(f.getAbsolutePath(), k -> new ArrayList<>()).add(item);
                    String canon = LiveOverlayIndex.canonicalizeFilePath(f);
                    if (canon != null && !canon.equals(f.getAbsolutePath())) {
                        exportsMap.computeIfAbsent(canon, k -> new ArrayList<>()).add(item);
                    }
                }
            }
        }

        Map<String, List<CompletionItem>> classMembersMap = new HashMap<>();
        for (IndexSymbolEntry e : store.query(SegmentSearchQuery.prefix(SymbolKey.PREFIX_JS_CLASS, 0))) {
            allEntries.add(e);
            String key = e.getKey();
            if (key != null && key.startsWith(SymbolKey.PREFIX_JS_CLASS)) {
                int dotIdx = key.indexOf('.');
                if (dotIdx > SymbolKey.PREFIX_JS_CLASS.length()) {
                    String className = key.substring(SymbolKey.PREFIX_JS_CLASS.length(), dotIdx);
                    boolean isMethod = e.getDetail() != null && e.getDetail().contains("method");
                    boolean isStatic = (e.getFlags() & IndexSymbolEntry.FLAG_STATIC) != 0
                            || (e.getDetail() != null && e.getDetail().contains("static"));
                    CompletionItem memberItem = new CompletionItem(
                            e.getName(), isMethod ? e.getName() + "(|)" : e.getName(), "",
                            isMethod ? CompletionItem.Type.FUNCTION : CompletionItem.Type.VALUE, 0);
                    memberItem.setStaticMember(isStatic);
                    CompletionPresentationNormalizer.applyOrigin(memberItem, isMethod ? "()" : null, className);
                    classMembersMap.computeIfAbsent(className, k -> new ArrayList<>()).add(memberItem);
                }
            }
        }

        IndexCatalog cat = store.getCatalog();
        List<String> tracked = cat != null ? new ArrayList<>(cat.getTrackedFiles()) : Collections.emptyList();
        live.applySegmentLoadedData(tracked, exportsMap, classMembersMap, classNames, cssIds, htmlIds, htmlClasses, allEntries, root, cat);
        if (root != null) dependencies.warmCachedDependencies(new File(root));
    }

    @Nullable
    TextSnapshot getDocument(@Nullable String uri) {
        if (uri == null) return null;
        TextSnapshot doc = live.documents.get(uri);
        if (doc == null) doc = live.documents.get(LiveOverlayIndex.canonicalize(uri));
        String cleanUri = LiveOverlayIndex.stripFileScheme(uri);
        if (doc == null && !cleanUri.equals(uri)) {
            doc = live.documents.get(cleanUri);
            if (doc == null) doc = live.documents.get(LiveOverlayIndex.canonicalize(cleanUri));
        }
        if (doc == null) {
            File f = new File(cleanUri);
            if (f.exists() && f.isFile() && isSupportedFile(f)) {
                String text = live.readFileText(f);
                if (text != null) doc = new TextSnapshot(f.getAbsolutePath(), 0, getLanguageId(f.getName()), text);
            }
        }
        return doc;
    }

    void pruneDeletedFiles() {
        pruneMissingFromMap(live.documents.keySet());
        pruneMissingFromMap(live.fileSymbols.keySet());
        pruneMissingFromMap(live.persistentRecords.keySet());
    }

    private void pruneMissingFromMap(@NonNull Set<String> keys) {
        for (String uri : new ArrayList<>(keys)) {
            TextSnapshot doc = live.documents.get(uri);
            if (doc != null && doc.getVersion() > 0) continue;
            File f = new File(LiveOverlayIndex.stripFileScheme(uri));
            if (!f.exists()) owner.removeFileFromIndex(f);
        }
    }

    boolean hasChildEntries(@NonNull String absPath, @Nullable String canonPath) {
        String p1 = absPath.replace('\\', '/') + "/";
        String p2 = canonPath != null ? canonPath.replace('\\', '/') + "/" : p1;
        for (String key : live.fileSymbols.keySet()) {
            String norm = key.replace('\\', '/');
            if (norm.startsWith(p1) || norm.startsWith(p2)) return true;
        }
        for (String key : live.documents.keySet()) {
            String norm = key.replace('\\', '/');
            if (norm.startsWith(p1) || norm.startsWith(p2)) return true;
        }
        return false;
    }

    void collectCandidateFiles(@Nullable File dir, @NonNull List<File> candidateFiles) {
        if (dir == null || !dir.exists() || isIgnoredDirectory(dir.getName())) return;
        List<File> files = DefaultVirtualFileSystem.getInstance().listCachedFiles(dir);
        if (files == null || files.isEmpty()) {
            File[] diskFiles = dir.listFiles();
            if (diskFiles == null) return;
            files = new ArrayList<>();
            for (File f : diskFiles) {
                if (!f.getName().startsWith(".")) files.add(f);
            }
        }
        for (File f : files) {
            if (f.isDirectory() && f.exists()) collectCandidateFiles(f, candidateFiles);
            else if (isSupportedFile(f) && f.exists()) candidateFiles.add(f);
            else if (!f.exists()) DefaultVirtualFileSystem.getInstance().invalidateDirectory(dir);
        }
    }

    static IndexingProgressListener createProgressForwarder(@NonNull List<IndexingProgressListener> listeners) {
        return new IndexingProgressListener() {
            @Override public void onIndexingStarted(int totalFiles) {
                for (IndexingProgressListener l : listeners) { try { l.onIndexingStarted(totalFiles); } catch (Exception ignored) {} }
            }
            @Override public void onIndexingProgress(int processed, int total, String currentFile) {
                for (IndexingProgressListener l : listeners) { try { l.onIndexingProgress(processed, total, currentFile); } catch (Exception ignored) {} }
            }
            @Override public void onIndexingCompleted(int totalSymbols, long durationMs) {
                for (IndexingProgressListener l : listeners) { try { l.onIndexingCompleted(totalSymbols, durationMs); } catch (Exception ignored) {} }
            }
            @Override public void onIndexingError(Throwable error) {
                for (IndexingProgressListener l : listeners) { try { l.onIndexingError(error); } catch (Exception ignored) {} }
            }
        };
    }

    private static void addHtmlFilesInDirectory(@Nullable File dir, @NonNull List<File> out) {
        if (dir == null || !dir.isDirectory()) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isFile() && isHtmlFileName(f.getName())) out.add(f);
        }
    }

    private static boolean isHtmlFileName(@Nullable String path) {
        if (path == null) return false;
        String lower = path.toLowerCase(Locale.US);
        return lower.endsWith(".html") || lower.endsWith(".htm");
    }

    static boolean isSupportedFile(@NonNull File file) {
        String name = file.getName().toLowerCase(Locale.US);
        return name.endsWith(".html") || name.endsWith(".htm") || name.endsWith(".css") || name.endsWith(".scss")
                || name.endsWith(".js") || name.endsWith(".ts") || name.endsWith(".jsx") || name.endsWith(".tsx")
                || name.endsWith(".mjs") || name.endsWith(".json") || name.endsWith(".md") || name.endsWith(".svg");
    }

    private static boolean isIgnoredDirectory(@NonNull String name) {
        return name.startsWith(".") || "node_modules".equals(name) || "build".equals(name)
                || "dist".equals(name) || "out".equals(name) || "vendor".equals(name)
                || ".next".equals(name) || ".nuxt".equals(name) || ".vcode".equals(name) || "target".equals(name);
    }

    @NonNull
    List<SymbolEntry> getFileSymbols(@Nullable String uri) {
        if (uri == null) return Collections.emptyList();
        List<SymbolEntry> symbols = live.fileSymbols.get(uri);
        if (symbols == null) symbols = live.fileSymbols.get(LiveOverlayIndex.canonicalize(uri));
        return symbols != null ? Collections.unmodifiableList(symbols) : Collections.emptyList();
    }

    @NonNull
    Map<String, CompletionItem> getJsSymbolsForFile(@Nullable String uri) {
        if (uri == null) return Collections.emptyMap();
        Map<String, CompletionItem> map = live.fileJsSymbols.get(uri);
        if (map == null) map = live.fileJsSymbols.get(LiveOverlayIndex.canonicalize(uri));
        return map != null ? Collections.unmodifiableMap(map) : Collections.emptyMap();
    }

    @NonNull
    List<CompletionItem> getJsFileExports(@Nullable String uri) {
        if (uri == null) return Collections.emptyList();
        List<CompletionItem> list = live.jsFileExports.get(uri);
        if (list == null) list = live.jsFileExports.get(LiveOverlayIndex.canonicalize(uri));
        return list != null ? Collections.unmodifiableList(list) : Collections.emptyList();
    }

    @NonNull
    List<IndexSymbolEntry> extractSegmentSymbolsForFile(@NonNull File file, @NonNull String relPath, int fileId,
                                                        @NonNull Set<String> classNames, @NonNull Set<String> cssIds,
                                                        @NonNull Set<String> htmlIds) {
        owner.indexFile(file);
        ExtractedFileSymbols extracted = disk.extractFileWithLanguageHub(file, relPath);
        classNames.addAll(extracted.getCssClasses());
        classNames.addAll(extracted.getHtmlClasses());
        cssIds.addAll(extracted.getCssIds());
        htmlIds.addAll(extracted.getHtmlIds());
        return extracted.entriesWithFileId(fileId);
    }

    void setFileSelectorsForTest(@Nullable String absolutePath, @Nullable Set<String> cssClasses,
                                 @Nullable Set<String> cssIds, @Nullable Set<String> htmlClasses,
                                 @Nullable Set<String> htmlIds, @Nullable Map<String, String> cssVars) {
        if (absolutePath == null) return;
        if (cssClasses != null) live.fileCssClasses.put(absolutePath, new HashSet<>(cssClasses));
        if (cssIds != null) live.fileCssIds.put(absolutePath, new HashSet<>(cssIds));
        if (htmlClasses != null) live.fileHtmlClasses.put(absolutePath, new HashSet<>(htmlClasses));
        if (htmlIds != null) live.fileHtmlIds.put(absolutePath, new HashSet<>(htmlIds));
        if (cssVars != null) live.fileCssVariables.put(absolutePath, new HashMap<>(cssVars));
        live.rebuildInMemorySelectorLists();
    }

    static String getLanguageId(@NonNull String fileName) {
        return FileType.fromFileName(fileName).getLspLanguageId();
    }
}
