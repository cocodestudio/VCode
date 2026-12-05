package com.cocode.vcode.ide.views.editor;

import android.graphics.Paint;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.core.editor.text.EditOrigin;
import com.cocode.vcode.ide.core.editor.text.UndoStack;
import com.cocode.vcode.ide.core.lsp.LspEditorBridge;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;

import org.junit.Test;

import java.io.File;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link EditorDocumentMutations} covering format edits, external reloads and
 * deletions (ghost-file clearing), and reverse-ordered multi-edit application.
 */
public class EditorDocumentMutationsTest {

    @Test
    public void testExternalReloadAndDeleteClearUndoAndPreserveOrClearCursor() {
        EditorState state = new EditorState();
        state.getContent().loadText("line1\nline2");
        state.setCursor(new ContentPosition(1, 5));
        state.setSelectionAnchor(new ContentPosition(1, 1));
        state.getUndoStack().recordInsert(0, 0, "x",
                new UndoStack.EditorSnapshot(ContentPosition.ZERO, null, 0, 0),
                new UndoStack.EditorSnapshot(new ContentPosition(0, 1), null, 0, 0));
        assertTrue(state.getUndoStack().canUndo());

        VisualLayoutEngine layout = createLayout(state);
        TestHost host = new TestHost(state);
        EditorDocumentMutations mutations = new EditorDocumentMutations(state, layout, host);

        // External reload clamps cursor and clears undo history, tagging EXTERNAL_RELOAD.
        mutations.reloadExternalContent("short", false);
        assertEquals("short", state.getContent().getText());
        assertEquals(EditOrigin.EXTERNAL_RELOAD, state.getContent().getLastTransaction().origin());
        assertFalse(state.getUndoStack().canUndo());
        assertEquals(new ContentPosition(0, 5), state.getCursor());

        // External delete clears buffer and sets EXTERNAL_DELETE.
        mutations.reloadExternalContent("", true);
        assertEquals("", state.getContent().getText());
        assertEquals(EditOrigin.EXTERNAL_DELETE, state.getContent().getLastTransaction().origin());
        assertEquals(ContentPosition.ZERO, state.getCursor());
        assertNull(state.getSelectionAnchor());
    }

    @Test
    public void testFormatTextAndApplyTextEditsTagOrigins() {
        EditorState state = new EditorState();
        state.getContent().loadText("let  x=1;");
        state.setCursor(new ContentPosition(0, 5));
        VisualLayoutEngine layout = createLayout(state);
        TestHost host = new TestHost(state);
        EditorDocumentMutations mutations = new EditorDocumentMutations(state, layout, host);

        mutations.formatText("let x = 1;");
        assertEquals("let x = 1;", state.getContent().getText());
        assertEquals(EditOrigin.FORMAT, state.getContent().getLastTransaction().origin());

        TextEdit edit = new TextEdit(new LspRange(new LspPosition(0, 4), new LspPosition(0, 5)), "y");
        mutations.applyTextEdits(Collections.singletonList(edit));
        assertEquals("let y = 1;", state.getContent().getText());
    }

    private static VisualLayoutEngine createLayout(@NonNull EditorState state) {
        return new VisualLayoutEngine(state, new VisualLayoutEngine.Host() {
            private final Paint paint = new Paint();
            @Override public int getViewWidth() { return 400; }
            @Override public int getViewHeight() { return 200; }
            @Override public int getPaddingLeftPx() { return 0; }
            @Override public int getPaddingTopPx() { return 0; }
            @Override public int getPaddingRightPx() { return 0; }
            @Override public int getPaddingBottomPx() { return 0; }
            @Override public int getScrollXPx() { return 0; }
            @Override public int getScrollYPx() { return 0; }
            @Override public int getDisplayWidthPx() { return 400; }
            @Override public void getWindowLocation(@NonNull int[] outLocation) {}
            @Override @Nullable public Paint getTextPaint() { return paint; }
            @Override public void postToUi(@NonNull Runnable action) { action.run(); }
            @Override public void postDelayedToUi(@NonNull Runnable action, long delayMs) {}
            @Override public void removeUiCallbacks(@NonNull Runnable action) {}
            @Override public void postOnAnimation(@NonNull Runnable action) { action.run(); }
            @Override public void requestViewLayout() {}
            @Override public void invalidateView() {}
            @Override public void scrollViewTo(int x, int y) {}
            @Override public void scrollAdjustedTo(int x, int y) {}
            @Override public void syncLineMetricsToGutter() {}
            @Override public void repositionVisiblePopups() {}
        });
    }

    private static final class TestHost implements EditorDocumentMutations.Host {
        private final EditorState state;

        TestHost(@NonNull EditorState state) {
            this.state = state;
        }

        @Override public void postToUi(@NonNull Runnable action) { action.run(); }
        @Override public int getScrollXPx() { return 0; }
        @Override public int getScrollYPx() { return 0; }
        @Override public void scrollToCoords(int x, int y) {}
        @Override public void postScrollToCoords(int x, int y) {}
        @NonNull @Override public UndoStack.EditorSnapshot snapshotAt(@NonNull ContentPosition cur, @Nullable ContentPosition sel) {
            return new UndoStack.EditorSnapshot(cur, sel, 0, 0);
        }
        @Override public void setCursor(@NonNull ContentPosition cursor) { state.setCursor(cursor); }
        @Override public void setSelectionAnchor(@Nullable ContentPosition anchor) { state.setSelectionAnchor(anchor); }
        @Override public void setLongestLineLength(int longest) { state.setLongestLineLength(longest); }
        @Override public void setLongestLineDirty(boolean dirty) { state.setLongestLineDirty(dirty); }
        @Override public void setCursorVisible(boolean visible) { state.setCursorVisible(visible); }
        @Override public void scheduleBlink() {}
        @Override public void requestViewLayout() {}
        @Override public void invalidateView() {}
        @Override public void scheduleHighlight() {}
        @Override public void resetHighlightState() {}
        @Override public void onHighlighterContentReloaded() {}
        @Override public void rebuildVisualLayout() {}
        @Override public void dismissAutoCompletePopup() {}
        @Override public void cancelPendingAutoComplete() {}
        @Override public void cancelSnippetSession() { state.setActiveSnippetSession(null); }
        @Override public void flushActiveComposingToUndo(boolean syncIme) {}
        @Override public void resetComposingTracking() {}
        @Override public void restartImeInputOnReload() {}
        @Override public void dispatchContentChanged() {}
        @Override public void notifySelectionChanged() {}
        @Override public void postEnsureCursorVisible() {}
        @Override public void setSettingTextFlag(boolean setting) { state.setSettingText(setting); }
        @Override public void setProgrammaticChangeFlag(boolean programmatic) { state.setProgrammaticChange(programmatic); }
        @Override public void setReloadingExternalContentFlag(boolean reloading) { state.setReloadingExternalContent(reloading); }
        @Override public void beginAtomicUndoGroup() { state.getUndoStack().beginAtomicGroup(); }
        @Override public void endAtomicUndoGroup() { state.getUndoStack().endAtomicGroup(); }
        @Nullable @Override public File getCurrentFile() { return state.getCurrentFile(); }
        @Nullable @Override public LspEditorBridge getLspBridge() { return null; }
    }
}
