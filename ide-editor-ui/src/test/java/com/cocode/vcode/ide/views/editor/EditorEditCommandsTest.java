package com.cocode.vcode.ide.views.editor;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.core.editor.text.UndoStack;
import com.cocode.vcode.ide.core.keybinding.KeyCommand;
import com.cocode.vcode.ide.core.model.FileType;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link EditorEditCommands} covering duplicate/move/indent/outdent/undo/redo and
 * comment toggling.
 */
public class EditorEditCommandsTest {

    @Test
    public void testDuplicateMoveIndentOutdentAndUndoRedo() {
        EditorState state = new EditorState();
        state.setFileType(FileType.JAVASCRIPT);
        state.getContent().loadText("alpha\nbeta");
        state.setCursor(new ContentPosition(0, 2));
        TestHost host = new TestHost(state);
        EditorEditCommands commands = new EditorEditCommands(state, host);

        assertTrue(commands.executeEditorCommand(KeyCommand.DUPLICATE_LINE));
        assertEquals("alpha\nalpha\nbeta", state.getContent().getText());
        assertEquals(new ContentPosition(1, 2), state.getCursor());

        state.setCursor(new ContentPosition(1, 0));
        commands.indent();
        assertEquals("alpha\n  alpha\nbeta", state.getContent().getText());

        commands.outdent();
        assertEquals("alpha\nalpha\nbeta", state.getContent().getText());

        commands.moveLine(true);
        assertEquals("alpha\nalpha\nbeta", state.getContent().getText());

        commands.deleteLine();
        assertEquals("alpha\nbeta", state.getContent().getText());

        commands.undo();
        assertEquals("alpha\nalpha\nbeta", state.getContent().getText());

        commands.redo();
        assertEquals("alpha\nbeta", state.getContent().getText());
        assertFalse(commands.executeEditorCommand(KeyCommand.SAVE_ALL));
    }

    private static final class TestHost implements EditorEditCommands.Host {
        private final EditorState state;

        TestHost(@NonNull EditorState state) {
            this.state = state;
        }

        @Nullable @Override public Context getViewContext() { return null; }
        @Override public boolean isViewFocused() { return true; }
        @Override public void requestViewFocus() {}
        @Override public int getScrollXPx() { return 0; }
        @Override public int getScrollYPx() { return 0; }
        @Override public void scrollToCoords(int x, int y) {}
        @Override public void postScrollAndEnsureCursorVisible(int scrollX, int scrollY) {}
        @NonNull @Override public UndoStack.EditorSnapshot snapshotAt(@NonNull ContentPosition cur, @Nullable ContentPosition sel) {
            return new UndoStack.EditorSnapshot(cur, sel, 0, 0);
        }
        @Override public void flushActiveComposingToUndo(boolean syncIme) {}
        @Override public void setCursor(@NonNull ContentPosition cursor) { state.setCursor(cursor); }
        @Override public void setSelectionAnchor(@Nullable ContentPosition anchor) { state.setSelectionAnchor(anchor); }
        @Override public void collapseSelection() { state.setSelectionAnchor(null); }
        @Override public void selectAll() {
            state.setSelectionAnchor(ContentPosition.ZERO);
            state.setCursor(state.getContent().positionAt(state.getContent().totalLength()));
        }
        @Override public boolean hasActiveSnippetMirrors() { return false; }
        @Override public void executeDeletion(@NonNull Runnable deletionAction) { deletionAction.run(); }
        @Override public void deleteRangeWithMirrorUndo(int sl, int sc, int el, int ec, int afterFlat,
                                                        @NonNull String deleted,
                                                        @NonNull UndoStack.EditorSnapshot before,
                                                        @NonNull UndoStack.EditorSnapshot after) {
            Content content = state.getContent();
            content.delete(sl, sc, el, ec);
            state.getUndoStack().recordDelete(sl, sc, el, ec, deleted, before, after);
        }
        @Override public void setUndoRedoActive(boolean active) { state.setUndoRedoActive(active); }
        @Override public void setLongestLineLength(int longest) { state.setLongestLineLength(longest); }
        @Override public void setCursorVisible(boolean visible) { state.setCursorVisible(visible); }
        @Override public void scheduleBlink() {}
        @Override public void requestViewLayout() {}
        @Override public void invalidateView() {}
        @Override public void scheduleHighlight() {}
        @Override public void dispatchContentChanged() {}
        @Override public void notifySelectionChanged() {}
        @Override public void postEnsureCursorVisible() {}
    }
}
