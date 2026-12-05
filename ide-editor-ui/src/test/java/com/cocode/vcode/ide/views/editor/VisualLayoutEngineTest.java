package com.cocode.vcode.ide.views.editor;

import android.graphics.Paint;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
import com.cocode.vcode.ide.data.model.AppSettings;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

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

    @Test
    public void testVisualRowToLogicalLineResolvesLineBelowCollapsedBlockWithAndWithoutWrap() {
        for (boolean wordWrap : new boolean[]{false, true}) {
            EditorState state = new EditorState();
            AppSettings settings = new AppSettings();
            settings.wordWrap = wordWrap;
            settings.tabSize = 2;
            state.applySettings(settings);

            VisualLayoutEngine engine = new VisualLayoutEngine(state, createTestHost());
            engine.updateFontMetrics(20, 8f, 8f);

            // Lines 0..11; line 5 is fold header, lines 6..8 collapsed, line 9 visible
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 12; i++) {
                if (i > 0) sb.append('\n');
                sb.append("line").append(i);
            }
            state.getContent().loadText(sb.toString());
            state.getDecorations().foldingRanges = Collections.singletonList(new FoldingRange(5, 8));
            state.getDecorations().collapsedStartLines.add(5);
            engine.rebuildVisualLayout();

            assertEquals(5, engine.visualRowOf(5));
            assertEquals(6, engine.visualRowOf(6));
            assertEquals(6, engine.visualRowOf(8));
            assertEquals(6, engine.visualRowOf(9));

            assertEquals(5, engine.visualRowToLogicalLine(5));
            assertEquals(9, engine.visualRowToLogicalLine(6));
            assertEquals(10, engine.visualRowToLogicalLine(7));
        }
    }

    @Test
    public void testVisualRowToLogicalLineHandlesNestedFoldsAndFoldEndingAtEof() {
        EditorState state = new EditorState();
        AppSettings settings = new AppSettings();
        settings.wordWrap = false;
        state.applySettings(settings);

        VisualLayoutEngine engine = new VisualLayoutEngine(state, createTestHost());
        engine.updateFontMetrics(20, 8f, 8f);

        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 9; i++) {
            if (i > 0) sb.append('\n');
            sb.append("line").append(i);
        }
        state.getContent().loadText(sb.toString());
        // Nested folds: outer 2..4, inner 3..4, and EOF fold 5..8
        state.getDecorations().foldingRanges = Arrays.asList(
                new FoldingRange(2, 4),
                new FoldingRange(3, 4),
                new FoldingRange(5, 8)
        );
        state.getDecorations().collapsedStartLines.add(2);
        state.getDecorations().collapsedStartLines.add(3);
        state.getDecorations().collapsedStartLines.add(5);
        engine.rebuildVisualLayout();

        assertEquals(2, engine.visualRowToLogicalLine(2));
        assertEquals(5, engine.visualRowToLogicalLine(3));
        // Visual row 4 is at/after EOF (lines 6..8 collapsed) -> resolves back to fold header 5
        assertEquals(5, engine.visualRowToLogicalLine(4));
    }

    private static VisualLayoutEngine.Host createTestHost() {
        return new VisualLayoutEngine.Host() {
            private final Paint p = new Paint();
            @Override public int getViewWidth() { return 400; }
            @Override public int getViewHeight() { return 400; }
            @Override public int getPaddingLeftPx() { return 0; }
            @Override public int getPaddingTopPx() { return 0; }
            @Override public int getPaddingRightPx() { return 0; }
            @Override public int getPaddingBottomPx() { return 0; }
            @Override public int getScrollXPx() { return 0; }
            @Override public int getScrollYPx() { return 0; }
            @Override public int getDisplayWidthPx() { return 400; }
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
    }
}
