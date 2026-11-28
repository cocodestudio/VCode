package com.cocode.vcode.ide.core.lsp.index;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.autocomplete.SymbolScope;
import com.cocode.vcode.ide.core.autocomplete.types.TypeDefinitionIndexer;
import com.cocode.vcode.ide.core.diagnostic.util.TokenStream;
import com.cocode.vcode.ide.core.editor.search.SearchEngine;
import com.cocode.vcode.ide.core.events.IdeEventBus;
import com.cocode.vcode.ide.core.events.ProjectEvent;
import com.cocode.vcode.ide.core.language.css.CssLexer;
import com.cocode.vcode.ide.core.language.css.CssParser;
import com.cocode.vcode.ide.core.language.css.CssSyntaxTree;
import com.cocode.vcode.ide.core.language.css.CssTokenStream;
import com.cocode.vcode.ide.core.language.html.HtmlAutoCompleteEngine;
import com.cocode.vcode.ide.core.language.html.HtmlLexer;
import com.cocode.vcode.ide.core.language.html.HtmlParser;
import com.cocode.vcode.ide.core.language.html.HtmlSyntaxTree;
import com.cocode.vcode.ide.core.language.html.HtmlTokenStream;
import com.cocode.vcode.ide.core.language.json.JsonLexer;
import com.cocode.vcode.ide.core.language.json.JsonParser;
import com.cocode.vcode.ide.core.language.json.JsonSyntaxTree;
import com.cocode.vcode.ide.core.language.json.JsonTokenStream;
import com.cocode.vcode.ide.core.language.js.DocCommentParser;
import com.cocode.vcode.ide.core.language.js.JsAutoCompleteEngine;
import com.cocode.vcode.ide.core.language.js.JsExportTable;
import com.cocode.vcode.ide.core.language.js.JsLexer;
import com.cocode.vcode.ide.core.language.js.JsParser;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.ParseResult;
import com.cocode.vcode.ide.core.language.js.ScopeTree;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.language.treesitter.EmbeddedSubTree;
import com.cocode.vcode.ide.core.language.treesitter.NativeTreeSitterBridge;
import com.cocode.vcode.ide.core.language.treesitter.SyntaxTreeManager;
import com.cocode.vcode.ide.core.lsp.LspEditorBridge;
import com.cocode.vcode.ide.core.lsp.SymbolEntry;
import com.cocode.vcode.ide.core.lsp.SymbolExtractor;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.model.SearchResult;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.core.platform.concurrency.DebouncedJob;
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem;
import com.cocode.vcode.ide.core.vfs.IVirtualFileSystem;
import com.cocode.vcode.ide.core.vfs.VirtualFile;
import com.cocode.vcode.ide.data.repository.ProjectRepository;
import com.cocode.vcode.ide.utils.FileUtils;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Unified Workspace Index Service.
 * <p>
 * Consolidates {@code ProjectIndex} and {@code ProjectSymbolIndex} into a single, authoritative
 * source of truth for all project documents, ASTs, symbols, cross-file references, and definitions.
 * Backed by {@link SegmentedSymbolStore} for 8KB immutable flat binary pages on disk.
 */
public class WorkspaceIndexService {

    private static volatile WorkspaceIndexService sInstance;

    private static final int MAX_CACHED_AST_COUNT = 8;
    public static final long LIVE_BUFFER_DEBOUNCE_MS = 150L;

    // Full text of every indexed file, keyed by canonical absolute file path.
    final ConcurrentHashMap<String, TextSnapshot> documents = new ConcurrentHashMap<>();

    // Symbols declared in each file, keyed by canonical absolute file path.
    private final ConcurrentHashMap<String, List<SymbolEntry>> fileSymbols = new ConcurrentHashMap<>();

    // File metadata and symbols cached in memory.
    private final ConcurrentHashMap<String, FileSymbolRecord> persistentRecords = new ConcurrentHashMap<>();

    // Inverted symbol index for instant cross-file lookups
    private final InvertedSymbolIndex invertedIndex = new InvertedSymbolIndex();

    // Bounded LRU cache of latest AST ParseResults (max 8 entries).
    private final Map<String, ParseResult> parseResults =
            Collections.synchronizedMap(new LinkedHashMap<String, ParseResult>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, ParseResult> eldest) {
                    return size() > MAX_CACHED_AST_COUNT;
                }
            });

    // Per-file JS export tables.
    private final ConcurrentHashMap<String, JsExportTable> exportTables = new ConcurrentHashMap<>();

    // Cross-file autocomplete member caches
    private final ConcurrentHashMap<String, List<CompletionItem>> classMembers = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Map<String, List<CompletionItem>>> fileClassMembers = new ConcurrentHashMap<>();
    private volatile List<CompletionItem> cssClassItems = Collections.emptyList();
    private volatile List<CompletionItem> cssIdItems = Collections.emptyList();
    private volatile List<CompletionItem> htmlIdItems = Collections.emptyList();
    private volatile List<CompletionItem> htmlClassItems = Collections.emptyList();
    private volatile List<CompletionItem> cssVariableItems = Collections.emptyList();
    private final ConcurrentHashMap<String, Set<String>> fileCssClasses = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Set<String>> fileCssIds = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Set<String>> fileHtmlClasses = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Set<String>> fileHtmlIds = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Map<String, String>> fileCssVariables = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Map<String, CompletionItem>> fileJsSymbols = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, List<IndexSymbolEntry>> fileJsGlobals = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, List<IndexSymbolEntry>> fileLiveIndexEntries = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Integer> docExtractedHashes = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, List<CompletionItem>> jsFileExports = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, List<CompletionItem>> dependencyExports = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, List<CompletionItem>> dependencyMembers = new ConcurrentHashMap<>();
    private final Map<SymbolScope, Map<String, List<CompletionItem>>> scopedSymbols = new ConcurrentHashMap<>();

    private final List<IndexingProgressListener> progressListeners = new CopyOnWriteArrayList<>();
    private final AtomicBoolean isBuilding = new AtomicBoolean(false);
    private final AtomicBoolean isIncrementalScanRunning = new AtomicBoolean(false);
    private final AtomicBoolean needsIncrementalRescan = new AtomicBoolean(false);
    private final IdeScheduler scheduler;
    private final DebouncedJob<String> liveBufferDebouncer;

    private volatile String projectRoot = null;
    private volatile SegmentedSymbolStore segmentedStore = null;
    private final ReentrantReadWriteLock indexLock = new ReentrantReadWriteLock();

    public WorkspaceIndexService(@NonNull IdeScheduler scheduler, @NonNull IdeEventBus eventBus) {
        this.scheduler = scheduler;
        this.liveBufferDebouncer = new DebouncedJob<>(scheduler, IdeScheduler.Lane.INDEX);
        for (SymbolScope scope : SymbolScope.values()) {
            scopedSymbols.put(scope, new ConcurrentHashMap<>());
        }
        eventBus.subscribe(
                ProjectEvent.DependencyChangedEvent.class,
                event -> invalidateScope(SymbolScope.LIBRARIES)
        );
    }

    WorkspaceIndexService() {
        this(IdeScheduler.getInstance(), IdeEventBus.getInstance());
    }

    public static WorkspaceIndexService getInstance() {
        if (sInstance == null) {
            synchronized (WorkspaceIndexService.class) {
                if (sInstance == null) {
                    sInstance = new WorkspaceIndexService();
                }
            }
        }
        return sInstance;
    }

    public static void installInstance(@NonNull WorkspaceIndexService custom) {
        sInstance = custom;
    }

    public static void resetForTest() {
        sInstance = null;
    }

    public static File getProjectRoot(File file) {
        return ProjectRepository.findProjectRoot(file);
    }

    public String getProjectRoot() {
        return projectRoot;
    }

    public void setProjectRoot(@Nullable String root) {
        this.projectRoot = root;
    }

    public SegmentedSymbolStore getSegmentedStore() {
        return segmentedStore;
    }

    public SegmentedSymbolStore getSymbolStore() {
        return segmentedStore;
    }

    public void setSegmentedStoreForTesting(SegmentedSymbolStore store, String root) {
        this.segmentedStore = store;
        this.projectRoot = root;
    }

    public IndexCatalog getCatalog() {
        return segmentedStore != null ? segmentedStore.getCatalog() : null;
    }

    public ReentrantReadWriteLock getIndexLock() {
        return indexLock;
    }

    public List<IndexSymbolEntry> queryPrefix(String keyPrefix) {
        return queryPrefix(keyPrefix, 200);
    }

    public List<IndexSymbolEntry> queryPrefix(String keyPrefix, int limit) {
        if (keyPrefix == null) return Collections.emptyList();

        boolean isCssClassQuery = keyPrefix.startsWith(SymbolKey.PREFIX_CSS_CLASS)
                || keyPrefix.startsWith(SymbolKey.PREFIX_CSS_CLASS_SCOPED);
        boolean isJsExportQuery = keyPrefix.startsWith(SymbolKey.PREFIX_JS_EXPORT)
                || keyPrefix.startsWith(SymbolKey.PREFIX_JS_EXPORT_SCOPED);
        boolean isJsGlobalQuery = keyPrefix.startsWith(SymbolKey.PREFIX_JS_GLOBAL);
        boolean isJsSymQuery = keyPrefix.startsWith(SymbolKey.PREFIX_JS_SYMBOL);
        boolean wantsHtmlIds = keyPrefix.startsWith(SymbolKey.PREFIX_HTML_ID);
        boolean wantsCssIds = keyPrefix.startsWith(SymbolKey.PREFIX_CSS_ID);
        boolean wantsCssVars = keyPrefix.startsWith(SymbolKey.PREFIX_CSS_VARIABLE);

        // Pre-parse open documents BEFORE acquiring indexLock.readLock() to guarantee that
        // background document parsing/selectors never run while holding readLock
        if (wantsHtmlIds || isCssClassQuery || wantsCssIds || wantsCssVars || isJsGlobalQuery || isJsSymQuery || isJsExportQuery) {
            refreshOpenDocumentsIfNeeded();
        }

        indexLock.readLock().lock();
        try {
            String effectivePrefix = keyPrefix.startsWith(SymbolKey.PREFIX_CSS_CLASS_SCOPED)
                    ? SymbolKey.PREFIX_CSS_CLASS + keyPrefix.substring(SymbolKey.PREFIX_CSS_CLASS_SCOPED.length())
                    : keyPrefix;
            int maxLimit = limit > 0 ? limit : Integer.MAX_VALUE;
            Map<String, IndexSymbolEntry> merged = new LinkedHashMap<>();

            String root = this.projectRoot;
            String canonRoot = normalizeCanonicalRoot(root);

            // 1. Merge live open-buffer symbols first so unsaved edits take immediate precedence
            //    without invalidating on-disk segments on every keystroke.
            if ((wantsHtmlIds || isCssClassQuery || wantsCssIds || wantsCssVars || isJsGlobalQuery || isJsSymQuery || isJsExportQuery)
                    && merged.size() < maxLimit) {

                mergeLiveIndexEntries(merged, keyPrefix, effectivePrefix, maxLimit, root, canonRoot);

                if (wantsHtmlIds) {
                    mergeLiveStringSet(merged, fileHtmlIds, SymbolKey.PREFIX_HTML_ID, effectivePrefix,
                            IndexSymbolEntry.KIND_HTML_ID, "HTML ID", maxLimit, root, canonRoot);
                } else if (isCssClassQuery) {
                    mergeLiveStringSet(merged, fileCssClasses, SymbolKey.PREFIX_CSS_CLASS, effectivePrefix,
                            IndexSymbolEntry.KIND_CSS_CLASS, "CSS Class", maxLimit, root, canonRoot);
                    mergeLiveStringSet(merged, fileHtmlClasses, SymbolKey.PREFIX_CSS_CLASS, effectivePrefix,
                            IndexSymbolEntry.KIND_CSS_CLASS, "HTML Class", maxLimit, root, canonRoot);
                } else if (wantsCssIds) {
                    mergeLiveStringSet(merged, fileCssIds, SymbolKey.PREFIX_CSS_ID, effectivePrefix,
                            IndexSymbolEntry.KIND_CSS_ID, "CSS ID", maxLimit, root, canonRoot);
                } else if (wantsCssVars) {
                    for (Map.Entry<String, Map<String, String>> fileEntry : fileCssVariables.entrySet()) {
                        if (merged.size() >= maxLimit) break;
                        if (!belongsToProject(fileEntry.getKey(), root, canonRoot)) continue;
                        Map<String, String> vars = fileEntry.getValue();
                        if (vars == null) continue;
                        for (Map.Entry<String, String> v : vars.entrySet()) {
                            if (merged.size() >= maxLimit) break;
                            String key = SymbolKey.cssVar(v.getKey());
                            if (key.startsWith(effectivePrefix)) {
                                String detail = (v.getValue() != null && !v.getValue().isEmpty())
                                        ? v.getValue() : "CSS Variable";
                                merged.putIfAbsent(key, new IndexSymbolEntry(
                                        key, v.getKey(), IndexSymbolEntry.KIND_CSS_VARIABLE,
                                        IndexSymbolEntry.FLAG_NONE, 0, 1, detail));
                            }
                        }
                    }
                } else if (isJsGlobalQuery) {
                    String afterGlb = keyPrefix.substring(SymbolKey.PREFIX_JS_GLOBAL.length());
                    int hashIdx = afterGlb.indexOf('#');
                    String targetRel = hashIdx >= 0 ? afterGlb.substring(0, hashIdx) : null;
                    String symPrefix = hashIdx >= 0 ? afterGlb.substring(hashIdx + 1).toLowerCase(Locale.ROOT) : "";
                    String relPrefix = hashIdx >= 0 ? null : afterGlb;

                    for (Map.Entry<String, List<IndexSymbolEntry>> fileEntry : fileJsGlobals.entrySet()) {
                        if (merged.size() >= maxLimit) break;
                        String filePath = fileEntry.getKey();
                        if (!belongsToProject(filePath, root, canonRoot)) continue;
                        List<IndexSymbolEntry> globals = fileEntry.getValue();
                        if (globals == null) continue;
                        String relOverride = (root != null && !root.isEmpty())
                                ? SegmentedSymbolStore.getRelativePath(new File(root), new File(filePath)).replace('\\', '/')
                                : "";
                        if (targetRel != null && !relOverride.equals(targetRel)) continue;
                        if (relPrefix != null && !relPrefix.isEmpty() && !relOverride.startsWith(relPrefix)) continue;

                        for (IndexSymbolEntry entry : globals) {
                            if (merged.size() >= maxLimit) break;
                            if (!symPrefix.isEmpty() && !entry.getName().toLowerCase(Locale.ROOT).startsWith(symPrefix)) {
                                continue;
                            }
                            String key = !relOverride.isEmpty()
                                    ? SymbolKey.jsGlobal(relOverride, entry.getName())
                                    : entry.getKey();
                            if (key.equals(entry.getKey())) {
                                merged.putIfAbsent(key, entry);
                            } else {
                                merged.putIfAbsent(key, new IndexSymbolEntry(
                                        key, entry.getName(), entry.getKind(), entry.getFlags(),
                                        entry.getFileId(), entry.getLine(), entry.getDetail(), entry.getDocSummary()));
                            }
                        }
                    }
                } else if (isJsSymQuery) {
                    String afterSym = keyPrefix.substring(SymbolKey.PREFIX_JS_SYMBOL.length());
                    int hashIdx = afterSym.indexOf('#');
                    String symFilter = (hashIdx >= 0 ? afterSym.substring(0, hashIdx) : afterSym).toLowerCase(Locale.ROOT);
                    String pathPrefix = hashIdx >= 0 ? afterSym.substring(hashIdx + 1) : "";

                    for (Map.Entry<String, List<CompletionItem>> fileEntry : jsFileExports.entrySet()) {
                        if (merged.size() >= maxLimit) break;
                        String filePath = fileEntry.getKey();
                        if (!belongsToProject(filePath, root, canonRoot)) continue;
                        List<CompletionItem> exports = fileEntry.getValue();
                        if (exports == null) continue;
                        String relOverride = (root != null && !root.isEmpty())
                                ? SegmentedSymbolStore.getRelativePath(new File(root), new File(filePath)).replace('\\', '/')
                                : new File(filePath).getName();
                        if (!pathPrefix.isEmpty() && !relOverride.startsWith(pathPrefix)) continue;

                        for (CompletionItem item : exports) {
                            if (merged.size() >= maxLimit) break;
                            String name = item.getEffectiveInsertText();
                            if (name == null || name.isEmpty()) continue;
                            String lowerName = name.toLowerCase(Locale.ROOT);
                            if (hashIdx >= 0 ? !lowerName.equals(symFilter) : (!symFilter.isEmpty() && !lowerName.startsWith(symFilter))) {
                                continue;
                            }
                            String key = SymbolKey.jsSymbolGlobalLookup(name, relOverride);
                            merged.putIfAbsent(key, new IndexSymbolEntry(
                                    key, name, IndexSymbolEntry.KIND_JS_EXPORT, IndexSymbolEntry.FLAG_EXPORTED,
                                    0, 1, item.getDetail()));
                        }
                    }

                    for (Map.Entry<String, List<IndexSymbolEntry>> fileEntry : fileJsGlobals.entrySet()) {
                        if (merged.size() >= maxLimit) break;
                        String filePath = fileEntry.getKey();
                        if (!belongsToProject(filePath, root, canonRoot)) continue;
                        List<IndexSymbolEntry> globals = fileEntry.getValue();
                        if (globals == null) continue;
                        String relOverride = (root != null && !root.isEmpty())
                                ? SegmentedSymbolStore.getRelativePath(new File(root), new File(filePath)).replace('\\', '/')
                                : new File(filePath).getName();
                        if (!pathPrefix.isEmpty() && !relOverride.startsWith(pathPrefix)) continue;

                        for (IndexSymbolEntry entry : globals) {
                            if (merged.size() >= maxLimit) break;
                            String lowerName = entry.getName().toLowerCase(Locale.ROOT);
                            if (hashIdx >= 0 ? !lowerName.equals(symFilter) : (!symFilter.isEmpty() && !lowerName.startsWith(symFilter))) {
                                continue;
                            }
                            String key = SymbolKey.jsSymbolGlobalLookup(entry.getName(), relOverride);
                            merged.putIfAbsent(key, new IndexSymbolEntry(
                                    key, entry.getName(), entry.getKind(), entry.getFlags(),
                                    entry.getFileId(), entry.getLine(), entry.getDetail(), entry.getDocSummary()));
                        }
                    }
                } else if (isJsExportQuery) {
                    boolean scopedPrefix = keyPrefix.startsWith(SymbolKey.PREFIX_JS_EXPORT_SCOPED);
                    String afterPrefix = scopedPrefix
                            ? keyPrefix.substring(SymbolKey.PREFIX_JS_EXPORT_SCOPED.length())
                            : keyPrefix.substring(SymbolKey.PREFIX_JS_EXPORT.length());
                    int hashIdx = afterPrefix.indexOf('#');

                    for (Map.Entry<String, List<CompletionItem>> fileEntry : jsFileExports.entrySet()) {
                        if (merged.size() >= maxLimit) break;
                        String filePath = fileEntry.getKey();
                        if (!belongsToProject(filePath, root, canonRoot)) continue;
                        List<CompletionItem> exports = fileEntry.getValue();
                        if (exports == null) continue;
                        String relOverride = (root != null && !root.isEmpty())
                                ? SegmentedSymbolStore.getRelativePath(new File(root), new File(filePath)).replace('\\', '/')
                                : new File(filePath).getName();

                        if (!scopedPrefix) {
                            if (hashIdx >= 0) {
                                String targetRel = afterPrefix.substring(0, hashIdx);
                                if (!relOverride.equals(targetRel)) continue;
                            } else if (!afterPrefix.isEmpty() && !relOverride.startsWith(afterPrefix)) {
                                continue;
                            }
                        } else if (hashIdx >= 0) {
                            String pathPrefix = afterPrefix.substring(hashIdx + 1);
                            if (!pathPrefix.isEmpty() && !relOverride.startsWith(pathPrefix)) continue;
                        }

                        for (CompletionItem item : exports) {
                            if (merged.size() >= maxLimit) break;
                            String name = item.getEffectiveInsertText();
                            if (name == null || name.isEmpty()) continue;
                            String lowerName = name.toLowerCase(Locale.ROOT);
                            if (!scopedPrefix) {
                                if (hashIdx >= 0) {
                                    String symPrefix = afterPrefix.substring(hashIdx + 1).toLowerCase(Locale.ROOT);
                                    if (!symPrefix.isEmpty() && !lowerName.startsWith(symPrefix)) continue;
                                }
                            } else if (hashIdx >= 0) {
                                String symLower = afterPrefix.substring(0, hashIdx).toLowerCase(Locale.ROOT);
                                if (!lowerName.equals(symLower)) continue;
                            } else if (!afterPrefix.isEmpty() && !lowerName.startsWith(afterPrefix.toLowerCase(Locale.ROOT))) {
                                continue;
                            }

                            String key = scopedPrefix
                                    ? SymbolKey.jsExportScoped(name, relOverride)
                                    : SymbolKey.jsExport(relOverride, name);
                            merged.putIfAbsent(key, new IndexSymbolEntry(
                                    key, name, IndexSymbolEntry.KIND_JS_EXPORT, IndexSymbolEntry.FLAG_EXPORTED,
                                    0, 1, item.getDetail()));
                        }
                    }
                }
            }

            // 2. Query on-disk segmented store, skipping entries for files with active live buffers
            if (segmentedStore != null && merged.size() < maxLimit) {
                Set<String> prefixesToQuery = new LinkedHashSet<>();
                prefixesToQuery.add(keyPrefix);
                if (!effectivePrefix.equals(keyPrefix)) {
                    prefixesToQuery.add(effectivePrefix);
                }

                if (isCssClassQuery) {
                    prefixesToQuery.add(SymbolKey.PREFIX_CSS_CLASS);
                    prefixesToQuery.add(SymbolKey.PREFIX_CSS_CLASS_SCOPED);
                } else if (isJsGlobalQuery) {
                    prefixesToQuery.add(SymbolKey.PREFIX_JS_SYMBOL);
                } else if (isJsSymQuery) {
                    String afterSym = keyPrefix.substring(SymbolKey.PREFIX_JS_SYMBOL.length());
                    prefixesToQuery.add(SymbolKey.PREFIX_JS_EXPORT_SCOPED + afterSym);
                } else if (keyPrefix.startsWith(SymbolKey.PREFIX_JS_EXPORT)) {
                    String afterExp = keyPrefix.substring(SymbolKey.PREFIX_JS_EXPORT.length());
                    int hashIdx = afterExp.indexOf('#');
                    String symPrefix = hashIdx >= 0 ? afterExp.substring(hashIdx + 1).toLowerCase(Locale.ROOT) : "";
                    prefixesToQuery.add(SymbolKey.PREFIX_JS_EXPORT_SCOPED + symPrefix);
                } else if (keyPrefix.startsWith(SymbolKey.PREFIX_JS_EXPORT_SCOPED)) {
                    String afterScoped = keyPrefix.substring(SymbolKey.PREFIX_JS_EXPORT_SCOPED.length());
                    int hashIdx = afterScoped.indexOf('#');
                    String pathPrefix = hashIdx >= 0 ? afterScoped.substring(hashIdx + 1) : "";
                    prefixesToQuery.add(SymbolKey.PREFIX_JS_EXPORT + pathPrefix);
                }

                IndexCatalog catalog = segmentedStore.getCatalog();
                for (String qPrefix : prefixesToQuery) {
                    if (merged.size() >= maxLimit) break;
                    List<IndexSymbolEntry> storeEntries = segmentedStore.query(SegmentSearchQuery.prefix(qPrefix, limit));
                    if (storeEntries != null) {
                        for (IndexSymbolEntry entry : storeEntries) {
                            if (entry == null) continue;
                            if (!matchesBroadenedQueryFilter(keyPrefix, entry)) {
                                continue;
                            }
                            if (catalog != null && entry.getFileId() > 0) {
                                String relPath = catalog.getPathForFileId(entry.getFileId());
                                if (relPath == null || catalog.getSegmentIdForFileId(entry.getFileId()) <= 0) {
                                    // File was removed or invalidated in catalog; skip stale segment entry.
                                    continue;
                                }
                                if (root != null) {
                                    File openCandidate = new File(root, relPath);
                                    if (hasLiveModifiedDocument(openCandidate)) {
                                        continue; // Live buffer already merged above
                                    }
                                }
                            }
                            merged.putIfAbsent(entry.getKey(), entry);
                            if (merged.size() >= maxLimit) break;
                        }
                    }
                }
            }

            if (merged.isEmpty()) return Collections.emptyList();
            return new ArrayList<>(merged.values());
        } finally {
            indexLock.readLock().unlock();
        }
    }

    private static boolean matchesBroadenedQueryFilter(@NonNull String requestedPrefix, @NonNull IndexSymbolEntry entry) {
        String key = entry.getKey();
        if (key == null) return false;

        if (requestedPrefix.startsWith(SymbolKey.PREFIX_JS_GLOBAL)) {
            if (entry.getKind() != IndexSymbolEntry.KIND_JS_GLOBAL) {
                return false;
            }
            if (key.startsWith(requestedPrefix)) {
                return true;
            }
            String afterGlb = requestedPrefix.substring(SymbolKey.PREFIX_JS_GLOBAL.length());
            if (afterGlb.isEmpty()) {
                return true;
            }
            String entryPath = SymbolKey.extractPath(key);
            int hashIdx = afterGlb.indexOf('#');
            if (hashIdx >= 0) {
                String targetRel = afterGlb.substring(0, hashIdx);
                String symPrefix = afterGlb.substring(hashIdx + 1).toLowerCase(Locale.ROOT);
                return targetRel.equals(entryPath)
                        && (symPrefix.isEmpty() || entry.getName().toLowerCase(Locale.ROOT).startsWith(symPrefix));
            }
            return entryPath.startsWith(afterGlb);
        }

        if (requestedPrefix.startsWith(SymbolKey.PREFIX_JS_EXPORT)) {
            if (entry.getKind() != IndexSymbolEntry.KIND_JS_EXPORT) {
                return false;
            }
            if (key.startsWith(requestedPrefix)) {
                return true;
            }
            String afterExp = requestedPrefix.substring(SymbolKey.PREFIX_JS_EXPORT.length());
            if (afterExp.isEmpty()) {
                return true;
            }
            String entryPath = SymbolKey.extractPath(key);
            int hashIdx = afterExp.indexOf('#');
            if (hashIdx >= 0) {
                String targetRel = afterExp.substring(0, hashIdx);
                String symPrefix = afterExp.substring(hashIdx + 1).toLowerCase(Locale.ROOT);
                return targetRel.equals(entryPath)
                        && (symPrefix.isEmpty() || entry.getName().toLowerCase(Locale.ROOT).startsWith(symPrefix));
            }
            return entryPath.startsWith(afterExp);
        }

        if (requestedPrefix.startsWith(SymbolKey.PREFIX_JS_EXPORT_SCOPED)) {
            if (entry.getKind() != IndexSymbolEntry.KIND_JS_EXPORT) {
                return false;
            }
            if (key.startsWith(requestedPrefix)) {
                return true;
            }
            String afterScoped = requestedPrefix.substring(SymbolKey.PREFIX_JS_EXPORT_SCOPED.length());
            if (afterScoped.isEmpty()) {
                return true;
            }
            int hashIdx = afterScoped.indexOf('#');
            String lowerName = entry.getName().toLowerCase(Locale.ROOT);
            if (hashIdx >= 0) {
                String symLower = afterScoped.substring(0, hashIdx).toLowerCase(Locale.ROOT);
                String pathPrefix = afterScoped.substring(hashIdx + 1);
                return lowerName.equals(symLower) && SymbolKey.extractPath(key).startsWith(pathPrefix);
            }
            return lowerName.startsWith(afterScoped.toLowerCase(Locale.ROOT));
        }

        return true;
    }

    private boolean hasLiveModifiedDocument(File file) {
        if (file == null) return false;
        TextSnapshot doc = documents.get(file.getAbsolutePath());
        if (doc == null) {
            String canon = canonicalizeFilePath(file);
            if (canon != null) doc = documents.get(canon);
        }
        return doc != null && doc.getVersion() > 0;
    }

    /**
     * Checks whether {@code jsFile} is loaded via a classic {@code <script src="...">} tag rather than
     * {@code <script type="module">} across workspace HTML files without caching closed files in RAM.
     */
    public boolean isClassicScriptFile(@Nullable File jsFile) {
        if (jsFile == null) return false;
        String lowerName = jsFile.getName().toLowerCase(Locale.US);
        if (lowerName.endsWith(".mjs") || lowerName.endsWith(".ts") || lowerName.endsWith(".tsx")) {
            return false;
        }
        int flags = getHtmlScriptRefFlags(jsFile);
        return (flags & 2) == 0 && (flags & 1) != 0;
    }

    /**
     * Checks whether {@code jsFile} is explicitly an ES/TS module via file extension or a
     * {@code <script type="module" src="...">} tag in a workspace HTML file.
     */
    public boolean isExplicitModuleScriptFile(@Nullable File jsFile) {
        if (jsFile == null) return false;
        String lowerName = jsFile.getName().toLowerCase(Locale.US);
        if (lowerName.endsWith(".mjs") || lowerName.endsWith(".ts") || lowerName.endsWith(".tsx")) {
            return true;
        }
        return (getHtmlScriptRefFlags(jsFile) & 2) != 0;
    }

    /** Returns bitmask of HTML script references targeting {@code jsFile}: bit 1 = classic, bit 2 = module. */
    private int getHtmlScriptRefFlags(@NonNull File jsFile) {
        String targetCanon = canonicalizeFilePath(jsFile);
        if (targetCanon == null) return 0;

        int flags = 0;
        String root = this.projectRoot;
        String canonRoot = normalizeCanonicalRoot(root);
        Set<String> checkedHtmlPaths = new HashSet<>();

        // Inspect open HTML buffers first so unsaved edits take precedence over disk.
        for (TextSnapshot doc : new ArrayList<>(documents.values())) {
            if (doc == null) continue;
            String uri = doc.getUri();
            String text = doc.getText();
            String cleanPath = uri.startsWith("file://") ? uri.substring(7) : uri;
            if (!isHtmlFileName(cleanPath)) continue;
            if (!belongsToProject(cleanPath, root, canonRoot)) continue;

            File htmlFile = new File(cleanPath);
            String htmlCanon = canonicalizeFilePath(htmlFile);
            if (htmlCanon != null && !checkedHtmlPaths.add(htmlCanon)) continue;

            flags |= inspectHtmlScriptRefs(text, htmlFile, targetCanon);
            if ((flags & 2) != 0) return flags;
        }

        // Fall back to tracked HTML files and nearby directories on disk without retaining closed files in documents.
        List<File> diskCandidates = new ArrayList<>();
        if (segmentedStore != null && root != null && segmentedStore.getCatalog() != null) {
            for (String rel : segmentedStore.getCatalog().getTrackedFiles()) {
                if (isHtmlFileName(rel)) {
                    diskCandidates.add(new File(root, rel));
                }
            }
        }
        collectHtmlKeysIfInProject(fileHtmlIds.keySet(), root, canonRoot, diskCandidates);
        collectHtmlKeysIfInProject(fileHtmlClasses.keySet(), root, canonRoot, diskCandidates);
        collectHtmlKeysIfInProject(fileSymbols.keySet(), root, canonRoot, diskCandidates);

        File parentDir = jsFile.getParentFile();
        addHtmlFilesInDirectory(parentDir, diskCandidates);
        if (parentDir != null) {
            addHtmlFilesInDirectory(parentDir.getParentFile(), diskCandidates);
        }
        File detectedRoot = (root != null && !root.isEmpty()) ? new File(root) : getProjectRoot(jsFile);
        addHtmlFilesInDirectory(detectedRoot, diskCandidates);

        for (File htmlFile : diskCandidates) {
            if (htmlFile == null || !htmlFile.exists() || !htmlFile.isFile() || htmlFile.length() > 512 * 1024) {
                continue;
            }
            String htmlCanon = canonicalizeFilePath(htmlFile);
            if (htmlCanon == null || !checkedHtmlPaths.add(htmlCanon)) continue;
            String htmlText = readFile(htmlFile);
            if (htmlText == null || !htmlText.contains("<script")) continue;

            flags |= inspectHtmlScriptRefs(htmlText, htmlFile, targetCanon);
            if ((flags & 2) != 0) return flags;
        }

        return flags;
    }

    private static int inspectHtmlScriptRefs(String html, File htmlFile, String targetCanon) {
        int flags = 0;
        List<HtmlAutoCompleteEngine.LinkedJsScript> scripts =
                HtmlAutoCompleteEngine.extractLinkedJsScripts(html, htmlFile);
        for (HtmlAutoCompleteEngine.LinkedJsScript script : scripts) {
            String scriptCanon = canonicalizeFilePath(script.file);
            if (scriptCanon != null && scriptCanon.equalsIgnoreCase(targetCanon)) {
                flags |= script.isModule ? 2 : 1;
            }
        }
        return flags;
    }

    private static boolean isHtmlFileName(@Nullable String path) {
        if (path == null) return false;
        String lower = path.toLowerCase(Locale.US);
        return lower.endsWith(".html") || lower.endsWith(".htm");
    }

    private void collectHtmlKeysIfInProject(Set<String> keys, String root, String canonRoot, List<File> out) {
        for (String key : keys) {
            if (!isHtmlFileName(key)) continue;
            String clean = key.startsWith("file://") ? key.substring(7) : key;
            if (belongsToProject(clean, root, canonRoot)) {
                out.add(new File(clean));
            }
        }
    }

    private static void addHtmlFilesInDirectory(@Nullable File dir, List<File> out) {
        if (dir == null || !dir.isDirectory()) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isFile() && isHtmlFileName(f.getName())) {
                out.add(f);
            }
        }
    }

    @Nullable
    private static String canonicalizeFilePath(@Nullable File file) {
        if (file == null) return null;
        try {
            return file.getCanonicalPath();
        } catch (Exception ignored) {
            return file.getAbsolutePath();
        }
    }

    @Nullable
    private static String normalizeCanonicalRoot(@Nullable String root) {
        if (root == null || root.isEmpty()) return null;
        try {
            return new File(root).getCanonicalPath();
        } catch (Exception ignored) {
            return root;
        }
    }

    private static boolean belongsToProject(@Nullable String pathKey, @Nullable String root, @Nullable String canonRoot) {
        if (root == null || root.isEmpty()) return true;
        if (pathKey == null || pathKey.isEmpty()) return false;
        return pathBelongsToDirectory(pathKey, root, canonRoot, null);
    }

    private static void mergeLiveStringSet(
            Map<String, IndexSymbolEntry> merged,
            Map<String, Set<String>> perFileMap,
            String keyPrefix,
            String effectivePrefix,
            byte kind,
            String detail,
            int maxLimit,
            @Nullable String root,
            @Nullable String canonRoot) {
        if (merged.size() >= maxLimit || perFileMap.isEmpty()) return;
        String filter = effectivePrefix.substring(keyPrefix.length());
        for (Map.Entry<String, Set<String>> entry : perFileMap.entrySet()) {
            if (merged.size() >= maxLimit) break;
            if (!belongsToProject(entry.getKey(), root, canonRoot)) continue;
            Set<String> names = entry.getValue();
            if (names == null || names.isEmpty()) continue;
            for (String name : names) {
                if (merged.size() >= maxLimit) break;
                if (name == null || name.isEmpty()) continue;
                if (!filter.isEmpty() && !name.startsWith(filter)) continue;
                String fullKey = keyPrefix + name;
                merged.putIfAbsent(fullKey, new IndexSymbolEntry(
                        fullKey, name, kind, IndexSymbolEntry.FLAG_NONE, 0, 1, detail));
            }
        }
    }

    private void mergeLiveIndexEntries(
            Map<String, IndexSymbolEntry> merged,
            String keyPrefix,
            String effectivePrefix,
            int maxLimit,
            @Nullable String root,
            @Nullable String canonRoot) {
        if (merged.size() >= maxLimit || fileLiveIndexEntries.isEmpty()) return;
        boolean wantsHtmlIds = keyPrefix.startsWith(SymbolKey.PREFIX_HTML_ID);
        boolean isCssClassQuery = keyPrefix.startsWith(SymbolKey.PREFIX_CSS_CLASS)
                || keyPrefix.startsWith(SymbolKey.PREFIX_CSS_CLASS_SCOPED);
        boolean wantsCssIds = keyPrefix.startsWith(SymbolKey.PREFIX_CSS_ID);
        boolean wantsCssVars = keyPrefix.startsWith(SymbolKey.PREFIX_CSS_VARIABLE);
        boolean isJsGlobalQuery = keyPrefix.startsWith(SymbolKey.PREFIX_JS_GLOBAL);
        boolean isJsSymQuery = keyPrefix.startsWith(SymbolKey.PREFIX_JS_SYMBOL);
        boolean isJsExportQuery = keyPrefix.startsWith(SymbolKey.PREFIX_JS_EXPORT)
                || keyPrefix.startsWith(SymbolKey.PREFIX_JS_EXPORT_SCOPED);

        Set<String> visitedFiles = new HashSet<>();
        for (Map.Entry<String, List<IndexSymbolEntry>> fileEntry : fileLiveIndexEntries.entrySet()) {
            if (merged.size() >= maxLimit) break;
            String filePath = fileEntry.getKey();
            if (!belongsToProject(filePath, root, canonRoot)) continue;
            String clean = filePath.startsWith("file://") ? filePath.substring(7) : filePath;
            String canonPath = canonicalizeFilePath(new File(clean));
            if (canonPath != null && !visitedFiles.add(canonPath)) continue;

            List<IndexSymbolEntry> entries = fileEntry.getValue();
            if (entries == null || entries.isEmpty()) continue;

            for (IndexSymbolEntry entry : entries) {
                if (merged.size() >= maxLimit) break;
                if (entry == null) continue;
                String key = entry.getKey();
                if (key == null) continue;

                if (wantsHtmlIds) {
                    if (entry.getKind() == IndexSymbolEntry.KIND_HTML_ID || key.startsWith(SymbolKey.PREFIX_HTML_ID)) {
                        String filter = keyPrefix.length() > SymbolKey.PREFIX_HTML_ID.length()
                                ? keyPrefix.substring(SymbolKey.PREFIX_HTML_ID.length()).toLowerCase(Locale.ROOT)
                                : "";
                        if (filter.isEmpty() || entry.getName().toLowerCase(Locale.ROOT).startsWith(filter)) {
                            merged.putIfAbsent(key, entry);
                            merged.putIfAbsent(SymbolKey.htmlId(entry.getName()), entry);
                        }
                    }
                } else if (isCssClassQuery) {
                    if (entry.getKind() == IndexSymbolEntry.KIND_CSS_CLASS
                            || key.startsWith(SymbolKey.PREFIX_CSS_CLASS)
                            || key.startsWith(SymbolKey.PREFIX_CSS_CLASS_SCOPED)) {
                        String filter = effectivePrefix.length() > SymbolKey.PREFIX_CSS_CLASS.length()
                                ? effectivePrefix.substring(SymbolKey.PREFIX_CSS_CLASS.length()).toLowerCase(Locale.ROOT)
                                : "";
                        if (filter.isEmpty() || entry.getName().toLowerCase(Locale.ROOT).startsWith(filter)) {
                            merged.putIfAbsent(key, entry);
                            merged.putIfAbsent(SymbolKey.cssClass(entry.getName()), entry);
                            merged.putIfAbsent(SymbolKey.PREFIX_CSS_CLASS_SCOPED + entry.getName().toLowerCase(Locale.ROOT), entry);
                        }
                    }
                } else if (wantsCssIds) {
                    if (entry.getKind() == IndexSymbolEntry.KIND_CSS_ID || key.startsWith(SymbolKey.PREFIX_CSS_ID)) {
                        String filter = keyPrefix.length() > SymbolKey.PREFIX_CSS_ID.length()
                                ? keyPrefix.substring(SymbolKey.PREFIX_CSS_ID.length()).toLowerCase(Locale.ROOT)
                                : "";
                        if (filter.isEmpty() || entry.getName().toLowerCase(Locale.ROOT).startsWith(filter)) {
                            merged.putIfAbsent(key, entry);
                        }
                    }
                } else if (wantsCssVars) {
                    if (entry.getKind() == IndexSymbolEntry.KIND_CSS_VARIABLE || key.startsWith(SymbolKey.PREFIX_CSS_VARIABLE)) {
                        if (key.startsWith(effectivePrefix)) {
                            merged.putIfAbsent(key, entry);
                        }
                    }
                } else if (isJsGlobalQuery || isJsSymQuery || isJsExportQuery) {
                    if (matchesBroadenedQueryFilter(keyPrefix, entry)) {
                        merged.putIfAbsent(key, entry);
                    }
                } else if (key.startsWith(keyPrefix)) {
                    merged.putIfAbsent(key, entry);
                }
            }
        }
    }

    /**
     * Re-extracts selectors and top-level globals from currently open documents whose text changed,
     * keeping queries consistent with unsaved editor buffers without ever caching closed files in RAM.
     */
    private void refreshOpenDocumentsIfNeeded() {
        if (documents.isEmpty()) return;
        String root = this.projectRoot;
        String canonRoot = normalizeCanonicalRoot(root);
        Set<String> visitedInPass = new HashSet<>();
        boolean selectorChanged = false;

        for (TextSnapshot doc : new ArrayList<>(documents.values())) {
            if (doc == null) continue;
            String uri = doc.getUri();
            String docText = doc.getText();
            String cleanPath = uri.startsWith("file://") ? uri.substring(7) : uri;
            if (!belongsToProject(cleanPath, root, canonRoot)) continue;

            File file = new File(cleanPath);
            String pathKey = canonicalizeFilePath(file);
            if (pathKey == null || !visitedInPass.add(pathKey)) continue;

            int contentHash = docText.hashCode();
            Integer prevHash = docExtractedHashes.get(pathKey);
            if (prevHash != null && prevHash == contentHash) {
                continue;
            }
            docExtractedHashes.put(pathKey, contentHash);

            String lower = file.getName().toLowerCase(Locale.US);
            if (lower.endsWith(".html") || lower.endsWith(".htm")) {
                indexHtmlText(file, docText, new HashSet<>(), new HashSet<>(), null, 0);
                selectorChanged = true;
            } else if (lower.endsWith(".css") || lower.endsWith(".scss")) {
                indexCssText(file, docText, new HashSet<>(), new HashSet<>(), null, 0);
                selectorChanged = true;
            } else if (lower.endsWith(".js") || lower.endsWith(".ts") || lower.endsWith(".jsx")
                    || lower.endsWith(".tsx") || lower.endsWith(".mjs")) {
                String rel = (root != null && !root.isEmpty())
                        ? SegmentedSymbolStore.getRelativePath(new File(root), file).replace('\\', '/')
                        : null;
                indexJsText(file, docText, rel, null, 0);
            }
        }

        if (selectorChanged) {
            rebuildInMemorySelectorLists();
        }
    }

    public InvertedSymbolIndex getInvertedIndex() {
        return invertedIndex;
    }

    public void addProgressListener(IndexingProgressListener listener) {
        if (listener != null && !progressListeners.contains(listener)) {
            progressListeners.add(listener);
        }
    }

    public void removeProgressListener(IndexingProgressListener listener) {
        if (listener != null) {
            progressListeners.remove(listener);
        }
    }

    public boolean isBuilding() {
        return isBuilding.get();
    }

    public boolean isIncrementalScanRunning() {
        return isIncrementalScanRunning.get();
    }

    public boolean isIndexing() {
        return isBuilding.get() || isIncrementalScanRunning.get() || needsIncrementalRescan.get();
    }

    // -------------------------------------------------------------------------
    // Path Canonicalization & File Helpers
    // -------------------------------------------------------------------------

    public static String canonicalize(String uri) {
        if (uri == null) return null;
        String clean = uri;
        if (clean.startsWith("file://")) {
            clean = clean.substring(7);
        }
        try {
            return new File(clean).getAbsolutePath();
        } catch (Exception e) {
            return clean;
        }
    }

    private static boolean isSupportedFile(File file) {
        String name = file.getName().toLowerCase(Locale.US);
        return name.endsWith(".html") || name.endsWith(".htm")
                || name.endsWith(".css") || name.endsWith(".scss")
                || name.endsWith(".js") || name.endsWith(".ts")
                || name.endsWith(".jsx") || name.endsWith(".tsx") || name.endsWith(".mjs")
                || name.endsWith(".json") || name.endsWith(".md")
                || name.endsWith(".svg");
    }

    private static String getLanguageId(String fileName) {
        return FileType.fromFileName(fileName).getLspLanguageId();
    }

    private static boolean isIgnoredDirectory(String name) {
        return name.startsWith(".") || "node_modules".equals(name) || "build".equals(name)
                || "dist".equals(name) || "out".equals(name) || "vendor".equals(name)
                || ".next".equals(name) || ".nuxt".equals(name) || ".vcode".equals(name) || "target".equals(name);
    }

    private String readFile(File file) {
        if (file == null) return null;
        String queryPath = file.getAbsolutePath();
        try {
            queryPath = file.getCanonicalPath();
        } catch (Exception ignored) {
        }

        TextSnapshot doc = documents.get(queryPath);
        if (doc == null && !queryPath.equals(file.getAbsolutePath())) {
            doc = documents.get(file.getAbsolutePath());
        }
        if (doc != null) {
            return doc.getText();
        }

        IVirtualFileSystem vfs = DefaultVirtualFileSystem.getInstance();
        VirtualFile vf = vfs.findFile(file.getAbsolutePath());
        if (vf != null) {
            CharSequence text = vfs.readText(vf);
            if (text != null && text.length() > 0) {
                return text.toString();
            }
        }

        try {
            if (file.length() > 1024 * 1024) return ""; // 1MB limit
            return FileUtils.readFile(file);
        } catch (Exception e) {
            return null;
        }
    }

    // -------------------------------------------------------------------------
    // Project Lifecycle & Full / Incremental Indexing
    // -------------------------------------------------------------------------

    public void initialize(File rootDir) {
        buildIndex(rootDir, null);
    }

    public void indexProject(File root, Runnable onComplete) {
        buildIndex(root, onComplete);
    }

    public void buildIndex(File rootDir) {
        buildIndex(rootDir, null);
    }

    public void buildIndex(File rootDir, Runnable onComplete) {
        if (rootDir == null) {
            if (onComplete != null) IdeScheduler.getInstance().runOnUi(onComplete);
            return;
        }
        if (isIncrementalScanRunning.get() || !isBuilding.compareAndSet(false, true)) {
            if (onComplete != null) IdeScheduler.getInstance().runOnUi(onComplete);
            return;
        }

        String newRootPath = rootDir.getAbsolutePath();
        IdeScheduler.getInstance().runOnIo(() -> {
            try {
                boolean projectChanged = (segmentedStore == null || projectRoot == null || !projectRoot.equals(newRootPath));
                if (projectChanged) {
                    if (segmentedStore != null) {
                        segmentedStore.close();
                    }
                    clearInMemorySymbols();
                    projectRoot = newRootPath;
                    segmentedStore = new SegmentedSymbolStore(rootDir);
                }

                IndexingProgressListener forwarder = new IndexingProgressListener() {
                    @Override
                    public void onIndexingStarted(int totalFiles) {
                        for (IndexingProgressListener l : progressListeners) {
                            try { l.onIndexingStarted(totalFiles); } catch (Exception ignored) {}
                        }
                    }

                    @Override
                    public void onIndexingProgress(int processed, int total, String currentFile) {
                        for (IndexingProgressListener l : progressListeners) {
                            try { l.onIndexingProgress(processed, total, currentFile); } catch (Exception ignored) {}
                        }
                    }

                    @Override
                    public void onIndexingCompleted(int totalSymbols, long durationMs) {
                        for (IndexingProgressListener l : progressListeners) {
                            try { l.onIndexingCompleted(totalSymbols, durationMs); } catch (Exception ignored) {}
                        }
                    }

                    @Override
                    public void onIndexingError(Throwable error) {
                        for (IndexingProgressListener l : progressListeners) {
                            try { l.onIndexingError(error); } catch (Exception ignored) {}
                        }
                    }
                };

                List<File> candidateFiles = new ArrayList<>();
                collectCandidateFiles(rootDir, candidateFiles);
                pruneDeletedFiles(rootDir, candidateFiles);

                if (segmentedStore.isIndexUpToDate(rootDir, candidateFiles)) {
                    for (File f : candidateFiles) {
                        indexFile(f);
                    }
                    cleanStrayTmpFiles(new File(rootDir, ".vcode/cache"));
                    loadCachedSymbolsIntoMemory();
                    if (onComplete != null) {
                        IdeScheduler.getInstance().runOnUi(onComplete);
                    }
                    return;
                }

                segmentedStore.addProgressListener(forwarder);

                Set<String> classNames = new HashSet<>();
                Set<String> cssIds = new HashSet<>();
                Set<String> htmlIds = new HashSet<>();

                segmentedStore.indexFiles(rootDir, candidateFiles, (file, relPath, fileId) -> {
                    List<IndexSymbolEntry> entries = new ArrayList<>();
                    indexFile(file);
                    String name = file.getName().toLowerCase(Locale.US);
                    if (name.endsWith(".css") || name.endsWith(".scss")) {
                        indexCssFile(file, classNames, cssIds, entries, fileId);
                    } else if (name.endsWith(".html") || name.endsWith(".htm")) {
                        indexHtmlFile(file, classNames, htmlIds, entries, fileId);
                    } else if (name.endsWith(".js") || name.endsWith(".ts") || name.endsWith(".jsx") || name.endsWith(".tsx") || name.endsWith(".mjs")) {
                        indexJsFile(file, relPath, entries, fileId);
                    }
                    return entries;
                });

                for (File f : candidateFiles) {
                    boolean alreadyIndexed = fileSymbols.containsKey(f.getAbsolutePath())
                            || persistentRecords.containsKey(f.getAbsolutePath());
                    if (!alreadyIndexed) {
                        indexFile(f);
                    }
                }

                segmentedStore.removeProgressListener(forwarder);
                cleanStrayTmpFiles(new File(rootDir, ".vcode/cache"));
                loadCachedSymbolsIntoMemory();

                if (onComplete != null) {
                    IdeScheduler.getInstance().runOnUi(onComplete);
                }
            } catch (Throwable t) {
                for (IndexingProgressListener l : progressListeners) {
                    try { l.onIndexingError(t); } catch (Exception ignored) {}
                }
            } finally {
                isBuilding.set(false);
            }
        });
    }

    public void indexProjectIncremental(File root) {
        indexProjectIncremental(root, null);
    }

    public void indexProjectIncremental(File root, Runnable onComplete) {
        if (root == null) {
            if (onComplete != null) IdeScheduler.getInstance().runOnUi(onComplete);
            return;
        }
        if (isBuilding.get()) {
            if (onComplete != null) IdeScheduler.getInstance().runOnUi(onComplete);
            return;
        }
        if (!isIncrementalScanRunning.compareAndSet(false, true)) {
            needsIncrementalRescan.set(true);
            if (onComplete != null) IdeScheduler.getInstance().runOnUi(onComplete);
            return;
        }
        projectRoot = root.getAbsolutePath();

        IdeScheduler.getInstance().runOnIo(() -> {
            try {
                ensureSegmentedStoreForRoot(root, false);
                List<File> candidateFiles = new ArrayList<>();
                collectCandidateFiles(root, candidateFiles);
                pruneDeletedFiles(root, candidateFiles);

                Set<String> classNames = new HashSet<>();
                Set<String> cssIds = new HashSet<>();
                Set<String> htmlIds = new HashSet<>();

                segmentedStore.indexFiles(root, candidateFiles, (file, relPath, fileId) -> {
                    List<IndexSymbolEntry> entries = new ArrayList<>();
                    indexFile(file);
                    String name = file.getName().toLowerCase(Locale.US);
                    if (name.endsWith(".css") || name.endsWith(".scss")) {
                        indexCssFile(file, classNames, cssIds, entries, fileId);
                    } else if (name.endsWith(".html") || name.endsWith(".htm")) {
                        indexHtmlFile(file, classNames, htmlIds, entries, fileId);
                    } else if (name.endsWith(".js") || name.endsWith(".ts") || name.endsWith(".jsx") || name.endsWith(".tsx") || name.endsWith(".mjs")) {
                        indexJsFile(file, relPath, entries, fileId);
                    }
                    return entries;
                }, false);

                for (File f : candidateFiles) {
                    boolean alreadyIndexed = fileSymbols.containsKey(f.getAbsolutePath())
                            || persistentRecords.containsKey(f.getAbsolutePath());
                    if (!alreadyIndexed) {
                        indexFile(f);
                    }
                }

                cleanStrayTmpFiles(new File(root, ".vcode/cache"));
                loadCachedSymbolsIntoMemory();
                if (onComplete != null) {
                    IdeScheduler.getInstance().runOnUi(onComplete);
                }
            } catch (Throwable ignored) {
            } finally {
                isIncrementalScanRunning.set(false);
                if (needsIncrementalRescan.getAndSet(false)) {
                    indexProjectIncremental(root, null);
                }
            }
        });
    }

    /**
     * Performs targeted delta indexing on only the specified dirty/modified files and deleted files,
     * without traversing the project directory tree or scanning untouched files.
     *
     * @param root         The project root directory.
     * @param dirtyFiles   Collection of files that were created or modified.
     * @param deletedFiles Collection of files that were deleted or moved away.
     */
    public void indexFilesDelta(File root, Collection<File> dirtyFiles, Collection<File> deletedFiles) {
        indexFilesDelta(root, dirtyFiles, deletedFiles, null);
    }

    /**
     * Performs targeted delta indexing on only the specified dirty/modified files and deleted files,
     * notifying {@code onComplete} on the main thread upon completion.
     *
     * @param root         The project root directory.
     * @param dirtyFiles   Collection of files that were created or modified.
     * @param deletedFiles Collection of files that were deleted or moved away.
     * @param onComplete   Optional completion callback to execute on the main thread.
     */
    public void indexFilesDelta(File root, Collection<File> dirtyFiles, Collection<File> deletedFiles, Runnable onComplete) {
        if (root == null) {
            if (onComplete != null) IdeScheduler.getInstance().runOnUi(onComplete);
            return;
        }
        if ((dirtyFiles == null || dirtyFiles.isEmpty()) && (deletedFiles == null || deletedFiles.isEmpty())) {
            if (onComplete != null) IdeScheduler.getInstance().runOnUi(onComplete);
            return;
        }

        projectRoot = root.getAbsolutePath();

        IdeScheduler.getInstance().runOnIo(() -> {
            try {
                ensureSegmentedStoreForRoot(root, false);

                // 1. Process deleted files first
                if (deletedFiles != null && !deletedFiles.isEmpty()) {
                    for (File deleted : deletedFiles) {
                        if (deleted != null) {
                            if (deleted.isDirectory()) {
                                onDirectoryDeleted(deleted);
                            } else {
                                removeFileFromIndex(deleted);
                            }
                        }
                    }
                }

                // 2. Expand dirty directories if any and collect supported candidate files
                List<File> supportedDirty = new ArrayList<>();
                if (dirtyFiles != null && !dirtyFiles.isEmpty()) {
                    for (File f : dirtyFiles) {
                        if (f != null && f.exists()) {
                            if (f.isDirectory()) {
                                collectCandidateFiles(f, supportedDirty);
                            } else if (isSupportedFile(f)) {
                                supportedDirty.add(f);
                            }
                        }
                    }
                }

                if (!supportedDirty.isEmpty()) {
                    Set<String> classNames = new HashSet<>();
                    Set<String> cssIds = new HashSet<>();
                    Set<String> htmlIds = new HashSet<>();
                    boolean hasCssOrHtml = false;

                    boolean acquiredWriteLock = false;
                    if (indexLock.getReadHoldCount() == 0 && !indexLock.isWriteLockedByCurrentThread()) {
                        indexLock.writeLock().lock();
                        acquiredWriteLock = true;
                    }
                    try {
                        segmentedStore.indexDirtyFiles(root, supportedDirty, deletedFiles, (file, relPath, fileId) -> {
                            List<IndexSymbolEntry> entries = new ArrayList<>();
                            indexFile(file);
                            String name = file.getName().toLowerCase(Locale.US);
                            if (name.endsWith(".css") || name.endsWith(".scss")) {
                                indexCssFile(file, classNames, cssIds, entries, fileId);
                            } else if (name.endsWith(".html") || name.endsWith(".htm")) {
                                indexHtmlFile(file, classNames, htmlIds, entries, fileId);
                            } else if (name.endsWith(".js") || name.endsWith(".ts") || name.endsWith(".jsx") || name.endsWith(".tsx") || name.endsWith(".mjs")) {
                                indexJsFile(file, relPath, entries, fileId);
                            }
                            return entries;
                        });

                        // Ensure in-memory state is refreshed for each dirty file
                        for (File f : supportedDirty) {
                            indexFile(f);
                            String name = f.getName().toLowerCase(Locale.US);
                            if (name.endsWith(".css") || name.endsWith(".scss") || name.endsWith(".html") || name.endsWith(".htm")) {
                                hasCssOrHtml = true;
                            }
                        }
                    } finally {
                        if (acquiredWriteLock) {
                            indexLock.writeLock().unlock();
                        }
                    }

                    if (hasCssOrHtml) {
                        rebuildInMemorySelectorLists();
                    }
                }

                if (onComplete != null) {
                    IdeScheduler.getInstance().runOnUi(onComplete);
                }
            } catch (Throwable ignored) {
            }
        });
    }

    private void ensureSegmentedStoreForRoot(@NonNull File rootDir, boolean clearMemoryOnSwitch) {
        if (indexLock.getReadHoldCount() > 0) {
            return; // Regression guard: never acquire writeLock while current thread holds readLock
        }
        indexLock.writeLock().lock();
        try {
            String newRootCanon = canonicalizeFilePath(rootDir);
            File existingRoot = segmentedStore != null ? segmentedStore.getProjectRoot() : null;
            String existingCanon = existingRoot != null ? canonicalizeFilePath(existingRoot) : null;
            boolean sameStoreRoot = segmentedStore != null
                    && ((newRootCanon != null && newRootCanon.equals(existingCanon))
                    || (existingRoot != null && existingRoot.getAbsolutePath().equals(rootDir.getAbsolutePath())));
            if (!sameStoreRoot) {
                if (segmentedStore != null) {
                    segmentedStore.close();
                }
                if (clearMemoryOnSwitch) {
                    clearInMemorySymbols();
                }
                projectRoot = rootDir.getAbsolutePath();
                segmentedStore = new SegmentedSymbolStore(rootDir);
            }
        } finally {
            indexLock.writeLock().unlock();
        }
    }

    private void collectCandidateFiles(File dir, List<File> candidateFiles) {
        if (dir == null || !dir.exists()) return;
        String dirName = dir.getName();
        if (isIgnoredDirectory(dirName)) return;

        List<File> files = DefaultVirtualFileSystem.getInstance().listCachedFiles(dir);
        if (files == null || files.isEmpty()) {
            File[] diskFiles = dir.listFiles();
            if (diskFiles == null) return;
            files = new ArrayList<>();
            for (File f : diskFiles) {
                if (!f.getName().startsWith(".")) {
                    files.add(f);
                }
            }
        }

        for (File f : files) {
            if (f.isDirectory() && f.exists()) {
                collectCandidateFiles(f, candidateFiles);
            } else if (isSupportedFile(f) && f.exists()) {
                candidateFiles.add(f);
            } else if (!f.exists()) {
                DefaultVirtualFileSystem.getInstance().invalidateDirectory(dir);
            }
        }
    }

    private void pruneDeletedFiles(File rootDir, List<File> candidateFiles) {
        for (String uri : new ArrayList<>(documents.keySet())) {
            TextSnapshot doc = documents.get(uri);
            if (doc != null && doc.getVersion() > 0) {
                continue;
            }
            File f = new File(uri.startsWith("file://") ? uri.substring(7) : uri);
            if (!f.exists()) {
                removeFileFromIndex(f);
            }
        }
        for (String uri : new ArrayList<>(fileSymbols.keySet())) {
            TextSnapshot doc = documents.get(uri);
            if (doc != null && doc.getVersion() > 0) {
                continue;
            }
            File f = new File(uri.startsWith("file://") ? uri.substring(7) : uri);
            if (!f.exists()) {
                removeFileFromIndex(f);
            }
        }
        for (String uri : new ArrayList<>(persistentRecords.keySet())) {
            TextSnapshot doc = documents.get(uri);
            if (doc != null && doc.getVersion() > 0) {
                continue;
            }
            File f = new File(uri.startsWith("file://") ? uri.substring(7) : uri);
            if (!f.exists()) {
                removeFileFromIndex(f);
            }
        }
    }

    private static void cleanStrayTmpFiles(File cacheDir) {
        if (cacheDir == null || !cacheDir.exists() || !cacheDir.isDirectory()) return;
        File[] tmpFiles = cacheDir.listFiles((dir, name) -> name.endsWith(".tmp"));
        if (tmpFiles != null) {
            for (File tmp : tmpFiles) {
                tmp.delete();
            }
        }
    }

    public void reset() {
        clear();
    }

    public void clear() {
        boolean acquiredWriteLock = false;
        if (indexLock.getReadHoldCount() == 0 && !indexLock.isWriteLockedByCurrentThread()) {
            indexLock.writeLock().lock();
            acquiredWriteLock = true;
        }
        try {
            projectRoot = null;
            isBuilding.set(false);
            isIncrementalScanRunning.set(false);
            needsIncrementalRescan.set(false);
            liveBufferDebouncer.cancelAll();
            documents.clear();
            fileSymbols.clear();
            parseResults.clear();
            exportTables.clear();
            persistentRecords.clear();
            invertedIndex.clear();
            clearInMemorySymbols();
            DefaultVirtualFileSystem.getInstance().clearCache();
            if (segmentedStore != null) {
                segmentedStore.close();
                segmentedStore = null;
            }
            LspEditorBridge.resetProjectSession();
        } finally {
            if (acquiredWriteLock) {
                indexLock.writeLock().unlock();
            }
        }
    }

    public void clearInMemorySymbols() {
        boolean acquiredWriteLock = false;
        if (indexLock.getReadHoldCount() == 0 && !indexLock.isWriteLockedByCurrentThread()) {
            indexLock.writeLock().lock();
            acquiredWriteLock = true;
        }
        try {
            for (Map<String, List<CompletionItem>> map : scopedSymbols.values()) {
                map.clear();
            }
            classMembers.clear();
            fileClassMembers.clear();
            fileCssClasses.clear();
            fileCssIds.clear();
            fileHtmlClasses.clear();
            fileHtmlIds.clear();
            fileCssVariables.clear();
            fileJsSymbols.clear();
            fileJsGlobals.clear();
            docExtractedHashes.clear();
            cssClassItems = Collections.emptyList();
            cssIdItems = Collections.emptyList();
            htmlIdItems = Collections.emptyList();
            htmlClassItems = Collections.emptyList();
            cssVariableItems = Collections.emptyList();
            jsFileExports.clear();
            dependencyExports.clear();
            dependencyMembers.clear();
        } finally {
            if (acquiredWriteLock) {
                indexLock.writeLock().unlock();
            }
        }
    }

    // -------------------------------------------------------------------------
    // Document Management
    // -------------------------------------------------------------------------

    public void updateDocument(TextSnapshot doc) {
        if (doc == null) return;
        String docUri = doc.getUri();
        String docText = doc.getText();
        String canon = canonicalize(docUri);
        TextSnapshot prev = documents.get(docUri);
        if (prev == null && canon != null) {
            prev = documents.get(canon);
        }
        boolean textChanged = (prev != null && !docText.equals(prev.getText()));
        documents.put(docUri, doc);
        if (canon != null && !canon.equals(docUri)) {
            documents.put(canon, doc);
        }
        if (textChanged || prev == null) {
            // Keep existing symbols in fileJsSymbols, jsFileExports, fileSymbols, and invertedIndex
            // until the background live-buffer parser atomically swaps them with the new extraction.
            markDocumentHashesStale(docUri, canon);
            scheduleLiveBufferSymbolUpdate(doc);
        }
    }

    public void updateDocument(File file) {
        if (file == null) return;
        String text = readFile(file);
        if (text != null) {
            updateDocument(new TextSnapshot(file.getAbsolutePath(), 0, getLanguageId(file.getName()), text));
        }
    }

    public void updateDocumentSnapshot(String uri, String text, String languageId) {
        if (uri == null || text == null) return;
        TextSnapshot oldDoc = getDocument(uri);
        int version = (oldDoc != null) ? oldDoc.getVersion() + 1 : 1;
        TextSnapshot doc = new TextSnapshot(uri, version, languageId != null ? languageId : "javascript", text);
        documents.put(uri, doc);
        String canon = canonicalize(uri);
        if (canon != null && !canon.equals(uri)) {
            documents.put(canon, doc);
        }
        boolean changed = (oldDoc == null || !text.equals(oldDoc.getText()));
        if (changed) {
            markDocumentHashesStale(uri, canon);
            scheduleLiveBufferSymbolUpdate(doc);
        }
        if (canon != null) {
            ParseResult cachedPr = parseResults.get(canon);
            if (cachedPr != null && !text.equals(cachedPr.source)) {
                parseResults.remove(canon);
                exportTables.remove(canon);
            }
        }
        if (!uri.equals(canon)) {
            ParseResult cachedPr = parseResults.get(uri);
            if (cachedPr != null && !text.equals(cachedPr.source)) {
                parseResults.remove(uri);
                exportTables.remove(uri);
            }
        }
    }

    private void markDocumentHashesStale(@Nullable String uri, @Nullable String canon) {
        String clean = (uri != null && uri.startsWith("file://")) ? uri.substring(7) : uri;
        String fileCanon = (clean != null && !clean.isEmpty()) ? canonicalizeFilePath(new File(clean)) : null;

        if (uri != null) docExtractedHashes.remove(uri);
        if (canon != null) docExtractedHashes.remove(canon);
        if (clean != null) docExtractedHashes.remove(clean);
        if (fileCanon != null) docExtractedHashes.remove(fileCanon);
    }

    /**
     * Schedules a 150ms debounced in-memory live-buffer symbol extraction on the CPU executor
     * without touching on-disk {@code .bin} segments. When extraction completes, the previous
     * symbols for the file are atomically swapped under the index write lock.
     */
    private void scheduleLiveBufferSymbolUpdate(@NonNull TextSnapshot doc) {
        String docUri = doc.getUri();
        String canon = canonicalize(docUri);
        String taskKey = (canon != null && !canon.isEmpty()) ? canon : docUri;
        liveBufferDebouncer.schedule(taskKey, LIVE_BUFFER_DEBOUNCE_MS, token -> {
            if (!token.isCancelled()) {
                IdeScheduler.getInstance().runOnCompute(() -> extractAndSwapLiveDocumentSymbols(doc));
            }
        });
    }

    /**
     * Parses a live editor buffer purely in memory on a CPU worker thread and atomically swaps
     * the file's symbol entries across {@code fileSymbols}, {@code invertedIndex}, {@code fileJsSymbols},
     * {@code jsFileExports}, {@code fileJsGlobals}, and selector maps without disk segment writes.
     */
    private void extractAndSwapLiveDocumentSymbols(@NonNull TextSnapshot doc) {
        String docUri = doc.getUri();
        String docText = doc.getText();
        String docLangId = doc.getLanguageId();
        String canon = canonicalize(docUri);
        TextSnapshot latest = documents.get(docUri);
        if (latest == null && canon != null) {
            latest = documents.get(canon);
        }
        if (latest != null && !latest.getText().equals(docText)) {
            return; // Superseded by a newer keystroke
        }

        String cleanPath = docUri.startsWith("file://") ? docUri.substring(7) : docUri;
        File file = new File(cleanPath);
        String pathKey = canonicalizeFilePath(file);
        String lowerName = file.getName().toLowerCase(Locale.US);

        boolean isJsDoc = lowerName.endsWith(".js") || lowerName.endsWith(".ts") || lowerName.endsWith(".jsx")
                || lowerName.endsWith(".tsx") || lowerName.endsWith(".mjs")
                || "javascript".equals(docLangId) || "typescript".equals(docLangId);
        boolean isHtmlDoc = lowerName.endsWith(".html") || lowerName.endsWith(".htm") || "html".equals(docLangId);
        List<SymbolEntry> extractedSymbols;
        List<IndexSymbolEntry> liveEntries;
        Map<String, CompletionItem> newJsSymbols = null;
        List<CompletionItem> newExports = null;
        List<IndexSymbolEntry> newGlobals = null;
        Map<String, List<CompletionItem>> newClassMembers = null;

        Set<String> newCssClasses = null;
        Set<String> newCssIds = null;
        Set<String> newHtmlClasses = null;
        Set<String> newHtmlIds = null;
        Map<String, String> newCssVars = null;

        // Acquire the authoritative CstLease once across symbol + live extraction so JS/HTML avoid extra parses
        try (CstLease sharedLease = (NativeTreeSitterBridge.isAvailable() && (isJsDoc || isHtmlDoc))
                ? SyntaxTreeManager.getInstance().acquireOrParse(docUri, doc, null)
                : null) {
            extractedSymbols = SymbolExtractor.extractSymbols(doc);

            String relPath = (projectRoot != null && !projectRoot.isEmpty())
                    ? SegmentedSymbolStore.getRelativePath(new File(projectRoot), file).replace('\\', '/')
                    : file.getName();
            int fileId = 0;
            if (segmentedStore != null && segmentedStore.getCatalog() != null) {
                IndexCatalog.FileFingerprint fp = segmentedStore.getCatalog().getFingerprint(relPath);
                if (fp != null) {
                    fileId = fp.fileId;
                }
            }
            liveEntries = SymbolExtractor.extractIndexEntries(doc, relPath, fileId);

            if (isJsDoc) {
                JsLiveExtractionResult jsRes = extractJsLiveInMemory(file, docText);
                newJsSymbols = jsRes.symbols;
                newExports = jsRes.exports;
                newGlobals = jsRes.globals;
                newClassMembers = jsRes.classMembers;
            } else if (isHtmlDoc) {
                HtmlLiveExtractionResult htmlRes = extractHtmlLiveInMemory(file, docText);
                newCssClasses = htmlRes.styleClasses;
                newCssIds = htmlRes.styleIds;
                newHtmlClasses = htmlRes.htmlClasses;
                newHtmlIds = htmlRes.htmlIds;
                newCssVars = htmlRes.cssVars;
                newJsSymbols = htmlRes.scriptSymbols;
                newGlobals = htmlRes.scriptGlobals;
            } else if (lowerName.endsWith(".css") || lowerName.endsWith(".scss")
                    || "css".equals(docLangId) || "scss".equals(docLangId)) {
                newCssClasses = new HashSet<>();
                newCssIds = new HashSet<>();
                newCssVars = new HashMap<>();
                extractSelectorsFromCssText(docText, newCssClasses, newCssIds, newCssVars);
            }
        }

        if (liveEntries != null && !liveEntries.isEmpty()) {
            boolean isHtml = lowerName.endsWith(".html") || lowerName.endsWith(".htm") || "html".equals(docLangId);
            boolean isCss = lowerName.endsWith(".css") || lowerName.endsWith(".scss") || "css".equals(docLangId) || "scss".equals(docLangId);
            if (isHtml) {
                if (newHtmlClasses == null) newHtmlClasses = new HashSet<>();
                if (newHtmlIds == null) newHtmlIds = new HashSet<>();
            }
            if (isCss) {
                if (newCssClasses == null) newCssClasses = new HashSet<>();
                if (newCssIds == null) newCssIds = new HashSet<>();
            }
            if (newCssVars == null) newCssVars = new HashMap<>();
            if (newGlobals == null) newGlobals = new ArrayList<>();
            for (IndexSymbolEntry entry : liveEntries) {
                if (entry == null) continue;
                String name = entry.getName();
                if (name == null || name.isEmpty()) continue;
                byte kind = entry.getKind();
                if (kind == IndexSymbolEntry.KIND_HTML_ID) {
                    if (newHtmlIds != null) newHtmlIds.add(name);
                } else if (kind == IndexSymbolEntry.KIND_CSS_CLASS) {
                    if (newHtmlClasses != null) newHtmlClasses.add(name);
                    if (newCssClasses != null) newCssClasses.add(name);
                } else if (kind == IndexSymbolEntry.KIND_CSS_ID) {
                    if (newCssIds != null) newCssIds.add(name);
                } else if (kind == IndexSymbolEntry.KIND_CSS_VARIABLE) {
                    if (newCssVars != null) newCssVars.put(name, entry.getDetail() != null ? entry.getDetail() : "");
                } else if (kind == IndexSymbolEntry.KIND_JS_GLOBAL) {
                    if (newGlobals != null) newGlobals.add(entry);
                } else if (kind == IndexSymbolEntry.KIND_JS_EXPORT) {
                    if (newExports == null) newExports = new ArrayList<>();
                    newExports.add(new CompletionItem(name, name, entry.getDetail(), CompletionItem.Type.FUNCTION, 0));
                }
            }

            Set<String> existingNames = new HashSet<>();
            for (SymbolEntry se : extractedSymbols) {
                if (se.name != null) existingNames.add(se.name);
            }
            for (IndexSymbolEntry ie : liveEntries) {
                if (ie != null && ie.getName() != null && existingNames.add(ie.getName())) {
                    int line = Math.max(0, ie.getLine() - 1);
                    LspPosition pos = new LspPosition(line, 0);
                    LspRange range = new LspRange(pos, new LspPosition(line, ie.getName().length()));
                    int symKind = SymbolEntry.KIND_VARIABLE;
                    if (ie.getKind() == IndexSymbolEntry.KIND_HTML_ID) symKind = SymbolEntry.KIND_HTML_ID;
                    else if (ie.getKind() == IndexSymbolEntry.KIND_CSS_CLASS) symKind = SymbolEntry.KIND_CSS_CLASS;
                    else if (ie.getKind() == IndexSymbolEntry.KIND_CSS_ID) symKind = SymbolEntry.KIND_CSS_ID;
                    else if (ie.getKind() == IndexSymbolEntry.KIND_JS_EXPORT) symKind = SymbolEntry.KIND_FUNCTION;
                    else if (ie.getKind() == IndexSymbolEntry.KIND_JS_GLOBAL) symKind = SymbolEntry.KIND_VARIABLE;
                    extractedSymbols.add(new SymbolEntry(ie.getName(), docUri, range, symKind, ie.getDetail()));
                }
            }
        }

        if (indexLock.getReadHoldCount() > 0) {
            return; // Regression guard: never acquire writeLock while current thread holds readLock
        }
        indexLock.writeLock().lock();
        try {
            TextSnapshot currentDoc = documents.get(docUri);
            if (currentDoc == null && canon != null) {
                currentDoc = documents.get(canon);
            }
            if (currentDoc != null && !currentDoc.getText().equals(docText)) {
                return; // Newer edit arrived while parsing; keep current symbols until newer parse finishes
            }

            // Atomic swap of fileSymbols and invertedIndex
            fileSymbols.put(docUri, extractedSymbols);
            invertedIndex.indexFile(docUri, extractedSymbols);
            if (canon != null && !canon.equals(docUri)) {
                fileSymbols.put(canon, extractedSymbols);
                invertedIndex.indexFile(canon, extractedSymbols);
            }
            if (pathKey != null && !pathKey.equals(docUri) && !pathKey.equals(canon)) {
                fileSymbols.put(pathKey, extractedSymbols);
                invertedIndex.indexFile(pathKey, extractedSymbols);
            }

            if (file.exists()) {
                int segId = 0;
                if (segmentedStore != null && projectRoot != null) {
                    String rel = SegmentedSymbolStore.getRelativePath(new File(projectRoot), file);
                    IndexCatalog.FileFingerprint fp = segmentedStore.getCatalog().getFingerprint(rel);
                    if (fp != null) {
                        segId = fp.segmentId;
                    }
                }
                persistentRecords.put(docUri, new FileSymbolRecord(file.lastModified(), file.length(), extractedSymbols, segId));
            }

            // Atomic swap of JS/TS symbols, exports, globals, and class members
            if (newJsSymbols != null) {
                putForAllPathKeys(fileJsSymbols, newJsSymbols, docUri, canon, cleanPath, pathKey);
            }
            if (newExports != null) {
                putForAllPathKeys(jsFileExports, newExports, docUri, canon, cleanPath, pathKey);
            }
            if (newGlobals != null) {
                List<IndexSymbolEntry> immutableGlobals = newGlobals.isEmpty()
                        ? Collections.emptyList()
                        : Collections.unmodifiableList(newGlobals);
                putForAllPathKeys(fileJsGlobals, immutableGlobals, docUri, canon, cleanPath, pathKey);
            }
            if (newClassMembers != null && pathKey != null) {
                fileClassMembers.put(pathKey, newClassMembers);
                classMembers.putAll(newClassMembers);
            }
            if (liveEntries != null) {
                List<IndexSymbolEntry> immutableLiveEntries = liveEntries.isEmpty()
                        ? Collections.emptyList()
                        : Collections.unmodifiableList(liveEntries);
                putForAllPathKeys(fileLiveIndexEntries, immutableLiveEntries, docUri, canon, cleanPath, pathKey);
            }

            // Atomic swap of CSS/HTML selector caches
            boolean selectorsUpdated = false;
            if (newCssClasses != null && pathKey != null) {
                fileCssClasses.put(pathKey, newCssClasses);
                selectorsUpdated = true;
            }
            if (newCssIds != null && pathKey != null) {
                fileCssIds.put(pathKey, newCssIds);
                selectorsUpdated = true;
            }
            if (newHtmlClasses != null && pathKey != null) {
                fileHtmlClasses.put(pathKey, newHtmlClasses);
                selectorsUpdated = true;
            }
            if (newHtmlIds != null && pathKey != null) {
                fileHtmlIds.put(pathKey, newHtmlIds);
                selectorsUpdated = true;
            }
            if (newCssVars != null && pathKey != null) {
                fileCssVariables.put(pathKey, newCssVars);
                selectorsUpdated = true;
            }
            if (selectorsUpdated) {
                rebuildInMemorySelectorLists();
            }

            int hash = docText.hashCode();
            docExtractedHashes.put(docUri, hash);
            if (canon != null) docExtractedHashes.put(canon, hash);
            if (pathKey != null) docExtractedHashes.put(pathKey, hash);
        } finally {
            indexLock.writeLock().unlock();
        }
    }

    private static <V> void putForAllPathKeys(Map<String, V> map, V value, String... keys) {
        for (String key : keys) {
            if (key != null && !key.isEmpty()) {
                map.put(key, value);
            }
        }
    }

    private static final class JsLiveExtractionResult {
        final Map<String, CompletionItem> symbols;
        final List<CompletionItem> exports;
        final List<IndexSymbolEntry> globals;
        final Map<String, List<CompletionItem>> classMembers;

        JsLiveExtractionResult(Map<String, CompletionItem> symbols, List<CompletionItem> exports,
                               List<IndexSymbolEntry> globals, Map<String, List<CompletionItem>> classMembers) {
            this.symbols = symbols;
            this.exports = exports;
            this.globals = globals;
            this.classMembers = classMembers;
        }
    }

    private static final class HtmlLiveExtractionResult {
        final Set<String> styleClasses;
        final Set<String> styleIds;
        final Set<String> htmlClasses;
        final Set<String> htmlIds;
        final Map<String, String> cssVars;
        final Map<String, CompletionItem> scriptSymbols;
        final List<IndexSymbolEntry> scriptGlobals;

        HtmlLiveExtractionResult(Set<String> styleClasses, Set<String> styleIds, Set<String> htmlClasses,
                                 Set<String> htmlIds, Map<String, String> cssVars,
                                 Map<String, CompletionItem> scriptSymbols, List<IndexSymbolEntry> scriptGlobals) {
            this.styleClasses = styleClasses;
            this.styleIds = styleIds;
            this.htmlClasses = htmlClasses;
            this.htmlIds = htmlIds;
            this.cssVars = cssVars;
            this.scriptSymbols = scriptSymbols;
            this.scriptGlobals = scriptGlobals;
        }
    }

    private JsLiveExtractionResult extractJsLiveInMemory(File file, String content) {
        Map<String, CompletionItem> symbolsMap = new LinkedHashMap<>();
        List<CompletionItem> exports = new ArrayList<>();
        List<IndexSymbolEntry> globals = new ArrayList<>();
        Map<String, List<CompletionItem>> classesMap = new HashMap<>();
        if (content == null || content.isEmpty()) {
            return new JsLiveExtractionResult(symbolsMap, exports, globals, classesMap);
        }

        JsSyntaxTree tree = null;
        if (NativeTreeSitterBridge.isAvailable() && file != null) {
            try (CstLease lease = SyntaxTreeManager.getInstance().acquireLatest(file.getAbsolutePath())) {
                if (lease != null && !lease.isClosed() && lease.snapshot().getText().length() == content.length()) {
                    tree = lease.getJsSyntaxTree();
                }
            } catch (Throwable ignored) {
            }
        }
        if (tree == null) {
            TokenStream stream = JsLexer.tokenize(content);
            tree = JsParser.parseTopLevel(content, stream);
        }
        if (tree == null) {
            return new JsLiveExtractionResult(symbolsMap, exports, globals, classesMap);
        }
        extractSymbolsFromJsTree(tree, symbolsMap, file.getName());

        Map<String, String> signatures = new HashMap<>();
        for (int i = 1; i < tree.nodeCount; i++) {
            int type = tree.nodeType[i];
            if (type == JsSyntaxTree.N_FUNC_DECL || type == JsSyntaxTree.N_ARROW_FUNC) {
                String name = tree.nodeName[i];
                if ((name == null || name.isEmpty()) && type == JsSyntaxTree.N_ARROW_FUNC
                        && tree.nodeParent[i] > 0 && tree.nodeType[tree.nodeParent[i]] == JsSyntaxTree.N_VAR_DECL) {
                    name = tree.nodeName[tree.nodeParent[i]];
                }
                if (name != null && !name.isEmpty() && isValidJsIdentifier(name)) {
                    StringBuilder sig = new StringBuilder("(");
                    boolean first = true;
                    int child = tree.nodeChild[i];
                    while (child != 0) {
                        if (tree.nodeType[child] == JsSyntaxTree.N_PARAM) {
                            if (!first) sig.append(", ");
                            sig.append(tree.nodeName[child] != null ? tree.nodeName[child] : "arg");
                            first = false;
                        }
                        child = tree.nodeSibling[child];
                    }
                    sig.append(")");
                    signatures.put(name, sig.toString());
                }
            }
        }

        Set<String> seenExports = new HashSet<>();
        JsExportTable exportTable = JsExportTable.build(tree, file.getAbsolutePath());
        for (int e = 0; e < exportTable.count; e++) {
            String name = exportTable.exportName[e];
            if (name != null && !name.isEmpty() && isValidJsIdentifier(name) && seenExports.add(name)) {
                String sig = signatures.getOrDefault(name, "");
                exports.add(new CompletionItem(name + sig, name, "Export", CompletionItem.Type.VALUE, 0));
            }
        }
        scanModuleExports(content, exports, signatures, seenExports, file);

        Set<String> exportedNames = new HashSet<>();
        for (CompletionItem ci : exports) {
            String expName = ci.getEffectiveInsertText();
            if (expName != null && !expName.isEmpty()) {
                exportedNames.add(expName);
            }
        }

        String effectiveRel = (projectRoot != null && !projectRoot.isEmpty())
                ? SegmentedSymbolStore.getRelativePath(new File(projectRoot), file)
                : file.getName();

        Set<String> seenGlobals = new HashSet<>();
        for (int i = 1; i < tree.nodeCount; i++) {
            int parent = tree.nodeParent[i];
            boolean isTopLevel = (parent == 0);
            boolean isTopDestructuredVar = !isTopLevel && parent > 0 && parent < tree.nodeCount
                    && tree.nodeType[parent] == JsSyntaxTree.N_VAR_DECL
                    && "{destructure}".equals(tree.nodeName[parent])
                    && tree.nodeParent[parent] == 0;
            if (!isTopLevel && !isTopDestructuredVar) continue;

            int type = tree.nodeType[i];
            String name = tree.nodeName[i];
            if (name == null || name.isEmpty() || !isValidJsIdentifier(name)) continue;
            if (exportedNames.contains(name) || !seenGlobals.add(name)) continue;

            if (type == JsSyntaxTree.N_FUNC_DECL || type == JsSyntaxTree.N_ARROW_FUNC
                    || type == JsSyntaxTree.N_VAR_DECL || type == JsSyntaxTree.N_CLASS_DECL) {
                int line = computeLineNumber(content, tree.nodeStart[i]);
                String detail = signatures.getOrDefault(name, type == JsSyntaxTree.N_CLASS_DECL ? "class" : "global");
                String key = SymbolKey.jsGlobal(effectiveRel, name);
                globals.add(new IndexSymbolEntry(key, name, IndexSymbolEntry.KIND_JS_GLOBAL,
                        IndexSymbolEntry.FLAG_NONE, 0, line, detail));
            }
        }

        for (int i = 1; i < tree.nodeCount; i++) {
            int nodeType = tree.nodeType[i];
            if (nodeType == JsSyntaxTree.N_CLASS_DECL || nodeType == JsSyntaxTree.N_INTERFACE
                    || nodeType == JsSyntaxTree.N_ENUM || nodeType == JsSyntaxTree.N_TYPE_ALIAS) {
                String className = tree.nodeName[i];
                if (className == null || className.isEmpty()) continue;
                List<CompletionItem> members = new ArrayList<>();
                Set<String> seen = new HashSet<>();
                int child = tree.nodeChild[i];
                while (child != 0) {
                    int cType = tree.nodeType[child];
                    String name = tree.nodeName[child];
                    if (name != null && !name.isEmpty() && !seen.contains(name) && !isIgnoredProp(name)
                            && (isValidJsIdentifier(name) || "constructor".equals(name))) {
                        if (cType == JsSyntaxTree.N_METHOD || cType == JsSyntaxTree.N_GETTER || cType == JsSyntaxTree.N_SETTER) {
                            seen.add(name);
                            members.add(new CompletionItem(name, name + "(|)", className + " method", CompletionItem.Type.FUNCTION, 0));
                        } else if (cType == JsSyntaxTree.N_PROPERTY) {
                            seen.add(name);
                            members.add(new CompletionItem(name, name, className + " property", CompletionItem.Type.VALUE, 0));
                        }
                    }
                    child = tree.nodeSibling[child];
                }
                classesMap.put(className, members);
            }
        }

        return new JsLiveExtractionResult(symbolsMap, exports, globals, classesMap);
    }

    private HtmlLiveExtractionResult extractHtmlLiveInMemory(File file, String content) {
        Set<String> htmlClasses = new HashSet<>();
        Set<String> htmlIds = new HashSet<>();
        Set<String> styleClasses = new HashSet<>();
        Set<String> styleIds = new HashSet<>();
        Map<String, String> cssVars = new HashMap<>();
        Map<String, CompletionItem> scriptSymbols = new LinkedHashMap<>();
        List<IndexSymbolEntry> scriptGlobals = new ArrayList<>();

        if (content == null || content.isEmpty()) {
            return new HtmlLiveExtractionResult(styleClasses, styleIds, htmlClasses, htmlIds, cssVars, scriptSymbols, scriptGlobals);
        }

        HtmlTokenStream stream = HtmlLexer.tokenize(content);
        ParseResult result = HtmlParser.parse(content, stream);
        HtmlSyntaxTree tree = result != null ? result.htmlTree : null;
        if (tree != null) {
            for (int i = 1; i < tree.nodeCount; i++) {
                if (tree.nodeType[i] == HtmlSyntaxTree.N_ATTRIBUTE) {
                    String attrName = tree.nodeName[i];
                    String attrValue = tree.nodeValue[i];
                    if (attrName == null || attrValue == null) continue;
                    if ("id".equalsIgnoreCase(attrName)) {
                        String id = stripQuotes(attrValue).trim();
                        if (id.startsWith("#")) id = id.substring(1).trim();
                        if (!id.isEmpty() && isValidHtmlId(id)) {
                            htmlIds.add(id);
                        }
                    } else if ("class".equalsIgnoreCase(attrName)) {
                        String unquoted = stripQuotes(attrValue);
                        int vLen = unquoted.length();
                        int start = 0;
                        for (int j = 0; j <= vLen; j++) {
                            if (j == vLen || Character.isWhitespace(unquoted.charAt(j))) {
                                if (j > start) {
                                    String cls = unquoted.substring(start, j).trim();
                                    if (!cls.isEmpty() && isValidCssClassName(cls)) {
                                        htmlClasses.add(cls);
                                    }
                                }
                                start = j + 1;
                            }
                        }
                    }
                }
            }
        }

        if (content.contains("<style")) {
            extractEmbeddedStyleSymbolsFromText(content, styleClasses, styleIds, cssVars);
        }
        htmlClasses.addAll(styleClasses);
        htmlIds.addAll(styleIds);

        boolean usedEmbeddedCst = false;
        if (NativeTreeSitterBridge.isAvailable() && file != null) {
            try (CstLease lease = SyntaxTreeManager.getInstance().acquireLatest(file.getAbsolutePath())) {
                if (lease != null && !lease.isClosed() && lease.snapshot().getText().length() == content.length()) {
                    for (EmbeddedSubTree emb : lease.embeddedTrees()) {
                        if (emb != null && emb.getNativeTreePtr() != 0L
                                && ("javascript".equalsIgnoreCase(emb.getLanguageId())
                                || "js".equalsIgnoreCase(emb.getLanguageId()))) {
                            JsSyntaxTree subTree = new JsSyntaxTree(256);
                            NativeTreeSitterBridge.nativeFlattenToSyntaxTree(emb.getNativeTreePtr(), subTree);
                            subTree.buildNodesByOffset();
                            if (subTree.nodeCount > 1) {
                                extractSymbolsFromJsTree(subTree, scriptSymbols, "<script>");
                            }
                            usedEmbeddedCst = true;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (!usedEmbeddedCst) {
            if (result != null && result.embeddedResults != null) {
                for (ParseResult.EmbeddedResult emb : result.embeddedResults) {
                    if (emb.result != null && emb.result.tree != null) {
                        extractSymbolsFromJsTree(emb.result.tree, scriptSymbols, "<script>");
                    }
                }
            }
        }
        if (scriptSymbols.isEmpty() && content.contains("<script")) {
            extractEmbeddedScriptSymbolsFromText(content, scriptSymbols, "<script>");
        }

        String effectiveRel = (projectRoot != null && !projectRoot.isEmpty())
                ? SegmentedSymbolStore.getRelativePath(new File(projectRoot), file)
                : file.getName();
        for (CompletionItem ci : scriptSymbols.values()) {
            String name = ci.getEffectiveInsertText();
            if (name != null && isValidJsIdentifier(name)) {
                scriptGlobals.add(new IndexSymbolEntry(
                        SymbolKey.jsGlobal(effectiveRel, name), name,
                        IndexSymbolEntry.KIND_JS_GLOBAL, IndexSymbolEntry.FLAG_NONE, 0, 1, "<script>"));
            }
        }

        return new HtmlLiveExtractionResult(styleClasses, styleIds, htmlClasses, htmlIds, cssVars, scriptSymbols, scriptGlobals);
    }

    /**
     * Flushes a single file's on-disk binary segment on the I/O executor.
     * Invoked strictly on explicit file save ({@code didSave}) or editor tab switch.
     */
    public void onFileSaved(@Nullable String uriOrPath) {
        if (uriOrPath == null || uriOrPath.isEmpty()) return;
        String clean = uriOrPath.startsWith("file://") ? uriOrPath.substring(7) : uriOrPath;
        flushFileSegmentToDisk(new File(clean));
    }

    /**
     * Persists a single file's symbols into {@link SegmentedSymbolStore} on the background I/O thread.
     * Never called per keystroke; called only on file save or tab switch.
     */
    public void flushFileSegmentToDisk(@Nullable File file) {
        if (file == null || !file.exists() || !file.isFile() || !isSupportedFile(file)) return;
        updateFileSilently(file);
    }

    public TextSnapshot getDocument(String uri) {
        if (uri == null) return null;
        TextSnapshot doc = documents.get(uri);
        if (doc == null) {
            doc = documents.get(canonicalize(uri));
        }
        String cleanUri = uri.startsWith("file://") ? uri.substring(7) : uri;
        if (doc == null && !cleanUri.equals(uri)) {
            doc = documents.get(cleanUri);
            if (doc == null) {
                doc = documents.get(canonicalize(cleanUri));
            }
        }
        if (doc == null) {
            File f = new File(cleanUri);
            if (f.exists() && f.isFile() && isSupportedFile(f)) {
                try {
                    String text = readFile(f);
                    String lang = getLanguageId(f.getName());
                    doc = new TextSnapshot(f.getAbsolutePath(), 0, lang, text);

                } catch (Exception ignored) {
                }
            }
        }
        return doc;
    }

    /**
     * Evicts document text from the in-memory cache when closed in the editor.
     * Extracted symbols remain in memory and the segmented store for cross-file intelligence.
     *
     * @param uri file path or URI of the document to close
     */
    public void closeDocument(String uri) {
        if (uri == null) return;
        documents.remove(uri);
        String canon = canonicalize(uri);
        if (canon != null) {
            documents.remove(canon);
        }
        String taskKey = (canon != null && !canon.isEmpty()) ? canon : uri;
        liveBufferDebouncer.cancel(taskKey);
        markDocumentHashesStale(uri, canon);
    }

    ConcurrentHashMap<String, TextSnapshot> getDocumentsMap() {
        return documents;
    }

    public Collection<TextSnapshot> getDocuments() {
        return Collections.unmodifiableCollection(documents.values());
    }

    public boolean hasDocument(File file) {
        if (file == null) return false;
        if (documents.containsKey(file.getAbsolutePath())) return true;
        try {
            return documents.containsKey(file.getCanonicalPath());
        } catch (Exception e) {
            return false;
        }
    }

    public void removeDocument(String uri) {
        if (uri == null) return;
        documents.remove(uri);
        String canon = canonicalize(uri);
        if (canon != null) {
            documents.remove(canon);
        }
        invalidateFile(uri);
    }

    public void revertToDisk(File file) {
        if (file == null) return;
        String uri = file.getAbsolutePath();
        documents.remove(uri);
        String canon = canonicalize(uri);
        if (canon != null) {
            documents.remove(canon);
        }
        markDocumentHashesStale(uri, canon);
        IdeScheduler.getInstance().runOnIo(() -> {
            indexFile(file);
            updateFileSilently(file);
        });
    }

    public void reindexFile(File file) {
        if (file == null) return;
        String uri = file.getAbsolutePath();
        TextSnapshot existing = documents.get(uri);
        if (existing != null) {
            IdeScheduler.getInstance().runOnCompute(() -> {
                List<SymbolEntry> symbols = SymbolExtractor.extractSymbols(existing);
                updateFileSymbols(uri, symbols);
            });
        } else {
            IdeScheduler.getInstance().runOnIo(() -> indexFile(file));
        }
    }

    public void reindexFile(File file, String content) {
        if (file == null || content == null) return;
        updateDocument(new TextSnapshot(file.getAbsolutePath(), 1, getLanguageId(file.getName()), content));
        updateFileSilently(file);
    }

    public void updateFileSymbols(String uri, List<SymbolEntry> symbols) {
        if (uri == null || symbols == null) return;
        boolean acquiredWriteLock = false;
        if (indexLock.getReadHoldCount() == 0 && !indexLock.isWriteLockedByCurrentThread()) {
            indexLock.writeLock().lock();
            acquiredWriteLock = true;
        }
        try {
            fileSymbols.put(uri, symbols);
            String canon = canonicalize(uri);
            if (canon != null && !canon.equals(uri)) {
                fileSymbols.put(canon, symbols);
            }
            invertedIndex.indexFile(uri, symbols);
            if (canon != null && !canon.equals(uri)) {
                invertedIndex.indexFile(canon, symbols);
            }
            File f = new File(uri);
            if (f.exists()) {
                int segId = 0;
                if (segmentedStore != null && projectRoot != null) {
                    String rel = SegmentedSymbolStore.getRelativePath(new File(projectRoot), f);
                    IndexCatalog.FileFingerprint fp = segmentedStore.getCatalog().getFingerprint(rel);
                    if (fp != null) {
                        segId = fp.segmentId;
                    }
                }
                persistentRecords.put(uri, new FileSymbolRecord(f.lastModified(), f.length(), symbols, segId));
            }
        } finally {
            if (acquiredWriteLock) {
                indexLock.writeLock().unlock();
            }
        }
    }

    public void invalidateSymbols(String uri) {
        if (uri == null) return;
        if (indexLock.getReadHoldCount() > 0) {
            return; // Regression guard: never acquire writeLock while current thread holds readLock
        }
        indexLock.writeLock().lock();
        try {
            documents.remove(uri);
            fileSymbols.remove(uri);
            persistentRecords.remove(uri);
            fileJsGlobals.remove(uri);
            docExtractedHashes.remove(uri);
            String canon = canonicalize(uri);
            if (canon != null) {
                documents.remove(canon);
                fileSymbols.remove(canon);
                persistentRecords.remove(canon);
                fileJsGlobals.remove(canon);
                docExtractedHashes.remove(canon);
            }
            String clean = uri.startsWith("file://") ? uri.substring(7) : uri;
            String fileCanon = !clean.isEmpty() ? canonicalizeFilePath(new File(clean)) : null;
            if (fileCanon != null) {
                fileJsGlobals.remove(fileCanon);
                docExtractedHashes.remove(fileCanon);
            }
        } finally {
            indexLock.writeLock().unlock();
        }
    }

    public void invalidateFile(String absolutePath) {
        if (absolutePath == null) return;
        if (indexLock.getReadHoldCount() > 0) {
            return; // Regression guard: never acquire writeLock while current thread holds readLock
        }
        indexLock.writeLock().lock();
        try {
            String canonical = canonicalizeFilePath(new File(absolutePath));
            if (canonical != null) {
                jsFileExports.remove(canonical);
                fileClassMembers.remove(canonical);
                fileCssClasses.remove(canonical);
                fileCssIds.remove(canonical);
                fileHtmlClasses.remove(canonical);
                fileHtmlIds.remove(canonical);
                fileCssVariables.remove(canonical);
                fileJsSymbols.remove(canonical);
                fileJsGlobals.remove(canonical);
                docExtractedHashes.remove(canonical);
            }
            jsFileExports.remove(absolutePath);
            fileClassMembers.remove(absolutePath);
            fileCssClasses.remove(absolutePath);
            fileCssIds.remove(absolutePath);
            fileHtmlClasses.remove(absolutePath);
            fileHtmlIds.remove(absolutePath);
            fileCssVariables.remove(absolutePath);
            fileJsSymbols.remove(absolutePath);
            fileJsGlobals.remove(absolutePath);
            fileLiveIndexEntries.remove(absolutePath);
            docExtractedHashes.remove(absolutePath);
            rebuildInMemorySelectorLists();
            if (segmentedStore != null && projectRoot != null) {
                String rel = SegmentedSymbolStore.getRelativePath(new File(projectRoot), new File(absolutePath));
                segmentedStore.invalidateFile(rel);
            }
        } finally {
            indexLock.writeLock().unlock();
        }
    }

    public void removeFileFromIndex(@Nullable String pathOrUri) {
        if (pathOrUri == null || pathOrUri.isEmpty()) return;
        String clean = pathOrUri;
        if (clean.startsWith("file://")) {
            clean = clean.substring(7);
        }
        removeFileFromIndex(new File(clean));
    }

    public void onFileDeleted(@Nullable File file) {
        removeFileFromIndex(file);
    }

    public void removeFileFromIndex(@Nullable File file) {
        if (file == null) return;
        if (file.isDirectory()) {
            onDirectoryDeleted(file);
            return;
        }

        if (indexLock.getReadHoldCount() > 0) {
            return; // Regression guard: never acquire writeLock while current thread holds readLock
        }
        indexLock.writeLock().lock();
        try {

        String absPath = file.getAbsolutePath();
        String canonPath;
        try {
            canonPath = file.getCanonicalPath();
        } catch (Exception ignored) {
            canonPath = absPath;
        }
        String uri = file.toURI().toString();
        String cleanUri = "file://" + absPath;
        String canonUri = canonicalize(absPath);

        // Check if this path acted as a directory for indexed children
        if (hasChildEntries(absPath, canonPath)) {
            onDirectoryDeleted(file);
            return;
        }

        // 1. Inverted index
        invertedIndex.removeFile(uri);
        invertedIndex.removeFile(cleanUri);
        invertedIndex.removeFile(absPath);
        if (canonPath != null) {
            invertedIndex.removeFile(canonPath);
        }
        if (canonUri != null) {
            invertedIndex.removeFile(canonUri);
        }

        // 2. Documents
        documents.remove(uri);
        documents.remove(cleanUri);
        documents.remove(absPath);
        if (canonPath != null) documents.remove(canonPath);
        if (canonUri != null) documents.remove(canonUri);

        // 3. File symbols & persistent records
        fileSymbols.remove(uri);
        fileSymbols.remove(cleanUri);
        fileSymbols.remove(absPath);
        if (canonPath != null) fileSymbols.remove(canonPath);
        if (canonUri != null) fileSymbols.remove(canonUri);

        persistentRecords.remove(uri);
        persistentRecords.remove(cleanUri);
        persistentRecords.remove(absPath);
        if (canonPath != null) persistentRecords.remove(canonPath);
        if (canonUri != null) persistentRecords.remove(canonUri);

        // 4. AST parse results & export tables
        if (canonUri != null) {
            parseResults.remove(canonUri);
            exportTables.remove(canonUri);
        }
        if (canonPath != null) {
            parseResults.remove(canonPath);
            exportTables.remove(canonPath);
        }
        parseResults.remove(absPath);
        exportTables.remove(absPath);

        // 5. Language selector & symbol caches
        if (canonPath != null) {
            jsFileExports.remove(canonPath);
            fileClassMembers.remove(canonPath);
            fileCssClasses.remove(canonPath);
            fileCssIds.remove(canonPath);
            fileHtmlClasses.remove(canonPath);
            fileHtmlIds.remove(canonPath);
            fileCssVariables.remove(canonPath);
            fileJsSymbols.remove(canonPath);
            fileJsGlobals.remove(canonPath);
            fileLiveIndexEntries.remove(canonPath);
            docExtractedHashes.remove(canonPath);
        }
        jsFileExports.remove(absPath);
        fileClassMembers.remove(absPath);
        fileCssClasses.remove(absPath);
        fileCssIds.remove(absPath);
        fileHtmlClasses.remove(absPath);
        fileHtmlIds.remove(absPath);
        fileCssVariables.remove(absPath);
        fileJsSymbols.remove(absPath);
        fileJsGlobals.remove(absPath);
        fileLiveIndexEntries.remove(absPath);
        docExtractedHashes.remove(absPath);

        // 6. Scoped symbols
        for (Map<String, List<CompletionItem>> map : scopedSymbols.values()) {
            if (map != null) {
                map.remove(absPath);
                if (canonPath != null) map.remove(canonPath);
                map.remove(uri);
                if (canonUri != null) map.remove(canonUri);
            }
        }

        // 7. Update classMembers
        classMembers.clear();
        for (Map<String, List<CompletionItem>> fc : fileClassMembers.values()) {
            if (fc != null) {
                classMembers.putAll(fc);
            }
        }

        // 8. Rebuild selector lists
        rebuildInMemorySelectorLists();

        // 9. Segmented store
        if (segmentedStore != null && projectRoot != null) {
            String rel = SegmentedSymbolStore.getRelativePath(new File(projectRoot), file);
            if (rel != null && !rel.isEmpty()) {
                segmentedStore.invalidateFile(rel);
            }
        }

        // 10. Language service facade & diagnostics eviction
        try {
            LanguageServiceFacade.getInstance().didClose(absPath);
        } catch (Throwable ignored) {
        }

        // 11. Virtual file system
        File parent = file.getParentFile();
        if (parent != null) {
            DefaultVirtualFileSystem.getInstance().invalidateDirectory(parent);
        }
        } finally {
            indexLock.writeLock().unlock();
        }
    }

    /**
     * Migrates symbol index, parsed documents, and member caches when a file or directory
     * is renamed in the workspace, ensuring open buffer mappings and completion symbols
     * remain valid under their new paths.
     *
     * @param oldPathOrUri previous canonical path or URI
     * @param newPathOrUri new canonical path or URI
     */
    public void onPathRenamed(@Nullable String oldPathOrUri, @Nullable String newPathOrUri) {
        if (oldPathOrUri == null || newPathOrUri == null || oldPathOrUri.isEmpty() || newPathOrUri.isEmpty()) {
            return;
        }

        String oldCanon = canonicalize(oldPathOrUri);
        String newCanon = canonicalize(newPathOrUri);
        if (oldCanon == null || newCanon == null || oldCanon.equals(newCanon)) {
            return;
        }

        if (indexLock.getReadHoldCount() > 0) {
            return; // Regression guard: never acquire writeLock while current thread holds readLock
        }
        indexLock.writeLock().lock();
        try {
            File oldFile = new File(oldCanon);
            File newFile = new File(newCanon);
            String oldAbs = oldFile.getAbsolutePath();
            String newAbs = newFile.getAbsolutePath();

            // Cancel any pending live debounce tasks for old path or children
            liveBufferDebouncer.cancelMatching(key -> remapKey(key, oldAbs, newAbs, oldCanon, newCanon) != null);

            // 1. Remap documents (using snapshot from DocumentStore if available)
            List<String> matchedDocKeys = new ArrayList<>();
            for (String key : documents.keySet()) {
                if (remapKey(key, oldAbs, newAbs, oldCanon, newCanon) != null) {
                    matchedDocKeys.add(key);
                }
            }
            Map<String, TextSnapshot> migratedDocs = new LinkedHashMap<>();
            for (String oldKey : matchedDocKeys) {
                TextSnapshot oldDoc = documents.remove(oldKey);
                if (oldDoc != null) {
                    String newKey = remapKey(oldKey, oldAbs, newAbs, oldCanon, newCanon);
                    if (newKey != null) {
                        TextSnapshot snapshot = DocumentStore.getInstance().getSnapshot(newKey);
                        TextSnapshot newDoc = snapshot != null
                                ? snapshot
                                : new TextSnapshot(newKey, oldDoc.getVersion(), oldDoc.getLanguageId(),
                                        oldDoc.getText(), oldDoc.getOffsetIndexCache());
                        migratedDocs.put(newKey, newDoc);
                    }
                }
            }
            for (Map.Entry<String, TextSnapshot> entry : migratedDocs.entrySet()) {
                documents.put(entry.getKey(), entry.getValue());
            }

            // 2. Remap fileSymbols and invertedIndex
            List<String> matchedSymbolKeys = new ArrayList<>();
            for (String key : fileSymbols.keySet()) {
                if (remapKey(key, oldAbs, newAbs, oldCanon, newCanon) != null) {
                    matchedSymbolKeys.add(key);
                }
            }
            Map<String, List<SymbolEntry>> migratedSymbols = new LinkedHashMap<>();
            for (String oldKey : matchedSymbolKeys) {
                List<SymbolEntry> symbols = fileSymbols.remove(oldKey);
                invertedIndex.removeFile(oldKey);
                if (symbols != null) {
                    String newKey = remapKey(oldKey, oldAbs, newAbs, oldCanon, newCanon);
                    if (newKey != null) {
                        List<SymbolEntry> remapped = new ArrayList<>(symbols.size());
                        for (SymbolEntry se : symbols) {
                            remapped.add(new SymbolEntry(se.name, newKey, se.range, se.kind, se.detail));
                        }
                        migratedSymbols.put(newKey, remapped);
                    }
                }
            }
            for (Map.Entry<String, List<SymbolEntry>> entry : migratedSymbols.entrySet()) {
                fileSymbols.put(entry.getKey(), entry.getValue());
                invertedIndex.indexFile(entry.getKey(), entry.getValue());
            }

            // If a directory was renamed, purge any residual directory paths from inverted index
            invertedIndex.removeDirectory(oldAbs);
            if (!oldCanon.equals(oldAbs)) {
                invertedIndex.removeDirectory(oldCanon);
            }

            // 3. Remap remaining index maps
            remapEntries(persistentRecords, oldAbs, newAbs, oldCanon, newCanon);
            remapEntries(parseResults, oldAbs, newAbs, oldCanon, newCanon);
            remapEntries(exportTables, oldAbs, newAbs, oldCanon, newCanon);
            remapEntries(fileClassMembers, oldAbs, newAbs, oldCanon, newCanon);
            remapEntries(fileCssClasses, oldAbs, newAbs, oldCanon, newCanon);
            remapEntries(fileCssIds, oldAbs, newAbs, oldCanon, newCanon);
            remapEntries(fileHtmlClasses, oldAbs, newAbs, oldCanon, newCanon);
            remapEntries(fileHtmlIds, oldAbs, newAbs, oldCanon, newCanon);
            remapEntries(fileCssVariables, oldAbs, newAbs, oldCanon, newCanon);
            remapEntries(fileJsSymbols, oldAbs, newAbs, oldCanon, newCanon);
            remapEntries(docExtractedHashes, oldAbs, newAbs, oldCanon, newCanon);

            // Remap fileJsGlobals with updated symbol key references
            List<String> matchedGlobalKeys = new ArrayList<>();
            for (String key : fileJsGlobals.keySet()) {
                if (remapKey(key, oldAbs, newAbs, oldCanon, newCanon) != null) {
                    matchedGlobalKeys.add(key);
                }
            }
            Map<String, List<IndexSymbolEntry>> migratedGlobals = new LinkedHashMap<>();
            for (String oldKey : matchedGlobalKeys) {
                List<IndexSymbolEntry> globals = fileJsGlobals.remove(oldKey);
                if (globals != null) {
                    String newKey = remapKey(oldKey, oldAbs, newAbs, oldCanon, newCanon);
                    if (newKey != null) {
                        File oldF = new File(oldKey.startsWith("file://") ? oldKey.substring(7) : oldKey);
                        File newF = new File(newKey.startsWith("file://") ? newKey.substring(7) : newKey);
                        String oldRel = (projectRoot != null && !projectRoot.isEmpty())
                                ? SegmentedSymbolStore.getRelativePath(new File(projectRoot), oldF).replace('\\', '/')
                                : oldF.getName();
                        String newRel = (projectRoot != null && !projectRoot.isEmpty())
                                ? SegmentedSymbolStore.getRelativePath(new File(projectRoot), newF).replace('\\', '/')
                                : newF.getName();

                        List<IndexSymbolEntry> remapped = new ArrayList<>(globals.size());
                        for (IndexSymbolEntry entry : globals) {
                            String rewrittenKey = rewriteIndexSymbolKey(entry.getKey(), oldRel, newRel);
                            remapped.add(new IndexSymbolEntry(
                                    rewrittenKey, entry.getName(), entry.getKind(), entry.getFlags(),
                                    entry.getFileId(), entry.getLine(), entry.getDetail(), entry.getDocSummary()
                            ));
                        }
                        migratedGlobals.put(newKey, Collections.unmodifiableList(remapped));
                    }
                }
            }
            for (Map.Entry<String, List<IndexSymbolEntry>> entry : migratedGlobals.entrySet()) {
                fileJsGlobals.put(entry.getKey(), entry.getValue());
            }

            // Remap fileLiveIndexEntries with updated symbol key references
            List<String> matchedLiveIndexKeys = new ArrayList<>();
            for (String key : fileLiveIndexEntries.keySet()) {
                if (remapKey(key, oldAbs, newAbs, oldCanon, newCanon) != null) {
                    matchedLiveIndexKeys.add(key);
                }
            }
            Map<String, List<IndexSymbolEntry>> migratedLiveEntries = new LinkedHashMap<>();
            for (String oldKey : matchedLiveIndexKeys) {
                List<IndexSymbolEntry> entries = fileLiveIndexEntries.remove(oldKey);
                if (entries != null) {
                    String newKey = remapKey(oldKey, oldAbs, newAbs, oldCanon, newCanon);
                    if (newKey != null) {
                        File oldF = new File(oldKey.startsWith("file://") ? oldKey.substring(7) : oldKey);
                        File newF = new File(newKey.startsWith("file://") ? newKey.substring(7) : newKey);
                        String oldRel = (projectRoot != null && !projectRoot.isEmpty())
                                ? SegmentedSymbolStore.getRelativePath(new File(projectRoot), oldF).replace('\\', '/')
                                : oldF.getName();
                        String newRel = (projectRoot != null && !projectRoot.isEmpty())
                                ? SegmentedSymbolStore.getRelativePath(new File(projectRoot), newF).replace('\\', '/')
                                : newF.getName();

                        List<IndexSymbolEntry> remapped = new ArrayList<>(entries.size());
                        for (IndexSymbolEntry entry : entries) {
                            String rewrittenKey = rewriteIndexSymbolKey(entry.getKey(), oldRel, newRel);
                            remapped.add(new IndexSymbolEntry(
                                    rewrittenKey, entry.getName(), entry.getKind(), entry.getFlags(),
                                    entry.getFileId(), entry.getLine(), entry.getDetail(), entry.getDocSummary()
                            ));
                        }
                        migratedLiveEntries.put(newKey, Collections.unmodifiableList(remapped));
                    }
                }
            }
            for (Map.Entry<String, List<IndexSymbolEntry>> entry : migratedLiveEntries.entrySet()) {
                fileLiveIndexEntries.put(entry.getKey(), entry.getValue());
            }

            // Remap jsFileExports with updated auto-import paths
            List<String> matchedExportKeys = new ArrayList<>();
            for (String key : jsFileExports.keySet()) {
                if (remapKey(key, oldAbs, newAbs, oldCanon, newCanon) != null) {
                    matchedExportKeys.add(key);
                }
            }
            Map<String, List<CompletionItem>> migratedExports = new LinkedHashMap<>();
            for (String oldKey : matchedExportKeys) {
                List<CompletionItem> exports = jsFileExports.remove(oldKey);
                if (exports != null) {
                    String newKey = remapKey(oldKey, oldAbs, newAbs, oldCanon, newCanon);
                    if (newKey != null) {
                        File oldF = new File(oldKey.startsWith("file://") ? oldKey.substring(7) : oldKey);
                        File newF = new File(newKey.startsWith("file://") ? newKey.substring(7) : newKey);
                        String oldRel = (projectRoot != null && !projectRoot.isEmpty())
                                ? SegmentedSymbolStore.getRelativePath(new File(projectRoot), oldF).replace('\\', '/')
                                : oldF.getName();
                        String newRel = (projectRoot != null && !projectRoot.isEmpty())
                                ? SegmentedSymbolStore.getRelativePath(new File(projectRoot), newF).replace('\\', '/')
                                : newF.getName();

                        for (CompletionItem item : exports) {
                            if (item.getAutoImportPath() != null) {
                                String autoImport = item.getAutoImportPath().replace('\\', '/');
                                if (autoImport.equals(oldRel)) {
                                    item.setAutoImportPath(newRel);
                                } else if (autoImport.startsWith(oldRel + "/")) {
                                    item.setAutoImportPath(newRel + autoImport.substring(oldRel.length()));
                                }
                            }
                            if (item.getDetail() != null && item.getDetail().contains(oldRel)) {
                                item.setDetail(item.getDetail().replace(oldRel, newRel));
                            }
                        }
                        migratedExports.put(newKey, exports);
                    }
                }
            }
            for (Map.Entry<String, List<CompletionItem>> entry : migratedExports.entrySet()) {
                jsFileExports.put(entry.getKey(), entry.getValue());
            }

            for (Map<String, List<CompletionItem>> map : scopedSymbols.values()) {
                remapEntries(map, oldAbs, newAbs, oldCanon, newCanon);
            }

            // Rebuild derived class members and CSS/HTML selector caches
            classMembers.clear();
            for (Map<String, List<CompletionItem>> fc : fileClassMembers.values()) {
                if (fc != null) {
                    classMembers.putAll(fc);
                }
            }

            rebuildInMemorySelectorLists();

            // Segmented store invalidation and re-indexing if active
            if (segmentedStore != null && projectRoot != null) {
                File prFile = new File(projectRoot);
                String relOld = SegmentedSymbolStore.getRelativePath(prFile, oldFile);
                if (relOld != null && !relOld.isEmpty()) {
                    if (oldFile.isDirectory()) {
                        segmentedStore.invalidateDirectory(relOld);
                    } else {
                        segmentedStore.invalidateFile(relOld);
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
                    Set<String> classNames = new HashSet<>();
                    Set<String> cssIds = new HashSet<>();
                    Set<String> htmlIds = new HashSet<>();
                    segmentedStore.indexDirtyFiles(prFile, filesToIndex, null, (file, relPath, fileId) -> {
                        List<IndexSymbolEntry> entries = new ArrayList<>();
                        indexFile(file);
                        String name = file.getName().toLowerCase(Locale.US);
                        if (name.endsWith(".css") || name.endsWith(".scss")) {
                            indexCssFile(file, classNames, cssIds, entries, fileId);
                        } else if (name.endsWith(".html") || name.endsWith(".htm")) {
                            indexHtmlFile(file, classNames, htmlIds, entries, fileId);
                        } else if (name.endsWith(".js") || name.endsWith(".ts") || name.endsWith(".jsx") || name.endsWith(".tsx") || name.endsWith(".mjs")) {
                            indexJsFile(file, relPath, entries, fileId);
                        }
                        return entries;
                    });
                }
            }
        } finally {
            indexLock.writeLock().unlock();
        }
    }

    private static String computeMappedPath(String key, String oldBase, String newBase) {
        if (key == null || oldBase == null || newBase == null) return null;
        String normKey = key.replace('\\', '/');
        String normOld = oldBase.replace('\\', '/');
        String normNew = newBase.replace('\\', '/');

        if (normOld.endsWith("/")) {
            normOld = normOld.substring(0, normOld.length() - 1);
        }
        if (normNew.endsWith("/")) {
            normNew = normNew.substring(0, normNew.length() - 1);
        }

        if (normKey.equals(normOld)) {
            return normNew;
        }

        String oldDirPrefix = normOld + "/";
        if (normKey.startsWith(oldDirPrefix)) {
            String suffix = normKey.substring(oldDirPrefix.length());
            return normNew + "/" + suffix;
        }

        return null;
    }

    private static String remapKey(String key, String oldAbs, String newAbs, String oldCanon, String newCanon) {
        if (key == null) return null;
        boolean isFileUri = key.startsWith("file://");
        String testKey = isFileUri ? key.substring(7) : key;

        String mapped = null;
        if (oldCanon != null && newCanon != null) {
            mapped = computeMappedPath(testKey, oldCanon, newCanon);
        }
        if (mapped == null && oldAbs != null && newAbs != null) {
            mapped = computeMappedPath(testKey, oldAbs, newAbs);
        }
        if (mapped == null && oldAbs != null && newAbs != null) {
            mapped = computeMappedPath(key, oldAbs, newAbs);
        }

        if (mapped != null) {
            if (isFileUri) {
                return "file://" + mapped;
            }
            if (!mapped.startsWith("content://")) {
                try {
                    return new File(mapped).getAbsolutePath();
                } catch (Exception ignored) {
                }
            }
            return mapped;
        }
        return null;
    }

    private <V> void remapEntries(Map<String, V> map, String oldAbs, String newAbs, String oldCanon, String newCanon) {
        if (map == null || map.isEmpty()) return;
        List<String> matchedKeys = new ArrayList<>();
        for (String key : map.keySet()) {
            if (remapKey(key, oldAbs, newAbs, oldCanon, newCanon) != null) {
                matchedKeys.add(key);
            }
        }
        Map<String, V> migrated = new LinkedHashMap<>();
        for (String oldKey : matchedKeys) {
            V val = map.remove(oldKey);
            if (val != null) {
                String newKey = remapKey(oldKey, oldAbs, newAbs, oldCanon, newCanon);
                if (newKey != null) {
                    migrated.put(newKey, val);
                }
            }
        }
        for (Map.Entry<String, V> entry : migrated.entrySet()) {
            map.put(entry.getKey(), entry.getValue());
        }
    }

    private static String rewriteIndexSymbolKey(String key, String oldRel, String newRel) {
        if (key == null || oldRel == null || newRel == null || key.isEmpty()) return key;
        String cleanOld = oldRel.replace('\\', '/');
        String cleanNew = newRel.replace('\\', '/');

        int hashIdx = key.indexOf('#');
        if (hashIdx >= 0) {
            String pathPart = key.substring(hashIdx + 1);
            if (pathPart.equals(cleanOld)) {
                return key.substring(0, hashIdx + 1) + cleanNew;
            } else if (pathPart.startsWith(cleanOld + "/")) {
                return key.substring(0, hashIdx + 1) + cleanNew + pathPart.substring(cleanOld.length());
            }
        }

        String oldRelWithHash = cleanOld + "#";
        int oldRelIdx = key.indexOf(oldRelWithHash);
        if (oldRelIdx >= 0) {
            return key.substring(0, oldRelIdx) + cleanNew + "#" + key.substring(oldRelIdx + oldRelWithHash.length());
        }

        String oldRelWithSlash = cleanOld + "/";
        int oldSlashIdx = key.indexOf(oldRelWithSlash);
        if (oldSlashIdx >= 0) {
            return key.substring(0, oldSlashIdx) + cleanNew + "/" + key.substring(oldSlashIdx + oldRelWithSlash.length());
        }

        return key;
    }

    private static boolean isSupportedSegmentFile(@NonNull File file) {
        String name = file.getName().toLowerCase(Locale.US);
        return name.endsWith(".js") || name.endsWith(".ts") || name.endsWith(".jsx")
                || name.endsWith(".tsx") || name.endsWith(".mjs") || name.endsWith(".css")
                || name.endsWith(".scss") || name.endsWith(".html") || name.endsWith(".htm");
    }

    private static void collectSupportedFilesForSegment(@NonNull File dir, @NonNull List<File> out) {
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (child.isDirectory()) {
                String name = child.getName();
                if (!name.equals(".git") && !name.equals("node_modules") && !name.equals(".vcode")) {
                    collectSupportedFilesForSegment(child, out);
                }
            } else if (isSupportedSegmentFile(child)) {
                out.add(child);
            }
        }
    }

    public void onDirectoryDeleted(@Nullable File dir) {
        if (dir == null) return;
        if (indexLock.getReadHoldCount() > 0) {
            return; // Regression guard: never acquire writeLock while current thread holds readLock
        }
        indexLock.writeLock().lock();
        try {
            String dirPath = dir.getAbsolutePath();
        String dirCanon = null;
        try {
            dirCanon = dir.getCanonicalPath();
        } catch (Exception ignored) {
            dirCanon = dirPath;
        }
        String dirUri = dir.toURI().toString();
        String dirUriPrefix = dirUri.endsWith("/") ? dirUri : dirUri + "/";

        invertedIndex.removeDirectory(dirPath);
        if (dirCanon != null && !dirCanon.equals(dirPath)) {
            invertedIndex.removeDirectory(dirCanon);
        }

        purgeMapDirectoryEntries(documents, dirPath, dirCanon, dirUriPrefix);
        purgeMapDirectoryEntries(fileSymbols, dirPath, dirCanon, dirUriPrefix);
        purgeMapDirectoryEntries(persistentRecords, dirPath, dirCanon, dirUriPrefix);
        purgeMapDirectoryEntries(parseResults, dirPath, dirCanon, dirUriPrefix);
        purgeMapDirectoryEntries(exportTables, dirPath, dirCanon, dirUriPrefix);
        purgeMapDirectoryEntries(fileClassMembers, dirPath, dirCanon, dirUriPrefix);
        purgeMapDirectoryEntries(fileCssClasses, dirPath, dirCanon, dirUriPrefix);
        purgeMapDirectoryEntries(fileCssIds, dirPath, dirCanon, dirUriPrefix);
        purgeMapDirectoryEntries(fileHtmlClasses, dirPath, dirCanon, dirUriPrefix);
        purgeMapDirectoryEntries(fileHtmlIds, dirPath, dirCanon, dirUriPrefix);
        purgeMapDirectoryEntries(fileCssVariables, dirPath, dirCanon, dirUriPrefix);
        purgeMapDirectoryEntries(fileJsSymbols, dirPath, dirCanon, dirUriPrefix);
        purgeMapDirectoryEntries(fileJsGlobals, dirPath, dirCanon, dirUriPrefix);
        purgeMapDirectoryEntries(fileLiveIndexEntries, dirPath, dirCanon, dirUriPrefix);
        purgeMapDirectoryEntries(docExtractedHashes, dirPath, dirCanon, dirUriPrefix);
        purgeMapDirectoryEntries(jsFileExports, dirPath, dirCanon, dirUriPrefix);

        for (Map<String, List<CompletionItem>> map : scopedSymbols.values()) {
            purgeMapDirectoryEntries(map, dirPath, dirCanon, dirUriPrefix);
        }

        classMembers.clear();
        for (Map<String, List<CompletionItem>> fc : fileClassMembers.values()) {
            if (fc != null) {
                classMembers.putAll(fc);
            }
        }

        rebuildInMemorySelectorLists();

        if (segmentedStore != null && projectRoot != null) {
            String relDir = SegmentedSymbolStore.getRelativePath(new File(projectRoot), dir);
            if (relDir != null && !relDir.isEmpty()) {
                segmentedStore.invalidateDirectory(relDir);
            }
        }

        DefaultVirtualFileSystem.getInstance().invalidateDirectory(dir);
        File parent = dir.getParentFile();
        if (parent != null) {
            DefaultVirtualFileSystem.getInstance().invalidateDirectory(parent);
        }
        } finally {
            indexLock.writeLock().unlock();
        }
    }

    private boolean hasChildEntries(String absPath, String canonPath) {
        String p1 = absPath.replace('\\', '/') + "/";
        String p2 = canonPath != null ? canonPath.replace('\\', '/') + "/" : p1;
        for (String key : fileSymbols.keySet()) {
            String norm = key.replace('\\', '/');
            if (norm.startsWith(p1) || norm.startsWith(p2)) return true;
        }
        for (String key : documents.keySet()) {
            String norm = key.replace('\\', '/');
            if (norm.startsWith(p1) || norm.startsWith(p2)) return true;
        }
        return false;
    }

    private <V> void purgeMapDirectoryEntries(Map<String, V> map, String dirPath, String dirCanon, String dirUriPrefix) {
        if (map == null || map.isEmpty()) return;
        List<String> keysToRemove = new ArrayList<>();
        for (String key : map.keySet()) {
            if (pathBelongsToDirectory(key, dirPath, dirCanon, dirUriPrefix)) {
                keysToRemove.add(key);
            }
        }
        for (String k : keysToRemove) {
            map.remove(k);
        }
    }

    private static boolean pathBelongsToDirectory(String key, String dirPath, String dirCanon, String dirUriPrefix) {
        if (key == null) return false;
        if (dirUriPrefix != null && key.startsWith(dirUriPrefix)) return true;

        String norm = key.replace('\\', '/');
        String normDir = dirPath.replace('\\', '/');
        if (!normDir.endsWith("/")) normDir += "/";
        if (norm.startsWith(normDir) || norm.equals(normDir.substring(0, normDir.length() - 1))) {
            return true;
        }

        if (dirCanon != null) {
            String normCanon = dirCanon.replace('\\', '/');
            if (!normCanon.endsWith("/")) normCanon += "/";
            if (norm.startsWith(normCanon) || norm.equals(normCanon.substring(0, normCanon.length() - 1))) {
                return true;
            }
        }
        return false;
    }

    public void updateFileSilently(File file) {
        if (file == null) return;
        String name = file.getName().toLowerCase(Locale.US);
        boolean isCss = name.endsWith(".css") || name.endsWith(".scss");
        boolean isHtml = name.endsWith(".html") || name.endsWith(".htm");
        boolean isJs = name.endsWith(".js") || name.endsWith(".ts") || name.endsWith(".jsx")
                || name.endsWith(".tsx") || name.endsWith(".mjs");
        if (!isCss && !isHtml && !isJs) return;

        IdeScheduler.getInstance().runOnIo(() -> {
            try {
                indexFile(file);
                if (isCss || isHtml) {
                    Set<String> classNames = new HashSet<>();
                    Set<String> ids = new HashSet<>();
                    if (isCss) {
                        indexCssFile(file, classNames, ids);
                    } else {
                        indexHtmlFile(file, classNames, ids);
                    }
                    rebuildInMemorySelectorLists();
                }
                if (segmentedStore != null && projectRoot != null) {
                    File rootDir = new File(projectRoot);
                    segmentedStore.indexSingleFileSilently(rootDir, file, (f, relPath, fileId) -> {
                        List<IndexSymbolEntry> entries = new ArrayList<>();
                        Set<String> dummyCls = new HashSet<>();
                        Set<String> dummyIds = new HashSet<>();
                        if (isCss) {
                            indexCssFile(f, dummyCls, dummyIds, entries, fileId);
                        } else if (isHtml) {
                            indexHtmlFile(f, dummyCls, dummyIds, entries, fileId);
                        } else if (isJs) {
                            indexJsFile(f, relPath, entries, fileId);
                        }
                        return entries;
                    });
                } else if (isJs) {
                    indexJsFile(file);
                }
            } catch (Exception ignored) {
            }
        });
    }

    public void updateFileFromIndex(File file) {
        updateFileSilently(file);
    }

    public void indexFileSyncForTest(File file) {
        if (file == null) return;
        indexFile(file);
        String name = file.getName().toLowerCase(Locale.US);
        boolean isCss = name.endsWith(".css") || name.endsWith(".scss");
        boolean isHtml = name.endsWith(".html") || name.endsWith(".htm");
        boolean isJs = name.endsWith(".js") || name.endsWith(".ts") || name.endsWith(".jsx")
                || name.endsWith(".tsx") || name.endsWith(".mjs");
        if (!isCss && !isHtml && !isJs) return;

        if (isJs) {
            indexJsFile(file);
        }
        if (isCss || isHtml) {
            Set<String> classNames = new HashSet<>();
            Set<String> ids = new HashSet<>();
            if (isCss) {
                indexCssFile(file, classNames, ids);
            } else {
                indexHtmlFile(file, classNames, ids);
            }
            rebuildInMemorySelectorLists();
        }
    }

    public void setFileSelectorsForTest(String absolutePath, Set<String> cssClasses, Set<String> cssIds, Set<String> htmlClasses, Set<String> htmlIds, Map<String, String> cssVars) {
        if (absolutePath == null) return;
        if (cssClasses != null) fileCssClasses.put(absolutePath, new HashSet<>(cssClasses));
        if (cssIds != null) fileCssIds.put(absolutePath, new HashSet<>(cssIds));
        if (htmlClasses != null) fileHtmlClasses.put(absolutePath, new HashSet<>(htmlClasses));
        if (htmlIds != null) fileHtmlIds.put(absolutePath, new HashSet<>(htmlIds));
        if (cssVars != null) fileCssVariables.put(absolutePath, new HashMap<>(cssVars));
        rebuildInMemorySelectorLists();
    }

    // -------------------------------------------------------------------------
    // AST Cache & JS/TS Parsing
    // -------------------------------------------------------------------------

    public void updateParseResult(String uri, ParseResult result) {
        if (uri == null) return;
        String key = canonicalize(uri);
        if (result == null) {
            parseResults.remove(key);
            exportTables.remove(key);
        } else {
            parseResults.put(key, result);
            exportTables.put(key, JsExportTable.build(result.tree, key));
        }
    }

    public ParseResult getParseResult(String uri) {
        if (uri == null) return null;
        return parseResults.get(canonicalize(uri));
    }

    public ParseResult getOrParseJsFile(String uri) {
        if (uri == null) return null;
        String path = uri.startsWith("file://") ? uri.substring(7) : uri;
        return getOrParseJsFile(new File(path));
    }

    public ParseResult getOrParseJsFile(File file) {
        if (file == null) return null;
        String path = file.getPath();
        if (path.startsWith("file://")) {
            file = new File(path.substring(7));
        }
        if (file.exists() && file.length() > 500 * 1024) return null;
        String uri = file.getAbsolutePath();
        ParseResult cached = getParseResult(uri);
        TextSnapshot doc = documents.get(uri);
        if (doc == null) {
            doc = documents.get(canonicalize(uri));
        }
        String currentContent = (doc != null) ? doc.getText() : null;

        if (cached != null && cached.tree != null) {
            if (currentContent != null) {
                if (currentContent.equals(cached.source)) {
                    return cached;
                }
            } else if (cached.file != null && file.lastModified() <= cached.fileLastModified) {
                return cached;
            }
        }

        try {
            String content = (currentContent != null) ? currentContent : FileUtils.readFile(file);
            if (content != null) {
                JsSyntaxTree tree = null;
                ScopeTree scopeTree = null;
                String lowerName = file.getName().toLowerCase(Locale.ROOT);
                String langId = (lowerName.endsWith(".ts") || lowerName.endsWith(".tsx")) ? "typescript" : "javascript";
                if (NativeTreeSitterBridge.isAvailable()) {
                    TextSnapshot parseSnap = new TextSnapshot(uri, Math.max(1, doc != null ? doc.getVersion() : 1), langId, content);
                    try (CstLease lease = SyntaxTreeManager.getInstance().acquireOrParse(uri, parseSnap, null)) {
                        if (lease != null && !lease.isClosed()) {
                            tree = lease.getJsSyntaxTree();
                            scopeTree = lease.getScopeTree();
                        }
                    } catch (Throwable ignored) {
                    }
                }
                TokenStream tokens = JsLexer.tokenize(content);
                if (tree == null) {
                    tree = JsParser.parseFull(content, tokens);
                    if (tree != null) {
                        tree.buildNodesByOffset();
                    }
                    scopeTree = ScopeTree.build(tree);
                } else if (scopeTree == null) {
                    scopeTree = ScopeTree.build(tree);
                }
                ParseResult pr = new ParseResult(file, content, tokens, tree, scopeTree, ParseResult.MODE_FULL);
                updateParseResult(uri, pr);
                List<SymbolEntry> syms = SymbolExtractor.extractJsSymbolsFromTree(uri, content, tree);
                updateFileSymbols(uri, syms);
                return pr;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    public JsExportTable getExportTable(String uri) {
        if (uri == null) return null;
        return exportTables.get(canonicalize(uri));
    }

    public List<ExportRef> getExportsByPrefix(String prefix) {
        if (prefix == null) prefix = "";
        List<ExportRef> out = new ArrayList<>();
        for (JsExportTable table : exportTables.values()) {
            for (int i = 0; i < table.count; i++) {
                String name = table.exportName[i];
                if (name == null) continue;
                if (name.startsWith(prefix)) {
                    out.add(new ExportRef(name, table.exportSourceUri[i]));
                    if (out.size() >= 50) return out;
                }
            }
        }
        return out;
    }

    // -------------------------------------------------------------------------
    // Query APIs: Definitions, References, Symbols & Usages
    // -------------------------------------------------------------------------

    public List<SymbolEntry> searchSymbols(String query, int maxResults) {
        if (query == null || query.isEmpty()) return Collections.emptyList();
        String lower = query.toLowerCase(Locale.US);
        List<SymbolEntry> results = new ArrayList<>();
        int limit = maxResults > 0 ? maxResults : 50;

        for (List<SymbolEntry> symbols : fileSymbols.values()) {
            for (SymbolEntry s : symbols) {
                if (s.name != null && s.name.toLowerCase(Locale.US).contains(lower)) {
                    results.add(s);
                    if (results.size() >= limit) return results;
                }
            }
        }
        return results;
    }

    public List<SymbolEntry> findSymbolsByPrefix(String prefix) {
        if (prefix == null || prefix.isEmpty()) return Collections.emptyList();
        String lower = prefix.toLowerCase(Locale.US);
        List<SymbolEntry> results = new ArrayList<>();
        for (List<SymbolEntry> symbols : fileSymbols.values()) {
            for (SymbolEntry s : symbols) {
                if (s.name != null && s.name.toLowerCase(Locale.US).startsWith(lower)) {
                    results.add(s);
                    if (results.size() >= 50) return results;
                }
            }
        }
        return results;
    }

    public List<SymbolEntry> getFileSymbols(String uri) {
        if (uri == null) return Collections.emptyList();
        List<SymbolEntry> symbols = fileSymbols.get(uri);
        if (symbols == null) {
            symbols = fileSymbols.get(canonicalize(uri));
        }
        return symbols != null ? Collections.unmodifiableList(symbols) : Collections.emptyList();
    }

    public LspLocation findDefinition(String name) {
        List<LspLocation> defs = findDefinitions(name);
        return defs.isEmpty() ? null : defs.get(0);
    }

    public List<LspLocation> findDefinitions(String name) {
        if (name == null || name.isEmpty()) return Collections.emptyList();
        List<LspLocation> locations = new ArrayList<>();
        List<InvertedSymbolIndex.Location> occs = invertedIndex.findOccurrences(name);
        if (!occs.isEmpty()) {
            for (InvertedSymbolIndex.Location loc : occs) {
                if (loc.uri == null || loc.uri.isEmpty()) {
                    continue;
                }
                List<SymbolEntry> symbols = fileSymbols.get(loc.uri);
                if (symbols != null) {
                    for (SymbolEntry s : symbols) {
                        if (name.equals(s.name)) {
                            locations.add(new LspLocation(s.uri, s.range));
                        }
                    }
                } else {
                    File f = new File(loc.uri.startsWith("file://") ? loc.uri.substring(7) : loc.uri);
                    if (f.exists()) {
                        locations.add(loc.toLspLocation());
                    }
                }
            }
            if (!locations.isEmpty()) {
                return locations;
            }
        }
        for (List<SymbolEntry> symbols : fileSymbols.values()) {
            for (SymbolEntry s : symbols) {
                if (name.equals(s.name)) {
                    locations.add(new LspLocation(s.uri, s.range));
                }
            }
        }
        return locations;
    }

    public List<LspLocation> findReferences(String name) {
        return findDefinitions(name);
    }

    public List<LspLocation> findFileUsages(String filename) {
        List<LspLocation> locations = new ArrayList<>();
        if (filename == null || filename.isEmpty()) return locations;

        SearchEngine searchEngine = new SearchEngine();
        if (projectRoot != null) {
            List<SearchEngine.WorkspaceMatch> matches = searchEngine.searchWorkspace(
                    new File(projectRoot), filename, false, false, false, invertedIndex, DefaultVirtualFileSystem.getInstance());
            for (SearchEngine.WorkspaceMatch wm : matches) {
                for (SearchResult r : wm.matches) {
                    LspRange range = new LspRange(
                            new LspPosition(r.lineNumber - 1, r.columnStart - 1),
                            new LspPosition(r.lineNumber - 1, r.columnStart - 1 + filename.length())
                    );
                    locations.add(new LspLocation(wm.uri, range));
                }
            }
            return locations;
        }

        for (TextSnapshot doc : documents.values()) {
            String docText = doc.getText();
            if (docText.contains(filename)) {
                List<SearchResult> results = searchEngine.find(filename, docText, false, false, false);
                for (SearchResult r : results) {
                    LspRange range = new LspRange(
                            new LspPosition(r.lineNumber - 1, r.columnStart - 1),
                            new LspPosition(r.lineNumber - 1, r.columnStart - 1 + filename.length())
                    );
                    locations.add(new LspLocation(doc.getUri(), range));
                }
            }
        }
        return locations;
    }

    public List<String> getAllUris() {
        Set<String> set = new java.util.LinkedHashSet<>();
        Set<String> seenCanonical = new HashSet<>();
        for (String uri : documents.keySet()) {
            String canon = canonicalize(uri);
            if (canon != null && seenCanonical.add(resolveCanonicalFileKey(canon))) {
                set.add(canon);
            }
        }
        for (String uri : fileSymbols.keySet()) {
            String canon = canonicalize(uri);
            if (canon != null && seenCanonical.add(resolveCanonicalFileKey(canon))) {
                set.add(canon);
            }
        }
        return new ArrayList<>(set);
    }

    private static String resolveCanonicalFileKey(String path) {
        try {
            return new File(path).getCanonicalPath();
        } catch (Exception e) {
            return path;
        }
    }

    // -------------------------------------------------------------------------
    // Autocomplete & Cross-file Member Resolution
    // -------------------------------------------------------------------------

    public List<CompletionItem> getCssClassItems() {
        return cssClassItems;
    }

    public List<CompletionItem> getCssIdItems() {
        return cssIdItems;
    }

    public List<CompletionItem> getHtmlIdItems() {
        return htmlIdItems;
    }

    public List<CompletionItem> getHtmlClassItems() {
        return htmlClassItems;
    }

    public List<CompletionItem> getCssVariableItems() {
        return cssVariableItems;
    }

    public List<CompletionItem> getClassMembers(String className) {
        if (className == null) return Collections.emptyList();
        List<CompletionItem> members = classMembers.get(className);
        return members != null ? new ArrayList<>(members) : Collections.emptyList();
    }

    public Set<String> getAllClassNames() {
        return new HashSet<>(classMembers.keySet());
    }

    public void registerDependencySymbols(String packageName, List<CompletionItem> members, List<CompletionItem> exports) {
        if (packageName == null || packageName.isEmpty()) return;
        if (indexLock.getReadHoldCount() > 0) {
            return; // Regression guard: never acquire writeLock while current thread holds readLock
        }
        indexLock.writeLock().lock();
        try {
            if (members != null && !members.isEmpty()) {
                classMembers.put(packageName, new ArrayList<>(members));
                dependencyMembers.put(packageName, new ArrayList<>(members));
                if ("lodash".equals(packageName)) {
                    classMembers.put("_", new ArrayList<>(members));
                }
            }
            if (exports != null && !exports.isEmpty()) {
                dependencyExports.put(packageName, new ArrayList<>(exports));
            }
        } finally {
            indexLock.writeLock().unlock();
        }
    }

    public void unregisterDependencySymbols(String packageName) {
        if (packageName == null || packageName.isEmpty()) return;
        if (indexLock.getReadHoldCount() > 0) {
            return; // Regression guard: never acquire writeLock while current thread holds readLock
        }
        indexLock.writeLock().lock();
        try {
            classMembers.remove(packageName);
            dependencyMembers.remove(packageName);
            dependencyExports.remove(packageName);
            if ("lodash".equals(packageName)) {
                classMembers.remove("_");
            }
        } finally {
            indexLock.writeLock().unlock();
        }
    }

    public Map<String, List<CompletionItem>> getDependencyExports() {
        indexLock.readLock().lock();
        try {
            return new HashMap<>(dependencyExports);
        } finally {
            indexLock.readLock().unlock();
        }
    }

    public Map<String, List<CompletionItem>> getDependencyMembers() {
        indexLock.readLock().lock();
        try {
            return new HashMap<>(dependencyMembers);
        } finally {
            indexLock.readLock().unlock();
        }
    }

    public List<CompletionItem> getDependencyMembers(String packageName) {
        return getDependencyMembers(null, packageName);
    }

    public List<CompletionItem> getDependencyMembers(File currentFile, String packageName) {
        if (packageName == null) return Collections.emptyList();
        ensureDependencyLoaded(currentFile, packageName);
        indexLock.readLock().lock();
        try {
            List<CompletionItem> members = dependencyMembers.get(packageName);
            return members != null ? new ArrayList<>(members) : Collections.emptyList();
        } finally {
            indexLock.readLock().unlock();
        }
    }

    public List<CompletionItem> getExportsForPath(String importPath) {
        return getExportsForPath(null, importPath);
    }

    public List<CompletionItem> getExportsForPath(File currentFile, String importPath) {
        if (importPath == null) return Collections.emptyList();

        if (!importPath.startsWith(".") && !importPath.startsWith("/")) {
            ensureDependencyLoaded(currentFile, importPath);
            indexLock.readLock().lock();
            try {
                List<CompletionItem> depExports = dependencyExports.get(importPath);
                if (depExports != null && !depExports.isEmpty()) {
                    return new ArrayList<>(depExports);
                }
                List<CompletionItem> depMembers = dependencyMembers.get(importPath);
                if (depMembers != null && !depMembers.isEmpty()) {
                    return new ArrayList<>(depMembers);
                }
            } finally {
                indexLock.readLock().unlock();
            }
        }

        if (currentFile == null) return Collections.emptyList();

        File parent = currentFile.getParentFile();
        if (parent == null) return Collections.emptyList();

        File targetFile = new File(parent, importPath);
        if (!targetFile.exists() && !hasDocument(targetFile) && !importPath.endsWith(".js") && !importPath.endsWith(".ts")) {
            File jsTarget = new File(parent, importPath + ".js");
            if (jsTarget.exists() || hasDocument(jsTarget)) {
                targetFile = jsTarget;
            } else {
                targetFile = new File(parent, importPath + ".ts");
            }
        }

        indexLock.readLock().lock();
        try {
            List<CompletionItem> exports = null;
            try {
                exports = jsFileExports.get(targetFile.getCanonicalPath());
            } catch (Exception e) {
                exports = jsFileExports.get(targetFile.getAbsolutePath());
            }

            boolean canRead = targetFile.exists() || hasDocument(targetFile);
            if ((exports == null || exports.isEmpty()) && canRead) {
                indexJsFile(targetFile);
                try {
                    exports = jsFileExports.get(targetFile.getCanonicalPath());
                } catch (Exception e) {
                    exports = jsFileExports.get(targetFile.getAbsolutePath());
                }
            }

            return exports != null ? new ArrayList<>(exports) : Collections.emptyList();
        } finally {
            indexLock.readLock().unlock();
        }
    }

    public void invalidateScope(SymbolScope scope) {
        if (scope == null) return;
        if (indexLock.getReadHoldCount() > 0) {
            return; // Regression guard: never acquire writeLock while current thread holds readLock
        }
        indexLock.writeLock().lock();
        try {
            Map<String, List<CompletionItem>> map = scopedSymbols.get(scope);
            if (map != null) {
                map.clear();
            }
            if (scope == SymbolScope.LIBRARIES) {
                dependencyExports.clear();
                dependencyMembers.clear();
            } else if (scope == SymbolScope.PROJECT) {
                classMembers.clear();
                fileClassMembers.clear();
                fileCssClasses.clear();
                fileCssIds.clear();
                fileHtmlIds.clear();
                fileHtmlClasses.clear();
                fileCssVariables.clear();
                fileJsSymbols.clear();
                fileJsGlobals.clear();
                docExtractedHashes.clear();
                cssClassItems = Collections.emptyList();
                cssIdItems = Collections.emptyList();
                htmlIdItems = Collections.emptyList();
                htmlClassItems = Collections.emptyList();
                cssVariableItems = Collections.emptyList();
                jsFileExports.clear();
            }
        } finally {
            indexLock.writeLock().unlock();
        }
    }

    public void putScopedSymbols(SymbolScope scope, String key, List<CompletionItem> items) {
        if (scope == null || key == null || items == null) return;
        Map<String, List<CompletionItem>> map = scopedSymbols.get(scope);
        if (map != null) {
            map.put(key, new ArrayList<>(items));
        }
    }

    public List<CompletionItem> getScopedSymbols(SymbolScope scope, String key) {
        if (scope == null || key == null) return Collections.emptyList();
        Map<String, List<CompletionItem>> map = scopedSymbols.get(scope);
        if (map != null) {
            List<CompletionItem> items = map.get(key);
            if (items != null) return Collections.unmodifiableList(items);
        }
        return Collections.emptyList();
    }

    public List<CompletionItem> getAllScopedSymbols(SymbolScope scope) {
        if (scope == null) return Collections.emptyList();
        Map<String, List<CompletionItem>> map = scopedSymbols.get(scope);
        if (map == null || map.isEmpty()) return Collections.emptyList();
        List<CompletionItem> result = new ArrayList<>();
        for (List<CompletionItem> list : map.values()) {
            if (list != null) result.addAll(list);
        }
        return result;
    }

    public Set<String> getCssClassesForFile(File file) {
        if (file == null) return Collections.emptySet();
        String pathKey = file.getAbsolutePath();
        try {
            pathKey = file.getCanonicalPath();
        } catch (Exception ignored) {
        }
        Set<String> set = fileCssClasses.get(pathKey);
        if (set == null) {
            boolean canRead = file.exists() || hasDocument(file);
            if (canRead) {
                Set<String> classes = new HashSet<>();
                Set<String> ids = new HashSet<>();
                indexCssFile(file, classes, ids);
                set = fileCssClasses.get(pathKey);
            } else {
                fileCssClasses.put(pathKey, Collections.emptySet());
            }
        }
        return set != null ? new HashSet<>(set) : Collections.emptySet();
    }

    public Set<String> getCssIdsForFile(File file) {
        if (file == null) return Collections.emptySet();
        String pathKey = file.getAbsolutePath();
        try {
            pathKey = file.getCanonicalPath();
        } catch (Exception ignored) {
        }
        Set<String> set = fileCssIds.get(pathKey);
        if (set == null) {
            boolean canRead = file.exists() || hasDocument(file);
            if (canRead) {
                Set<String> classes = new HashSet<>();
                Set<String> ids = new HashSet<>();
                indexCssFile(file, classes, ids);
                set = fileCssIds.get(pathKey);
            } else {
                fileCssIds.put(pathKey, Collections.emptySet());
            }
        }
        return set != null ? new HashSet<>(set) : Collections.emptySet();
    }

    public Map<String, String> getCssVariablesForFile(File file) {
        if (file == null) return Collections.emptyMap();
        String pathKey = file.getAbsolutePath();
        try {
            pathKey = file.getCanonicalPath();
        } catch (Exception ignored) {
        }
        Map<String, String> vars = fileCssVariables.get(pathKey);
        if (vars == null) {
            boolean canRead = file.exists() || hasDocument(file);
            if (canRead) {
                Set<String> classes = new HashSet<>();
                Set<String> ids = new HashSet<>();
                indexCssFile(file, classes, ids);
                vars = fileCssVariables.get(pathKey);
            } else {
                fileCssVariables.put(pathKey, Collections.emptyMap());
            }
        }
        return vars != null ? new HashMap<>(vars) : Collections.emptyMap();
    }

    public void collectCssSelectorsRecursively(File file, Set<String> classNames, Set<String> cssIds, Set<String> visited) {
        collectCssSelectorsRecursively(file, classNames, cssIds, null, visited);
    }

    public void collectCssSelectorsRecursively(File file, Set<String> classNames, Set<String> cssIds, Map<String, String> cssVars, Set<String> visited) {
        if (file == null) return;
        String pathKey = file.getAbsolutePath();
        try {
            pathKey = file.getCanonicalPath();
        } catch (Exception ignored) {
        }
        if (visited != null && !visited.add(pathKey)) return;

        classNames.addAll(getCssClassesForFile(file));
        cssIds.addAll(getCssIdsForFile(file));
        if (cssVars != null) {
            cssVars.putAll(getCssVariablesForFile(file));
        }

        String content = readFile(file);
        if (content != null && content.contains("@import")) {
            List<File> importedFiles = extractCssImports(content, file);
            for (File imp : importedFiles) {
                collectCssSelectorsRecursively(imp, classNames, cssIds, cssVars, visited);
            }
        }
    }

    public void collectJsSymbolsRecursively(File file, Map<String, CompletionItem> targetSymbols, Set<String> visited) {
        if (file == null) return;
        String pathKey = file.getAbsolutePath();
        try {
            pathKey = file.getCanonicalPath();
        } catch (Exception ignored) {
        }
        if (visited != null && !visited.add(pathKey)) return;

        Map<String, CompletionItem> fileSyms = getJsSymbolsForFile(file);
        if (fileSyms != null) {
            String origin = file.getName();
            for (Map.Entry<String, CompletionItem> entry : fileSyms.entrySet()) {
                CompletionItem item = entry.getValue();
                String itemOrigin = (item.getDetail() != null && !item.getDetail().isEmpty()) ? item.getDetail() : origin;
                addOrMergeJsSymbol(targetSymbols, entry.getKey(), item.getLabel(), item.getEffectiveInsertText(), itemOrigin, item.getType());
            }
        }

        String content = readFile(file);
        if (content != null && (content.contains("import") || content.contains("require"))) {
            List<File> importedFiles = extractJsImports(content, file);
            for (File imp : importedFiles) {
                collectJsSymbolsRecursively(imp, targetSymbols, visited);
            }
        }
    }

    public Map<String, CompletionItem> getJsSymbolsForFile(String uri) {
        if (uri == null) return Collections.emptyMap();
        Map<String, CompletionItem> map = fileJsSymbols.get(uri);
        if (map == null) {
            map = fileJsSymbols.get(canonicalize(uri));
        }
        return map != null ? Collections.unmodifiableMap(map) : Collections.emptyMap();
    }

    public Map<String, CompletionItem> getJsSymbolsForFile(File file) {
        if (file == null) return Collections.emptyMap();
        String pathKey = file.getAbsolutePath();
        try {
            pathKey = file.getCanonicalPath();
        } catch (Exception ignored) {
        }
        Map<String, CompletionItem> map = fileJsSymbols.get(pathKey);
        if (map == null) {
            boolean canRead = file.exists() || hasDocument(file);
            if (canRead) {
                indexJsFile(file);
                map = fileJsSymbols.get(pathKey);
            }
        }
        return map != null ? new LinkedHashMap<>(map) : Collections.emptyMap();
    }

    public List<CompletionItem> getJsFileExports(String uri) {
        if (uri == null) return Collections.emptyList();
        List<CompletionItem> list = jsFileExports.get(uri);
        if (list == null) {
            list = jsFileExports.get(canonicalize(uri));
        }
        return list != null ? Collections.unmodifiableList(list) : Collections.emptyList();
    }

    // -------------------------------------------------------------------------
    // Internal File Parsing & Indexing
    // -------------------------------------------------------------------------

    public void indexFile(File file) {
        if (file == null) return;
        boolean acquiredWriteLock = false;
        if (indexLock.getReadHoldCount() == 0 && !indexLock.isWriteLockedByCurrentThread()) {
            indexLock.writeLock().lock();
            acquiredWriteLock = true;
        }
        try {
            String uri = file.getAbsolutePath();
            String canon = canonicalize(uri);
            TextSnapshot existing = documents.get(uri);
            if (existing == null && canon != null) {
                existing = documents.get(canon);
            }
            if (existing != null && existing.getVersion() > 0) {
                List<SymbolEntry> symbols = SymbolExtractor.extractSymbols(existing);
                fileSymbols.put(uri, symbols);
                if (canon != null && !canon.equals(uri)) {
                    fileSymbols.put(canon, symbols);
                }
                int segId = 0;
                if (segmentedStore != null && projectRoot != null) {
                    String rel = SegmentedSymbolStore.getRelativePath(new File(projectRoot), file);
                    IndexCatalog.FileFingerprint fp = segmentedStore.getCatalog().getFingerprint(rel);
                    if (fp != null) {
                        segId = fp.segmentId;
                    }
                }
                persistentRecords.put(uri, new FileSymbolRecord(file.lastModified(), file.length(), symbols, segId));
                invertedIndex.indexFile(uri, symbols);
                if (canon != null && !canon.equals(uri)) {
                    invertedIndex.indexFile(canon, symbols);
                }
                return;
            }
            String text = readFile(file);
            if (text == null) return;
            String languageId = getLanguageId(file.getName());
            TextSnapshot doc = new TextSnapshot(uri, 0, languageId, text);

            List<SymbolEntry> symbols = SymbolExtractor.extractSymbols(doc);
            fileSymbols.put(uri, symbols);
            if (canon != null && !canon.equals(uri)) {
                fileSymbols.put(canon, symbols);
            }
            int segId = 0;
            String rel = (projectRoot != null && !projectRoot.isEmpty())
                    ? SegmentedSymbolStore.getRelativePath(new File(projectRoot), file).replace('\\', '/')
                    : file.getName();
            if (segmentedStore != null && projectRoot != null) {
                IndexCatalog.FileFingerprint fp = segmentedStore.getCatalog().getFingerprint(rel);
                if (fp != null) {
                    segId = fp.segmentId;
                }
            }
            List<IndexSymbolEntry> fileIndexEntries = SymbolExtractor.extractIndexEntries(file.getName(), text, rel, segId);
            if (fileIndexEntries != null && !fileIndexEntries.isEmpty()) {
                Set<String> existingNames = new HashSet<>();
                for (SymbolEntry se : symbols) {
                    if (se.name != null) existingNames.add(se.name);
                }
                for (IndexSymbolEntry ie : fileIndexEntries) {
                    if (ie != null && ie.getName() != null && existingNames.add(ie.getName())) {
                        int line = Math.max(0, ie.getLine() - 1);
                        LspPosition pos = new LspPosition(line, 0);
                        LspRange range = new LspRange(pos, new LspPosition(line, ie.getName().length()));
                        int symKind = SymbolEntry.KIND_VARIABLE;
                        if (ie.getKind() == IndexSymbolEntry.KIND_HTML_ID) symKind = SymbolEntry.KIND_HTML_ID;
                        else if (ie.getKind() == IndexSymbolEntry.KIND_CSS_CLASS) symKind = SymbolEntry.KIND_CSS_CLASS;
                        else if (ie.getKind() == IndexSymbolEntry.KIND_CSS_ID) symKind = SymbolEntry.KIND_CSS_ID;
                        else if (ie.getKind() == IndexSymbolEntry.KIND_JS_EXPORT) symKind = SymbolEntry.KIND_FUNCTION;
                        else if (ie.getKind() == IndexSymbolEntry.KIND_JS_GLOBAL) symKind = SymbolEntry.KIND_VARIABLE;
                        symbols.add(new SymbolEntry(ie.getName(), uri, range, symKind, ie.getDetail()));
                    }
                }
                String pathKey = canonicalizeFilePath(file);
                putForAllPathKeys(fileLiveIndexEntries, Collections.unmodifiableList(fileIndexEntries), uri, canon, pathKey);

                String lower = file.getName().toLowerCase(Locale.US);
                if (lower.endsWith(".html") || lower.endsWith(".htm")) {
                    Set<String> htmlCls = new HashSet<>();
                    Set<String> htmlIdSet = new HashSet<>();
                    Map<String, String> htmlCssVars = new HashMap<>();
                    for (IndexSymbolEntry ie : fileIndexEntries) {
                        if (ie.getKind() == IndexSymbolEntry.KIND_HTML_ID) htmlIdSet.add(ie.getName());
                        else if (ie.getKind() == IndexSymbolEntry.KIND_CSS_CLASS) htmlCls.add(ie.getName());
                        else if (ie.getKind() == IndexSymbolEntry.KIND_CSS_VARIABLE) htmlCssVars.put(ie.getName(), ie.getDetail());
                    }
                    if (pathKey != null) {
                        fileHtmlClasses.put(pathKey, htmlCls);
                        fileHtmlIds.put(pathKey, htmlIdSet);
                        fileCssVariables.put(pathKey, htmlCssVars);
                    }
                    rebuildInMemorySelectorLists();
                } else if (lower.endsWith(".css") || lower.endsWith(".scss")) {
                    Set<String> cssCls = new HashSet<>();
                    Set<String> cssIdSet = new HashSet<>();
                    Map<String, String> cssVars = new HashMap<>();
                    for (IndexSymbolEntry ie : fileIndexEntries) {
                        if (ie.getKind() == IndexSymbolEntry.KIND_CSS_CLASS) cssCls.add(ie.getName());
                        else if (ie.getKind() == IndexSymbolEntry.KIND_CSS_ID) cssIdSet.add(ie.getName());
                        else if (ie.getKind() == IndexSymbolEntry.KIND_CSS_VARIABLE) cssVars.put(ie.getName(), ie.getDetail());
                    }
                    if (pathKey != null) {
                        fileCssClasses.put(pathKey, cssCls);
                        fileCssIds.put(pathKey, cssIdSet);
                        fileCssVariables.put(pathKey, cssVars);
                    }
                    rebuildInMemorySelectorLists();
                } else if (lower.endsWith(".js") || lower.endsWith(".ts") || lower.endsWith(".jsx") || lower.endsWith(".tsx") || lower.endsWith(".mjs")) {
                    List<IndexSymbolEntry> jsGlobals = new ArrayList<>();
                    List<CompletionItem> jsExports = new ArrayList<>();
                    for (IndexSymbolEntry ie : fileIndexEntries) {
                        if (ie.getKind() == IndexSymbolEntry.KIND_JS_GLOBAL) jsGlobals.add(ie);
                        else if (ie.getKind() == IndexSymbolEntry.KIND_JS_EXPORT) {
                            jsExports.add(new CompletionItem(ie.getName(), ie.getName(), ie.getDetail(), CompletionItem.Type.FUNCTION, 0));
                        }
                    }
                    putForAllPathKeys(fileJsGlobals, Collections.unmodifiableList(jsGlobals), uri, canon, pathKey);
                    putForAllPathKeys(jsFileExports, Collections.unmodifiableList(jsExports), uri, canon, pathKey);
                }
            }
            persistentRecords.put(uri, new FileSymbolRecord(file.lastModified(), file.length(), symbols, segId));
            invertedIndex.indexFile(uri, symbols);
            if (canon != null && !canon.equals(uri)) {
                invertedIndex.indexFile(canon, symbols);
            }

            if ("javascript".equals(languageId) || "typescript".equals(languageId)) {
                try {
                    TokenStream tokens = JsLexer.tokenize(text);
                    JsSyntaxTree tree = JsParser.parseTopLevel(text, tokens);
                    ParseResult pr = new ParseResult(file, text, tokens, tree, null, ParseResult.MODE_FULL);
                    updateParseResult(uri, pr);
                } catch (Exception ignored) {
                }
            }
            if (!DocumentStore.getInstance().isDocumentOpen(uri)) {
                documents.remove(uri);
                if (canon != null) {
                    documents.remove(canon);
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (acquiredWriteLock) {
                indexLock.writeLock().unlock();
            }
        }
    }

    private void indexCssFile(File file, Set<String> classNames, Set<String> cssIds) {
        indexCssFile(file, classNames, cssIds, null, 0);
    }

    private void indexCssFile(File file, Set<String> classNames, Set<String> cssIds, List<IndexSymbolEntry> entries, int fileId) {
        String content = readFile(file);
        indexCssText(file, content, classNames, cssIds, entries, fileId);
    }

    private void indexCssText(File file, @Nullable String content, Set<String> classNames, Set<String> cssIds,
                              @Nullable List<IndexSymbolEntry> entries, int fileId) {
        if (file == null || content == null) return;

        Set<String> fileClasses = new HashSet<>();
        Set<String> fileIds = new HashSet<>();
        Map<String, String> fileVars = new HashMap<>();
        extractSelectorsFromCssText(content, fileClasses, fileIds, fileVars);

        classNames.addAll(fileClasses);
        cssIds.addAll(fileIds);

        String pathKey = canonicalizeFilePath(file);
        if (pathKey != null) {
            fileCssClasses.put(pathKey, new HashSet<>(fileClasses));
            fileCssIds.put(pathKey, new HashSet<>(fileIds));
            fileCssVariables.put(pathKey, new HashMap<>(fileVars));
        }

        if (entries != null) {
            String effectiveRel = (projectRoot != null && !projectRoot.isEmpty())
                    ? SegmentedSymbolStore.getRelativePath(new File(projectRoot), file)
                    : file.getName();
            for (String c : fileClasses) {
                entries.add(new IndexSymbolEntry(SymbolKey.cssClass(c), c, IndexSymbolEntry.KIND_CSS_CLASS, IndexSymbolEntry.FLAG_NONE, fileId, 1, "CSS Class"));
                entries.add(new IndexSymbolEntry(SymbolKey.cssClassScoped(c, effectiveRel), c, IndexSymbolEntry.KIND_CSS_CLASS, IndexSymbolEntry.FLAG_NONE, fileId, 1, "CSS Class"));
            }
            for (String id : fileIds) {
                entries.add(new IndexSymbolEntry(SymbolKey.cssId(id), id, IndexSymbolEntry.KIND_CSS_ID, IndexSymbolEntry.FLAG_NONE, fileId, 1, "CSS ID"));
            }
            for (Map.Entry<String, String> v : fileVars.entrySet()) {
                String varName = v.getKey();
                String val = v.getValue();
                String detail = (val != null && !val.isEmpty()) ? val + " (" + file.getName() + ")" : "CSS Variable (" + file.getName() + ")";
                entries.add(new IndexSymbolEntry(SymbolKey.cssVar(varName), varName, IndexSymbolEntry.KIND_CSS_VARIABLE, IndexSymbolEntry.FLAG_NONE, fileId, 1, detail));
            }
        }
    }

    private void indexHtmlFile(File file, Set<String> classNames, Set<String> htmlIds) {
        indexHtmlFile(file, classNames, htmlIds, null, 0);
    }

    private void indexHtmlFile(File file, Set<String> classNames, Set<String> htmlIds, List<IndexSymbolEntry> entries, int fileId) {
        String content = readFile(file);
        indexHtmlText(file, content, classNames, htmlIds, entries, fileId);
    }

    private void indexHtmlText(File file, @Nullable String content, Set<String> classNames, Set<String> htmlIds,
                               @Nullable List<IndexSymbolEntry> entries, int fileId) {
        if (file == null || content == null) return;

        HtmlTokenStream stream = HtmlLexer.tokenize(content);
        ParseResult result = HtmlParser.parse(content, stream);
        HtmlSyntaxTree tree = result != null ? result.htmlTree : null;
        if (tree == null) return;

        Set<String> fileClasses = new HashSet<>();
        Set<String> extractedHtmlIds = new HashSet<>();
        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == HtmlSyntaxTree.N_ATTRIBUTE) {
                String attrName = tree.nodeName[i];
                String attrValue = tree.nodeValue[i];
                if (attrName == null || attrValue == null) continue;
                if ("id".equalsIgnoreCase(attrName)) {
                    String id = stripQuotes(attrValue).trim();
                    if (id.startsWith("#")) {
                        id = id.substring(1).trim();
                    }
                    if (!id.isEmpty() && isValidHtmlId(id)) {
                        extractedHtmlIds.add(id);
                    }
                } else if ("class".equalsIgnoreCase(attrName)) {
                    String unquoted = stripQuotes(attrValue);
                    int vLen = unquoted.length();
                    int start = 0;
                    for (int j = 0; j <= vLen; j++) {
                        if (j == vLen || Character.isWhitespace(unquoted.charAt(j))) {
                            if (j > start) {
                                String cls = unquoted.substring(start, j).trim();
                                if (!cls.isEmpty() && isValidCssClassName(cls)) {
                                    fileClasses.add(cls);
                                }
                            }
                            start = j + 1;
                        }
                    }
                }
            }
        }

        Set<String> styleClasses = new HashSet<>();
        Set<String> styleIds = new HashSet<>();
        Map<String, String> styleCssVars = new HashMap<>();
        if (result != null && result.embeddedResults != null) {
            for (ParseResult.EmbeddedResult emb : result.embeddedResults) {
                if (emb.result != null && emb.result.cssTree != null) {
                    CssSyntaxTree cTree = emb.result.cssTree;
                    for (int j = 1; j < cTree.nodeCount; j++) {
                        if (cTree.nodeType[j] == CssSyntaxTree.N_SELECTOR) {
                            int parent = cTree.nodeParent[j];
                            if (parent > 0 && cTree.nodeType[parent] == CssSyntaxTree.N_AT_RULE) {
                                continue;
                            }
                            String sel = cTree.nodeName[j];
                            if (sel != null && !sel.isEmpty() && !sel.startsWith("@")) {
                                extractCssClassesAndIds(sel, styleClasses, styleIds);
                            }
                        } else if (cTree.nodeType[j] == CssSyntaxTree.N_PROPERTY) {
                            String propName = cTree.nodeName[j];
                            if (propName != null && propName.startsWith("--")) {
                                String valText = "";
                                int sib = cTree.nodeSibling[j];
                                if (sib > 0 && sib < cTree.nodeCount && cTree.nodeType[sib] == CssSyntaxTree.N_VALUE) {
                                    valText = cTree.nodeValue[sib] != null ? cTree.nodeValue[sib].trim() : "";
                                }
                                styleCssVars.put(propName, valText);
                            }
                        }
                    }
                }
            }
        }
        if (styleCssVars.isEmpty() && content.contains("<style")) {
            extractEmbeddedStyleSymbolsFromText(content, styleClasses, styleIds, styleCssVars);
        }

        fileClasses.addAll(styleClasses);
        extractedHtmlIds.addAll(styleIds);

        Map<String, CompletionItem> scriptSymbols = new LinkedHashMap<>();
        boolean usedEmbeddedCst = false;
        if (NativeTreeSitterBridge.isAvailable() && file != null) {
            try (CstLease lease = SyntaxTreeManager.getInstance().acquireLatest(file.getAbsolutePath())) {
                if (lease != null && !lease.isClosed() && lease.snapshot().getText().length() == content.length()) {
                    for (EmbeddedSubTree emb : lease.embeddedTrees()) {
                        if (emb != null && emb.getNativeTreePtr() != 0L
                                && ("javascript".equalsIgnoreCase(emb.getLanguageId())
                                || "js".equalsIgnoreCase(emb.getLanguageId()))) {
                            JsSyntaxTree subTree = new JsSyntaxTree(256);
                            NativeTreeSitterBridge.nativeFlattenToSyntaxTree(emb.getNativeTreePtr(), subTree);
                            subTree.buildNodesByOffset();
                            if (subTree.nodeCount > 1) {
                                extractSymbolsFromJsTree(subTree, scriptSymbols, "<script>");
                            }
                            usedEmbeddedCst = true;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (!usedEmbeddedCst) {
            if (result != null && result.embeddedResults != null) {
                for (ParseResult.EmbeddedResult emb : result.embeddedResults) {
                    if (emb.result != null && emb.result.tree != null) {
                        extractSymbolsFromJsTree(emb.result.tree, scriptSymbols, "<script>");
                    }
                }
            }
        }
        if (scriptSymbols.isEmpty() && content.contains("<script")) {
            extractEmbeddedScriptSymbolsFromText(content, scriptSymbols, "<script>");
        }

        String pathKey = canonicalizeFilePath(file);
        if (pathKey != null) {
            fileCssClasses.put(pathKey, new HashSet<>(styleClasses));
            fileCssIds.put(pathKey, new HashSet<>(styleIds));
            fileCssVariables.put(pathKey, new HashMap<>(styleCssVars));
            this.fileHtmlClasses.put(pathKey, new HashSet<>(fileClasses));
            this.fileHtmlIds.put(pathKey, new HashSet<>(extractedHtmlIds));
            fileJsSymbols.put(pathKey, scriptSymbols);
        }

        classNames.addAll(fileClasses);
        htmlIds.addAll(extractedHtmlIds);
        if (entries != null) {
            String effectiveRel = (projectRoot != null && !projectRoot.isEmpty())
                    ? SegmentedSymbolStore.getRelativePath(new File(projectRoot), file)
                    : file.getName();
            for (String c : fileClasses) {
                entries.add(new IndexSymbolEntry(SymbolKey.cssClass(c), c, IndexSymbolEntry.KIND_CSS_CLASS, IndexSymbolEntry.FLAG_NONE, fileId, 1, "CSS Class"));
                entries.add(new IndexSymbolEntry(SymbolKey.cssClassScoped(c, effectiveRel), c, IndexSymbolEntry.KIND_CSS_CLASS, IndexSymbolEntry.FLAG_NONE, fileId, 1, "CSS Class"));
            }
            for (String id : extractedHtmlIds) {
                entries.add(new IndexSymbolEntry(SymbolKey.htmlId(id), id, IndexSymbolEntry.KIND_HTML_ID, IndexSymbolEntry.FLAG_NONE, fileId, 1, "HTML ID"));
                entries.add(new IndexSymbolEntry(SymbolKey.htmlIdScoped(id, effectiveRel), id, IndexSymbolEntry.KIND_HTML_ID, IndexSymbolEntry.FLAG_NONE, fileId, 1, "HTML ID"));
            }
            for (Map.Entry<String, String> v : styleCssVars.entrySet()) {
                String varName = v.getKey();
                String val = v.getValue();
                String detail = (val != null && !val.isEmpty()) ? val + " (" + file.getName() + ")" : "CSS Variable (" + file.getName() + ")";
                entries.add(new IndexSymbolEntry(SymbolKey.cssVar(varName), varName, IndexSymbolEntry.KIND_CSS_VARIABLE, IndexSymbolEntry.FLAG_NONE, fileId, 1, detail));
            }
            for (CompletionItem ci : scriptSymbols.values()) {
                String name = ci.getEffectiveInsertText();
                if (name != null && isValidJsIdentifier(name)) {
                    entries.add(new IndexSymbolEntry(SymbolKey.jsGlobalSymbol(name, effectiveRel), name,
                            IndexSymbolEntry.KIND_JS_GLOBAL, IndexSymbolEntry.FLAG_NONE, fileId, 1, "<script>"));
                }
            }
        }
    }

    /**
     * Extracts segment symbols for any supported workspace file (.css, .html, .js, .ts, .json).
     * Centralized dispatcher ensuring consistent indexing across initial, incremental, and live saves.
     */
    List<IndexSymbolEntry> extractSegmentSymbolsForFile(File file, String relPath, int fileId,
                                                               Set<String> classNames, Set<String> cssIds, Set<String> htmlIds) {
        List<IndexSymbolEntry> entries = new ArrayList<>();
        indexFile(file);
        String name = file.getName().toLowerCase(Locale.US);
        if (name.endsWith(".css") || name.endsWith(".scss")) {
            indexCssFile(file, classNames, cssIds, entries, fileId);
        } else if (name.endsWith(".html") || name.endsWith(".htm")) {
            indexHtmlFile(file, classNames, htmlIds, entries, fileId);
        } else if (name.endsWith(".js") || name.endsWith(".ts") || name.endsWith(".jsx") || name.endsWith(".tsx") || name.endsWith(".mjs")) {
            indexJsFile(file, relPath, entries, fileId);
        } else if (name.endsWith(".json")) {
            indexJsonFile(file, relPath, entries, fileId);
        }

        String content = readFile(file);
        if (content != null && (name.endsWith(".css") || name.endsWith(".scss") || name.endsWith(".html") || name.endsWith(".htm")
                || name.endsWith(".js") || name.endsWith(".ts") || name.endsWith(".jsx") || name.endsWith(".tsx") || name.endsWith(".mjs"))) {
            List<IndexSymbolEntry> extracted = SymbolExtractor.extractIndexEntries(file.getName(), content, relPath, fileId);
            Set<String> existingKeys = new HashSet<>();
            for (IndexSymbolEntry e : entries) {
                if (e.getKey() != null) existingKeys.add(e.getKey());
            }
            for (IndexSymbolEntry e : extracted) {
                if (e != null && existingKeys.add(e.getKey())) {
                    entries.add(e);
                    if (e.getKind() == IndexSymbolEntry.KIND_CSS_CLASS) classNames.add(e.getName());
                    else if (e.getKind() == IndexSymbolEntry.KIND_CSS_ID) cssIds.add(e.getName());
                    else if (e.getKind() == IndexSymbolEntry.KIND_HTML_ID) htmlIds.add(e.getName());
                }
            }
        }
        return entries;
    }

    /**
     * Indexes top-level and 2nd-level property keys from JSON documents into the segmented index.
     */
    private void indexJsonFile(File file, String relPath, List<IndexSymbolEntry> entries, int fileId) {
        if (file == null || !file.exists() || file.length() > 500 * 1024) return;
        String content = readFile(file);
        if (content == null || content.isEmpty()) return;

        try {
            JsonTokenStream stream = JsonLexer.tokenize(content);
            JsonSyntaxTree tree = JsonParser.parse(stream, content, true);
            if (tree == null || tree.nodeCount <= 1) return;

            int rootNode = 1;
            while (rootNode < tree.nodeCount && tree.nodeParent[rootNode] != 0) {
                rootNode++;
            }
            if (rootNode >= tree.nodeCount || tree.nodeType[rootNode] != JsonSyntaxTree.N_OBJECT) {
                return;
            }

            int child = tree.nodeChild[rootNode];
            while (child > 0 && child < tree.nodeCount) {
                if (tree.nodeType[child] == JsonSyntaxTree.N_KEY) {
                    String rawKey = tree.nodeName[child];
                    String topKey = stripQuotes(rawKey).trim();
                    if (!topKey.isEmpty()) {
                        int valNode = tree.nodeChild[child];
                        String typeHint = getJsonValueTypeHint(tree, valNode);
                        int line = computeLineNumber(content, tree.nodeStart[child]);
                        String key = SymbolKey.jsonKey(relPath, topKey);
                        entries.add(new IndexSymbolEntry(key, topKey, IndexSymbolEntry.KIND_JSON_KEY, IndexSymbolEntry.FLAG_NONE, fileId, line, typeHint));

                        // 2nd-level keys if value is an object
                        if (valNode > 0 && valNode < tree.nodeCount && tree.nodeType[valNode] == JsonSyntaxTree.N_OBJECT) {
                            int grandChild = tree.nodeChild[valNode];
                            while (grandChild > 0 && grandChild < tree.nodeCount) {
                                if (tree.nodeType[grandChild] == JsonSyntaxTree.N_KEY) {
                                    String rawSubKey = tree.nodeName[grandChild];
                                    String subKey = stripQuotes(rawSubKey).trim();
                                    if (!subKey.isEmpty()) {
                                        int subValNode = tree.nodeChild[grandChild];
                                        String subTypeHint = getJsonValueTypeHint(tree, subValNode);
                                        int subLine = computeLineNumber(content, tree.nodeStart[grandChild]);
                                        String fullPathKey = topKey + "." + subKey;
                                        String fullKey = SymbolKey.jsonKey(relPath, fullPathKey);
                                        entries.add(new IndexSymbolEntry(fullKey, fullPathKey, IndexSymbolEntry.KIND_JSON_KEY, IndexSymbolEntry.FLAG_NONE, fileId, subLine, subTypeHint));
                                    }
                                }
                                grandChild = tree.nodeSibling[grandChild];
                            }
                        }
                    }
                }
                child = tree.nodeSibling[child];
            }
        } catch (Exception ignored) {
        }
    }

    private static String getJsonValueTypeHint(JsonSyntaxTree tree, int valNode) {
        if (tree == null || valNode <= 0 || valNode >= tree.nodeCount) return "unknown";
        byte type = tree.nodeType[valNode];
        switch (type) {
            case JsonSyntaxTree.N_OBJECT: return "object";
            case JsonSyntaxTree.N_ARRAY: return "array";
            case JsonSyntaxTree.N_VALUE_STRING: return "string";
            case JsonSyntaxTree.N_VALUE_NUMBER: return "number";
            case JsonSyntaxTree.N_VALUE_BOOL: return "boolean";
            case JsonSyntaxTree.N_VALUE_NULL: return "null";
            default: return "value";
        }
    }

    public static class ObjectPropDescriptor {
        public final String name;
        public final String detail;
        public final int offset;
        public final int childObjStart;
        public final int childObjEnd;

        public ObjectPropDescriptor(String name, String detail, int offset, int childObjStart, int childObjEnd) {
            this.name = name;
            this.detail = detail != null ? detail : "";
            this.offset = offset;
            this.childObjStart = childObjStart;
            this.childObjEnd = childObjEnd;
        }
    }

    public static List<ObjectPropDescriptor> extractObjectLiteralMembers(String content, int objStart, int objEnd) {
        List<ObjectPropDescriptor> results = new ArrayList<>();
        if (content == null || objStart < 0 || objEnd <= objStart || objEnd > content.length()) {
            return results;
        }

        String snippet = content.substring(objStart, objEnd);
        TokenStream stream = JsLexer.tokenize(snippet);
        int len = stream.length;
        int depth = 0;
        int parenDepth = 0;
        int bracketDepth = 0;

        int i = 0;
        while (i < len && results.size() < 200) {
            byte type = stream.types[i];
            int tokStart = stream.tokenStart[i];
            char c = (tokStart < snippet.length()) ? snippet.charAt(tokStart) : 0;

            if (type == TokenStream.TK_PUNCT) {
                if (c == '{') depth++;
                else if (c == '}') depth--;
                else if (c == '(') parenDepth++;
                else if (c == ')' && parenDepth > 0) parenDepth--;
                else if (c == '[') bracketDepth++;
                else if (c == ']' && bracketDepth > 0) bracketDepth--;
                i++;
                continue;
            }

            if (depth == 1 && parenDepth == 0 && bracketDepth == 0) {
                boolean isAsync = false;
                if (type == TokenStream.TK_KEYWORD && "async".equals(getWord(snippet, stream, i))) {
                    isAsync = true;
                    i = skipWsAndComments(stream, i + 1);
                    if (i >= len) break;
                    type = stream.types[i];
                    tokStart = stream.tokenStart[i];
                }

                if (type == TokenStream.TK_IDENTIFIER || type == TokenStream.TK_KEYWORD || type == TokenStream.TK_STRING) {
                    String propName = getWord(snippet, stream, i);
                    if (type == TokenStream.TK_STRING && propName.length() >= 2) {
                        propName = propName.substring(1, propName.length() - 1);
                    }

                    int nextTok = skipWsAndComments(stream, i + 1);
                    if (nextTok < len) {
                        char nextChar = (stream.tokenStart[nextTok] < snippet.length()) ? snippet.charAt(stream.tokenStart[nextTok]) : 0;

                        if (nextChar == ':') {
                            int valTok = skipWsAndComments(stream, nextTok + 1);
                            String detail = "property";
                            int nestedStart = -1;
                            int nestedEnd = -1;

                            if (valTok < len) {
                                byte valType = stream.types[valTok];
                                int valOffset = stream.tokenStart[valTok];
                                char valChar = (valOffset < snippet.length()) ? snippet.charAt(valOffset) : 0;

                                if (valChar == '{') {
                                    detail = "object";
                                    int absValStart = objStart + valOffset;
                                    int matchingEnd = findMatchingBrace(content, absValStart);
                                    if (matchingEnd > absValStart) {
                                        nestedStart = absValStart;
                                        nestedEnd = matchingEnd + 1;
                                    }
                                } else if (valChar == '[') {
                                    detail = "array";
                                } else if (valType == TokenStream.TK_STRING) {
                                    detail = "string";
                                } else if (valType == TokenStream.TK_NUMBER) {
                                    detail = "number";
                                } else if (valType == TokenStream.TK_KEYWORD) {
                                    String kw = getWord(snippet, stream, valTok);
                                    if ("true".equals(kw) || "false".equals(kw)) {
                                        detail = "boolean";
                                    } else if ("function".equals(kw)) {
                                        detail = "()";
                                    } else {
                                        detail = kw;
                                    }
                                }
                            }

                            if (isValidJsIdentifier(propName)) {
                                results.add(new ObjectPropDescriptor(propName, detail, objStart + tokStart, nestedStart, nestedEnd));
                            }
                            int skipTarget = stream.tokenStart[nextTok];
                            if (nestedEnd > 0) {
                                skipTarget = nestedEnd - objStart - 1;
                            }
                            while (i < len && stream.tokenStart[i] <= skipTarget) {
                                i++;
                            }
                            continue;
                        } else if (nextChar == '(') {
                            int closeParen = snippet.indexOf(')', stream.tokenStart[nextTok]);
                            String sig = "()";
                            if (closeParen > stream.tokenStart[nextTok]) {
                                sig = snippet.substring(stream.tokenStart[nextTok], closeParen + 1).trim();
                            }
                            if (isAsync) sig = "async " + sig;
                            if (isValidJsIdentifier(propName)) {
                                results.add(new ObjectPropDescriptor(propName, sig, objStart + tokStart, -1, -1));
                            }
                            int skipTarget = (closeParen > 0) ? closeParen : stream.tokenStart[nextTok];
                            int methodBodyOpen = (closeParen > 0) ? snippet.indexOf('{', closeParen) : -1;
                            if (methodBodyOpen > 0) {
                                int methodBodyClose = findMatchingBrace(snippet, methodBodyOpen);
                                if (methodBodyClose > methodBodyOpen) {
                                    skipTarget = methodBodyClose;
                                }
                            }
                            while (i < len && stream.tokenStart[i] <= skipTarget) {
                                i++;
                            }
                            continue;
                        } else if (nextChar == ',' || nextChar == '}') {
                            if (isValidJsIdentifier(propName)) {
                                results.add(new ObjectPropDescriptor(propName, "property", objStart + tokStart, -1, -1));
                            }
                            i = nextTok;
                            continue;
                        }
                    }
                }
            }

            i++;
        }

        return results;
    }

    private static int skipWsAndComments(TokenStream stream, int index) {
        while (index < stream.length && (stream.types[index] == TokenStream.TK_WHITESPACE || stream.types[index] == TokenStream.TK_COMMENT)) {
            index++;
        }
        return index;
    }

    private static String getWord(String text, TokenStream stream, int index) {
        if (index < 0 || index >= stream.length) return "";
        int start = stream.tokenStart[index];
        int end = (index + 1 < stream.length) ? stream.tokenStart[index + 1] : text.length();
        if (start < 0 || start >= text.length()) return "";
        end = Math.min(end, text.length());
        return text.substring(start, end).trim();
    }

    private static int computeLineNumber(String text, int offset) {
        if (text == null || offset <= 0) return 1;
        int line = 1;
        int limit = Math.min(offset, text.length());
        for (int i = 0; i < limit; i++) {
            if (text.charAt(i) == '\n') line++;
        }
        return line;
    }

    private static int findMatchingBrace(String text, int openIndex) {
        if (text == null || openIndex < 0 || openIndex >= text.length() || text.charAt(openIndex) != '{') {
            return -1;
        }
        int depth = 0;
        boolean inString = false;
        char quote = 0;
        boolean inComment = false;
        int len = text.length();

        for (int i = openIndex; i < len; i++) {
            char c = text.charAt(i);
            char next = (i + 1 < len) ? text.charAt(i + 1) : 0;

            if (inComment) {
                if (c == '\n') inComment = false;
                continue;
            }
            if (!inString && c == '/' && next == '/') {
                inComment = true;
                i++;
                continue;
            }
            if (!inString && c == '/' && next == '*') {
                int closeComment = text.indexOf("*/", i + 2);
                if (closeComment != -1) {
                    i = closeComment + 1;
                    continue;
                }
            }
            if (inString) {
                if (c == '\\') {
                    i++;
                } else if (c == quote) {
                    inString = false;
                }
                continue;
            }
            if (c == '"' || c == '\'' || c == 96) {
                inString = true;
                quote = c;
                continue;
            }

            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static int findReturnedObjectBrace(String content, int start, int end) {
        if (content == null || start < 0 || end <= start || end > content.length()) return -1;
        String fnText = content.substring(start, end);

        int retIdx = 0;
        while ((retIdx = fnText.indexOf("return", retIdx)) != -1) {
            boolean boundaryBefore = retIdx == 0 || !Character.isJavaIdentifierPart(fnText.charAt(retIdx - 1));
            boolean boundaryAfter = retIdx + 6 >= fnText.length() || !Character.isJavaIdentifierPart(fnText.charAt(retIdx + 6));
            if (boundaryBefore && boundaryAfter) {
                int p = retIdx + 6;
                while (p < fnText.length() && Character.isWhitespace(fnText.charAt(p))) p++;
                if (p < fnText.length() && fnText.charAt(p) == '{') {
                    return start + p;
                }
            }
            retIdx += 6;
        }

        int arrowIdx = fnText.indexOf("=>");
        if (arrowIdx != -1) {
            int p = arrowIdx + 2;
            while (p < fnText.length() && Character.isWhitespace(fnText.charAt(p))) p++;
            if (p < fnText.length() && fnText.charAt(p) == '(') {
                p++;
                while (p < fnText.length() && Character.isWhitespace(fnText.charAt(p))) p++;
                if (p < fnText.length() && fnText.charAt(p) == '{') {
                    return start + p;
                }
            }
        }

        return -1;
    }

    /**
     * Extracts symbols, dual-key exports, top-level globals, object shapes, and TS types from JS/TS documents.
     */
    private void indexJsFile(File file, String relPath, List<IndexSymbolEntry> entries, int fileId) {
        String content = readFile(file);
        indexJsText(file, content, relPath, entries, fileId);
    }

    private void indexJsText(File file, @Nullable String content, @Nullable String relPath,
                             @Nullable List<IndexSymbolEntry> entries, int fileId) {
        if (file == null || content == null) return;
        String pathKey = canonicalizeFilePath(file);
        if (content.isEmpty()) {
            if (pathKey != null) {
                fileJsSymbols.put(pathKey, Collections.emptyMap());
                jsFileExports.put(pathKey, Collections.emptyList());
                fileJsGlobals.put(pathKey, Collections.emptyList());
            }
            return;
        }

        Map<String, CompletionItem> fileSymbolsMap = new LinkedHashMap<>();
        extractSymbolsFromJsText(content, fileSymbolsMap, file.getName());

        TokenStream stream = JsLexer.tokenize(content);
        JsSyntaxTree tree = JsParser.parseTopLevel(content, stream);
        if (tree == null) {
            if (pathKey != null) {
                fileJsSymbols.put(pathKey, fileSymbolsMap);
                fileJsGlobals.remove(pathKey);
            }
            return;
        }

        Map<String, String> signatures = new HashMap<>();
        Map<String, String> docSummaries = new HashMap<>();
        for (int i = 1; i < tree.nodeCount; i++) {
            int type = tree.nodeType[i];
            if (type == JsSyntaxTree.N_FUNC_DECL || type == JsSyntaxTree.N_ARROW_FUNC) {
                String name = tree.nodeName[i];
                int ownerNode = i;
                if ((name == null || name.isEmpty())
                        && type == JsSyntaxTree.N_ARROW_FUNC
                        && tree.nodeParent[i] > 0
                        && tree.nodeType[tree.nodeParent[i]] == JsSyntaxTree.N_VAR_DECL) {
                    ownerNode = tree.nodeParent[i];
                    name = tree.nodeName[ownerNode];
                }
                if (name != null && !name.isEmpty() && isValidJsIdentifier(name)) {
                    StringBuilder sig = new StringBuilder("(");
                    boolean first = true;
                    int child = tree.nodeChild[i];
                    while (child != 0) {
                        if (tree.nodeType[child] == JsSyntaxTree.N_PARAM) {
                            if (!first) sig.append(", ");
                            sig.append(tree.nodeName[child] != null ? tree.nodeName[child] : "arg");
                            first = false;
                        }
                        child = tree.nodeSibling[child];
                    }
                    sig.append(")");
                    signatures.put(name, sig.toString());

                    int docOffset = (tree.nodeParent[ownerNode] > 0 && tree.nodeType[tree.nodeParent[ownerNode]] == JsSyntaxTree.N_EXPORT)
                            ? tree.nodeStart[tree.nodeParent[ownerNode]]
                            : tree.nodeStart[ownerNode];
                    DocCommentParser.DocCommentInfo docInfo = DocCommentParser.extractDoc(content, docOffset);
                    if (docInfo != null && !docInfo.isEmpty()) {
                        String fullSig = "function " + name + sig;
                        String docMd = docInfo.toMarkdown(fullSig, "javascript");
                        if (!docMd.isEmpty()) {
                            docSummaries.put(name, docMd);
                        }
                    }
                }
            } else if (type == JsSyntaxTree.N_CLASS_DECL) {
                String name = tree.nodeName[i];
                if (name != null && !name.isEmpty() && isValidJsIdentifier(name)) {
                    int docOffset = (tree.nodeParent[i] > 0 && tree.nodeType[tree.nodeParent[i]] == JsSyntaxTree.N_EXPORT)
                            ? tree.nodeStart[tree.nodeParent[i]]
                            : tree.nodeStart[i];
                    DocCommentParser.DocCommentInfo docInfo = DocCommentParser.extractDoc(content, docOffset);
                    if (docInfo != null && !docInfo.isEmpty()) {
                        String docMd = docInfo.toMarkdown("class " + name, "javascript");
                        if (!docMd.isEmpty()) {
                            docSummaries.put(name, docMd);
                        }
                    }
                }
            } else if (type == JsSyntaxTree.N_INTERFACE || type == JsSyntaxTree.N_TYPE_ALIAS) {
                String name = tree.nodeName[i];
                if (name != null && !name.isEmpty() && isValidJsIdentifier(name)) {
                    int docOffset = (tree.nodeParent[i] > 0 && tree.nodeType[tree.nodeParent[i]] == JsSyntaxTree.N_EXPORT)
                            ? tree.nodeStart[tree.nodeParent[i]]
                            : tree.nodeStart[i];
                    DocCommentParser.DocCommentInfo docInfo = DocCommentParser.extractDoc(content, docOffset);
                    if (docInfo != null && !docInfo.isEmpty()) {
                        String keyword = (type == JsSyntaxTree.N_INTERFACE) ? "interface " : "type ";
                        String docMd = docInfo.toMarkdown(keyword + name, "typescript");
                        if (!docMd.isEmpty()) {
                            docSummaries.put(name, docMd);
                        }
                    }
                }
            }
        }

        // Build in-memory exports list
        List<CompletionItem> exports = new ArrayList<>();
        Set<String> seenExports = new HashSet<>();
        JsExportTable exportTable = JsExportTable.build(tree, file.getAbsolutePath());
        for (int e = 0; e < exportTable.count; e++) {
            String name = exportTable.exportName[e];
            if (name != null && !name.isEmpty() && isValidJsIdentifier(name) && seenExports.add(name)) {
                String sig = signatures.getOrDefault(name, "");
                exports.add(new CompletionItem(name + sig, name, "Export", CompletionItem.Type.VALUE, 0));
            }
        }

        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == JsSyntaxTree.N_EXPORT && "default".equals(tree.nodeName[i])) {
                int child = tree.nodeChild[i];
                String defName = null;
                if (child != 0 && tree.nodeName[child] != null) {
                    defName = tree.nodeName[child];
                }
                if (defName != null && !defName.isEmpty() && !"default".equals(defName) && isValidJsIdentifier(defName)) {
                    if (seenExports.add(defName)) {
                        String sig = signatures.getOrDefault(defName, "");
                        exports.add(new CompletionItem(defName + sig, defName, "Default Export", CompletionItem.Type.VALUE, 0));
                    }
                } else {
                    String fileName = file.getName();
                    int dotIdx = fileName.lastIndexOf('.');
                    if (dotIdx > 0) fileName = fileName.substring(0, dotIdx);
                    if (isValidJsIdentifier(fileName) && seenExports.add(fileName)) {
                        exports.add(new CompletionItem(fileName, fileName, "Default Export", CompletionItem.Type.VALUE, 0));
                    }
                }
            }
        }

        scanModuleExports(content, exports, signatures, seenExports, file);

        Set<String> exportedNames = new HashSet<>();
        for (CompletionItem ci : exports) {
            String expName = ci.getEffectiveInsertText();
            if (expName != null && !expName.isEmpty() && isValidJsIdentifier(expName)) {
                exportedNames.add(expName);
            }
        }

        String effectiveRel = (relPath != null && !relPath.isEmpty())
                ? relPath
                : ((projectRoot != null && !projectRoot.isEmpty())
                        ? SegmentedSymbolStore.getRelativePath(new File(projectRoot), file)
                        : file.getName());

        // Top-level script globals (strictly top-level declarations, never function locals)
        // Stored in fileJsGlobals even for live unsaved buffers so sibling <script> files see them immediately.
        List<IndexSymbolEntry> globalEntries = new ArrayList<>();
        Set<String> seenGlobals = new HashSet<>();
        for (int i = 1; i < tree.nodeCount; i++) {
            int parent = tree.nodeParent[i];
            boolean isTopLevel = (parent == 0);
            boolean isTopDestructuredVar = !isTopLevel
                    && parent > 0
                    && parent < tree.nodeCount
                    && tree.nodeType[parent] == JsSyntaxTree.N_VAR_DECL
                    && "{destructure}".equals(tree.nodeName[parent])
                    && tree.nodeParent[parent] == 0;
            if (!isTopLevel && !isTopDestructuredVar) continue;

            int type = tree.nodeType[i];
            String name = tree.nodeName[i];
            if (name == null || name.isEmpty() || !isValidJsIdentifier(name)) continue;
            if (exportedNames.contains(name) || !seenGlobals.add(name)) continue;

            if (type == JsSyntaxTree.N_FUNC_DECL || type == JsSyntaxTree.N_ARROW_FUNC
                    || type == JsSyntaxTree.N_VAR_DECL || type == JsSyntaxTree.N_CLASS_DECL) {
                int line = computeLineNumber(content, tree.nodeStart[i]);
                String defaultDetail;
                if (type == JsSyntaxTree.N_CLASS_DECL) {
                    defaultDetail = "class";
                } else if (type == JsSyntaxTree.N_VAR_DECL) {
                    int kindFlag = tree.nodeExtra[i] & 0x3;
                    if (kindFlag == JsSyntaxTree.FLAG_CONST) defaultDetail = "const";
                    else if (kindFlag == JsSyntaxTree.FLAG_LET) defaultDetail = "let";
                    else if (kindFlag == JsSyntaxTree.FLAG_VAR) defaultDetail = "var";
                    else defaultDetail = "global";
                } else {
                    defaultDetail = "global";
                }
                String detail = signatures.getOrDefault(name, defaultDetail);
                String docSummary = docSummaries.get(name);
                String packedDetail = (docSummary != null && !docSummary.isEmpty())
                        ? IndexSymbolEntry.formatDetail(detail, null, docSummary)
                        : detail;
                String key = SymbolKey.jsGlobal(effectiveRel, name);
                globalEntries.add(new IndexSymbolEntry(key, name, IndexSymbolEntry.KIND_JS_GLOBAL,
                        IndexSymbolEntry.FLAG_NONE, fileId, line, packedDetail, docSummary));
            }
        }

        if (pathKey != null) {
            fileJsSymbols.put(pathKey, fileSymbolsMap);
            jsFileExports.put(pathKey, exports);
            fileJsGlobals.put(pathKey, globalEntries.isEmpty()
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(globalEntries));
        }

        indexClassMembersFromTree(file, tree);

        if (entries == null || relPath == null) return;

        // 1. Dual-keying exports
        if (exports != null) {
            for (CompletionItem ci : exports) {
                String name = ci.getEffectiveInsertText();
                if (name == null || name.isEmpty() || !isValidJsIdentifier(name)) continue;

                String detail = ci.getDetail();
                int line = 1;
                for (int i = 1; i < tree.nodeCount; i++) {
                    if (name.equals(tree.nodeName[i])) {
                        line = computeLineNumber(content, tree.nodeStart[i]);
                        break;
                    }
                }

                String docSummary = docSummaries.get(name);
                String packedDetail = (docSummary != null && !docSummary.isEmpty())
                        ? IndexSymbolEntry.formatDetail(IndexSymbolEntry.extractSignature(detail), IndexSymbolEntry.extractReturnShape(detail), docSummary)
                        : detail;

                // Entry 1: js:exp:<relPath>#<name>
                String key1 = SymbolKey.jsExport(relPath, name);
                entries.add(new IndexSymbolEntry(key1, name, IndexSymbolEntry.KIND_JS_EXPORT, IndexSymbolEntry.FLAG_EXPORTED, fileId, line, packedDetail, docSummary));

                // Entry 2: js:export:<lowerName>#<relPath>
                String keyExportScoped = SymbolKey.jsExportScoped(name, relPath);
                entries.add(new IndexSymbolEntry(keyExportScoped, name, IndexSymbolEntry.KIND_JS_EXPORT, IndexSymbolEntry.FLAG_EXPORTED, fileId, line, packedDetail, docSummary));

                // Entry 3: js:sym:<lowerName>#<relPath>
                String key2 = SymbolKey.jsSymbolGlobalLookup(name, relPath);
                entries.add(new IndexSymbolEntry(key2, name, IndexSymbolEntry.KIND_JS_EXPORT, IndexSymbolEntry.FLAG_EXPORTED, fileId, line, packedDetail, docSummary));
            }
        }

        // 2. Top-level script globals (strictly parent == 0 or top-level destructured binding, never function locals)
        entries.addAll(globalEntries);
        for (IndexSymbolEntry globalEntry : globalEntries) {
            entries.add(new IndexSymbolEntry(
                    SymbolKey.jsGlobalSymbol(globalEntry.getName(), relPath),
                    globalEntry.getName(),
                    globalEntry.getKind(),
                    globalEntry.getFlags(),
                    globalEntry.getFileId(),
                    globalEntry.getLine(),
                    globalEntry.getDetail(),
                    globalEntry.getDocSummary()
            ));
        }

        // 3. Object literal shapes & function return shapes (capped at 500 KB)
        if (content.length() <= 500 * 1024) {
            for (int i = 1; i < tree.nodeCount; i++) {
                int parent = tree.nodeParent[i];
                if (parent != 0 && tree.nodeType[parent] != JsSyntaxTree.N_EXPORT) continue;
                if (tree.nodeType[i] != JsSyntaxTree.N_VAR_DECL) continue;

                String varName = tree.nodeName[i];
                if (varName == null || varName.isEmpty() || !isValidJsIdentifier(varName)) continue;

                int eqIdx = content.indexOf('=', tree.nodeStart[i]);
                if (eqIdx != -1 && (tree.nodeEnd[i] <= 0 || eqIdx < tree.nodeEnd[i])) {
                    int p = eqIdx + 1;
                    while (p < content.length() && Character.isWhitespace(content.charAt(p))) p++;
                    if (p < content.length() && content.charAt(p) == '{') {
                        int closeBrace = findMatchingBrace(content, p);
                        if (closeBrace > p) {
                            List<ObjectPropDescriptor> props = extractObjectLiteralMembers(content, p, closeBrace + 1);
                            for (ObjectPropDescriptor prop : props) {
                                int propLine = computeLineNumber(content, prop.offset);
                                String memKey = SymbolKey.jsMember(relPath, varName, prop.name);
                                byte memFlags = exportedNames.contains(varName) ? IndexSymbolEntry.FLAG_EXPORTED : IndexSymbolEntry.FLAG_NONE;
                                entries.add(new IndexSymbolEntry(memKey, prop.name, IndexSymbolEntry.KIND_JS_MEMBER, memFlags, fileId, propLine, prop.detail));

                                // 2nd-level nested object shape
                                if (prop.childObjStart > 0 && prop.childObjEnd > prop.childObjStart) {
                                    List<ObjectPropDescriptor> subProps = extractObjectLiteralMembers(content, prop.childObjStart, prop.childObjEnd);
                                    for (ObjectPropDescriptor subProp : subProps) {
                                        int subLine = computeLineNumber(content, subProp.offset);
                                        String subMemKey = SymbolKey.jsMember(relPath, varName + "." + prop.name, subProp.name);
                                        entries.add(new IndexSymbolEntry(subMemKey, subProp.name, IndexSymbolEntry.KIND_JS_MEMBER, memFlags, fileId, subLine, subProp.detail));
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Function return shapes: function returning { ... }
            for (int i = 1; i < tree.nodeCount; i++) {
                int parent = tree.nodeParent[i];
                if (parent != 0 && tree.nodeType[parent] != JsSyntaxTree.N_EXPORT) continue;
                int type = tree.nodeType[i];
                if (type != JsSyntaxTree.N_FUNC_DECL && type != JsSyntaxTree.N_ARROW_FUNC) continue;

                String fnName = tree.nodeName[i];
                if (fnName == null || fnName.isEmpty() || !isValidJsIdentifier(fnName)) continue;

                int fnStart = tree.nodeStart[i];
                int fnEnd = tree.nodeEnd[i] > fnStart ? tree.nodeEnd[i] : content.length();
                fnEnd = Math.min(fnEnd, content.length());

                int retBrace = findReturnedObjectBrace(content, fnStart, fnEnd);
                if (retBrace != -1) {
                    int closeBrace = findMatchingBrace(content, retBrace);
                    if (closeBrace > retBrace) {
                        List<ObjectPropDescriptor> retProps = extractObjectLiteralMembers(content, retBrace, closeBrace + 1);
                        if (!retProps.isEmpty()) {
                            String ownerName = fnName + ".__return";
                            String shapeTag = "@SHAPE:" + relPath + "#" + ownerName;

                            for (ObjectPropDescriptor prop : retProps) {
                                int propLine = computeLineNumber(content, prop.offset);
                                String memKey = SymbolKey.jsMember(relPath, ownerName, prop.name);
                                entries.add(new IndexSymbolEntry(memKey, prop.name, IndexSymbolEntry.KIND_JS_MEMBER, IndexSymbolEntry.FLAG_NONE, fileId, propLine, prop.detail));
                            }

                            // Update function's export / global entries with shape tag in detail
                            for (int e = 0; e < entries.size(); e++) {
                                IndexSymbolEntry entry = entries.get(e);
                                if (entry.getName().equals(fnName) && (entry.getKind() == IndexSymbolEntry.KIND_JS_EXPORT || entry.getKind() == IndexSymbolEntry.KIND_JS_GLOBAL)) {
                                    String sig = IndexSymbolEntry.extractSignature(entry.getDetail());
                                    if (sig.isEmpty()) sig = signatures.getOrDefault(fnName, "()");
                                    String docSummary = entry.getDocSummary();
                                    String updatedDetail = IndexSymbolEntry.formatDetail(sig, shapeTag, docSummary);
                                    entries.set(e, new IndexSymbolEntry(entry.getKey(), entry.getName(), entry.getKind(), entry.getFlags(), entry.getFileId(), entry.getLine(), updatedDetail, docSummary));
                                }
                            }
                        }
                    }
                }
            }
        }

        // 4. Classes & TypeScript interfaces / types
        Map<String, List<CompletionItem>> classes = fileClassMembers.get(pathKey);
        if (classes != null) {
            for (Map.Entry<String, List<CompletionItem>> entry : classes.entrySet()) {
                String className = entry.getKey();
                if (className == null || className.isEmpty()) continue;

                boolean isTsType = false;
                for (int i = 1; i < tree.nodeCount; i++) {
                    if ((tree.nodeType[i] == JsSyntaxTree.N_INTERFACE || tree.nodeType[i] == JsSyntaxTree.N_TYPE_ALIAS) && className.equals(tree.nodeName[i])) {
                        isTsType = true;
                        String tsKey = SymbolKey.tsType(relPath, className);
                        byte flags = exportedNames.contains(className) ? IndexSymbolEntry.FLAG_EXPORTED : IndexSymbolEntry.FLAG_NONE;
                        String docSummary = docSummaries.get(className);
                        String packedDetail = (docSummary != null && !docSummary.isEmpty())
                                ? IndexSymbolEntry.formatDetail("interface", null, docSummary)
                                : "interface";
                        entries.add(new IndexSymbolEntry(tsKey, className, IndexSymbolEntry.KIND_TS_TYPE, flags, fileId, computeLineNumber(content, tree.nodeStart[i]), packedDetail, docSummary));
                        break;
                    }
                }

                for (CompletionItem member : entry.getValue()) {
                    String memberName = member.getLabel();
                    if (memberName == null || memberName.isEmpty()) continue;

                    if (!isTsType) {
                        String legacyKey = SymbolKey.jsClassMember(className, memberName);
                        entries.add(new IndexSymbolEntry(legacyKey, memberName, IndexSymbolEntry.KIND_JS_CLASS_MEMBER, IndexSymbolEntry.FLAG_NONE, fileId, 1, member.getDetail()));
                    }

                    String memberKey = SymbolKey.jsMember(relPath, className, memberName);
                    entries.add(new IndexSymbolEntry(memberKey, memberName, IndexSymbolEntry.KIND_JS_MEMBER, IndexSymbolEntry.FLAG_NONE, fileId, 1, member.getDetail()));
                }
            }
        }
    }

    private void indexJsFile(File file) {
        indexJsFile(file, null, null, 0);
    }

    private void scanModuleExports(String content, List<CompletionItem> exports, Map<String, String> signatures, Set<String> seen, File file) {
        int idx = content.indexOf("module.exports");
        if (idx < 0) return;
        int eq = content.indexOf('=', idx + 14);
        if (eq < 0) return;
        int p = eq + 1;
        while (p < content.length() && Character.isWhitespace(content.charAt(p))) p++;
        if (p < content.length() && content.charAt(p) == '{') {
            int close = content.indexOf('}', p + 1);
            if (close > p) {
                String inner = content.substring(p + 1, close);
                for (String part : inner.split(",")) {
                    String name = part.trim();
                    int commentIdx = name.indexOf("//");
                    if (commentIdx >= 0) name = name.substring(0, commentIdx).trim();
                    if (name.isEmpty()) continue;

                    int colon = name.indexOf(':');
                    int paren = name.indexOf('(');
                    if (colon > 0 && (paren < 0 || colon < paren)) {
                        name = name.substring(0, colon).trim();
                    } else if (paren > 0) {
                        name = name.substring(0, paren).trim();
                    }
                    name = stripQuotes(name).trim();
                    if (isValidJsIdentifier(name) && seen.add(name)) {
                        String sig = signatures.getOrDefault(name, "");
                        exports.add(new CompletionItem(name + sig, name, "module.exports", CompletionItem.Type.VALUE, 0));
                    }
                }
            }
        } else {
            int start = p;
            while (p < content.length() && (Character.isLetterOrDigit(content.charAt(p)) || content.charAt(p) == '_' || content.charAt(p) == '$')) {
                p++;
            }
            String name = (p > start) ? content.substring(start, p) : null;
            if (name == null || name.isEmpty()) {
                String fileName = file.getName();
                int dot = fileName.lastIndexOf('.');
                name = (dot > 0) ? fileName.substring(0, dot) : fileName;
            }
            if (!name.isEmpty() && isValidJsIdentifier(name) && seen.add(name)) {
                exports.add(new CompletionItem(name, name, "module.exports", CompletionItem.Type.VALUE, 0));
            }
        }
    }

    private void indexClassMembersFromTree(File file, JsSyntaxTree tree) {
        Map<String, List<CompletionItem>> fileClasses = new HashMap<>();

        for (int i = 1; i < tree.nodeCount; i++) {
            int nodeType = tree.nodeType[i];
            if (nodeType == JsSyntaxTree.N_CLASS_DECL || nodeType == JsSyntaxTree.N_INTERFACE || nodeType == JsSyntaxTree.N_ENUM || nodeType == JsSyntaxTree.N_TYPE_ALIAS) {
                String className = tree.nodeName[i];
                if (className == null || className.isEmpty()) continue;

                List<CompletionItem> members = new ArrayList<>();
                Set<String> seen = new HashSet<>();

                int child = tree.nodeChild[i];
                while (child != 0) {
                    int cType = tree.nodeType[child];
                    String name = tree.nodeName[child];
                    if (name != null && !name.isEmpty() && !seen.contains(name) && !isIgnoredProp(name)
                            && (isValidJsIdentifier(name) || "constructor".equals(name))) {
                        if (cType == JsSyntaxTree.N_METHOD || cType == JsSyntaxTree.N_GETTER || cType == JsSyntaxTree.N_SETTER) {
                            seen.add(name);
                            members.add(new CompletionItem(name, name + "(|)", className + " method", CompletionItem.Type.FUNCTION, 0));
                        } else if (cType == JsSyntaxTree.N_PROPERTY) {
                            seen.add(name);
                            members.add(new CompletionItem(name, name, className + " property", CompletionItem.Type.VALUE, 0));
                        }
                    }
                    child = tree.nodeSibling[child];
                }

                if (nodeType == JsSyntaxTree.N_TYPE_ALIAS && tree.nodeTypeAnn[i] != null) {
                    Map<String, String> propMap = JsAutoCompleteEngine.extractObjectTypePropertyMap(tree.nodeTypeAnn[i]);
                    for (Map.Entry<String, String> entry : propMap.entrySet()) {
                        String pName = entry.getKey();
                        String pType = entry.getValue();
                        if (pName != null && !pName.isEmpty() && isValidJsIdentifier(pName) && seen.add(pName)) {
                            boolean isMethod = pType.startsWith("(") || pType.contains("=>");
                            String insert = isMethod ? pName + "(|)" : pName;
                            CompletionItem.Type type = isMethod ? CompletionItem.Type.FUNCTION : CompletionItem.Type.VALUE;
                            members.add(new CompletionItem(pName, insert, className + " property", type, 0));
                        }
                    }
                }

                String[] shapes = tree.shapeTable.get(i);
                if (shapes != null) {
                    for (String key : shapes) {
                        if (key != null && !key.isEmpty() && !seen.contains(key) && !isIgnoredProp(key)
                                && isValidJsIdentifier(key)) {
                            seen.add(key);
                            members.add(new CompletionItem(key, key, className + " property", CompletionItem.Type.VALUE, 0));
                        }
                    }
                }

                fileClasses.put(className, members);
            }
        }

        try {
            fileClassMembers.put(file.getCanonicalPath(), fileClasses);
            classMembers.putAll(fileClasses);
        } catch (Exception e) {
            fileClassMembers.put(file.getAbsolutePath(), fileClasses);
            classMembers.putAll(fileClasses);
        }
    }

    private void loadCachedSymbolsIntoMemory() {
        if (segmentedStore == null) return;
        Set<String> classNames = new HashSet<>();
        Set<String> cssIds = new HashSet<>();
        Set<String> htmlIds = new HashSet<>();
        Set<String> htmlClasses = new HashSet<>();

        List<IndexSymbolEntry> cachedClasses = segmentedStore.query(SegmentSearchQuery.prefix(SymbolKey.PREFIX_CSS_CLASS, 0));
        for (IndexSymbolEntry e : cachedClasses) {
            classNames.add(e.getName());
        }
        List<IndexSymbolEntry> cachedScopedClasses = segmentedStore.query(SegmentSearchQuery.prefix(SymbolKey.PREFIX_CSS_CLASS_SCOPED, 0));
        for (IndexSymbolEntry e : cachedScopedClasses) {
            classNames.add(e.getName());
            htmlClasses.add(e.getName());
        }
        List<IndexSymbolEntry> cachedCssIds = segmentedStore.query(SegmentSearchQuery.prefix(SymbolKey.PREFIX_CSS_ID, 0));
        for (IndexSymbolEntry e : cachedCssIds) {
            cssIds.add(e.getName());
        }
        List<IndexSymbolEntry> cachedHtmlIds = segmentedStore.query(SegmentSearchQuery.prefix(SymbolKey.PREFIX_HTML_ID, 0));
        for (IndexSymbolEntry e : cachedHtmlIds) {
            htmlIds.add(e.getName());
        }

        List<IndexSymbolEntry> cachedExports = segmentedStore.query(SegmentSearchQuery.prefix(SymbolKey.PREFIX_JS_EXPORT, 0));
        Map<String, List<CompletionItem>> exportsMap = new HashMap<>();
        for (IndexSymbolEntry e : cachedExports) {
            String key = e.getKey();
            if (key != null && key.startsWith(SymbolKey.PREFIX_JS_EXPORT)) {
                int hashIdx = key.indexOf('#');
                if (hashIdx > SymbolKey.PREFIX_JS_EXPORT.length()) {
                    String relPath = key.substring(SymbolKey.PREFIX_JS_EXPORT.length(), hashIdx);
                    File file = new File(projectRoot != null ? projectRoot : "", relPath);
                    String absPath = file.getAbsolutePath();
                    String name = e.getName();
                    CompletionItem item = new CompletionItem(name, name, e.getDetail(), CompletionItem.Type.VALUE, 0);
                    List<CompletionItem> list = exportsMap.computeIfAbsent(absPath, k -> new ArrayList<>());
                    list.add(item);
                    try {
                        String canonPath = file.getCanonicalPath();
                        if (!canonPath.equals(absPath)) {
                            List<CompletionItem> cList = exportsMap.computeIfAbsent(canonPath, k -> new ArrayList<>());
                            cList.add(item);
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
        }

        List<IndexSymbolEntry> cachedMembers = segmentedStore.query(SegmentSearchQuery.prefix(SymbolKey.PREFIX_JS_CLASS, 0));
        Map<String, List<CompletionItem>> classMembersMap = new HashMap<>();
        for (IndexSymbolEntry e : cachedMembers) {
            String key = e.getKey();
            if (key != null && key.startsWith(SymbolKey.PREFIX_JS_CLASS)) {
                int dotIdx = key.indexOf('.');
                if (dotIdx > SymbolKey.PREFIX_JS_CLASS.length()) {
                    String className = key.substring(SymbolKey.PREFIX_JS_CLASS.length(), dotIdx);
                    String memberName = e.getName();
                    boolean isMethod = e.getDetail() != null && e.getDetail().contains("method");
                    String insert = isMethod ? memberName + "(|)" : memberName;
                    CompletionItem.Type type = isMethod ? CompletionItem.Type.FUNCTION : CompletionItem.Type.VALUE;
                    CompletionItem item = new CompletionItem(memberName, insert, e.getDetail(), type, 0);
                    List<CompletionItem> list = classMembersMap.computeIfAbsent(className, k -> new ArrayList<>());
                    list.add(item);
                }
            }
        }

        List<CompletionItem> newCssClasses = new ArrayList<>(classNames.size());
        for (String c : classNames) {
            newCssClasses.add(new CompletionItem(c, c, "CSS Class", CompletionItem.Type.CSS_VALUE, 0));
        }
        List<CompletionItem> newCssIds = new ArrayList<>(cssIds.size());
        for (String id : cssIds) {
            newCssIds.add(new CompletionItem(id, id, "CSS ID", CompletionItem.Type.CSS_VALUE, 0));
        }
        List<CompletionItem> newHtmlIds = new ArrayList<>(htmlIds.size());
        for (String id : htmlIds) {
            newHtmlIds.add(new CompletionItem(id, id, "HTML ID", CompletionItem.Type.VALUE, 0));
        }
        List<CompletionItem> newHtmlClasses = new ArrayList<>(htmlClasses.size());
        for (String c : htmlClasses) {
            newHtmlClasses.add(new CompletionItem(c, c, "HTML Class", CompletionItem.Type.VALUE, 0));
        }

        this.cssClassItems = Collections.unmodifiableList(newCssClasses);
        this.cssIdItems = Collections.unmodifiableList(newCssIds);
        this.htmlIdItems = Collections.unmodifiableList(newHtmlIds);
        this.htmlClassItems = Collections.unmodifiableList(newHtmlClasses);

        jsFileExports.clear();
        jsFileExports.putAll(exportsMap);
        classMembers.clear();
        classMembers.putAll(classMembersMap);

        if (projectRoot != null) {
            IndexCatalog cat = segmentedStore.getCatalog();
            if (cat != null) {
                for (String rel : cat.getTrackedFiles()) {
                    File f = new File(projectRoot, rel);
                    IndexCatalog.FileFingerprint fp = cat.getFingerprint(rel);
                    int fileId = fp != null ? fp.fileId : cat.getOrAssignFileId(rel);
                    invertedIndex.getOrCreateFileId(f.getAbsolutePath());
                }
            }
            for (IndexSymbolEntry e : cachedClasses) {
                invertedIndex.indexSymbol(e.getName(), e.getFileId(), (e.getLine() << 16), e.getKind());
            }
            for (IndexSymbolEntry e : cachedScopedClasses) {
                invertedIndex.indexSymbol(e.getName(), e.getFileId(), (e.getLine() << 16), e.getKind());
            }
            for (IndexSymbolEntry e : cachedCssIds) {
                invertedIndex.indexSymbol(e.getName(), e.getFileId(), (e.getLine() << 16), e.getKind());
            }
            for (IndexSymbolEntry e : cachedHtmlIds) {
                invertedIndex.indexSymbol(e.getName(), e.getFileId(), (e.getLine() << 16), e.getKind());
            }
            for (IndexSymbolEntry e : cachedExports) {
                invertedIndex.indexSymbol(e.getName(), e.getFileId(), (e.getLine() << 16), e.getKind());
            }
            for (IndexSymbolEntry e : cachedMembers) {
                invertedIndex.indexSymbol(e.getName(), e.getFileId(), (e.getLine() << 16), e.getKind());
            }
        }

        if (projectRoot != null) {
            File rootDir = new File(projectRoot);
            boolean cached = TypeDefinitionIndexer.loadCachedDependencySymbols(rootDir);
            if (!cached) {
                TypeDefinitionIndexer.indexAllDependencies(rootDir);
            }
        }
    }

    private void rebuildInMemorySelectorLists() {
        Set<String> allClasses = new LinkedHashSet<>();
        for (Set<String> set : fileCssClasses.values()) {
            if (set != null) {
                allClasses.addAll(set);
            }
        }
        List<CompletionItem> newCssClasses = new ArrayList<>(allClasses.size());
        for (String c : allClasses) {
            newCssClasses.add(new CompletionItem(c, c, "CSS Class", CompletionItem.Type.CSS_VALUE, 0));
        }

        Set<String> allCssIds = new LinkedHashSet<>();
        for (Set<String> set : fileCssIds.values()) {
            if (set != null) {
                allCssIds.addAll(set);
            }
        }
        List<CompletionItem> newCssIds = new ArrayList<>(allCssIds.size());
        for (String id : allCssIds) {
            newCssIds.add(new CompletionItem(id, id, "CSS ID", CompletionItem.Type.CSS_VALUE, 0));
        }

        Set<String> allHtmlIds = new LinkedHashSet<>();
        for (Set<String> set : fileHtmlIds.values()) {
            if (set != null) {
                allHtmlIds.addAll(set);
            }
        }
        List<CompletionItem> newHtmlIds = new ArrayList<>(allHtmlIds.size());
        for (String id : allHtmlIds) {
            newHtmlIds.add(new CompletionItem(id, id, "HTML ID", CompletionItem.Type.VALUE, 0));
        }

        Set<String> allHtmlClasses = new LinkedHashSet<>();
        for (Set<String> set : fileHtmlClasses.values()) {
            if (set != null) {
                allHtmlClasses.addAll(set);
            }
        }
        List<CompletionItem> newHtmlClasses = new ArrayList<>(allHtmlClasses.size());
        for (String c : allHtmlClasses) {
            newHtmlClasses.add(new CompletionItem(c, c, "HTML Class", CompletionItem.Type.VALUE, 0));
        }

        Map<String, String> allCssVars = new LinkedHashMap<>();
        for (Map<String, String> map : fileCssVariables.values()) {
            if (map != null) {
                allCssVars.putAll(map);
            }
        }
        List<CompletionItem> newCssVars = new ArrayList<>(allCssVars.size());
        for (Map.Entry<String, String> v : allCssVars.entrySet()) {
            String val = v.getValue();
            String detail = (val != null && !val.isEmpty()) ? val : "CSS Variable";
            newCssVars.add(new CompletionItem(v.getKey(), v.getKey(), detail, CompletionItem.Type.CSS_PROPERTY, 0));
        }

        this.cssClassItems = Collections.unmodifiableList(newCssClasses);
        this.cssIdItems = Collections.unmodifiableList(newCssIds);
        this.htmlIdItems = Collections.unmodifiableList(newHtmlIds);
        this.htmlClassItems = Collections.unmodifiableList(newHtmlClasses);
        this.cssVariableItems = Collections.unmodifiableList(newCssVars);
    }

    public void ensureDependencyLoaded(File currentFile, String packageName) {
        if (packageName == null || packageName.isEmpty()) return;
        if (dependencyMembers.containsKey(packageName) || dependencyExports.containsKey(packageName)) {
            return;
        }
        File root = (currentFile != null) ? getProjectRoot(currentFile) : (projectRoot != null ? new File(projectRoot) : null);
        if (root != null) {
            TypeDefinitionIndexer.indexDependency(root, packageName);
        }
    }

    // -------------------------------------------------------------------------
    // Lexical & AST Extraction Helpers
    // -------------------------------------------------------------------------

    public static boolean isValidCssClassName(String name) {
        if (name == null || name.isEmpty()) return false;
        char first = name.charAt(0);
        if (Character.isDigit(first)) return false;
        if (first == '-') {
            if (name.length() == 1 || Character.isDigit(name.charAt(1))) return false;
        }
        if (name.endsWith("-")) return false;
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            if (ch != '_' && ch != '-' && !Character.isLetterOrDigit(ch) && ch < 128) return false;
        }
        return !isKnownUnitOrExtension(name);
    }

    public static boolean isValidCssId(String name) {
        if (name == null || name.isEmpty()) return false;
        char first = name.charAt(0);
        if (Character.isDigit(first)) return false;
        if (first == '-') {
            if (name.length() == 1 || Character.isDigit(name.charAt(1))) return false;
        }
        if (name.endsWith("-")) return false;
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            if (ch != '_' && ch != '-' && !Character.isLetterOrDigit(ch) && ch < 128) return false;
        }
        int len = name.length();
        if (len == 3 || len == 4 || len == 6 || len == 8) {
            boolean allHex = true;
            for (int i = 0; i < len; i++) {
                char ch = name.charAt(i);
                if (!((ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'f') || (ch >= 'A' && ch <= 'F'))) {
                    allHex = false;
                    break;
                }
            }
            if (allHex) return false;
        }
        return !isKnownUnitOrExtension(name);
    }

    public static boolean isValidHtmlId(String name) {
        if (name == null || name.isEmpty()) return false;
        if (name.startsWith("#")) {
            name = name.substring(1).trim();
            if (name.isEmpty()) return false;
        }
        for (int i = 0; i < name.length(); i++) {
            if (Character.isWhitespace(name.charAt(i))) return false;
        }
        int len = name.length();
        if (len == 3 || len == 4 || len == 6 || len == 8) {
            boolean allHex = true;
            for (int i = 0; i < len; i++) {
                char ch = name.charAt(i);
                if (!((ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'f') || (ch >= 'A' && ch <= 'F'))) {
                    allHex = false;
                    break;
                }
            }
            if (allHex) return false;
        }
        return true;
    }

    public static boolean isValidJsIdentifier(String name) {
        if (name == null || name.isEmpty()) return false;
        char first = name.charAt(0);
        if (!Character.isJavaIdentifierStart(first) && first != '$') return false;
        for (int i = 1; i < name.length(); i++) {
            char ch = name.charAt(i);
            if (!Character.isJavaIdentifierPart(ch) && ch != '$') return false;
        }
        return !isJsReservedWord(name);
    }

    public static boolean isJsReservedWord(String word) {
        if (word == null) return false;
        switch (word) {
            case "break": case "case": case "catch": case "class": case "const": case "continue":
            case "debugger": case "default": case "delete": case "do": case "else": case "export":
            case "extends": case "finally": case "for": case "function": case "if": case "import":
            case "in": case "instanceof": case "new": case "return": case "super": case "switch":
            case "this": case "throw": case "try": case "typeof": case "var": case "void":
            case "while": case "with": case "yield": case "let": case "static": case "enum":
            case "await": case "null": case "true": case "false": case "undefined": case "NaN":
            case "Infinity":
                return true;
            default:
                return false;
        }
    }

    public static boolean isKnownUnitOrExtension(String name) {
        if (name == null || name.length() > 5) return false;
        String lower = name.toLowerCase(Locale.US);
        switch (lower) {
            case "px": case "cm": case "mm": case "q": case "in": case "pt": case "pc":
            case "em": case "rem": case "ex": case "ch": case "cap": case "ic": case "lh":
            case "rlh": case "vh": case "vw": case "vi": case "vb": case "vmin": case "vmax":
            case "dvh": case "dvw": case "dvi": case "dvb": case "lvh": case "lvw": case "lvi":
            case "lvb": case "svh": case "svw": case "svi": case "svb": case "cqw": case "cqh":
            case "cqi": case "cqb": case "cqmin": case "cqmax": case "deg": case "grad":
            case "rad": case "turn": case "s": case "ms": case "hz": case "khz": case "dpi":
            case "dpcm": case "dppx": case "fr":
            case "png": case "jpg": case "jpeg": case "gif": case "svg": case "webp":
            case "css": case "scss": case "less": case "html": case "htm": case "js":
            case "jsx": case "ts": case "tsx": case "mjs": case "cjs": case "json":
                return true;
            default:
                return false;
        }
    }

    private static boolean isIgnoredProp(String name) {
        return "constructor".equals(name) || "prototype".equals(name) || "function".equals(name);
    }

    public static String stripQuotes(String str) {
        if (str == null || str.length() < 2) return str != null ? str : "";
        char first = str.charAt(0);
        char last = str.charAt(str.length() - 1);
        if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
            return str.substring(1, str.length() - 1);
        }
        return str;
    }

    public static void extractCssClassesAndIds(String selector, Set<String> classNames, Set<String> cssIds) {
        if (selector == null || selector.isEmpty()) return;
        String trimmed = selector.trim();
        if (trimmed.startsWith("@")) return;

        int len = selector.length();
        int i = 0;
        int bracketDepth = 0;

        while (i < len) {
            char c = selector.charAt(i);
            if (c == '"' || c == '\'') {
                char quote = c;
                i++;
                while (i < len && selector.charAt(i) != quote) {
                    if (selector.charAt(i) == '\\') i++;
                    i++;
                }
                if (i < len) i++;
                continue;
            }
            if (c == '[') {
                bracketDepth++;
                i++;
                continue;
            } else if (c == ']') {
                if (bracketDepth > 0) bracketDepth--;
                i++;
                continue;
            }
            if (bracketDepth > 0) {
                i++;
                continue;
            }

            if (c == '.' || c == '#') {
                boolean isClass = (c == '.');
                i++;
                int start = i;
                while (i < len) {
                    char ch = selector.charAt(i);
                    if (ch == '_' || ch == '-' || Character.isLetterOrDigit(ch) || ch >= 128) {
                        i++;
                    } else {
                        break;
                    }
                }
                if (i > start) {
                    String name = selector.substring(start, i);
                    if (i < len && selector.charAt(i) == '[' && name.endsWith("-")) {
                        name = name.substring(0, name.length() - 1);
                    }
                    if (isClass) {
                        if (isValidCssClassName(name)) {
                            classNames.add(name);
                        }
                    } else {
                        if (isValidCssId(name)) {
                            cssIds.add(name);
                        }
                    }
                }
            } else {
                i++;
            }
        }
    }

    public static void extractSelectorsFromCssText(String cssContent, Set<String> classNames, Set<String> cssIds) {
        extractSelectorsFromCssText(cssContent, classNames, cssIds, null);
    }

    public static void extractSelectorsFromCssText(String cssContent, Set<String> classNames, Set<String> cssIds, Map<String, String> cssVars) {
        if (cssContent == null || cssContent.isEmpty()) return;
        try {
            CssTokenStream stream = CssLexer.tokenize(cssContent);
            CssSyntaxTree tree = CssParser.parse(stream, cssContent);
            for (int i = 1; i < tree.nodeCount; i++) {
                if (tree.nodeType[i] == CssSyntaxTree.N_SELECTOR) {
                    int parent = tree.nodeParent[i];
                    if (parent > 0 && tree.nodeType[parent] == CssSyntaxTree.N_AT_RULE) {
                        continue;
                    }
                    String sel = tree.nodeName[i];
                    if (sel != null && !sel.isEmpty() && !sel.startsWith("@")) {
                        extractCssClassesAndIds(sel, classNames, cssIds);
                    }
                } else if (tree.nodeType[i] == CssSyntaxTree.N_PROPERTY && cssVars != null) {
                    String propName = tree.nodeName[i];
                    if (propName != null && propName.startsWith("--")) {
                        String valText = "";
                        int sib = tree.nodeSibling[i];
                        if (sib > 0 && sib < tree.nodeCount && tree.nodeType[sib] == CssSyntaxTree.N_VALUE) {
                            valText = tree.nodeValue[sib] != null ? tree.nodeValue[sib].trim() : "";
                        }
                        cssVars.put(propName, valText);
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    public static void extractEmbeddedStyleSymbolsFromText(String html, Set<String> targetClasses, Set<String> targetIds, Map<String, String> targetVars) {
        if (html == null || !html.contains("<style")) return;
        int len = html.length();
        int p = 0;
        while (p < len) {
            int styleStart = html.indexOf("<style", p);
            if (styleStart == -1) break;
            int tagClose = html.indexOf('>', styleStart);
            if (tagClose == -1) break;
            int styleEnd = html.indexOf("</style>", tagClose);
            if (styleEnd == -1) styleEnd = len;
            String css = html.substring(tagClose + 1, styleEnd);
            extractSelectorsFromCssText(css, targetClasses, targetIds, targetVars);
            p = styleEnd + 8;
        }
    }

    public static List<File> extractCssImports(String cssContent, File baseFile) {
        if (cssContent == null || cssContent.isEmpty() || !cssContent.contains("@import")) {
            return Collections.emptyList();
        }
        List<File> result = new ArrayList<>();
        File parentDir = baseFile != null ? baseFile.getParentFile() : null;
        int len = cssContent.length();
        int p = 0;
        while (p < len) {
            int importIdx = indexOfIgnoreCaseStatic(cssContent, "@import", p);
            if (importIdx == -1) break;
            int after = importIdx + 7;
            while (after < len && Character.isWhitespace(cssContent.charAt(after))) after++;
            if (after >= len) break;

            int endIdx = cssContent.indexOf(';', after);
            if (endIdx == -1) endIdx = len;

            String statement = cssContent.substring(after, endIdx).trim();
            String importTarget = null;
            if (statement.startsWith("url(") && statement.endsWith(")")) {
                importTarget = stripQuotes(statement.substring(4, statement.length() - 1).trim());
            } else if ((statement.startsWith("\"") && statement.endsWith("\""))
                    || (statement.startsWith("'") && statement.endsWith("'"))) {
                importTarget = stripQuotes(statement);
            }

            if (importTarget != null && !importTarget.isEmpty() && !importTarget.startsWith("http://")
                    && !importTarget.startsWith("https://") && !importTarget.startsWith("//")) {
                File target = new File(parentDir, importTarget);
                if (target.exists()) {
                    result.add(target);
                }
            }
            p = endIdx + 1;
        }
        return result;
    }

    public static List<File> extractJsImports(String jsContent, File baseFile) {
        if (jsContent == null || jsContent.isEmpty() || (!jsContent.contains("import") && !jsContent.contains("require"))) {
            return Collections.emptyList();
        }
        List<File> result = new ArrayList<>();
        File parentDir = baseFile != null ? baseFile.getParentFile() : null;
        if (parentDir == null) return result;

        Pattern p = Pattern.compile("(?:import\\s+(?:.*?from\\s+)?|require\\s*\\()\\s*['\"]([^'\"]+)['\"]");
        Matcher m = p.matcher(jsContent);
        while (m.find()) {
            String path = m.group(1);
            if (path == null || path.trim().isEmpty()) continue;
            path = path.trim();
            if (path.startsWith("http://") || path.startsWith("https://") || path.startsWith("//")
                    || path.startsWith("data:") || path.startsWith("#")) {
                continue;
            }

            File resolved = null;
            if (path.startsWith("/")) {
                File root = getProjectRoot(baseFile);
                resolved = resolveJsCandidate(root != null ? root : parentDir, path.substring(1));
            } else if (path.startsWith("./") || path.startsWith("../")) {
                resolved = resolveJsCandidate(parentDir, path);
            }
            if (resolved != null) {
                try {
                    resolved = resolved.getCanonicalFile();
                } catch (Exception e) {
                    resolved = resolved.getAbsoluteFile();
                }
                WorkspaceIndexService service = getInstance();
                if (resolved.exists() || (service != null && service.hasDocument(resolved))) {
                    result.add(resolved);
                }
            }
        }
        return result;
    }

    private static File resolveJsCandidate(File baseDir, String relPath) {
        WorkspaceIndexService service = getInstance();
        File f = new File(baseDir, relPath);
        File fCanon = f;
        try { fCanon = f.getCanonicalFile(); } catch (Exception ignored) {}
        if (f.exists() || fCanon.exists() || (service != null && (service.hasDocument(f) || service.hasDocument(fCanon)))) return fCanon;

        File fJs = new File(baseDir, relPath + ".js");
        File fJsCanon = fJs;
        try { fJsCanon = fJs.getCanonicalFile(); } catch (Exception ignored) {}
        if (fJs.exists() || fJsCanon.exists() || (service != null && (service.hasDocument(fJs) || service.hasDocument(fJsCanon)))) return fJsCanon;

        File fTs = new File(baseDir, relPath + ".ts");
        File fTsCanon = fTs;
        try { fTsCanon = fTs.getCanonicalFile(); } catch (Exception ignored) {}
        if (fTs.exists() || fTsCanon.exists() || (service != null && (service.hasDocument(fTs) || service.hasDocument(fTsCanon)))) return fTsCanon;

        return fCanon;
    }

    public static void extractSymbolsFromJsTree(JsSyntaxTree tree, Map<String, CompletionItem> result, String origin) {
        if (tree == null) return;
        Map<String, String> signatures = new HashMap<>();
        for (int i = 1; i < tree.nodeCount; i++) {
            int type = tree.nodeType[i];
            if (type == JsSyntaxTree.N_FUNC_DECL || type == JsSyntaxTree.N_ARROW_FUNC) {
                String name = tree.nodeName[i];
                if (name != null && !name.isEmpty() && isValidJsIdentifier(name)) {
                    StringBuilder sig = new StringBuilder("(");
                    boolean first = true;
                    int child = tree.nodeChild[i];
                    while (child != 0) {
                        if (tree.nodeType[child] == JsSyntaxTree.N_PARAM) {
                            if (!first) sig.append(", ");
                            sig.append(tree.nodeName[child] != null ? tree.nodeName[child] : "arg");
                            first = false;
                        }
                        child = tree.nodeSibling[child];
                    }
                    sig.append(")");
                    signatures.put(name, sig.toString());
                }
            }
        }

        for (int i = 1; i < tree.nodeCount; i++) {
            int parent = tree.nodeParent[i];
            if (parent != 0 && tree.nodeType[parent] != JsSyntaxTree.N_EXPORT) {
                continue;
            }
            int type = tree.nodeType[i];
            String name = tree.nodeName[i];
            if (name == null || name.isEmpty() || !isValidJsIdentifier(name)) {
                continue;
            }

            if (type == JsSyntaxTree.N_FUNC_DECL) {
                addOrMergeJsSymbol(result, name, name, name, origin, CompletionItem.Type.FUNCTION);
            } else if (type == JsSyntaxTree.N_VAR_DECL) {
                if (signatures.containsKey(name)) {
                    addOrMergeJsSymbol(result, name, name, name, origin, CompletionItem.Type.FUNCTION);
                } else {
                    addOrMergeJsSymbol(result, name, name, name, origin, CompletionItem.Type.VALUE);
                }
            } else if (type == JsSyntaxTree.N_CLASS_DECL) {
                addOrMergeJsSymbol(result, name, name, name, origin, CompletionItem.Type.KEYWORD);
            }
        }

        try {
            JsExportTable exportTable = JsExportTable.build(tree, origin);
            for (int e = 0; e < exportTable.count; e++) {
                String expName = exportTable.exportName[e];
                if (expName != null && isValidJsIdentifier(expName)) {
                    if (signatures.containsKey(expName)) {
                        addOrMergeJsSymbol(result, expName, expName, expName, origin, CompletionItem.Type.FUNCTION);
                    } else {
                        addOrMergeJsSymbol(result, expName, expName, expName, origin, CompletionItem.Type.VALUE);
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    public static void extractSymbolsFromJsText(String jsContent, Map<String, CompletionItem> result, String origin) {
        if (jsContent == null || jsContent.trim().isEmpty()) return;
        try {
            TokenStream stream = JsLexer.tokenize(jsContent);
            JsSyntaxTree tree = JsParser.parseTopLevel(jsContent, stream);
            if (tree != null) {
                extractSymbolsFromJsTree(tree, result, origin);
            }
        } catch (Exception ignored) {
        }
    }

    public static void extractEmbeddedScriptSymbolsFromText(String html, Map<String, CompletionItem> targetSymbols, String origin) {
        if (html == null || !html.contains("<script")) return;
        int len = html.length();
        int p = 0;
        while (p < len) {
            if (html.startsWith("<!--", p)) {
                int end = html.indexOf("-->", p + 4);
                p = (end == -1) ? len : end + 3;
                continue;
            }
            if (p + 7 < len && html.charAt(p) == '<' &&
                    (html.charAt(p + 1) == 's' || html.charAt(p + 1) == 'S') &&
                    (html.charAt(p + 2) == 'c' || html.charAt(p + 2) == 'C') &&
                    (html.charAt(p + 3) == 'r' || html.charAt(p + 3) == 'R') &&
                    (html.charAt(p + 4) == 'i' || html.charAt(p + 4) == 'I') &&
                    (html.charAt(p + 5) == 'p' || html.charAt(p + 5) == 'P') &&
                    (html.charAt(p + 6) == 't' || html.charAt(p + 6) == 'T') &&
                    (Character.isWhitespace(html.charAt(p + 7)) || html.charAt(p + 7) == '/' || html.charAt(p + 7) == '>')) {

                int tagEnd = html.indexOf('>', p + 7);
                if (tagEnd == -1) break;
                String tag = html.substring(p, tagEnd);
                String lowerTag = tag.toLowerCase(Locale.US);
                if (!lowerTag.contains("src=") && !isModuleScriptTag(lowerTag)) {
                    int contentStart = tagEnd + 1;
                    int closeIdx = indexOfIgnoreCaseStatic(html, "</script", contentStart);
                    if (closeIdx > contentStart) {
                        String js = html.substring(contentStart, closeIdx);
                        extractSymbolsFromJsText(js, targetSymbols, origin);
                    }
                }
                p = tagEnd + 1;
                continue;
            }
            p++;
        }
    }

    private static boolean isModuleScriptTag(String lowerTag) {
        if (lowerTag == null) return false;
        int typeIdx = lowerTag.indexOf("type");
        while (typeIdx >= 0) {
            boolean leftOk = typeIdx == 0 || Character.isWhitespace(lowerTag.charAt(typeIdx - 1));
            int afterName = typeIdx + 4;
            if (leftOk && afterName < lowerTag.length()) {
                int p = afterName;
                while (p < lowerTag.length() && Character.isWhitespace(lowerTag.charAt(p))) p++;
                if (p < lowerTag.length() && lowerTag.charAt(p) == '=') {
                    p++;
                    while (p < lowerTag.length() && Character.isWhitespace(lowerTag.charAt(p))) p++;
                    if (p < lowerTag.length() && (lowerTag.charAt(p) == '"' || lowerTag.charAt(p) == '\'')) p++;
                    return lowerTag.regionMatches(p, "module", 0, 6);
                }
            }
            typeIdx = lowerTag.indexOf("type", typeIdx + 4);
        }
        return false;
    }

    public static void addOrMergeJsSymbol(Map<String, CompletionItem> result, String key, String label, String insertText, String origin, CompletionItem.Type type) {
        if (key == null || key.isEmpty() || !isValidJsIdentifier(key)) return;
        CompletionItem existing = result.get(key);
        if (existing != null) {
            String existingOrigin = existing.getDetail();
            if (existingOrigin != null && origin != null && !existingOrigin.contains(origin)) {
                existing.setDetail(existingOrigin + ", " + origin);
            }
        } else {
            result.put(key, new CompletionItem(label, insertText, origin != null ? origin : "JavaScript", type, 0));
        }
    }

    public static int indexOfIgnoreCaseStatic(String haystack, String needle, int from) {
        if (haystack == null || needle == null) return -1;
        int hLen = haystack.length();
        int nLen = needle.length();
        if (from >= hLen || nLen == 0) return -1;
        for (int i = Math.max(0, from); i <= hLen - nLen; i++) {
            boolean match = true;
            for (int j = 0; j < nLen; j++) {
                if (Character.toLowerCase(haystack.charAt(i + j)) != Character.toLowerCase(needle.charAt(j))) {
                    match = false;
                    break;
                }
            }
            if (match) return i;
        }
        return -1;
    }

    // -------------------------------------------------------------------------
    // Export Reference Record
    // -------------------------------------------------------------------------

    public static final class ExportRef {
        public final String name;
        public final String sourceUri;

        public ExportRef(String name, String sourceUri) {
            this.name = name;
            this.sourceUri = sourceUri;
        }
    }
}
