package com.cocode.vcode.ide.views.editor;

import android.graphics.Paint;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.data.model.AppSettings;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class VisualLayoutNonAsciiTest {

    @Test
    public void asciiFastPath_matchesExactCharWidthWithTabs() {
        EditorState state = new EditorState();
        AppSettings settings = new AppSettings();
        settings.tabSize = 4;
        settings.wordWrap = false;
        state.applySettings(settings);
        state.getContent().loadText("\tabcd");

        VisualLayoutEngine engine = new VisualLayoutEngine(state, createHost(new Paint()));
        engine.updateFontMetrics(20, 8f, 8f);
        engine.rebuildVisualLayout();

        assertEquals(32f, engine.getCursorX(0, 1), 0.01f);
        assertEquals(48f, engine.getCursorX(0, 3), 0.01f);
        assertEquals(new ContentPosition(0, 3), engine.touchToPosition(48f, 5f));
    }

    @Test
    public void nonAsciiLine_touchToPositionAndGetCursorXRoundTripWithoutSplittingSurrogates() {
        EditorState state = new EditorState();
        AppSettings settings = new AppSettings();
        settings.wordWrap = false;
        state.applySettings(settings);

        String line = "a\uD83D\uDE00\u4E2D\u0928\u092E\u0938\u094D\u0924\u0947b"; // a + 😀 + 中 + नमस्ते + b
        state.getContent().loadText(line);

        Paint paint = new Paint() {
            @Override
            public float getRunAdvance(CharSequence text, int start, int end, int contextStart, int contextEnd, boolean isRtl, int offset) {
                float sum = 0f;
                int i = start;
                while (i < offset && i < end) {
                    int cp = Character.codePointAt(text, i);
                    sum += cp > 0x7F ? 16f : 8f;
                    i += Character.charCount(cp);
                }
                return sum;
            }
        };

        VisualLayoutEngine engine = new VisualLayoutEngine(state, createHost(paint));
        engine.updateFontMetrics(20, 8f, 8f);
        engine.rebuildVisualLayout();

        // Tapping right half of emoji (a=8, emoji=[8..24], right half at x=18) places caret AFTER emoji (col 3).
        ContentPosition afterEmoji = engine.touchToPosition(18f, 5f);
        assertEquals(3, afterEmoji.column);
        assertFalse(Character.isLowSurrogate(line.charAt(afterEmoji.column)));

        // Tapping left half of emoji (x=12) places caret BEFORE emoji (col 1).
        ContentPosition beforeEmoji = engine.touchToPosition(12f, 5f);
        assertEquals(1, beforeEmoji.column);

        // Cursor X matches getRunAdvance: a (8) + 😀 (16) = 24.
        assertEquals(24f, engine.getCursorX(0, 3), 0.01f);
        // After 中 (24 + 16 = 40)
        assertEquals(40f, engine.getCursorX(0, 4), 0.01f);
        assertTrue(engine.getCursorX(0, line.length()) > engine.getCursorX(0, 4));
    }

    private static VisualLayoutEngine.Host createHost(@NonNull Paint paint) {
        return new VisualLayoutEngine.Host() {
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
