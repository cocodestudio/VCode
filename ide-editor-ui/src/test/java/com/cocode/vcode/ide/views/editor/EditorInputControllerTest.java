package com.cocode.vcode.ide.views.editor;

import android.content.Context;
import android.view.KeyEvent;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.core.editor.text.EditOrigin;
import com.cocode.vcode.ide.core.editor.text.UndoStack;
import com.cocode.vcode.ide.core.keybinding.KeyCommand;
import com.cocode.vcode.ide.core.keybinding.ModalKeyTarget;
import com.cocode.vcode.ide.core.lsp.LspEditorBridge;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.snippet.SnippetSession;
import com.cocode.vcode.ide.core.snippet.ast.ParsedSnippet;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.io.File;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link EditorInputController} and {@link CodeInputConnection} covering
 * IME batching, completion prefix extraction/insertion, bracket matching, and pair deletion.
 */
@RunWith(RobolectricTestRunner.class)
public class EditorInputControllerTest {

    @Test
    public void testCompletionInsertionAndOriginTag() {
        EditorState state = new EditorState();
        state.setFileType(FileType.JAVASCRIPT);
        state.getContent().loadText("con");
        state.setCursor(new ContentPosition(0, 3));

        TestHost host = new TestHost(state);
        EditorInputController controller = new EditorInputController(state, host);

        final EditOrigin[] observedOrigin = new EditOrigin[1];
        CompletionItem item = new CompletionItem("console", "console", "", CompletionItem.Type.BUILTIN);
        controller.insertCompletion(item);
        observedOrigin[0] = state.getContent().getLastTransaction() != null
                ? state.getContent().getLastTransaction().origin() : null;

        assertEquals("console", state.getContent().getText());
        assertEquals(EditOrigin.COMPLETION, observedOrigin[0]);
        assertEquals(new ContentPosition(0, 7), state.getCursor());
        assertFalse(controller.isInsertingCompletion());
    }

    @Test
    public void testImeBatchingAndBackspaceMatchingPairDeletion() {
        EditorState state = new EditorState();
        state.setFileType(FileType.JAVASCRIPT);
        state.getContent().loadText("()");
        state.setCursor(new ContentPosition(0, 1));

        TestHost host = new TestHost(state);
        EditorInputController controller = new EditorInputController(state, host);
        CodeInputConnection ic = new CodeInputConnection(new View(RuntimeEnvironment.getApplication()), controller);

        assertTrue(ic.beginBatchEdit());
        assertEquals(1, controller.getImeBatchDepth());
        assertTrue(controller.deferInvalidateIfInBatch());
        assertTrue(controller.deferContentChangedIfInBatch());
        assertTrue(ic.endBatchEdit());
        assertEquals(0, controller.getImeBatchDepth());
        assertEquals(1, host.superInvalidates);
        assertEquals(1, host.contentChangedDispatches);

        controller.performBackspace();
        assertEquals("", state.getContent().getText());
        assertEquals(ContentPosition.ZERO, state.getCursor());
    }

    @Test
    public void testModalKeyRoutingAndBracketMatch() {
        EditorState state = new EditorState();
        state.setFileType(FileType.JAVASCRIPT);
        state.getContent().loadText("fn(a)");
        state.setCursor(new ContentPosition(0, 2));

        TestHost host = new TestHost(state);
        EditorInputController controller = new EditorInputController(state, host);

        host.autoCompleteShowing = true;
        assertTrue(controller.onKeyDown(KeyEvent.KEYCODE_DPAD_DOWN, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)));
        assertEquals(1, host.movedCompletionSelection);

        assertTrue(controller.onKeyDown(KeyEvent.KEYCODE_ESCAPE, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE)));
        assertFalse(host.autoCompleteShowing);

        controller.updateBracketMatch(state.getContent(), 2);
        assertEquals(new ContentPosition(0, 2), state.getDecorations().bracketMatchOpen);
        assertEquals(new ContentPosition(0, 4), state.getDecorations().bracketMatchClose);
    }

    @Test
    public void testSoftKeyboardEnterRespectsAcceptCompletionOnEnterSetting() {
        EditorState state = new EditorState();
        state.setFileType(FileType.JAVASCRIPT);
        TestHost host = new TestHost(state);
        EditorInputController controller = new EditorInputController(state, host);
        CodeInputConnection ic = new CodeInputConnection(new View(RuntimeEnvironment.getApplication()), controller);
        CompletionItem item = new CompletionItem("console", "console", "", CompletionItem.Type.BUILTIN);
        host.selectedItem = item;

        // Default is false: sendKeyEvent(ENTER) inserts a newline instead of accepting completion.
        assertFalse(state.getConfig().acceptCompletionOnEnter);
        state.getContent().loadText("con");
        state.setCursor(new ContentPosition(0, 3));
        host.autoCompleteShowing = true;
        assertTrue(ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)));
        assertEquals("con\n", state.getContent().getText());
        assertFalse(host.autoCompleteShowing);

        // Default is false: commitText("\n") also inserts a newline instead of accepting completion.
        state.getContent().loadText("con");
        state.setCursor(new ContentPosition(0, 3));
        host.autoCompleteShowing = true;
        assertTrue(ic.commitText("\n", 1));
        assertEquals("con\n", state.getContent().getText());
        assertFalse(host.autoCompleteShowing);

        // When enabled: sendKeyEvent(ENTER) inserts the selected completion.
        state.getConfig().acceptCompletionOnEnter = true;
        state.getContent().loadText("con");
        state.setCursor(new ContentPosition(0, 3));
        host.autoCompleteShowing = true;
        assertTrue(ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)));
        assertEquals("console", state.getContent().getText());
        assertFalse(host.autoCompleteShowing);

        // When enabled: commitText("\n") also inserts the selected completion.
        state.getContent().loadText("con");
        state.setCursor(new ContentPosition(0, 3));
        host.autoCompleteShowing = true;
        assertTrue(ic.commitText("\n", 1));
        assertEquals("console", state.getContent().getText());
        assertFalse(host.autoCompleteShowing);

        // Hardware/external key dispatch path still accepts completion even when soft-keyboard setting is off.
        state.getConfig().acceptCompletionOnEnter = false;
        state.getContent().loadText("con");
        state.setCursor(new ContentPosition(0, 3));
        host.autoCompleteShowing = true;
        assertTrue(controller.onKeyDown(KeyEvent.KEYCODE_ENTER, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)));
        assertEquals("console", state.getContent().getText());
        assertFalse(host.autoCompleteShowing);
    }

    private static final class TestHost implements EditorInputController.Host {
        private final EditorState state;
        boolean autoCompleteShowing = false;
        @Nullable CompletionItem selectedItem = null;
        int movedCompletionSelection = 0;
        int superInvalidates = 0;
        int contentChangedDispatches = 0;

        TestHost(@NonNull EditorState state) {
            this.state = state;
        }

        @Nullable @Override public Context getViewContext() { return null; }
        @NonNull @Override public ModalKeyTarget getModalKeyTarget() {
            return new ModalKeyTarget() {
                @Override public boolean isAutoCompletePopupShowing() { return autoCompleteShowing; }
                @Override public boolean isSnippetSessionActive() { return false; }
                @Override public boolean isAnyFloatingPopupShowing() { return false; }
            };
        }
        @Override public boolean isViewFocused() { return true; }
        @Override public void requestViewFocus() {}
        @Override public void postToUi(@NonNull Runnable action) { action.run(); }
        @Override public void postDelayedToUi(@NonNull Runnable action, long delayMs) {}
        @Override public void removeUiCallbacks(@NonNull Runnable action) {}
        @Override public void invalidateView() {}
        @Override public void superInvalidateView() { superInvalidates++; }
        @Override public boolean superOnKeyDown(int keyCode, @NonNull KeyEvent event) { return false; }
        @Override public boolean superOnKeyPreIme(int keyCode, @NonNull KeyEvent event) { return false; }
        @Override public void setCursor(@NonNull ContentPosition cursor) { state.setCursor(cursor); }
        @Override public void setSelectionAnchor(@Nullable ContentPosition anchor) { state.setSelectionAnchor(anchor); }
        @Override public void setCursorVisible(boolean visible) {}
        @Override public void scheduleBlink() {}
        @Override public void postEnsureCursorVisible() {}
        @Override public void setSelectionFlat(int flatOffset) {}
        @Override public void setSelectionRange(int start, int end) {}
        @Override public void collapseSelection() { state.setSelectionAnchor(null); }
        @Override public void notifySelectionChanged() {}
        @NonNull @Override public UndoStack.EditorSnapshot snapshotAt(@NonNull ContentPosition cur, @Nullable ContentPosition sel) {
            return new UndoStack.EditorSnapshot(cur, sel, 0, 0);
        }
        @Override public void scheduleHighlight() {}
        @Override public void setApplyingHighlight(boolean applying) {}
        @Override public void dispatchContentChanged() { contentChangedDispatches++; }
        @Override public boolean executeEditorCommand(@NonNull KeyCommand command) { return false; }
        @Override public void undo() {}
        @Override public void redo() {}
        @Override public void indent() {}
        @Override public void outdent() {}
        @Override public void moveCursorHorizontal(boolean right, boolean select) {}
        @Override public void moveCursorVertical(boolean up, boolean select) {}
        @Override public void moveCursorWord(boolean forward, boolean select) {}
        @Override public void moveCursorLineBoundary(boolean toStart, boolean select) {}
        @Override public void moveCursorDocumentBoundary(boolean toStart, boolean select) {}
        @Override public void moveCursorPage(boolean up, boolean select) {}
        @NonNull @Override public ContentPosition findWordBoundary(@NonNull ContentPosition from, boolean forward) { return from; }
        @Override public boolean isSnippetSessionActive() { return false; }
        @Override public boolean hasActiveSnippetMirrors() { return false; }
        @Override public void advanceSnippetTabstop() {}
        @Override public void retreatSnippetTabstop() {}
        @Override public void cancelSnippetSession() {}
        @Override public void startSnippetSession(@NonNull ParsedSnippet snippet, int insertionOffset) {}
        @Override public void applySnippetChoiceCompletion(@NonNull SnippetSession.TabstopGroup group, @NonNull String choiceText) {}
        @Override public void flushActiveComposingToUndo(boolean syncIme) {}
        @Override public void resetComposingTracking() {}
        @Override public int getComposingStart() { return -1; }
        @Override public int getComposingEnd() { return -1; }
        @Override public void beginComposingAt(int start, int end, @NonNull String snap, @NonNull UndoStack.EditorSnapshot edSnap) {}
        @Nullable @Override public SnippetSession.TabstopGroup getComposingMirrorGroup() { return null; }
        @Override public int getInitialComposingStart() { return -1; }
        @Nullable @Override public UndoStack.EditorSnapshot getInitialComposingEditorSnapshot() { return null; }
        @NonNull @Override public String getInitialComposingSnapshot() { return ""; }
        @Override public void recordCompletedCompositionUndo(int primaryStart, @NonNull String deleted, @NonNull String inserted,
                                                               @NonNull UndoStack.EditorSnapshot before,
                                                               @NonNull UndoStack.EditorSnapshot after) {}
        @Override public void updateComposingMirrorsAndBounds(int newEndFlat) {}
        @Override public boolean isAutoCompletePopupShowing() { return autoCompleteShowing; }
        @Override public boolean isAnyFloatingPopupShowing() { return false; }
        @Override public void dismissAllFloatingPopups() {}
        @Override public void dismissAutoCompletePopup() { autoCompleteShowing = false; }
        @Override public void cancelAutoComplete() { autoCompleteShowing = false; }
        @Override public void dismissHoverDoc() {}
        @Override public void moveAutoCompleteSelection(int delta) { movedCompletionSelection += delta; }
        @Nullable @Override public CompletionItem getSelectedCompletionItem() { return selectedItem; }
        @Override public boolean refilterAutoCompletePopup() { return false; }
        @Override public boolean shouldScheduleBackgroundCompletionRefresh() { return false; }
        @Nullable @Override public LspEditorBridge getLspBridge() { return null; }
        @Nullable @Override public File getCurrentFile() { return null; }
        @Override public void applyTextEdits(@NonNull List<TextEdit> edits) {}
        @Override public boolean isUndoOrApplyingOrSettingText() { return false; }
        @Override public boolean isProgrammaticChange() { return false; }
    }
}
