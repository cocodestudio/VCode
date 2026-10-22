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
import com.cocode.vcode.ide.core.model.Problem;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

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

                LanguageServiceProviderRegistry.CodeActionProvider provider =
                        extensionRegistry.getProviderRegistry().getCodeActionProvider(snapshot.getLanguageId());
                if (provider != null) {
                    List<CodeAction> actions = provider.provideCodeActions(snapshot, range, diagnostics, null);
                    deliverResult(cb, actions != null ? actions : Collections.emptyList());
                } else {
                    deliverResult(cb, Collections.emptyList());
                }
            } catch (Throwable t) {
                deliverError(cb, t.getMessage());
            }
        });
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
