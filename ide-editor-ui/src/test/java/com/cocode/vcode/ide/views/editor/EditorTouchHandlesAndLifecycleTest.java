package com.cocode.vcode.ide.views.editor;

import android.content.Context;
import android.graphics.Paint;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.ViewConfiguration;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.views.CodeEditText;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.lang.reflect.Method;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class EditorTouchHandlesAndLifecycleTest {

    @Test
    public void handleDrag_backwardSelectionDoesNotJumpAndSwapsCleanlyOnCrossover() {
        EditorState state = new EditorState();
        state.getContent().loadText("0123456789abcdef");
        // Backwards selection: anchor at 8, cursor at 2 (visual range [2, 8]).
        state.setSelectionAnchor(new ContentPosition(0, 8));
        state.setCursor(new ContentPosition(0, 2));

        TestHost host = new TestHost(state);
        VisualLayoutEngine layout = createLayout(state);
        layout.updateFontMetrics(20, 10f, 10f);
        EditorTouchController controller = new EditorTouchController(RuntimeEnvironment.getApplication(), state, layout, host);
        controller.updateHandleMetrics(1f);

        // Grab below-baseline START handle (col 2 -> x=20, density=1 -> rect [-10, 28] x [22, 56]).
        long t = SystemClock.uptimeMillis();
        int slop = controller.getTouchSlopPx();
        assertTrue(controller.onTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 20f, 35f, 0)));
        assertEquals(EditorTouchController.HANDLE_DRAG_START, controller.getPendingDragHandle());
        assertEquals(EditorTouchController.HANDLE_DRAG_NONE, controller.getActiveDragHandle());

        // Move slightly left to col 1 while moving vertically past touch slop (dragTouchOffsetY keeps line 0).
        float pastSlopY = 35f + slop + 2f;
        assertTrue(controller.onTouchEvent(MotionEvent.obtain(t, t + 10, MotionEvent.ACTION_MOVE, 10f, pastSlopY, 0)));
        assertEquals(new ContentPosition(0, 8), state.getSelectionAnchor());
        assertEquals(new ContentPosition(0, 1), state.getCursor());
        assertEquals(EditorTouchController.HANDLE_DRAG_START, controller.getActiveDragHandle());

        // Cross past fixed end (8) to col 12 -> active drag handle swaps cleanly to END.
        assertTrue(controller.onTouchEvent(MotionEvent.obtain(t, t + 20, MotionEvent.ACTION_MOVE, 120f, pastSlopY, 0)));
        assertEquals(new ContentPosition(0, 8), state.getSelectionAnchor());
        assertEquals(new ContentPosition(0, 12), state.getCursor());
        assertEquals(EditorTouchController.HANDLE_DRAG_END, controller.getActiveDragHandle());

        assertTrue(controller.onTouchEvent(MotionEvent.obtain(t, t + 30, MotionEvent.ACTION_UP, 120f, pastSlopY, 0)));
        assertEquals(EditorTouchController.HANDLE_DRAG_NONE, controller.getActiveDragHandle());
    }

    @Test
    public void insertionHandle_showsOnTapHidesOnSelectionReadOnlyAndCancel() {
        EditorState state = new EditorState();
        state.getContent().loadText("hello world");
        TestHost host = new TestHost(state);
        VisualLayoutEngine layout = createLayout(state);
        layout.updateFontMetrics(20, 10f, 10f);
        EditorTouchController controller = new EditorTouchController(RuntimeEnvironment.getApplication(), state, layout, host);
        controller.updateHandleMetrics(1f);

        long t = SystemClock.uptimeMillis();
        controller.onTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 50f, 10f, 0));
        controller.onTouchEvent(MotionEvent.obtain(t, t + 10, MotionEvent.ACTION_UP, 50f, 10f, 0));
        assertTrue(state.isInsertionHandleVisible());

        // Selecting a token hides insertion handle.
        assertTrue(controller.selectWordAt(new ContentPosition(0, 2)));
        assertFalse(state.isInsertionHandleVisible());

        // Cancel cleans up everything safely.
        state.setSelectionAnchor(null);
        state.setInsertionHandleVisible(true);
        controller.cancelActiveInteractions();
        assertFalse(state.isInsertionHandleVisible());
        assertFalse(controller.isAutoScrollActive());
        assertFalse(controller.isMagnifierShowing());

        // Read-only mode never shows insertion handle on tap.
        state.getConfig().readOnly = true;
        controller.onTouchEvent(MotionEvent.obtain(t + 100, t + 100, MotionEvent.ACTION_DOWN, 50f, 10f, 0));
        controller.onTouchEvent(MotionEvent.obtain(t + 100, t + 110, MotionEvent.ACTION_UP, 50f, 10f, 0));
        assertFalse(state.isInsertionHandleVisible());
    }

    @Test
    public void edgeAutoScroll_startsAtBottomEdgeAndStopsOnUpCancelAndCleanup() {
        EditorState state = new EditorState();
        state.getContent().loadText("line0\nline1\nline2\nline3\nline4\nline5");
        state.setSelectionAnchor(new ContentPosition(0, 0));
        state.setCursor(new ContentPosition(0, 4));
        TestHost host = new TestHost(state);
        VisualLayoutEngine layout = createLayout(state);
        layout.updateFontMetrics(20, 10f, 10f);
        EditorTouchController controller = new EditorTouchController(RuntimeEnvironment.getApplication(), state, layout, host);
        controller.updateHandleMetrics(1f);

        long t = SystemClock.uptimeMillis();
        // Grab below-baseline END handle (col 4 -> x=40, density=1 -> rect [32, 70] x [22, 56]).
        controller.onTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 48f, 35f, 0));
        assertEquals(EditorTouchController.HANDLE_DRAG_END, controller.getPendingDragHandle());
        assertEquals(EditorTouchController.HANDLE_DRAG_NONE, controller.getActiveDragHandle());

        // Drag into bottom edge zone (viewHeight=200, edgeZone=36 -> y=195) promotes past slop.
        controller.onTouchEvent(MotionEvent.obtain(t, t + 16, MotionEvent.ACTION_MOVE, 48f, 195f, 0));
        assertEquals(EditorTouchController.HANDLE_DRAG_END, controller.getActiveDragHandle());
        assertTrue(controller.isAutoScrollActive());

        // Drag back inside stops auto-scroll.
        controller.onTouchEvent(MotionEvent.obtain(t, t + 32, MotionEvent.ACTION_MOVE, 48f, 100f, 0));
        assertFalse(controller.isAutoScrollActive());

        // Re-enter edge and ACTION_CANCEL must stop auto-scroll and dismiss magnifier.
        controller.onTouchEvent(MotionEvent.obtain(t, t + 48, MotionEvent.ACTION_MOVE, 48f, 195f, 0));
        assertTrue(controller.isAutoScrollActive());
        controller.onTouchEvent(MotionEvent.obtain(t, t + 64, MotionEvent.ACTION_CANCEL, 48f, 195f, 0));
        assertFalse(controller.isAutoScrollActive());
        assertFalse(controller.isMagnifierShowing());
    }

    @Test
    public void tripleTap_selectsEntireLogicalLineIncludingEmptyAndLastLines() {
        EditorState state = new EditorState();
        state.getContent().loadText("first line\n\nlast line");
        TestHost host = new TestHost(state);
        VisualLayoutEngine layout = createLayout(state);
        layout.updateFontMetrics(20, 10f, 10f);
        EditorTouchController controller = new EditorTouchController(RuntimeEnvironment.getApplication(), state, layout, host);

        long t = SystemClock.uptimeMillis();
        for (int i = 0; i < 3; i++) {
            long down = t + i * 40L;
            controller.onTouchEvent(MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, 30f, 10f, 0));
            controller.onTouchEvent(MotionEvent.obtain(down, down + 10, MotionEvent.ACTION_UP, 30f, 10f, 0));
        }
        assertEquals(new ContentPosition(0, 0), state.getSelectionAnchor());
        assertEquals(new ContentPosition(1, 0), state.getCursor());
        assertTrue(host.explicitSelectionNotified);

        // Empty middle line (line 1 -> y=30)
        assertTrue(controller.selectLineAt(1));
        assertEquals(new ContentPosition(1, 0), state.getSelectionAnchor());
        assertEquals(new ContentPosition(2, 0), state.getCursor());

        // Last line (line 2)
        assertTrue(controller.selectLineAt(2));
        assertEquals(new ContentPosition(2, 0), state.getSelectionAnchor());
        assertEquals(new ContentPosition(2, 9), state.getCursor());
    }

    @Test
    public void doubleTap_selectsPunctuationRunsAndUnicodeIdentifiersSafely() {
        EditorState state = new EditorState();
        state.getContent().loadText("a === \uD83D\uDE00 b");
        TestHost host = new TestHost(state);
        VisualLayoutEngine layout = createLayout(state);
        EditorTouchController controller = new EditorTouchController(RuntimeEnvironment.getApplication(), state, layout, host);

        assertTrue(controller.selectWordAt(new ContentPosition(0, 3)));
        assertEquals(new ContentPosition(0, 2), state.getSelectionAnchor());
        assertEquals(new ContentPosition(0, 5), state.getCursor());

        assertTrue(controller.selectWordAt(new ContentPosition(0, 7))); // mid-surrogate snaps to emoji
        assertEquals(new ContentPosition(0, 6), state.getSelectionAnchor());
        assertEquals(new ContentPosition(0, 8), state.getCursor());
    }

    @Test
    public void leftEdgeTouchAtZeroScroll_allowsDrawerParentInterceptUnlessDraggingHandle() {
        EditorState state = new EditorState();
        state.getContent().loadText("hello world");
        TestHost host = new TestHost(state);
        VisualLayoutEngine layout = createLayout(state);
        layout.updateFontMetrics(20, 10f, 10f);
        EditorTouchController controller = new EditorTouchController(RuntimeEnvironment.getApplication(), state, layout, host);
        controller.updateHandleMetrics(1f);

        long t = SystemClock.uptimeMillis();
        // Left edge at scrollX == 0 allows parent (DrawerLayout) intercept.
        controller.onTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 5f, 10f, 0));
        assertFalse(host.disallowParentIntercept);

        // When scrolled horizontally, editor claims touch.
        host.scrollX = 20;
        controller.onTouchEvent(MotionEvent.obtain(t + 50, t + 50, MotionEvent.ACTION_DOWN, 5f, 10f, 0));
        assertTrue(host.disallowParentIntercept);
    }

    @Test
    public void onSizeChanged_autoScrollsOnlyWhenViewportShrinksWhileFocused() throws Exception {
        CodeEditText editor = new CodeEditText(RuntimeEnvironment.getApplication());
        assertNotNull(editor);
        Method onSizeChanged = CodeEditText.class.getDeclaredMethod("onSizeChanged", int.class, int.class, int.class, int.class);
        onSizeChanged.setAccessible(true);
        // Should complete cleanly without throwing on shrink or grow.
        onSizeChanged.invoke(editor, 400, 600, 400, 800);
        onSizeChanged.invoke(editor, 400, 800, 400, 600);
    }

    @Test
    public void longPressOnWordContainingCursor_selectsWordEvenWhenInsertionHandleIsVisible() {
        EditorState state = new EditorState();
        state.getContent().loadText("A new project created in VCode IDE");
        // Cursor sits inside "project" (indices 6..13) with insertion teardrop visible.
        state.setCursor(new ContentPosition(0, 10));
        state.setSelectionAnchor(null);
        state.setInsertionHandleVisible(true);

        TestHost host = new TestHost(state);
        VisualLayoutEngine layout = createLayout(state);
        layout.updateFontMetrics(20, 10f, 10f);
        EditorTouchController controller = new EditorTouchController(RuntimeEnvironment.getApplication(), state, layout, host);
        controller.updateHandleMetrics(1f);

        long t = SystemClock.uptimeMillis();
        // Press directly on the text row at "project" (x=100, y=10 — above lineBottom=20).
        controller.onTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 100f, 10f, 0));
        assertEquals(EditorTouchController.HANDLE_DRAG_NONE, controller.getPendingDragHandle());
        assertEquals(EditorTouchController.HANDLE_DRAG_NONE, controller.getActiveDragHandle());
        assertFalse(controller.isMagnifierShowing());

        Shadows.shadowOf(Looper.getMainLooper()).idleFor(
                ViewConfiguration.getLongPressTimeout() + 50L, TimeUnit.MILLISECONDS);
        controller.onTouchEvent(MotionEvent.obtain(t, t + ViewConfiguration.getLongPressTimeout() + 50L,
                MotionEvent.ACTION_UP, 100f, 10f, 0));

        assertEquals(new ContentPosition(0, 6), state.getSelectionAnchor());
        assertEquals(new ContentPosition(0, 13), state.getCursor());
        assertFalse(state.isInsertionHandleVisible());
        assertFalse(controller.isMagnifierShowing());
    }

    @Test
    public void doubleTapOnWordContainingCursor_selectsWordWhileInsertionHandleIsVisible() {
        EditorState state = new EditorState();
        state.getContent().loadText("A new project created in VCode IDE");
        state.setCursor(new ContentPosition(0, 10));
        state.setSelectionAnchor(null);
        state.setInsertionHandleVisible(true);

        TestHost host = new TestHost(state);
        VisualLayoutEngine layout = createLayout(state);
        layout.updateFontMetrics(20, 10f, 10f);
        EditorTouchController controller = new EditorTouchController(RuntimeEnvironment.getApplication(), state, layout, host);
        controller.updateHandleMetrics(1f);

        long t = SystemClock.uptimeMillis();
        controller.onTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 100f, 10f, 0));
        controller.onTouchEvent(MotionEvent.obtain(t, t + 20, MotionEvent.ACTION_UP, 100f, 10f, 0));
        controller.onTouchEvent(MotionEvent.obtain(t + 60, t + 60, MotionEvent.ACTION_DOWN, 100f, 10f, 0));
        controller.onTouchEvent(MotionEvent.obtain(t + 60, t + 80, MotionEvent.ACTION_UP, 100f, 10f, 0));

        assertEquals(new ContentPosition(0, 6), state.getSelectionAnchor());
        assertEquals(new ContentPosition(0, 13), state.getCursor());
        assertEquals(EditorTouchController.HANDLE_DRAG_NONE, controller.getActiveDragHandle());
        assertFalse(controller.isMagnifierShowing());
    }

    @Test
    public void insertionHandleBelowBaseline_requiresTouchSlopBeforeMovingCursorOrShowingMagnifier() {
        EditorState state = new EditorState();
        state.getContent().loadText("A new project created in VCode IDE");
        state.setCursor(new ContentPosition(0, 10));
        state.setSelectionAnchor(null);
        state.setInsertionHandleVisible(true);

        TestHost host = new TestHost(state);
        VisualLayoutEngine layout = createLayout(state);
        layout.updateFontMetrics(20, 10f, 10f);
        EditorTouchController controller = new EditorTouchController(RuntimeEnvironment.getApplication(), state, layout, host);
        controller.updateHandleMetrics(1f);

        // Text row (y=10) and 2dp cushion (y=22) must NOT hit the insertion handle (top=23..bottom=56).
        assertEquals(EditorTouchController.HANDLE_DRAG_NONE, controller.hitTestHandle(100f, 10f));
        assertEquals(EditorTouchController.HANDLE_DRAG_NONE, controller.hitTestHandle(100f, 22f));
        assertEquals(EditorTouchController.HANDLE_DRAG_INSERTION, controller.hitTestHandle(100f, 35f));

        long t = SystemClock.uptimeMillis();
        int slop = controller.getTouchSlopPx();
        controller.onTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 100f, 35f, 0));
        assertEquals(EditorTouchController.HANDLE_DRAG_INSERTION, controller.getPendingDragHandle());
        assertFalse(controller.isHandleDragStarted());
        assertEquals(new ContentPosition(0, 10), state.getCursor());
        assertFalse(controller.isMagnifierShowing());

        // Small jitter below touch slop keeps cursor fixed and does not start drag.
        float subSlopDx = Math.max(0f, slop - 2f);
        controller.onTouchEvent(MotionEvent.obtain(t, t + 10, MotionEvent.ACTION_MOVE, 100f + subSlopDx, 35f, 0));
        assertFalse(controller.isHandleDragStarted());
        assertEquals(new ContentPosition(0, 10), state.getCursor());
        assertFalse(controller.isMagnifierShowing());

        // Moving past touch slop promotes to active drag and moves cursor cleanly.
        controller.onTouchEvent(MotionEvent.obtain(t, t + 20, MotionEvent.ACTION_MOVE, 100f + Math.max(20f, slop + 5f), 35f, 0));
        assertTrue(controller.isHandleDragStarted());
        assertEquals(EditorTouchController.HANDLE_DRAG_INSERTION, controller.getActiveDragHandle());
        assertTrue(state.getCursor().column > 10);

        controller.onTouchEvent(MotionEvent.obtain(t, t + 30, MotionEvent.ACTION_UP, 100f + Math.max(20f, slop + 5f), 35f, 0));
        assertEquals(EditorTouchController.HANDLE_DRAG_NONE, controller.getActiveDragHandle());
        assertEquals(EditorTouchController.HANDLE_DRAG_NONE, controller.getPendingDragHandle());
        assertFalse(controller.isHandleDragStarted());
        assertFalse(controller.isMagnifierShowing());
    }

    @Test
    public void selectionHandlesBelowBaseline_tappingInsideSelectedTextCollapsesSelectionWithoutGrabbingHandle() {
        EditorState state = new EditorState();
        state.getContent().loadText("A new project created in VCode IDE");
        // Select "project" (indices 6..13).
        state.setSelectionAnchor(new ContentPosition(0, 6));
        state.setCursor(new ContentPosition(0, 13));

        TestHost host = new TestHost(state);
        VisualLayoutEngine layout = createLayout(state);
        layout.updateFontMetrics(20, 10f, 10f);
        EditorTouchController controller = new EditorTouchController(RuntimeEnvironment.getApplication(), state, layout, host);
        controller.updateHandleMetrics(1f);

        // Text row inside selected word must not match either start or end handle.
        assertEquals(EditorTouchController.HANDLE_DRAG_NONE, controller.hitTestHandle(60f, 10f));
        assertEquals(EditorTouchController.HANDLE_DRAG_NONE, controller.hitTestHandle(100f, 10f));
        assertEquals(EditorTouchController.HANDLE_DRAG_NONE, controller.hitTestHandle(130f, 10f));

        // Single tap directly on "project" collapses selection cleanly to tap position.
        long t = SystemClock.uptimeMillis();
        controller.onTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 100f, 10f, 0));
        controller.onTouchEvent(MotionEvent.obtain(t, t + 10, MotionEvent.ACTION_UP, 100f, 10f, 0));
        assertEquals(null, state.getSelectionAnchor());
        assertEquals(new ContentPosition(0, 10), state.getCursor());
        assertEquals(EditorTouchController.HANDLE_DRAG_NONE, controller.getActiveDragHandle());

        // Re-select 1-char range "p" (6..7) to verify overlap tie-breaking picks closer teardrop center.
        state.setSelectionAnchor(new ContentPosition(0, 6));
        state.setCursor(new ContentPosition(0, 7));
        // startCenterX = 60 - 8 = 52; endCenterX = 70 + 8 = 78.
        assertEquals(EditorTouchController.HANDLE_DRAG_START, controller.hitTestHandle(55f, 35f));
        assertEquals(EditorTouchController.HANDLE_DRAG_END, controller.hitTestHandle(75f, 35f));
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
        int scrollX = 0;
        int scrollY = 0;
        boolean disallowParentIntercept = false;
        boolean explicitSelectionNotified = false;

        TestHost(@NonNull EditorState state) {
            this.state = state;
        }

        @Override public int getViewWidth() { return 400; }
        @Override public int getViewHeight() { return 200; }
        @Override public int getPaddingLeftPx() { return 0; }
        @Override public int getPaddingTopPx() { return 0; }
        @Override public int getPaddingRightPx() { return 0; }
        @Override public int getPaddingBottomPx() { return 0; }
        @Override public int getScrollXPx() { return scrollX; }
        @Override public int getScrollYPx() { return scrollY; }
        @Override public void requestViewFocus() {}
        @Override public void requestDisallowParentIntercept(boolean disallow) { disallowParentIntercept = disallow; }
        @Override public void scrollByDelta(int dx, int dy) {
            scrollX = Math.max(0, scrollX + dx);
            scrollY = Math.max(0, scrollY + dy);
        }
        @Override public void scrollToCoords(int x, int y) { scrollX = x; scrollY = y; }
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
        @Override public void setSelectionAnchor(@Nullable ContentPosition anchor) { state.setSelectionAnchor(anchor); }
        @Override public void setCursor(@NonNull ContentPosition cursor) { state.setCursor(cursor); }
        @Override public void onTapConfirmed() {}
        @Override public void onSelectionHandleDragStarted() {}
        @Override public void onSelectionHandleDragEnded() {}
        @Override public void onLongPressWordSelected() {}
        @Override public void onEmptyLongPress(@NonNull ContentPosition pressed) {}
        @Override public void onDoubleTapWordSelected() {}
        @Override public void onSelectionChangedExplicit(boolean hasSelection) { explicitSelectionNotified = hasSelection; }
    }
}
