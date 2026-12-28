package com.cocode.vcode.ide.views.editor;

import android.content.Context;
import android.graphics.Paint;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.core.editor.text.UndoStack;
import com.cocode.vcode.ide.core.keybinding.KeyCommand;
import com.cocode.vcode.ide.core.keybinding.KeybindingManager;
import com.cocode.vcode.ide.core.keybinding.ModalKeyTarget;
import com.cocode.vcode.ide.core.lsp.LspEditorBridge;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;
import com.cocode.vcode.ide.core.platform.IdeStringProvider;
import com.cocode.vcode.ide.core.platform.StoragePaths;
import com.cocode.vcode.ide.core.snippet.SnippetSession;
import com.cocode.vcode.ide.core.snippet.ast.ParsedSnippet;
import com.cocode.vcode.ide.views.CodeEditText;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.io.File;
import java.nio.file.Files;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class CursorLifecycleImeKeyboardTest {

    @After
    public void tearDown() {
        KeybindingManager.resetInstanceForTest();
    }

    @Test
    public void commitAndComposingText_followAndroidNewCursorPositionSpec() {
        EditorState state = new EditorState();
        state.getContent().loadText("xy");
        state.setCursor(new ContentPosition(0, 1));
        TestInputHost host = new TestInputHost(state);
        EditorInputController controller = new EditorInputController(state, host);
        CodeInputConnection ic = new CodeInputConnection(new View(RuntimeEnvironment.getApplication()), controller);

        // newCursorPosition = 0 places caret right before inserted text.
        assertTrue(ic.commitText("ab", 0));
        assertEquals("xaby", state.getContent().getText());
        assertEquals(new ContentPosition(0, 1), state.getCursor());
        assertTrue(host.selectionNotifications > 0);

        // newCursorPosition = 2 places caret 1 char after inserted text.
        state.setCursor(new ContentPosition(0, 1));
        assertTrue(ic.commitText("Z", 2));
        assertEquals("xZaby", state.getContent().getText());
        assertEquals(new ContentPosition(0, 3), state.getCursor());

        // setComposingText with newCursorPosition = -1 moves caret 1 char before composing start.
        state.setCursor(new ContentPosition(0, 2));
        assertTrue(ic.setComposingText("cd", -1));
        assertEquals("xZcdaby", state.getContent().getText());
        assertEquals(new ContentPosition(0, 1), state.getCursor());
    }

    @Test
    public void deleteSurroundingTextInCodePoints_deletesEmojiAtomically() {
        EditorState state = new EditorState();
        state.getContent().loadText("a\uD83D\uDE00b");
        state.setCursor(new ContentPosition(0, 3)); // right after 😀
        TestInputHost host = new TestInputHost(state);
        EditorInputController controller = new EditorInputController(state, host);
        CodeInputConnection ic = new CodeInputConnection(new View(RuntimeEnvironment.getApplication()), controller);

        assertTrue(ic.deleteSurroundingTextInCodePoints(1, 0));
        assertEquals("ab", state.getContent().getText());
        assertEquals(new ContentPosition(0, 1), state.getCursor());
        assertTrue(host.selectionNotifications > 0);
    }

    @Test
    public void requestCursorUpdates_tracksMonitorAndEmitsImmediately() {
        EditorState state = new EditorState();
        TestInputHost host = new TestInputHost(state);
        EditorInputController controller = new EditorInputController(state, host);
        CodeInputConnection ic = new CodeInputConnection(new View(RuntimeEnvironment.getApplication()), controller);

        assertTrue(ic.requestCursorUpdates(InputConnection.CURSOR_UPDATE_IMMEDIATE | InputConnection.CURSOR_UPDATE_MONITOR));
        assertTrue(host.cursorUpdatesMonitor);
        assertEquals(1, host.cursorAnchorEmits);

        assertTrue(ic.requestCursorUpdates(0));
        assertFalse(host.cursorUpdatesMonitor);
    }

    @Test
    public void readOnlyMode_disablesInputConnectionAndMutationsWhileKeepingFocus() {
        Context ctx = RuntimeEnvironment.getApplication();
        CodeEditText editor = new CodeEditText(ctx);
        editor.setReadOnly(true);
        assertTrue(editor.isReadOnly());
        assertTrue(editor.isFocusable());
        assertTrue(editor.isFocusableInTouchMode());
        assertFalse(editor.onCheckIsTextEditor());
        assertNull(editor.onCreateInputConnection(new EditorInfo()));

        EditorState state = new EditorState();
        state.getConfig().readOnly = true;
        state.getContent().loadText("hello");
        state.setCursor(new ContentPosition(0, 5));
        TestInputHost host = new TestInputHost(state);
        EditorInputController controller = new EditorInputController(state, host);
        CodeInputConnection ic = new CodeInputConnection(new View(ctx), controller);

        assertFalse(ic.commitText("x", 1));
        assertFalse(ic.deleteSurroundingText(1, 0));
        assertEquals("hello", state.getContent().getText());

        // Arrow navigation still succeeds in read-only mode.
        assertTrue(controller.onKeyDown(KeyEvent.KEYCODE_DPAD_LEFT, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT)));
        assertEquals(1, host.horizontalMoves);
    }

    @Test
    public void verticalNavigation_preservesStickyPreferredVisualXAndHorizontalClearsIt() {
        EditorState state = new EditorState();
        state.getContent().loadText("0123456789\n\nabcdefghij");
        VisualLayoutEngine layout = createLayout(state);
        TestNavHost navHost = new TestNavHost(state);
        EditorNavigationController nav = new EditorNavigationController(state, layout, navHost);

        nav.setCursorPosition(0, 7, false);
        nav.moveCursorVertical(false, false); // empty line
        assertEquals(new ContentPosition(1, 0), state.getCursor());
        nav.moveCursorVertical(false, false); // restores column 7 on long line
        assertEquals(new ContentPosition(2, 7), state.getCursor());

        // Horizontal movement clears preferredVisualX.
        nav.moveCursorHorizontal(false, false);
        assertEquals(-1f, state.getPreferredVisualX(), 0.001f);
    }

    @Test
    public void altGrDeadKeyAndKeybindingRespect_workInInputController() throws Exception {
        File tempDir = Files.createTempDirectory("vcode-p2a-kb").toFile();
        KeybindingManager km = new KeybindingManager(StoragePaths.forRootDir(tempDir), IdeStringProvider.fallback());
        KeybindingManager.installInstance(km);
        km.resetToDefaults();
        // Unbind REDO explicitly — Ctrl+Shift+Z must NOT trigger REDO.
        assertTrue(km.parseJsonAndApply("[{\"command\":\"editor.action.redo\",\"key\":\"\"}]"));

        EditorState state = new EditorState();
        TestInputHost host = new TestInputHost(state);
        EditorInputController controller = new EditorInputController(state, host);

        KeyEvent ctrlShiftZ = new KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_Z, 0,
                KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON | KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON);
        controller.onKeyDown(KeyEvent.KEYCODE_Z, ctrlShiftZ);
        assertEquals(0, host.redoCalls);

        // AltGr Ctrl+Alt+7 -> '{' inserts '{' directly without shortcut hijack.
        KeyEvent altGrBrace = new KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_7, 0,
                KeyEvent.META_CTRL_ON | KeyEvent.META_ALT_ON | KeyEvent.META_ALT_RIGHT_ON) {
            @Override public int getUnicodeChar() { return '{'; }
        };
        assertTrue(controller.onKeyDown(KeyEvent.KEYCODE_7, altGrBrace));
        assertEquals("{", host.lastTypedText);

        // Dead key '^' followed by 'e' produces 'ê'.
        KeyEvent deadCaret = new KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_6, 0, 0) {
            @Override public int getUnicodeChar() { return KeyCharacterMap.COMBINING_ACCENT | '^'; }
        };
        KeyEvent letterE = new KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_E, 0, 0) {
            @Override public int getUnicodeChar() { return 'e'; }
        };
        assertTrue(controller.onKeyDown(KeyEvent.KEYCODE_6, deadCaret));
        assertTrue(controller.onKeyDown(KeyEvent.KEYCODE_E, letterE));
        assertEquals("\u00EA", host.lastTypedText);
    }

    @Test
    public void surrogateSafeHorizontalAndKeyboardDelete_neverSplitEmoji() {
        EditorState state = new EditorState();
        state.getContent().loadText("a\uD83D\uDE00b");
        VisualLayoutEngine layout = createLayout(state);
        EditorNavigationController nav = new EditorNavigationController(state, layout, new TestNavHost(state));

        nav.setCursorPosition(0, 1, false);
        nav.moveCursorHorizontal(true, false);
        assertEquals(new ContentPosition(0, 3), state.getCursor());
        nav.moveCursorHorizontal(false, false);
        assertEquals(new ContentPosition(0, 1), state.getCursor());

        TestInputHost host = new TestInputHost(state);
        EditorInputController controller = new EditorInputController(state, host);
        state.setCursor(new ContentPosition(0, 3));
        controller.performBackspace();
        assertEquals("ab", state.getContent().getText());
        assertEquals(new ContentPosition(0, 1), state.getCursor());

        state.getContent().loadText("a\uD83D\uDE00b");
        state.setCursor(new ContentPosition(0, 1));
        controller.performForwardDelete();
        assertEquals("ab", state.getContent().getText());
        assertEquals(new ContentPosition(0, 1), state.getCursor());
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

    private static final class TestNavHost implements EditorNavigationController.Host {
        private final EditorState state;
        TestNavHost(@NonNull EditorState state) { this.state = state; }
        @Override public int getViewWidth() { return 400; }
        @Override public int getViewHeight() { return 200; }
        @Override public int getPaddingLeftPx() { return 0; }
        @Override public int getPaddingTopPx() { return 0; }
        @Override public int getPaddingRightPx() { return 0; }
        @Override public int getPaddingBottomPx() { return 0; }
        @Override public void flushActiveComposingToUndo() {}
        @Override public void setCursor(@NonNull ContentPosition cursor) { state.setCursor(cursor); }
        @Override public void setSelectionAnchor(@Nullable ContentPosition anchor) { state.setSelectionAnchor(anchor); }
        @Override public void setCursorVisible(boolean visible) { state.setCursorVisible(visible); }
        @Override public void scheduleBlink() {}
        @Override public void ensureCursorVisible() {}
        @Override public void postEnsureCursorVisible() {}
        @Override public void scrollToCoords(int x, int y) {}
        @Override public void invalidateView() {}
        @Override public void notifySelectionChanged() {}
    }

    private static final class TestInputHost implements EditorInputController.Host {
        private final EditorState state;
        int composingStart = -1;
        int composingEnd = -1;
        int selectionNotifications = 0;
        int horizontalMoves = 0;
        int redoCalls = 0;
        int cursorAnchorEmits = 0;
        boolean cursorUpdatesMonitor = false;
        @Nullable String lastTypedText = null;

        TestInputHost(@NonNull EditorState state) { this.state = state; }
        @Nullable @Override public Context getViewContext() { return null; }
        @NonNull @Override public ModalKeyTarget getModalKeyTarget() {
            return new ModalKeyTarget() {
                @Override public boolean isAutoCompletePopupShowing() { return false; }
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
        @Override public void superInvalidateView() {}
        @Override public boolean superOnKeyDown(int keyCode, @NonNull KeyEvent event) { return false; }
        @Override public boolean superOnKeyPreIme(int keyCode, @NonNull KeyEvent event) { return false; }
        @Override public void setCursor(@NonNull ContentPosition cursor) { state.setCursor(cursor); }
        @Override public void setSelectionAnchor(@Nullable ContentPosition anchor) { state.setSelectionAnchor(anchor); }
        @Override public void setCursorVisible(boolean visible) { state.setCursorVisible(visible); }
        @Override public void scheduleBlink() {}
        @Override public void postEnsureCursorVisible() {}
        @Override public void setSelectionFlat(int flatOffset) {}
        @Override public void setSelectionRange(int start, int end) {}
        @Override public void collapseSelection() { state.setSelectionAnchor(null); }
        @Override public void notifySelectionChanged() { selectionNotifications++; }
        @NonNull @Override public UndoStack.EditorSnapshot snapshotAt(@NonNull ContentPosition cur, @Nullable ContentPosition sel) {
            return new UndoStack.EditorSnapshot(cur, sel, 0, 0);
        }
        @Override public void scheduleHighlight() {}
        @Override public void setApplyingHighlight(boolean applying) {}
        @Override public void dispatchContentChanged() {}
        @Override public boolean executeEditorCommand(@NonNull KeyCommand command) {
            if (command == KeyCommand.REDO) {
                redoCalls++;
                return true;
            }
            return false;
        }
        @Override public void undo() {}
        @Override public void redo() { redoCalls++; }
        @Override public void indent() {}
        @Override public void outdent() {}
        @Override public void moveCursorHorizontal(boolean right, boolean select) { horizontalMoves++; }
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
        @Override public void flushActiveComposingToUndo(boolean syncIme) { composingStart = -1; composingEnd = -1; }
        @Override public void resetComposingTracking() { composingStart = -1; composingEnd = -1; }
        @Override public int getComposingStart() { return composingStart; }
        @Override public int getComposingEnd() { return composingEnd; }
        @Override public void beginComposingAt(int start, int end, @NonNull String snap, @NonNull UndoStack.EditorSnapshot edSnap) {
            composingStart = start;
            composingEnd = end;
        }
        @Nullable @Override public SnippetSession.TabstopGroup getComposingMirrorGroup() { return null; }
        @Override public int getInitialComposingStart() { return composingStart; }
        @Nullable @Override public UndoStack.EditorSnapshot getInitialComposingEditorSnapshot() { return null; }
        @NonNull @Override public String getInitialComposingSnapshot() { return ""; }
        @Override public void recordCompletedCompositionUndo(int primaryStart, @NonNull String deleted, @NonNull String inserted,
                                                               @NonNull UndoStack.EditorSnapshot before,
                                                               @NonNull UndoStack.EditorSnapshot after) {}
        @Override public void updateComposingMirrorsAndBounds(int newEndFlat) { composingEnd = newEndFlat; }
        @Override public boolean isAutoCompletePopupShowing() { return false; }
        @Override public boolean isAnyFloatingPopupShowing() { return false; }
        @Override public void dismissAllFloatingPopups() {}
        @Override public void dismissAutoCompletePopup() {}
        @Override public void cancelAutoComplete() {}
        @Override public void dismissHoverDoc() {}
        @Override public void moveAutoCompleteSelection(int delta) {}
        @Nullable @Override public CompletionItem getSelectedCompletionItem() { return null; }
        @Override public boolean refilterAutoCompletePopup() { return false; }
        @Override public boolean shouldScheduleBackgroundCompletionRefresh() { return false; }
        @Nullable @Override public LspEditorBridge getLspBridge() { return null; }
        @Nullable @Override public File getCurrentFile() { return null; }
        @Override public void applyTextEdits(@NonNull List<TextEdit> edits) {}
        @Override public boolean isUndoOrApplyingOrSettingText() { return false; }
        @Override public boolean isProgrammaticChange() { return false; }
        @Override public boolean isReadOnly() { return state.getConfig().readOnly; }
        @Override public void insertTypedText(@NonNull String text) { lastTypedText = text; }
        @Override public void emitCursorAnchorInfo() { cursorAnchorEmits++; }
        @Override public void setCursorUpdatesMonitorEnabled(boolean enabled) { cursorUpdatesMonitor = enabled; }
    }
}
