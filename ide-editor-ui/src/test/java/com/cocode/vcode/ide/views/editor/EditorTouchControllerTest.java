package com.cocode.vcode.ide.views.editor;

import android.content.Context;
import android.graphics.Paint;
import android.os.SystemClock;
import android.view.MotionEvent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.editor.text.ContentPosition;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link EditorTouchController} covering word selection boundaries, selection
 * handle hit-testing, and drag-handle updates.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class EditorTouchControllerTest {

    @Test
    public void testSelectWordAtRespectsIdentifiersAndDelimiterBoundaries() {
        EditorState state = new EditorState();
        state.getContent().loadText("const value_1 = foo();");
        TestHost host = new TestHost(state);
        VisualLayoutEngine layout = createLayout(state);
        Context context = RuntimeEnvironment.getApplication();
        EditorTouchController controller = new EditorTouchController(context, state, layout, host);

        assertTrue(controller.selectWordAt(new ContentPosition(0, 8)));
        assertEquals(new ContentPosition(0, 6), state.getSelectionAnchor());
        assertEquals(new ContentPosition(0, 13), state.getCursor());

        // Col 19 sits at the end of identifier "foo" (col 16..19); identifier wins over punctuation.
        assertTrue(controller.selectWordAt(new ContentPosition(0, 19)));
        assertEquals(new ContentPosition(0, 16), state.getSelectionAnchor());
        assertEquals(new ContentPosition(0, 19), state.getCursor());
        // Interior of punctuation run "();" selects the punctuation token itself.
        assertTrue(controller.selectWordAt(new ContentPosition(0, 20)));
        assertEquals(new ContentPosition(0, 19), state.getSelectionAnchor());
        assertEquals(new ContentPosition(0, 22), state.getCursor());
    }

    @Test
    public void testHitTestAndDragSelectionHandleUpdatesSelectionAnchor() {
        EditorState state = new EditorState();
        state.getContent().loadText("alpha beta gamma");
        state.setSelectionAnchor(new ContentPosition(0, 2));
        state.setCursor(new ContentPosition(0, 8));
        TestHost host = new TestHost(state);
        VisualLayoutEngine layout = createLayout(state);
        layout.updateFontMetrics(20, 10f, 10f);
        Context context = RuntimeEnvironment.getApplication();
        EditorTouchController controller = new EditorTouchController(context, state, layout, host);
        controller.updateHandleMetrics(2f);

        // With density=2f and lineHeightPx=20, handles sit strictly below line bottom (top=24..bottom=92).
        // Start handle (col 2 -> x=20): [-40, 36] x [24, 92]; text row (y=10) must NOT match.
        assertEquals(EditorTouchController.HANDLE_DRAG_NONE, controller.hitTestHandle(20f, 10f));
        assertEquals(EditorTouchController.HANDLE_DRAG_START, controller.hitTestHandle(10f, 40f));
        // End handle (col 8 -> x=80): [64, 140] x [24, 92]; text row (y=10) must NOT match.
        assertEquals(EditorTouchController.HANDLE_DRAG_NONE, controller.hitTestHandle(80f, 10f));
        assertEquals(EditorTouchController.HANDLE_DRAG_END, controller.hitTestHandle(96f, 40f));

        long t = SystemClock.uptimeMillis();
        int slop = controller.getTouchSlopPx();
        assertTrue(controller.onTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 10f, 40f, 0)));
        // Slop-gated: handle is pending on ACTION_DOWN and must not promote until moved past touch slop.
        assertEquals(EditorTouchController.HANDLE_DRAG_START, controller.getPendingDragHandle());
        assertEquals(EditorTouchController.HANDLE_DRAG_NONE, controller.getActiveDragHandle());
        assertFalse(host.dragStarted);

        // Move past slop to col 0 (x=0, ensuring dx >= slop by starting from x=10 and shifting left).
        float targetX = Math.min(0f, 10f - slop - 1f);
        assertTrue(controller.onTouchEvent(MotionEvent.obtain(t, t + 10, MotionEvent.ACTION_MOVE, targetX, 40f, 0)));
        assertEquals(EditorTouchController.HANDLE_DRAG_START, controller.getActiveDragHandle());
        assertTrue(host.dragStarted);
        // Fixed opposite endpoint (8) stays pinned in selectionAnchor while moving cursor travels to 0.
        assertEquals(new ContentPosition(0, 8), state.getSelectionAnchor());
        assertEquals(new ContentPosition(0, 0), state.getCursor());

        assertTrue(controller.onTouchEvent(MotionEvent.obtain(t, t + 20, MotionEvent.ACTION_UP, targetX, 40f, 0)));
        assertEquals(EditorTouchController.HANDLE_DRAG_NONE, controller.getActiveDragHandle());
        assertTrue(host.dragEnded);

        state.setSelectionAnchor(null);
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

    private static final class TestHost implements EditorTouchController.Host {
        private final EditorState state;
        boolean dragStarted;
        boolean dragEnded;

        TestHost(@NonNull EditorState state) {
            this.state = state;
        }

        @Override public int getViewWidth() { return 400; }
        @Override public int getViewHeight() { return 200; }
        @Override public int getPaddingLeftPx() { return 0; }
        @Override public int getPaddingTopPx() { return 0; }
        @Override public int getPaddingRightPx() { return 0; }
        @Override public int getPaddingBottomPx() { return 0; }
        @Override public int getScrollXPx() { return 0; }
        @Override public int getScrollYPx() { return 0; }
        @Override public void requestViewFocus() {}
        @Override public void requestDisallowParentIntercept(boolean disallow) {}
        @Override public void scrollByDelta(int dx, int dy) {}
        @Override public void scrollToCoords(int x, int y) {}
        @Override public void invalidateView() {}
        @Override public void postInvalidateOnAnimation() {}
        @Override public void flushActiveComposingToUndo() {}
        @Override public void setCursorAndClearSelection(@NonNull ContentPosition pos) {
            state.setCursor(pos);
            state.setSelectionAnchor(null);
        }
        @Override public void setSelectionRange(@NonNull ContentPosition anchor, @NonNull ContentPosition cursor) {
            state.setSelectionAnchor(anchor);
            state.setCursor(cursor);
        }
        @Override public void setSelectionAnchor(@Nullable ContentPosition anchor) {
            state.setSelectionAnchor(anchor);
        }
        @Override public void setCursor(@NonNull ContentPosition cursor) {
            state.setCursor(cursor);
        }
        @Override public void onTapConfirmed() {}
        @Override public void onSelectionHandleDragStarted() { dragStarted = true; }
        @Override public void onSelectionHandleDragEnded() { dragEnded = true; }
        @Override public void onLongPressWordSelected() {}
        @Override public void onEmptyLongPress(@NonNull ContentPosition pressed) {}
        @Override public void onDoubleTapWordSelected() {}
    }
}
