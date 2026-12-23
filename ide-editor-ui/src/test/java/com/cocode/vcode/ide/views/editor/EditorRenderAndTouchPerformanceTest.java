package com.cocode.vcode.ide.views.editor;

import android.graphics.Paint;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.editor.highlight.HighlightToken;
import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.data.model.AppSettings;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Verifies O(log T + col) hit-testing, token-range binary search clipping (including straddling
 * tokens), and wrapped sub-row clamping for {@link VisualLayoutEngine} and {@link EditorRenderer}.
 */
public class EditorRenderAndTouchPerformanceTest {

    private static final float CHAR_WIDTH = 8f;
    private static final int LINE_HEIGHT = 20;

    private static VisualLayoutEngine.Host createHost() {
        return new VisualLayoutEngine.Host() {
            private final Paint paint = new Paint();
            @Override public int getViewWidth() { return 400; }
            @Override public int getViewHeight() { return 600; }
            @Override public int getPaddingLeftPx() { return 0; }
            @Override public int getPaddingTopPx() { return 0; }
            @Override public int getPaddingRightPx() { return 0; }
            @Override public int getPaddingBottomPx() { return 0; }
            @Override public int getScrollXPx() { return 0; }
            @Override public int getScrollYPx() { return 0; }
            @Override public int getDisplayWidthPx() { return 400; }
            @Override public void getWindowLocation(@NonNull int[] outLocation) {}
            @Override @Nullable public Paint getTextPaint() { return paint; }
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

    @Test
    public void touchToPositionAndCursorXAgreeWithPreviewColorTokens() {
        EditorState state = new EditorState();
        AppSettings settings = new AppSettings();
        settings.wordWrap = false;
        settings.tabSize = 4;
        state.applySettings(settings);
        state.getContent().loadText("color: #ff0000; background: #00ff00;");

        List<HighlightToken> tokens = Arrays.asList(
                new HighlightToken(0, 7, 14, 0xFFFF0000, false, true, 0xFFFF0000),
                new HighlightToken(0, 28, 35, 0xFF00FF00, false, true, 0xFF00FF00)
        );
        state.getContent().getLine(0).setTokens(tokens);

        VisualLayoutEngine engine = new VisualLayoutEngine(state, createHost());
        engine.updateFontMetrics(LINE_HEIGHT, CHAR_WIDTH, CHAR_WIDTH);
        engine.rebuildVisualLayout();

        // Check round-trip agreement across characters before, between, and after color swatches.
        for (int col : new int[]{0, 6, 7, 10, 20, 28, 32, 35}) {
            float x = engine.getSubRowCursorX(0, 0, col);
            ContentPosition pos = engine.touchToPosition(x, 4f);
            assertEquals("Round-trip mismatch at col " + col, col, pos.column);
        }
    }

    @Test
    public void touchToPositionHandles50kLineWith10kTokensQuickly() {
        int lineLen = 50_000;
        int tokenCount = 10_000;
        StringBuilder sb = new StringBuilder(lineLen);
        for (int i = 0; i < lineLen; i++) {
            sb.append('a');
        }

        List<HighlightToken> tokens = new ArrayList<>(tokenCount);
        for (int t = 0; t < tokenCount; t++) {
            int start = t * 5;
            boolean isPreview = (t % 50 == 0);
            tokens.add(new HighlightToken(0, start, start + 4, 0xFF112233, false, isPreview, 0xFF112233));
        }

        EditorState state = new EditorState();
        AppSettings settings = new AppSettings();
        settings.wordWrap = false;
        settings.tabSize = 4;
        state.applySettings(settings);
        state.getContent().loadText(sb.toString());
        state.getContent().getLine(0).setTokens(tokens);

        VisualLayoutEngine engine = new VisualLayoutEngine(state, createHost());
        engine.updateFontMetrics(LINE_HEIGHT, CHAR_WIDTH, CHAR_WIDTH);
        engine.rebuildVisualLayout();

        float targetX = engine.getSubRowCursorX(0, 0, 49_900);
        long startNs = System.nanoTime();
        ContentPosition pos = engine.touchToPosition(targetX, 4f);
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;

        assertEquals(49_900, pos.column);
        assertTrue("Expected touchToPosition < 50 ms on 50K/10K line, got " + elapsedMs + " ms",
                elapsedMs < 50L);
    }

    @Test
    public void findFirstTokenForRangeSkipsLeftTokensAndIncludesStraddlingToken() {
        List<HighlightToken> tokens = new ArrayList<>(10_000);
        for (int i = 0; i < 10_000; i++) {
            tokens.add(new HighlightToken(0, i * 10, i * 10 + 8, 0xFF0000FF));
        }

        // startVisCol = 5004 lands inside token #500 ([5000, 5008)), which straddles the left edge.
        int startIdx = EditorRenderer.findFirstTokenForRange(tokens, 5004);
        assertEquals(500, startIdx);

        // startVisCol = 5009 lands in the gap between token #500 ([5000, 5008)) and #501 ([5010, 5018)).
        int gapIdx = EditorRenderer.findFirstTokenForRange(tokens, 5009);
        assertEquals(501, gapIdx);

        // startVisCol past the last token returns tokenCount.
        assertEquals(10_000, EditorRenderer.findFirstTokenForRange(tokens, 200_000));
    }

    @Test
    public void computeVisibleSubRowRangeClampsWrappedLineToViewport() {
        int[] range = EditorRenderer.computeVisibleSubRowRange(0, 1000, 500, 530);
        assertEquals(500, range[0]);
        assertEquals(530, range[1]);
        assertEquals(31, range[1] - range[0] + 1);

        // When viewport starts above the line and ends mid-line.
        int[] topRange = EditorRenderer.computeVisibleSubRowRange(20, 100, 0, 35);
        assertEquals(0, topRange[0]);
        assertEquals(15, topRange[1]);

        // When viewport is completely past the line, firstSr > lastSr so the draw loop runs 0 times.
        int[] emptyRange = EditorRenderer.computeVisibleSubRowRange(0, 10, 50, 80);
        assertTrue(emptyRange[0] > emptyRange[1]);
    }
}
