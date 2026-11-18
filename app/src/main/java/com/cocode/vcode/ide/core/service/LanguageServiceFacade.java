package com.cocode.vcode.ide.core.service;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import android.content.Context;

import com.cocode.vcode.ide.core.extension.LanguageExtensionRegistry;
import com.cocode.vcode.ide.core.extension.LanguageModule;
import com.cocode.vcode.ide.core.extension.LanguageServiceProviderRegistry;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.HoverInfo;
import com.cocode.vcode.ide.core.lsp.LspCallback;
import com.cocode.vcode.ide.core.lsp.LspClientManager;
import com.cocode.vcode.ide.core.lsp.LspCompletionConverter;
import com.cocode.vcode.ide.core.lsp.LspCompletionItem;
import com.cocode.vcode.ide.core.lsp.LspDocument;
import com.cocode.vcode.ide.core.lsp.LspDocumentManager;
import com.cocode.vcode.ide.core.lsp.LspLocation;
import com.cocode.vcode.ide.core.lsp.LspServer;
import com.cocode.vcode.ide.core.lsp.LspSignatureHelp;
import com.cocode.vcode.ide.core.lsp.UriNormalizer;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService;
import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.lsp.model.ClientCapabilities;
import com.cocode.vcode.ide.core.lsp.model.CodeAction;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DocumentSymbol;
import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
import com.cocode.vcode.ide.core.lsp.model.FormattingOptions;
import com.cocode.vcode.ide.core.provider.DocumentSymbolProvider;
import com.cocode.vcode.ide.core.provider.FoldingRangeProvider;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.model.TextDocumentContentChangeEvent;
import com.cocode.vcode.ide.core.lsp.model.TextDocumentIdentifier;
import com.cocode.vcode.ide.core.lsp.model.TextDocumentItem;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;
import com.cocode.vcode.ide.core.lsp.model.VersionedTextDocumentIdentifier;
import com.cocode.vcode.ide.core.diagnostic.DiagnosticCollector;
import com.cocode.vcode.ide.core.diagnostic.DiagnosticEngine;
import com.cocode.vcode.ide.core.diagnostic.DiagnosticLane;
import com.cocode.vcode.ide.core.diagnostic.DiagnosticRuleRegistry;
import com.cocode.vcode.ide.core.language.js.ParseResult;
import com.cocode.vcode.ide.core.lsp.model.CodeActionKind;
import com.cocode.vcode.ide.core.lsp.model.WorkspaceEdit;
import com.cocode.vcode.ide.core.hover.CssHoverProvider;
import com.cocode.vcode.ide.core.hover.HtmlHoverProvider;
import com.cocode.vcode.ide.core.hover.JsonHoverProvider;
import com.cocode.vcode.ide.core.lsp.index.InvertedSymbolIndex;
import com.cocode.vcode.ide.core.lsp.servers.HtmlEmbeddedProjector;
import com.cocode.vcode.ide.core.lsp.servers.JsSignatureParser;
import androidx.annotation.StringRes;
import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.VCodeApplication;
import com.cocode.vcode.ide.core.lsp.resolution.BundlerResolutionProfile;
import com.cocode.vcode.ide.core.lsp.servers.JsSymbolRenamer;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem;
import com.cocode.vcode.ide.core.vfs.VirtualFile;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.cocode.vcode.ide.core.language.SyntaxParser;
import com.cocode.vcode.ide.core.language.TextSource;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;

/**
 * Unified facade coordinating language intelligence operations between editor views
 * and underlying language provider modules. Enforces strict thread routing and document synchronization.
 */
public final class LanguageServiceFacade {

    private static volatile LanguageServiceFacade sInstance;

    private final DocumentStore documentStore;
    private final Scheduler scheduler;
    private final LanguageExtensionRegistry extensionRegistry;
    private final Map<String, List<Diagnostic>> activeDiagnostics = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, VersionedParseResult> astCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, DocumentStore.EditDiff> lastEditDiffs = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, SyntaxParser> activeParsers = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Object> astLocks = new ConcurrentHashMap<>();
    private volatile ClientCapabilities capabilities;

    private LanguageServiceFacade() {
        this(DocumentStore.getInstance(), Scheduler.getInstance(), LanguageExtensionRegistry.getInstance());
    }

    LanguageServiceFacade(@NonNull DocumentStore documentStore,
                          @NonNull Scheduler scheduler,
                          @NonNull LanguageExtensionRegistry extensionRegistry) {
        this.documentStore = documentStore;
        this.scheduler = scheduler;
        this.extensionRegistry = extensionRegistry;
    }

    @NonNull
    public static LanguageServiceFacade getInstance() {
        if (sInstance == null) {
            synchronized (LanguageServiceFacade.class) {
                if (sInstance == null) {
                    sInstance = new LanguageServiceFacade();
                }
            }
        }
        return sInstance;
    }

    // -------------------------------------------------------------------------
    // Lifecycle Operations
    // -------------------------------------------------------------------------

    /**
     * Initializes the language service facade with client capabilities.
     */
    public void initialize(@Nullable ClientCapabilities capabilities) {
        this.capabilities = capabilities;
    }

    /**
     * Shuts down all language service state, flushes caches, and aborts pending work.
     */
    public void shutdown() {
        scheduler.cancelAll();
        documentStore.clear();
        activeDiagnostics.clear();
        DiagnosticEngine.clearAllLaneCaches();
        for (VersionedParseResult vpr : astCache.values()) {
            if (vpr.parseResult != null) {
                try {
                    vpr.parseResult.close();
                } catch (Throwable ignored) {
                }
            }
        }
        astCache.clear();
        lastEditDiffs.clear();
        astLocks.clear();
        for (SyntaxParser p : activeParsers.values()) {
            try {
                p.close();
            } catch (Throwable ignored) {
            }
        }
        activeParsers.clear();
        LspClientManager.getInstance().shutdownAll();
    }

    /**
     * Sets the Android application context for underlying language and VFS services.
     */
    public void setApplicationContext(@NonNull Context context) {
        LspClientManager.getInstance().setApplicationContext(context);
        com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem.getInstance().setApplicationContext(context);
    }

    /**
     * Checks if language services are registered or available for the specified language.
     */
    public boolean hasLanguageSupport(@NonNull String languageId) {
        return extensionRegistry.getModule(languageId) != null
                || LspClientManager.getInstance().hasServerForLanguage(languageId);
    }

    /**
     * Retrieves trigger characters for autocomplete for the specified language.
     */
    @Nullable
    public String getTriggerCharacters(@NonNull String languageId) {
        LspServer server = LspClientManager.getInstance().getServer(languageId);
        return (server != null) ? server.getTriggerCharacters() : null;
    }

    /**
     * Notifies the facade that a document was opened in the editor.
     */
    public void didOpen(@NonNull String uri,
                        @Nullable String languageId,
                        int version,
                        @Nullable CharSequence text) {
        TextSnapshot snapshot = documentStore.openDocument(uri, languageId, version, text);

        scheduler.runOnCpu(() -> {
            try {
                LanguageServiceProviderRegistry.DocumentSyncProvider sync =
                        extensionRegistry.getProviderRegistry().getDocumentSyncProvider(snapshot.getLanguageId());
                if (sync != null) {
                    sync.didOpen(snapshot);
                } else {
                    LspClientManager.getInstance().didOpen(new TextDocumentItem(
                            snapshot.getUri(),
                            snapshot.getLanguageId(),
                            snapshot.getVersion(),
                            snapshot.getText()
                    ));
                }
            } catch (Throwable ignored) {
            }
        });
    }

    /**
     * Dispatches an incremental edit to the document buffer and updates language servers.
     */
    public void didChange(@NonNull String uri,
                          int version,
                          @Nullable LspRange range,
                          int rangeLength,
                          @Nullable String newText) {
        DocumentStore.EditDiff diff = documentStore.applyChange(uri, version, range, rangeLength, newText);
        String canonical = DocumentStore.canonicalize(uri);
        if (canonical != null) {
            lastEditDiffs.put(canonical, diff);
        }
        TextSnapshot snapshot = documentStore.getSnapshot(uri);
        if (snapshot == null) return;

        scheduler.runOnCpu(() -> {
            try {
                LanguageServiceProviderRegistry.DocumentSyncProvider sync =
                        extensionRegistry.getProviderRegistry().getDocumentSyncProvider(snapshot.getLanguageId());
                if (sync != null) {
                    sync.didChange(snapshot, diff);
                } else {
                    VersionedTextDocumentIdentifier docId =
                            new VersionedTextDocumentIdentifier(snapshot.getUri(), snapshot.getVersion());
                    List<TextDocumentContentChangeEvent> changes = Collections.singletonList(
                            new TextDocumentContentChangeEvent(snapshot.getText())
                    );
                    LspClientManager.getInstance().didChange(docId, changes, snapshot.getLanguageId(), snapshot.getText());
                }
            } catch (Throwable ignored) {
            }
        });
    }

    /**
     * Dispatches a point-in-time lazy {@link Content.ContentSnapshot} buffer change to
     * {@link DocumentStore}, invalidates any stale entry in the AST cache, and schedules
     * a non-blocking live buffer update on {@link WorkspaceIndexService}.
     *
     * @param uri document URI or filesystem path
     * @param languageId LSP language identifier, or null to auto-resolve from URI
     * @param version document version stamp
     * @param snapshot point-in-time line snapshot captured from editor content
     */
    public void didChange(@NonNull String uri,
                          @Nullable String languageId,
                          int version,
                          @NonNull Content.ContentSnapshot snapshot) {
        String normalizedUri = UriNormalizer.normalize(uri);
        if (normalizedUri == null) {
            normalizedUri = uri;
        }

        TextSnapshot existing = documentStore.getSnapshot(normalizedUri);
        String lang = (languageId != null && !languageId.isEmpty())
                ? languageId
                : (existing != null ? existing.getLanguageId() : resolveLanguageId(normalizedUri));

        if (existing == null || ("plaintext".equals(existing.getLanguageId()) && !"plaintext".equals(lang))) {
            documentStore.openDocument(normalizedUri, lang, version, snapshot);
        } else {
            documentStore.applyChange(normalizedUri, version, snapshot);
        }

        String canonicalKey = DocumentStore.canonicalize(normalizedUri);
        if (canonicalKey != null) {
            invalidateAstCacheEntry(canonicalKey);
        }

        final String finalUri = normalizedUri;
        scheduler.runOnCpu(() -> {
            try {
                TextSnapshot currentSnapshot = documentStore.getSnapshot(finalUri);
                if (currentSnapshot != null) {
                    LspDocument doc = currentSnapshot.toLspDocument();
                    doc.getText(); // Materialize text on background CPU worker for indexer
                    WorkspaceIndexService.getInstance().updateDocument(doc);
                }
            } catch (Throwable ignored) {
            }
        });
    }

    /**
     * Backward-compatible overload for callers/tests that pass raw String text.
     */
    public void didChange(@NonNull String uri,
                          @Nullable String text,
                          int version) {
        String normalizedUri = UriNormalizer.normalize(uri);
        if (normalizedUri == null) {
            normalizedUri = uri;
        }

        TextSnapshot existing = documentStore.getSnapshot(normalizedUri);
        String lang = (existing != null) ? existing.getLanguageId() : resolveLanguageId(normalizedUri);

        if (existing == null || ("plaintext".equals(existing.getLanguageId()) && !"plaintext".equals(lang))) {
            documentStore.openDocument(normalizedUri, lang, version, text != null ? text : "");
        } else {
            documentStore.applyChange(normalizedUri, version, null, 0, text != null ? text : "");
        }

        String canonicalKey = DocumentStore.canonicalize(normalizedUri);
        if (canonicalKey != null) {
            invalidateAstCacheEntry(canonicalKey);
        }

        final String finalUri = normalizedUri;
        scheduler.runOnCpu(() -> {
            try {
                TextSnapshot currentSnapshot = documentStore.getSnapshot(finalUri);
                if (currentSnapshot != null) {
                    LspDocument doc = currentSnapshot.toLspDocument();
                    doc.getText(); // Materialize text on background CPU worker for indexer
                    WorkspaceIndexService.getInstance().updateDocument(doc);
                }
            } catch (Throwable ignored) {
            }
        });
    }

    private void invalidateAstCacheEntry(@NonNull String canonicalKey) {
        astLocks.remove(canonicalKey);
        VersionedParseResult removed = astCache.remove(canonicalKey);
        if (removed != null && removed.parseResult != null) {
            try {
                removed.parseResult.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Notifies the facade that an active document was closed.
     */
    public void didClose(@NonNull String uri) {
        documentStore.closeDocument(uri);
        String key = DocumentStore.canonicalize(uri);
        DiagnosticEngine.clearLaneCache(uri);
        if (key != null) {
            activeDiagnostics.remove(key);
            lastEditDiffs.remove(key);
            invalidateAstCacheEntry(key);
        }
        WorkspaceIndexService.getInstance().closeDocument(uri);
        scheduler.runOnCpu(() -> {
            try {
                String langId = resolveLanguageId(uri);
                LanguageServiceProviderRegistry.DocumentSyncProvider sync =
                        extensionRegistry.getProviderRegistry().getDocumentSyncProvider(langId);
                if (sync != null) {
                    sync.didClose(uri);
                } else {
                    LspClientManager.getInstance().didClose(new TextDocumentIdentifier(uri), langId);
                }
            } catch (Throwable ignored) {
            }
        });
    }

    /**
     * Notifies the language engine and underlying language servers that a document was saved to disk.
     *
     * @param uri        canonical document URI or file path
     * @param languageId optional LSP language identifier
     */
    public void didSave(@NonNull String uri, @Nullable String languageId) {
        final String langId = (languageId != null && !languageId.isEmpty()) ? languageId : resolveLanguageId(uri);
        com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService.getInstance().onFileSaved(uri);
        scheduler.runOnCpu(() -> {
            try {
                TextSnapshot snapshot = resolveSnapshot(uri);
                LanguageServiceProviderRegistry.DocumentSyncProvider sync =
                        extensionRegistry.getProviderRegistry().getDocumentSyncProvider(langId);
                if (sync != null && snapshot != null) {
                    sync.didSave(snapshot);
                } else {
                    LspClientManager.getInstance().didSave(new TextDocumentIdentifier(uri), langId);
                }
            } catch (Throwable ignored) {
            }
        });
    }

    private String resolveLanguageId(@NonNull String uri) {
        LanguageModule mod = extensionRegistry.getModuleForUri(uri);
        return mod != null ? mod.getLanguageId() : "plaintext";
    }

    // -------------------------------------------------------------------------
    // Unified AST Cache & Parser Operations
    // -------------------------------------------------------------------------

    /**
     * Cache entry storing an active parse result keyed by document revision.
     */
    public static final class VersionedParseResult {
        public final int version;
        public final com.cocode.vcode.ide.core.language.ParseResult parseResult;
        public final long timestamp;

        public VersionedParseResult(int version,
                                    @NonNull com.cocode.vcode.ide.core.language.ParseResult parseResult,
                                    long timestamp) {
            this.version = version;
            this.parseResult = parseResult;
            this.timestamp = timestamp;
        }

        public int getVersion() {
            return version;
        }

        @NonNull
        public com.cocode.vcode.ide.core.language.ParseResult getParseResult() {
            return parseResult;
        }

        public long getTimestamp() {
            return timestamp;
        }
    }

    /**
     * Retrieves the parsed AST snapshot for the document, computing it incrementally
     * or via full parse if stale, and caching it across downstream language providers.
     */
    @Nullable
    public com.cocode.vcode.ide.core.language.ParseResult getOrComputeParseResult(
            @NonNull String uri,
            @NonNull TextSnapshot snapshot,
            @Nullable CancellationToken token) {
        String canonicalUri = DocumentStore.canonicalize(uri);
        if (canonicalUri == null) {
            canonicalUri = uri;
        }

        VersionedParseResult cached = astCache.get(canonicalUri);
        if (cached != null && cached.version == snapshot.getVersion() && !cached.parseResult.isClosed()) {
            return cached.parseResult;
        }

        synchronized (getAstLock(canonicalUri)) {
            cached = astCache.get(canonicalUri);
            if (cached != null && cached.version == snapshot.getVersion() && !cached.parseResult.isClosed()) {
                return cached.parseResult;
            }

            if (token != null && token.isCancelled()) {
                return (cached != null && !cached.parseResult.isClosed()) ? cached.parseResult : null;
            }

            String langId = snapshot.getLanguageId();
            SyntaxParser parser = getOrCreateParser(langId);
            if (parser == null) {
                return null;
            }

            com.cocode.vcode.ide.core.language.ParseResult oldResult =
                    (cached != null && !cached.parseResult.isClosed()) ? cached.parseResult : null;
            DocumentStore.EditDiff editDiff = lastEditDiffs.remove(canonicalUri);

            TextSource source = TextSource.from(snapshot);
            com.cocode.vcode.ide.core.language.ParseResult newResult;

            boolean canParseIncrementally = oldResult != null
                    && oldResult.getNativeTreeHandle() != 0L
                    && editDiff != null
                    && cached != null
                    && (cached.version + 1 == snapshot.getVersion());

            if (canParseIncrementally) {
                newResult = parser.parseIncremental(source, editDiff, oldResult, token);
            } else {
                newResult = parser.parse(source, oldResult, token);
            }

            if (token != null && token.isCancelled()) {
                if (newResult != null && newResult != oldResult) {
                    newResult.close();
                }
                return (oldResult != null && !oldResult.isClosed()) ? oldResult : null;
            }

            if (newResult != null) {
                VersionedParseResult newEntry = new VersionedParseResult(snapshot.getVersion(), newResult, System.currentTimeMillis());
                VersionedParseResult prev = astCache.put(canonicalUri, newEntry);
                if (prev != null && prev.parseResult != newResult && prev.parseResult != oldResult) {
                    try {
                        prev.parseResult.close();
                    } catch (Throwable ignored) {
                    }
                }
                if (oldResult != null && oldResult != newResult) {
                    try {
                        oldResult.close();
                    } catch (Throwable ignored) {
                    }
                }
                return newResult;
            }

            return oldResult;
        }
    }

    /**
     * Returns the cached parse result for the given URI without triggering a re-parse,
     * or null if not yet parsed or outdated.
     */
    @Nullable
    public com.cocode.vcode.ide.core.language.ParseResult getParseResult(@Nullable String uri) {
        return getCachedParseResult(uri);
    }

    @Nullable
    public com.cocode.vcode.ide.core.language.ParseResult getCachedParseResult(@Nullable String uri) {
        String canonicalUri = DocumentStore.canonicalize(uri);
        if (canonicalUri == null) return null;
        VersionedParseResult cached = astCache.get(canonicalUri);
        return (cached != null && !cached.parseResult.isClosed()) ? cached.parseResult : null;
    }

    private Object getAstLock(String canonicalUri) {
        return astLocks.computeIfAbsent(canonicalUri, k -> new Object());
    }

    private SyntaxParser getOrCreateParser(@NonNull String languageId) {
        String key = languageId.toLowerCase(Locale.ROOT).trim();
        return activeParsers.computeIfAbsent(key, k -> {
            LanguageServiceProviderRegistry.ParserProvider provider =
                    extensionRegistry.getProviderRegistry().getParserProvider(k);
            if (provider == null) {
                LanguageModule mod = extensionRegistry.getModule(k);
                if (mod != null) {
                    provider = mod::createParser;
                }
            }
            return (provider != null) ? provider.createParser() : new com.cocode.vcode.ide.core.language.JavaSyntaxParser(k);
        });
    }

    /**
     * Caches active diagnostics for the given document URI.
     */
    public void setActiveDiagnostics(@NonNull String uri, @Nullable List<Diagnostic> diagnostics) {
        String key = DocumentStore.canonicalize(uri);
        if (key == null) return;
        if (diagnostics == null || diagnostics.isEmpty()) {
            activeDiagnostics.remove(key);
        } else {
            activeDiagnostics.put(key, Collections.unmodifiableList(new ArrayList<>(diagnostics)));
        }
    }

    /**
     * Retrieves the cached active diagnostics for the given document URI.
     */
    @NonNull
    public List<Diagnostic> getActiveDiagnostics(@NonNull String uri) {
        String key = DocumentStore.canonicalize(uri);
        if (key == null) return Collections.emptyList();
        List<Diagnostic> list = activeDiagnostics.get(key);
        return list != null ? list : Collections.emptyList();
    }

    // -------------------------------------------------------------------------
    // Language Feature Requests
    // -------------------------------------------------------------------------

    /**
     * Requests autocomplete suggestions at the given position.
     */
    public void requestCompletion(@NonNull String uri,
                                  @NonNull LspPosition pos,
                                  @Nullable CancellationToken token,
                                  @NonNull Callback<List<CompletionItem>> cb) {
        scheduler.runOnCpu(() -> {
            try {
                if (token != null && token.isCancelled()) return;
                TextSnapshot snapshot = resolveSnapshot(uri);
                if (snapshot == null) {
                    deliverResult(cb, Collections.emptyList());
                    return;
                }

                LanguageServiceProviderRegistry.CompletionProvider provider =
                        resolveCompletionProvider(snapshot, uri);

                if (provider != null) {
                    List<CompletionItem> items = provider.provideCompletion(snapshot, pos, token);
                    if (token != null && token.isCancelled()) return;
                    deliverResult(cb, items != null ? items : Collections.emptyList());
                } else {
                    deliverResult(cb, Collections.emptyList());
                }
            } catch (Throwable t) {
                deliverError(cb, t.getMessage());
            }
        });
    }

    /**
     * Requests autocomplete items adapted to {@link LspCompletionItem} for backward compatibility.
     */
    public void requestCompletionItems(@NonNull String uri,
                                       @NonNull LspPosition pos,
                                       @Nullable CancellationToken token,
                                       @NonNull Callback<List<LspCompletionItem>> cb) {
        requestCompletion(uri, pos, token, new Callback<List<CompletionItem>>() {
            @Override
            public void onResult(@Nullable List<CompletionItem> result) {
                if (result == null || result.isEmpty()) {
                    cb.onResult(Collections.emptyList());
                    return;
                }
                TextSnapshot snapshot = resolveSnapshot(uri);
                LspDocument doc = snapshot != null ? snapshot.toLspDocument() : null;
                com.cocode.vcode.ide.core.lsp.LspPosition legPos =
                        new com.cocode.vcode.ide.core.lsp.LspPosition(pos.line, pos.character);
                cb.onResult(LspCompletionConverter.fromModelItems(result, doc, legPos, false));
            }

            @Override
            public void onError(@Nullable String errorMessage) {
                cb.onError(errorMessage);
            }
        });
    }

    /**
     * Requests diagnostics (errors and warnings) for the specified document.
     * Executes both fast syntax and slow semantic lanes using {@link DiagnosticRuleRegistry}
     * and stores each lane into its dedicated slot before merging.
     */
    public void requestDiagnostics(@NonNull String uri,
                                   @Nullable CancellationToken token,
                                   @NonNull Callback<List<Diagnostic>> cb) {
        scheduler.runOnDiagnostic(() -> {
            try {
                if (token != null && token.isCancelled()) return;
                TextSnapshot snapshot = resolveSnapshot(uri);
                if (snapshot == null) {
                    deliverResult(cb, Collections.emptyList());
                    return;
                }

                VirtualFile vFile = resolveVirtualFile(uri);
                ParseResult parse = parseForDiagnostics(uri, vFile, snapshot, token);
                if (parse == null || (token != null && token.isCancelled())) return;

                File fallbackFile = resolveFallbackFile(uri, vFile);
                List<Problem> fastProblems = collectFastProblems(snapshot, vFile, fallbackFile, parse, token);
                if (token != null && token.isCancelled()) return;

                List<Problem> slowProblems = collectSlowProblems(snapshot, vFile, fallbackFile, parse, token);
                if (token != null && token.isCancelled()) return;

                DiagnosticEngine.updateFastLane(uri, fastProblems, token);
                List<Problem> mergedProblems = DiagnosticEngine.updateSlowLane(uri, slowProblems, token);
                if (token != null && token.isCancelled()) return;
                List<Diagnostic> mergedDiags = DiagnosticCollector.toDiagnostics(mergedProblems);
                setActiveDiagnostics(uri, mergedDiags);
                deliverResult(cb, mergedDiags);
            } catch (Throwable t) {
                deliverError(cb, t.getMessage());
            }
        });
    }

    /**
     * Requests fast-lane diagnostics (syntax errors) and merges them with any cached slow-lane
     * diagnostics for the document URI so fast edits never wipe out semantic diagnostics.
     */
    public void requestFastDiagnostics(@NonNull String uri,
                                       @Nullable CancellationToken token,
                                       @NonNull Callback<List<Diagnostic>> cb) {
        requestFastProblems(uri, token, new Callback<List<Problem>>() {
            @Override
            public void onResult(@Nullable List<Problem> result) {
                cb.onResult(DiagnosticCollector.toDiagnostics(result));
            }

            @Override
            public void onError(@Nullable String errorMessage) {
                cb.onError(errorMessage);
            }
        });
    }

    /**
     * Requests slow-lane diagnostics (semantic validation) and merges them with any cached
     * fast-lane syntax errors for the document URI so slow passes never wipe out fast errors.
     */
    public void requestSlowDiagnostics(@NonNull String uri,
                                       @Nullable CancellationToken token,
                                       @NonNull Callback<List<Diagnostic>> cb) {
        requestSlowProblems(uri, token, new Callback<List<Problem>>() {
            @Override
            public void onResult(@Nullable List<Problem> result) {
                cb.onResult(DiagnosticCollector.toDiagnostics(result));
            }

            @Override
            public void onError(@Nullable String errorMessage) {
                cb.onError(errorMessage);
            }
        });
    }

    /**
     * Requests fast-lane {@link Problem} entries (100 ms debounce path), updates the fast-lane cache
     * slot, and immediately delivers the merged {@code fastLaneCache + slowLaneCache} list.
     */
    public void requestFastProblems(@NonNull String uri,
                                    @Nullable CancellationToken token,
                                    @NonNull Callback<List<Problem>> cb) {
        scheduler.runOnDiagnostic(() -> {
            try {
                if (token != null && token.isCancelled()) return;
                TextSnapshot snapshot = resolveSnapshot(uri);
                if (snapshot == null) {
                    deliverResult(cb, Collections.emptyList());
                    return;
                }

                VirtualFile vFile = resolveVirtualFile(uri);
                ParseResult parse = parseForDiagnostics(uri, vFile, snapshot, token);
                if (parse == null || (token != null && token.isCancelled())) return;

                File fallbackFile = resolveFallbackFile(uri, vFile);
                List<Problem> fastProblems = collectFastProblems(snapshot, vFile, fallbackFile, parse, token);
                if (token != null && token.isCancelled()) return;

                List<Problem> mergedProblems = DiagnosticEngine.updateFastLane(uri, fastProblems, token);
                if (token != null && token.isCancelled()) return;
                setActiveDiagnostics(uri, DiagnosticCollector.toDiagnostics(mergedProblems));
                deliverResult(cb, mergedProblems);
            } catch (Throwable t) {
                deliverError(cb, t.getMessage());
            }
        });
    }

    /**
     * Requests slow-lane {@link Problem} entries (300 ms debounce path), updates the slow-lane cache
     * slot, and immediately delivers the merged {@code fastLaneCache + slowLaneCache} list.
     */
    public void requestSlowProblems(@NonNull String uri,
                                    @Nullable CancellationToken token,
                                    @NonNull Callback<List<Problem>> cb) {
        scheduler.runOnDiagnostic(() -> {
            try {
                if (token != null && token.isCancelled()) return;
                TextSnapshot snapshot = resolveSnapshot(uri);
                if (snapshot == null) {
                    deliverResult(cb, Collections.emptyList());
                    return;
                }

                VirtualFile vFile = resolveVirtualFile(uri);
                ParseResult parse = parseForDiagnostics(uri, vFile, snapshot, token);
                if (parse == null || (token != null && token.isCancelled())) return;

                File fallbackFile = resolveFallbackFile(uri, vFile);
                List<Problem> slowProblems = collectSlowProblems(snapshot, vFile, fallbackFile, parse, token);
                if (token != null && token.isCancelled()) return;

                List<Problem> mergedProblems = DiagnosticEngine.updateSlowLane(uri, slowProblems, token);
                if (token != null && token.isCancelled()) return;
                setActiveDiagnostics(uri, DiagnosticCollector.toDiagnostics(mergedProblems));
                deliverResult(cb, mergedProblems);
            } catch (Throwable t) {
                deliverError(cb, t.getMessage());
            }
        });
    }

    /**
     * Requests diagnostic problems mapped to legacy {@link Problem} representations for the editor view.
     */
    public void requestProblems(@NonNull String uri,
                                @Nullable CancellationToken token,
                                @NonNull Callback<List<Problem>> cb) {
        scheduler.runOnDiagnostic(() -> {
            try {
                if (token != null && token.isCancelled()) return;
                TextSnapshot snapshot = resolveSnapshot(uri);
                if (snapshot == null) {
                    deliverResult(cb, Collections.emptyList());
                    return;
                }

                VirtualFile vFile = resolveVirtualFile(uri);
                ParseResult parse = parseForDiagnostics(uri, vFile, snapshot, token);
                if (parse == null || (token != null && token.isCancelled())) return;

                File fallbackFile = resolveFallbackFile(uri, vFile);
                List<Problem> fastProblems = collectFastProblems(snapshot, vFile, fallbackFile, parse, token);
                if (token != null && token.isCancelled()) return;

                List<Problem> slowProblems = collectSlowProblems(snapshot, vFile, fallbackFile, parse, token);
                if (token != null && token.isCancelled()) return;

                DiagnosticEngine.updateFastLane(uri, fastProblems, token);
                List<Problem> mergedProblems = DiagnosticEngine.updateSlowLane(uri, slowProblems, token);
                if (token != null && token.isCancelled()) return;
                setActiveDiagnostics(uri, DiagnosticCollector.toDiagnostics(mergedProblems));
                deliverResult(cb, mergedProblems);
            } catch (Throwable t) {
                deliverError(cb, t.getMessage());
            }
        });
    }

    @NonNull
    private VirtualFile resolveVirtualFile(@NonNull String uri) {
        VirtualFile vFile = DefaultVirtualFileSystem.getInstance().findFile(uri);
        return vFile != null ? vFile : VirtualFile.fromPath(uri);
    }

    @NonNull
    private File resolveFallbackFile(@NonNull String uri, @NonNull VirtualFile vFile) {
        File javaFile = vFile.toJavaFile();
        if (javaFile != null) {
            return javaFile;
        }
        String normalized = DiagnosticCollector.normalizeUriKey(uri);
        return new File(normalized != null ? normalized : uri);
    }

    @Nullable
    private ParseResult parseForDiagnostics(@NonNull String uri,
                                            @NonNull VirtualFile vFile,
                                            @NonNull TextSnapshot snapshot,
                                            @Nullable CancellationToken token) {
        com.cocode.vcode.ide.core.language.ParseResult pr = getOrComputeParseResult(uri, snapshot, token);
        if (token != null && token.isCancelled()) {
            return null;
        }
        JsSyntaxTree existingTree = (pr != null && !pr.isClosed() && pr.getSyntaxTree() instanceof JsSyntaxTree)
                ? (JsSyntaxTree) pr.getSyntaxTree() : null;
        return DiagnosticRuleRegistry.getInstance().parseDocument(
                vFile, snapshot.getText(), snapshot.getLanguageId(), existingTree);
    }

    @NonNull
    private List<Problem> collectFastProblems(@NonNull TextSnapshot snapshot,
                                              @NonNull VirtualFile vFile,
                                              @NonNull File fallbackFile,
                                              @NonNull ParseResult parse,
                                              @Nullable CancellationToken token) {
        DiagnosticCollector collector = new DiagnosticCollector();
        DiagnosticRuleRegistry.getInstance().runRules(
                snapshot.getLanguageId(), DiagnosticLane.FAST, vFile, parse, collector, token);
        if (token != null && token.isCancelled()) {
            return Collections.emptyList();
        }
        List<Problem> fastProblems = new ArrayList<>(
                DiagnosticCollector.toProblems(collector.getDiagnostics(), fallbackFile));

        FileType resolvedType = resolveFileTypeForDiagnostics(snapshot.getLanguageId(), vFile);
        List<Problem> syntacticFallback = DiagnosticEngine.runSyntacticLint(fallbackFile, snapshot.getText(), resolvedType);
        if (!syntacticFallback.isEmpty()) {
            Set<Integer> coveredLines = new HashSet<>(fastProblems.size());
            for (Problem existing : fastProblems) {
                coveredLines.add(existing.getLine());
            }
            for (Problem p : syntacticFallback) {
                if (p != null && !coveredLines.contains(p.getLine())) {
                    fastProblems.add(p);
                }
            }
        }
        return fastProblems;
    }

    @NonNull
    private List<Problem> collectSlowProblems(@NonNull TextSnapshot snapshot,
                                              @NonNull VirtualFile vFile,
                                              @NonNull File fallbackFile,
                                              @NonNull ParseResult parse,
                                              @Nullable CancellationToken token) {
        DiagnosticCollector collector = new DiagnosticCollector();
        DiagnosticRuleRegistry.getInstance().runRules(
                snapshot.getLanguageId(), DiagnosticLane.SLOW, vFile, parse, collector, token);
        if (token != null && token.isCancelled()) {
            return Collections.emptyList();
        }

        LanguageServiceProviderRegistry.DiagnosticProvider diagProvider =
                extensionRegistry.getProviderRegistry().getDiagnosticProvider(snapshot.getLanguageId());
        if (diagProvider != null) {
            List<Diagnostic> serverDiags = diagProvider.provideDiagnostics(snapshot, token);
            if (serverDiags != null && !serverDiags.isEmpty()) {
                Set<Diagnostic> existing = new HashSet<>(collector.getDiagnostics());
                for (Diagnostic d : serverDiags) {
                    if (d != null && existing.add(d)) {
                        collector.report(d);
                    }
                }
            }
        }
        return DiagnosticCollector.toProblems(collector.getDiagnostics(), fallbackFile);
    }

    @NonNull
    private FileType resolveFileTypeForDiagnostics(@Nullable String languageId, @NonNull VirtualFile vFile) {
        FileType byName = FileType.fromFileName(vFile.getName());
        if (byName != FileType.TEXT) {
            return byName;
        }
        if (languageId == null) {
            return FileType.TEXT;
        }
        switch (languageId.toLowerCase(Locale.ROOT)) {
            case "javascript":
                return FileType.JAVASCRIPT;
            case "typescript":
                return FileType.TYPESCRIPT;
            case "html":
                return FileType.HTML;
            case "css":
                return FileType.CSS;
            case "scss":
                return FileType.SCSS;
            case "json":
                return FileType.JSON;
            case "markdown":
                return FileType.MARKDOWN;
            default:
                return FileType.TEXT;
        }
    }

    /**
     * Requests hover documentation at the specified caret coordinate.
     * Routes directly to dedicated rich hover providers for HTML, CSS, and JSON before
     * delegating to extension providers.
     */
    public void requestHover(@NonNull String uri,
                             @NonNull LspPosition pos,
                             @Nullable CancellationToken token,
                             @NonNull Callback<HoverInfo> cb) {
        scheduler.runOnCpu(() -> {
            TextSnapshot snapshot = resolveSnapshot(uri);
            if (snapshot == null) {
                deliverResult(cb, null);
                return;
            }
            requestHoverInternal(snapshot, pos, token, cb);
        });
    }

    /**
     * Overload requesting hover info directly from a projected or virtual text snapshot.
     */
    public void requestHover(@NonNull TextSnapshot snapshot,
                             @NonNull LspPosition pos,
                             @Nullable CancellationToken token,
                             @NonNull Callback<HoverInfo> cb) {
        scheduler.runOnCpu(() -> requestHoverInternal(snapshot, pos, token, cb));
    }

    /**
     * Overload requesting hover info directly from an LSP document projection.
     */
    public void requestHover(@NonNull LspDocument doc,
                             @NonNull LspPosition pos,
                             @Nullable CancellationToken token,
                             @NonNull Callback<HoverInfo> cb) {
        TextSnapshot snapshot = new TextSnapshot(doc.uri, doc.version, doc.languageId, doc.text, doc.getOffsetIndexCache());
        requestHover(snapshot, pos, token, cb);
    }

    private void requestHoverInternal(@NonNull TextSnapshot snapshot,
                                      @NonNull LspPosition pos,
                                      @Nullable CancellationToken token,
                                      @NonNull Callback<HoverInfo> cb) {
        try {
            if (token != null && token.isCancelled()) return;

            String langId = snapshot.getLanguageId();
            if ("html".equalsIgnoreCase(langId) || snapshot.getUri().endsWith(".html") || snapshot.getUri().endsWith(".htm")) {
                HoverInfo hover = new HtmlHoverProvider().provideHover(snapshot, pos, token);
                if (hover != null) {
                    deliverResult(cb, hover);
                    return;
                }
            } else if ("css".equalsIgnoreCase(langId) || snapshot.getUri().endsWith(".css") || snapshot.getUri().endsWith(".scss")) {
                HoverInfo hover = new CssHoverProvider().provideHover(snapshot, pos, token);
                if (hover != null) {
                    deliverResult(cb, hover);
                    return;
                }
            } else if ("json".equalsIgnoreCase(langId) || snapshot.getUri().endsWith(".json") || snapshot.getUri().endsWith(".jsonc")) {
                HoverInfo hover = new JsonHoverProvider().provideHover(snapshot, pos, token);
                if (hover != null) {
                    deliverResult(cb, hover);
                    return;
                }
            }

            LanguageServiceProviderRegistry.HoverProvider provider =
                    extensionRegistry.getProviderRegistry().getHoverProvider(snapshot.getLanguageId());
            if (provider != null) {
                HoverInfo hover = provider.provideHover(snapshot, pos, token);
                if (token != null && token.isCancelled()) return;
                deliverResult(cb, hover);
            } else {
                deliverResult(cb, null);
            }
        } catch (Throwable t) {
            deliverError(cb, t.getMessage());
        }
    }

    /**
     * Requests the definition location of the symbol at the given position.
     * Executes cross-language navigation jumping from HTML class/id attributes to CSS selectors
     * and JavaScript element lookups, as well as bundler-aware module path resolution.
     */
    public void requestDefinition(@NonNull String uri,
                                  @NonNull LspPosition pos,
                                  @Nullable CancellationToken token,
                                  @NonNull Callback<LspLocation> cb) {
        scheduler.runOnCpu(() -> {
            TextSnapshot snapshot = resolveSnapshot(uri);
            if (snapshot == null) {
                deliverResult(cb, null);
                return;
            }
            requestDefinitionInternal(snapshot, pos, token, cb);
        });
    }

    /**
     * Overload requesting symbol definition directly from a projected or virtual text snapshot.
     */
    public void requestDefinition(@NonNull TextSnapshot snapshot,
                                  @NonNull LspPosition pos,
                                  @Nullable CancellationToken token,
                                  @NonNull Callback<LspLocation> cb) {
        scheduler.runOnCpu(() -> requestDefinitionInternal(snapshot, pos, token, cb));
    }

    /**
     * Overload requesting symbol definition directly from an LSP document projection.
     */
    public void requestDefinition(@NonNull LspDocument doc,
                                  @NonNull LspPosition pos,
                                  @Nullable CancellationToken token,
                                  @NonNull Callback<LspLocation> cb) {
        TextSnapshot snapshot = new TextSnapshot(doc.uri, doc.version, doc.languageId, doc.text, doc.getOffsetIndexCache());
        requestDefinition(snapshot, pos, token, cb);
    }

    private void requestDefinitionInternal(@NonNull TextSnapshot snapshot,
                                           @NonNull LspPosition pos,
                                           @Nullable CancellationToken token,
                                           @NonNull Callback<LspLocation> cb) {
        try {
            if (token != null && token.isCancelled()) return;

            LspLocation crossLoc = resolveCrossLanguageDefinition(snapshot, pos, token);
            if (crossLoc != null) {
                deliverResult(cb, crossLoc);
                return;
            }

            LspLocation importLoc = resolveImportDefinition(snapshot, pos);
            if (importLoc != null) {
                deliverResult(cb, importLoc);
                return;
            }

            LanguageServiceProviderRegistry.DefinitionProvider provider =
                    extensionRegistry.getProviderRegistry().getDefinitionProvider(snapshot.getLanguageId());
            if (provider != null) {
                LspLocation loc = provider.provideDefinition(snapshot, pos, token);
                if (token != null && token.isCancelled()) return;
                deliverResult(cb, loc);
            } else {
                deliverResult(cb, null);
            }
        } catch (Throwable t) {
            deliverError(cb, t.getMessage());
        }
    }

    /**
     * Requests all references to the symbol at the given position across project files.
     * Connects references across HTML, CSS, and JavaScript files via inverted symbol indexing and lexical AST analysis.
     */
    public void requestReferences(@NonNull String uri,
                                  @NonNull LspPosition pos,
                                  @Nullable CancellationToken token,
                                  @NonNull Callback<List<LspLocation>> cb) {
        scheduler.runOnCpu(() -> {
            TextSnapshot snapshot = resolveSnapshot(uri);
            if (snapshot == null) {
                deliverResult(cb, Collections.emptyList());
                return;
            }
            requestReferencesInternal(snapshot, pos, token, cb);
        });
    }

    /**
     * Overload requesting references directly from a projected or virtual text snapshot.
     */
    public void requestReferences(@NonNull TextSnapshot snapshot,
                                  @NonNull LspPosition pos,
                                  @Nullable CancellationToken token,
                                  @NonNull Callback<List<LspLocation>> cb) {
        scheduler.runOnCpu(() -> requestReferencesInternal(snapshot, pos, token, cb));
    }

    /**
     * Overload requesting references directly from an LSP document projection.
     */
    public void requestReferences(@NonNull LspDocument doc,
                                  @NonNull LspPosition pos,
                                  @Nullable CancellationToken token,
                                  @NonNull Callback<List<LspLocation>> cb) {
        TextSnapshot snapshot = new TextSnapshot(doc.uri, doc.version, doc.languageId, doc.text, doc.getOffsetIndexCache());
        requestReferences(snapshot, pos, token, cb);
    }

    private void requestReferencesInternal(@NonNull TextSnapshot snapshot,
                                           @NonNull LspPosition pos,
                                           @Nullable CancellationToken token,
                                           @NonNull Callback<List<LspLocation>> cb) {
        try {
            if (token != null && token.isCancelled()) return;

            List<LspLocation> crossRefs = resolveCrossLanguageReferences(snapshot, pos, token);
            if (crossRefs != null && !crossRefs.isEmpty()) {
                deliverResult(cb, crossRefs);
                return;
            }

            LanguageServiceProviderRegistry.ReferencesProvider provider =
                    extensionRegistry.getProviderRegistry().getReferencesProvider(snapshot.getLanguageId());
            if (provider != null) {
                List<LspLocation> refs = provider.provideReferences(snapshot, pos, token);
                if (token != null && token.isCancelled()) return;
                deliverResult(cb, refs != null ? refs : Collections.emptyList());
            } else {
                deliverResult(cb, Collections.emptyList());
            }
        } catch (Throwable t) {
            deliverError(cb, t.getMessage());
        }
    }

    /**
     * Requests signature help for function calls at the given position.
     * Evaluates function parameter lists from AST scope declarations, ECMAScript built-ins,
     * and space-padded virtual script projections.
     */
    public void requestSignatureHelp(@NonNull String uri,
                                     @NonNull LspPosition pos,
                                     @Nullable CancellationToken token,
                                     @NonNull Callback<LspSignatureHelp> cb) {
        scheduler.runOnCpu(() -> {
            try {
                if (token != null && token.isCancelled()) return;
                TextSnapshot snapshot = resolveSnapshot(uri);
                if (snapshot == null) {
                    deliverResult(cb, null);
                    return;
                }

                String langId = snapshot.getLanguageId();
                if ("html".equalsIgnoreCase(langId) || uri.endsWith(".html") || uri.endsWith(".htm")) {
                    List<HtmlEmbeddedProjector.EmbeddedRegion> regions =
                            HtmlEmbeddedProjector.findEmbeddedRegions(snapshot.getText());
                    int offset = snapshot.toOffset(pos);
                    HtmlEmbeddedProjector.EmbeddedRegion reg = HtmlEmbeddedProjector.getRegionAt(regions, offset);
                    if (reg != null && reg.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS) {
                        TextSnapshot vJs = HtmlEmbeddedProjector.createVirtualJsSnapshot(snapshot, regions);
                        if (vJs != null) {
                            com.cocode.vcode.ide.core.lsp.LspPosition legPos =
                                    new com.cocode.vcode.ide.core.lsp.LspPosition(pos.line, pos.character);
                            LspSignatureHelp help = JsSignatureParser.parse(vJs.toLspDocument(), legPos);
                            deliverResult(cb, help);
                            return;
                        }
                    }
                } else if ("javascript".equalsIgnoreCase(langId) || "typescript".equalsIgnoreCase(langId) ||
                        uri.endsWith(".js") || uri.endsWith(".ts")) {
                    com.cocode.vcode.ide.core.lsp.LspPosition legPos =
                            new com.cocode.vcode.ide.core.lsp.LspPosition(pos.line, pos.character);
                    LspSignatureHelp help = JsSignatureParser.parse(snapshot.toLspDocument(), legPos);
                    deliverResult(cb, help);
                    return;
                }

                LanguageServiceProviderRegistry.SignatureHelpProvider provider =
                        extensionRegistry.getProviderRegistry().getSignatureHelpProvider(snapshot.getLanguageId());
                if (provider != null) {
                    LspSignatureHelp help = provider.provideSignatureHelp(snapshot, pos, token);
                    if (token != null && token.isCancelled()) return;
                    deliverResult(cb, help);
                } else {
                    deliverResult(cb, null);
                }
            } catch (Throwable t) {
                deliverError(cb, t.getMessage());
            }
        });
    }

    /**
     * Requests rename candidate locations for the symbol under the caret.
     * Supports TypeScript interfaces, generic type parameters, and cross-language HTML/CSS class and id renaming.
     */
    public void requestRename(@NonNull String uri,
                              @NonNull LspPosition pos,
                              @Nullable CancellationToken token,
                              @NonNull Callback<List<LspLocation>> cb) {
        scheduler.runOnCpu(() -> {
            try {
                if (token != null && token.isCancelled()) return;
                TextSnapshot snapshot = resolveSnapshot(uri);
                if (snapshot == null) {
                    deliverResult(cb, Collections.emptyList());
                    return;
                }

                String langId = snapshot.getLanguageId();
                if ("html".equalsIgnoreCase(langId) || uri.endsWith(".html") || uri.endsWith(".htm")) {
                    List<HtmlEmbeddedProjector.EmbeddedRegion> regions =
                            HtmlEmbeddedProjector.findEmbeddedRegions(snapshot.getText());
                    int offset = snapshot.toOffset(pos);
                    HtmlEmbeddedProjector.EmbeddedRegion reg = HtmlEmbeddedProjector.getRegionAt(regions, offset);
                    if (reg != null && reg.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS) {
                        TextSnapshot vJs = HtmlEmbeddedProjector.createVirtualJsSnapshot(snapshot, regions);
                        if (vJs != null) {
                            com.cocode.vcode.ide.core.lsp.LspPosition legPos =
                                    new com.cocode.vcode.ide.core.lsp.LspPosition(pos.line, pos.character);
                            List<LspLocation> renames = JsSymbolRenamer.rename(vJs.toLspDocument(), legPos);
                            deliverResult(cb, renames != null ? renames : Collections.emptyList());
                            return;
                        }
                    }
                    List<LspLocation> crossRefs = resolveCrossLanguageReferences(snapshot, pos, token);
                    if (crossRefs != null && !crossRefs.isEmpty()) {
                        deliverResult(cb, crossRefs);
                        return;
                    }
                } else if ("javascript".equalsIgnoreCase(langId) || "typescript".equalsIgnoreCase(langId) ||
                        uri.endsWith(".js") || uri.endsWith(".ts")) {
                    com.cocode.vcode.ide.core.lsp.LspPosition legPos =
                            new com.cocode.vcode.ide.core.lsp.LspPosition(pos.line, pos.character);
                    List<LspLocation> renames = JsSymbolRenamer.rename(snapshot.toLspDocument(), legPos);
                    deliverResult(cb, renames != null ? renames : Collections.emptyList());
                    return;
                } else if ("css".equalsIgnoreCase(langId) || uri.endsWith(".css")) {
                    List<LspLocation> crossRefs = resolveCrossLanguageReferences(snapshot, pos, token);
                    if (crossRefs != null && !crossRefs.isEmpty()) {
                        deliverResult(cb, crossRefs);
                        return;
                    }
                }

                LanguageServiceProviderRegistry.RenameProvider provider =
                        extensionRegistry.getProviderRegistry().getRenameProvider(snapshot.getLanguageId());
                if (provider != null) {
                    List<LspLocation> locs = provider.provideRename(snapshot, pos, token);
                    if (token != null && token.isCancelled()) return;
                    deliverResult(cb, locs != null ? locs : Collections.emptyList());
                } else {
                    deliverResult(cb, Collections.emptyList());
                }
            } catch (Throwable t) {
                deliverError(cb, t.getMessage());
            }
        });
    }

    // -------------------------------------------------------------------------
    // Cross-Language Navigation Internals
    // -------------------------------------------------------------------------

    public static final class HtmlAttrSpan {
        public final String name;
        public final String value;
        public final int nameStart;
        public final int valueOffset;

        public HtmlAttrSpan(String name, String value, int nameStart, int valueOffset) {
            this.name = name;
            this.value = value;
            this.nameStart = nameStart;
            this.valueOffset = valueOffset;
        }
    }

    @Nullable
    public LspLocation resolveCrossLanguageDefinition(@NonNull TextSnapshot snapshot,
                                                      @NonNull LspPosition pos,
                                                      @Nullable CancellationToken token) {
        String lang = snapshot.getLanguageId();
        int offset = snapshot.toOffset(pos);
        if (offset < 0) return null;

        if ("html".equalsIgnoreCase(lang) || snapshot.getUri().endsWith(".html") || snapshot.getUri().endsWith(".htm")) {
            // 1. Check embedded regions in HTML
            List<HtmlEmbeddedProjector.EmbeddedRegion> regions =
                    HtmlEmbeddedProjector.findEmbeddedRegions(snapshot.getText());
            HtmlEmbeddedProjector.EmbeddedRegion region = HtmlEmbeddedProjector.getRegionAt(regions, offset);
            if (region != null) {
                if (region.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_CSS) {
                    TextSnapshot vCss = HtmlEmbeddedProjector.createVirtualCssSnapshot(snapshot, regions);
                    if (vCss != null) {
                        LanguageServiceProviderRegistry.DefinitionProvider cssDef =
                                extensionRegistry.getProviderRegistry().getDefinitionProvider("css");
                        if (cssDef != null) return cssDef.provideDefinition(vCss, pos, token);
                    }
                } else if (region.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS) {
                    TextSnapshot vJs = HtmlEmbeddedProjector.createVirtualJsSnapshot(snapshot, regions);
                    if (vJs != null) {
                        LanguageServiceProviderRegistry.DefinitionProvider jsDef =
                                extensionRegistry.getProviderRegistry().getDefinitionProvider("javascript");
                        if (jsDef != null) return jsDef.provideDefinition(vJs, pos, token);
                    }
                }
            }

            // 2. Check HTML attributes: class="..." or id="..."
            HtmlAttrSpan span = findHtmlAttributeAtOffset(snapshot.getText(), offset);
            if (span != null) {
                if ("class".equalsIgnoreCase(span.name)) {
                    String className = extractWordAtOffset(span.value, offset - span.valueOffset);
                    if (className != null && !className.isEmpty()) {
                        return findCssClassDefinition(className);
                    }
                } else if ("id".equalsIgnoreCase(span.name)) {
                    String idValue = span.value.trim();
                    if (!idValue.isEmpty()) {
                        LspLocation jsLoc = findJsIdDefinition(idValue);
                        if (jsLoc != null) return jsLoc;
                        return findCssIdDefinition(idValue);
                    }
                } else if ("src".equalsIgnoreCase(span.name) || "href".equalsIgnoreCase(span.name)) {
                    return resolveRelativeFileDefinition(snapshot.getUri(), span.value);
                }
            }
        }
        return null;
    }

    @Nullable
    public LspLocation findCssClassDefinition(@NonNull String className) {
        String cleanClass = className.startsWith(".") ? className.substring(1) : className;
        WorkspaceIndexService wis = WorkspaceIndexService.getInstance();
        InvertedSymbolIndex invertedIndex = wis.getInvertedIndex();

        // 1. Query candidate files from inverted index
        Set<String> candidateFiles = invertedIndex.findCandidateFiles(cleanClass);
        for (String filePath : candidateFiles) {
            if (filePath.endsWith(".css")) {
                LspLocation loc = findSelectorInFile(filePath, "." + cleanClass);
                if (loc != null) return loc;
            }
        }

        // 2. Search open documents in DocumentStore
        for (String openUri : documentStore.getOpenUris()) {
            if (openUri.endsWith(".css")) {
                TextSnapshot snap = documentStore.getSnapshot(openUri);
                if (snap != null) {
                    LspLocation loc = findSelectorInDocument(openUri, snap.getText(), "." + cleanClass);
                    if (loc != null) return loc;
                }
            }
        }

        // 3. Search all cached documents in WorkspaceIndexService
        for (LspDocument doc : wis.getDocuments()) {
            if (doc != null && doc.uri != null && doc.uri.endsWith(".css")) {
                LspLocation loc = findSelectorInDocument(doc.uri, doc.text, "." + cleanClass);
                if (loc != null) return loc;
            }
        }

        return null;
    }

    @Nullable
    public LspLocation findJsIdDefinition(@NonNull String idValue) {
        String cleanId = idValue.startsWith("#") ? idValue.substring(1) : idValue;
        String[] patterns = new String[]{
                "getElementById(\"" + cleanId + "\")",
                "getElementById('" + cleanId + "')",
                "getElementById(`" + cleanId + "`)"
        };

        WorkspaceIndexService wis = WorkspaceIndexService.getInstance();

        // 1. Search open documents
        for (String openUri : documentStore.getOpenUris()) {
            if (openUri.endsWith(".js") || openUri.endsWith(".ts")) {
                TextSnapshot snap = documentStore.getSnapshot(openUri);
                if (snap != null) {
                    LspLocation loc = findPatternsInText(openUri, snap.getText(), patterns);
                    if (loc != null) return loc;
                }
            }
        }

        // 2. Search workspace documents
        for (LspDocument doc : wis.getDocuments()) {
            if (doc != null && doc.uri != null && (doc.uri.endsWith(".js") || doc.uri.endsWith(".ts"))) {
                LspLocation loc = findPatternsInText(doc.uri, doc.text, patterns);
                if (loc != null) return loc;
            }
        }

        return null;
    }

    @Nullable
    public LspLocation findCssIdDefinition(@NonNull String idValue) {
        String cleanId = idValue.startsWith("#") ? idValue.substring(1) : idValue;
        WorkspaceIndexService wis = WorkspaceIndexService.getInstance();
        InvertedSymbolIndex invertedIndex = wis.getInvertedIndex();

        Set<String> candidateFiles = invertedIndex.findCandidateFiles(cleanId);
        for (String filePath : candidateFiles) {
            if (filePath.endsWith(".css")) {
                LspLocation loc = findSelectorInFile(filePath, "#" + cleanId);
                if (loc != null) return loc;
            }
        }

        for (String openUri : documentStore.getOpenUris()) {
            if (openUri.endsWith(".css")) {
                TextSnapshot snap = documentStore.getSnapshot(openUri);
                if (snap != null) {
                    LspLocation loc = findSelectorInDocument(openUri, snap.getText(), "#" + cleanId);
                    if (loc != null) return loc;
                }
            }
        }

        for (LspDocument doc : wis.getDocuments()) {
            if (doc != null && doc.uri != null && doc.uri.endsWith(".css")) {
                LspLocation loc = findSelectorInDocument(doc.uri, doc.text, "#" + cleanId);
                if (loc != null) return loc;
            }
        }

        return null;
    }

    @NonNull
    public List<LspLocation> resolveCrossLanguageReferences(@NonNull TextSnapshot snapshot,
                                                           @NonNull LspPosition pos,
                                                           @Nullable CancellationToken token) {
        int offset = snapshot.toOffset(pos);
        if (offset < 0) return Collections.emptyList();
        String text = snapshot.getText();
        String lang = snapshot.getLanguageId();
        List<LspLocation> results = new ArrayList<>();

        if ("html".equalsIgnoreCase(lang) || snapshot.getUri().endsWith(".html") || snapshot.getUri().endsWith(".htm")) {
            // Check embedded region
            List<HtmlEmbeddedProjector.EmbeddedRegion> regions = HtmlEmbeddedProjector.findEmbeddedRegions(text);
            HtmlEmbeddedProjector.EmbeddedRegion reg = HtmlEmbeddedProjector.getRegionAt(regions, offset);
            if (reg != null) {
                if (reg.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_CSS) {
                    TextSnapshot vCss = HtmlEmbeddedProjector.createVirtualCssSnapshot(snapshot, regions);
                    if (vCss != null) {
                        LanguageServiceProviderRegistry.ReferencesProvider cssRefs =
                                extensionRegistry.getProviderRegistry().getReferencesProvider("css");
                        if (cssRefs != null) return cssRefs.provideReferences(vCss, pos, token);
                    }
                } else if (reg.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS) {
                    TextSnapshot vJs = HtmlEmbeddedProjector.createVirtualJsSnapshot(snapshot, regions);
                    if (vJs != null) {
                        LanguageServiceProviderRegistry.ReferencesProvider jsRefs =
                                extensionRegistry.getProviderRegistry().getReferencesProvider("javascript");
                        if (jsRefs != null) return jsRefs.provideReferences(vJs, pos, token);
                    }
                }
            }

            HtmlAttrSpan span = findHtmlAttributeAtOffset(text, offset);
            if (span != null) {
                if ("class".equalsIgnoreCase(span.name)) {
                    String className = extractWordAtOffset(span.value, offset - span.valueOffset);
                    if (className != null && !className.isEmpty()) {
                        results.addAll(collectCrossLanguageReferences(className, false));
                    }
                } else if ("id".equalsIgnoreCase(span.name)) {
                    String idValue = span.value.trim();
                    if (!idValue.isEmpty()) {
                        results.addAll(collectCrossLanguageReferences(idValue, true));
                    }
                }
            }
        } else if ("css".equalsIgnoreCase(lang) || snapshot.getUri().endsWith(".css")) {
            String word = extractCssSelectorAtOffset(text, offset);
            if (word != null && !word.isEmpty()) {
                if (word.startsWith(".")) {
                    results.addAll(collectCrossLanguageReferences(word.substring(1), false));
                } else if (word.startsWith("#")) {
                    results.addAll(collectCrossLanguageReferences(word.substring(1), true));
                }
            }
        }

        return results;
    }

    @NonNull
    public List<LspLocation> collectCrossLanguageReferences(@NonNull String name, boolean isId) {
        List<LspLocation> locations = new ArrayList<>();
        String cleanName = name.startsWith(".") || name.startsWith("#") ? name.substring(1) : name;
        if (cleanName.isEmpty()) return locations;

        WorkspaceIndexService wis = WorkspaceIndexService.getInstance();
        Set<String> scannedUris = new HashSet<>();

        // 1. Scan open documents in DocumentStore
        for (String uri : documentStore.getOpenUris()) {
            TextSnapshot snap = documentStore.getSnapshot(uri);
            if (snap != null) {
                collectReferencesInText(uri, snap.getText(), cleanName, isId, locations);
                scannedUris.add(uri);
            }
        }

        // 2. Scan workspace documents
        for (LspDocument doc : wis.getDocuments()) {
            if (doc != null && doc.uri != null && !scannedUris.contains(doc.uri)) {
                collectReferencesInText(doc.uri, doc.text, cleanName, isId, locations);
                scannedUris.add(doc.uri);
            }
        }

        return locations;
    }

    private static void collectReferencesInText(String uri, String text, String name, boolean isId, List<LspLocation> out) {
        if (text == null || text.isEmpty()) return;
        int len = text.length();

        if (uri.endsWith(".html") || uri.endsWith(".htm")) {
            String term = isId ? "id=\"" + name + "\"" : name;
            int idx = text.indexOf(term);
            while (idx >= 0 && idx < len) {
                int startCol = getColumnAtOffset(text, idx);
                int line = getLineAtOffset(text, idx);
                out.add(new LspLocation(uri, new LspRange(new LspPosition(line, startCol), new LspPosition(line, startCol + term.length()))));
                idx = text.indexOf(term, idx + Math.max(1, term.length()));
            }
        } else if (uri.endsWith(".css")) {
            String selector = isId ? "#" + name : "." + name;
            int idx = text.indexOf(selector);
            while (idx >= 0 && idx < len) {
                int startCol = getColumnAtOffset(text, idx);
                int line = getLineAtOffset(text, idx);
                out.add(new LspLocation(uri, new LspRange(new LspPosition(line, startCol), new LspPosition(line, startCol + selector.length()))));
                idx = text.indexOf(selector, idx + Math.max(1, selector.length()));
            }
        } else if (uri.endsWith(".js") || uri.endsWith(".ts")) {
            String pattern = isId ? "getElementById(\"" + name + "\")" : "." + name;
            int idx = text.indexOf(pattern);
            while (idx >= 0 && idx < len) {
                int startCol = getColumnAtOffset(text, idx);
                int line = getLineAtOffset(text, idx);
                out.add(new LspLocation(uri, new LspRange(new LspPosition(line, startCol), new LspPosition(line, startCol + pattern.length()))));
                idx = text.indexOf(pattern, idx + Math.max(1, pattern.length()));
            }
        }
    }

    @Nullable
    public static HtmlAttrSpan findHtmlAttributeAtOffset(String text, int offset) {
        if (text == null || offset < 0 || offset >= text.length()) return null;

        int tagStart = text.lastIndexOf('<', offset);
        if (tagStart < 0) return null;
        int tagEnd = text.indexOf('>', tagStart);
        if (tagEnd < 0) tagEnd = text.length();
        if (offset > tagEnd) return null;

        String tagSub = text.substring(tagStart, tagEnd);
        Pattern attrPattern = Pattern.compile("([a-zA-Z0-9_-]+)\\s*=\\s*([\"'])(.*?)\\2");
        Matcher m = attrPattern.matcher(tagSub);
        while (m.find()) {
            int attrGlobalStart = tagStart + m.start();
            int attrGlobalEnd = tagStart + m.end();
            if (offset >= attrGlobalStart && offset <= attrGlobalEnd) {
                String attrName = m.group(1);
                String attrVal = m.group(3);
                int valOffset = tagStart + m.start(3);
                return new HtmlAttrSpan(attrName, attrVal, attrGlobalStart, valOffset);
            }
        }
        return null;
    }

    @Nullable
    public static String extractWordAtOffset(String text, int relativeOffset) {
        if (text == null || relativeOffset < 0 || relativeOffset > text.length()) return null;
        int s = Math.min(relativeOffset, Math.max(0, text.length() - 1));
        while (s > 0 && Character.isLetterOrDigit(text.charAt(s - 1)) || (s > 0 && (text.charAt(s - 1) == '-' || text.charAt(s - 1) == '_'))) {
            s--;
        }
        int e = Math.min(relativeOffset, text.length());
        while (e < text.length() && (Character.isLetterOrDigit(text.charAt(e)) || text.charAt(e) == '-' || text.charAt(e) == '_')) {
            e++;
        }
        if (s < e) {
            return text.substring(s, e);
        }
        return null;
    }

    @Nullable
    public static String extractCssSelectorAtOffset(String text, int offset) {
        if (text == null || offset < 0 || offset >= text.length()) return null;
        int s = offset;
        while (s > 0 && (Character.isLetterOrDigit(text.charAt(s - 1)) || text.charAt(s - 1) == '-' || text.charAt(s - 1) == '_')) {
            s--;
        }
        if (s > 0 && (text.charAt(s - 1) == '.' || text.charAt(s - 1) == '#')) {
            s--;
        }
        int e = offset;
        while (e < text.length() && (Character.isLetterOrDigit(text.charAt(e)) || text.charAt(e) == '-' || text.charAt(e) == '_')) {
            e++;
        }
        if (s < e) {
            return text.substring(s, e);
        }
        return null;
    }

    @Nullable
    public static LspLocation findSelectorInFile(String filePath, String selector) {
        try {
            File f = new File(filePath);
            if (!f.exists() || !f.isFile()) return null;
            byte[] bytes = new byte[(int) f.length()];
            try (FileInputStream fis = new FileInputStream(f)) {
                int read = fis.read(bytes);
                if (read <= 0) return null;
            }
            String content = new String(bytes, StandardCharsets.UTF_8);
            return findSelectorInDocument(filePath, content, selector);
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Nullable
    public static LspLocation findSelectorInDocument(String uri, String content, String selector) {
        if (content == null || selector == null || selector.isEmpty()) return null;
        int idx = content.indexOf(selector);
        if (idx >= 0) {
            int line = getLineAtOffset(content, idx);
            int col = getColumnAtOffset(content, idx);
            return new LspLocation(uri, new LspRange(new LspPosition(line, col), new LspPosition(line, col + selector.length())));
        }
        return null;
    }

    @Nullable
    public static LspLocation findPatternsInText(String uri, String text, String[] patterns) {
        if (text == null || patterns == null) return null;
        for (String pattern : patterns) {
            int idx = text.indexOf(pattern);
            if (idx >= 0) {
                int line = getLineAtOffset(text, idx);
                int col = getColumnAtOffset(text, idx);
                return new LspLocation(uri, new LspRange(new LspPosition(line, col), new LspPosition(line, col + pattern.length())));
            }
        }
        return null;
    }

    @Nullable
    public static LspLocation resolveRelativeFileDefinition(String baseUri, String relativePath) {
        if (baseUri == null || relativePath == null) return null;
        String cleanPath = relativePath.trim().replace("\"", "").replace("'", "");
        if (cleanPath.startsWith("http://") || cleanPath.startsWith("https://")) return null;

        String cleanBase = baseUri.startsWith("file://") ? baseUri.substring(7) : baseUri;
        File baseFile = new File(cleanBase);
        File parent = baseFile.getParentFile();
        if (parent != null) {
            File target = new File(parent, cleanPath);
            if (target.exists()) {
                return new LspLocation(target.toURI().toString(), new LspRange(new LspPosition(0, 0), new LspPosition(0, 0)));
            }
        }
        return null;
    }

    /**
     * Resolves an import specifier at the cursor position to its target file or type definition.
     * Uses {@link BundlerResolutionProfile} to handle relative paths, extension probing, and bare
     * npm package imports without directory crawling.
     */
    @Nullable
    public LspLocation resolveImportDefinition(@NonNull TextSnapshot snapshot, @NonNull LspPosition pos) {
        String lang = snapshot.getLanguageId();
        boolean isJsOrTs = "javascript".equalsIgnoreCase(lang) || "typescript".equalsIgnoreCase(lang)
                || "javascriptreact".equalsIgnoreCase(lang) || "typescriptreact".equalsIgnoreCase(lang)
                || snapshot.getUri().endsWith(".js") || snapshot.getUri().endsWith(".ts")
                || snapshot.getUri().endsWith(".jsx") || snapshot.getUri().endsWith(".tsx")
                || snapshot.getUri().endsWith(".mjs") || snapshot.getUri().endsWith(".cjs");
        if (!isJsOrTs) {
            return null;
        }

        if (pos.line < 0 || pos.line >= snapshot.getLineCount()) {
            return null;
        }

        String line = snapshot.getLine(pos.line);
        String specifier = findImportSpecifierOnLine(line, pos.character);
        if (specifier == null || specifier.trim().isEmpty()) {
            return null;
        }

        VirtualFile fromVf = DefaultVirtualFileSystem.getInstance().findFile(snapshot.getUri());
        if (fromVf == null) {
            fromVf = VirtualFile.fromPath(snapshot.getUri());
        }

        BundlerResolutionProfile profile = BundlerResolutionProfile.getInstance();
        VirtualFile target;
        boolean isTs = lang.toLowerCase(Locale.ROOT).contains("typescript")
                || snapshot.getUri().endsWith(".ts")
                || snapshot.getUri().endsWith(".tsx");

        if (isTs) {
            target = profile.resolveTypeDefinition(fromVf, specifier);
            if (target == null) {
                target = profile.resolveImport(fromVf, specifier);
            }
        } else {
            target = profile.resolveImport(fromVf, specifier);
            if (target == null) {
                target = profile.resolveTypeDefinition(fromVf, specifier);
            }
        }

        if (target != null && target.exists()) {
            File jf = target.toJavaFile();
            String targetUri = jf != null ? jf.getAbsolutePath() : target.getPath();
            return new LspLocation(targetUri, new LspRange(new LspPosition(0, 0), new LspPosition(0, 0)));
        }

        return null;
    }

    @Nullable
    public static String findImportSpecifierOnLine(@NonNull String line, int col) {
        if (line == null) return null;
        String trimmed = line.trim();
        boolean hasFrom = line.contains("from ") || line.contains("from\t");
        boolean isImportExport = trimmed.startsWith("import") || trimmed.startsWith("export")
                || line.contains("import ") || line.contains("export ")
                || line.contains("require(") || line.contains("import(");
        if (!hasFrom && !isImportExport) {
            return null;
        }

        List<int[]> quotedRanges = new ArrayList<>();
        int firstQuote = -1;
        char quoteChar = 0;

        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\'' || c == '"' || c == '`') {
                if (firstQuote == -1) {
                    firstQuote = i;
                    quoteChar = c;
                } else if (c == quoteChar) {
                    quotedRanges.add(new int[]{firstQuote, i});
                    firstQuote = -1;
                    quoteChar = 0;
                }
            }
        }

        if (quotedRanges.isEmpty()) {
            return null;
        }

        // Locate 'from ' or 'from\t' keyword boundary if present
        int fromIdx = -1;
        int idx1 = line.indexOf("from ");
        int idx2 = line.indexOf("from\t");
        if (idx1 != -1 && idx2 != -1) {
            fromIdx = Math.min(idx1, idx2);
        } else if (idx1 != -1) {
            fromIdx = idx1;
        } else {
            fromIdx = idx2;
        }

        if (fromIdx != -1) {
            for (int[] r : quotedRanges) {
                if (r[0] > fromIdx) {
                    int startQuote = r[0];
                    int endQuote = r[1];
                    // If the cursor is on or around 'from <specifier>', return the clean module specifier
                    int endThreshold = Math.min(line.length(), endQuote + 2);
                    if (col >= fromIdx && col <= endThreshold) {
                        return line.substring(startQuote + 1, endQuote);
                    }
                    if (col >= startQuote && col <= endQuote + 1) {
                        return line.substring(startQuote + 1, endQuote);
                    }
                    // When the cursor is positioned before 'from', it targets imported symbol names
                    return null;
                }
            }
        }

        // Handle require(...), import(...), or direct module path imports without 'from'
        for (int[] r : quotedRanges) {
            int startQuote = r[0];
            int endQuote = r[1];
            if (col >= startQuote && col <= endQuote + 1) {
                return line.substring(startQuote + 1, endQuote);
            }
            if (line.contains("require(") || line.contains("import(")) {
                int callIdx = line.indexOf("require(");
                if (callIdx == -1) callIdx = line.indexOf("import(");
                if (callIdx != -1 && col >= callIdx && col <= endQuote + 1) {
                    return line.substring(startQuote + 1, endQuote);
                }
            }
            if (trimmed.startsWith("import ") && !line.contains("{")) {
                int impIdx = line.indexOf("import");
                if (col >= impIdx && col <= endQuote + 1) {
                    return line.substring(startQuote + 1, endQuote);
                }
            }
        }

        return null;
    }

    private static int getLineAtOffset(String text, int offset) {
        int line = 0;
        int safe = Math.min(offset, text.length());
        for (int i = 0; i < safe; i++) {
            if (text.charAt(i) == '\n') line++;
        }
        return line;
    }

    private static int getColumnAtOffset(String text, int offset) {
        int safe = Math.min(offset, text.length());
        int lastNewline = text.lastIndexOf('\n', safe - 1);
        return lastNewline == -1 ? safe : (safe - 1 - lastNewline);
    }

    /**
     * Resolves available code actions synchronously for the given range and diagnostic context.
     * Enriches diagnostic context with cached active diagnostics if data payload is missing.
     */
    @NonNull
    public List<CodeAction> requestCodeActionSync(@NonNull String uri,
                                                  @NonNull LspRange range,
                                                  @NonNull List<Diagnostic> diagnostics,
                                                  long timeoutMs) {
        TextSnapshot snapshot = resolveSnapshot(uri);
        if (snapshot == null) {
            return Collections.emptyList();
        }

        List<Diagnostic> enrichedDiagnostics = enrichDiagnosticsWithActiveData(uri, diagnostics);
        List<CodeAction> actions = new ArrayList<>();

        // 1. Generate code-keyed quick fixes from diagnostic payloads without re-parsing
        actions.addAll(generateCodeKeyedQuickFixes(uri, snapshot, enrichedDiagnostics));

        // 2. Query language extension providers for refactoring intentions and edits
        LanguageServiceProviderRegistry.CodeActionProvider provider =
                extensionRegistry.getProviderRegistry().getCodeActionProvider(snapshot.getLanguageId());
        if (provider != null) {
            try {
                List<CodeAction> providerActions = provider.provideCodeActions(snapshot, range, enrichedDiagnostics, null);
                if (providerActions != null && !providerActions.isEmpty()) {
                    actions.addAll(providerActions);
                }
            } catch (Throwable ignored) {
            }
        }

        return actions;
    }

    /**
     * Requests available code actions for the given range and diagnostic context.
     * Generates code-keyed quick fixes directly from {@link Diagnostic#code} and
     * {@link Diagnostic#data} payloads with zero re-parsing.
     */
    public void requestCodeAction(@NonNull String uri,
                                  @NonNull LspRange range,
                                  @NonNull List<Diagnostic> diagnostics,
                                  @NonNull Callback<List<CodeAction>> cb) {
        scheduler.runOnCpu(() -> {
            try {
                List<CodeAction> actions = requestCodeActionSync(uri, range, diagnostics, 150);
                deliverResult(cb, actions);
            } catch (Throwable t) {
                deliverError(cb, t.getMessage());
            }
        });
    }

    @NonNull
    private List<Diagnostic> enrichDiagnosticsWithActiveData(@NonNull String uri,
                                                            @NonNull List<Diagnostic> diagnostics) {
        if (diagnostics == null || diagnostics.isEmpty()) {
            return diagnostics != null ? diagnostics : Collections.emptyList();
        }
        List<Diagnostic> active = activeDiagnostics.get(DocumentStore.canonicalize(uri));
        if (active == null || active.isEmpty()) {
            return diagnostics;
        }
        List<Diagnostic> result = new ArrayList<>(diagnostics.size());
        for (Diagnostic d : diagnostics) {
            if (d == null) continue;
            if (d.data != null) {
                result.add(d);
                continue;
            }
            Diagnostic matched = null;
            for (Diagnostic act : active) {
                if (act == null || act.data == null) continue;
                boolean codeMatch = (d.code != null && d.code.equals(act.code))
                        || (d.code == null && act.code == null);
                if (codeMatch) {
                    if (d.range != null && act.range != null) {
                        if (d.range.start != null && act.range.start != null
                                && d.range.start.line == act.range.start.line) {
                            matched = act;
                            break;
                        }
                    } else {
                        matched = act;
                        break;
                    }
                }
            }
            if (matched != null) {
                result.add(new Diagnostic(d.range, d.severity, d.code, d.source, d.message, d.tags, matched.data));
            } else {
                result.add(d);
            }
        }
        return result;
    }

    @NonNull
    private static String getSafeString(@StringRes int resId, @NonNull String fallbackPattern, Object... args) {
        try {
            VCodeApplication app = VCodeApplication.getInstance();
            if (app != null) {
                return app.getString(resId, args);
            }
        } catch (Throwable ignored) {
            // Context not initialized in non-Android unit test environment
        }
        return String.format(fallbackPattern, args);
    }

    /**
     * Generates targeted code actions from diagnostic codes and data payloads without re-parsing.
     */
    @NonNull
    public List<CodeAction> generateCodeKeyedQuickFixes(@NonNull String uri,
                                                         @NonNull TextSnapshot snapshot,
                                                         @NonNull List<Diagnostic> diagnostics) {
        if (diagnostics == null || diagnostics.isEmpty()) {
            return Collections.emptyList();
        }
        List<CodeAction> actions = new ArrayList<>();
        for (Diagnostic diag : diagnostics) {
            if (diag == null) continue;
            String code = diag.code != null ? diag.code : "";
            Object data = diag.data;

            // 1. JS/TS undeclared variable -> auto-import
            if ("JS_UNDEFINED_VARIABLE".equals(code) || "ProblemCode.JS_UNDEFINED_VARIABLE".equals(code)) {
                if (data instanceof Map) {
                    Map<?, ?> map = (Map<?, ?>) data;
                    String missingSymbol = (String) map.get("missingSymbol");
                    String suggestedModule = (String) map.get("suggestedModule");
                    if (missingSymbol != null && suggestedModule != null) {
                        String title = getSafeString(
                                R.string.quick_fix_add_import,
                                "Add import { %1$s } from '%2$s'",
                                missingSymbol,
                                suggestedModule
                        );
                        TextEdit edit = new TextEdit(
                                new LspRange(new LspPosition(0, 0), new LspPosition(0, 0)),
                                "import { " + missingSymbol + " } from '" + suggestedModule + "';\n"
                        );
                        WorkspaceEdit wsEdit = new WorkspaceEdit(Collections.singletonMap(uri, Collections.singletonList(edit)));
                        actions.add(new CodeAction(title, CodeActionKind.QUICKFIX, Collections.singletonList(diag), true, wsEdit, null, null));
                    }
                }
            }
            // 2. CSS unknown property -> fuzzy replacement
            else if ("CSS_UNKNOWN_PROPERTY".equals(code) || "ProblemCode.CSS_UNKNOWN_PROPERTY".equals(code)) {
                if (data instanceof Map) {
                    Map<?, ?> map = (Map<?, ?>) data;
                    String suggestedProperty = (String) map.get("suggestedProperty");
                    if (suggestedProperty != null && diag.range != null) {
                        String title = getSafeString(
                                R.string.quick_fix_change_property,
                                "Change to '%1$s'",
                                suggestedProperty
                        );
                        TextEdit edit = new TextEdit(diag.range, suggestedProperty);
                        WorkspaceEdit wsEdit = new WorkspaceEdit(Collections.singletonMap(uri, Collections.singletonList(edit)));
                        actions.add(new CodeAction(title, CodeActionKind.QUICKFIX, Collections.singletonList(diag), true, wsEdit, null, null));
                    }
                }
            }
            // 3. Duplicate object key -> removal
            else if ("JS_DUPLICATE_KEY".equals(code) || "JSON_DUPLICATE_KEY".equals(code)) {
                if (diag.range != null) {
                    String key = (data instanceof Map) ? (String) ((Map<?, ?>) data).get("key") : "";
                    String title = (key != null && !key.isEmpty())
                            ? getSafeString(R.string.quick_fix_remove_duplicate_key, "Remove duplicate key '%1$s'", key)
                            : "Remove duplicate key";
                    TextEdit edit = new TextEdit(diag.range, "");
                    WorkspaceEdit wsEdit = new WorkspaceEdit(Collections.singletonMap(uri, Collections.singletonList(edit)));
                    actions.add(new CodeAction(title, CodeActionKind.QUICKFIX, Collections.singletonList(diag), true, wsEdit, null, null));
                }
            }
            // 4. HTML unclosed tag -> insert closing tag
            else if ("HTML_UNCLOSED_TAG".equals(code) || "ProblemCode.HTML_UNCLOSED_TAG".equals(code)) {
                if (data instanceof Map) {
                    Map<?, ?> map = (Map<?, ?>) data;
                    String tag = (String) map.get("tag");
                    if (tag != null && !tag.isEmpty()) {
                        String title = getSafeString(
                                R.string.quick_fix_insert_closing_tag,
                                "Insert closing tag </%1$s>",
                                tag
                        );
                        int lineCount = snapshot.getLineCount();
                        int lastLine = Math.max(0, lineCount - 1);
                        int lastCol = snapshot.getLine(lastLine).length();
                        LspRange endRange = new LspRange(new LspPosition(lastLine, lastCol), new LspPosition(lastLine, lastCol));
                        TextEdit edit = new TextEdit(endRange, "</" + tag + ">\n");
                        WorkspaceEdit wsEdit = new WorkspaceEdit(Collections.singletonMap(uri, Collections.singletonList(edit)));
                        actions.add(new CodeAction(title, CodeActionKind.QUICKFIX, Collections.singletonList(diag), true, wsEdit, null, null));
                    }
                }
            }
            // 5. Markdown broken link -> create missing target file
            else if ("MD_BROKEN_LINK".equals(code) || "ProblemCode.MD_BROKEN_LINK".equals(code)) {
                if (data instanceof Map) {
                    Map<?, ?> map = (Map<?, ?>) data;
                    String targetPath = (String) map.get("targetPath");
                    if (targetPath != null && !targetPath.isEmpty()) {
                        String title = "Create missing file '" + targetPath + "'";
                        String targetUri = resolveRelativeTargetUri(uri, targetPath);
                        String fileName = new File(targetPath).getName();
                        TextEdit edit = new TextEdit(new LspRange(new LspPosition(0, 0), new LspPosition(0, 0)), "# " + fileName + "\n\n");
                        WorkspaceEdit wsEdit = new WorkspaceEdit(Collections.singletonMap(targetUri, Collections.singletonList(edit)));
                        actions.add(new CodeAction(title, CodeActionKind.QUICKFIX, Collections.singletonList(diag), true, wsEdit, null, null));
                    }
                }
            }
            // 6. JS unreachable code -> remove unreachable statement
            else if ("JS_UNREACHABLE_CODE".equals(code) && diag.range != null) {
                String title = "Remove unreachable code";
                TextEdit edit = new TextEdit(diag.range, "");
                WorkspaceEdit wsEdit = new WorkspaceEdit(Collections.singletonMap(uri, Collections.singletonList(edit)));
                actions.add(new CodeAction(title, CodeActionKind.QUICKFIX, Collections.singletonList(diag), true, wsEdit, null, null));
            }
        }
        return actions;
    }

    private static String resolveRelativeTargetUri(String baseUri, String relativePath) {
        String cleanBase = baseUri.startsWith("file://") ? baseUri.substring(7) : baseUri;
        File baseFile = new File(cleanBase);
        File parent = baseFile.getParentFile();
        if (parent != null) {
            File target = new File(parent, relativePath);
            return target.toURI().toString();
        }
        return new File(relativePath).toURI().toString();
    }

    // -------------------------------------------------------------------------
    // Private Helpers
    // -------------------------------------------------------------------------

    @Nullable
    public TextSnapshot resolveSnapshot(@NonNull String uri) {
        String canonicalUri = DocumentStore.canonicalize(uri);
        if (canonicalUri == null || canonicalUri.isEmpty()) {
            return null;
        }
        TextSnapshot snapshot = documentStore.getSnapshot(canonicalUri);
        if (snapshot == null) {
            try {
                DefaultVirtualFileSystem vfs = DefaultVirtualFileSystem.getInstance();
                VirtualFile vFile = vfs.findFile(canonicalUri);
                if (vFile == null) {
                    vFile = VirtualFile.fromPath(canonicalUri);
                }
                if (vFile != null && vfs.exists(vFile)) {
                    CharSequence text = vfs.readText(vFile);
                    String nameForType = !vFile.getName().isEmpty()
                            ? vFile.getName()
                            : new File(canonicalUri).getName();
                    FileType ft = FileType.fromFileName(nameForType);
                    String langId = ft != null ? ft.getLspLanguageId() : "plaintext";
                    // Use version 0 so disk fallbacks never shadow unsaved edits tracked at version >= 1.
                    snapshot = documentStore.openDocument(canonicalUri, langId, 0, text);
                }
            } catch (Throwable ignored) {
            }
        }
        return snapshot;
    }

    @Nullable
    private LanguageServiceProviderRegistry.CompletionProvider resolveCompletionProvider(@NonNull TextSnapshot snapshot,
                                                                                          @NonNull String uri) {
        LanguageServiceProviderRegistry.CompletionProvider provider =
                extensionRegistry.getProviderRegistry().getCompletionProvider(snapshot.getLanguageId());
        if (provider == null) {
            LanguageModule mod = extensionRegistry.getModuleForUri(uri);
            if (mod != null) {
                provider = extensionRegistry.getProviderRegistry().getCompletionProvider(mod.getLanguageId());
            }
        }
        return provider;
    }

    /**
     * Requests hierarchical document symbol outlines for the specified document, walking AST
     * structures for JavaScript, TypeScript, HTML, and CSS documents.
     */
    public void requestDocumentSymbols(@NonNull String uri,
                                       @Nullable CancellationToken token,
                                       @NonNull Callback<List<DocumentSymbol>> cb) {
        scheduler.runOnCpu(() -> {
            try {
                if (token != null && token.isCancelled()) return;
                TextSnapshot snapshot = resolveSnapshot(uri);
                if (snapshot == null) {
                    deliverResult(cb, Collections.emptyList());
                    return;
                }

                DocumentSymbolProvider provider =
                        extensionRegistry.getProviderRegistry().getDocumentSymbolProvider(snapshot.getLanguageId());
                if (provider == null) {
                    LanguageModule mod = extensionRegistry.getModuleForUri(uri);
                    if (mod != null) {
                        provider = extensionRegistry.getProviderRegistry().getDocumentSymbolProvider(mod.getLanguageId());
                    }
                }

                if (provider != null) {
                    List<DocumentSymbol> symbols = provider.provideDocumentSymbols(snapshot, token);
                    if (token != null && token.isCancelled()) return;
                    deliverResult(cb, symbols != null ? symbols : Collections.emptyList());
                } else {
                    deliverResult(cb, Collections.emptyList());
                }
            } catch (Throwable t) {
                deliverError(cb, t.getMessage());
            }
        });
    }

    public void requestDocumentSymbols(@NonNull String uri,
                                       @NonNull Callback<List<DocumentSymbol>> cb) {
        requestDocumentSymbols(uri, null, cb);
    }

    /**
     * Requests code folding ranges for the specified document, calculating
     * foldable code, element, and comment spans for JavaScript, TypeScript, HTML, and CSS documents.
     */
    public void requestFoldingRanges(@NonNull String uri,
                                     @NonNull Callback<List<FoldingRange>> cb) {
        requestFoldingRanges(uri, null, cb);
    }

    public void requestFoldingRanges(@NonNull String uri,
                                     @Nullable CancellationToken token,
                                     @NonNull Callback<List<FoldingRange>> cb) {
        scheduler.runOnCpu(() -> {
            try {
                if (token != null && token.isCancelled()) return;
                TextSnapshot snapshot = resolveSnapshot(uri);
                if (snapshot == null) {
                    deliverResult(cb, Collections.emptyList());
                    return;
                }

                FoldingRangeProvider provider =
                        extensionRegistry.getProviderRegistry().getFoldingRangeProvider(snapshot.getLanguageId());
                if (provider == null) {
                    LanguageModule mod = extensionRegistry.getModuleForUri(uri);
                    if (mod != null) {
                        provider = extensionRegistry.getProviderRegistry().getFoldingRangeProvider(mod.getLanguageId());
                    }
                }

                if (provider != null) {
                    List<FoldingRange> ranges = provider.provideFoldingRanges(snapshot, token);
                    if (token != null && token.isCancelled()) return;
                    deliverResult(cb, ranges != null ? ranges : Collections.emptyList());
                } else {
                    deliverResult(cb, Collections.emptyList());
                }
            } catch (Throwable t) {
                deliverError(cb, t.getMessage());
            }
        });
    }

    /**
     * Requests document formatting edits for the specified document.
     */
    public void requestFormatting(@NonNull String uri,
                                  @NonNull FormattingOptions options,
                                  @NonNull Callback<List<TextEdit>> cb) {
        scheduler.runOnCpu(() -> {
            try {
                TextSnapshot snapshot = resolveSnapshot(uri);
                if (snapshot == null) {
                    deliverResult(cb, Collections.emptyList());
                    return;
                }
                LspDocument doc = snapshot.toLspDocument();
                LspClientManager.getInstance().requestFormatting(doc, options, new LspCallback<List<TextEdit>>() {
                    @Override
                    public void onResult(List<TextEdit> result) {
                        deliverResult(cb, result != null ? result : Collections.emptyList());
                    }
                    @Override
                    public void onError(String errorMessage) {
                        deliverError(cb, errorMessage);
                    }
                });
            } catch (Throwable t) {
                deliverError(cb, t.getMessage());
            }
        });
    }

    private <T> void deliverResult(@NonNull Callback<T> callback, @Nullable T result) {
        scheduler.runOnMain(() -> callback.onResult(result));
    }

    private <T> void deliverError(@NonNull Callback<T> callback, @Nullable String message) {
        scheduler.runOnMain(() -> callback.onError(message));
    }
}
