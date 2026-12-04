package com.cocode.vcode.ide.core.service;

import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.language.ParseResult;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.language.treesitter.SyntaxTreePort;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.model.ClientCapabilities;
import com.cocode.vcode.ide.core.lsp.model.CodeAction;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DocumentSymbol;
import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
import com.cocode.vcode.ide.core.lsp.model.FormattingOptions;
import com.cocode.vcode.ide.core.lsp.model.Hover;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.model.SignatureHelp;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.platform.IdeStringProvider;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Lightweight facade routing editor language intelligence requests to focused coordinators
 * ({@link DocumentSyncCoordinator}, {@link CompletionCoordinator},
 * {@link DiagnosticsCoordinator}, and {@link NavigationCoordinator}).
 */
public final class LanguageServiceFacade {

    private static volatile LanguageServiceFacade sInstance;

    private final Scheduler scheduler;
    private final LanguageHub languageHub;
    private final DocumentSyncCoordinator documentSync;
    private final CompletionCoordinator completionCoordinator;
    private final DiagnosticsCoordinator diagnosticsCoordinator;
    private final NavigationCoordinator navigationCoordinator;
    private volatile ClientCapabilities capabilities;

    private LanguageServiceFacade() {
        this(DocumentStore.getInstance(), Scheduler.getInstance(), LanguageHub.getInstance(),
                IdeStringProvider.fallback(), SyntaxTreePort.Global.get());
    }

    public LanguageServiceFacade(@NonNull DocumentStore documentStore, @NonNull Scheduler scheduler,
                                 @NonNull LanguageHub languageHub) {
        this(documentStore, scheduler, languageHub, IdeStringProvider.fallback(), SyntaxTreePort.Global.get());
    }

    public LanguageServiceFacade(@NonNull DocumentStore documentStore, @NonNull Scheduler scheduler,
                                 @NonNull LanguageHub languageHub, @NonNull IdeStringProvider stringProvider) {
        this(documentStore, scheduler, languageHub, stringProvider, SyntaxTreePort.Global.get());
    }

    public LanguageServiceFacade(@NonNull DocumentStore documentStore, @NonNull Scheduler scheduler,
                                 @NonNull LanguageHub languageHub, @NonNull IdeStringProvider stringProvider,
                                 @Nullable SyntaxTreePort syntaxTreePort) {
        this.scheduler = scheduler;
        this.languageHub = languageHub;
        IdeStringProvider strings = stringProvider != null ? stringProvider : IdeStringProvider.fallback();
        SyntaxTreePort trees = syntaxTreePort != null ? syntaxTreePort : SyntaxTreePort.Global.get();
        this.documentSync = new DocumentSyncCoordinator(documentStore, scheduler, languageHub, trees);
        this.completionCoordinator = new CompletionCoordinator(scheduler, languageHub, documentSync);
        this.diagnosticsCoordinator = new DiagnosticsCoordinator(scheduler, languageHub, documentSync);
        this.navigationCoordinator = new NavigationCoordinator(
                documentStore, scheduler, languageHub, strings, documentSync, diagnosticsCoordinator);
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

    public static void installInstance(@NonNull LanguageServiceFacade custom) {
        sInstance = Objects.requireNonNull(custom, "custom");
    }

    public static void resetForTest() { sInstance = null; }

    public void initialize(@Nullable ClientCapabilities capabilities) { this.capabilities = capabilities; }

    public void shutdown() {
        scheduler.cancelAll();
        diagnosticsCoordinator.shutdown();
        documentSync.shutdown();
        languageHub.shutdownAllServers();
    }

    public boolean hasLanguageSupport(@NonNull String languageId) { return languageHub.hasLspServer(languageId); }

    @Nullable
    public String getTriggerCharacters(@NonNull String languageId) { return languageHub.getTriggerCharacters(languageId); }

    public void didOpen(@NonNull String uri, @Nullable String languageId, int version, @Nullable CharSequence text) {
        documentSync.didOpen(uri, languageId, version, text);
    }

    public void didChange(@NonNull String uri, int version, @Nullable LspRange range, int rangeLength, @Nullable String newText) {
        documentSync.didChange(uri, version, range, rangeLength, newText);
    }

    public void didChange(@NonNull String uri, @Nullable String languageId, int version, @NonNull Content.ContentSnapshot snapshot) {
        documentSync.didChange(uri, languageId, version, snapshot);
    }

    public void didChange(@NonNull String uri, @Nullable String text, int version) {
        documentSync.didChange(uri, text, version);
    }

    public void didClose(@NonNull String uri) {
        diagnosticsCoordinator.onDocumentClosed(uri);
        documentSync.didClose(uri);
    }

    public void didSave(@NonNull String uri, @Nullable String languageId) {
        documentSync.didSave(uri, languageId);
    }

    public static final class VersionedParseResult {
        public final int version;
        public final ParseResult parseResult;
        public final long timestamp;
        public final int textLength;
        public final int textHash;
        public final long handleId;

        public VersionedParseResult(int version, @NonNull ParseResult parseResult, long timestamp, int textLength, int textHash) {
            this(version, parseResult, timestamp, textLength, textHash, 0L);
        }

        public VersionedParseResult(int version, @NonNull ParseResult parseResult, long timestamp,
                                    int textLength, int textHash, long handleId) {
            this.version = version;
            this.parseResult = parseResult;
            this.timestamp = timestamp;
            this.textLength = textLength;
            this.textHash = textHash;
            this.handleId = handleId;
        }

        public boolean matchesSnapshot(@NonNull TextSnapshot snapshot) {
            if (version != snapshot.getVersion() || parseResult.isClosed()) return false;
            String text = snapshot.getText();
            return text.length() == textLength && text.hashCode() == textHash;
        }

        public int getVersion() { return version; }
        @NonNull public ParseResult getParseResult() { return parseResult; }
        public long getTimestamp() { return timestamp; }
    }

    @Nullable
    public CstLease acquireCstLease(@NonNull String uri, @NonNull TextSnapshot snapshot, @Nullable CancellationToken token) {
        return documentSync.acquireCstLease(uri, snapshot, token);
    }

    @Nullable
    public CstLease acquireLatestCstLease(@Nullable String uri) { return documentSync.acquireLatestCstLease(uri); }

    @Nullable
    public ParseResult getOrComputeParseResult(@NonNull String uri, @NonNull TextSnapshot snapshot, @Nullable CancellationToken token) {
        return documentSync.getOrComputeParseResult(uri, snapshot, token);
    }

    @Nullable public ParseResult getParseResult(@Nullable String uri) { return documentSync.getCachedParseResult(uri); }
    @Nullable public ParseResult getCachedParseResult(@Nullable String uri) { return documentSync.getCachedParseResult(uri); }

    public void setActiveDiagnostics(@NonNull String uri, @Nullable List<Diagnostic> diagnostics) {
        diagnosticsCoordinator.setActiveDiagnostics(uri, diagnostics);
    }

    public void setDiagnosticInvalidationListener(@Nullable DiagnosticsCoordinator.InvalidationListener listener) {
        diagnosticsCoordinator.setInvalidationListener(listener);
    }

    public void invalidateDependentOpenDocuments(@Nullable Set<String> affectedUris) {
        diagnosticsCoordinator.invalidateDependentOpenDocuments(affectedUris);
    }

    @NonNull
    public List<Diagnostic> getActiveDiagnostics(@NonNull String uri) {
        return diagnosticsCoordinator.getActiveDiagnostics(uri);
    }

    public void requestCompletion(@NonNull String uri, @NonNull LspPosition pos,
                                  @Nullable CancellationToken token, @NonNull Callback<List<CompletionItem>> cb) {
        completionCoordinator.requestCompletion(uri, pos, token, cb);
    }

    public void requestDiagnostics(@NonNull String uri, @Nullable CancellationToken token, @NonNull Callback<List<Diagnostic>> cb) {
        diagnosticsCoordinator.requestDiagnostics(uri, token, cb);
    }

    public void requestFastDiagnostics(@NonNull String uri, @Nullable CancellationToken token, @NonNull Callback<List<Diagnostic>> cb) {
        diagnosticsCoordinator.requestFastDiagnostics(uri, token, cb);
    }

    public void requestSlowDiagnostics(@NonNull String uri, @Nullable CancellationToken token, @NonNull Callback<List<Diagnostic>> cb) {
        diagnosticsCoordinator.requestSlowDiagnostics(uri, token, cb);
    }

    public void requestFastProblems(@NonNull String uri, @Nullable CancellationToken token, @NonNull Callback<List<Problem>> cb) {
        diagnosticsCoordinator.requestFastProblems(uri, token, cb);
    }

    public void requestSlowProblems(@NonNull String uri, @Nullable CancellationToken token, @NonNull Callback<List<Problem>> cb) {
        diagnosticsCoordinator.requestSlowProblems(uri, token, cb);
    }

    public void requestProblems(@NonNull String uri, @Nullable CancellationToken token, @NonNull Callback<List<Problem>> cb) {
        diagnosticsCoordinator.requestProblems(uri, token, cb);
    }

    public void requestHover(@NonNull String uri, @NonNull LspPosition pos, @Nullable CancellationToken token, @NonNull Callback<Hover> cb) {
        navigationCoordinator.requestHover(uri, pos, token, cb);
    }

    public void requestHover(@NonNull TextSnapshot snapshot, @NonNull LspPosition pos, @Nullable CancellationToken token, @NonNull Callback<Hover> cb) {
        navigationCoordinator.requestHover(snapshot, pos, token, cb);
    }

    public void requestDefinition(@NonNull String uri, @NonNull LspPosition pos, @Nullable CancellationToken token, @NonNull Callback<LspLocation> cb) {
        navigationCoordinator.requestDefinition(uri, pos, token, cb);
    }

    public void requestDefinition(@NonNull TextSnapshot snapshot, @NonNull LspPosition pos, @Nullable CancellationToken token, @NonNull Callback<LspLocation> cb) {
        navigationCoordinator.requestDefinition(snapshot, pos, token, cb);
    }

    public void requestReferences(@NonNull String uri, @NonNull LspPosition pos, @Nullable CancellationToken token, @NonNull Callback<List<LspLocation>> cb) {
        navigationCoordinator.requestReferences(uri, pos, token, cb);
    }

    public void requestReferences(@NonNull TextSnapshot snapshot, @NonNull LspPosition pos, @Nullable CancellationToken token, @NonNull Callback<List<LspLocation>> cb) {
        navigationCoordinator.requestReferences(snapshot, pos, token, cb);
    }

    public void requestSignatureHelp(@NonNull String uri, @NonNull LspPosition pos, @Nullable CancellationToken token, @NonNull Callback<SignatureHelp> cb) {
        navigationCoordinator.requestSignatureHelp(uri, pos, token, cb);
    }

    public void requestRename(@NonNull String uri, @NonNull LspPosition pos, @Nullable CancellationToken token, @NonNull Callback<List<LspLocation>> cb) {
        navigationCoordinator.requestRename(uri, pos, token, cb);
    }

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
    public LspLocation resolveCrossLanguageDefinition(@NonNull TextSnapshot snapshot, @NonNull LspPosition pos, @Nullable CancellationToken token) {
        return navigationCoordinator.getCrossLanguageHelper().resolveCrossLanguageDefinition(snapshot, pos, token);
    }

    @Nullable public LspLocation findCssClassDefinition(@NonNull String className) { return navigationCoordinator.getCrossLanguageHelper().findCssClassDefinition(className); }
    @Nullable public LspLocation findJsIdDefinition(@NonNull String idValue) { return navigationCoordinator.getCrossLanguageHelper().findJsIdDefinition(idValue); }
    @Nullable public LspLocation findCssIdDefinition(@NonNull String idValue) { return navigationCoordinator.getCrossLanguageHelper().findCssIdDefinition(idValue); }

    @NonNull
    public List<LspLocation> resolveCrossLanguageReferences(@NonNull TextSnapshot snapshot, @NonNull LspPosition pos, @Nullable CancellationToken token) {
        return navigationCoordinator.getCrossLanguageHelper().resolveCrossLanguageReferences(snapshot, pos, token);
    }

    @NonNull public List<LspLocation> collectCrossLanguageReferences(@NonNull String name, boolean isId) {
        return navigationCoordinator.getCrossLanguageHelper().collectCrossLanguageReferences(name, isId);
    }

    @Nullable public static HtmlAttrSpan findHtmlAttributeAtOffset(String text, int offset) { return CrossLanguageNavigationHelper.findHtmlAttributeAtOffset(text, offset); }
    @Nullable public static String extractWordAtOffset(String text, int relativeOffset) { return CrossLanguageNavigationHelper.extractWordAtOffset(text, relativeOffset); }
    @Nullable public static String extractCssSelectorAtOffset(String text, int offset) { return CrossLanguageNavigationHelper.extractCssSelectorAtOffset(text, offset); }
    @Nullable public static LspLocation findSelectorInFile(String filePath, String selector) { return CrossLanguageNavigationHelper.findSelectorInFile(filePath, selector); }
    @Nullable public static LspLocation findSelectorInDocument(String uri, String content, String selector) { return CrossLanguageNavigationHelper.findSelectorInDocument(uri, content, selector); }
    @Nullable public static LspLocation findPatternsInText(String uri, String text, String[] patterns) { return CrossLanguageNavigationHelper.findPatternsInText(uri, text, patterns); }
    @Nullable public static LspLocation resolveRelativeFileDefinition(String baseUri, String relativePath) { return CrossLanguageNavigationHelper.resolveRelativeFileDefinition(baseUri, relativePath); }
    @Nullable public LspLocation resolveImportDefinition(@NonNull TextSnapshot snapshot, @NonNull LspPosition pos) { return navigationCoordinator.resolveImportDefinition(snapshot, pos); }
    @Nullable public static String findImportSpecifierOnLine(@NonNull String line, int col) { return NavigationCoordinator.findImportSpecifierOnLine(line, col); }

    @NonNull
    public List<CodeAction> requestCodeActionSync(@NonNull String uri, @NonNull LspRange range, @NonNull List<Diagnostic> diagnostics, long timeoutMs) {
        return navigationCoordinator.requestCodeActionSync(uri, range, diagnostics, timeoutMs);
    }

    public void requestCodeAction(@NonNull String uri, @NonNull LspRange range, @NonNull List<Diagnostic> diagnostics, @NonNull Callback<List<CodeAction>> cb) {
        navigationCoordinator.requestCodeAction(uri, range, diagnostics, cb);
    }

    @NonNull
    public List<CodeAction> generateCodeKeyedQuickFixes(@NonNull String uri, @NonNull TextSnapshot snapshot, @NonNull List<Diagnostic> diagnostics) {
        return navigationCoordinator.generateCodeKeyedQuickFixes(uri, snapshot, diagnostics);
    }

    @Nullable public TextSnapshot resolveSnapshot(@NonNull String uri) { return documentSync.resolveSnapshot(uri); }

    public void requestDocumentSymbols(@NonNull String uri, @Nullable CancellationToken token, @NonNull Callback<List<DocumentSymbol>> cb) {
        navigationCoordinator.requestDocumentSymbols(uri, token, cb);
    }

    public void requestDocumentSymbols(@NonNull String uri, @NonNull Callback<List<DocumentSymbol>> cb) {
        requestDocumentSymbols(uri, null, cb);
    }

    public void requestFoldingRanges(@NonNull String uri, @NonNull Callback<List<FoldingRange>> cb) {
        requestFoldingRanges(uri, null, cb);
    }

    public void requestFoldingRanges(@NonNull String uri, @Nullable CancellationToken token, @NonNull Callback<List<FoldingRange>> cb) {
        navigationCoordinator.requestFoldingRanges(uri, token, cb);
    }

    public void requestFormatting(@NonNull String uri, @NonNull FormattingOptions options, @NonNull Callback<List<TextEdit>> cb) {
        navigationCoordinator.requestFormatting(uri, options, null, cb);
    }

    public void requestFormatting(@NonNull String uri,
                                  @NonNull FormattingOptions options,
                                  @Nullable CancellationToken token,
                                  @NonNull Callback<List<TextEdit>> cb) {
        navigationCoordinator.requestFormatting(uri, options, token, cb);
    }

    public void requestRangeFormatting(@NonNull String uri,
                                       @NonNull LspRange range,
                                       @NonNull FormattingOptions options,
                                       @Nullable CancellationToken token,
                                       @NonNull Callback<List<TextEdit>> cb) {
        navigationCoordinator.requestRangeFormatting(uri, range, options, token, cb);
    }
}
