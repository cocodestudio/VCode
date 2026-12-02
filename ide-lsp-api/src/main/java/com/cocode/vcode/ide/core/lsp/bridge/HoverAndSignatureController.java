package com.cocode.vcode.ide.core.lsp.bridge;

import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.EditorHost;
import com.cocode.vcode.ide.core.lsp.LspCallback;
import com.cocode.vcode.ide.core.lsp.model.FormattingOptions;
import com.cocode.vcode.ide.core.lsp.model.Hover;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.model.SignatureHelp;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;
import com.cocode.vcode.ide.core.lsp.servers.HtmlEmbeddedProjector;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;
import com.cocode.vcode.ide.core.service.Callback;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.io.File;
import java.util.Collections;
import java.util.List;

/**
 * Coordinates parameter signature help scheduling, hover documentation, go-to-definition,
 * find-references, symbol rename queries, formatting, and embedded HTML script/style projection.
 */
public final class HoverAndSignatureController {

    static final String JOB_SIGNATURE_HELP = "signature-help";
    private static final String ERROR_NO_DOCUMENT = "No document";

    private final BridgeContext context;
    private final Runnable signatureHelpRunnable = this::performSignatureHelp;
    private volatile CancellationToken pendingFormattingToken;

    public HoverAndSignatureController(@NonNull BridgeContext context) {
        this.context = context;
    }

    public void scheduleSignatureHelp() {
        context.getDebouncedJobs().cancel(JOB_SIGNATURE_HELP);
        context.getDebouncedJobs().schedule(
                JOB_SIGNATURE_HELP, CompletionTriggerController.COMPLETION_DEBOUNCE_MS, signatureHelpRunnable);
    }

    public void cancelSignatureHelp() {
        context.getDebouncedJobs().cancel(JOB_SIGNATURE_HELP);
    }

    public void performSignatureHelp() {
        EditorHost editor = context.getEditor();
        File currentFile = context.getCurrentFile();
        if (!context.isAttached() || editor == null || !context.hasLspServer() || currentFile == null) return;
        Content content = editor.getContent();
        if (content == null) return;

        context.flushPendingChangesSync();
        final int requestVersion = context.getDocVersion().get();
        final CancellationToken token = new CancellationToken();
        final LspPosition pos = context.getCursorPosition();
        final int flatOffset = context.getCursorFlatOffset();
        final boolean isTextChange = context.isLastActionTextChange();
        final boolean isAlreadyVisible = editor.isSignatureHintVisible();
        final String currentUri = currentFile.getAbsolutePath();
        final FileType resolvedType = editor.getFileType() != null ? editor.getFileType() : context.getFileType();
        final Content.ContentSnapshot contentSnap = content.snapshot();

        IdeScheduler.getInstance().runOnCompute(() -> {
            if (token.isCancelled() || requestVersion != context.getDocVersion().get() || !context.isAttached()) return;
            TextSnapshot doc = context.buildSnapshotFromContent(contentSnap, requestVersion, currentUri, resolvedType);
            if (doc == null) return;
            context.ensureDocumentOpen(doc);

            LanguageServiceFacade.getInstance().requestSignatureHelp(doc.getUri(), pos, token, new Callback<SignatureHelp>() {
                @Override
                public void onResult(SignatureHelp result) {
                    EditorHost curEditor = context.getEditor();
                    if (requestVersion != context.getDocVersion().get()
                            || !context.isAttached() || curEditor == null || token.isCancelled()) {
                        return;
                    }
                    if (result != null && LanguageHub.getInstance().shouldDisplaySignatureHelp(
                            doc.getLanguageId(), doc.getText(), result.openParenOffset,
                            flatOffset, isTextChange, isAlreadyVisible)) {
                        curEditor.showSignatureHint(result);
                        return;
                    }
                    curEditor.dismissSignatureHint();
                }

                @Override
                public void onError(String errorMessage) {
                    if (token.isCancelled()) return;
                    EditorHost curEditor = context.getEditor();
                    if (context.isAttached() && curEditor != null && requestVersion == context.getDocVersion().get()) {
                        curEditor.dismissSignatureHint();
                    }
                }
            });
        });
    }

    public void requestDefinition(@Nullable LspCallback<LspLocation> callback) {
        dispatchCursorQuery(callback, (doc, pos, token, wrapped) ->
                LanguageServiceFacade.getInstance().requestDefinition(resolveProjectedDocument(doc, pos), pos, token, wrapped));
    }

    public void requestReferences(@Nullable LspCallback<List<LspLocation>> callback) {
        dispatchCursorQuery(callback, (doc, pos, token, wrapped) ->
                LanguageServiceFacade.getInstance().requestReferences(
                        resolveProjectedDocument(doc, pos), pos, token, new DefaultingListCallback<>(wrapped)));
    }

    public void requestRename(@Nullable LspCallback<List<LspLocation>> callback) {
        dispatchCursorQuery(callback, (doc, pos, token, wrapped) ->
                LanguageServiceFacade.getInstance().requestRename(
                        doc.getUri(), pos, token, new DefaultingListCallback<>(wrapped)));
    }

    public void requestHover(@Nullable LspCallback<Hover> callback) {
        dispatchCursorQuery(callback, (doc, pos, token, wrapped) ->
                LanguageServiceFacade.getInstance().requestHover(resolveProjectedDocument(doc, pos), pos, token, wrapped));
    }

    public void requestSignatureHelp(@Nullable LspCallback<SignatureHelp> callback) {
        EditorHost editor = context.getEditor();
        File currentFile = context.getCurrentFile();
        if (editor == null || currentFile == null || editor.getContent() == null) {
            if (callback != null) callback.onResult(null);
            return;
        }
        Content content = editor.getContent();
        context.flushPendingChangesSync();
        final int requestVersion = context.getDocVersion().get();
        final CancellationToken token = new CancellationToken();
        final Content.ContentSnapshot contentSnap = content.snapshot();
        final String currentUri = currentFile.getAbsolutePath();
        final FileType resolvedType = editor.getFileType() != null ? editor.getFileType() : context.getFileType();
        final LspPosition pos = context.getCursorPosition();

        IdeScheduler.getInstance().runOnCompute(() -> {
            if (token.isCancelled() || requestVersion != context.getDocVersion().get()) return;
            TextSnapshot doc = context.buildSnapshotFromContent(contentSnap, requestVersion, currentUri, resolvedType);
            if (doc == null) {
                IdeScheduler.getInstance().runOnUi(() -> {
                    if (requestVersion == context.getDocVersion().get() && !token.isCancelled() && callback != null) {
                        callback.onResult(null);
                    }
                });
                return;
            }
            context.ensureDocumentOpen(doc);
            LanguageServiceFacade.getInstance().requestSignatureHelp(doc.getUri(), pos, token,
                    new VersionedCallback<>(callback, token, requestVersion));
        });
    }

    public void requestFormatting(@Nullable LspCallback<List<TextEdit>> callback) {
        requestFormattingInternal(null, callback);
    }

    public void requestRangeFormatting(@NonNull LspRange range, @Nullable LspCallback<List<TextEdit>> callback) {
        requestFormattingInternal(range, callback);
    }

    private void requestFormattingInternal(@Nullable LspRange range, @Nullable LspCallback<List<TextEdit>> callback) {
        EditorHost editor = context.getEditor();
        File currentFile = context.getCurrentFile();
        if (editor == null || currentFile == null || editor.getContent() == null) {
            if (callback != null) callback.onResult(Collections.emptyList());
            return;
        }
        CancellationToken prev = pendingFormattingToken;
        if (prev != null) {
            prev.cancel();
        }
        Content content = editor.getContent();
        context.flushPendingChangesSync();
        final int requestVersion = context.getDocVersion().get();
        final CancellationToken token = new CancellationToken();
        pendingFormattingToken = token;
        final Content.ContentSnapshot contentSnap = content.snapshot();
        final String currentUri = currentFile.getAbsolutePath();
        final FileType resolvedType = editor.getFileType() != null ? editor.getFileType() : context.getFileType();
        final int tabSize = editor.getTabSize();

        IdeScheduler.getInstance().runOnCompute(() -> {
            if (token.isCancelled() || requestVersion != context.getDocVersion().get()) return;
            TextSnapshot doc = context.buildSnapshotFromContent(contentSnap, requestVersion, currentUri, resolvedType);
            if (doc == null) {
                IdeScheduler.getInstance().runOnUi(() -> {
                    if (requestVersion == context.getDocVersion().get() && !token.isCancelled() && callback != null) {
                        callback.onResult(Collections.emptyList());
                    }
                });
                return;
            }
            context.ensureDocumentOpen(doc);
            FormattingOptions opts = new FormattingOptions(tabSize, true);
            VersionedCallback<List<TextEdit>> versionedCb = new VersionedCallback<>(callback, token, requestVersion);
            if (range != null) {
                LanguageServiceFacade.getInstance().requestRangeFormatting(doc.getUri(), range, opts, token, versionedCb);
            } else {
                LanguageServiceFacade.getInstance().requestFormatting(doc.getUri(), opts, token, versionedCb);
            }
        });
    }

    @NonNull
    public TextSnapshot resolveProjectedDocument(@NonNull TextSnapshot doc, @Nullable LspPosition pos) {
        if (context.getFileType() == FileType.HTML || "html".equalsIgnoreCase(doc.getLanguageId())) {
            List<HtmlEmbeddedProjector.EmbeddedRegion> regions = HtmlEmbeddedProjector.findEmbeddedRegions(doc.getText());
            int cursorOffset = doc.toOffset(pos != null ? pos : new LspPosition(0, 0));
            HtmlEmbeddedProjector.EmbeddedRegion region = HtmlEmbeddedProjector.getRegionAt(regions, cursorOffset);
            if (region != null) {
                if (region.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_CSS) {
                    TextSnapshot css = HtmlEmbeddedProjector.createVirtualCssSnapshot(doc, regions);
                    if (css != null) return css;
                } else if (region.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS) {
                    TextSnapshot js = HtmlEmbeddedProjector.createVirtualJsSnapshot(doc, regions);
                    if (js != null) return js;
                }
            }
        }
        return doc;
    }

    private interface QueryExecutor<T> {
        void execute(@NonNull TextSnapshot doc, @NonNull LspPosition pos,
                     @NonNull CancellationToken token, @NonNull Callback<T> callback);
    }

    private <T> void dispatchCursorQuery(@Nullable LspCallback<T> callback, @NonNull QueryExecutor<T> executor) {
        EditorHost editor = context.getEditor();
        File currentFile = context.getCurrentFile();
        Content content = editor != null ? editor.getContent() : null;
        if (editor == null || currentFile == null || content == null) {
            if (callback != null) callback.onError(ERROR_NO_DOCUMENT);
            return;
        }
        context.flushPendingChangesSync();
        final int requestVersion = context.getDocVersion().get();
        final CancellationToken token = new CancellationToken();
        final Content.ContentSnapshot contentSnap = content.snapshot();
        final String currentUri = currentFile.getAbsolutePath();
        final FileType resolvedType = editor.getFileType() != null ? editor.getFileType() : context.getFileType();
        final LspPosition pos = context.getCursorPosition();

        IdeScheduler.getInstance().runOnCompute(() -> {
            if (token.isCancelled() || requestVersion != context.getDocVersion().get()) return;
            TextSnapshot doc = context.buildSnapshotFromContent(contentSnap, requestVersion, currentUri, resolvedType);
            if (doc == null) {
                IdeScheduler.getInstance().runOnUi(() -> {
                    if (requestVersion == context.getDocVersion().get() && !token.isCancelled() && callback != null) {
                        callback.onError(ERROR_NO_DOCUMENT);
                    }
                });
                return;
            }
            context.ensureDocumentOpen(doc);
            executor.execute(doc, pos, token, new VersionedCallback<>(callback, token, requestVersion));
        });
    }

    private final class VersionedCallback<T> implements Callback<T> {
        @Nullable private final LspCallback<T> delegate;
        @NonNull private final CancellationToken token;
        private final int expectedVersion;

        VersionedCallback(@Nullable LspCallback<T> delegate, @NonNull CancellationToken token, int expectedVersion) {
            this.delegate = delegate;
            this.token = token;
            this.expectedVersion = expectedVersion;
        }

        @Override
        public void onResult(T result) {
            if (expectedVersion != context.getDocVersion().get() || token.isCancelled() || delegate == null) return;
            delegate.onResult(result);
        }

        @Override
        public void onError(String errorMessage) {
            if (expectedVersion != context.getDocVersion().get() || token.isCancelled() || delegate == null) return;
            delegate.onError(errorMessage);
        }
    }

    private static final class DefaultingListCallback<E> implements Callback<List<E>> {
        @NonNull private final Callback<List<E>> delegate;

        DefaultingListCallback(@NonNull Callback<List<E>> delegate) {
            this.delegate = delegate;
        }

        @Override
        public void onResult(List<E> result) {
            delegate.onResult(result != null ? result : Collections.emptyList());
        }

        @Override
        public void onError(String errorMessage) {
            delegate.onError(errorMessage);
        }
    }
}
