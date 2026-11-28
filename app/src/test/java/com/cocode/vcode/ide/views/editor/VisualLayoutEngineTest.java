package com.cocode.vcode.ide.views.editor;

import android.graphics.Paint;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.data.model.AppSettings;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link VisualLayoutEngine} verifying word-wrap splice invariants on edits,
 * tab-stop column math, and strict {@code [0, lineLen]} clamping in hit-testing.
 */
public class VisualLayoutEngineTest {

    @Test
    public void testWordWrapBreakSplicingMaintainsExactLineCountInvariant() {
        EditorState state = new EditorState();
        AppSettings settings = new AppSettings();
        settings.wordWrap = true;
        settings.tabSize = 4;
        state.applySettings(settings);

        VisualLayoutEngine.Host host = new VisualLayoutEngine.Host() {
            private final Paint p = new Paint();
            @Override public int getViewWidth() { return 160; }
            @Override public int getViewHeight() { return 400; }
            @Override public int getPaddingLeftPx() { return 0; }
            @Override public int getPaddingTopPx() { return 0; }
            @Override public int getPaddingRightPx() { return 0; }
            @Override public int getPaddingBottomPx() { return 0; }
            @Override public int getScrollXPx() { return 0; }
            @Override public int getScrollYPx() { return 0; }
            @Override public int getDisplayWidthPx() { return 160; }
            @Override public void getWindowLocation(@NonNull int[] outLocation) {}
            @Override @Nullable public Paint getTextPaint() { return p; }
            @Override public void postToUi(@NonNull Runnable action) {}
            @Override public void postDelayedToUi(@NonNull Runnable action, long delayMs) {}
            @Override public void removeUiCallbacks(@NonNull Runnable action) {}
            @Override public void postOnAnimation(@NonNull Runnable action) {}
            @Override public void requestViewLayout() {}
            @Override public void invalidateView() {}
            @Override public void scrollViewTo(int x, int y) {}
            @Override public void scrollAdjustedTo(int x, int y) {}
            @Override public void syncLineMetricsToGutter() {}
            @Override public void repositionVisiblePopups() {}
        };

        VisualLayoutEngine engine = new VisualLayoutEngine(state, host);
        engine.updateFontMetrics(20, 8f, 8f);

        state.getContent().loadText("alpha\n" + "x".repeat(60) + "\nomega");
        engine.rebuildVisualLayout();
        assertEquals(3, engine.getLineWrapBreaksCount());
        assertTrue(engine.getTotalVisualRows() > 3);

        // Insert newline mid-line 1 -> line count becomes 4
        state.getContent().insert(1, 25, "\n");
        engine.handleContentInsert(1, 1);
        assertEquals(4, engine.getLineWrapBreaksCount());

        // Delete back across newline -> line count returns to 3
        state.getContent().delete(1, 25, 2, 0);
        engine.handleContentDelete(1, 2);
        assertEquals(3, engine.getLineWrapBreaksCount());

        // Extreme negative & huge touch coords clamp cleanly without throwing
        ContentPosition topLeft = engine.touchToPosition(-500f, -500f);
        assertEquals(0, topLeft.line);
        assertEquals(0, topLeft.column);

        ContentPosition bottomRight = engine.touchToPosition(99999f, 99999f);
        assertEquals(2, bottomRight.line);
        assertEquals(5, bottomRight.column);
    }

    @Test
    public void testComputeVisualColExpandsTabsCorrectly() {
        EditorState state = new EditorState();
        state.getContent().loadText("\tfoo");
        int visCol = VisualLayoutEngine.computeVisualCol(state.getContent().getLine(0), 0, 4, 4);
        assertEquals(7, visCol);
    }

    @Test
    public void testVisualRowAndLogicalLineMappingAcrossLineEdits() {
        EditorState state = new EditorState();
        AppSettings settings = new AppSettings();
        settings.wordWrap = true;
        settings.tabSize = 2;
        state.applySettings(settings);

        VisualLayoutEngine.Host host = new VisualLayoutEngine.Host() {
            private final Paint p = new Paint();
            @Override public int getViewWidth() { return 160; }
            @Override public int getViewHeight() { return 400; }
            @Override public int getPaddingLeftPx() { return 0; }
            @Override public int getPaddingTopPx() { return 0; }
            @Override public int getPaddingRightPx() { return 0; }
            @Override public int getPaddingBottomPx() { return 0; }
            @Override public int getScrollXPx() { return 0; }
            @Override public int getScrollYPx() { return 0; }
            @Override public int getDisplayWidthPx() { return 160; }
            @Override public void getWindowLocation(@NonNull int[] outLocation) {}
            @Override @Nullable public Paint getTextPaint() { return p; }
            @Override public void postToUi(@NonNull Runnable action) {}
            @Override public void postDelayedToUi(@NonNull Runnable action, long delayMs) {}
            @Override public void removeUiCallbacks(@NonNull Runnable action) {}
            @Override public void postOnAnimation(@NonNull Runnable action) {}
            @Override public void requestViewLayout() {}
            @Override public void invalidateView() {}
            @Override public void scrollViewTo(int x, int y) {}
            @Override public void scrollAdjustedTo(int x, int y) {}
            @Override public void syncLineMetricsToGutter() {}
            @Override public void repositionVisiblePopups() {}
        };

        VisualLayoutEngine engine = new VisualLayoutEngine(state, host);
        engine.updateFontMetrics(20, 8f, 8f);
        state.getContent().loadText("alpha\n" + "w".repeat(60) + "\nomega");
        engine.rebuildVisualLayout();

        assertEquals(3, engine.getLineWrapBreaksCount());
        for (int line = 0; line < 3; line++) {
            int vr = engine.visualRowOf(line);
            assertEquals(line, engine.visualRowToLogicalLine(vr));
        }

        state.getContent().insert(1, 25, "\n");
        engine.handleContentInsert(1, 1);
        assertEquals(4, engine.getLineWrapBreaksCount());
        for (int line = 0; line < 4; line++) {
            int vr = engine.visualRowOf(line);
            assertEquals(line, engine.visualRowToLogicalLine(vr));
        }

        state.getContent().delete(1, 25, 2, 0);
        engine.handleContentDelete(1, 2);
        assertEquals(3, engine.getLineWrapBreaksCount());
        for (int line = 0; line < 3; line++) {
            int vr = engine.visualRowOf(line);
            assertEquals(line, engine.visualRowToLogicalLine(vr));
        }
    }
}
