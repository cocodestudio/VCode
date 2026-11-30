package com.cocode.vcode.ide.views;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.view.View;

import androidx.annotation.NonNull;

import com.cocode.vcode.ide.core.model.Problem;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Verifies that {@link CodeEditText} pre-allocates a static 40px wave {@link Path} at view
 * initialization and tiles it during {@link CodeEditText#onDraw(Canvas)} using canvas
 * save/translate/drawPath/restore without per-frame path allocation or {@code Math.sin()} work.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class CodeEditTextWaveDrawingTest {

    private CodeEditText editor;

    @Before
    public void setUp() {
        Context context = RuntimeEnvironment.getApplication();
        editor = new CodeEditText(context, true);
    }

    @Test
    public void testStaticWavePathPreAllocatedAndImmutableAcrossDraws() {
        Path wavePath = editor.getStaticWavePathForTest();
        assertNotNull("Pre-allocated staticWavePath must be constructed on init", wavePath);
        assertFalse("Pre-allocated staticWavePath must contain Bézier segments", wavePath.isEmpty());

        // PathMeasure sanity check: staticWavePath represents a 40px horizontal wave segment
        PathMeasure pm = new PathMeasure(wavePath, false);
        assertTrue("Expected non-zero wave contour length", pm.getLength() >= 40f);

        String sample = "const longIdentifierThatSpansManyWaveSegmentsForTesting = 1234567890;\n"
                + "const wrappedProblemLine = anotherVeryLongVariableNameUsedForWrappingWaveChecks;";
        editor.getContent().loadText(sample);
        editor.setShowSquigglyLines(true);

        Problem errorProblem = new Problem(null, 1, 7, 50, "Syntax error", Problem.Severity.ERROR, "SYNTAX_ERROR");
        Problem warningProblem = new Problem(null, 2, 7, 30, "Semantic warning", Problem.Severity.WARNING, "WARN");
        editor.applyDiagnostics(Arrays.asList(errorProblem, warningProblem));

        editor.getTextDecorationManager().addDecoration(new TextDecoration(
                "dec-wave-1",
                TextDecoration.Type.SQUIGGLY_UNDERLINE,
                0,
                1,
                0,
                12,
                Color.RED,
                "tip",
                "diag"
        ));

        editor.measure(
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY)
        );
        editor.layout(0, 0, 800, 600);

        RecordingCanvas canvas = new RecordingCanvas();
        editor.onDraw(canvas);

        assertTrue("Expected save() calls during wave tiling", canvas.saveCount >= 2);
        assertEquals("Canvas save/restore calls must stay balanced", canvas.saveCount, canvas.restoreCount);
        assertTrue("Expected clipRect() calls around wave ranges", canvas.clipRectCount >= 1);
        assertTrue("Expected translate() calls while tiling wave segments", canvas.translateXs.size() >= 1);
        assertFalse("Expected at least one drawPath() call for wave underlines", canvas.drawnPaths.isEmpty());
        for (Path drawn : canvas.drawnPaths) {
            assertSame("Every wave drawPath() call must reuse the pre-allocated staticWavePath instance",
                    wavePath, drawn);
        }

        // Drawing never populates legacy per-problem Path caches
        assertNull(errorProblem.getCachedPath());
        assertNull(warningProblem.getCachedPath());
        assertSame(wavePath, editor.getStaticWavePathForTest());
    }

    @Test
    public void testWordWrapSubRowsTileSamePreAllocatedWavePath() {
        Path wavePath = editor.getStaticWavePathForTest();
        String longLine = "const wrappedProblemIdentifierSpanningMultipleVisualSubRowsInSmallViewport = 42;";
        editor.getContent().loadText(longLine);
        editor.setShowSquigglyLines(true);
        editor.setWordWrap(true);

        Problem spanningProblem = new Problem(null, 1, 7, 65, "Wrapped error", Problem.Severity.ERROR, "ERR");
        editor.applyDiagnostics(Arrays.asList(spanningProblem));

        editor.measure(
                View.MeasureSpec.makeMeasureSpec(160, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY)
        );
        editor.layout(0, 0, 160, 400);

        RecordingCanvas canvas = new RecordingCanvas();
        editor.onDraw(canvas);

        // Multiple wrapped sub-rows must invoke drawPath multiple times with the exact same Path instance
        assertTrue("Expected multiple drawPath() calls across wrapped sub-rows", canvas.drawnPaths.size() >= 2);
        for (Path drawn : canvas.drawnPaths) {
            assertSame(wavePath, drawn);
        }
        assertEquals(canvas.saveCount, canvas.restoreCount);
        assertNull(spanningProblem.getCachedPath());
    }

    private static final class RecordingCanvas extends Canvas {
        int saveCount;
        int restoreCount;
        int clipRectCount;
        final List<Float> translateXs = new ArrayList<>();
        final List<Float> translateYs = new ArrayList<>();
        final List<Path> drawnPaths = new ArrayList<>();

        @Override
        public int save() {
            saveCount++;
            return super.save();
        }

        @Override
        public void restore() {
            restoreCount++;
            super.restore();
        }

        @Override
        public boolean clipRect(float left, float top, float right, float bottom) {
            clipRectCount++;
            return super.clipRect(left, top, right, bottom);
        }

        @Override
        public void translate(float dx, float dy) {
            translateXs.add(dx);
            translateYs.add(dy);
            super.translate(dx, dy);
        }

        @Override
        public void drawPath(@NonNull Path path, @NonNull Paint paint) {
            drawnPaths.add(path);
            super.drawPath(path, paint);
        }
    }
}

