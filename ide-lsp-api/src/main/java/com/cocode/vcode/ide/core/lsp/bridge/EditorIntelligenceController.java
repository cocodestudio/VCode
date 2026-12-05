package com.cocode.vcode.ide.core.lsp.bridge;

import com.cocode.vcode.ide.core.diagnostic.DiagnosticEngine;
import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentChangeListener;
import com.cocode.vcode.ide.core.editor.text.EditOrigin;
import com.cocode.vcode.ide.core.editor.text.TextTransaction;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.EditorBridgeCallback;
import com.cocode.vcode.ide.core.lsp.EditorHost;
import com.cocode.vcode.ide.core.lsp.LspEditorBridge;
import com.cocode.vcode.ide.core.lsp.UriNormalizer;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.platform.PlatformFileOps;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.platform.concurrency.DebouncedJob;
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;
import com.cocode.vcode.ide.core.service.Callback;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.io.File;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Coordinates LSP bridge lifecycle, document open/change/close synchronization, snapshot caching,
 * workspace rename tracking, external reload/delete recovery, and routes work to
 * {@link CompletionTriggerController}, {@link DiagnosticLaneCoordinator}, and
 * {@link HoverAndSignatureController}.
 */
public final class EditorIntelligenceController implements BridgeContext {

    private static final String JOB_CHANGE_SYNC = "change-sync";
    private static final String JOB_PROJECT_INDEX = "project-index";
    private static final long PROJECT_INDEX_DEBOUNCE_MS = 150L;
    private static final long CHANGE_SYNC_DEBOUNCE_MS = 75L;

    private static final AtomicBoolean hasIndexedProject = new AtomicBoolean(false);

    @Nullable
    private final LspEditorBridge facadeOwner;
    private final AtomicInteger docVersion;
    private final DebouncedJob<String> debouncedJobs = new DebouncedJob<>(IdeScheduler.Lane.UI);

    private final CompletionTriggerController completionController = new CompletionTriggerController(this);
    private final DiagnosticLaneCoordinator diagnosticCoordinator = new DiagnosticLaneCoordinator(this);
    private final HoverAndSignatureController hoverAndSignatureController = new HoverAndSignatureController(this);

    private EditorHost editor;
    private File currentFile;
    private FileType fileType;
    private boolean attached = false;
    private boolean contentSyncPending = false;
    private boolean hasLspServer = false;
    private boolean lastActionWasTextChange = false;
    private int lastSyncedVersion = -1;
    private volatile long lastFlushedContentVersion = -1L;

    private final Object docSyncLock = new Object();
    private final Object snapshotCacheLock = new Object();
    private final Object foldingTokenLock = new Object();
    @Nullable
    private CancellationToken pendingFoldingToken;
    private volatile TextSnapshot cachedSnapshotDoc = null;
    private volatile int lastSnapshotVersion = -1;
    private volatile long lastSnapshotContentVersion = -1L;
    private volatile String lastSnapshotUri = null;

    private final Runnable changeSyncRunnable = this::performChangeSync;
    private final Runnable updateProjectIndexRunnable = this::updateProjectIndex;

    private final EditorHost.TextLoadListener textLoadListener = isLoading -> {
        if (isLoading) return;
        invalidateSnapshotCache();
        if (!contentSyncPending) return;
        contentSyncPending = false;
        if (!attached || editor == null) return;
        streamDidOpen();
        diagnosticCoordinator.scheduleInitialDiagnosticPasses();
    };

    private final Runnable cursorChangeListener = () -> {
        if (!attached || editor == null) return;
        lastActionWasTextChange = false;
        hoverAndSignatureController.scheduleSignatureHelp();
    };

    private final DocumentStore.DocumentListener documentStoreListener = new DocumentStore.DocumentListener() {
        @Override
        public void onDocumentRenamed(@NonNull String oldUri, @NonNull TextSnapshot newSnapshot) {
            handleDocumentRenamed(oldUri, newSnapshot);
        }
    };

    private final ContentChangeListener rawContentListener = new ContentChangeListener() {
        @Override
        public void onInsert(int line, int column, CharSequence inserted) {
            if (!attached || editor == null || currentFile == null) return;
            if (contentSyncPending || editor.isSettingText() || editor.isReloadingExternalContent()) return;
            EditOrigin origin = resolveLastTransactionOrigin();
            if (isExternalOrigin(origin)) {
                suppressPopupsForExternalOrigin();
                return;
            }
            diagnosticCoordinator.cancelPendingDiagnostics();
            cancelPendingFoldingRanges();
            synchronized (docSyncLock) {
                int newVersion = docVersion.incrementAndGet();
                LspPosition pos = new LspPosition(line, column);
                String text = inserted != null ? inserted.toString() : "";
                LanguageServiceFacade.getInstance().didChange(
                        currentFile.getAbsolutePath(), newVersion, new com.cocode.vcode.ide.core.lsp.model.LspRange(pos, pos), 0, text);
            }
            invalidateSnapshotCache();
            diagnosticCoordinator.shiftOnInsert(line, column, inserted);
            handleContentMutated(origin);
        }

        @Override
        public void onDelete(int startLine, int startColumn, int endLine, int endColumn) {
            if (!attached || editor == null || currentFile == null) return;
            if (contentSyncPending || editor.isSettingText() || editor.isReloadingExternalContent()) return;
            EditOrigin origin = resolveLastTransactionOrigin();
            if (isExternalOrigin(origin)) {
                suppressPopupsForExternalOrigin();
                return;
            }
            diagnosticCoordinator.cancelPendingDiagnostics();
            cancelPendingFoldingRanges();
            synchronized (docSyncLock) {
                int newVersion = docVersion.incrementAndGet();
                com.cocode.vcode.ide.core.lsp.model.LspRange range = new com.cocode.vcode.ide.core.lsp.model.LspRange(
                        new LspPosition(startLine, startColumn), new LspPosition(endLine, endColumn));
                LanguageServiceFacade.getInstance().didChange(currentFile.getAbsolutePath(), newVersion, range, 0, "");
            }
            invalidateSnapshotCache();
            diagnosticCoordinator.shiftOnDelete(startLine, startColumn, endLine, endColumn);
            handleContentMutated(origin);
        }

        @Override
        public void onReplace(int startLine, int startColumn, int endLine, int endColumn,
                              int deletedLength, CharSequence inserted) {
            if (!attached || editor == null || currentFile == null) return;
            if (contentSyncPending || editor.isSettingText() || editor.isReloadingExternalContent()) return;
            EditOrigin origin = resolveLastTransactionOrigin();
            if (isExternalOrigin(origin)) {
                suppressPopupsForExternalOrigin();
                return;
            }
            diagnosticCoordinator.cancelPendingDiagnostics();
            cancelPendingFoldingRanges();
            synchronized (docSyncLock) {
                int newVersion = docVersion.incrementAndGet();
                com.cocode.vcode.ide.core.lsp.model.LspRange range = new com.cocode.vcode.ide.core.lsp.model.LspRange(
                        new LspPosition(startLine, startColumn), new LspPosition(endLine, endColumn));
                String text = inserted != null ? inserted.toString() : "";
                LanguageServiceFacade.getInstance().didChange(currentFile.getAbsolutePath(), newVersion, range, deletedLength, text);
            }
            invalidateSnapshotCache();
            diagnosticCoordinator.shiftOnReplace(startLine, startColumn, endLine, endColumn, inserted);
            handleContentMutated(origin);
        }
    };

    public EditorIntelligenceController() {
        this(null, new AtomicInteger(0));
    }

    public EditorIntelligenceController(@Nullable LspEditorBridge facadeOwner, @NonNull AtomicInteger docVersion) {
        this.facadeOwner = facadeOwner;
        this.docVersion = docVersion;
    }

    @NonNull public CompletionTriggerController getCompletionController() { return completionController; }
    @NonNull public DiagnosticLaneCoordinator getDiagnosticCoordinator() { return diagnosticCoordinator; }
    @NonNull public HoverAndSignatureController getHoverAndSignatureController() { return hoverAndSignatureController; }

    public static void resetProjectSession() {
        hasIndexedProject.set(false);
    }

    public void setEditorCallback(@Nullable EditorBridgeCallback callback) {
        diagnosticCoordinator.setEditorCallback(callback);
    }

    public boolean isLspActive() {
        return hasLspServer;
    }

    public void attach(@NonNull EditorHost codeEditor) {
        detach();
        this.editor = codeEditor;
        this.fileType = codeEditor.getFileType();
        this.attached = true;
        if (facadeOwner != null) {
            codeEditor.setLspBridge(facadeOwner);
        }
        if (codeEditor.getContent() != null) {
            codeEditor.getContent().addChangeListener(rawContentListener);
        }
        codeEditor.addCursorChangeListener(cursorChangeListener);
        codeEditor.addTextLoadListener(textLoadListener);
        DocumentStore.getInstance().addListener(documentStoreListener);
        LanguageHub.getInstance().initialize();
    }

    public void setFile(@Nullable File file) {
        File previousFile = this.currentFile;
        if (previousFile != null) {
            final int prevVersion = docVersion.incrementAndGet();
            final File prevFile = previousFile;
            final Content prevContent = editor != null ? editor.getContent() : null;
            final Content.ContentSnapshot prevSnap = prevContent != null ? prevContent.snapshot() : null;
            final FileType prevFileType = this.fileType;
            final boolean isSwitchingFile = !previousFile.equals(file);
            if (isSwitchingFile) {
                String prevPath = previousFile.getAbsolutePath();
                DiagnosticEngine.clearLaneCache(prevPath);
                LanguageServiceFacade.getInstance().didClose(prevPath);
            }
            if (prevSnap != null || isSwitchingFile) {
                IdeScheduler.getInstance().runOnCompute(() -> {
                    if (prevSnap != null) {
                        TextSnapshot doc = buildSnapshotFromContent(
                                prevSnap, prevVersion, prevFile.getAbsolutePath(), prevFileType, false);
                        if (doc != null) WorkspaceIndex.getInstance().updateDocument(doc);
                    }
                    if (isSwitchingFile) {
                        WorkspaceIndex.getInstance().flushFileSegmentToDisk(prevFile);
                    }
                });
            }
        }

        this.currentFile = file;
        this.fileType = editor != null ? editor.getFileType() : fileType;
        invalidateSnapshotCache();

        if (file != null) {
            String uri = file.getAbsolutePath();
            boolean incrementalWillRun = !hasIndexedProject.get();
            if (!incrementalWillRun && WorkspaceIndex.getInstance().getDocument(uri) == null) {
                final File fileRef = file;
                IdeScheduler.getInstance().runOnIo(() -> WorkspaceIndex.getInstance().indexFile(fileRef));
            }
        }

        String languageId = this.fileType != null ? this.fileType.getLspLanguageId() : "plaintext";
        hasLspServer = LanguageServiceFacade.getInstance().hasLanguageSupport(languageId);
        if (file != null && hasIndexedProject.compareAndSet(false, true)) {
            File projectRoot = PlatformFileOps.findProjectRoot(file);
            if (projectRoot == null) projectRoot = file.getParentFile();
            WorkspaceIndex.getInstance().indexProjectIncremental(projectRoot);
        }

        diagnosticCoordinator.cancelPendingDiagnostics();
        cancelPendingFoldingRanges();
        this.contentSyncPending = (file != null);
        if (contentSyncPending) {
            final File expectedFile = file;
            debouncedJobs.schedule(DiagnosticLaneCoordinator.JOB_SYNC_WATCHDOG, 800L, () -> {
                if (contentSyncPending && attached && editor != null && !editor.isSettingText()
                        && expectedFile.equals(currentFile)) {
                    contentSyncPending = false;
                    streamDidOpen();
                    diagnosticCoordinator.scheduleInitialDiagnosticPasses();
                }
            });
        }
    }

    public void clearContentSyncPending() {
        if (!attached || !contentSyncPending) return;
        contentSyncPending = false;
        streamDidOpen();
        diagnosticCoordinator.scheduleInitialDiagnosticPasses();
    }

    public void onExternalContentReloaded() {
        if (!attached || editor == null || currentFile == null) return;
        contentSyncPending = false;
        completionController.cancelPendingCompletion();
        diagnosticCoordinator.cancelPendingDiagnostics();
        cancelPendingFoldingRanges();
        debouncedJobs.cancel(JOB_CHANGE_SYNC);
        debouncedJobs.cancel(JOB_PROJECT_INDEX);

        String path = currentFile.getAbsolutePath();
        int storeVersion = DocumentStore.getInstance().getDocumentVersion(path);
        docVersion.updateAndGet(v -> Math.max(v, Math.max(0, storeVersion)) + 1);
        invalidateSnapshotCache();
        DiagnosticEngine.clearLaneCache(path);

        streamDidOpen();
        diagnosticCoordinator.scheduleInitialDiagnosticPasses();
    }

    public void onExternalFileDeleted() {
        if (!attached || currentFile == null) return;
        contentSyncPending = false;
        completionController.cancelPendingCompletion();
        diagnosticCoordinator.cancelPendingDiagnostics();
        cancelPendingFoldingRanges();
        debouncedJobs.cancel(JOB_CHANGE_SYNC);
        debouncedJobs.cancel(JOB_PROJECT_INDEX);

        String path = currentFile.getAbsolutePath();
        String normalizedUri = UriNormalizer.normalize(path);
        String targetUri = normalizedUri != null ? normalizedUri : path;
        invalidateSnapshotCache();
        DiagnosticEngine.clearLaneCache(targetUri);
        DiagnosticEngine.clearLaneCache(path);
        LanguageServiceFacade.getInstance().didClose(targetUri);
    }

    public void detach() {
        attached = false;
        contentSyncPending = false;
        diagnosticCoordinator.cancelPendingDiagnostics();
        completionController.cancelPendingCompletion();
        cancelPendingFoldingRanges();
        debouncedJobs.cancel(JOB_CHANGE_SYNC);
        hoverAndSignatureController.cancelSignatureHelp();
        debouncedJobs.cancel(JOB_PROJECT_INDEX);
        if (editor != null) {
            if (editor.getContent() != null) {
                editor.getContent().removeChangeListener(rawContentListener);
            }
            editor.setLspBridge(null);
            editor.removeCursorChangeListener(cursorChangeListener);
            editor.removeTextLoadListener(textLoadListener);
            editor.dismissAutoCompletePopup();
            editor.dismissSignatureHint();
            editor = null;
        }
        DocumentStore.getInstance().removeListener(documentStoreListener);
        invalidateSnapshotCache();
    }

    public void reset() {
        if (currentFile != null) {
            LanguageServiceFacade.getInstance().didClose(currentFile.getAbsolutePath());
        }
        detach();
        currentFile = null;
        invalidateSnapshotCache();
    }

    public void notifyFileSaved(@Nullable File savedFile) {
        if (savedFile == null) return;
        String lang = fileType != null ? fileType.getLspLanguageId() : "plaintext";
        LanguageServiceFacade.getInstance().didSave(savedFile.getAbsolutePath(), lang);
    }

    @Override
    public void flushPendingChangesSync() {
        debouncedJobs.cancel(JOB_CHANGE_SYNC);
        if (editor == null || currentFile == null) return;
        if (contentSyncPending && editor.isSettingText()) return;
        Content content = editor.getContent();
        if (content == null) return;
        String normalizedUri = UriNormalizer.normalize(currentFile.getAbsolutePath());
        if (normalizedUri == null) return;

        synchronized (docSyncLock) {
            long currentContentVersion = content.getVersion();
            int currentDocVersion = docVersion.get();
            TextSnapshot existing = DocumentStore.getInstance().getSnapshot(normalizedUri);
            FileType resolvedType = editor.getFileType() != null ? editor.getFileType() : fileType;
            String languageId = resolvedType != null ? resolvedType.getLspLanguageId() : "plaintext";

            boolean hasPendingChange = currentDocVersion > lastSyncedVersion
                    || currentContentVersion != lastFlushedContentVersion
                    || existing == null
                    || ("plaintext".equals(existing.getLanguageId()) && !"plaintext".equals(languageId));
            if (!hasPendingChange) return;

            int committedVersion = docVersion.incrementAndGet();
            LanguageServiceFacade.getInstance().didChange(normalizedUri, languageId, committedVersion, content.snapshot());
            lastSyncedVersion = committedVersion;
            lastFlushedContentVersion = currentContentVersion;
        }
        invalidateSnapshotCache();
    }

    @Nullable
    private EditOrigin resolveLastTransactionOrigin() {
        Content content = editor != null ? editor.getContent() : null;
        TextTransaction tx = content != null ? content.getLastTransaction() : null;
        return tx != null ? tx.origin() : null;
    }

    private static boolean isExternalOrigin(@Nullable EditOrigin origin) {
        return origin == EditOrigin.EXTERNAL_RELOAD || origin == EditOrigin.EXTERNAL_DELETE;
    }

    private void suppressPopupsForExternalOrigin() {
        completionController.cancelPendingCompletion();
        hoverAndSignatureController.cancelSignatureHelp();
        if (editor != null) {
            editor.dismissAutoCompletePopup();
            editor.dismissSignatureHint();
        }
    }

    private void handleContentMutated(@Nullable EditOrigin origin) {
        if (!attached || editor == null) return;
        lastActionWasTextChange = true;
        completionController.cancelPendingCompletion();
        debouncedJobs.cancel(JOB_CHANGE_SYNC);
        debouncedJobs.schedule(JOB_CHANGE_SYNC, CHANGE_SYNC_DEBOUNCE_MS, changeSyncRunnable);
        diagnosticCoordinator.rescheduleDebouncedDiagnosticPasses();
        debouncedJobs.cancel(JOB_PROJECT_INDEX);
        debouncedJobs.schedule(JOB_PROJECT_INDEX, PROJECT_INDEX_DEBOUNCE_MS, updateProjectIndexRunnable);

        completionController.handleContentMutationCompletion(editor, origin);
        if (CompletionTriggerController.shouldSuppressCompletion(origin)
                || editor.isProgrammaticChange()
                || editor.isUndoRedoActive()
                || editor.isApplyingHighlight()) {
            hoverAndSignatureController.cancelSignatureHelp();
            return;
        }
        hoverAndSignatureController.scheduleSignatureHelp();
    }

    private void handleDocumentRenamed(@NonNull String oldUri, @NonNull TextSnapshot newSnapshot) {
        if (currentFile == null) return;
        String normCurrent = UriNormalizer.normalize(currentFile.getAbsolutePath());
        if (normCurrent != null && normCurrent.equals(oldUri)) {
            String newUri = newSnapshot.getUri();
            String cleanPath = newUri.startsWith("file://") ? newUri.substring(7) : newUri;
            File newFile = new File(cleanPath);
            currentFile = newFile;
            invalidateSnapshotCache();
            if (editor != null) {
                if (IdeScheduler.getInstance().isMainThread()) {
                    editor.setCurrentFile(newFile);
                } else {
                    IdeScheduler.getInstance().runOnUi(() -> {
                        if (editor != null && newFile.equals(currentFile)) editor.setCurrentFile(newFile);
                    });
                }
            }
        }
    }

    private void performChangeSync() {
        if (!attached || editor == null || currentFile == null) return;
        if (contentSyncPending && editor.isSettingText()) return;
        Content content = editor.getContent();
        if (content == null) return;
        String normalizedUri = UriNormalizer.normalize(currentFile.getAbsolutePath());
        if (normalizedUri == null) return;

        long expectedVersion;
        synchronized (docSyncLock) {
            long currentContentVersion = content.getVersion();
            expectedVersion = currentContentVersion;
            int currentDocVersion = docVersion.get();
            TextSnapshot existing = DocumentStore.getInstance().getSnapshot(normalizedUri);
            FileType resolvedType = editor.getFileType() != null ? editor.getFileType() : fileType;
            String languageId = resolvedType != null ? resolvedType.getLspLanguageId() : "plaintext";

            boolean hasPendingChange = currentDocVersion > lastSyncedVersion
                    || currentContentVersion != lastFlushedContentVersion
                    || existing == null
                    || ("plaintext".equals(existing.getLanguageId()) && !"plaintext".equals(languageId));
            if (!hasPendingChange) return;

            int committedVersion = currentDocVersion > lastSyncedVersion
                    ? currentDocVersion : docVersion.incrementAndGet();
            LanguageServiceFacade.getInstance().didChange(normalizedUri, languageId, committedVersion, content.snapshot());
            lastSyncedVersion = committedVersion;
            lastFlushedContentVersion = currentContentVersion;
        }
        invalidateSnapshotCache();

        requestAndApplyFoldingRanges(currentFile.getAbsolutePath(), expectedVersion);
    }

    @Override
    public void streamDidOpen() {
        if (!attached || editor == null || currentFile == null) return;
        Content content = editor.getContent();
        if (content == null) return;
        final Content.ContentSnapshot contentSnap = content.snapshot();
        final int capturedVersion = docVersion.get();
        final String currentUri = currentFile.getAbsolutePath();
        final FileType resolvedType = editor.getFileType() != null ? editor.getFileType() : fileType;
        lastSyncedVersion = capturedVersion;
        lastFlushedContentVersion = contentSnap.getVersion();

        IdeScheduler.getInstance().runOnCompute(() -> {
            if (!attached) return;
            if (capturedVersion != docVersion.get()) {
                IdeScheduler.getInstance().runOnUi(() -> {
                    if (attached && currentFile != null && currentUri.equals(currentFile.getAbsolutePath())) {
                        streamDidOpen();
                    }
                });
                return;
            }
            TextSnapshot doc = buildSnapshotFromContent(contentSnap, capturedVersion, currentUri, resolvedType);
            if (doc == null) return;
            synchronized (docSyncLock) {
                if (!attached || capturedVersion != docVersion.get()) {
                    return;
                }
                LanguageServiceFacade.getInstance().didOpen(doc.getUri(), doc.getLanguageId(), doc.getVersion(), doc.getText());
            }
            requestAndApplyFoldingRanges(doc.getUri(), contentSnap.getVersion());
        });
    }

    public void cancelPendingFoldingRanges() {
        CancellationToken prev;
        synchronized (foldingTokenLock) {
            prev = pendingFoldingToken;
            pendingFoldingToken = null;
        }
        if (prev != null) {
            prev.cancel();
        }
    }

    @Nullable
    private static String normalizeUri(@Nullable String pathOrUri) {
        if (pathOrUri == null || pathOrUri.isEmpty()) {
            return null;
        }
        String norm = UriNormalizer.normalize(pathOrUri);
        return norm != null ? norm : pathOrUri;
    }

    public void requestAndApplyFoldingRanges(@NonNull String uri, long expectedVersion) {
        final String expectedUri = normalizeUri(uri);
        if (expectedUri == null) {
            return;
        }
        final CancellationToken requestToken = new CancellationToken();
        final CancellationToken previousToken;
        synchronized (foldingTokenLock) {
            previousToken = pendingFoldingToken;
            pendingFoldingToken = requestToken;
        }
        if (previousToken != null) {
            previousToken.cancel();
        }

        LanguageServiceFacade.getInstance().requestFoldingRanges(uri, requestToken, new Callback<List<FoldingRange>>() {
            @Override
            public void onResult(List<FoldingRange> ranges) {
                if (requestToken.isCancelled()) {
                    return;
                }
                IdeScheduler.getInstance().runOnUi(() -> {
                    synchronized (foldingTokenLock) {
                        if (pendingFoldingToken == requestToken) {
                            pendingFoldingToken = null;
                        }
                    }
                    if (requestToken.isCancelled() || !attached || editor == null) {
                        return;
                    }
                    File activeFile = currentFile;
                    String activeUri = activeFile != null ? normalizeUri(activeFile.getAbsolutePath()) : null;
                    Content liveContent = editor.getContent();
                    if (activeUri == null || !expectedUri.equals(activeUri)
                            || liveContent == null || liveContent.getVersion() != expectedVersion) {
                        return;
                    }
                    editor.setFoldingRanges(ranges != null ? ranges : Collections.emptyList());
                });
            }

            @Override
            public void onError(String errorMessage) {
                synchronized (foldingTokenLock) {
                    if (pendingFoldingToken == requestToken) {
                        pendingFoldingToken = null;
                    }
                }
            }
        });
    }

    private void updateProjectIndex() {
        if (!attached || editor == null || currentFile == null) return;
        Content content = editor.getContent();
        if (content == null) return;
        final Content.ContentSnapshot contentSnap = content.snapshot();
        final int capturedVersion = docVersion.get();
        final String currentUri = currentFile.getAbsolutePath();
        final FileType resolvedType = editor.getFileType() != null ? editor.getFileType() : fileType;

        IdeScheduler.getInstance().runOnCompute(() -> {
            if (capturedVersion != docVersion.get() || !attached) return;
            TextSnapshot doc = buildSnapshotFromContent(contentSnap, capturedVersion, currentUri, resolvedType);
            if (doc != null) WorkspaceIndex.getInstance().updateDocument(doc);
        });
    }

    @Override
    public void ensureDocumentOpen(@Nullable TextSnapshot doc) {
        if (doc == null) return;
        // Never allow an older diagnostic snapshot to overwrite newer main-thread edits in DocumentStore.
        synchronized (docSyncLock) {
            if (!attached || doc.getVersion() != docVersion.get()) {
                return;
            }
            TextSnapshot existingSnap = DocumentStore.getInstance().getSnapshot(doc.getUri());
            boolean needsOpen = existingSnap == null
                    || ("plaintext".equals(existingSnap.getLanguageId()) && !"plaintext".equals(doc.getLanguageId()));
            if (needsOpen) {
                LanguageServiceFacade.getInstance().didOpen(doc.getUri(), doc.getLanguageId(), doc.getVersion(), doc.getText());
            } else if (existingSnap.getVersion() < doc.getVersion()) {
                LanguageServiceFacade.getInstance().didChange(doc.getUri(), doc.getText(), doc.getVersion());
            }
        }
    }

    public void invalidateSnapshotCache() {
        synchronized (snapshotCacheLock) {
            cachedSnapshotDoc = null;
            lastSnapshotVersion = -1;
            lastSnapshotContentVersion = -1L;
            lastSnapshotUri = null;
        }
    }

    @Nullable
    @Override
    public TextSnapshot buildSnapshotFromContent(@Nullable Content.ContentSnapshot snap, int capturedVersion,
                                                 @Nullable String currentUri, @Nullable FileType effectiveType) {
        return buildSnapshotFromContent(snap, capturedVersion, currentUri, effectiveType, true);
    }

    @Nullable
    private TextSnapshot buildSnapshotFromContent(@Nullable Content.ContentSnapshot snap, int capturedVersion,
                                                  @Nullable String currentUri, @Nullable FileType effectiveType,
                                                  boolean updateCache) {
        if (snap == null || currentUri == null) return null;
        final long capturedContentVersion = snap.getVersion();
        if (updateCache) {
            synchronized (snapshotCacheLock) {
                if (cachedSnapshotDoc != null && capturedVersion == lastSnapshotVersion
                        && capturedContentVersion == lastSnapshotContentVersion
                        && currentUri.equals(lastSnapshotUri)) {
                    return cachedSnapshotDoc;
                }
            }
        }
        String text = snap.toText();
        FileType resolvedType = effectiveType != null ? effectiveType : fileType;
        String languageId = resolvedType != null ? resolvedType.getLspLanguageId() : "plaintext";
        TextSnapshot doc = new TextSnapshot(currentUri, capturedVersion, languageId, text, snap.toOffsetIndexCache());
        if (updateCache) {
            synchronized (snapshotCacheLock) {
                if (capturedVersion > lastSnapshotVersion
                        || (capturedVersion == lastSnapshotVersion && capturedContentVersion >= lastSnapshotContentVersion)
                        || !currentUri.equals(lastSnapshotUri)) {
                    cachedSnapshotDoc = doc;
                    lastSnapshotVersion = capturedVersion;
                    lastSnapshotContentVersion = capturedContentVersion;
                    lastSnapshotUri = currentUri;
                }
            }
        }
        return doc;
    }

    @Nullable
    public TextSnapshot buildSnapshot() {
        if (editor == null || currentFile == null) return null;
        int currentVersion = docVersion.get();
        Content content = editor.getContent();
        long currentContentVersion = content != null ? content.getVersion() : -1L;
        String currentUri = currentFile.getAbsolutePath();

        synchronized (snapshotCacheLock) {
            if (cachedSnapshotDoc != null && currentVersion == lastSnapshotVersion
                    && currentContentVersion == lastSnapshotContentVersion
                    && currentUri.equals(lastSnapshotUri)) {
                return cachedSnapshotDoc;
            }
        }
        String text;
        TextSnapshot facadeSnap = currentVersion > 0
                ? LanguageServiceFacade.getInstance().resolveSnapshot(currentUri) : null;
        if (facadeSnap != null && facadeSnap.getVersion() == currentVersion) {
            text = facadeSnap.getText();
        } else if (content != null) {
            text = content.snapshot().toText();
        } else {
            text = editor.getText() != null ? editor.getText().toString() : "";
        }
        String languageId = fileType != null ? fileType.getLspLanguageId() : "plaintext";
        TextSnapshot doc = new TextSnapshot(currentUri, currentVersion, languageId, text);
        synchronized (snapshotCacheLock) {
            cachedSnapshotDoc = doc;
            lastSnapshotVersion = currentVersion;
            lastSnapshotContentVersion = currentContentVersion;
            lastSnapshotUri = currentUri;
        }
        return doc;
    }

    @Nullable public TextSnapshot getCachedSnapshotDoc() { return cachedSnapshotDoc; }
    public int getLastSnapshotVersion() { return lastSnapshotVersion; }
    @Override public boolean isAttached() { return attached; }
    @Nullable @Override public EditorHost getEditor() { return editor; }
    @Nullable @Override public File getCurrentFile() { return currentFile; }
    @Nullable @Override public FileType getFileType() { return fileType; }
    @Override public boolean hasLspServer() { return hasLspServer; }
    @NonNull @Override public AtomicInteger getDocVersion() { return docVersion; }
    @NonNull @Override public DebouncedJob<String> getDebouncedJobs() { return debouncedJobs; }
    @Override public boolean isLastActionTextChange() { return lastActionWasTextChange; }
    @Override public boolean isContentSyncPending() { return contentSyncPending; }
    @Override public void clearContentSyncPendingFlag() { contentSyncPending = false; }

    @NonNull
    @Override
    public LspPosition getCursorPosition() {
        if (editor == null) return new LspPosition(0, 0);
        try {
            return new LspPosition(editor.getCursorLine(), editor.getCursorColumn());
        } catch (Exception e) {
            return new LspPosition(0, 0);
        }
    }

    @Override
    public int getCursorFlatOffset() {
        if (editor == null) return 0;
        try {
            return editor.getSelectionStart();
        } catch (Exception e) {
            return 0;
        }
    }
}
