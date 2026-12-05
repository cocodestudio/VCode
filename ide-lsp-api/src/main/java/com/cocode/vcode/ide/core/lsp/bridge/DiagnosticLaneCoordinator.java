package com.cocode.vcode.ide.core.lsp.bridge;

import com.cocode.vcode.ide.core.diagnostic.DiagnosticCollector;
import com.cocode.vcode.ide.core.diagnostic.DiagnosticEngine;
import com.cocode.vcode.ide.core.diagnostic.DiagnosticLane;
import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.EditorBridgeCallback;
import com.cocode.vcode.ide.core.lsp.EditorHost;
import com.cocode.vcode.ide.core.lsp.model.CodeAction;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;
import com.cocode.vcode.ide.core.service.Callback;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.Scheduler;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.io.File;
import java.util.Collections;
import java.util.List;

/**
 * Coordinates dual-lane diagnostic debouncing (fast syntax vs. slow semantic passes), two-phase
 * line/column shifting during edits, lane cache invalidation, and quick-fix code action lookup.
 */
public final class DiagnosticLaneCoordinator {

    static final String JOB_DIAG_FAST = "diag-fast";
    static final String JOB_DIAG_SLOW = "diag-slow";
    static final String JOB_SYNC_WATCHDOG = "sync-watchdog";

    private final BridgeContext context;
    private volatile CancellationToken activeFastDiagnosticToken;
    private volatile CancellationToken activeSlowDiagnosticToken;
    private boolean diagnosticsEnabled = true;
    @Nullable
    private EditorBridgeCallback editorCallback;

    private final Runnable fastDiagnosticRunnable = () -> performLaneDiagnostics(DiagnosticLane.FAST);
    private final Runnable slowDiagnosticRunnable = () -> performLaneDiagnostics(DiagnosticLane.SLOW);

    public DiagnosticLaneCoordinator(@NonNull BridgeContext context) {
        this.context = context;
    }

    public void setEditorCallback(@Nullable EditorBridgeCallback callback) {
        this.editorCallback = callback;
        LanguageServiceFacade.getInstance().setDiagnosticInvalidationListener((uri, problems) -> {
            IdeScheduler.getInstance().runOnUi(() -> {
                EditorHost curEditor = context.getEditor();
                File latestFile = context.getCurrentFile();
                if (!context.isAttached() || curEditor == null || !diagnosticsEnabled || latestFile == null) return;
                String latestCanon = DiagnosticCollector.normalizeUriKey(latestFile.getAbsolutePath());
                if (uri.equals(latestFile.getAbsolutePath()) || uri.equals(latestCanon)) {
                    curEditor.applyDiagnostics(problems);
                    if (editorCallback != null) {
                        editorCallback.reportProblems(latestFile, problems);
                    }
                }
            });
        });
    }

    public boolean isDiagnosticsEnabled() {
        return diagnosticsEnabled;
    }

    public void setDiagnosticsEnabled(boolean enabled) {
        this.diagnosticsEnabled = enabled;
        if (!enabled) {
            cancelPendingDiagnostics();
            File currentFile = context.getCurrentFile();
            if (currentFile != null) {
                DiagnosticEngine.clearLaneCache(currentFile.getAbsolutePath());
            }
            EditorHost editor = context.getEditor();
            if (editor != null) editor.applyDiagnostics(Collections.emptyList());
            if (editorCallback != null && currentFile != null) {
                editorCallback.reportProblems(currentFile, Collections.emptyList());
            }
        }
    }

    public void cancelPendingDiagnostics() {
        context.getDebouncedJobs().cancel(JOB_DIAG_FAST);
        context.getDebouncedJobs().cancel(JOB_DIAG_SLOW);
        context.getDebouncedJobs().cancel(JOB_SYNC_WATCHDOG);
        if (activeFastDiagnosticToken != null) {
            activeFastDiagnosticToken.cancel();
            activeFastDiagnosticToken = null;
        }
        if (activeSlowDiagnosticToken != null) {
            activeSlowDiagnosticToken.cancel();
            activeSlowDiagnosticToken = null;
        }
    }

    public void scheduleInitialDiagnosticPasses() {
        cancelPendingDiagnostics();
        EditorHost editor = context.getEditor();
        if (!context.isAttached() || editor == null || !diagnosticsEnabled) return;
        File currentFile = context.getCurrentFile();
        if (editorCallback != null && currentFile != null) {
            editorCallback.reportDiagnosticLoading(currentFile);
        }
        context.getDebouncedJobs().schedule(JOB_DIAG_FAST, 0L, fastDiagnosticRunnable);
        context.getDebouncedJobs().schedule(JOB_DIAG_SLOW, 0L, slowDiagnosticRunnable);
    }

    public void rescheduleDebouncedDiagnosticPasses() {
        cancelPendingDiagnostics();
        EditorHost editor = context.getEditor();
        if (!context.isAttached() || editor == null || !diagnosticsEnabled) return;
        context.getDebouncedJobs().schedule(JOB_DIAG_FAST, Scheduler.FAST_DIAGNOSTIC_DEBOUNCE_MS, fastDiagnosticRunnable);
        context.getDebouncedJobs().schedule(JOB_DIAG_SLOW, Scheduler.SLOW_DIAGNOSTIC_DEBOUNCE_MS, slowDiagnosticRunnable);
    }

    public void shiftOnInsert(int line, int column, @Nullable CharSequence inserted) {
        File currentFile = context.getCurrentFile();
        EditorHost editor = context.getEditor();
        if (currentFile == null || editor == null) return;
        int startLine1 = line + 1;
        int startCol1 = column + 1;
        int[] delta = computeInsertDelta(startCol1, inserted);
        DiagnosticEngine.shiftCachedProblemsOnEdit(currentFile.getAbsolutePath(), startLine1, startCol1, delta[0], delta[1]);
        editor.applyDiagnostics(DiagnosticEngine.getMergedProblems(currentFile.getAbsolutePath()));
    }

    public void shiftOnDelete(int startLine, int startCol, int endLine, int endCol) {
        File currentFile = context.getCurrentFile();
        EditorHost editor = context.getEditor();
        if (currentFile == null || editor == null) return;
        int lineDelta = -(endLine - startLine);
        int colDelta = lineDelta == 0 ? -(endCol - startCol) : (startCol + 1) - (endCol + 1);
        DiagnosticEngine.shiftCachedProblemsOnEdit(
                currentFile.getAbsolutePath(), startLine + 1, startCol + 1, lineDelta, colDelta);
        editor.applyDiagnostics(DiagnosticEngine.getMergedProblems(currentFile.getAbsolutePath()));
    }

    public void shiftOnReplace(int startLine, int startCol, int endLine, int endCol, @Nullable CharSequence inserted) {
        File currentFile = context.getCurrentFile();
        EditorHost editor = context.getEditor();
        if (currentFile == null || editor == null) return;
        String path = currentFile.getAbsolutePath();
        int startLine1 = startLine + 1;
        int startCol1 = startCol + 1;
        int delLineDelta = -(endLine - startLine);
        int delColDelta = delLineDelta == 0 ? -(endCol - startCol) : (startCol + 1) - (endCol + 1);
        DiagnosticEngine.shiftCachedProblemsOnEdit(path, startLine1, startCol1, delLineDelta, delColDelta);
        if (inserted != null && inserted.length() > 0) {
            int[] delta = computeInsertDelta(startCol1, inserted);
            DiagnosticEngine.shiftCachedProblemsOnEdit(path, startLine1, startCol1, delta[0], delta[1]);
        }
        editor.applyDiagnostics(DiagnosticEngine.getMergedProblems(path));
    }

    private static int[] computeInsertDelta(int startCol1Based, @Nullable CharSequence inserted) {
        int newlines = 0;
        int lastNewlineIdx = -1;
        if (inserted != null) {
            for (int i = 0; i < inserted.length(); i++) {
                if (inserted.charAt(i) == '\n') {
                    newlines++;
                    lastNewlineIdx = i;
                }
            }
        }
        int colDelta;
        if (newlines == 0) {
            colDelta = inserted != null ? inserted.length() : 0;
        } else {
            int charsAfterLastNewline = inserted.length() - (lastNewlineIdx + 1);
            colDelta = (1 + charsAfterLastNewline) - startCol1Based;
        }
        return new int[]{newlines, colDelta};
    }

    void performLaneDiagnostics(@NonNull DiagnosticLane lane) {
        EditorHost editor = context.getEditor();
        if (!context.isAttached() || editor == null || !diagnosticsEnabled) return;
        if (context.isContentSyncPending()) {
            if (editor.isSettingText()) return;
            context.clearContentSyncPendingFlag();
        }
        File currentFile = context.getCurrentFile();
        Content content = editor.getContent();
        if (content == null || currentFile == null) {
            if (editorCallback != null && currentFile != null) {
                editorCallback.reportProblems(currentFile, Collections.emptyList());
            }
            return;
        }

        context.flushPendingChangesSync();
        final int capturedVersion = context.getDocVersion().get();
        final String currentUri = currentFile.getAbsolutePath();
        final FileType resolvedType = editor.getFileType() != null ? editor.getFileType() : context.getFileType();
        final Content.ContentSnapshot contentSnap = content.snapshot();

        final CancellationToken token = new CancellationToken();
        if (lane == DiagnosticLane.FAST) {
            if (activeFastDiagnosticToken != null) activeFastDiagnosticToken.cancel();
            activeFastDiagnosticToken = token;
        } else {
            if (activeSlowDiagnosticToken != null) activeSlowDiagnosticToken.cancel();
            activeSlowDiagnosticToken = token;
        }

        IdeScheduler.getInstance().runOnCompute(() -> {
            if (!context.isAttached() || token.isCancelled()) return;
            TextSnapshot doc = context.buildSnapshotFromContent(contentSnap, capturedVersion, currentUri, resolvedType);
            if (doc == null || isTextBlank(doc.getText())) {
                if (doc != null) {
                    DiagnosticEngine.clearLaneCache(currentUri);
                }
                IdeScheduler.getInstance().runOnUi(() -> {
                    EditorHost curEditor = context.getEditor();
                    File latest = context.getCurrentFile();
                    if (curEditor != null && latest != null && currentUri.equals(latest.getAbsolutePath())) {
                        if (doc != null) {
                            curEditor.applyDiagnostics(Collections.emptyList());
                        }
                        if (editorCallback != null) {
                            editorCallback.reportProblems(latest, Collections.emptyList());
                        }
                    }
                });
                return;
            }
            context.ensureDocumentOpen(doc);

            Callback<List<Problem>> laneCallback = new Callback<List<Problem>>() {
                @Override
                public void onResult(List<Problem> result) {
                    EditorHost curEditor = context.getEditor();
                    File latestFile = context.getCurrentFile();
                    if (!context.isAttached() || curEditor == null || !diagnosticsEnabled || token.isCancelled()) return;
                    if (latestFile == null || !currentUri.equals(latestFile.getAbsolutePath())) return;
                    if (capturedVersion != context.getDocVersion().get()) {
                        rescheduleSingleLane(lane);
                        return;
                    }
                    List<Problem> finalResult = result != null ? result : Collections.emptyList();
                    curEditor.applyDiagnostics(finalResult);
                    reportProblems(finalResult);
                }

                @Override
                public void onError(String errorMessage) {
                    if (token.isCancelled()) return;
                    EditorHost curEditor = context.getEditor();
                    File latestFile = context.getCurrentFile();
                    if (context.isAttached() && curEditor != null && latestFile != null
                            && currentUri.equals(latestFile.getAbsolutePath())) {
                        List<Problem> recovered = DiagnosticEngine.getMergedProblems(currentUri);
                        curEditor.applyDiagnostics(recovered);
                        reportProblems(recovered);
                    }
                    if (capturedVersion != context.getDocVersion().get()) rescheduleSingleLane(lane);
                }

                private void rescheduleSingleLane(DiagnosticLane targetLane) {
                    Runnable targetRunnable = targetLane == DiagnosticLane.FAST ? fastDiagnosticRunnable : slowDiagnosticRunnable;
                    String jobKey = targetLane == DiagnosticLane.FAST ? JOB_DIAG_FAST : JOB_DIAG_SLOW;
                    long delayMs = targetLane == DiagnosticLane.FAST
                            ? Scheduler.FAST_DIAGNOSTIC_DEBOUNCE_MS : Scheduler.SLOW_DIAGNOSTIC_DEBOUNCE_MS;
                    context.getDebouncedJobs().schedule(jobKey, delayMs, targetRunnable);
                }
            };

            if (lane == DiagnosticLane.FAST) {
                LanguageServiceFacade.getInstance().requestFastProblems(doc.getUri(), token, laneCallback);
            } else {
                LanguageServiceFacade.getInstance().requestSlowProblems(doc.getUri(), token, laneCallback);
            }
        });
    }

    private void reportProblems(@NonNull List<Problem> problems) {
        File latest = context.getCurrentFile();
        if (editorCallback != null && latest != null) {
            editorCallback.reportProblems(latest, problems);
        }
    }

    private static boolean isTextBlank(@Nullable String text) {
        if (text == null || text.isEmpty()) return true;
        for (int i = 0; i < text.length(); i++) {
            if (!Character.isWhitespace(text.charAt(i))) return false;
        }
        return true;
    }

    @NonNull
    public static List<CodeAction> getCodeActionsForProblem(@Nullable Problem problem, @Nullable EditorHost editor) {
        if (problem == null) return Collections.emptyList();
        File file = problem.getFile();
        if (file == null && editor != null && editor.getCurrentFile() != null) file = editor.getCurrentFile();
        if (file == null) return Collections.emptyList();

        FileType ft = (editor != null && editor.getFileType() != null)
                ? editor.getFileType() : FileType.fromExtension(file.getName());
        String langId = ft != null ? ft.getLspLanguageId() : "plaintext";

        int line = Math.max(0, problem.getLine() - 1);
        int col = Math.max(0, problem.getColumn() - 1);
        int length = Math.max(1, problem.getLength());
        LspRange range = new LspRange(line, col, line, col + length);
        Diagnostic diag = new Diagnostic(
                range, mapSeverityToLsp(problem.getSeverity()),
                problem.getCode() != null ? problem.getCode() : "", langId,
                problem.getMessage() != null ? problem.getMessage() : "", null, problem.getData());
        try {
            List<CodeAction> actions = LanguageServiceFacade.getInstance()
                    .requestCodeActionSync(file.getAbsolutePath(), range, Collections.singletonList(diag), 150);
            return actions != null ? actions : Collections.emptyList();
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    public static boolean hasCodeActionsForProblem(@Nullable Problem problem, @Nullable EditorHost editor) {
        return !getCodeActionsForProblem(problem, editor).isEmpty();
    }

    private static DiagnosticSeverity mapSeverityToLsp(@Nullable Problem.Severity severity) {
        if (severity == null) return DiagnosticSeverity.WARNING;
        switch (severity) {
            case ERROR: return DiagnosticSeverity.ERROR;
            case INFO: return DiagnosticSeverity.INFORMATION;
            case WARNING:
            default: return DiagnosticSeverity.WARNING;
        }
    }
}
