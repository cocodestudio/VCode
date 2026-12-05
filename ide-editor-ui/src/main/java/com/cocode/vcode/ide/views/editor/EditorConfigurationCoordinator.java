package com.cocode.vcode.ide.views.editor;

import android.content.Context;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.events.Disposable;
import com.cocode.vcode.ide.core.events.DocumentEvent;
import com.cocode.vcode.ide.core.events.IdeEventBus;
import com.cocode.vcode.ide.core.lsp.UriNormalizer;
import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
import com.cocode.vcode.ide.core.lsp.model.FoldingRangeKind;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.platform.PlatformFileOps;
import com.cocode.vcode.ide.data.model.AppSettings;
import com.cocode.vcode.ide.utils.FontManager;
import com.cocode.vcode.ide.views.CodeEditorLayout;
import com.cocode.vcode.ide.views.LineNumberView;

import java.io.File;
import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Coordinates settings reconfiguration, font/gutter metrics, word-wrap toggling, code folding,
 * diagnostic problem lists, and external document reload/delete event subscriptions.
 */
public final class EditorConfigurationCoordinator {

    /**
     * Callbacks back to the hosting editor view for metric sync, layout/redraw, and reload actions.
     */
    public interface Host {
        @Nullable Context getViewContext();
        int getViewWidth();
        int getViewHeight();
        int getPaddingTopPx();
        int getScrollXPx();
        int getScrollYPx();
        void postToUi(@NonNull Runnable action);
        void postOnAnimation(@NonNull Runnable action);
        void requestViewLayout();
        void invalidateView();
        void postInvalidateView();
        void scrollToCoords(int x, int y);
        void setAdjustingScrollForConfiguration(boolean adjusting);
        void setCursorPosition(int line, int col, boolean select);
        void applySettingsFlags(@NonNull AppSettings settings);
        void applyTabSize(int tabSize);
        void syncMetrics(float fontSizeSp, float charWidth, float spaceWidth, int lineHeightPx);
        @Nullable File getCurrentFile();
        void reloadExternalContent(@NonNull String newContent, boolean fileDeleted);
    }

    private final EditorState state;
    private final VisualLayoutEngine visualLayoutEngine;
    private final EditorRenderer renderer;
    private final EditorHighlightController highlightController;
    private final EditorInputController inputController;
    private final Host host;

    private final List<Runnable> diagnosticsChangeListeners = new CopyOnWriteArrayList<>();
    @Nullable
    private CodeEditorLayout codeEditorLayout;
    @Nullable
    private LineNumberView lineNumberView;
    @Nullable
    private OnProblemRemovedListener onProblemRemovedListener;
    @Nullable
    private Disposable externalReloadSub;
    @Nullable
    private Disposable externalDeleteSub;

    public interface OnProblemRemovedListener {
        void onProblemRemoved(Problem problem);
    }

    public EditorConfigurationCoordinator(@NonNull EditorState state,
                                          @NonNull VisualLayoutEngine visualLayoutEngine,
                                          @NonNull EditorRenderer renderer,
                                          @NonNull EditorHighlightController highlightController,
                                          @NonNull EditorInputController inputController,
                                          @NonNull Host host) {
        this.state = state;
        this.visualLayoutEngine = visualLayoutEngine;
        this.renderer = renderer;
        this.highlightController = highlightController;
        this.inputController = inputController;
        this.host = host;
    }

    public void setCodeEditorLayout(@Nullable CodeEditorLayout layout) {
        this.codeEditorLayout = layout;
        syncLineMetricsToGutter();
    }

    public void setLineNumberView(@Nullable LineNumberView lineNumberView) {
        this.lineNumberView = lineNumberView;
        if (lineNumberView != null) {
            lineNumberView.setFoldingRanges(
                    state.getDecorations().foldingRanges,
                    state.getDecorations().collapsedStartLines);
        }
    }

    public void applyFontMetrics(float sizeSp, @Nullable Typeface typeface) {
        renderer.applyFontMetrics(host.getViewContext(), sizeSp, typeface);
        host.syncMetrics(sizeSp, renderer.getCharWidth(), renderer.getSpaceWidth(), renderer.getLineHeightPx());
    }

    public void syncLineMetricsToGutter() {
        Paint tp = renderer.getTextPaint();
        float textSizePx = tp != null ? tp.getTextSize() : 0f;
        Typeface typeface = tp != null ? tp.getTypeface() : null;
        int lineHeightPx = renderer.getLineHeightPx();
        if (codeEditorLayout != null) {
            codeEditorLayout.syncLineMetrics(lineHeightPx, textSizePx, typeface);
        } else if (lineNumberView != null) {
            if (typeface != null) lineNumberView.setTypeface(typeface);
            if (textSizePx > 0f) lineNumberView.setTextSize(textSizePx);
            lineNumberView.setLineHeight(lineHeightPx);
            lineNumberView.updateGutterWidth(state.getContent().lineCount());
            lineNumberView.invalidate();
        }
    }

    public void setTextSize(float sizeSp) {
        Typeface tf = renderer.getTextPaint().getTypeface();
        applyFontMetrics(sizeSp, tf);
        syncLineMetricsToGutter();
        visualLayoutEngine.invalidateAndRebuildVisualLayout();
        host.requestViewLayout();
        host.invalidateView();
    }

    public void reconfigureFromSettings(@Nullable AppSettings settings, float currentFontSizeSp,
                                        float currentCharWidth, int currentTabSize, boolean currentWordWrap) {
        if (settings == null) return;

        boolean wordWrapChanged = currentWordWrap != settings.wordWrap;
        boolean fontSizeChanged = Math.abs(currentFontSizeSp - settings.getFontSize()) > 0.01f;
        int scrollY = host.getScrollYPx();
        int oldLineHeight = renderer.getLineHeightPx();
        int topVisualRow = oldLineHeight > 0 ? scrollY / oldLineHeight : 0;
        int topLogicalLine = visualLayoutEngine.visualRowToLogicalLine(topVisualRow);
        int subRowOffset = oldLineHeight > 0 ? scrollY % oldLineHeight : 0;

        Typeface codeFont = renderer.getTextPaint().getTypeface();
        Context ctx = host.getViewContext();
        if (codeFont == null && ctx != null) {
            codeFont = FontManager.getInstance().getCodeFont(ctx);
        }

        applyFontMetrics(settings.getFontSize(), codeFont);
        host.applyTabSize(settings.tabSize);
        state.applySettings(settings);
        host.applySettingsFlags(settings);
        highlightController.setRainbowBrackets(settings.rainbowBrackets);
        setBracketHighlighting(settings.bracketHighlighting);
        setShowSquigglyLines(settings.enableDiagnostics && settings.showSquigglyLines);
        highlightController.setForceLargeFileHighlighting(settings.forceLargeFileHighlighting);
        syncLineMetricsToGutter();

        Content content = state.getContent();
        int lineCount = content.lineCount();
        float newCharWidth = renderer.getCharWidth();
        int lineHeightPx = renderer.getLineHeightPx();
        boolean charWidthOrTabChanged = Math.abs(newCharWidth - currentCharWidth) > 0.001f
                || settings.tabSize != currentTabSize;
        boolean shouldThrottleWrap = settings.wordWrap && charWidthOrTabChanged && lineCount > 500;

        if (shouldThrottleWrap) {
            int viewH = host.getViewHeight();
            if (viewH <= 0 && ctx != null && ctx.getResources() != null && ctx.getResources().getDisplayMetrics() != null) {
                viewH = ctx.getResources().getDisplayMetrics().heightPixels;
            }
            int visibleRowCount = Math.max(1, viewH / Math.max(1, lineHeightPx));
            int firstVisibleLine = Math.max(0, Math.min(lineCount - 1, topLogicalLine));
            int lastVisibleLine = Math.min(lineCount - 1, firstVisibleLine + visibleRowCount);
            visualLayoutEngine.rebuildVisualLayoutViewportWindow(
                    Math.max(0, firstVisibleLine - 10),
                    Math.min(lineCount - 1, lastVisibleLine + 50),
                    topLogicalLine, subRowOffset);
        } else {
            visualLayoutEngine.invalidateAndRebuildVisualLayout();
        }

        host.requestViewLayout();
        host.invalidateView();

        if (wordWrapChanged || fontSizeChanged) {
            int newTopVisualRow = visualLayoutEngine.visualRowOf(topLogicalLine);
            int targetScrollY = Math.max(0, newTopVisualRow * lineHeightPx + subRowOffset);
            boolean targetWordWrap = settings.wordWrap;
            host.postToUi(() -> {
                host.setAdjustingScrollForConfiguration(true);
                try {
                    host.scrollToCoords(targetWordWrap ? 0 : host.getScrollXPx(), targetScrollY);
                } finally {
                    host.setAdjustingScrollForConfiguration(false);
                }
            });
        }
    }

    public void setWordWrap(boolean wordWrap) {
        int lineHeightPx = renderer.getLineHeightPx();
        int scrollY = host.getScrollYPx();
        int topVisualRow = lineHeightPx > 0 ? scrollY / lineHeightPx : 0;
        int topLogicalLine = visualLayoutEngine.visualRowToLogicalLine(topVisualRow);
        int subRowOffset = lineHeightPx > 0 ? scrollY % lineHeightPx : 0;

        state.getConfig().wordWrap = wordWrap;
        visualLayoutEngine.rebuildVisualLayout();
        host.requestViewLayout();
        host.invalidateView();

        int newTopVisualRow = visualLayoutEngine.visualRowOf(topLogicalLine);
        int newScrollY = host.getPaddingTopPx() + newTopVisualRow * lineHeightPx + subRowOffset;
        host.postToUi(() -> host.scrollToCoords(
                wordWrap ? 0 : host.getScrollXPx(),
                Math.max(0, newScrollY - host.getPaddingTopPx())));
    }

    public void setShowSquigglyLines(boolean showSquigglyLines) {
        if (state.getConfig().showSquigglyLines != showSquigglyLines) {
            state.getConfig().showSquigglyLines = showSquigglyLines;
            host.invalidateView();
        }
    }

    public void setBracketHighlighting(boolean bracketHighlighting) {
        if (state.getConfig().bracketHighlighting != bracketHighlighting) {
            state.getConfig().bracketHighlighting = bracketHighlighting;
            if (!bracketHighlighting) {
                state.getDecorations().bracketMatchOpen = null;
                state.getDecorations().bracketMatchClose = null;
            } else {
                Content content = state.getContent();
                inputController.updateBracketMatch(content, content.flatOffset(state.getCursor()));
            }
            host.invalidateView();
        }
    }

    public void shiftFoldsForEdit(int editStartLine, int oldEndLine, int newEndLine) {
        if (state.getDecorations().foldingRanges.isEmpty()
                && state.getDecorations().collapsedStartLines.isEmpty()) {
            return;
        }
        state.shiftFoldsForEdit(editStartLine, oldEndLine, newEndLine);
        if (lineNumberView != null) {
            lineNumberView.setFoldingRanges(
                    state.getDecorations().foldingRanges,
                    state.getDecorations().collapsedStartLines);
        }
    }

    public void setFoldingRanges(@Nullable List<FoldingRange> ranges) {
        List<FoldingRange> safeRanges = ranges != null ? ranges : Collections.emptyList();
        state.getDecorations().foldingRanges = safeRanges;
        Set<Integer> pendingRestore = state.getDecorations().pendingRestoreCollapsedStartLines;
        if (pendingRestore != null) {
            state.getDecorations().collapsedStartLines.addAll(pendingRestore);
            state.getDecorations().pendingRestoreCollapsedStartLines = null;
        }
        if (!state.getDecorations().collapsedStartLines.isEmpty()) {
            Set<Integer> validStarts = new HashSet<>();
            for (int i = 0; i < safeRanges.size(); i++) {
                validStarts.add(safeRanges.get(i).startLine);
            }
            state.getDecorations().collapsedStartLines.retainAll(validStarts);
        }
        moveCursorOutOfCollapsedBlock();
        state.rebuildFoldPillMetadata();
        visualLayoutEngine.rebuildVisualLayout();
        if (lineNumberView != null) {
            lineNumberView.setFoldingRanges(
                    state.getDecorations().foldingRanges,
                    state.getDecorations().collapsedStartLines);
        }
        host.requestViewLayout();
        host.postInvalidateView();
    }

    public void toggleFold(int startLine) {
        if (state.getDecorations().collapsedStartLines.contains(startLine)) {
            state.getDecorations().collapsedStartLines.remove(startLine);
        } else {
            state.getDecorations().collapsedStartLines.add(startLine);
            moveCursorOutOfCollapsedBlock();
        }
        syncFoldVisualsAfterBulkChange();
    }

    public boolean toggleFoldAtCursor() {
        FoldingRange target = findEnclosingRange(state.getCursor().line, false, true);
        if (target == null) {
            return false;
        }
        toggleFold(target.startLine);
        return true;
    }

    public boolean foldInnermostAtCursor() {
        int line = state.getCursor().line;
        List<FoldingRange> ranges = state.getDecorations().foldingRanges;
        Set<Integer> collapsed = state.getDecorations().collapsedStartLines;
        FoldingRange best = null;
        for (int i = 0; i < ranges.size(); i++) {
            FoldingRange fr = ranges.get(i);
            if (fr != null && fr.startLine <= line && line <= fr.endLine
                    && !collapsed.contains(fr.startLine)) {
                if (best == null || fr.startLine > best.startLine) {
                    best = fr;
                }
            }
        }
        if (best == null) {
            return false;
        }
        collapsed.add(best.startLine);
        moveCursorOutOfCollapsedBlock();
        syncFoldVisualsAfterBulkChange();
        return true;
    }

    public boolean unfoldInnermostAtCursor() {
        FoldingRange target = findEnclosingRange(state.getCursor().line, true, true);
        if (target == null) {
            return false;
        }
        state.getDecorations().collapsedStartLines.remove(target.startLine);
        syncFoldVisualsAfterBulkChange();
        return true;
    }

    public boolean foldAll() {
        List<FoldingRange> ranges = state.getDecorations().foldingRanges;
        if (ranges.isEmpty()) {
            return false;
        }
        Set<Integer> collapsed = state.getDecorations().collapsedStartLines;
        int before = collapsed.size();
        for (int i = 0; i < ranges.size(); i++) {
            FoldingRange fr = ranges.get(i);
            if (fr != null) {
                collapsed.add(fr.startLine);
            }
        }
        if (collapsed.size() == before) {
            return false;
        }
        moveCursorOutOfCollapsedBlock();
        syncFoldVisualsAfterBulkChange();
        return true;
    }

    public boolean unfoldAll() {
        Set<Integer> collapsed = state.getDecorations().collapsedStartLines;
        if (collapsed.isEmpty()) {
            return false;
        }
        collapsed.clear();
        syncFoldVisualsAfterBulkChange();
        return true;
    }

    /**
     * Collapses all folding ranges at nesting depth {@code >= maxDepth} and expands shallower ones.
     *
     * @param maxDepth nesting depth to keep expanded (0 folds all, 1 keeps top-level expanded)
     */
    public boolean foldLevel(int maxDepth) {
        List<FoldingRange> ranges = state.getDecorations().foldingRanges;
        if (ranges.isEmpty()) {
            return false;
        }
        int threshold = Math.max(0, maxDepth);
        Set<Integer> nextCollapsed = new HashSet<>();
        Deque<Integer> endStack = new ArrayDeque<>();
        for (int i = 0; i < ranges.size(); i++) {
            FoldingRange fr = ranges.get(i);
            if (fr == null) {
                continue;
            }
            while (!endStack.isEmpty() && endStack.peek() < fr.startLine) {
                endStack.pop();
            }
            if (endStack.size() >= threshold) {
                nextCollapsed.add(fr.startLine);
            }
            endStack.push(fr.endLine);
        }
        Set<Integer> collapsed = state.getDecorations().collapsedStartLines;
        if (collapsed.equals(nextCollapsed)) {
            return false;
        }
        collapsed.clear();
        collapsed.addAll(nextCollapsed);
        moveCursorOutOfCollapsedBlock();
        syncFoldVisualsAfterBulkChange();
        return true;
    }

    public boolean foldAllComments() {
        return foldAllOfKind(FoldingRangeKind.COMMENT);
    }

    public boolean foldAllImports() {
        return foldAllOfKind(FoldingRangeKind.IMPORTS);
    }

    private boolean foldAllOfKind(@NonNull String kind) {
        List<FoldingRange> ranges = state.getDecorations().foldingRanges;
        if (ranges.isEmpty()) {
            return false;
        }
        Set<Integer> collapsed = state.getDecorations().collapsedStartLines;
        int before = collapsed.size();
        for (int i = 0; i < ranges.size(); i++) {
            FoldingRange fr = ranges.get(i);
            if (fr != null && kind.equals(fr.kind)) {
                collapsed.add(fr.startLine);
            }
        }
        if (collapsed.size() == before) {
            return false;
        }
        moveCursorOutOfCollapsedBlock();
        syncFoldVisualsAfterBulkChange();
        return true;
    }

    @NonNull
    public Set<Integer> getCollapsedStartLinesSnapshot() {
        Set<Integer> collapsed = state.getDecorations().collapsedStartLines;
        if (!collapsed.isEmpty()) {
            return new HashSet<>(collapsed);
        }
        Set<Integer> pending = state.getDecorations().pendingRestoreCollapsedStartLines;
        return pending != null ? new HashSet<>(pending) : new HashSet<>();
    }

    public void restoreCollapsedStartLines(@Nullable Set<Integer> startLines) {
        if (startLines == null || startLines.isEmpty()) {
            state.getDecorations().pendingRestoreCollapsedStartLines = null;
            return;
        }
        List<FoldingRange> ranges = state.getDecorations().foldingRanges;
        if (ranges.isEmpty()) {
            state.getDecorations().pendingRestoreCollapsedStartLines = new HashSet<>(startLines);
            return;
        }
        state.getDecorations().pendingRestoreCollapsedStartLines = null;
        Set<Integer> validStarts = new HashSet<>();
        for (int i = 0; i < ranges.size(); i++) {
            validStarts.add(ranges.get(i).startLine);
        }
        Set<Integer> collapsed = state.getDecorations().collapsedStartLines;
        collapsed.clear();
        for (Integer line : startLines) {
            if (line != null && validStarts.contains(line)) {
                collapsed.add(line);
            }
        }
        moveCursorOutOfCollapsedBlock();
        syncFoldVisualsAfterBulkChange();
    }

    @Nullable
    private FoldingRange findEnclosingRange(int line, boolean collapsedOnly, boolean innermost) {
        List<FoldingRange> ranges = state.getDecorations().foldingRanges;
        Set<Integer> collapsed = state.getDecorations().collapsedStartLines;
        FoldingRange best = null;
        for (int i = 0; i < ranges.size(); i++) {
            FoldingRange fr = ranges.get(i);
            if (fr == null) {
                continue;
            }
            if (collapsedOnly && !collapsed.contains(fr.startLine)) {
                continue;
            }
            if (fr.startLine <= line && line <= fr.endLine) {
                if (best == null || (innermost ? fr.startLine > best.startLine : fr.startLine < best.startLine)) {
                    best = fr;
                }
            }
        }
        return best;
    }

    private void moveCursorOutOfCollapsedBlock() {
        int cursorLine = state.getCursor().line;
        if (!state.isLineInsideCollapsedBlock(cursorLine)) {
            return;
        }
        FoldingRange outermost = findEnclosingRange(cursorLine, true, false);
        if (outermost != null) {
            host.setCursorPosition(outermost.startLine, state.getContent().lineLength(outermost.startLine), false);
        }
    }

    public boolean unfoldRangesContaining(int line) {
        if (!state.unfoldRangesContaining(line)) {
            return false;
        }
        syncFoldVisualsAfterBulkChange();
        return true;
    }

    public boolean unfoldRangesIntersecting(int startLine, int endLine) {
        if (!state.unfoldRangesIntersecting(startLine, endLine)) {
            return false;
        }
        syncFoldVisualsAfterBulkChange();
        return true;
    }

    private void syncFoldVisualsAfterBulkChange() {
        state.updateLineCollapsedMask(state.getContent().lineCount());
        state.rebuildFoldPillMetadata();
        visualLayoutEngine.rebuildVisualLayout();
        if (lineNumberView != null) {
            lineNumberView.setFoldingRanges(
                    state.getDecorations().foldingRanges,
                    state.getDecorations().collapsedStartLines);
        }
        host.requestViewLayout();
        host.invalidateView();
    }

    public void addDiagnosticsChangeListener(@Nullable Runnable listener) {
        if (listener != null && !diagnosticsChangeListeners.contains(listener)) {
            diagnosticsChangeListeners.add(listener);
        }
    }

    public void removeDiagnosticsChangeListener(@Nullable Runnable listener) {
        if (listener != null) diagnosticsChangeListeners.remove(listener);
    }

    public void setOnProblemRemovedListener(@Nullable OnProblemRemovedListener listener) {
        this.onProblemRemovedListener = listener;
    }

    public void applyDiagnostics(@Nullable List<Problem> problems) {
        state.getDecorations().currentProblems = problems != null ? new ArrayList<>(problems) : new ArrayList<>();
        state.rebuildFoldPillMetadata();
        host.invalidateView();
        notifyDiagnosticsChanged();
    }

    public void removeProblem(@Nullable Problem problem) {
        List<Problem> currentProblems = state.getDecorations().currentProblems;
        if (currentProblems == null || problem == null) return;
        boolean removed = currentProblems.remove(problem);
        if (!removed) {
            for (int i = 0; i < currentProblems.size(); i++) {
                Problem p = currentProblems.get(i);
                if (p.getLine() == problem.getLine()
                        && ((problem.getCode() != null && problem.getCode().equals(p.getCode()))
                        || (problem.getMessage() != null && problem.getMessage().equals(p.getMessage())))) {
                    currentProblems.remove(i);
                    removed = true;
                    break;
                }
            }
        }
        if (removed) {
            state.rebuildFoldPillMetadata();
            host.invalidateView();
            notifyDiagnosticsChanged();
            if (onProblemRemovedListener != null) {
                onProblemRemovedListener.onProblemRemoved(problem);
            }
        }
    }

    @NonNull
    public List<Problem> getProblemsAtCursor() {
        List<Problem> currentProblems = state.getDecorations().currentProblems;
        if (currentProblems == null || currentProblems.isEmpty()) return Collections.emptyList();
        int curLine = state.getCursor().line + 1;
        List<Problem> result = new ArrayList<>();
        for (Problem p : currentProblems) {
            if (p.getLine() == curLine) result.add(p);
        }
        return result;
    }

    private void notifyDiagnosticsChanged() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            for (Runnable listener : diagnosticsChangeListeners) listener.run();
        } else {
            host.postToUi(() -> {
                for (Runnable listener : diagnosticsChangeListeners) listener.run();
            });
        }
    }

    public void ensureExternalSyncSubscribed(@NonNull Object subscriberKey) {
        if (externalReloadSub != null && externalDeleteSub != null) return;
        WeakReference<Object> selfRef = new WeakReference<>(subscriberKey);
        IdeEventBus bus = IdeEventBus.getInstance();
        if (externalReloadSub == null) {
            final Disposable[] holder = new Disposable[1];
            Disposable sub = bus.subscribe(
                    DocumentEvent.DocumentExternalReloadEvent.class,
                    IdeEventBus.ThreadMode.MAIN,
                    event -> {
                        if (selfRef.get() == null) {
                            if (holder[0] != null) holder[0].dispose();
                            return;
                        }
                        if (matchesExternalSyncUri(event.getCanonicalUri())) {
                            host.reloadExternalContent(event.getNewText(), false);
                        }
                    });
            holder[0] = sub;
            externalReloadSub = sub;
        }
        if (externalDeleteSub == null) {
            final Disposable[] holder = new Disposable[1];
            Disposable sub = bus.subscribe(
                    DocumentEvent.DocumentExternalDeleteEvent.class,
                    IdeEventBus.ThreadMode.MAIN,
                    event -> {
                        if (selfRef.get() == null) {
                            if (holder[0] != null) holder[0].dispose();
                            return;
                        }
                        if (matchesExternalSyncUri(event.getCanonicalUri())) {
                            host.reloadExternalContent("", true);
                        }
                    });
            holder[0] = sub;
            externalDeleteSub = sub;
        }
    }

    public void unsubscribeExternalSync() {
        if (externalReloadSub != null) {
            externalReloadSub.dispose();
            externalReloadSub = null;
        }
        if (externalDeleteSub != null) {
            externalDeleteSub.dispose();
            externalDeleteSub = null;
        }
    }

    private boolean matchesExternalSyncUri(@Nullable String canonicalTarget) {
        if (canonicalTarget == null || canonicalTarget.isEmpty()) return false;
        File editorFile = host.getCurrentFile();
        if (editorFile == null) return false;
        String editorNorm = UriNormalizer.normalize(editorFile.getAbsolutePath());
        if (canonicalTarget.equals(editorNorm)) return true;
        return !UriNormalizer.isContentUri(canonicalTarget)
                && PlatformFileOps.isSameFile(editorFile, new File(canonicalTarget));
    }
}
