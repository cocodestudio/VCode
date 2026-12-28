package com.cocode.vcode.ide.views.editor;

import android.app.Activity;
import android.content.Context;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.InputConnection;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.core.editor.text.EditOrigin;
import com.cocode.vcode.ide.core.editor.text.LineEnding;
import com.cocode.vcode.ide.core.editor.text.TextBoundaries;
import com.cocode.vcode.ide.core.editor.text.UndoStack;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.snippet.SnippetSession;

/**
 * Custom {@link BaseInputConnection} routing IME commit, composing, surrounding deletion,
 * selection, and hardware/IME key events through {@link EditorInputController} and {@link Content}.
 */
public final class CodeInputConnection extends BaseInputConnection {

    private final EditorInputController controller;
    private final EditorInputController.Host host;
    private final EditorState state;

    public CodeInputConnection(@NonNull View targetView, @NonNull EditorInputController controller) {
        super(targetView, true);
        this.controller = controller;
        this.host = controller.getHost();
        this.state = controller.getState();
    }

    private static ContentPosition advanceCursor(@NonNull ContentPosition from, @NonNull String text) {
        int line = from.line;
        int col = from.column;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                line++;
                col = 0;
            } else {
                col++;
            }
        }
        return new ContentPosition(line, col);
    }

    @Override
    public boolean beginBatchEdit() {
        controller.beginImeBatchEdit();
        return true;
    }

    @Override
    public boolean endBatchEdit() {
        controller.endImeBatchEdit();
        return true;
    }

    @Override
    public void closeConnection() {
        controller.forceUnwindImeBatchEdit();
        host.flushActiveComposingToUndo(false);
        super.closeConnection();
    }

    @Override
    public boolean commitText(@Nullable CharSequence text, int newCursorPosition) {
        if (state.getConfig().readOnly || host.isReadOnly()) return false;
        if (text == null) return false;
        String insertText = LineEnding.normalizeToLf(text.toString());
        if ("\n".equals(insertText) && acceptSelectedCompletionIfEnabled()) {
            return true;
        }
        Content content = state.getContent();

        int composingStart = host.getComposingStart();
        int composingEnd = host.getComposingEnd();
        if (composingStart >= 0 && composingEnd >= composingStart) {
            int total = content.totalLength();
            int start = Math.max(0, Math.min(composingStart, total));
            int end = Math.max(start, Math.min(composingEnd, total));
            ContentPosition startPos = content.positionAt(start);
            ContentPosition endPos = content.positionAt(end);

            UndoStack.EditorSnapshot before = host.getInitialComposingEditorSnapshot() != null
                    ? host.getInitialComposingEditorSnapshot()
                    : host.snapshotAt(state.getCursor(), null);
            String deleted = host.getInitialComposingSnapshot();

            // Skip over an immediately following matching closing delimiter on commit.
            boolean skippedOver = false;
            if (!insertText.isEmpty() && end < total) {
                char lastCh = insertText.charAt(insertText.length() - 1);
                boolean isBracket = (lastCh == ')' || lastCh == ']' || lastCh == '}')
                        && state.getConfig().autoCloseBrackets;
                boolean isQuote = (lastCh == '"' || lastCh == '\'' || lastCh == '`')
                        && state.getConfig().autoCloseQuotes;
                if ((isBracket || isQuote) && endPos.column < content.lineLength(endPos.line)
                        && content.charAt(endPos.line, endPos.column) == lastCh) {
                    String cleanInsert = insertText.substring(0, insertText.length() - 1);
                    if (cleanInsert.isEmpty() && end > start) {
                        cleanInsert = safeSubstring(content, start, end);
                    }
                    insertText = cleanInsert;
                    skippedOver = true;
                }
            }

            state.setSuppressingMirrorUndo(true);
            try {
                content.replace(startPos.line, startPos.column, endPos.line, endPos.column,
                        insertText, EditOrigin.IME_COMPOSE);
            } finally {
                state.setSuppressingMirrorUndo(false);
            }

            int finalPrimaryStart;
            SnippetSession session = state.getActiveSnippetSession();
            SnippetSession.TabstopGroup cmGroup = host.getComposingMirrorGroup();
            if (cmGroup != null && session != null && session.isActive() && session.getActiveGroup() == cmGroup) {
                finalPrimaryStart = cmGroup.getPrimaryRange().getStart();
            } else {
                int initStart = host.getInitialComposingStart();
                finalPrimaryStart = initStart >= 0 ? initStart : start;
            }

            int effectiveInsertedLen = insertText.length() + (skippedOver ? 1 : 0);
            int finalCursorFlat = resolveImeCursorOffset(content, finalPrimaryStart, effectiveInsertedLen, newCursorPosition);
            ContentPosition after = content.positionAt(finalCursorFlat);
            state.clearPreferredVisualX();
            host.setCursor(after);
            host.setSelectionAnchor(null);

            host.recordCompletedCompositionUndo(finalPrimaryStart, deleted, insertText,
                    before, host.snapshotAt(after, null));
            host.resetComposingTracking();

            controller.finishCursorEditVisuals();
            host.notifySelectionChanged();
            controller.updateAutoCompleteAfterTextInput(insertText);
            return true;
        }

        ContentPosition selAnchorBefore = state.getSelectionAnchor();
        ContentPosition beforeCursor = state.getCursor();
        String deletedSel = "";
        ContentPosition delStart = null;
        ContentPosition delEnd = null;
        if (selAnchorBefore != null) {
            int selStart = state.getSelectionStart();
            int selEnd = state.getSelectionEnd();
            if (selStart != selEnd) {
                delStart = content.positionAt(selStart);
                delEnd = content.positionAt(selEnd);
                deletedSel = safeSubstring(content, selStart, selEnd);
                if (insertText.isEmpty()) {
                    state.clearPreferredVisualX();
                    host.setCursor(delStart);
                    host.setSelectionAnchor(null);
                    controller.deleteRangeWithMirrorUndo(delStart.line, delStart.column, delEnd.line, delEnd.column,
                            selStart, deletedSel, host.snapshotAt(beforeCursor, selAnchorBefore),
                            host.snapshotAt(delStart, null));
                    host.invalidateView();
                    host.scheduleHighlight();
                    host.notifySelectionChanged();
                    return true;
                }
            }
            host.setSelectionAnchor(null);
        }

        insertAtCursor(insertText, newCursorPosition, deletedSel, delStart, delEnd, beforeCursor, selAnchorBefore);
        return true;
    }

    @Override
    public boolean setComposingText(@Nullable CharSequence text, int newCursorPosition) {
        if (state.getConfig().readOnly || host.isReadOnly()) return false;
        Content content = state.getContent();
        if (host.getComposingStart() < 0) {
            if (state.hasSelection()) {
                int rawStart = state.getSelectionStart();
                int rawEnd = state.getSelectionEnd();
                int total = content.totalLength();
                int selMin = Math.max(0, Math.min(Math.min(rawStart, rawEnd), total));
                int selMax = Math.max(selMin, Math.min(Math.max(rawStart, rawEnd), total));
                String snap = safeSubstring(content, selMin, selMax);
                UndoStack.EditorSnapshot edSnap = host.snapshotAt(state.getCursor(), state.getSelectionAnchor());
                host.setSelectionAnchor(null);
                host.beginComposingAt(selMin, selMax, snap, edSnap);
            } else {
                host.setSelectionAnchor(null);
                int curFlat = content.flatOffset(state.getCursor());
                UndoStack.EditorSnapshot edSnap = host.snapshotAt(state.getCursor(), null);
                host.beginComposingAt(curFlat, curFlat, "", edSnap);
            }
        }

        controller.removeBracketMatchCallback();
        String str = LineEnding.normalizeToLf(text != null ? text.toString() : "");
        state.setSuppressingMirrorUndo(true);
        try {
            replaceRange(host.getComposingStart(), host.getComposingEnd(), str);
        } finally {
            state.setSuppressingMirrorUndo(false);
        }

        SnippetSession session = state.getActiveSnippetSession();
        SnippetSession.TabstopGroup cmGroup = host.getComposingMirrorGroup();
        int baseStart = (cmGroup != null && session != null && session.isActive() && session.getActiveGroup() == cmGroup)
                ? cmGroup.getPrimaryRange().getStart()
                : host.getComposingStart();
        host.updateComposingMirrorsAndBounds(baseStart + str.length());
        int resolvedCursor = resolveImeCursorOffset(content, baseStart, str.length(), newCursorPosition);
        state.clearPreferredVisualX();
        host.setCursor(content.positionAt(resolvedCursor));
        host.setCursorVisible(true);
        host.scheduleBlink();
        host.notifySelectionChanged();
        return true;
    }

    @Override
    public boolean finishComposingText() {
        Content content = state.getContent();
        if (host.getComposingStart() >= 0 && host.getComposingEnd() >= host.getComposingStart()) {
            int total = content.totalLength();
            int initStart = host.getInitialComposingStart();
            int start = Math.max(0, Math.min(initStart >= 0 ? initStart : host.getComposingStart(), total));
            int end = Math.max(start, Math.min(host.getComposingEnd(), total));
            String committedText = safeSubstring(content, start, end);

            host.flushActiveComposingToUndo(false);
            if (committedText.isEmpty() || EditorInputController.endsWithCompletionTerminator(committedText)) {
                host.cancelAutoComplete();
            } else {
                controller.scheduleAutoComplete();
            }
            controller.rescheduleBracketMatch(150L);
        }
        super.finishComposingText();
        return true;
    }

    @Override
    public boolean setComposingRegion(int start, int end) {
        if (state.getConfig().readOnly || host.isReadOnly()) return false;
        host.flushActiveComposingToUndo(false);
        Content content = state.getContent();
        int total = content.totalLength();
        int safeStart = Math.max(0, Math.min(Math.min(start, end), total));
        int safeEnd = Math.max(safeStart, Math.min(Math.max(start, end), total));
        String snap = safeSubstring(content, safeStart, safeEnd);
        host.beginComposingAt(safeStart, safeEnd, snap, host.snapshotAt(state.getCursor(), state.getSelectionAnchor()));
        return true;
    }

    @Override
    public boolean requestCursorUpdates(int cursorUpdateMode) {
        boolean monitor = (cursorUpdateMode & InputConnection.CURSOR_UPDATE_MONITOR) != 0;
        host.setCursorUpdatesMonitorEnabled(monitor);
        if ((cursorUpdateMode & InputConnection.CURSOR_UPDATE_IMMEDIATE) != 0) {
            host.emitCursorAnchorInfo();
        }
        return true;
    }

    @Override
    public boolean deleteSurroundingTextInCodePoints(int beforeLength, int afterLength) {
        if (state.getConfig().readOnly || host.isReadOnly()) return false;
        if (beforeLength < 0 || afterLength < 0) return false;
        host.flushActiveComposingToUndo(false);
        Content content = state.getContent();
        int cursorFlat = content.flatOffset(state.getCursor());
        int total = content.totalLength();
        int beforeStart = walkCodePoints(content, cursorFlat, -beforeLength);
        int afterEnd = walkCodePoints(content, cursorFlat, afterLength);
        int safeBefore = Math.max(0, cursorFlat - beforeStart);
        int safeAfter = Math.max(0, Math.min(total, afterEnd) - cursorFlat);
        return deleteSurroundingText(safeBefore, safeAfter);
    }

    @Override
    public boolean deleteSurroundingText(int beforeLength, int afterLength) {
        if (state.getConfig().readOnly || host.isReadOnly()) return false;
        host.flushActiveComposingToUndo(false);
        controller.executeDeletion(() -> deleteSurroundingTextInternal(beforeLength, afterLength));
        return true;
    }

    private void deleteSurroundingTextInternal(int beforeLength, int afterLength) {
        if (controller.deleteSelectionForIme()) {
            controller.finishCursorEditVisuals();
            host.notifySelectionChanged();
            return;
        }

        Content content = state.getContent();
        ContentPosition cursor = state.getCursor();
        int cursorFlat = content.flatOffset(cursor);
        int totalLen = content.totalLength();

        if (beforeLength == 1 && afterLength == 0
                && (state.getConfig().autoCloseBrackets || state.getConfig().autoCloseQuotes)
                && cursorFlat > 0 && cursorFlat < totalLen) {
            ContentPosition prevPos = content.positionAt(cursorFlat - 1);
            if (prevPos.line == cursor.line && cursor.column < content.lineLength(cursor.line)) {
                if (EditorInputController.isMatchingPair(
                        content.charAt(prevPos.line, prevPos.column),
                        content.charAt(cursor.line, cursor.column))) {
                    afterLength = 1;
                }
            }
        }

        UndoStack undoStack = state.getUndoStack();
        boolean hasSnippetMirrors = host.hasActiveSnippetMirrors();
        if (hasSnippetMirrors) undoStack.beginAtomicGroup();
        try {
            if (afterLength > 0) {
                int afterEnd = Math.min(cursorFlat + afterLength, totalLen);
                if (afterEnd > cursorFlat && splitsSurrogatePair(content, afterEnd)) afterEnd++;
                if (afterEnd > cursorFlat) {
                    ContentPosition startPos = content.positionAt(cursorFlat);
                    ContentPosition endPos = content.positionAt(afterEnd);
                    String deleted = safeSubstring(content, cursorFlat, afterEnd);
                    if (hasSnippetMirrors) {
                        state.setPendingAtomicCursorFlat(cursorFlat);
                        undoStack.recordDelete(startPos.line, startPos.column, endPos.line, endPos.column,
                                deleted, host.snapshotAt(cursor, null), host.snapshotAt(cursor, null));
                    }
                    content.delete(startPos.line, startPos.column, endPos.line, endPos.column, EditOrigin.USER_TYPING);
                    if (!hasSnippetMirrors) {
                        undoStack.recordDelete(startPos.line, startPos.column, endPos.line, endPos.column,
                                deleted, host.snapshotAt(cursor, null), host.snapshotAt(cursor, null));
                    }
                }
            }

            if (beforeLength > 0) {
                int newCursorFlat = content.flatOffset(state.getCursor());
                int beforeStart = Math.max(0, newCursorFlat - beforeLength);
                if (beforeStart < newCursorFlat && splitsSurrogatePair(content, beforeStart)) beforeStart--;
                if (beforeStart < newCursorFlat) {
                    ContentPosition startPos = content.positionAt(beforeStart);
                    ContentPosition endPos = content.positionAt(newCursorFlat);
                    String deleted = safeSubstring(content, beforeStart, newCursorFlat);
                    if (hasSnippetMirrors) {
                        state.setPendingAtomicCursorFlat(beforeStart);
                        undoStack.recordDelete(startPos.line, startPos.column, endPos.line, endPos.column,
                                deleted, host.snapshotAt(endPos, null), host.snapshotAt(startPos, null));
                    }
                    content.delete(startPos.line, startPos.column, endPos.line, endPos.column, EditOrigin.USER_TYPING);
                    host.setCursor(startPos);
                    if (!hasSnippetMirrors) {
                        undoStack.recordDelete(startPos.line, startPos.column, endPos.line, endPos.column,
                                deleted, host.snapshotAt(endPos, null), host.snapshotAt(startPos, null));
                    }
                }
            }
        } finally {
            if (hasSnippetMirrors) {
                int resolvedFlat = state.getPendingAtomicCursorFlat();
                state.setPendingAtomicCursorFlat(-1);
                if (resolvedFlat >= 0) {
                    host.setCursor(content.positionAt(Math.max(0, Math.min(resolvedFlat, content.totalLength()))));
                }
                undoStack.endAtomicGroup();
            }
        }

        host.postEnsureCursorVisible();
        host.setCursorVisible(!state.getConfig().readOnly && !host.isReadOnly());
        host.scheduleBlink();
        host.invalidateView();
        host.scheduleHighlight();
        host.notifySelectionChanged();
    }

    @Override
    public CharSequence getTextBeforeCursor(int n, int flags) {
        Content content = state.getContent();
        int cursorFlat = content.flatOffset(state.getCursor());
        return safeSubstring(content, Math.max(0, cursorFlat - n), cursorFlat);
    }

    @Override
    public CharSequence getTextAfterCursor(int n, int flags) {
        Content content = state.getContent();
        int cursorFlat = content.flatOffset(state.getCursor());
        return safeSubstring(content, cursorFlat, Math.min(content.totalLength(), cursorFlat + n));
    }

    @Override
    public CharSequence getSelectedText(int flags) {
        if (state.getSelectionAnchor() == null) return "";
        return safeSubstring(state.getContent(), state.getSelectionStart(), state.getSelectionEnd());
    }

    @Override
    public boolean setSelection(int start, int end) {
        controller.setSettingSelectionFromIme(true);
        try {
            host.flushActiveComposingToUndo(false);
            host.setSelectionRange(start, end);
        } finally {
            controller.setSettingSelectionFromIme(false);
        }
        return true;
    }

    @Override
    public boolean sendKeyEvent(@NonNull KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN) return super.sendKeyEvent(event);
        boolean readOnly = state.getConfig().readOnly || host.isReadOnly();

        switch (event.getKeyCode()) {
            case KeyEvent.KEYCODE_DEL:
                if (readOnly) return true;
                if (event.isCtrlPressed() || event.isMetaPressed()) {
                    host.flushActiveComposingToUndo(false);
                    controller.deleteWord(false);
                } else {
                    controller.performBackspaceFromIme();
                }
                return true;
            case KeyEvent.KEYCODE_FORWARD_DEL:
                if (readOnly) return true;
                host.flushActiveComposingToUndo(false);
                if (event.isCtrlPressed() || event.isMetaPressed()) controller.deleteWord(true);
                else controller.performForwardDelete();
                return true;
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (readOnly) return true;
                if (event.isCtrlPressed() || event.isMetaPressed()
                        || event.isShiftPressed() || event.isAltPressed()) {
                    if (controller.onKeyDown(event.getKeyCode(), event)) return true;
                }
                if (acceptSelectedCompletionIfEnabled()) {
                    return true;
                }
                commitText("\n", 1);
                return true;
            case KeyEvent.KEYCODE_TAB:
                if (event.isCtrlPressed() || event.isMetaPressed()) {
                    Context ctx = host.getViewContext();
                    return ctx instanceof Activity && ((Activity) ctx).dispatchKeyEvent(event);
                }
                if (readOnly) return true;
                if (host.isAutoCompletePopupShowing() || host.isSnippetSessionActive()
                        || event.isShiftPressed() || event.isAltPressed() || state.hasSelection()) {
                    if (controller.onKeyDown(event.getKeyCode(), event)) return true;
                }
                commitText(state.getIndentUnit(), 1);
                return true;
            default:
                if (controller.onKeyDown(event.getKeyCode(), event)) return true;
                return super.sendKeyEvent(event);
        }
    }

    // Soft keyboards report Enter via either sendKeyEvent or commitText("\n"); handle both here
    // so external hardware key dispatch in EditorInputController.onKeyDown stays unchanged.
    private boolean acceptSelectedCompletionIfEnabled() {
        if (!state.getConfig().acceptCompletionOnEnter || !host.isAutoCompletePopupShowing()) {
            return false;
        }
        CompletionItem selected = host.getSelectedCompletionItem();
        if (selected != null) controller.insertCompletion(selected);
        else host.dismissAutoCompletePopup();
        return true;
    }

    private void insertAtCursor(@NonNull String text, int newCursorPosition,
                                @Nullable String deletedSel,
                                @Nullable ContentPosition delStart, @Nullable ContentPosition delEnd,
                                @NonNull ContentPosition beforeCursor, @Nullable ContentPosition selAnchorBefore) {
        if (text.isEmpty()) return;

        Content content = state.getContent();
        UndoStack undoStack = state.getUndoStack();
        boolean hasDeletedSel = deletedSel != null && !deletedSel.isEmpty() && delStart != null && delEnd != null;
        ContentPosition before = hasDeletedSel ? delStart : state.getCursor();
        int beforeFlat = content.flatOffset(before);

        EditorState.EditorConfig cfg = state.getConfig();
        if (text.length() == 1 && !hasDeletedSel) {
            char typed = text.charAt(0);
            boolean isBracket = (typed == ')' || typed == ']' || typed == '}') && cfg.autoCloseBrackets;
            boolean isQuote = (typed == '"' || typed == '\'' || typed == '`') && cfg.autoCloseQuotes;
            if ((isBracket || isQuote) && beforeFlat < content.totalLength()
                    && before.column < content.lineLength(before.line)
                    && content.charAt(before.line, before.column) == typed) {
                state.clearPreferredVisualX();
                host.setCursor(content.positionAt(beforeFlat + 1));
                host.setSelectionAnchor(null);
                controller.finishCursorEditVisuals();
                host.notifySelectionChanged();
                host.cancelAutoComplete();
                return;
            }
        }

        char typedChar = text.length() == 1 ? text.charAt(0) : 0;
        boolean mayHaveSideEffects = text.length() == 1 && !controller.isAutoClosing() && (
                typedChar == '\n'
                || ((cfg.autoCloseBrackets || cfg.autoCloseQuotes) && controller.getClosingPair(typedChar) != null)
                || (cfg.autoCloseHtmlTags && state.getFileType() == FileType.HTML && typedChar == '>')
        );
        boolean hasSnippetMirrors = host.hasActiveSnippetMirrors();
        if (mayHaveSideEffects || hasSnippetMirrors) undoStack.beginAtomicGroup();

        ContentPosition after = advanceCursor(before, text);
        if (hasSnippetMirrors) {
            state.setPendingAtomicCursorFlat(beforeFlat + text.length());
            recordInsertOrReplaceUndo(undoStack, hasDeletedSel, before, delStart, delEnd,
                    deletedSel, text, beforeCursor, selAnchorBefore, after);
        }

        controller.setTypingText(true);
        try {
            if (hasDeletedSel) {
                content.replace(delStart.line, delStart.column, delEnd.line, delEnd.column, text, EditOrigin.USER_TYPING);
            } else {
                content.insert(before.line, before.column, text, EditOrigin.USER_TYPING);
            }
        } finally {
            controller.setTypingText(false);
            if (hasSnippetMirrors) {
                int resolvedFlat = state.getPendingAtomicCursorFlat();
                state.setPendingAtomicCursorFlat(-1);
                if (resolvedFlat >= 0) {
                    after = content.positionAt(Math.max(0, Math.min(resolvedFlat, content.totalLength())));
                }
            }
        }

        if (newCursorPosition != 1 && !hasSnippetMirrors) {
            int resolvedOffset = resolveImeCursorOffset(content, beforeFlat, text.length(), newCursorPosition);
            after = content.positionAt(resolvedOffset);
        }

        state.clearPreferredVisualX();
        host.setCursor(after);
        host.setSelectionAnchor(null);

        if (!hasSnippetMirrors) {
            recordInsertOrReplaceUndo(undoStack, hasDeletedSel, before, delStart, delEnd,
                    deletedSel, text, beforeCursor, selAnchorBefore, after);
        }

        if (mayHaveSideEffects) {
            if (cfg.autoCloseBrackets || cfg.autoCloseQuotes) {
                controller.handleAutoClose(content, beforeFlat + 1, typedChar);
            }
            if (cfg.autoCloseHtmlTags && state.getFileType() == FileType.HTML && typedChar == '>') {
                controller.handleAutoCloseHtmlTag(beforeFlat + 1);
            }
            if (typedChar == '\n') {
                int indentTextEnd = Math.min(content.totalLength(), beforeFlat + 2);
                controller.handleAutoIndent(content.getSubstring(0, indentTextEnd), beforeFlat);
            }
            host.postToUi(undoStack::endAtomicGroup);
        } else if (hasSnippetMirrors) {
            undoStack.endAtomicGroup();
        }

        controller.finishCursorEditVisuals();
        host.notifySelectionChanged();
        controller.updateAutoCompleteAfterTextInput(text);
    }

    private void recordInsertOrReplaceUndo(@NonNull UndoStack undoStack, boolean hasDeletedSel,
                                           @NonNull ContentPosition before,
                                           @Nullable ContentPosition delStart, @Nullable ContentPosition delEnd,
                                           @Nullable String deletedSel, @NonNull String text,
                                           @NonNull ContentPosition beforeCursor, @Nullable ContentPosition selAnchorBefore,
                                           @NonNull ContentPosition after) {
        if (hasDeletedSel && delStart != null && delEnd != null && deletedSel != null) {
            undoStack.recordReplace(delStart.line, delStart.column, delEnd.line, delEnd.column,
                    deletedSel, text, host.snapshotAt(beforeCursor, selAnchorBefore), host.snapshotAt(after, null));
        } else {
            undoStack.recordInsert(before.line, before.column, text,
                    host.snapshotAt(before, null), host.snapshotAt(after, null));
        }
    }

    private void replaceRange(int start, int end, @NonNull String replacement) {
        Content content = state.getContent();
        int total = content.totalLength();
        start = Math.max(0, Math.min(start, total));
        end = Math.max(start, Math.min(end, total));

        ContentPosition startPos = content.positionAt(start);
        ContentPosition endPos = content.positionAt(end);
        content.replace(startPos.line, startPos.column, endPos.line, endPos.column,
                replacement, EditOrigin.IME_COMPOSE);

        int newFlat = Math.min(start + replacement.length(), content.totalLength());
        host.setCursor(content.positionAt(newFlat));
        host.setSelectionAnchor(null);
        host.postEnsureCursorVisible();
        host.setCursorVisible(true);
        host.scheduleBlink();
        host.invalidateView();
        host.scheduleHighlight();
        controller.updateAutoCompleteAfterTextInput(replacement);
    }

    private static int resolveImeCursorOffset(@NonNull Content content,
                                              int replaceStart,
                                              int insertedLength,
                                              int newCursorPosition) {
        int total = content.totalLength();
        long safeStart = Math.max(0L, replaceStart);
        long safeInserted = Math.max(0L, insertedLength);
        long raw = newCursorPosition > 0
                ? safeStart + safeInserted + newCursorPosition - 1L
                : safeStart + newCursorPosition;
        int clamped = raw <= 0L ? 0 : (raw >= total ? total : (int) raw);
        return snapOffsetOnLine(content, clamped, newCursorPosition > 0);
    }

    private static int snapOffsetOnLine(@NonNull Content content, int flatOffset, boolean biasForward) {
        int total = content.totalLength();
        if (flatOffset <= 0 || flatOffset >= total) {
            return Math.max(0, Math.min(flatOffset, total));
        }
        ContentPosition pos = content.positionAt(flatOffset);
        String lineText = content.getLineCopy(pos.line);
        int snappedCol = TextBoundaries.snapBoundary(lineText, pos.column, biasForward);
        return content.flatOffset(pos.line, snappedCol);
    }

    private static int walkCodePoints(@NonNull Content content, int startFlat, int codePointDelta) {
        int total = content.totalLength();
        int pos = snapOffsetOnLine(content, startFlat, codePointDelta > 0);
        if (codePointDelta < 0) {
            int remaining = -codePointDelta;
            while (remaining > 0 && pos > 0) {
                ContentPosition cp = content.positionAt(pos);
                if (cp.column > 0) {
                    int prevCol = TextBoundaries.stepLeft(content.getLineCopy(cp.line), cp.column);
                    pos = content.flatOffset(cp.line, prevCol);
                } else {
                    pos--;
                }
                remaining--;
            }
        } else if (codePointDelta > 0) {
            int remaining = codePointDelta;
            while (remaining > 0 && pos < total) {
                ContentPosition cp = content.positionAt(pos);
                int lineLen = content.lineLength(cp.line);
                if (cp.column < lineLen) {
                    int nextCol = TextBoundaries.stepRight(content.getLineCopy(cp.line), cp.column);
                    pos = content.flatOffset(cp.line, nextCol);
                } else {
                    pos++;
                }
                remaining--;
            }
        }
        return pos;
    }

    private static boolean splitsSurrogatePair(@NonNull Content content, int flatOffset) {
        if (flatOffset <= 0 || flatOffset >= content.totalLength()) return false;
        ContentPosition pos = content.positionAt(flatOffset);
        return pos.column > 0
                && pos.column < content.lineLength(pos.line)
                && Character.isHighSurrogate(content.charAt(pos.line, pos.column - 1))
                && Character.isLowSurrogate(content.charAt(pos.line, pos.column));
    }

    private static String safeSubstring(@NonNull Content content, int start, int end) {
        try {
            return content.getSubstring(start, end);
        } catch (Exception e) {
            return "";
        }
    }
}
