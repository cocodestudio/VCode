package com.cocode.vcode.ide.core.service;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.extension.LanguageExtensionRegistry;
import com.cocode.vcode.ide.core.extension.LanguageModule;
import com.cocode.vcode.ide.core.extension.LanguageServiceProviderRegistry;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.HoverInfo;
import com.cocode.vcode.ide.core.lsp.LspClientManager;
import com.cocode.vcode.ide.core.lsp.LspCompletionItem;
import com.cocode.vcode.ide.core.lsp.LspDocument;
import com.cocode.vcode.ide.core.lsp.LspDocumentManager;
import com.cocode.vcode.ide.core.lsp.LspLocation;
import com.cocode.vcode.ide.core.lsp.LspServer;
import com.cocode.vcode.ide.core.lsp.LspSignatureHelp;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService;
import com.cocode.vcode.ide.core.lsp.model.ClientCapabilities;
import com.cocode.vcode.ide.core.lsp.model.CodeAction;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.CompletionItemKind;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity;
import com.cocode.vcode.ide.core.lsp.model.FormattingOptions;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.model.TextDocumentContentChangeEvent;
import com.cocode.vcode.ide.core.lsp.model.TextDocumentIdentifier;
import com.cocode.vcode.ide.core.lsp.model.TextDocumentItem;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;
import com.cocode.vcode.ide.core.lsp.model.VersionedTextDocumentIdentifier;
import com.cocode.vcode.ide.core.diagnostic.DiagnosticCollector;
import com.cocode.vcode.ide.core.diagnostic.DiagnosticLane;
import com.cocode.vcode.ide.core.diagnostic.DiagnosticRuleRegistry;
import com.cocode.vcode.ide.core.language.js.ParseResult;
import com.cocode.vcode.ide.core.lsp.FeatureFlags;
import com.cocode.vcode.ide.core.lsp.model.CodeActionKind;
import com.cocode.vcode.ide.core.lsp.model.WorkspaceEdit;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem;
import com.cocode.vcode.ide.core.vfs.VirtualFile;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Unified facade coordinating language intelligence operations between editor views
 * and underlying language provider modules. Enforces strict thread routing and document synchronization.
 */
public final class LanguageServiceFacade {

    private static volatile LanguageServiceFacade sInstance;

    private final DocumentStore documentStore;
    private final Scheduler scheduler;
    private final LanguageExtensionRegistry extensionRegistry;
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
        LspClientManager.getInstance().shutdownAll();
    }

    /**
     * Notifies the facade that a document was opened in the editor.
     */
    public void didOpen(@NonNull String uri,
                        @Nullable String languageId,
                        int version,
                        @Nullable CharSequence text) {
        TextSnapshot snapshot = documentStore.openDocument(uri, languageId, version, text);
        LspDocumentManager.getInstance().openDocument(uri, snapshot.getText(), snapshot.getLanguageId(), version);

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
        TextSnapshot snapshot = documentStore.getSnapshot(uri);
        if (snapshot == null) return;

        LspDocumentManager.getInstance().updateDocument(uri, snapshot.getText(), version);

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
     * Notifies the facade that an active document was closed.
     */
    public void didClose(@NonNull String uri) {
        documentStore.closeDocument(uri);
        String langId = extensionRegistry.getProviderRegistry() != null ? "plaintext" : "plaintext";
        LspClientManager.getInstance().didClose(new TextDocumentIdentifier(uri), langId);
        WorkspaceIndexService.getInstance().closeDocument(uri);

        scheduler.runOnCpu(() -> {
            try {
                for (LanguageModule mod : extensionRegistry.getAllModules()) {
                    LanguageServiceProviderRegistry.DocumentSyncProvider sync =
                            extensionRegistry.getProviderRegistry().getDocumentSyncProvider(mod.getLanguageId());
                    if (sync != null) {
                        sync.didClose(uri);
                    }
                }
            } catch (Throwable ignored) {
            }
        });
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
                List<LspCompletionItem> converted = new ArrayList<>(result.size());
                for (CompletionItem ci : result) {
                    int kind = ci.kind != null ? ci.kind.getValue() : LspCompletionItem.KIND_TEXT;
                    String docStr = ci.documentation != null ? ci.documentation.value : null;
                    String insert = ci.insertText != null ? ci.insertText : ci.label;
                    converted.add(new LspCompletionItem(
                            ci.label,
                            insert,
                            kind,
                            ci.detail,
                            docStr,
                            -1,
                            ci.additionalTextEdits
                    ));
                }
                cb.onResult(converted);
            }

            @Override
            public void onError(@Nullable String errorMessage) {
                cb.onError(errorMessage);
            }
        });
    }

    /**
     * Requests diagnostics (errors and warnings) for the specified document.
     * When {@link FeatureFlags#MODULAR_DIAGNOSTICS_ENABLED} is active, executes both fast syntax
     * and slow semantic lanes using {@link DiagnosticRuleRegistry}.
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

                if (FeatureFlags.MODULAR_DIAGNOSTICS_ENABLED) {
                    DiagnosticRuleRegistry registry = DiagnosticRuleRegistry.getInstance();
                    VirtualFile vFile = DefaultVirtualFileSystem.getInstance().findFile(uri);
                    if (vFile == null) {
                        vFile = VirtualFile.fromPath(uri);
                    }
                    ParseResult parse = registry.parseDocument(vFile, snapshot.getText(), snapshot.getLanguageId());
                    if (token != null && token.isCancelled()) return;

                    DiagnosticCollector collector = new DiagnosticCollector();
                    registry.runRules(snapshot.getLanguageId(), DiagnosticLane.FAST, vFile, parse, collector, token);
                    if (token != null && token.isCancelled()) return;
                    registry.runRules(snapshot.getLanguageId(), DiagnosticLane.SLOW, vFile, parse, collector, token);
                    if (token != null && token.isCancelled()) return;

                    deliverResult(cb, collector.getDiagnostics());
                    return;
                }

                LanguageServiceProviderRegistry.DiagnosticProvider provider =
                        extensionRegistry.getProviderRegistry().getDiagnosticProvider(snapshot.getLanguageId());
                if (provider != null) {
                    List<Diagnostic> diags = provider.provideDiagnostics(snapshot, token);
                    if (token != null && token.isCancelled()) return;
                    deliverResult(cb, diags != null ? diags : Collections.emptyList());
                } else {
                    deliverResult(cb, Collections.emptyList());
                }
            } catch (Throwable t) {
                deliverError(cb, t.getMessage());
            }
        });
    }

    /**
     * Requests fast-lane diagnostics (syntax errors) on the fast lane.
     */
    public void requestFastDiagnostics(@NonNull String uri,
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

                DiagnosticRuleRegistry registry = DiagnosticRuleRegistry.getInstance();
                VirtualFile vFile = DefaultVirtualFileSystem.getInstance().findFile(uri);
                if (vFile == null) {
                    vFile = VirtualFile.fromPath(uri);
                }
                ParseResult parse = registry.parseDocument(vFile, snapshot.getText(), snapshot.getLanguageId());
                if (token != null && token.isCancelled()) return;

                DiagnosticCollector collector = new DiagnosticCollector();
                registry.runRules(snapshot.getLanguageId(), DiagnosticLane.FAST, vFile, parse, collector, token);
                if (token != null && token.isCancelled()) return;

                deliverResult(cb, collector.getDiagnostics());
            } catch (Throwable t) {
                deliverError(cb, t.getMessage());
            }
        });
    }

    /**
     * Requests slow-lane diagnostics (semantic validation) on the slow lane.
     */
    public void requestSlowDiagnostics(@NonNull String uri,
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

                DiagnosticRuleRegistry registry = DiagnosticRuleRegistry.getInstance();
                VirtualFile vFile = DefaultVirtualFileSystem.getInstance().findFile(uri);
                if (vFile == null) {
                    vFile = VirtualFile.fromPath(uri);
                }
                ParseResult parse = registry.parseDocument(vFile, snapshot.getText(), snapshot.getLanguageId());
                if (token != null && token.isCancelled()) return;

                DiagnosticCollector collector = new DiagnosticCollector();
                registry.runRules(snapshot.getLanguageId(), DiagnosticLane.SLOW, vFile, parse, collector, token);
                if (token != null && token.isCancelled()) return;

                deliverResult(cb, collector.getDiagnostics());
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
        requestDiagnostics(uri, token, new Callback<List<Diagnostic>>() {
            @Override
            public void onResult(@Nullable List<Diagnostic> result) {
                if (result == null || result.isEmpty()) {
                    cb.onResult(Collections.emptyList());
                    return;
                }
                File targetFile = new File(uri);
                List<Problem> problems = new ArrayList<>(result.size());
                for (Diagnostic d : result) {
                    int line = (d.range != null && d.range.start != null) ? d.range.start.line + 1 : 1;
                    int col = (d.range != null && d.range.start != null) ? d.range.start.character + 1 : 1;
                    int len = 1;
                    if (d.range != null && d.range.start != null && d.range.end != null) {
                        len = Math.max(1, d.range.end.character - d.range.start.character);
                    }
                    Problem.Severity sev = Problem.Severity.WARNING;
                    if (d.severity == DiagnosticSeverity.ERROR) {
                        sev = Problem.Severity.ERROR;
                    } else if (d.severity == DiagnosticSeverity.INFORMATION) {
                        sev = Problem.Severity.INFO;
                    }
                    problems.add(new Problem(targetFile, line, col, len, d.message, sev, d.code));
                }
                cb.onResult(problems);
            }

            @Override
            public void onError(@Nullable String errorMessage) {
                cb.onError(errorMessage);
            }
        });
    }

    /**
     * Requests hover documentation at the specified caret coordinate.
     */
    public void requestHover(@NonNull String uri,
                             @NonNull LspPosition pos,
                             @Nullable CancellationToken token,
                             @NonNull Callback<HoverInfo> cb) {
        scheduler.runOnCpu(() -> {
            try {
                if (token != null && token.isCancelled()) return;
                TextSnapshot snapshot = resolveSnapshot(uri);
                if (snapshot == null) {
                    deliverResult(cb, null);
                    return;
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
        });
    }

    /**
     * Requests the definition location of the symbol at the given position.
     */
    public void requestDefinition(@NonNull String uri,
                                  @NonNull LspPosition pos,
                                  @Nullable CancellationToken token,
                                  @NonNull Callback<LspLocation> cb) {
        scheduler.runOnCpu(() -> {
            try {
                if (token != null && token.isCancelled()) return;
                TextSnapshot snapshot = resolveSnapshot(uri);
                if (snapshot == null) {
                    deliverResult(cb, null);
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
        });
    }

    /**
     * Requests available code actions for the given range and diagnostic context.
     * When {@link FeatureFlags#MODULAR_DIAGNOSTICS_ENABLED} is active, generates code-keyed quick fixes
     * directly from {@link Diagnostic#code} and {@link Diagnostic#data} payloads with zero re-parsing.
     */
    public void requestCodeAction(@NonNull String uri,
                                  @NonNull LspRange range,
                                  @NonNull List<Diagnostic> diagnostics,
                                  @NonNull Callback<List<CodeAction>> cb) {
        scheduler.runOnCpu(() -> {
            try {
                TextSnapshot snapshot = resolveSnapshot(uri);
                if (snapshot == null) {
                    deliverResult(cb, Collections.emptyList());
                    return;
                }

                List<CodeAction> actions = new ArrayList<>();

                // 1. Generate code-keyed quick fixes from diagnostic payloads without re-parsing
                if (FeatureFlags.MODULAR_DIAGNOSTICS_ENABLED) {
                    actions.addAll(generateCodeKeyedQuickFixes(uri, snapshot, diagnostics));
                }

                // 2. Query language extension providers for refactoring intentions and edits
                LanguageServiceProviderRegistry.CodeActionProvider provider =
                        extensionRegistry.getProviderRegistry().getCodeActionProvider(snapshot.getLanguageId());
                if (provider != null) {
                    List<CodeAction> providerActions = provider.provideCodeActions(snapshot, range, diagnostics, null);
                    if (providerActions != null && !providerActions.isEmpty()) {
                        actions.addAll(providerActions);
                    }
                }

                deliverResult(cb, actions);
            } catch (Throwable t) {
                deliverError(cb, t.getMessage());
            }
        });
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
                        String title = "Add import { " + missingSymbol + " } from '" + suggestedModule + "'";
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
                        String title = "Change to '" + suggestedProperty + "'";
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
                    String title = "Remove duplicate key" + (key != null && !key.isEmpty() ? " '" + key + "'" : "");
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
                        String title = "Insert closing tag </" + tag + ">";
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
    private TextSnapshot resolveSnapshot(@NonNull String uri) {
        TextSnapshot snapshot = documentStore.getSnapshot(uri);
        if (snapshot == null) {
            LspDocument doc = LspDocumentManager.getInstance().getDocument(uri);
            if (doc != null) {
                snapshot = documentStore.openDocument(doc.uri, doc.languageId, doc.version, doc.text);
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

    private <T> void deliverResult(@NonNull Callback<T> callback, @Nullable T result) {
        scheduler.runOnMain(() -> callback.onResult(result));
    }

    private <T> void deliverError(@NonNull Callback<T> callback, @Nullable String message) {
        scheduler.runOnMain(() -> callback.onError(message));
    }
}
