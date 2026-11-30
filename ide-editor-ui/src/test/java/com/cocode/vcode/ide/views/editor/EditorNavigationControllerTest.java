package com.cocode.vcode.ide.views.editor;

import android.graphics.Paint;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.editor.text.ContentPosition;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link EditorNavigationController} verifying word/line/document traversal,
 * smart-Home toggle behavior, and 1-based {@code goToPosition} clamping.
 */
public class EditorNavigationControllerTest {

    @Test
    public void testWordAndSmartHomeNavigation() {
        EditorState state = new EditorState();
        state.getContent().loadText("    const alphaBeta = 42;\nsecondLine");
        VisualLayoutEngine layout = createLayout(state);
        TestHost host = new TestHost(state);
        EditorNavigationController nav = new EditorNavigationController(state, layout, host);

        nav.goToPosition(1, 11);
        assertEquals(new ContentPosition(0, 10), state.getCursor());

        // Smart-Home jumps to first non-whitespace (col 4), then toggles to col 0.
        nav.moveCursorLineBoundary(true, false);
        assertEquals(new ContentPosition(0, 4), state.getCursor());
        nav.moveCursorLineBoundary(true, false);
        assertEquals(new ContentPosition(0, 0), state.getCursor());

        // Word-forward lands after "const" -> whitespace skipped -> ends after "const".
        nav.moveCursorWord(true, false);
        assertEquals(new ContentPosition(0, 9), state.getCursor());

        nav.moveCursorDocumentBoundary(false, true);
        assertTrue(state.hasSelection());
        assertEquals(new ContentPosition(1, 10), state.getCursor());

        nav.collapseSelection();
        assertNull(state.getSelectionAnchor());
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

    private static final class TestHost implements EditorNavigationController.Host {
        private final EditorState state;

        TestHost(@NonNull EditorState state) {
            this.state = state;
        }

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
}
