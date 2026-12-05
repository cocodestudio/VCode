package com.cocode.vcode.ide.views.editor;

import android.content.Context;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.widget.OverScroller;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.GestureDetectorCompat;

import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentPosition;

/**
 * Owns touch, scroll, fling physics, selection drag handles, double-tap/long-press word selection,
 * and tap-to-caret placement on top of {@link EditorState} and {@link VisualLayoutEngine}.
 */
public final class EditorTouchController {

    public static final int HANDLE_DRAG_NONE = 0;
    public static final int HANDLE_DRAG_START = 1;
    public static final int HANDLE_DRAG_END = 2;

    /**
     * View-level callbacks needed by {@link EditorTouchController} without importing {@link android.view.View}.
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
    }

    private final EditorState state;
    private final VisualLayoutEngine layout;
    private final Host host;
    private final OverScroller overScroller;
    private final GestureDetectorCompat gestureDetector;

    private float handleRadiusPx = 10f;
    private float handleThresholdPx = 40f;
    private int activeDragHandle = HANDLE_DRAG_NONE;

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
    }

    public void updateHandleMetrics(float density) {
        this.handleRadiusPx = 5f * density;
        this.handleThresholdPx = 20f * density;
    }

    public float getHandleRadiusPx() {
        return handleRadiusPx;
    }

    public int getActiveDragHandle() {
        return activeDragHandle;
    }

    public int hitTestHandle(float touchX, float touchY) {
        ContentPosition selectionAnchor = state.getSelectionAnchor();
        if (selectionAnchor == null) {
            return HANDLE_DRAG_NONE;
        }
        ContentPosition cursor = state.getCursor();
        float threshold = handleThresholdPx;

        ContentPosition startPos = ContentPosition.min(cursor, selectionAnchor);
        ContentPosition endPos = ContentPosition.max(cursor, selectionAnchor);
        int lineHeightPx = layout.getLineHeightPx();
        boolean wordWrap = state.getConfig().wordWrap;

        float startX = host.getPaddingLeftPx() + layout.getCursorX(startPos.line, startPos.column);
        float startY = host.getPaddingTopPx() + layout.absoluteVisualRow(startPos.line, startPos.column) * lineHeightPx;

        float endX = host.getPaddingLeftPx() + layout.getCursorX(endPos.line, endPos.column);
        float endY = host.getPaddingTopPx() + (layout.absoluteVisualRow(endPos.line, endPos.column) + 1) * lineHeightPx;

        float testX = touchX + (wordWrap ? 0 : host.getScrollXPx());
        float testY = touchY + host.getScrollYPx();

        if (Math.abs(testX - startX) < threshold && Math.abs(testY - startY) < threshold) {
            return HANDLE_DRAG_START;
        }
        if (Math.abs(testX - endX) < threshold && Math.abs(testY - endY) < threshold) {
            return HANDLE_DRAG_END;
        }
        return HANDLE_DRAG_NONE;
    }

    public boolean onTouchEvent(@NonNull MotionEvent event) {
        int action = event.getAction();
        if (action == MotionEvent.ACTION_DOWN) {
            if (state.getSelectionAnchor() != null) {
                int hitHandle = hitTestHandle(event.getX(), event.getY());
                if (hitHandle != HANDLE_DRAG_NONE) {
                    host.flushActiveComposingToUndo();
                    activeDragHandle = hitHandle;
                    host.onSelectionHandleDragStarted();
                    return true;
                }
            }
            activeDragHandle = HANDLE_DRAG_NONE;
            host.requestViewFocus();
            overScroller.abortAnimation();
            host.requestDisallowParentIntercept(true);
        } else if (action == MotionEvent.ACTION_MOVE) {
            if (activeDragHandle != HANDLE_DRAG_NONE) {
                ContentPosition dragPos = layout.touchToPosition(event.getX(), event.getY());
                if (activeDragHandle == HANDLE_DRAG_START) {
                    host.setSelectionAnchor(dragPos);
                } else {
                    host.setCursor(dragPos);
                }
                host.invalidateView();
                return true;
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (activeDragHandle != HANDLE_DRAG_NONE) {
                activeDragHandle = HANDLE_DRAG_NONE;
                host.onSelectionHandleDragEnded();
                return true;
            }
            host.requestDisallowParentIntercept(false);
        }
        gestureDetector.onTouchEvent(event);
        return true;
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

        int targetCol = -1;
        if (pos.column < lineLen && isWordChar(content.charAt(pos.line, pos.column))) {
            targetCol = pos.column;
        } else if (pos.column > 0 && isWordChar(content.charAt(pos.line, pos.column - 1))) {
            // Restrict backward fallback to whitespace or end-of-line so delimiters are never selected across.
            if (pos.column >= lineLen || Character.isWhitespace(content.charAt(pos.line, pos.column))) {
                targetCol = pos.column - 1;
            }
        }
        if (targetCol == -1) {
            return false;
        }

        int wordStart = targetCol;
        while (wordStart > 0 && isWordChar(content.charAt(pos.line, wordStart - 1))) {
            wordStart--;
        }
        int wordEnd = targetCol + 1;
        while (wordEnd < lineLen && isWordChar(content.charAt(pos.line, wordEnd))) {
            wordEnd++;
        }
        if (wordStart >= wordEnd) {
            return false;
        }

        host.setSelectionRange(new ContentPosition(pos.line, wordStart), new ContentPosition(pos.line, wordEnd));
        return true;
    }

    private static boolean isWordChar(char ch) {
        return Character.isLetterOrDigit(ch) || ch == '_' || ch == '$';
    }

    private final class GestureListener extends GestureDetector.SimpleOnGestureListener {
        @Override
        public boolean onScroll(MotionEvent e1, @NonNull MotionEvent e2, float distanceX, float distanceY) {
            host.scrollByDelta((int) distanceX, (int) distanceY);
            return true;
        }

        @Override
        public boolean onFling(MotionEvent e1, @NonNull MotionEvent e2, float velocityX, float velocityY) {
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
            ContentPosition tapped = layout.touchToPosition(e.getX(), e.getY());
            host.setCursorAndClearSelection(tapped);
            host.onTapConfirmed();
            return true;
        }

        @Override
        public void onLongPress(@NonNull MotionEvent e) {
            host.flushActiveComposingToUndo();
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
