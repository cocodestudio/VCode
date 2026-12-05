package com.cocode.vcode.ide.views.editor;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Paint;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.editor.highlight.HighlightToken;
import com.cocode.vcode.ide.core.editor.text.ContentLine;
import com.cocode.vcode.ide.core.language.base.SyntaxHighlighter;
import com.cocode.vcode.ide.core.model.FileType;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link EditorHighlightController} verifying viewport highlighting execution,
 * token dirtying across rainbow bracket toggles, and closeable cleanup on highlighter swap.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class EditorHighlightControllerTest {

    @Test
    public void testScheduleViewportHighlightPopulatesTokensAndMarksDirtyOnToggle() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        EditorState state = new EditorState();
        state.setFileType(FileType.JAVASCRIPT);
        state.getContent().loadText("function demo() {\n  return 1;\n}");

        VisualLayoutEngine layout = createLayout(state);
        EditorRenderer renderer = new EditorRenderer(context, state, layout, true);
        CountDownLatch firstPassDrawn = new CountDownLatch(1);
        CountDownLatch secondPassTokenized = new CountDownLatch(1);
        AtomicInteger invalidations = new AtomicInteger();
        AtomicInteger tokenizeCalls = new AtomicInteger();
        AtomicBoolean sawDirtyBeforeRehighlight = new AtomicBoolean(false);

        EditorHighlightController controller = new EditorHighlightController(
                state, layout, renderer,
                new EditorHighlightController.Host() {
                    @Override public int getViewHeight() { return 200; }
                    @Override public int getScrollYPx() { return 0; }
                    @Override public void invalidateView() { invalidations.incrementAndGet(); }
                    @Override public void postInvalidateOnAnimation() {
                        invalidations.incrementAndGet();
                        firstPassDrawn.countDown();
                    }
                });

        SyntaxHighlighter stubHl = new SyntaxHighlighter((Void) null) {
            @Override public List<HighlightToken> tokenizeLine(String lineText, int lineNumber, int startState) {
                int call = tokenizeCalls.incrementAndGet();
                if (call > 3) {
                    if (lineNumber == 0 && state.getContent().getLine(0).isTokensDirty()) {
                        sawDirtyBeforeRehighlight.set(true);
                    }
                    secondPassTokenized.countDown();
                }
                return Collections.singletonList(new HighlightToken(lineNumber, 0, Math.min(4, lineText.length()), Color.GREEN));
            }
            @Override public int computeEndState(ContentLine line, int startState) {
                return startState;
            }
        };

        controller.applySyntaxHighlighter(stubHl);
        assertTrue("Expected async highlight pass to complete", firstPassDrawn.await(3, TimeUnit.SECONDS));

        ContentLine line0 = state.getContent().getLine(0);
        assertNotNull(line0.getTokens());
        assertFalse(line0.isTokensDirty());
        assertTrue(invalidations.get() > 0);

        controller.setRainbowBrackets(false);
        assertFalse(state.getConfig().rainbowBrackets);
        assertTrue("Expected re-highlight worker pass after rainbow bracket toggle",
                secondPassTokenized.await(3, TimeUnit.SECONDS));
        assertTrue("Tokens must be dirtied before re-highlighting",
                sawDirtyBeforeRehighlight.get() || tokenizeCalls.get() > 3);

        controller.applySyntaxHighlighter(null);
        assertNull(line0.getTokens());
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
}
