package com.cocode.vcode.ide.views.editor;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.core.editor.text.EditOrigin;
import com.cocode.vcode.ide.core.editor.text.UndoStack;
import com.cocode.vcode.ide.core.keybinding.KeyCommand;
import com.cocode.vcode.ide.core.language.api.CommentToggleSupport;

/**
 * Executes editor clipboard, line-manipulation, indentation, comment-toggle, selection-wrapping,
 * and undo/redo commands against {@link EditorState}.
 */
public final class EditorEditCommands {

    /**
     * Editor host callbacks required by {@link EditorEditCommands}.
     */
    public interface Host {
        @Nullable Context getViewContext();
        boolean isViewFocused();
        void requestViewFocus();
        int getScrollXPx();
        int getScrollYPx();
        void scrollToCoords(int x, int y);
        void postScrollAndEnsureCursorVisible(int scrollX, int scrollY);
        @NonNull UndoStack.EditorSnapshot snapshotAt(@NonNull ContentPosition cur, @Nullable ContentPosition sel);
        void flushActiveComposingToUndo(boolean syncIme);
        void setCursor(@NonNull ContentPosition cursor);
        void setSelectionAnchor(@Nullable ContentPosition anchor);
        void collapseSelection();
        void selectAll();
        boolean hasActiveSnippetMirrors();
        void executeDeletion(@NonNull Runnable deletionAction);
        void deleteRangeWithMirrorUndo(int startLine, int startCol, int endLine, int endCol,
                                       int afterCursorFlatBeforeDelete,
                                       @NonNull String deletedText,
                                       @NonNull UndoStack.EditorSnapshot before,
                                       @NonNull UndoStack.EditorSnapshot after);
        void setUndoRedoActive(boolean active);
        void setLongestLineLength(int longest);
        void setCursorVisible(boolean visible);
        void scheduleBlink();
        void requestViewLayout();
        void invalidateView();
        void scheduleHighlight();
        void dispatchContentChanged();
        void notifySelectionChanged();
        void postEnsureCursorVisible();
        default boolean unfoldRangesContaining(int line) { return false; }
        default boolean foldInnermostAtCursor() { return false; }
        default boolean unfoldInnermostAtCursor() { return false; }
        default boolean foldAll() { return false; }
        default boolean unfoldAll() { return false; }
    }

    private final EditorState state;
    private final Host host;

    public EditorEditCommands(@NonNull EditorState state, @NonNull Host host) {
        this.state = state;
        this.host = host;
    }

    public boolean executeEditorCommand(@NonNull KeyCommand cmd) {
        switch (cmd) {
            case SELECT_ALL: host.selectAll(); return true;
            case COPY: executeCopy(); return true;
            case UNDO: if (state.getConfig().readOnly) return true; undo(); return true;
            case REDO: if (state.getConfig().readOnly) return true; redo(); return true;
            case CUT: if (state.getConfig().readOnly) return true; executeCut(); return true;
            case PASTE: if (state.getConfig().readOnly) return true; paste(); return true;
            case DUPLICATE_LINE: if (state.getConfig().readOnly) return true; duplicateLine(); return true;
            case DELETE_LINE: if (state.getConfig().readOnly) return true; deleteLine(); return true;
            case MOVE_LINE_UP: if (state.getConfig().readOnly) return true; moveLine(true); return true;
            case MOVE_LINE_DOWN: if (state.getConfig().readOnly) return true; moveLine(false); return true;
            case COPY_LINE_UP: if (state.getConfig().readOnly) return true; copyLine(true); return true;
            case COPY_LINE_DOWN: if (state.getConfig().readOnly) return true; copyLine(false); return true;
            case TOGGLE_COMMENT: if (state.getConfig().readOnly) return true; toggleComment(); return true;
            case INDENT: if (state.getConfig().readOnly) return true; indent(); return true;
            case OUTDENT: if (state.getConfig().readOnly) return true; outdent(); return true;
            case INSERT_LINE_BELOW: if (state.getConfig().readOnly) return true; insertLineBelow(); return true;
            case INSERT_LINE_ABOVE: if (state.getConfig().readOnly) return true; insertLineAbove(); return true;
            case FOLD_INNERMOST: return host.foldInnermostAtCursor();
            case UNFOLD_INNERMOST: return host.unfoldInnermostAtCursor();
            case FOLD_ALL: return host.foldAll();
            case UNFOLD_ALL: return host.unfoldAll();
            default: return false;
        }
    }

    public void undo() {
        performUndoOrRedo(true);
    }

    public void redo() {
        performUndoOrRedo(false);
    }

    private void performUndoOrRedo(boolean isUndo) {
        if (state.getConfig().readOnly) return;
        host.flushActiveComposingToUndo(false);
        state.clearPreferredVisualX();
        UndoStack undoStack = state.getUndoStack();
        if (isUndo) {
            undoStack.commitPending();
            if (!undoStack.canUndo()) return;
        } else if (!undoStack.canRedo()) {
            return;
        }

        Content content = state.getContent();
        host.setUndoRedoActive(true);
        UndoStack.EditorSnapshot restored;
        try {
            restored = isUndo ? undoStack.undo(content) : undoStack.redo(content);
            if (restored != null) {
                host.setCursor(state.clampPosition(restored.cursor));
                host.setSelectionAnchor(restored.selectionAnchor != null
                        ? state.clampPosition(restored.selectionAnchor) : null);
            } else {
                host.setCursor(state.clampPosition(state.getCursor()));
                ContentPosition curAnchor = state.getSelectionAnchor();
                host.setSelectionAnchor(curAnchor != null ? state.clampPosition(curAnchor) : null);
            }
            host.setLongestLineLength(content.longestLineLength());
        } finally {
            host.setUndoRedoActive(false);
        }

        host.unfoldRangesContaining(state.getCursor().line);
        ContentPosition anchorAfter = state.getSelectionAnchor();
        if (anchorAfter != null) {
            host.unfoldRangesContaining(anchorAfter.line);
        }
        host.dispatchContentChanged();
        if (!host.isViewFocused()) host.requestViewFocus();
        host.requestViewLayout();
        host.invalidateView();
        host.scheduleHighlight();
        host.notifySelectionChanged();
        int sx = restored != null ? restored.scrollX : host.getScrollXPx();
        int sy = restored != null ? restored.scrollY : host.getScrollYPx();
        host.postScrollAndEnsureCursorVisible(sx, sy);
    }

    public void executeCopy() {
        if (state.hasSelection()) {
            copySelection();
        } else {
            copyCurrentLine();
        }
    }

    public void copySelection() {
        copySelectionToClipboard();
        host.collapseSelection();
    }

    public void executeCut() {
        if (state.hasSelection()) {
            cutSelection();
        } else {
            copyCurrentLine();
            deleteLine();
        }
    }

    private void copyCurrentLine() {
        Content content = state.getContent();
        int line = state.getCursor().line;
        if (line < 0 || line >= content.lineCount()) return;
        writeClipboard(content.getLineCopy(line) + "\n");
    }

    private void copySelectionToClipboard() {
        if (state.getSelectionAnchor() == null) return;
        int start = state.getSelectionStart();
        int end = state.getSelectionEnd();
        if (start >= end) return;
        try {
            writeClipboard(state.getContent().getSubstring(start, end));
        } catch (Exception ignored) {
        }
    }

    private void writeClipboard(@NonNull String text) {
        Context ctx = host.getViewContext();
        if (ctx == null) return;
        ClipboardManager clipboard = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("code", text));
        }
    }

    public void cutSelection() {
        if (state.getConfig().readOnly || state.getSelectionAnchor() == null) return;
        copySelectionToClipboard();
        int start = state.getSelectionStart();
        int end = state.getSelectionEnd();
        if (start >= end) {
            host.setSelectionAnchor(null);
            host.invalidateView();
            host.notifySelectionChanged();
            return;
        }
        Content content = state.getContent();
        ContentPosition startPos = content.positionAt(start);
        ContentPosition endPos = content.positionAt(end);
        ContentPosition selAnchorBefore = state.getSelectionAnchor();
        ContentPosition beforeCursor = state.getCursor();
        String deleted;
        try {
            deleted = content.getSubstring(start, end);
        } catch (Exception e) {
            deleted = "";
        }
        final String finalDeleted = deleted;
        host.executeDeletion(() -> {
            host.setCursor(startPos);
            host.setSelectionAnchor(null);
            host.deleteRangeWithMirrorUndo(startPos.line, startPos.column, endPos.line, endPos.column,
                    start, finalDeleted, host.snapshotAt(beforeCursor, selAnchorBefore), host.snapshotAt(startPos, null));
        });
        state.getUndoStack().commitPending();
        host.invalidateView();
        host.scheduleHighlight();
        host.notifySelectionChanged();
    }

    public void paste() {
        if (state.getConfig().readOnly) return;
        Context ctx = host.getViewContext();
        if (ctx == null) return;
        ClipboardManager clipboard = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard == null || !clipboard.hasPrimaryClip()) return;
        ClipData clip = clipboard.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) return;
        CharSequence text = clip.getItemAt(0).coerceToText(ctx);
        if (text == null || text.length() == 0) return;
        insertOrReplaceSelection(text.toString(), false, false);
    }

    public void insertText(@Nullable String textToInsert) {
        if (state.getConfig().readOnly || textToInsert == null || textToInsert.isEmpty()) return;
        insertOrReplaceSelection(textToInsert, true, true);
    }

    public void insertOrReplaceSelection(@NonNull String textToInsert,
                                         boolean dispatchContentChange,
                                         boolean showCursor) {
        if (state.getConfig().readOnly) return;
        host.flushActiveComposingToUndo(false);
        state.clearPreferredVisualX();
        Content content = state.getContent();
        UndoStack undoStack = state.getUndoStack();

        ContentPosition selAnchorBefore = state.getSelectionAnchor();
        ContentPosition beforeCursor = state.getCursor();
        String deletedSel = "";
        ContentPosition delStart = null;
        ContentPosition delEnd = null;
        int selStart = -1;

        if (selAnchorBefore != null) {
            selStart = state.getSelectionStart();
            int selEnd = state.getSelectionEnd();
            if (selStart != selEnd) {
                delStart = content.positionAt(selStart);
                delEnd = content.positionAt(selEnd);
                try {
                    deletedSel = content.getSubstring(selStart, selEnd);
                } catch (Exception e) {
                    deletedSel = "";
                }
            }
            host.setSelectionAnchor(null);
        }

        boolean mirrorUndo = host.hasActiveSnippetMirrors();
        ContentPosition newCursor;
        if (!deletedSel.isEmpty() && delStart != null && delEnd != null) {
            newCursor = UndoStack.advancePosition(delStart.line, delStart.column, textToInsert);
            UndoStack.EditorSnapshot snapBefore = host.snapshotAt(beforeCursor, selAnchorBefore);
            UndoStack.EditorSnapshot snapAfter = host.snapshotAt(newCursor, null);
            if (mirrorUndo) {
                undoStack.beginAtomicGroup();
                state.setPendingAtomicCursorFlat(selStart + textToInsert.length());
                undoStack.recordReplace(delStart.line, delStart.column, delEnd.line, delEnd.column,
                        deletedSel, textToInsert, snapBefore, snapAfter);
            }
            try {
                content.replace(delStart.line, delStart.column, delEnd.line, delEnd.column,
                        textToInsert, EditOrigin.USER_TYPING);
                if (!mirrorUndo) {
                    undoStack.recordReplace(delStart.line, delStart.column, delEnd.line, delEnd.column,
                            deletedSel, textToInsert, snapBefore, snapAfter);
                    undoStack.commitPending();
                }
            } finally {
                newCursor = resolveAtomicCursor(newCursor, mirrorUndo);
            }
        } else {
            ContentPosition insertStart = beforeCursor;
            int insertStartFlat = content.flatOffset(insertStart);
            newCursor = UndoStack.advancePosition(insertStart.line, insertStart.column, textToInsert);
            UndoStack.EditorSnapshot snapBefore = host.snapshotAt(insertStart, null);
            UndoStack.EditorSnapshot snapAfter = host.snapshotAt(newCursor, null);
            if (mirrorUndo) {
                undoStack.beginAtomicGroup();
                state.setPendingAtomicCursorFlat(insertStartFlat + textToInsert.length());
                undoStack.recordInsert(insertStart.line, insertStart.column, textToInsert, snapBefore, snapAfter);
            }
            try {
                content.insert(insertStart.line, insertStart.column, textToInsert, EditOrigin.USER_TYPING);
                if (!mirrorUndo) {
                    undoStack.recordInsert(insertStart.line, insertStart.column, textToInsert, snapBefore, snapAfter);
                    undoStack.commitPending();
                }
            } finally {
                newCursor = resolveAtomicCursor(newCursor, mirrorUndo);
            }
        }

        host.setCursor(newCursor);
        host.setSelectionAnchor(null);
        if (showCursor) {
            host.setCursorVisible(true);
            host.scheduleBlink();
        }
        host.invalidateView();
        host.scheduleHighlight();
        if (dispatchContentChange) host.dispatchContentChanged();
        host.notifySelectionChanged();
    }

    public void wrapSelection(@Nullable String open, @Nullable String close) {
        if (state.getConfig().readOnly || open == null || close == null) return;
        Content content = state.getContent();
        if (state.getSelectionAnchor() == null || state.getSelectionStart() == state.getSelectionEnd()) {
            insertText(open + close);
            ContentPosition cur = state.getCursor();
            if (cur.column >= close.length()) {
                host.setCursor(new ContentPosition(cur.line, cur.column - close.length()));
                host.setCursorVisible(true);
                host.scheduleBlink();
                host.postEnsureCursorVisible();
                host.invalidateView();
                host.notifySelectionChanged();
            }
            return;
        }

        host.flushActiveComposingToUndo(false);
        state.clearPreferredVisualX();
        int selStart = state.getSelectionStart();
        int selEnd = state.getSelectionEnd();
        String selected;
        try {
            selected = content.getSubstring(selStart, selEnd);
        } catch (Exception e) {
            selected = "";
        }
        String wrapped = open + selected + close;
        ContentPosition selAnchorBefore = state.getSelectionAnchor();
        ContentPosition beforeCursor = state.getCursor();
        ContentPosition delStart = content.positionAt(selStart);
        ContentPosition delEnd = content.positionAt(selEnd);
        ContentPosition newCursor = UndoStack.advancePosition(delStart.line, delStart.column, wrapped);
        UndoStack.EditorSnapshot snapBefore = host.snapshotAt(beforeCursor, selAnchorBefore);
        UndoStack.EditorSnapshot snapAfter = host.snapshotAt(newCursor, null);

        UndoStack undoStack = state.getUndoStack();
        boolean mirrorUndo = host.hasActiveSnippetMirrors();
        if (mirrorUndo) {
            undoStack.beginAtomicGroup();
            state.setPendingAtomicCursorFlat(selStart + wrapped.length());
            undoStack.recordReplace(delStart.line, delStart.column, delEnd.line, delEnd.column,
                    selected, wrapped, snapBefore, snapAfter);
        }
        try {
            content.replace(delStart.line, delStart.column, delEnd.line, delEnd.column, wrapped, EditOrigin.USER_TYPING);
            if (!mirrorUndo) {
                undoStack.recordReplace(delStart.line, delStart.column, delEnd.line, delEnd.column,
                        selected, wrapped, snapBefore, snapAfter);
                undoStack.commitPending();
            }
        } finally {
            newCursor = resolveAtomicCursor(newCursor, mirrorUndo);
        }

        host.setCursor(newCursor);
        host.setSelectionAnchor(null);
        host.setCursorVisible(true);
        host.invalidateView();
        host.scheduleHighlight();
        host.dispatchContentChanged();
        host.notifySelectionChanged();
        host.scheduleBlink();
    }

    public void duplicateLine() {
        if (state.getConfig().readOnly) return;
        Content content = state.getContent();
        UndoStack undoStack = state.getUndoStack();
        if (state.hasSelection()) {
            int start = state.getSelectionStart();
            int end = state.getSelectionEnd();
            if (start < end) {
                String selected;
                try {
                    selected = content.getSubstring(start, end);
                } catch (Exception e) {
                    selected = "";
                }
                if (!selected.isEmpty()) {
                    ContentPosition endPos = content.positionAt(end);
                    UndoStack.EditorSnapshot before = host.snapshotAt(state.getCursor(), state.getSelectionAnchor());
                    content.insert(endPos.line, endPos.column, selected, EditOrigin.USER_TYPING);
                    ContentPosition newEndPos = UndoStack.advancePosition(endPos.line, endPos.column, selected);
                    host.setSelectionAnchor(endPos);
                    host.setCursor(newEndPos);
                    undoStack.recordInsert(endPos.line, endPos.column, selected, before, host.snapshotAt(newEndPos, endPos));
                    undoStack.commitPending();
                    host.invalidateView();
                    host.scheduleHighlight();
                    host.notifySelectionChanged();
                    return;
                }
            }
        }

        ContentPosition cursor = state.getCursor();
        int line = cursor.line;
        if (line < 0 || line >= content.lineCount()) return;
        String lineText = content.getLineCopy(line);
        UndoStack.EditorSnapshot before = host.snapshotAt(cursor, null);
        int lineLen = content.lineLength(line);
        content.insert(line, lineLen, "\n" + lineText, EditOrigin.USER_TYPING);
        ContentPosition newCursor = new ContentPosition(line + 1, Math.min(cursor.column, lineText.length()));
        undoStack.recordInsert(line, lineLen, "\n" + lineText, before, host.snapshotAt(newCursor, null));
        undoStack.commitPending();
        finishMutation(newCursor, null, true);
    }

    public void deleteLine() {
        if (state.getConfig().readOnly) return;
        host.executeDeletion(this::deleteLineInternal);
    }

    private void deleteLineInternal() {
        Content content = state.getContent();
        UndoStack undoStack = state.getUndoStack();
        ContentPosition cursor = state.getCursor();
        int line = cursor.line;
        int lineCount = content.lineCount();
        if (lineCount == 0) return;

        UndoStack.EditorSnapshot before = host.snapshotAt(cursor, state.getSelectionAnchor());
        ContentPosition newCursor;
        if (lineCount == 1) {
            int len = content.lineLength(0);
            if (len == 0) return;
            String deletedText = content.getLineCopy(0);
            content.delete(0, 0, 0, len, EditOrigin.USER_TYPING);
            newCursor = new ContentPosition(0, 0);
            undoStack.recordDelete(0, 0, 0, len, deletedText, before, host.snapshotAt(newCursor, null));
        } else if (line < lineCount - 1) {
            String deletedText = content.getLineCopy(line) + "\n";
            content.delete(line, 0, line + 1, 0, EditOrigin.USER_TYPING);
            newCursor = new ContentPosition(line, Math.min(cursor.column, content.lineLength(line)));
            undoStack.recordDelete(line, 0, line + 1, 0, deletedText, before, host.snapshotAt(newCursor, null));
        } else {
            int prevLen = content.lineLength(line - 1);
            int curLen = content.lineLength(line);
            String deletedText = "\n" + content.getLineCopy(line);
            content.delete(line - 1, prevLen, line, curLen, EditOrigin.USER_TYPING);
            newCursor = new ContentPosition(line - 1, Math.min(cursor.column, prevLen));
            undoStack.recordDelete(line - 1, prevLen, line, curLen, deletedText, before, host.snapshotAt(newCursor, null));
        }
        undoStack.commitPending();
        finishMutation(newCursor, null, true);
    }

    public void moveLine(boolean up) {
        if (state.getConfig().readOnly) return;
        Content content = state.getContent();
        UndoStack undoStack = state.getUndoStack();
        int[] bounds = resolveSelectedLineRange();
        int startLine = bounds[0];
        int endLine = bounds[1];

        ContentPosition cursor = state.getCursor();
        ContentPosition selectionAnchor = state.getSelectionAnchor();
        if (up) {
            if (startLine <= 0) return;
            undoStack.beginAtomicGroup();
            try {
                String prevLineText = content.getLineCopy(startLine - 1);
                UndoStack.EditorSnapshot before = host.snapshotAt(cursor, selectionAnchor);
                content.delete(startLine - 1, 0, startLine, 0, EditOrigin.USER_TYPING);
                undoStack.recordDelete(startLine - 1, 0, startLine, 0, prevLineText + "\n", before, null);

                int targetLine = endLine - 1;
                int targetLineLen = content.lineLength(targetLine);
                content.insert(targetLine, targetLineLen, "\n" + prevLineText, EditOrigin.USER_TYPING);

                ContentPosition newCursor = new ContentPosition(cursor.line - 1,
                        Math.min(cursor.column, content.lineLength(cursor.line - 1)));
                ContentPosition newAnchor = selectionAnchor != null
                        ? new ContentPosition(selectionAnchor.line - 1,
                                Math.min(selectionAnchor.column, content.lineLength(selectionAnchor.line - 1)))
                        : null;
                undoStack.recordInsert(targetLine, targetLineLen, "\n" + prevLineText, null,
                        host.snapshotAt(newCursor, newAnchor));
                finishMutation(newCursor, newAnchor, true);
            } finally {
                undoStack.endAtomicGroup();
            }
            return;
        }

        int lineCount = content.lineCount();
        if (endLine >= lineCount - 1) return;
        undoStack.beginAtomicGroup();
        try {
            String nextLineText = content.getLineCopy(endLine + 1);
            UndoStack.EditorSnapshot before = host.snapshotAt(cursor, selectionAnchor);
            if (endLine + 1 == lineCount - 1) {
                int lenBefore = content.lineLength(endLine);
                int nextLen = content.lineLength(endLine + 1);
                content.delete(endLine, lenBefore, endLine + 1, nextLen, EditOrigin.USER_TYPING);
                undoStack.recordDelete(endLine, lenBefore, endLine + 1, nextLen, "\n" + nextLineText, before, null);
            } else {
                content.delete(endLine + 1, 0, endLine + 2, 0, EditOrigin.USER_TYPING);
                undoStack.recordDelete(endLine + 1, 0, endLine + 2, 0, nextLineText + "\n", before, null);
            }
            content.insert(startLine, 0, nextLineText + "\n", EditOrigin.USER_TYPING);

            ContentPosition newCursor = new ContentPosition(cursor.line + 1,
                    Math.min(cursor.column, content.lineLength(cursor.line + 1)));
            ContentPosition newAnchor = selectionAnchor != null
                    ? new ContentPosition(selectionAnchor.line + 1,
                            Math.min(selectionAnchor.column, content.lineLength(selectionAnchor.line + 1)))
                    : null;
            undoStack.recordInsert(startLine, 0, nextLineText + "\n", null, host.snapshotAt(newCursor, newAnchor));
            finishMutation(newCursor, newAnchor, true);
        } finally {
            undoStack.endAtomicGroup();
        }
    }

    public void copyLine(boolean up) {
        if (state.getConfig().readOnly) return;
        Content content = state.getContent();
        UndoStack undoStack = state.getUndoStack();
        int[] bounds = resolveSelectedLineRange();
        int startLine = bounds[0];
        int endLine = bounds[1];

        StringBuilder block = new StringBuilder();
        for (int l = startLine; l <= endLine; l++) {
            if (l > startLine) block.append('\n');
            block.append(content.getLineCopy(l));
        }
        String blockText = block.toString();
        int numLines = endLine - startLine + 1;

        ContentPosition cursor = state.getCursor();
        ContentPosition selectionAnchor = state.getSelectionAnchor();
        UndoStack.EditorSnapshot before = host.snapshotAt(cursor, selectionAnchor);
        undoStack.beginAtomicGroup();
        try {
            if (up) {
                content.insert(startLine, 0, blockText + "\n", EditOrigin.USER_TYPING);
                undoStack.recordInsert(startLine, 0, blockText + "\n", before, host.snapshotAt(cursor, selectionAnchor));
                finishMutation(cursor, selectionAnchor, true);
            } else {
                ContentPosition newCursor = new ContentPosition(cursor.line + numLines, cursor.column);
                ContentPosition newAnchor = selectionAnchor != null
                        ? new ContentPosition(selectionAnchor.line + numLines, selectionAnchor.column) : null;
                UndoStack.EditorSnapshot after = host.snapshotAt(newCursor, newAnchor);
                if (endLine == content.lineCount() - 1) {
                    int targetCol = content.lineLength(endLine);
                    content.insert(endLine, targetCol, "\n" + blockText, EditOrigin.USER_TYPING);
                    undoStack.recordInsert(endLine, targetCol, "\n" + blockText, before, after);
                } else {
                    content.insert(endLine + 1, 0, blockText + "\n", EditOrigin.USER_TYPING);
                    undoStack.recordInsert(endLine + 1, 0, blockText + "\n", before, after);
                }
                finishMutation(newCursor, newAnchor, true);
            }
        } finally {
            undoStack.endAtomicGroup();
        }
    }

    public void insertLineBelow() {
        if (state.getConfig().readOnly) return;
        Content content = state.getContent();
        ContentPosition cursor = state.getCursor();
        int line = cursor.line;
        int lineLen = content.lineLength(line);
        String indent = getLeadingWhitespace(content.getLineCopy(line));
        UndoStack.EditorSnapshot before = host.snapshotAt(cursor, state.getSelectionAnchor());
        String toInsert = "\n" + indent;
        content.insert(line, lineLen, toInsert, EditOrigin.USER_TYPING);
        ContentPosition newCursor = new ContentPosition(line + 1, indent.length());
        state.getUndoStack().recordInsert(line, lineLen, toInsert, before, host.snapshotAt(newCursor, null));
        state.getUndoStack().commitPending();
        finishMutation(newCursor, null, false);
    }

    public void insertLineAbove() {
        if (state.getConfig().readOnly) return;
        Content content = state.getContent();
        ContentPosition cursor = state.getCursor();
        int line = cursor.line;
        String indent = getLeadingWhitespace(content.getLineCopy(line));
        UndoStack.EditorSnapshot before = host.snapshotAt(cursor, state.getSelectionAnchor());
        String toInsert = indent + "\n";
        content.insert(line, 0, toInsert, EditOrigin.USER_TYPING);
        ContentPosition newCursor = new ContentPosition(line, indent.length());
        state.getUndoStack().recordInsert(line, 0, toInsert, before, host.snapshotAt(newCursor, null));
        state.getUndoStack().commitPending();
        finishMutation(newCursor, null, false);
    }

    public void indent() {
        if (state.getConfig().readOnly) return;
        Content content = state.getContent();
        UndoStack undoStack = state.getUndoStack();
        ContentPosition cursor = state.getCursor();
        ContentPosition selectionAnchor = state.getSelectionAnchor();
        String spaces = state.getIndentUnit();

        if (state.hasSelection()) {
            int[] bounds = resolveSelectedLineRange();
            UndoStack.EditorSnapshot before = host.snapshotAt(cursor, selectionAnchor);
            ContentPosition newCursor = new ContentPosition(cursor.line, cursor.column + spaces.length());
            ContentPosition newAnchor = selectionAnchor != null
                    ? new ContentPosition(selectionAnchor.line, selectionAnchor.column + spaces.length()) : null;
            UndoStack.EditorSnapshot after = host.snapshotAt(newCursor, newAnchor);
            undoStack.beginAtomicGroup();
            try {
                for (int l = bounds[0]; l <= bounds[1]; l++) {
                    content.insert(l, 0, spaces, EditOrigin.USER_TYPING);
                    undoStack.recordInsert(l, 0, spaces, before, after);
                }
                host.setCursor(newCursor);
                host.setSelectionAnchor(newAnchor);
            } finally {
                undoStack.endAtomicGroup();
            }
            host.invalidateView();
            host.scheduleHighlight();
            host.notifySelectionChanged();
            return;
        }

        int start = state.getSelectionStart();
        ContentPosition startPos = content.positionAt(start);
        UndoStack.EditorSnapshot before = host.snapshotAt(cursor, null);
        content.insert(startPos.line, startPos.column, spaces, EditOrigin.USER_TYPING);
        ContentPosition newCursor = content.positionAt(start + spaces.length());
        undoStack.recordInsert(startPos.line, startPos.column, spaces, before, host.snapshotAt(newCursor, null));
        host.setCursor(newCursor);
        host.setSelectionAnchor(null);
        host.setCursorVisible(true);
        host.scheduleBlink();
        host.postEnsureCursorVisible();
        host.invalidateView();
        host.scheduleHighlight();
    }

    public void outdent() {
        if (state.getConfig().readOnly) return;
        Content content = state.getContent();
        UndoStack undoStack = state.getUndoStack();
        ContentPosition cursor = state.getCursor();
        ContentPosition selectionAnchor = state.getSelectionAnchor();
        int[] bounds = resolveSelectedLineRange();
        int indentLen = Math.max(1, state.getConfig().tabSize);

        UndoStack.EditorSnapshot before = host.snapshotAt(cursor, selectionAnchor);
        ContentPosition newCursor = new ContentPosition(cursor.line, Math.max(0, cursor.column - indentLen));
        ContentPosition newAnchor = selectionAnchor != null
                ? new ContentPosition(selectionAnchor.line, Math.max(0, selectionAnchor.column - indentLen)) : null;
        UndoStack.EditorSnapshot after = host.snapshotAt(newCursor, newAnchor);
        boolean modified = false;

        undoStack.beginAtomicGroup();
        try {
            for (int l = bounds[0]; l <= bounds[1]; l++) {
                int lineLen = content.lineLength(l);
                if (lineLen == 0) continue;
                int removeChars = 0;
                if (content.charAt(l, 0) == '\t') {
                    removeChars = 1;
                } else {
                    while (removeChars < indentLen && removeChars < lineLen && content.charAt(l, removeChars) == ' ') {
                        removeChars++;
                    }
                }
                if (removeChars > 0) {
                    String removed = content.getLineCopy(l).substring(0, removeChars);
                    content.delete(l, 0, l, removeChars, EditOrigin.USER_TYPING);
                    undoStack.recordDelete(l, 0, l, removeChars, removed, before, after);
                    modified = true;
                }
            }
            if (modified) {
                host.setCursor(newCursor);
                host.setSelectionAnchor(newAnchor);
            }
        } finally {
            undoStack.endAtomicGroup();
        }
        if (modified) {
            finishMutation(newCursor, newAnchor, false);
        }
    }

    public void toggleComment() {
        if (state.getConfig().readOnly) return;
        int[] bounds = resolveSelectedLineRange();
        CommentToggleSupport.CommentResult result = CommentToggleSupport.toggleComment(
                state.getContent(), state.getUndoStack(), bounds[0], bounds[1],
                state.getFileType(), state.getCursor(), state.getSelectionAnchor());
        finishMutation(result.newCursor, result.newSelectionAnchor, false);
    }

    private int[] resolveSelectedLineRange() {
        if (!state.hasSelection()) {
            int line = state.getCursor().line;
            return new int[]{line, line};
        }
        Content content = state.getContent();
        int startLine = content.positionAt(state.getSelectionStart()).line;
        ContentPosition endPos = content.positionAt(state.getSelectionEnd());
        int endLine = (endPos.column == 0 && endPos.line > startLine) ? endPos.line - 1 : endPos.line;
        return new int[]{startLine, endLine};
    }

    @NonNull
    private ContentPosition resolveAtomicCursor(@NonNull ContentPosition fallback, boolean mirrorUndo) {
        if (!mirrorUndo) return fallback;
        ContentPosition resolved = fallback;
        int resolvedFlat = state.getPendingAtomicCursorFlat();
        state.setPendingAtomicCursorFlat(-1);
        if (resolvedFlat >= 0) {
            Content content = state.getContent();
            resolved = content.positionAt(Math.max(0, Math.min(resolvedFlat, content.totalLength())));
        }
        state.getUndoStack().endAtomicGroup();
        return resolved;
    }

    private void finishMutation(@NonNull ContentPosition newCursor,
                                @Nullable ContentPosition newAnchor,
                                boolean ensureFocused) {
        host.setCursor(newCursor);
        host.setSelectionAnchor(newAnchor);
        host.setCursorVisible(true);
        host.scheduleBlink();
        if (ensureFocused && !host.isViewFocused()) {
            host.requestViewFocus();
        }
        host.postEnsureCursorVisible();
        host.invalidateView();
        host.scheduleHighlight();
        host.notifySelectionChanged();
    }

    @NonNull
    private static String getLeadingWhitespace(@Nullable String s) {
        if (s == null) return "";
        int i = 0;
        while (i < s.length() && (s.charAt(i) == ' ' || s.charAt(i) == '\t')) {
            i++;
        }
        return s.substring(0, i);
    }
}
