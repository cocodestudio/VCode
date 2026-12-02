package com.cocode.vcode.ide.views.editor;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.editor.highlight.HighlightToken;
import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.model.SearchResult;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;

/**
 * Unit tests for {@link EditorRenderer} verifying stateless rendering, pre-allocated static wave
 * path reuse, safe clamping of oversized token ranges, and zero mutation of {@link EditorState}.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class EditorRendererTest {

    @Test
    public void testDrawPreservesEditorStateAndClampsOversizedTokens() {
        Context context = RuntimeEnvironment.getApplication();
        EditorState state = new EditorState();
        state.getContent().loadText("const foo = 'bar';\n\tconst baz = 42;\nfolded line");
        state.setCursor(new ContentPosition(0, 6));
        state.setSelectionAnchor(new ContentPosition(0, 0));
        state.getDecorations().searchDecorations = Collections.singletonList(new SearchResult(6, 9, 1, 7));
        state.getDecorations().searchActiveIndex = 0;
        state.getDecorations().bracketMatchOpen = new ContentPosition(0, 12);
        state.getDecorations().bracketMatchClose = new ContentPosition(0, 16);
        state.getDecorations().currentProblems = Collections.singletonList(
                new Problem(null, 1, 7, 3, "Unused", Problem.Severity.WARNING, "WARN")
        );
        state.getDecorations().foldingRanges = Collections.singletonList(new FoldingRange(1, 2));
        state.getDecorations().collapsedStartLines.add(1);
        state.updateLineCollapsedMask(state.getContent().lineCount());

        // Oversized token extending beyond line length should clamp safely without crashing or bleeding.
        state.getContent().getLine(0).setTokens(Arrays.asList(
                new HighlightToken(0, 0, 5, Color.BLUE, false),
                new HighlightToken(0, 6, 999, Color.MAGENTA, true)
        ));

        VisualLayoutEngine layout = createLayoutEngine(state);
        EditorRenderer renderer = new EditorRenderer(context, state, layout, true);
        Path initialWave = renderer.getStaticWavePath();
        assertNotNull(initialWave);
        assertFalse(initialWave.isEmpty());

        long versionBefore = state.getContent().getVersion();
        Bitmap bitmap = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);

        renderer.draw(canvas, 0, 0, 400, 200, 0f, 0f, true, 5f);
        renderer.draw(canvas, 0, 0, 400, 200, 0f, 0f, true, 5f);

        assertSame(initialWave, renderer.getStaticWavePath());
        assertEquals(versionBefore, state.getContent().getVersion());
        assertEquals(new ContentPosition(0, 6), state.getCursor());
        assertEquals(new ContentPosition(0, 0), state.getSelectionAnchor());

        // Collapsed fold on line 1 records hit-testable pill bounds at row 1 (y ~ lineHeightPx * 1.5)
        float pillY = renderer.getLineHeightPx() * 1.5f;
        float line1EndX = layout.getCursorX(1, state.getContent().lineLength(1));
        assertEquals(1, renderer.findFoldPillAt(line1EndX + 10f, pillY, 6f));
        assertEquals(-1, renderer.findFoldPillAt(0f, 0f, 0f));
    }

    private static VisualLayoutEngine createLayoutEngine(@NonNull EditorState state) {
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
            @Override public void getWindowLocation(@NonNull int[] outLocation) {
                outLocation[0] = 0;
                outLocation[1] = 0;
            }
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
}
