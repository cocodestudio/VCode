package com.cocode.vcode.ide.views.editor;

import android.app.Activity;
import android.content.Context;
import android.view.KeyEvent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.core.editor.text.EditOrigin;
import com.cocode.vcode.ide.core.editor.text.UndoStack;
import com.cocode.vcode.ide.core.keybinding.KeyCommand;
import com.cocode.vcode.ide.core.keybinding.KeyInput;
import com.cocode.vcode.ide.core.keybinding.KeybindingManager;
import com.cocode.vcode.ide.core.keybinding.ModalKeyTarget;
import com.cocode.vcode.ide.core.lsp.LspEditorBridge;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.snippet.SnippetSession;
import com.cocode.vcode.ide.core.snippet.ast.ParsedSnippet;

import java.io.File;
import java.util.List;
import java.util.Locale;

/**
 * Owns key dispatch, IME batch state, deletion/backspace with matching-pair cleanup,
 * autocomplete scheduling/termination, and coordinates structured editing assists via
 * {@link EditorCompletionInserter}.
 */
public final class EditorInputController {

    private static final long AUTOCOMPLETE_DELAY_MS = 100L;

    /**
     * Host boundary decoupling input handling from the Android {@link android.view.View}.
     */
    public interface Host {
        @Nullable Context getViewContext();
        @NonNull ModalKeyTarget getModalKeyTarget();
        boolean isViewFocused();
        void requestViewFocus();
        void postToUi(@NonNull Runnable action);
        void postDelayedToUi(@NonNull Runnable action, long delayMs);
        void removeUiCallbacks(@NonNull Runnable action);
        void invalidateView();
        void superInvalidateView();
        boolean superOnKeyDown(int keyCode, @NonNull KeyEvent event);
        boolean superOnKeyPreIme(int keyCode, @NonNull KeyEvent event);
        void setCursor(@NonNull ContentPosition cursor);
        void setSelectionAnchor(@Nullable ContentPosition anchor);
        void setCursorVisible(boolean visible);
        void scheduleBlink();
        void postEnsureCursorVisible();
        void setSelectionFlat(int flatOffset);
        void setSelectionRange(int start, int end);
        void collapseSelection();
        void notifySelectionChanged();
        @NonNull UndoStack.EditorSnapshot snapshotAt(@NonNull ContentPosition cur, @Nullable ContentPosition sel);
        void scheduleHighlight();
        void setApplyingHighlight(boolean applying);
        void dispatchContentChanged();
        boolean executeEditorCommand(@NonNull KeyCommand command);
        void undo();
        void redo();
        void indent();
        void outdent();
        void moveCursorHorizontal(boolean right, boolean select);
        void moveCursorVertical(boolean up, boolean select);
        void moveCursorWord(boolean forward, boolean select);
        void moveCursorLineBoundary(boolean toStart, boolean select);
        void moveCursorDocumentBoundary(boolean toStart, boolean select);
        void moveCursorPage(boolean up, boolean select);
        @NonNull ContentPosition findWordBoundary(@NonNull ContentPosition from, boolean forward);
        boolean isSnippetSessionActive();
        boolean hasActiveSnippetMirrors();
        void advanceSnippetTabstop();
        void retreatSnippetTabstop();
        void cancelSnippetSession();
        void startSnippetSession(@NonNull ParsedSnippet snippet, int insertionOffset);
        void applySnippetChoiceCompletion(@NonNull SnippetSession.TabstopGroup group, @NonNull String choiceText);
        void flushActiveComposingToUndo(boolean syncIme);
        void resetComposingTracking();
        int getComposingStart();
        int getComposingEnd();
        void beginComposingAt(int start, int end, @NonNull String snap, @NonNull UndoStack.EditorSnapshot edSnap);
        @Nullable SnippetSession.TabstopGroup getComposingMirrorGroup();
        int getInitialComposingStart();
        @Nullable UndoStack.EditorSnapshot getInitialComposingEditorSnapshot();
        @NonNull String getInitialComposingSnapshot();
        void recordCompletedCompositionUndo(int primaryStart, @NonNull String deleted, @NonNull String inserted,
                                          @NonNull UndoStack.EditorSnapshot before,
                                          @NonNull UndoStack.EditorSnapshot after);
        void updateComposingMirrorsAndBounds(int newEndFlat);
        boolean isAutoCompletePopupShowing();
        boolean isAnyFloatingPopupShowing();
        void dismissAllFloatingPopups();
        void dismissAutoCompletePopup();
        void cancelAutoComplete();
        void dismissHoverDoc();
        void moveAutoCompleteSelection(int delta);
        @Nullable CompletionItem getSelectedCompletionItem();
        boolean refilterAutoCompletePopup();
        boolean shouldScheduleBackgroundCompletionRefresh();
        @Nullable LspEditorBridge getLspBridge();
        @Nullable File getCurrentFile();
        void applyTextEdits(@NonNull List<TextEdit> edits);
        boolean isUndoOrApplyingOrSettingText();
        boolean isProgrammaticChange();
        default boolean unfoldRangesContaining(int line) { return false; }
    }

    private final EditorState state;
    private final Host host;
    private final EditorCompletionInserter completionInserter;

    private boolean isTypingText = false;
    private boolean isDeletingText = false;
    private boolean isSettingSelectionFromIme = false;
    private boolean wasAutoCompleteVisibleBeforeDelete = false;
    private int imeBatchDepth = 0;
    private boolean pendingBatchInvalidate = false;
    private boolean pendingBatchContentChanged = false;

    final Runnable autoCompleteRunnable = this::triggerAutoComplete;
    final Runnable bracketMatchRunnable;

    public EditorInputController(@NonNull EditorState state, @NonNull Host host) {
        this.state = state;
        this.host = host;
        this.completionInserter = new EditorCompletionInserter(state, host, autoCompleteRunnable);
        this.bracketMatchRunnable = () -> updateBracketMatch(
                this.state.getContent(), this.state.getContent().flatOffset(this.state.getCursor()));
    }

    public Host getHost() { return host; }
    public EditorState getState() { return state; }
    public void syncIndentEngine() { completionInserter.syncIndentEngine(); }

    public boolean onKeyDown(int keyCode, @NonNull KeyEvent event) {
        if (host.isUndoOrApplyingOrSettingText()) {
            return host.superOnKeyDown(keyCode, event);
        }

        boolean hasCommandModifier = event.isCtrlPressed() || event.isMetaPressed() || event.isAltPressed();

        // Modal tier 1: active autocomplete owns navigation, accept, and Escape unless a modifier chord is held.
        if (!hasCommandModifier && host.isAutoCompletePopupShowing()) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    host.moveAutoCompleteSelection(1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_UP:
                    host.moveAutoCompleteSelection(-1);
                    return true;
                case KeyEvent.KEYCODE_TAB:
                    if (event.isShiftPressed() && host.isSnippetSessionActive()) {
                        host.retreatSnippetTabstop();
                        return true;
                    }
                    // Fall through to accept suggestion
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_NUMPAD_ENTER: {
                    CompletionItem selected = host.getSelectedCompletionItem();
                    if (selected != null) insertCompletion(selected);
                    else host.dismissAutoCompletePopup();
                    return true;
                }
                case KeyEvent.KEYCODE_ESCAPE:
                    host.dismissAutoCompletePopup();
                    return true;
            }
        }

        // Modal tier 1b: floating popups consume Escape before snippet or editor actions.
        if (!hasCommandModifier && keyCode == KeyEvent.KEYCODE_ESCAPE && host.isAnyFloatingPopupShowing()) {
            host.dismissAllFloatingPopups();
            return true;
        }

        // Modal tier 2: active snippet session owns Tab/Shift+Tab jumps and Escape cancellation.
        if (!hasCommandModifier && host.isSnippetSessionActive()) {
            if (keyCode == KeyEvent.KEYCODE_TAB) {
                if (event.isShiftPressed()) host.retreatSnippetTabstop();
                else host.advanceSnippetTabstop();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_ESCAPE) {
                host.cancelSnippetSession();
                return true;
            }
        }

        // Tier 3 & 4: KeybindingManager editor commands, Shift+Z redo fallback, and global chord forwarding.
        KeybindingManager km = KeybindingManager.getInstance();
        KeyInput keyInput = new KeyInput(
                keyCode, event.getAction() == KeyEvent.ACTION_DOWN,
                event.isCtrlPressed(), event.isAltPressed(), event.isShiftPressed(), event.isMetaPressed());
        KeyCommand cmd = km.findCommand(keyInput, KeyCommand.Scope.EDITOR, host.getModalKeyTarget());
        if (cmd != null && host.executeEditorCommand(cmd)) return true;

        if (keyCode == KeyEvent.KEYCODE_Z && (event.isCtrlPressed() || event.isMetaPressed()) && event.isShiftPressed()) {
            host.redo();
            return true;
        }
        if (cmd == null && (hasCommandModifier
                || (keyCode >= KeyEvent.KEYCODE_F1 && keyCode <= KeyEvent.KEYCODE_F12))) {
            KeyCommand globalCmd = km.findCommand(keyInput, KeyCommand.Scope.GLOBAL, host.getModalKeyTarget());
            Context ctx = host.getViewContext();
            if (globalCmd != null && ctx instanceof Activity && ((Activity) ctx).dispatchKeyEvent(event)) {
                return true;
            }
        }

        if (keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if (host.isAnyFloatingPopupShowing()) {
                host.dismissAllFloatingPopups();
                return true;
            }
            if (host.isAutoCompletePopupShowing()) {
                host.dismissAutoCompletePopup();
                return true;
            }
            if (host.isSnippetSessionActive()) {
                host.cancelSnippetSession();
                return true;
            }
            if (state.hasSelection()) {
                host.collapseSelection();
                return true;
            }
        }

        boolean isShift = event.isShiftPressed();
        boolean isCtrl = event.isCtrlPressed() || event.isMetaPressed();

        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (isCtrl) host.moveCursorWord(false, isShift);
                else host.moveCursorHorizontal(false, isShift);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (isCtrl) host.moveCursorWord(true, isShift);
                else host.moveCursorHorizontal(true, isShift);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                host.moveCursorVertical(true, isShift);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                host.moveCursorVertical(false, isShift);
                return true;
            case KeyEvent.KEYCODE_MOVE_HOME:
                if (isCtrl) host.moveCursorDocumentBoundary(true, isShift);
                else host.moveCursorLineBoundary(true, isShift);
                return true;
            case KeyEvent.KEYCODE_MOVE_END:
                if (isCtrl) host.moveCursorDocumentBoundary(false, isShift);
                else host.moveCursorLineBoundary(false, isShift);
                return true;
            case KeyEvent.KEYCODE_PAGE_UP:
                host.moveCursorPage(true, isShift);
                return true;
            case KeyEvent.KEYCODE_PAGE_DOWN:
                host.moveCursorPage(false, isShift);
                return true;
            case KeyEvent.KEYCODE_DEL:
                if (isCtrl) deleteWord(false);
                else performBackspace();
                return true;
            case KeyEvent.KEYCODE_FORWARD_DEL:
                if (isCtrl) deleteWord(true);
                else performForwardDelete();
                return true;
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                performNewlineInsert();
                return true;
            case KeyEvent.KEYCODE_TAB:
                if (isCtrl) return false;
                if (host.isSnippetSessionActive()) {
                    if (isShift) host.retreatSnippetTabstop();
                    else host.advanceSnippetTabstop();
                    return true;
                }
                if (isShift) host.outdent();
                else host.indent();
                return true;
        }
        return host.superOnKeyDown(keyCode, event);
    }

    public boolean onKeyPreIme(int keyCode, @NonNull KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && event.getAction() == KeyEvent.ACTION_UP
                && host.isAutoCompletePopupShowing()) {
            host.dismissAutoCompletePopup();
            return true;
        }
        return host.superOnKeyPreIme(keyCode, event);
    }

    public void performBackspace() {
        host.flushActiveComposingToUndo(true);
        executeDeletion(this::performBackspaceInternal);
    }

    void performBackspaceFromIme() {
        host.flushActiveComposingToUndo(false);
        executeDeletion(this::performBackspaceInternal);
    }

    public void performForwardDelete() {
        executeDeletion(this::performForwardDeleteInternal);
    }

    public void deleteWord(boolean forward) {
        host.flushActiveComposingToUndo(true);
        if (state.hasSelection()) {
            performForwardDelete();
            return;
        }
        Content content = state.getContent();
        ContentPosition cursor = state.getCursor();
        ContentPosition target = host.findWordBoundary(cursor, forward);
        if (target.isSameAs(cursor)) return;

        ContentPosition startPos = forward ? cursor : target;
        ContentPosition endPos = forward ? target : cursor;
        int startFlat = content.flatOffset(startPos);
        int endFlat = content.flatOffset(endPos);
        if (startFlat >= endFlat) return;

        String deleted = safeSubstring(content, startFlat, endFlat);
        ContentPosition beforeCursor = cursor;
        executeDeletion(() -> {
            host.setCursor(startPos);
            host.setSelectionAnchor(null);
            deleteRangeWithMirrorUndo(startPos.line, startPos.column, endPos.line, endPos.column,
                    startFlat, deleted, host.snapshotAt(beforeCursor, null), host.snapshotAt(startPos, null));
        });

        host.setCursorVisible(true);
        if (!host.isViewFocused()) host.requestViewFocus();
        host.scheduleBlink();
        host.postEnsureCursorVisible();
        host.invalidateView();
        host.scheduleHighlight();
        host.notifySelectionChanged();
    }

    public void performNewlineInsert() {
        Content content = state.getContent();
        ContentPosition selAnchorBefore = state.getSelectionAnchor();
        ContentPosition beforeCursor = state.getCursor();
        String deletedSel = "";
        ContentPosition delStart = null;
        ContentPosition delEnd = null;

        if (selAnchorBefore != null) {
            int start = state.getSelectionStart();
            int end = state.getSelectionEnd();
            if (start != end) {
                delStart = content.positionAt(start);
                delEnd = content.positionAt(end);
                deletedSel = safeSubstring(content, start, end);
                content.delete(delStart.line, delStart.column, delEnd.line, delEnd.column, EditOrigin.USER_TYPING);
                host.setCursor(delStart);
            }
            host.setSelectionAnchor(null);
        }

        ContentPosition insertStart = state.getCursor();
        int beforeFlat = content.flatOffset(insertStart);
        state.getUndoStack().beginAtomicGroup();
        content.insert(insertStart.line, insertStart.column, "\n", EditOrigin.USER_TYPING);
        ContentPosition after = new ContentPosition(insertStart.line + 1, 0);
        if (!deletedSel.isEmpty()) {
            state.getUndoStack().recordReplace(delStart.line, delStart.column, delEnd.line, delEnd.column,
                    deletedSel, "\n", host.snapshotAt(beforeCursor, selAnchorBefore), host.snapshotAt(after, null));
        } else {
            state.getUndoStack().recordInsert(insertStart.line, insertStart.column, "\n",
                    host.snapshotAt(insertStart, null), host.snapshotAt(after, null));
        }
        host.setCursor(after);
        host.setSelectionAnchor(null);

        if (state.getConfig().autoCloseBrackets) {
            handleAutoClose(content, beforeFlat + 1, '\n');
        }
        int indentTextEnd = Math.min(content.totalLength(), beforeFlat + 2);
        handleAutoIndent(safeSubstring(content, 0, indentTextEnd), beforeFlat);
        host.postToUi(state.getUndoStack()::endAtomicGroup);

        host.invalidateView();
        host.setCursorVisible(true);
        host.scheduleBlink();
        host.scheduleHighlight();
        host.cancelAutoComplete();
        rescheduleBracketMatch(150L);
    }

    public void deleteRangeWithMirrorUndo(int startLine, int startCol, int endLine, int endCol,
                                          int afterCursorFlatBeforeDelete,
                                          @NonNull String deletedText,
                                          @NonNull UndoStack.EditorSnapshot before,
                                          @NonNull UndoStack.EditorSnapshot after) {
        Content content = state.getContent();
        UndoStack undoStack = state.getUndoStack();
        boolean mirrorUndo = host.hasActiveSnippetMirrors();
        if (mirrorUndo) {
            undoStack.beginAtomicGroup();
            state.setPendingAtomicCursorFlat(afterCursorFlatBeforeDelete);
            undoStack.recordDelete(startLine, startCol, endLine, endCol, deletedText, before, after);
        }
        try {
            content.delete(startLine, startCol, endLine, endCol, EditOrigin.USER_TYPING);
            if (!mirrorUndo) {
                undoStack.recordDelete(startLine, startCol, endLine, endCol, deletedText, before, after);
            }
        } finally {
            if (mirrorUndo) {
                int resolvedFlat = state.getPendingAtomicCursorFlat();
                state.setPendingAtomicCursorFlat(-1);
                if (resolvedFlat >= 0) {
                    host.setCursor(content.positionAt(Math.max(0, Math.min(resolvedFlat, content.totalLength()))));
                }
                undoStack.endAtomicGroup();
            }
        }
    }

    public void executeDeletion(@NonNull Runnable deletionAction) {
        host.flushActiveComposingToUndo(true);
        Content content = state.getContent();
        ContentPosition cursor = state.getCursor();
        boolean wasVisible = host.isAutoCompletePopupShowing();
        isDeletingText = true;
        wasAutoCompleteVisibleBeforeDelete = wasVisible;
        char deletedChar = '\0';
        boolean singleCharDeleted = false;
        if (wasVisible) {
            if (state.hasSelection()) {
                int start = state.getSelectionStart();
                int end = state.getSelectionEnd();
                if (end - start == 1) {
                    ContentPosition p = content.positionAt(start);
                    if (p.line < content.lineCount() && p.column < content.lineLength(p.line)) {
                        deletedChar = content.charAt(p.line, p.column);
                        singleCharDeleted = true;
                    }
                }
            } else {
                int flat = content.flatOffset(cursor);
                if (flat > 0) {
                    ContentPosition p = content.positionAt(flat - 1);
                    if (p.line < content.lineCount() && p.column < content.lineLength(p.line)) {
                        deletedChar = content.charAt(p.line, p.column);
                        singleCharDeleted = true;
                    }
                }
            }
        }
        try {
            deletionAction.run();
        } finally {
            isDeletingText = false;
        }
        if (wasVisible) {
            String wordAfterDelete = getWordBeforeCursor();
            if (!wordAfterDelete.isEmpty() && isPrefixContinuationString(wordAfterDelete)) {
                host.refilterAutoCompletePopup();
                scheduleAutoComplete();
            } else if (singleCharDeleted && (deletedChar == '.' || deletedChar == ':'
                    || deletedChar == '<' || deletedChar == '/' || deletedChar == '@')) {
                host.dismissAutoCompletePopup();
                host.cancelAutoComplete();
            } else {
                scheduleAutoComplete();
            }
        } else {
            host.cancelAutoComplete();
        }
    }

    boolean deleteSelectionForIme() {
        if (state.getSelectionAnchor() == null) return false;
        int start = state.getSelectionStart();
        int end = state.getSelectionEnd();
        if (start == end) {
            host.setSelectionAnchor(null);
            return false;
        }
        Content content = state.getContent();
        ContentPosition startPos = content.positionAt(start);
        ContentPosition endPos = content.positionAt(end);
        ContentPosition selAnchorBefore = state.getSelectionAnchor();
        ContentPosition beforeCursor = state.getCursor();
        String deleted = safeSubstring(content, start, end);
        host.setCursor(startPos);
        host.setSelectionAnchor(null);
        deleteRangeWithMirrorUndo(startPos.line, startPos.column, endPos.line, endPos.column,
                start, deleted, host.snapshotAt(beforeCursor, selAnchorBefore), host.snapshotAt(startPos, null));
        return true;
    }

    private void performBackspaceInternal() {
        if (deleteSelectionForIme()) {
            finishCursorEditVisuals();
            host.notifySelectionChanged();
            return;
        }
        Content content = state.getContent();
        ContentPosition cursor = state.getCursor();
        if (cursor.column == 0 && cursor.line > 0 && state.isLineInsideCollapsedBlock(cursor.line - 1)
                && host.unfoldRangesContaining(cursor.line - 1)) {
            finishCursorEditVisuals();
            return;
        }
        int cursorFlat = content.flatOffset(cursor);
        if (cursorFlat <= 0) return;

        ContentPosition newPos = content.positionAt(cursorFlat - 1);
        String deleted = newPos.column < content.lineLength(newPos.line)
                ? String.valueOf(content.charAt(newPos.line, newPos.column)) : "\n";

        boolean deletePair = false;
        EditorState.EditorConfig cfg = state.getConfig();
        if (cfg.deleteMatchingPairs && newPos.line == cursor.line
                && cursor.column < content.lineLength(cursor.line)
                && (cfg.autoCloseBrackets || cfg.autoCloseQuotes)) {
            deletePair = isMatchingPair(deleted.charAt(0), content.charAt(cursor.line, cursor.column));
        }
        ContentPosition delEnd = deletePair ? content.positionAt(cursorFlat + 1) : cursor;
        String totalDeleted = deletePair ? (deleted + content.charAt(cursor.line, cursor.column)) : deleted;

        host.setCursor(newPos);
        host.setSelectionAnchor(null);
        deleteRangeWithMirrorUndo(newPos.line, newPos.column, delEnd.line, delEnd.column,
                cursorFlat - 1, totalDeleted, host.snapshotAt(cursor, null), host.snapshotAt(newPos, null));
        finishCursorEditVisuals();
    }

    private void performForwardDeleteInternal() {
        if (deleteSelectionForIme()) {
            finishCursorEditVisuals();
            host.notifySelectionChanged();
            return;
        }
        Content content = state.getContent();
        ContentPosition cursor = state.getCursor();
        if (cursor.column >= content.lineLength(cursor.line)
                && cursor.line + 1 < content.lineCount()
                && state.isLineInsideCollapsedBlock(cursor.line + 1)
                && host.unfoldRangesContaining(cursor.line + 1)) {
            finishCursorEditVisuals();
            return;
        }
        int cursorFlat = content.flatOffset(cursor);
        if (cursorFlat >= content.totalLength()) return;

        ContentPosition endPos = content.positionAt(cursorFlat + 1);
        String deleted = cursor.column < content.lineLength(cursor.line)
                ? String.valueOf(content.charAt(cursor.line, cursor.column)) : "\n";
        deleteRangeWithMirrorUndo(cursor.line, cursor.column, endPos.line, endPos.column,
                cursorFlat, deleted, host.snapshotAt(cursor, null), host.snapshotAt(cursor, null));
        finishCursorEditVisuals();
    }

    void finishCursorEditVisuals() {
        host.postEnsureCursorVisible();
        host.setCursorVisible(true);
        host.scheduleBlink();
        host.invalidateView();
        host.scheduleHighlight();
        rescheduleBracketMatch(150L);
    }

    public void insertCompletion(@Nullable CompletionItem item) { completionInserter.insertCompletion(item); }
    void handleAutoClose(@NonNull CharSequence text, int insertFlatPos, char typed) { completionInserter.handleAutoClose(text, insertFlatPos, typed); }
    void handleAutoCloseHtmlTag(int cursorAfterGt) { completionInserter.handleAutoCloseHtmlTag(cursorAfterGt); }
    void handleAutoIndent(@NonNull String text, int newlineIndex) { completionInserter.handleAutoIndent(text, newlineIndex); }
    public void updateBracketMatch(@NonNull CharSequence text, int cursorFlat) { completionInserter.updateBracketMatch(text, cursorFlat); }
    @Nullable String getClosingPair(char open) { return completionInserter.getClosingPair(open); }
    public boolean isInsideImportStatement(int flatCursor) { return completionInserter.isInsideImportStatement(flatCursor); }
    public boolean isDollarTemplateTriggerAtCursor() { return completionInserter.isDollarTemplateTriggerAtCursor(); }
    @NonNull public String getWordBeforeCursor() { return completionInserter.getWordBeforeCursor(); }

    public void scheduleAutoComplete() {
        host.removeUiCallbacks(autoCompleteRunnable);
        LspEditorBridge bridge = host.getLspBridge();
        if (bridge != null) bridge.scheduleCompletion();
        else host.postDelayedToUi(autoCompleteRunnable, AUTOCOMPLETE_DELAY_MS);
    }

    public void triggerAutoComplete(boolean force) {
        LspEditorBridge bridge = host.getLspBridge();
        if (bridge != null) {
            ContentPosition cursor = state.getCursor();
            bridge.requestCompletion(cursor.line, cursor.column);
        }
    }

    public void triggerAutoComplete() {
        if (host.isProgrammaticChange() || host.isUndoOrApplyingOrSettingText()) return;
        triggerAutoComplete(false);
    }

    public void cancelPendingAutoComplete() {
        host.removeUiCallbacks(autoCompleteRunnable);
        LspEditorBridge bridge = host.getLspBridge();
        if (bridge != null) bridge.cancelPendingCompletion();
    }

    public void cancelAutoComplete() {
        cancelPendingAutoComplete();
        host.dismissAutoCompletePopup();
        host.dismissHoverDoc();
    }

    public void updateAutoCompleteAfterTextInput(@Nullable String inserted) {
        if (inserted == null || inserted.isEmpty() || endsWithCompletionTerminator(inserted)) {
            host.cancelAutoComplete();
            return;
        }
        boolean fastFiltered = false;
        char typed = inserted.charAt(0);
        boolean isTemplateDollar = typed == '$' && isDollarTemplateTriggerAtCursor();
        if (host.isAutoCompletePopupShowing() && !isTemplateDollar && isPrefixContinuationString(inserted)) {
            fastFiltered = host.refilterAutoCompletePopup();
        }
        if (fastFiltered) {
            if (host.shouldScheduleBackgroundCompletionRefresh()) scheduleAutoComplete();
            else cancelPendingAutoComplete();
        } else {
            scheduleAutoComplete();
        }
    }

    public void removeBracketMatchCallback() { host.removeUiCallbacks(bracketMatchRunnable); }

    public void rescheduleBracketMatch(long delayMs) {
        host.removeUiCallbacks(bracketMatchRunnable);
        host.postDelayedToUi(bracketMatchRunnable, delayMs);
    }

    public void cancelScheduledRunnables() {
        host.removeUiCallbacks(autoCompleteRunnable);
        host.removeUiCallbacks(bracketMatchRunnable);
    }

    public int getImeBatchDepth() { return imeBatchDepth; }
    public void beginImeBatchEdit() { imeBatchDepth++; }

    public void endImeBatchEdit() {
        if (imeBatchDepth > 0) {
            imeBatchDepth--;
            if (imeBatchDepth == 0) flushPendingImeBatch();
        }
    }

    public void forceUnwindImeBatchEdit() {
        if (imeBatchDepth > 0) {
            imeBatchDepth = 0;
            flushPendingImeBatch();
        }
    }

    public boolean deferInvalidateIfInBatch() {
        if (imeBatchDepth > 0) {
            pendingBatchInvalidate = true;
            return true;
        }
        return false;
    }

    public boolean deferContentChangedIfInBatch() {
        if (imeBatchDepth > 0) {
            pendingBatchContentChanged = true;
            return true;
        }
        return false;
    }

    private void flushPendingImeBatch() {
        if (pendingBatchContentChanged) {
            pendingBatchContentChanged = false;
            host.dispatchContentChanged();
        }
        if (pendingBatchInvalidate) {
            pendingBatchInvalidate = false;
            host.superInvalidateView();
        }
    }

    public boolean isAutoClosing() { return completionInserter.isAutoClosing(); }
    public boolean isTypingText() { return isTypingText; }
    void setTypingText(boolean typing) { this.isTypingText = typing; }
    public boolean isInsertingCompletion() { return completionInserter.isInsertingCompletion(); }
    public boolean isDeletingText() { return isDeletingText; }
    public void setDeletingText(boolean deleting) { this.isDeletingText = deleting; }
    public boolean isSettingSelectionFromIme() { return isSettingSelectionFromIme; }
    void setSettingSelectionFromIme(boolean setting) { this.isSettingSelectionFromIme = setting; }
    public boolean wasAutoCompleteVisibleBeforeDelete() { return wasAutoCompleteVisibleBeforeDelete; }
    public void setWasAutoCompleteVisibleBeforeDelete(boolean visible) { this.wasAutoCompleteVisibleBeforeDelete = visible; }

    public static boolean isCompletionTerminator(char c) {
        return c == ';' || c == '\n' || c == '\r' || Character.isWhitespace(c)
                || c == ')' || c == ']' || c == '}';
    }

    public static boolean endsWithCompletionTerminator(@Nullable String text) {
        return text != null && !text.isEmpty() && isCompletionTerminator(text.charAt(text.length() - 1));
    }

    public static boolean isPrefixContinuationChar(char c, @Nullable String languageId) {
        if (Character.isLetterOrDigit(c) || c == '_' || c == '$') return true;
        if (languageId != null) {
            String lower = languageId.toLowerCase(Locale.ROOT);
            if ("html".equals(lower) || "xml".equals(lower)) return c == '-' || c == '_' || c == ':';
            if ("css".equals(lower) || "scss".equals(lower)) return c == '-' || c == '_';
        }
        return false;
    }

    public boolean isPrefixContinuationString(@Nullable CharSequence s) {
        if (s == null || s.length() == 0) return false;
        FileType ft = state.getFileType();
        String langId = ft != null ? ft.getLspLanguageId() : null;
        for (int i = 0; i < s.length(); i++) {
            if (!isPrefixContinuationChar(s.charAt(i), langId)) return false;
        }
        return true;
    }

    @VisibleForTesting
    public static boolean isMatchingPair(char before, char after) {
        return (before == '{' && after == '}') || (before == '[' && after == ']')
                || (before == '(' && after == ')') || (before == '"' && after == '"')
                || (before == '\'' && after == '\'') || (before == '`' && after == '`');
    }

    private static String safeSubstring(@NonNull Content content, int start, int end) {
        try {
            return content.getSubstring(start, end);
        } catch (Exception e) {
            return "";
        }
    }
}
