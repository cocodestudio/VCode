package com.cocode.vcode.ide.views.editor;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.core.editor.text.UndoStack;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.snippet.TextMateSnippetParser;
import com.cocode.vcode.ide.core.snippet.ast.ParsedSnippet;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link EditorSnippetCoordinator} verifying interactive snippet tabstop jumps,
 * mirror undo synchronization, and composing flush semantics.
 */
public class EditorSnippetCoordinatorTest {

    @Test
    public void testStartAdvanceAndCancelSnippetSession() {
        EditorState state = new EditorState();
        state.getContent().loadText("");
        TestHost host = new TestHost(state);
        EditorSnippetCoordinator coordinator = new EditorSnippetCoordinator(state, host);

        ParsedSnippet parsed = TextMateSnippetParser.parse("for (let ${1:i} = 0; $1 < ${2:n}; $1++) {\n\t$0\n}");
        assertNotNull(parsed);
        coordinator.startSnippetSession(parsed, 0);

        assertTrue(coordinator.hasActiveSnippetSession());
        assertEquals(0, state.getContent().getText().indexOf("for (let i = 0; i < n; i++)"));
        assertTrue(coordinator.hasActiveSnippetMirrors());

        coordinator.advanceSnippetTabstop();
        assertTrue(coordinator.hasActiveSnippetSession());

        coordinator.advanceSnippetTabstop();
        assertFalse(coordinator.hasActiveSnippetSession());
        assertNull(state.getActiveSnippetSession());
    }

    @Test
    public void testFlushComposingRecordsUndoAndRestartsImeWhenSyncRequested() {
        EditorState state = new EditorState();
        state.getContent().loadText("abc");
        TestHost host = new TestHost(state);
        EditorSnippetCoordinator coordinator = new EditorSnippetCoordinator(state, host);

        UndoStack.EditorSnapshot before = host.snapshotAt(new ContentPosition(0, 0), null);
        coordinator.beginComposingAt(0, 3, "xyz", before);
        state.setCursor(new ContentPosition(0, 3));

        assertTrue(coordinator.flushActiveComposingToUndo(true));
        assertEquals(-1, coordinator.getComposingStart());
        assertEquals(1, coordinator.getComposingRestartInputCount());
        assertTrue(state.getUndoStack().canUndo());
    }

    private static final class TestHost implements EditorSnippetCoordinator.Host {
        private final EditorState state;

        TestHost(@NonNull EditorState state) {
            this.state = state;
        }

        @NonNull @Override public UndoStack.EditorSnapshot snapshotAt(@NonNull ContentPosition cur, @Nullable ContentPosition sel) {
            return new UndoStack.EditorSnapshot(cur, sel, 0, 0);
        }
        @Override public void syncLegacyComposingFields(int start, int end, int restartCount) {}
        @Override public void setCursor(@NonNull ContentPosition cursor) { state.setCursor(cursor); }
        @Override public void setSelectionAnchor(@Nullable ContentPosition anchor) { state.setSelectionAnchor(anchor); }
        @Override public void setSelection(int offset) {
            state.setCursor(state.getContent().positionAt(offset));
            state.setSelectionAnchor(null);
        }
        @Override public void setSelection(int start, int end) {
            Content content = state.getContent();
            if (start == end) {
                state.setSelectionAnchor(null);
                state.setCursor(content.positionAt(start));
            } else {
                state.setSelectionAnchor(content.positionAt(start));
                state.setCursor(content.positionAt(end));
            }
        }
        @Override public boolean hasSelection() { return state.hasSelection(); }
        @Override public int getSelectionStart() { return state.getSelectionStart(); }
        @Override public int getSelectionEnd() { return state.getSelectionEnd(); }
        @NonNull @Override public String getSelectedText() {
            return state.hasSelection() ? state.getContent().getSubstring(getSelectionStart(), getSelectionEnd()) : "";
        }
        @Override public void showChoiceCompletions(@NonNull List<CompletionItem> choices, int startOffset) {}
        @Override public void dismissAutoCompletePopup() {}
        @Override public void cancelAutoComplete() {}
        @Override public void postEnsureCursorVisible() {}
        @Override public void notifySelectionChanged() {}
        @Override public void scheduleBlink() {}
        @Override public void setCursorVisible(boolean visible) { state.setCursorVisible(visible); }
        @Override public void setApplyingHighlight(boolean applying) { state.setApplyingHighlight(applying); }
        @Override public void scheduleHighlight() {}
        @Override public void invalidateView() {}
        @Override public void requestViewFocus() {}
        @Override public void restartImeInput() {}
        @NonNull @Override public String getSnippetChoiceLabel() { return "Choice"; }
        @Override public boolean isUndoRedoActive() { return state.isUndoRedoActive(); }
    }
}
