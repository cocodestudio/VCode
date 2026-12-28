package com.cocode.vcode.ide.views.editor;

import android.content.Context;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewParent;
import android.view.inputmethod.CursorAnchorInfo;
import android.view.inputmethod.InputMethodManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentChangeListener;
import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.core.editor.text.UndoStack;
import com.cocode.vcode.ide.core.keybinding.KeyCommand;
import com.cocode.vcode.ide.core.keybinding.ModalKeyTarget;
import com.cocode.vcode.ide.core.lsp.LspEditorBridge;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;
import com.cocode.vcode.ide.core.snippet.SnippetSession;
import com.cocode.vcode.ide.core.snippet.ast.ParsedSnippet;
import com.cocode.vcode.ide.data.model.AppSettings;

import java.io.File;
import java.util.List;

/**
 * Unified adapter implementing all controller {@code Host} interfaces against a single
 * {@link Callbacks} contract so {@link com.cocode.vcode.ide.views.CodeEditText} stays a thin View shell.
 */
public final class EditorHostAdapter implements
        VisualLayoutEngine.Host,
        EditorTouchController.Host,
        EditorPopupCoordinator.Host,
        EditorHighlightController.Host,
        EditorSnippetCoordinator.Host,
        EditorNavigationController.Host,
        EditorEditCommands.Host,
        EditorDocumentMutations.Host,
        EditorInputController.Host,
        EditorConfigurationCoordinator.Host {

    /**
     * Minimal View-level callbacks exposed by {@link com.cocode.vcode.ide.views.CodeEditText}.
     */
    public interface Callbacks extends ModalKeyTarget {
        @NonNull View asView();
        @Nullable Context getViewContext();
        int getViewWidth();
        int getViewHeight();
        int getPaddingLeftPx();
        int getPaddingTopPx();
        int getPaddingRightPx();
        int getPaddingBottomPx();
        int getScrollXPx();
        int getScrollYPx();
        void postToUi(@NonNull Runnable action);
        void postDelayedToUi(@NonNull Runnable action, long delayMs);
        void removeUiCallbacks(@NonNull Runnable action);
        void postOnAnimation(@NonNull Runnable action);
        void requestViewLayout();
        void invalidateView();
        void superInvalidateView();
        void postInvalidateView();
        void postInvalidateOnAnimation();
        void scrollByDelta(int dx, int dy);
        void scrollViewTo(int x, int y);
        boolean isViewFocused();
        void requestViewFocus();
        boolean superOnKeyDown(int keyCode, @NonNull KeyEvent event);
        boolean superOnKeyPreIme(int keyCode, @NonNull KeyEvent event);
        void showKeyboard();

        void setCursor(@NonNull ContentPosition cursor);
        void setSelectionAnchor(@Nullable ContentPosition anchor);
        void setCursorVisible(boolean visible);
        void scheduleBlink();
        void setLongestLineLength(int longest);
        void updateLongestLine(int line);
        void setLongestLineDirty(boolean dirty);
        void setSettingTextFlag(boolean setting);
        void setProgrammaticChangeFlag(boolean programmatic);
        void setReloadingExternalContentFlag(boolean reloading);
        void setUndoRedoActive(boolean active);
        void setApplyingHighlight(boolean applying);
        boolean isUndoRedoActive();
        boolean isUndoOrApplyingOrSettingText();
        boolean isProgrammaticChange();

        void syncLegacyComposingFields(int start, int end, int restartCount);
        int getComposingStart();
        int getComposingEnd();

        @NonNull UndoStack.EditorSnapshot snapshotAt(@NonNull ContentPosition cur, @Nullable ContentPosition sel);
        void dispatchContentChanged();
        void notifySelectionChanged();
        void onSelectionChangedExplicit(boolean hasSelection);
        void onEmptyLongPressUi();
        void ensureCursorVisible();
        void setCursorPosition(int line, int col, boolean select);
        void setSelection(int offset);
        void setSelection(int start, int end);
        void collapseSelection();
        void selectAll();
        boolean hasSelection();
        int getSelectionStart();
        int getSelectionEnd();
        @NonNull String getSelectedText();
        void moveCursorHorizontal(boolean right, boolean select);
        void moveCursorVertical(boolean up, boolean select);
        void moveCursorWord(boolean forward, boolean select);
        void moveCursorLineBoundary(boolean toStart, boolean select);
        void moveCursorDocumentBoundary(boolean toStart, boolean select);
        void moveCursorPage(boolean up, boolean select);
        @NonNull ContentPosition findWordBoundary(@NonNull ContentPosition from, boolean forward);
        boolean executeEditorCommand(@NonNull KeyCommand command);
        void undo();
        void redo();
        void indent();
        void outdent();
        void beginAtomicGroup();
        void endAtomicGroup();

        void dismissAutoCompletePopup();
        void cancelAutoComplete();
        void showChoiceCompletions(@NonNull List<CompletionItem> choices, int startOffset);
        void applyTextEdits(@NonNull List<TextEdit> edits);
        void reloadExternalContent(@NonNull String newContent, boolean fileDeleted);
        void applySettingsFlags(@NonNull AppSettings settings);
        void applyTabSize(int tabSize);
        void syncMetrics(float fontSizeSp, float charWidth, float spaceWidth, int lineHeightPx);

        @Nullable File getCurrentFile();
        @Nullable LspEditorBridge getLspBridge();
        @NonNull String getSnippetChoiceLabel();

        @Nullable EditorRenderer getRenderer();
        @Nullable EditorPopupCoordinator getPopupCoordinator();
        @Nullable EditorHighlightController getHighlightController();
        @Nullable EditorSnippetCoordinator getSnippetCoordinator();
        @Nullable EditorInputController getInputController();
        @Nullable EditorConfigurationCoordinator getConfigCoordinator();
        @Nullable VisualLayoutEngine getVisualLayoutEngine();
    }

    private final EditorState state;
    private final Callbacks cb;
    private boolean cursorUpdatesMonitorEnabled = false;
    private final int[] screenLocScratch = new int[2];
    private final Matrix cursorAnchorMatrix = new Matrix();
    private final CursorAnchorInfo.Builder cursorAnchorBuilder = new CursorAnchorInfo.Builder();

    public EditorHostAdapter(@NonNull EditorState state, @NonNull Callbacks cb) {
        this.state = state;
        this.cb = cb;
    }

    @Override public int getViewWidth() { return cb.getViewWidth(); }
    @Override public int getViewHeight() { return cb.getViewHeight(); }
    @Override public int getPaddingLeftPx() { return cb.getPaddingLeftPx(); }
    @Override public int getPaddingTopPx() { return cb.getPaddingTopPx(); }
    @Override public int getPaddingRightPx() { return cb.getPaddingRightPx(); }
    @Override public int getPaddingBottomPx() { return cb.getPaddingBottomPx(); }
    @Override public int getScrollXPx() { return cb.getScrollXPx(); }
    @Override public int getScrollYPx() { return cb.getScrollYPx(); }
    @Nullable @Override public Context getViewContext() { return cb.getViewContext(); }
    @NonNull @Override public View getAnchorView() { return cb.asView(); }
    @Nullable @Override public View getMagnifierHostView() { return cb.asView(); }
    @NonNull @Override public ModalKeyTarget getModalKeyTarget() { return cb; }
    @Override public boolean isViewFocused() { return cb.isViewFocused(); }
    @Override public void requestViewFocus() { cb.requestViewFocus(); }
    @Override public void postToUi(@NonNull Runnable action) { cb.postToUi(action); }
    @Override public void postDelayedToUi(@NonNull Runnable action, long delayMs) { cb.postDelayedToUi(action, delayMs); }
    @Override public void removeUiCallbacks(@NonNull Runnable action) { cb.removeUiCallbacks(action); }
    @Override public void postOnAnimation(@NonNull Runnable action) { cb.postOnAnimation(action); }
    @Override public void requestViewLayout() { cb.requestViewLayout(); }
    @Override public void invalidateView() { cb.invalidateView(); }
    @Override public void superInvalidateView() { cb.superInvalidateView(); }
    @Override public void postInvalidateView() { cb.postInvalidateView(); }
    @Override public void postInvalidateOnAnimation() { cb.postInvalidateOnAnimation(); }
    @Override public boolean superOnKeyDown(int keyCode, @NonNull KeyEvent event) { return cb.superOnKeyDown(keyCode, event); }
    @Override public boolean superOnKeyPreIme(int keyCode, @NonNull KeyEvent event) { return cb.superOnKeyPreIme(keyCode, event); }

    @Override public int getDisplayWidthPx() {
        Context ctx = cb.getViewContext();
        return (ctx != null && ctx.getResources() != null && ctx.getResources().getDisplayMetrics() != null)
                ? ctx.getResources().getDisplayMetrics().widthPixels : 0;
    }

    @Override public void getWindowLocation(@NonNull int[] outLocation) { cb.asView().getLocationInWindow(outLocation); }
    @Nullable @Override public Paint getTextPaint() {
        EditorRenderer r = cb.getRenderer();
        return r != null ? r.getTextPaint() : null;
    }
    @Override public void scrollByDelta(int dx, int dy) { cb.scrollByDelta(dx, dy); }
    @Override public void scrollViewTo(int x, int y) { cb.scrollViewTo(x, y); }
    @Override public void scrollToCoords(int x, int y) { cb.scrollViewTo(x, y); }

    @Override public void scrollAdjustedTo(int x, int y) {
        setAdjustingScrollForConfiguration(true);
        try {
            cb.scrollViewTo(x, y);
        } finally {
            setAdjustingScrollForConfiguration(false);
        }
    }

    @Override public void setAdjustingScrollForConfiguration(boolean adjusting) {
        EditorPopupCoordinator pc = cb.getPopupCoordinator();
        if (pc != null) pc.setAdjustingScrollForConfiguration(adjusting);
    }

    @Override public void postScrollToCoords(int x, int y) { cb.asView().post(() -> cb.scrollViewTo(x, y)); }

    @Override public void postScrollAndEnsureCursorVisible(int scrollX, int scrollY) {
        cb.asView().post(() -> {
            cb.scrollViewTo(scrollX, scrollY);
            cb.ensureCursorVisible();
        });
    }

    @Override public void syncLineMetricsToGutter() {
        EditorConfigurationCoordinator cc = cb.getConfigCoordinator();
        if (cc != null) cc.syncLineMetricsToGutter();
    }

    @Override public void repositionVisiblePopups() {
        EditorPopupCoordinator pc = cb.getPopupCoordinator();
        if (pc != null) pc.repositionVisiblePopups();
    }

    @Override public void requestDisallowParentIntercept(boolean disallow) {
        ViewParent parent = cb.asView().getParent();
        if (parent != null) parent.requestDisallowInterceptTouchEvent(disallow);
    }

    @Override public void flushActiveComposingToUndo() { flushActiveComposingToUndo(false); }

    @Override public void flushActiveComposingToUndo(boolean syncIme) {
        EditorSnippetCoordinator sc = cb.getSnippetCoordinator();
        if (sc != null) {
            sc.syncFromLegacyComposingFields(cb.getComposingStart(), cb.getComposingEnd());
            sc.flushActiveComposingToUndo(syncIme);
        }
    }

    /**
     * Wires a single {@link ContentChangeListener} onto {@link Content} forwarding edits to
     * highlight, snippet mirror tracking, wrap break layout, and change observers.
     */
    public void attachContentChangeListener(@NonNull Content content) {
        content.addChangeListener(new ContentChangeListener() {
            private void syncFoldsForEdit(int editStartLine, int oldEndLine, int newEndLine) {
                EditorConfigurationCoordinator cc = cb.getConfigCoordinator();
                if (cc != null) {
                    cc.shiftFoldsForEdit(editStartLine, oldEndLine, newEndLine);
                } else {
                    state.shiftFoldsForEdit(editStartLine, oldEndLine, newEndLine);
                }
            }

            @Override public void onInsert(int line, int col, CharSequence inserted) {
                cb.updateLongestLine(line);
                int addedNewlines = EditorHighlightController.countNewlines(inserted);
                state.getDecorations().bracketMatchOpen = null;
                state.getDecorations().bracketMatchClose = null;
                boolean wholeLinePrefix = col == 0 && addedNewlines > 0 && inserted != null
                        && inserted.length() > 0 && inserted.charAt(inserted.length() - 1) == '\n';
                if (wholeLinePrefix) {
                    syncFoldsForEdit(line, line - 1, line + addedNewlines - 1);
                } else {
                    syncFoldsForEdit(line, line, line + addedNewlines);
                }
                EditorHighlightController hc = cb.getHighlightController();
                if (hc != null) {
                    hc.markHighlightDirtyFromEdit(line, line + addedNewlines, addedNewlines);
                    hc.scheduleHighlight();
                }
                EditorSnippetCoordinator snippetCoord = cb.getSnippetCoordinator();
                if (snippetCoord != null) {
                    snippetCoord.handleSnippetTextChange(
                            content.flatOffset(new ContentPosition(line, col)), 0,
                            inserted != null ? inserted.length() : 0);
                }
                cb.dispatchContentChanged();
                VisualLayoutEngine vle = cb.getVisualLayoutEngine();
                if (vle != null) vle.handleContentInsert(line, addedNewlines);
            }

            @Override public void onDelete(int sl, int sc, int el, int ec) { onDelete(sl, sc, el, ec, 1); }

            @Override public void onDelete(int sl, int sc, int el, int ec, int deletedLength) {
                cb.setLongestLineDirty(true);
                state.getDecorations().bracketMatchOpen = null;
                state.getDecorations().bracketMatchClose = null;
                boolean wholeLineDelete = el > sl && sc == 0 && ec == 0;
                if (wholeLineDelete) {
                    syncFoldsForEdit(sl, el - 1, sl - 1);
                } else {
                    syncFoldsForEdit(sl, el, sl);
                }
                EditorHighlightController hc = cb.getHighlightController();
                if (hc != null) {
                    hc.markHighlightDirtyFromEdit(sl, sl, -(el - sl));
                    hc.scheduleHighlight();
                }
                EditorSnippetCoordinator snippetCoord = cb.getSnippetCoordinator();
                if (snippetCoord != null) {
                    snippetCoord.handleSnippetTextChange(content.flatOffset(new ContentPosition(sl, sc)), deletedLength, 0);
                }
                EditorInputController ic = cb.getInputController();
                boolean externalDelete = ic != null && !ic.isDeletingText() && !cb.isProgrammaticChange();
                if (externalDelete) {
                    ic.setDeletingText(true);
                    ic.setWasAutoCompleteVisibleBeforeDelete(cb.isAutoCompletePopupShowing());
                }
                try {
                    cb.dispatchContentChanged();
                } finally {
                    if (externalDelete) ic.setDeletingText(false);
                }
                VisualLayoutEngine vle = cb.getVisualLayoutEngine();
                if (vle != null) vle.handleContentDelete(sl, el);
            }

            @Override public void onReplace(int sl, int sc, int el, int ec, int deletedLength, CharSequence inserted) {
                cb.setLongestLineDirty(true);
                cb.updateLongestLine(sl);
                int addedNewlines = EditorHighlightController.countNewlines(inserted);
                int removedLines = Math.max(0, el - sl);
                state.getDecorations().bracketMatchOpen = null;
                state.getDecorations().bracketMatchClose = null;
                boolean wholeLineReplace = el > sl && sc == 0 && ec == 0
                        && (inserted == null || inserted.length() == 0
                            || (addedNewlines > 0 && inserted.charAt(inserted.length() - 1) == '\n'));
                if (wholeLineReplace) {
                    syncFoldsForEdit(sl, el - 1, sl + addedNewlines - 1);
                } else {
                    syncFoldsForEdit(sl, el, sl + addedNewlines);
                }
                EditorHighlightController hc = cb.getHighlightController();
                if (hc != null) {
                    hc.markHighlightDirtyFromEdit(sl, sl + addedNewlines, addedNewlines - removedLines);
                    hc.scheduleHighlight();
                }
                EditorSnippetCoordinator snippetCoord = cb.getSnippetCoordinator();
                if (snippetCoord != null) {
                    snippetCoord.handleSnippetTextChange(
                            content.flatOffset(new ContentPosition(sl, sc)), deletedLength,
                            inserted != null ? inserted.length() : 0);
                }
                cb.dispatchContentChanged();
                VisualLayoutEngine vle = cb.getVisualLayoutEngine();
                if (vle != null) vle.handleContentReplace(sl, el, addedNewlines);
            }
        });
    }

    @Override public void resetComposingTracking() {
        EditorSnippetCoordinator sc = cb.getSnippetCoordinator();
        if (sc != null) sc.resetComposingTracking();
    }

    @Override public void setCursorAndClearSelection(@NonNull ContentPosition pos) {
        cb.setCursor(pos);
        cb.setSelectionAnchor(null);
    }

    @Override public void setSelectionRange(@NonNull ContentPosition anchor, @NonNull ContentPosition cur) {
        cb.setSelectionAnchor(anchor);
        cb.setCursor(cur);
    }

    @Override public void setSelectionRange(int start, int end) { cb.setSelection(start, end); }
    @Override public void setSelectionFlat(int flatOffset) { cb.setSelection(flatOffset); }
    @Override public void setSelection(int offset) { cb.setSelection(offset); }
    @Override public void setSelection(int start, int end) { cb.setSelection(start, end); }
    @Override public void setCursor(@NonNull ContentPosition cur) { cb.setCursor(cur); }
    @Override public void setSelectionAnchor(@Nullable ContentPosition anchor) { cb.setSelectionAnchor(anchor); }
    @Override public void setCursorPosition(int line, int col, boolean select) { cb.setCursorPosition(line, col, select); }
    @Override public void collapseSelection() { cb.collapseSelection(); }
    @Override public void selectAll() { cb.selectAll(); }
    @Override public boolean hasSelection() { return cb.hasSelection(); }
    @Override public int getSelectionStart() { return cb.getSelectionStart(); }
    @Override public int getSelectionEnd() { return cb.getSelectionEnd(); }
    @Override public int getSelectionStartOffset() { return cb.getSelectionStart(); }
    @NonNull @Override public String getSelectedText() { return cb.getSelectedText(); }
    @Override public void setCursorVisible(boolean visible) { cb.setCursorVisible(visible); }
    @Override public void scheduleBlink() { cb.scheduleBlink(); }
    @Override public void ensureCursorVisible() { cb.ensureCursorVisible(); }
    @Override public void postEnsureCursorVisible() { cb.asView().post(cb::ensureCursorVisible); }
    @Override public void notifySelectionChanged() { cb.notifySelectionChanged(); }

    @Override public boolean isReadOnly() { return state.getConfig().readOnly; }

    @Override public void insertTypedText(@NonNull String text) {
        if (state.getConfig().readOnly) return;
        EditorInputController ic = cb.getInputController();
        if (ic == null) return;
        CodeInputConnection temp = new CodeInputConnection(cb.asView(), ic);
        temp.commitText(text, 1);
    }

    @Override public void setCursorUpdatesMonitorEnabled(boolean enabled) {
        this.cursorUpdatesMonitorEnabled = enabled;
    }

    @Override public void emitCursorAnchorInfo() {
        emitCursorAnchorInfoIfActive();
    }

    public void emitCursorAnchorInfoIfMonitored() {
        if (cursorUpdatesMonitorEnabled) {
            emitCursorAnchorInfoIfActive();
        }
    }

    private void emitCursorAnchorInfoIfActive() {
        Context ctx = cb.getViewContext();
        InputMethodManager imm = ctx != null
                ? (InputMethodManager) ctx.getSystemService(Context.INPUT_METHOD_SERVICE) : null;
        View view = cb.asView();
        if (imm == null || !imm.isActive(view)) {
            return;
        }
        VisualLayoutEngine vle = cb.getVisualLayoutEngine();
        if (vle == null) {
            return;
        }
        ContentPosition cursor = state.getCursor();
        int selStart = cb.getSelectionStart();
        int selEnd = cb.getSelectionEnd();
        int compStart = cb.getComposingStart();
        int compEnd = cb.getComposingEnd();

        cursorAnchorBuilder.reset();
        cursorAnchorBuilder.setSelectionRange(selStart, selEnd);
        if (compStart >= 0 && compEnd >= compStart && compEnd <= state.getContent().totalLength()) {
            cursorAnchorBuilder.setComposingText(compStart, state.getContent().getSubstring(compStart, compEnd));
        }

        view.getLocationOnScreen(screenLocScratch);
        cursorAnchorMatrix.reset();
        cursorAnchorMatrix.setTranslate(screenLocScratch[0] - cb.getScrollXPx(), screenLocScratch[1] - cb.getScrollYPx());
        cursorAnchorBuilder.setMatrix(cursorAnchorMatrix);

        float cx = cb.getPaddingLeftPx() + vle.getCursorX(cursor.line, cursor.column);
        int vRow = vle.absoluteVisualRow(cursor.line, cursor.column);
        int lineH = vle.getLineHeightPx();
        float topY = cb.getPaddingTopPx() + vRow * lineH;
        float bottomY = topY + lineH;
        float baselineY = bottomY - (lineH * 0.2f);
        int flags = CursorAnchorInfo.FLAG_HAS_VISIBLE_REGION;
        cursorAnchorBuilder.setInsertionMarkerLocation(cx, topY, baselineY, bottomY, flags);

        imm.updateCursorAnchorInfo(view, cursorAnchorBuilder.build());
    }

    public void handleSelectionChanged(@NonNull View view,
                                       @Nullable Runnable cursorIdleRunnable,
                                       long cursorIdleDelayMs,
                                       @Nullable View navToolbarView,
                                       boolean hasSelection,
                                       int selStart, int selEnd,
                                       int composingStart, int composingEnd) {
        cb.setCursorVisible(!state.getConfig().readOnly);
        cb.scheduleBlink();
        EditorInputController ic = cb.getInputController();
        boolean fromIme = ic != null && ic.isSettingSelectionFromIme();
        cb.onSelectionChangedExplicit(hasSelection);
        EditorSnippetCoordinator sc = cb.getSnippetCoordinator();
        if (sc != null) sc.onCursorChangedExternally();
        if (navToolbarView != null && navToolbarView.getVisibility() == View.VISIBLE) {
            navToolbarView.setVisibility(View.GONE);
        }
        if (cursorIdleRunnable != null) {
            cb.removeUiCallbacks(cursorIdleRunnable);
            if (!hasSelection) cb.postDelayedToUi(cursorIdleRunnable, cursorIdleDelayMs);
        }
        if (ic != null && !ic.isKeyRepeatInProgress()) ic.rescheduleBracketMatch(80L);
        Context ctx = cb.getViewContext();
        InputMethodManager imm = ctx != null
                ? (InputMethodManager) ctx.getSystemService(Context.INPUT_METHOD_SERVICE) : null;
        if (imm != null && imm.isActive(view) && !fromIme) {
            imm.updateSelection(view, selStart, selEnd, composingStart, composingEnd);
        }
        emitCursorAnchorInfoIfMonitored();
    }

    public void onSelectionChangedExplicit(boolean hasSel) { cb.onSelectionChangedExplicit(hasSel); }

    @Override public void onTapConfirmed() {
        state.getUndoStack().commitPending();
        cb.setCursorVisible(true);
        cb.scheduleBlink();
        cb.invalidateView();
        EditorInputController ic = cb.getInputController();
        if (ic != null) ic.rescheduleBracketMatch(80L);
        EditorPopupCoordinator pc = cb.getPopupCoordinator();
        if (pc != null) {
            if (ic == null || !ic.isTypingText()) pc.dismissAutoCompletePopup();
            pc.dismissHoverOnTap();
        }
        cb.notifySelectionChanged();
        cb.showKeyboard();
    }

    @Override public void onSelectionHandleDragStarted() { cb.onSelectionChangedExplicit(false); }
    @Override public void onSelectionHandleDragEnded() { cb.notifySelectionChanged(); }

    @Override public void onLongPressWordSelected() {
        cb.asView().performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        cb.notifySelectionChanged();
        cb.invalidateView();
    }

    @Override public void onEmptyLongPress(@NonNull ContentPosition pressed) {
        ContentPosition cur = state.getCursor();
        if (cb.hasSelection() || cur.line != pressed.line || Math.abs(cur.column - pressed.column) > 1) {
            cb.setCursor(pressed);
        }
        cb.setSelectionAnchor(null);
        cb.asView().performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        cb.showKeyboard();
        cb.setCursorVisible(true);
        cb.scheduleBlink();
        cb.invalidateView();
        EditorInputController ic = cb.getInputController();
        if (ic == null || !ic.isSettingSelectionFromIme()) cb.onEmptyLongPressUi();
    }

    @Override public void onDoubleTapWordSelected() {
        cb.notifySelectionChanged();
        cb.invalidateView();
    }

    @Override public int getCursorFlatOffset() { return state.getContent().flatOffset(state.getCursor()); }

    @Override public boolean isInsideImportStatement(int flatOffset) {
        EditorInputController ic = cb.getInputController();
        return ic != null && ic.isInsideImportStatement(flatOffset);
    }

    @NonNull @Override public String getWordBeforeCursor() {
        EditorInputController ic = cb.getInputController();
        return ic != null ? ic.getWordBeforeCursor() : "";
    }

    @NonNull @Override public UndoStack.EditorSnapshot snapshotAt(@NonNull ContentPosition cur, @Nullable ContentPosition sel) {
        return cb.snapshotAt(cur, sel);
    }

    @Override public void syncLegacyComposingFields(int start, int end, int restartCount) {
        cb.syncLegacyComposingFields(start, end, restartCount);
    }

    @Override public void showChoiceCompletions(@NonNull List<CompletionItem> choices, int startOffset) {
        cb.showChoiceCompletions(choices, startOffset);
    }

    @Override public void dismissAutoCompletePopup() { cb.dismissAutoCompletePopup(); }
    @Override public void cancelAutoComplete() { cb.cancelAutoComplete(); }

    @Override public void cancelPendingAutoComplete() {
        EditorInputController ic = cb.getInputController();
        if (ic != null) ic.cancelPendingAutoComplete();
    }

    @Override public void cancelSnippetSession() {
        EditorSnippetCoordinator sc = cb.getSnippetCoordinator();
        if (sc != null) sc.cancelSnippetSession();
    }

    @Override public void setApplyingHighlight(boolean applying) { cb.setApplyingHighlight(applying); }

    @Override public void scheduleHighlight() {
        EditorHighlightController hc = cb.getHighlightController();
        if (hc != null) hc.scheduleHighlight();
    }

    @Override public void resetHighlightState() {
        EditorHighlightController hc = cb.getHighlightController();
        if (hc != null) hc.resetHighlightState();
    }

    @Override public void onHighlighterContentReloaded() {
        EditorHighlightController hc = cb.getHighlightController();
        if (hc != null) hc.onContentReloaded();
    }

    @Override public void rebuildVisualLayout() {
        VisualLayoutEngine vle = cb.getVisualLayoutEngine();
        if (vle != null) vle.rebuildVisualLayout();
    }

    @Override public void restartImeInput() { restartImeInputInternal(false); }

    @Override public void restartImeInputOnReload() { restartImeInputInternal(true); }

    private void restartImeInputInternal(boolean incrementTestCounter) {
        Context ctx = cb.getViewContext();
        InputMethodManager imm = ctx != null ? (InputMethodManager) ctx.getSystemService(Context.INPUT_METHOD_SERVICE) : null;
        if (imm != null) {
            if (incrementTestCounter) {
                EditorSnippetCoordinator sc = cb.getSnippetCoordinator();
                if (sc != null) {
                    cb.syncLegacyComposingFields(cb.getComposingStart(), cb.getComposingEnd(),
                            sc.getComposingRestartInputCount() + 1);
                }
            }
            imm.restartInput(cb.asView());
        }
    }

    @NonNull @Override public String getSnippetChoiceLabel() { return cb.getSnippetChoiceLabel(); }
    @Override public boolean isUndoRedoActive() { return cb.isUndoRedoActive(); }
    @Override public boolean isUndoOrApplyingOrSettingText() { return cb.isUndoOrApplyingOrSettingText(); }
    @Override public boolean isProgrammaticChange() { return cb.isProgrammaticChange(); }

    @Override public boolean hasActiveSnippetMirrors() {
        EditorSnippetCoordinator sc = cb.getSnippetCoordinator();
        return sc != null && sc.hasActiveSnippetMirrors();
    }

    @Override public void executeDeletion(@NonNull Runnable action) {
        EditorInputController ic = cb.getInputController();
        if (ic != null) ic.executeDeletion(action);
        else action.run();
    }

    @Override public void deleteRangeWithMirrorUndo(int sl, int sc, int el, int ec, int afterFlat,
                                                    @NonNull String deleted,
                                                    @NonNull UndoStack.EditorSnapshot before,
                                                    @NonNull UndoStack.EditorSnapshot after) {
        EditorInputController ic = cb.getInputController();
        if (ic != null) ic.deleteRangeWithMirrorUndo(sl, sc, el, ec, afterFlat, deleted, before, after);
    }

    @Override public void setUndoRedoActive(boolean active) { cb.setUndoRedoActive(active); }
    @Override public void setLongestLineLength(int longest) { cb.setLongestLineLength(longest); }
    @Override public void setLongestLineDirty(boolean dirty) { cb.setLongestLineDirty(dirty); }
    @Override public void setSettingTextFlag(boolean setting) { cb.setSettingTextFlag(setting); }
    @Override public void setProgrammaticChangeFlag(boolean programmatic) { cb.setProgrammaticChangeFlag(programmatic); }
    @Override public void setReloadingExternalContentFlag(boolean reloading) { cb.setReloadingExternalContentFlag(reloading); }
    @Override public void dispatchContentChanged() { cb.dispatchContentChanged(); }
    @Override public void beginAtomicUndoGroup() { cb.beginAtomicGroup(); }
    @Override public void endAtomicUndoGroup() { cb.endAtomicGroup(); }
    @Nullable @Override public File getCurrentFile() { return cb.getCurrentFile(); }
    @Nullable @Override public LspEditorBridge getLspBridge() { return cb.getLspBridge(); }
    @Override public boolean executeEditorCommand(@NonNull KeyCommand command) { return cb.executeEditorCommand(command); }
    @Override public void undo() { cb.undo(); }
    @Override public void redo() { cb.redo(); }
    @Override public void indent() { cb.indent(); }
    @Override public void outdent() { cb.outdent(); }
    @Override public void moveCursorHorizontal(boolean right, boolean select) { cb.moveCursorHorizontal(right, select); }
    @Override public void moveCursorVertical(boolean up, boolean select) { cb.moveCursorVertical(up, select); }
    @Override public void moveCursorWord(boolean forward, boolean select) { cb.moveCursorWord(forward, select); }
    @Override public void moveCursorLineBoundary(boolean toStart, boolean select) { cb.moveCursorLineBoundary(toStart, select); }
    @Override public void moveCursorDocumentBoundary(boolean toStart, boolean select) { cb.moveCursorDocumentBoundary(toStart, select); }
    @Override public void moveCursorPage(boolean up, boolean select) { cb.moveCursorPage(up, select); }
    @NonNull @Override public ContentPosition findWordBoundary(@NonNull ContentPosition from, boolean forward) {
        return cb.findWordBoundary(from, forward);
    }
    @Override public boolean isSnippetSessionActive() { return cb.isSnippetSessionActive(); }
    @Override public void advanceSnippetTabstop() {
        EditorSnippetCoordinator sc = cb.getSnippetCoordinator();
        if (sc != null) sc.advanceSnippetTabstop();
    }
    @Override public void retreatSnippetTabstop() {
        EditorSnippetCoordinator sc = cb.getSnippetCoordinator();
        if (sc != null) sc.retreatSnippetTabstop();
    }
    @Override public void startSnippetSession(@NonNull ParsedSnippet snippet, int insertionOffset) {
        EditorSnippetCoordinator sc = cb.getSnippetCoordinator();
        if (sc != null) sc.startSnippetSession(snippet, insertionOffset);
    }
    @Override public void applySnippetChoiceCompletion(@NonNull SnippetSession.TabstopGroup group, @NonNull String choiceText) {
        EditorSnippetCoordinator sc = cb.getSnippetCoordinator();
        if (sc != null) sc.applySnippetChoiceCompletion(group, choiceText);
    }
    @Override public int getComposingStart() { return cb.getComposingStart(); }
    @Override public int getComposingEnd() { return cb.getComposingEnd(); }
    @Override public void beginComposingAt(int start, int end, @NonNull String snap, @NonNull UndoStack.EditorSnapshot edSnap) {
        EditorSnippetCoordinator sc = cb.getSnippetCoordinator();
        if (sc != null) sc.beginComposingAt(start, end, snap, edSnap);
    }
    @Nullable @Override public SnippetSession.TabstopGroup getComposingMirrorGroup() {
        EditorSnippetCoordinator sc = cb.getSnippetCoordinator();
        return sc != null ? sc.getComposingMirrorGroup() : null;
    }
    @Override public int getInitialComposingStart() {
        EditorSnippetCoordinator sc = cb.getSnippetCoordinator();
        return sc != null ? sc.getInitialComposingStart() : -1;
    }
    @Nullable @Override public UndoStack.EditorSnapshot getInitialComposingEditorSnapshot() {
        EditorSnippetCoordinator sc = cb.getSnippetCoordinator();
        return sc != null ? sc.getInitialComposingEditorSnapshot() : null;
    }
    @NonNull @Override public String getInitialComposingSnapshot() {
        EditorSnippetCoordinator sc = cb.getSnippetCoordinator();
        return sc != null ? sc.getInitialComposingSnapshot() : "";
    }
    @Override public void recordCompletedCompositionUndo(int primaryStart, @NonNull String deleted, @NonNull String inserted,
                                                       @NonNull UndoStack.EditorSnapshot before,
                                                       @NonNull UndoStack.EditorSnapshot after) {
        EditorSnippetCoordinator sc = cb.getSnippetCoordinator();
        if (sc != null) sc.recordCompletedCompositionUndo(primaryStart, deleted, inserted, before, after);
    }
    @Override public void updateComposingMirrorsAndBounds(int newEndFlat) {
        EditorSnippetCoordinator sc = cb.getSnippetCoordinator();
        if (sc != null) sc.updateComposingMirrorsAndBounds(newEndFlat);
    }
    @Override public boolean isAutoCompletePopupShowing() { return cb.isAutoCompletePopupShowing(); }
    @Override public boolean isAnyFloatingPopupShowing() { return cb.isAnyFloatingPopupShowing(); }
    @Override public void dismissAllFloatingPopups() {
        EditorPopupCoordinator pc = cb.getPopupCoordinator();
        if (pc != null) pc.dismissAllFloatingPopups();
    }
    @Override public void dismissHoverDoc() {
        EditorPopupCoordinator pc = cb.getPopupCoordinator();
        if (pc != null) pc.dismissHoverDoc();
    }
    @Override public void moveAutoCompleteSelection(int delta) {
        EditorPopupCoordinator pc = cb.getPopupCoordinator();
        if (pc != null) pc.moveAutoCompleteSelection(delta);
    }
    @Nullable @Override public CompletionItem getSelectedCompletionItem() {
        EditorPopupCoordinator pc = cb.getPopupCoordinator();
        return pc != null ? pc.getSelectedCompletionItem() : null;
    }
    @Override public boolean refilterAutoCompletePopup() {
        EditorPopupCoordinator pc = cb.getPopupCoordinator();
        return pc != null && pc.refilterAutoCompletePopup();
    }
    @Override public boolean shouldScheduleBackgroundCompletionRefresh() {
        EditorPopupCoordinator pc = cb.getPopupCoordinator();
        return pc != null && pc.shouldScheduleBackgroundCompletionRefresh();
    }
    @Override public void applyTextEdits(@NonNull List<TextEdit> edits) { cb.applyTextEdits(edits); }
    @Override public void reloadExternalContent(@NonNull String newContent, boolean fileDeleted) {
        cb.reloadExternalContent(newContent, fileDeleted);
    }
    @Override public void applySettingsFlags(@NonNull AppSettings settings) { cb.applySettingsFlags(settings); }
    @Override public void applyTabSize(int tabSize) { cb.applyTabSize(tabSize); }
    @Override public void syncMetrics(float fontSizeSp, float charWidth, float spaceWidth, int lineHeightPx) {
        cb.syncMetrics(fontSizeSp, charWidth, spaceWidth, lineHeightPx);
    }

    @Override
    public boolean unfoldRangesContaining(int line) {
        EditorConfigurationCoordinator cc = cb.getConfigCoordinator();
        return cc != null && cc.unfoldRangesContaining(line);
    }

    @Override
    public boolean foldInnermostAtCursor() {
        EditorConfigurationCoordinator cc = cb.getConfigCoordinator();
        return cc != null && cc.foldInnermostAtCursor();
    }

    @Override
    public boolean unfoldInnermostAtCursor() {
        EditorConfigurationCoordinator cc = cb.getConfigCoordinator();
        return cc != null && cc.unfoldInnermostAtCursor();
    }

    @Override
    public boolean foldAll() {
        EditorConfigurationCoordinator cc = cb.getConfigCoordinator();
        return cc != null && cc.foldAll();
    }

    @Override
    public boolean unfoldAll() {
        EditorConfigurationCoordinator cc = cb.getConfigCoordinator();
        return cc != null && cc.unfoldAll();
    }

    @Override
    public boolean handleFoldPillTap(float viewX, float viewY) {
        EditorRenderer renderer = cb.getRenderer();
        EditorConfigurationCoordinator cc = cb.getConfigCoordinator();
        if (renderer == null || cc == null) {
            return false;
        }
        float docX = viewX + cb.asView().getScrollX();
        float docY = viewY + cb.asView().getScrollY();
        int startLine = renderer.findFoldPillAt(docX, docY, 6f * renderer.getDensity());
        if (startLine >= 0) {
            cc.toggleFold(startLine);
            return true;
        }
        return false;
    }
}
