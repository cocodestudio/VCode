package com.cocode.vcode.ide.views.editor;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.Magnifier;
import android.widget.OverScroller;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.core.view.GestureDetectorCompat;

import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.core.editor.text.TextBoundaries;

/**
 * Owns touch, scroll, fling physics, selection and insertion teardrop handles, edge auto-scroll,
 * Android {@link Magnifier}, double-tap token/word selection, triple-tap line selection, and
 * left-edge drawer swipe interoperability.
 */
public final class EditorTouchController {

    public static final int HANDLE_DRAG_NONE = 0;
    public static final int HANDLE_DRAG_START = 1;
    public static final int HANDLE_DRAG_END = 2;
    public static final int HANDLE_DRAG_INSERTION = 3;

    private static final long INSERTION_HANDLE_HIDE_DELAY_MS = 3_500L;
    private static final long AUTO_SCROLL_INTERVAL_MS = 16L;

    /**
     * View-level callbacks needed by {@link EditorTouchController} without importing {@link View}
     * into controller unit tests unnecessarily.
     */
    public interface Host {
        int getViewWidth();
        int getViewHeight();
        int getPaddingLeftPx();
        int getPaddingTopPx();
        int getPaddingRightPx();
        int getPaddingBottomPx();
        int getScrollXPx();
        int getScrollYPx();
        void requestViewFocus();
        void requestDisallowParentIntercept(boolean disallow);
        void scrollByDelta(int dx, int dy);
        void scrollToCoords(int x, int y);
        void invalidateView();
        void postInvalidateOnAnimation();
        void flushActiveComposingToUndo();
        void setCursorAndClearSelection(@NonNull ContentPosition pos);
        void setSelectionRange(@NonNull ContentPosition anchor, @NonNull ContentPosition cursor);
        void setSelectionAnchor(@Nullable ContentPosition anchor);
        void setCursor(@NonNull ContentPosition cursor);
        void onTapConfirmed();
        void onSelectionHandleDragStarted();
        void onSelectionHandleDragEnded();
        void onLongPressWordSelected();
        void onEmptyLongPress(@NonNull ContentPosition pressed);
        void onDoubleTapWordSelected();
        default boolean handleFoldPillTap(float viewX, float viewY) { return false; }
        default void notifySelectionChanged() {}
        default void onSelectionChangedExplicit(boolean hasSelection) {}
        @Nullable default View getMagnifierHostView() { return null; }
        default void postDelayedUi(@NonNull Runnable r, long delayMs) { r.run(); }
        default void removeUiCallback(@NonNull Runnable r) {}
    }

    private final EditorState state;
    private final VisualLayoutEngine layout;
    private final Host host;
    private final OverScroller overScroller;
    private final GestureDetectorCompat gestureDetector;
    private final Handler fallbackHandler = new Handler(Looper.getMainLooper());
    private final int doubleTapTimeoutMs;
    private final int doubleTapSlopPx;
    private final int touchSlopPx;

    private float density = 1f;
    private float handleRadiusPx = 10f;
    private float edgeZonePx = 36f;
    private float drawerEdgeZonePx = 24f;
    private int pendingDragHandle = HANDLE_DRAG_NONE;
    private int activeDragHandle = HANDLE_DRAG_NONE;
    private boolean handleDragStarted = false;
    private float handleDownX = 0f;
    private float handleDownY = 0f;
    @Nullable
    private ContentPosition fixedDragAnchor = null;
    private float dragTouchOffsetY = 0f;
    private float lastDragX = 0f;
    private float lastDragY = 0f;
    private boolean autoScrollActive = false;
    private boolean insertionHideScheduled = false;

    private int consecutiveTapCount = 0;
    private long lastTapUpTimeMs = 0L;
    private float lastTapX = 0f;
    private float lastTapY = 0f;

    @Nullable
    private Magnifier magnifier = null;
    private boolean magnifierShowing = false;

    private final Runnable hideInsertionHandleRunnable = new Runnable() {
        @Override
        public void run() {
            insertionHideScheduled = false;
            if (activeDragHandle != HANDLE_DRAG_INSERTION && state.isInsertionHandleVisible()) {
                state.setInsertionHandleVisible(false);
                host.invalidateView();
            }
        }
    };

    private final Runnable autoScrollRunnable = new Runnable() {
        @Override
        public void run() {
            if (activeDragHandle == HANDLE_DRAG_NONE) {
                autoScrollActive = false;
                return;
            }
            int dx = computeEdgeScrollDelta(lastDragX, host.getPaddingLeftPx(),
                    host.getViewWidth() - host.getPaddingRightPx(), !state.getConfig().wordWrap);
            int dy = computeEdgeScrollDelta(lastDragY, host.getPaddingTopPx(),
                    host.getViewHeight() - host.getPaddingBottomPx(), true);
            if (dx == 0 && dy == 0) {
                autoScrollActive = false;
                return;
            }
            int oldX = host.getScrollXPx();
            int oldY = host.getScrollYPx();
            host.scrollByDelta(dx, dy);
            if (host.getScrollXPx() != oldX || host.getScrollYPx() != oldY) {
                updateHandleDrag(lastDragX, lastDragY);
            }
            fallbackHandler.postDelayed(this, AUTO_SCROLL_INTERVAL_MS);
        }
    };

    public EditorTouchController(@NonNull Context context,
                                 @NonNull EditorState state,
                                 @NonNull VisualLayoutEngine layout,
                                 @NonNull Host host) {
        this.state = state;
        this.layout = layout;
        this.host = host;
        this.overScroller = new OverScroller(context);
        this.gestureDetector = new GestureDetectorCompat(context, new GestureListener());
        this.gestureDetector.setIsLongpressEnabled(true);
        ViewConfiguration vc = ViewConfiguration.get(context);
        this.doubleTapTimeoutMs = ViewConfiguration.getDoubleTapTimeout();
        this.doubleTapSlopPx = vc != null ? vc.getScaledDoubleTapSlop() : 40;
        this.touchSlopPx = vc != null ? vc.getScaledTouchSlop() : 8;
    }

    public void updateHandleMetrics(float density) {
        this.density = Math.max(1f, density);
        this.handleRadiusPx = 5f * this.density;
        this.edgeZonePx = 36f * this.density;
        this.drawerEdgeZonePx = 24f * this.density;
    }

    public float getHandleRadiusPx() {
        return handleRadiusPx;
    }

    public int getActiveDragHandle() {
        return activeDragHandle;
    }

    @VisibleForTesting
    public int getPendingDragHandle() {
        return pendingDragHandle;
    }

    @VisibleForTesting
    public boolean isHandleDragStarted() {
        return handleDragStarted;
    }

    @VisibleForTesting
    public int getTouchSlopPx() {
        return touchSlopPx;
    }

    @VisibleForTesting
    public boolean isAutoScrollActive() {
        return autoScrollActive;
    }

    @VisibleForTesting
    public boolean isMagnifierShowing() {
        return magnifierShowing;
    }

    public void hideInsertionHandle() {
        cancelInsertionHandleHide();
        if (state.isInsertionHandleVisible()) {
            state.setInsertionHandleVisible(false);
            host.invalidateView();
        }
    }

    private void showInsertionHandle() {
        if (state.getConfig().readOnly || state.getSelectionAnchor() != null) {
            hideInsertionHandle();
            return;
        }
        state.setInsertionHandleVisible(true);
        scheduleInsertionHandleHide();
        host.invalidateView();
    }

    private void scheduleInsertionHandleHide() {
        cancelInsertionHandleHide();
        insertionHideScheduled = true;
        fallbackHandler.postDelayed(hideInsertionHandleRunnable, INSERTION_HANDLE_HIDE_DELAY_MS);
    }

    private void cancelInsertionHandleHide() {
        if (insertionHideScheduled) {
            fallbackHandler.removeCallbacks(hideInsertionHandleRunnable);
            insertionHideScheduled = false;
        }
    }

    private void stopAutoScroll() {
        autoScrollActive = false;
        fallbackHandler.removeCallbacks(autoScrollRunnable);
    }

    private void resetHandleDragState() {
        pendingDragHandle = HANDLE_DRAG_NONE;
        activeDragHandle = HANDLE_DRAG_NONE;
        handleDragStarted = false;
        fixedDragAnchor = null;
        stopAutoScroll();
        dismissMagnifier();
    }

    /**
     * Stops active handle dragging, edge auto-scrolling, insertion handle timers, and dismisses
     * any active {@link Magnifier}.
     */
    public void cancelActiveInteractions() {
        resetHandleDragState();
        hideInsertionHandle();
    }

    public int hitTestHandle(float touchX, float touchY) {
        int lineHeightPx = layout.getLineHeightPx();
        boolean wordWrap = state.getConfig().wordWrap;
        int scrollX = wordWrap ? 0 : host.getScrollXPx();
        int scrollY = host.getScrollYPx();
        int paddingLeft = host.getPaddingLeftPx();
        int paddingTop = host.getPaddingTopPx();

        // Hit rects sit strictly below the line bottom so taps/long-presses on text rows
        // never get hijacked by a teardrop handle.
        ContentPosition selectionAnchor = state.getSelectionAnchor();
        if (selectionAnchor != null) {
            ContentPosition cursor = state.getCursor();
            ContentPosition startPos = ContentPosition.min(cursor, selectionAnchor);
            ContentPosition endPos = ContentPosition.max(cursor, selectionAnchor);

            float startViewX = paddingLeft + layout.getCursorX(startPos.line, startPos.column) - scrollX;
            float startBottomViewY = paddingTop + (layout.absoluteVisualRow(startPos.line, startPos.column) + 1) * lineHeightPx - scrollY;
            float endViewX = paddingLeft + layout.getCursorX(endPos.line, endPos.column) - scrollX;
            float endBottomViewY = paddingTop + (layout.absoluteVisualRow(endPos.line, endPos.column) + 1) * lineHeightPx - scrollY;

            boolean hitStart = touchX >= startViewX - 30f * density
                    && touchX <= startViewX + 8f * density
                    && touchY >= startBottomViewY + 2f * density
                    && touchY <= startBottomViewY + 36f * density;
            boolean hitEnd = touchX >= endViewX - 8f * density
                    && touchX <= endViewX + 30f * density
                    && touchY >= endBottomViewY + 2f * density
                    && touchY <= endBottomViewY + 36f * density;

            if (hitStart && hitEnd) {
                float startCenterX = startViewX - 8f * density;
                float endCenterX = endViewX + 8f * density;
                return Math.abs(touchX - startCenterX) <= Math.abs(touchX - endCenterX)
                        ? HANDLE_DRAG_START
                        : HANDLE_DRAG_END;
            }
            if (hitStart) return HANDLE_DRAG_START;
            if (hitEnd) return HANDLE_DRAG_END;
            return HANDLE_DRAG_NONE;
        }

        if (state.isInsertionHandleVisible() && !state.getConfig().readOnly) {
            ContentPosition cursor = state.getCursor();
            float caretViewX = paddingLeft + layout.getCursorX(cursor.line, cursor.column) - scrollX;
            float caretBottomViewY = paddingTop + (layout.absoluteVisualRow(cursor.line, cursor.column) + 1) * lineHeightPx - scrollY;
            if (touchX >= caretViewX - 20f * density
                    && touchX <= caretViewX + 20f * density
                    && touchY >= caretBottomViewY + 3f * density
                    && touchY <= caretBottomViewY + 36f * density) {
                return HANDLE_DRAG_INSERTION;
            }
        }
        return HANDLE_DRAG_NONE;
    }

    public boolean onTouchEvent(@NonNull MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            int hitHandle = hitTestHandle(event.getX(), event.getY());
            if (hitHandle != HANDLE_DRAG_NONE) {
                pendingDragHandle = hitHandle;
                activeDragHandle = HANDLE_DRAG_NONE;
                handleDragStarted = false;
                handleDownX = event.getX();
                handleDownY = event.getY();
                lastDragX = handleDownX;
                lastDragY = handleDownY;
                overScroller.abortAnimation();
                host.requestDisallowParentIntercept(true);
                prepareHandleDrag(hitHandle, handleDownY);
                return true;
            }
            resetHandleDragState();
            host.requestViewFocus();
            overScroller.abortAnimation();
            boolean inDrawerEdge = event.getX() <= drawerEdgeZonePx && host.getScrollXPx() == 0;
            host.requestDisallowParentIntercept(!inDrawerEdge);
        } else if (action == MotionEvent.ACTION_MOVE) {
            if (pendingDragHandle != HANDLE_DRAG_NONE) {
                float x = event.getX();
                float y = event.getY();
                if (!handleDragStarted) {
                    float dx = x - handleDownX;
                    float dy = y - handleDownY;
                    if (dx * dx + dy * dy < (float) touchSlopPx * touchSlopPx) {
                        return true;
                    }
                    handleDragStarted = true;
                    activeDragHandle = pendingDragHandle;
                    host.flushActiveComposingToUndo();
                    host.onSelectionHandleDragStarted();
                }
                lastDragX = x;
                lastDragY = y;
                updateHandleDrag(lastDragX, lastDragY);
                maybeUpdateEdgeAutoScroll(lastDragX, lastDragY);
                return true;
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (pendingDragHandle != HANDLE_DRAG_NONE) {
                int finishedHandle = pendingDragHandle;
                boolean wasDragging = handleDragStarted;
                resetHandleDragState();
                if (finishedHandle == HANDLE_DRAG_INSERTION
                        && state.isInsertionHandleVisible()
                        && !state.getConfig().readOnly
                        && state.getSelectionAnchor() == null) {
                    scheduleInsertionHandleHide();
                }
                if (wasDragging) {
                    host.onSelectionHandleDragEnded();
                }
                host.requestDisallowParentIntercept(false);
                return true;
            }
            host.requestDisallowParentIntercept(false);
        }
        gestureDetector.onTouchEvent(event);
        return true;
    }

    private void prepareHandleDrag(int hitHandle, float touchY) {
        int lineHeightPx = layout.getLineHeightPx();
        if (hitHandle == HANDLE_DRAG_INSERTION) {
            cancelInsertionHandleHide();
            ContentPosition cursor = state.getCursor();
            float anchorCenterY = host.getPaddingTopPx()
                    + (layout.absoluteVisualRow(cursor.line, cursor.column) + 0.5f) * lineHeightPx
                    - host.getScrollYPx();
            dragTouchOffsetY = anchorCenterY - touchY;
            fixedDragAnchor = null;
            return;
        }

        ContentPosition anchor = state.getSelectionAnchor();
        ContentPosition cursor = state.getCursor();
        if (anchor == null) {
            anchor = cursor;
        }
        ContentPosition minPos = ContentPosition.min(anchor, cursor);
        ContentPosition maxPos = ContentPosition.max(anchor, cursor);
        // Pin the opposite endpoint so dragging a backwards selection never jumps across the range.
        fixedDragAnchor = (hitHandle == HANDLE_DRAG_START) ? maxPos : minPos;
        ContentPosition movingPos = (hitHandle == HANDLE_DRAG_START) ? minPos : maxPos;
        float movingCenterY = host.getPaddingTopPx()
                + (layout.absoluteVisualRow(movingPos.line, movingPos.column) + 0.5f) * lineHeightPx
                - host.getScrollYPx();
        dragTouchOffsetY = movingCenterY - touchY;
    }

    private void updateHandleDrag(float touchX, float touchY) {
        float adjustedY = touchY + dragTouchOffsetY;
        ContentPosition rawPos = layout.touchToPosition(touchX, adjustedY);
        String lineText = state.getContent().getLineCopy(rawPos.line);
        int snappedCol = TextBoundaries.snapBoundary(lineText, rawPos.column, false);
        ContentPosition dragPos = new ContentPosition(rawPos.line, snappedCol);

        state.clearPreferredVisualX();
        if (activeDragHandle == HANDLE_DRAG_INSERTION) {
            host.setCursor(dragPos);
            host.setSelectionAnchor(null);
            updateMagnifierForPosition(dragPos);
            host.invalidateView();
            host.notifySelectionChanged();
            return;
        }

        ContentPosition pinned = fixedDragAnchor != null ? fixedDragAnchor : state.getCursor();
        host.setSelectionAnchor(pinned);
        host.setCursor(dragPos);
        int cmp = dragPos.line != pinned.line
                ? Integer.compare(dragPos.line, pinned.line)
                : Integer.compare(dragPos.column, pinned.column);
        if (cmp < 0) {
            activeDragHandle = HANDLE_DRAG_START;
        } else if (cmp > 0) {
            activeDragHandle = HANDLE_DRAG_END;
        }
        updateMagnifierForPosition(dragPos);
        host.invalidateView();
        host.notifySelectionChanged();
    }

    private void maybeUpdateEdgeAutoScroll(float touchX, float touchY) {
        int dx = computeEdgeScrollDelta(touchX, host.getPaddingLeftPx(),
                host.getViewWidth() - host.getPaddingRightPx(), !state.getConfig().wordWrap);
        int dy = computeEdgeScrollDelta(touchY, host.getPaddingTopPx(),
                host.getViewHeight() - host.getPaddingBottomPx(), true);
        if (dx != 0 || dy != 0) {
            if (!autoScrollActive) {
                autoScrollActive = true;
                fallbackHandler.postDelayed(autoScrollRunnable, AUTO_SCROLL_INTERVAL_MS);
            }
        } else {
            stopAutoScroll();
        }
    }

    private int computeEdgeScrollDelta(float coord, int minBound, int maxBound, boolean enabled) {
        if (!enabled || maxBound <= minBound) {
            return 0;
        }
        float zone = Math.min(edgeZonePx, (maxBound - minBound) * 0.25f);
        if (zone <= 0f) {
            return 0;
        }
        float minSpeed = 2f * density;
        float maxSpeed = 12f * density;
        if (coord < minBound + zone) {
            float ratio = Math.max(0f, Math.min(1f, (minBound + zone - coord) / zone));
            return -Math.round(minSpeed + (maxSpeed - minSpeed) * ratio);
        }
        if (coord > maxBound - zone) {
            float ratio = Math.max(0f, Math.min(1f, (coord - (maxBound - zone)) / zone));
            return Math.round(minSpeed + (maxSpeed - minSpeed) * ratio);
        }
        return 0;
    }

    private void updateMagnifierForPosition(@NonNull ContentPosition pos) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return;
        }
        View hostView = host.getMagnifierHostView();
        if (hostView == null || host.getViewWidth() <= 0 || host.getViewHeight() <= 0) {
            return;
        }
        try {
            if (magnifier == null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    magnifier = new Magnifier.Builder(hostView)
                            .setCornerRadius(12f * density)
                            .setDefaultSourceToMagnifierOffset(0, -Math.round(48f * density))
                            .build();
                } else {
                    magnifier = new Magnifier(hostView);
                }
            }
            boolean wordWrap = state.getConfig().wordWrap;
            float viewX = host.getPaddingLeftPx() + layout.getCursorX(pos.line, pos.column)
                    - (wordWrap ? 0 : host.getScrollXPx());
            float viewY = host.getPaddingTopPx()
                    + (layout.absoluteVisualRow(pos.line, pos.column) + 0.5f) * layout.getLineHeightPx()
                    - host.getScrollYPx();
            float clampedX = Math.max(0f, Math.min(viewX, host.getViewWidth()));
            float clampedY = Math.max(0f, Math.min(viewY, host.getViewHeight()));
            magnifier.show(clampedX, clampedY);
            magnifierShowing = true;
        } catch (Throwable ignored) {
            // Headless/Robolectric environments may not back Magnifier with a hardware surface.
            magnifierShowing = false;
        }
    }

    private void dismissMagnifier() {
        magnifierShowing = false;
        if (magnifier != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                magnifier.dismiss();
            } catch (Throwable ignored) {
            }
        }
    }

    public void computeScroll() {
        if (overScroller.computeScrollOffset()) {
            host.scrollToCoords(overScroller.getCurrX(), overScroller.getCurrY());
            host.postInvalidateOnAnimation();
        }
    }

    public boolean selectWordAt(@Nullable ContentPosition pos) {
        Content content = state.getContent();
        if (pos == null || pos.line < 0 || pos.line >= content.lineCount()) {
            return false;
        }
        int lineLen = content.lineLength(pos.line);
        if (lineLen == 0) {
            return false;
        }
        String lineText = content.getLineCopy(pos.line);
        TextBoundaries.Range range = TextBoundaries.findWordOrTokenRange(lineText, pos.column);
        if (range.isEmpty()) {
            return false;
        }
        hideInsertionHandle();
        state.clearPreferredVisualX();
        host.setSelectionRange(new ContentPosition(pos.line, range.start), new ContentPosition(pos.line, range.end));
        return true;
    }

    public boolean selectLineAt(int line) {
        Content content = state.getContent();
        if (line < 0 || line >= content.lineCount()) {
            return false;
        }
        hideInsertionHandle();
        state.clearPreferredVisualX();
        ContentPosition start = new ContentPosition(line, 0);
        ContentPosition end = (line + 1 < content.lineCount())
                ? new ContentPosition(line + 1, 0)
                : new ContentPosition(line, content.lineLength(line));
        host.setSelectionRange(start, end);
        host.invalidateView();
        host.onSelectionChangedExplicit(true);
        host.notifySelectionChanged();
        return true;
    }

    private static float distSq(float x0, float y0, float x1, float y1) {
        float dx = x0 - x1;
        float dy = y0 - y1;
        return dx * dx + dy * dy;
    }

    private final class GestureListener extends GestureDetector.SimpleOnGestureListener {
        @Override
        public boolean onScroll(MotionEvent e1, @NonNull MotionEvent e2, float distanceX, float distanceY) {
            hideInsertionHandle();
            host.scrollByDelta((int) distanceX, (int) distanceY);
            return true;
        }

        @Override
        public boolean onFling(MotionEvent e1, @NonNull MotionEvent e2, float velocityX, float velocityY) {
            hideInsertionHandle();
            int lineHeightPx = layout.getLineHeightPx();
            int totalContentH = layout.getTotalVisualRows() * lineHeightPx
                    + host.getPaddingTopPx() + host.getPaddingBottomPx();
            int maxScrollY = Math.max(0, totalContentH - host.getViewHeight());
            int maxScrollX = state.getConfig().wordWrap
                    ? 0
                    : Math.max(0, (int) (state.getLongestLineLengthCached() * layout.getCharWidth())
                            - host.getViewWidth() + host.getPaddingRightPx());
            overScroller.fling(host.getScrollXPx(), host.getScrollYPx(),
                    (int) -velocityX, (int) -velocityY,
                    0, maxScrollX, 0, maxScrollY, 0, 0);
            host.postInvalidateOnAnimation();
            return true;
        }

        @Override
        public boolean onSingleTapUp(@NonNull MotionEvent e) {
            host.flushActiveComposingToUndo();
            if (host.handleFoldPillTap(e.getX(), e.getY())) {
                return true;
            }
            long now = SystemClock.uptimeMillis();
            boolean withinTime = (now - lastTapUpTimeMs) <= doubleTapTimeoutMs;
            boolean withinSlop = distSq(e.getX(), e.getY(), lastTapX, lastTapY) <= (doubleTapSlopPx * doubleTapSlopPx);
            if (withinTime && withinSlop) {
                consecutiveTapCount++;
            } else {
                consecutiveTapCount = 1;
            }
            lastTapUpTimeMs = now;
            lastTapX = e.getX();
            lastTapY = e.getY();

            ContentPosition tapped = layout.touchToPosition(e.getX(), e.getY());
            if (consecutiveTapCount >= 3) {
                consecutiveTapCount = 0;
                selectLineAt(tapped.line);
                return true;
            }
            state.clearPreferredVisualX();
            host.setCursorAndClearSelection(tapped);
            host.onTapConfirmed();
            showInsertionHandle();
            return true;
        }

        @Override
        public void onLongPress(@NonNull MotionEvent e) {
            host.flushActiveComposingToUndo();
            consecutiveTapCount = 0;
            ContentPosition pressed = layout.touchToPosition(e.getX(), e.getY());
            if (selectWordAt(pressed)) {
                host.onLongPressWordSelected();
            } else {
                host.onEmptyLongPress(pressed);
            }
        }

        @Override
        public boolean onDoubleTap(@NonNull MotionEvent e) {
            host.flushActiveComposingToUndo();
            ContentPosition pressed = layout.touchToPosition(e.getX(), e.getY());
            if (selectWordAt(pressed)) {
                host.onDoubleTapWordSelected();
            }
            return true;
        }
    }
}
