package com.cocode.vcode.ide.views;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.cocode.vcode.ide.editor.ui.R;
import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
import com.cocode.vcode.ide.utils.FontManager;
import com.cocode.vcode.ide.views.editor.GutterDiffMarker;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Vertical line number gutter view for the code editor.
 * Draws line numbers aligned with the editor's visual lines and highlights the active line.
 */
public class LineNumberView extends View {

    private static final int DIVIDER_WIDTH_PX = 1;
    // Perf: reuse char buffer to avoid String alloc per line in draw loop
    private final char[] lineNumBuffer = new char[6];
    // Perf: reuse FontMetricsInt and Path to avoid allocation per frame in onDraw
    private static final GutterDiffMarker[] EMPTY_DIFF_MARKERS = new GutterDiffMarker[0];
    private final Paint.FontMetricsInt fontMetrics = new Paint.FontMetricsInt();
    private final Path foldChevronPath = new Path();
    private final Path diffDeletePath = new Path();
    private GutterDiffMarker[] diffMarkers = EMPTY_DIFF_MARKERS;
    private Paint diffBarPaint;
    private int colorDiffAdded;
    private int colorDiffModified;
    private int colorDiffDeleted;
    private final Map<Integer, FoldingRange> foldingStarts = new HashMap<>();
    private final Set<Integer> collapsedStartLines = new HashSet<>();
    private float density = 1f;
    private int touchSlop = 8;
    private float downX = 0f;
    private float downY = 0f;
    private boolean isPotentialFoldTap = false;
    private Paint numberPaint;
    private Paint foldChevronPaint;
    private Paint bgPaint;
    private Paint dividerPaint;
    private int gutterWidth = 0;
    private int lineHeightPx = 0;
    private float textSizePx = 0f;
    private CodeEditText editor;
    private int cursorOffset = 0;
    // Perf: cache color lookups (ContextCompat.getColor is not free)
    private int colorPrimary;
    private int colorSecondary;
    private int colorAccentPrimary;
    private int colorChevronExpanded;
    private boolean colorsLoaded = false;

    public LineNumberView(Context context) {
        super(context);
        init();
    }

    public LineNumberView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public LineNumberView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        density = getContext().getResources().getDisplayMetrics().density;
        touchSlop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
        bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        bgPaint.setColor(ContextCompat.getColor(getContext(), R.color.vcode_line_number_bg));

        textSizePx = spToPx(13);
        numberPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        numberPaint.setTextSize(textSizePx);
        numberPaint.setTextAlign(Paint.Align.RIGHT);

        foldChevronPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        foldChevronPaint.setStyle(Paint.Style.STROKE);
        foldChevronPaint.setStrokeCap(Paint.Cap.ROUND);
        foldChevronPaint.setStrokeJoin(Paint.Join.ROUND);
        foldChevronPaint.setStrokeWidth(1.5f * density);

        dividerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        dividerPaint.setColor(ContextCompat.getColor(getContext(), R.color.vcode_divider));
        dividerPaint.setStrokeWidth(DIVIDER_WIDTH_PX);

        diffBarPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        diffBarPaint.setStyle(Paint.Style.FILL);

        // Pre-load colors once — ContextCompat.getColor() is non-trivial
        colorPrimary = ContextCompat.getColor(getContext(), R.color.vcode_text_primary);
        colorSecondary = ContextCompat.getColor(getContext(), R.color.vcode_line_number_text);
        colorAccentPrimary = ContextCompat.getColor(getContext(), R.color.vcode_accent_primary);
        int textSecondary = ContextCompat.getColor(getContext(), R.color.vcode_text_secondary);
        colorChevronExpanded = (textSecondary & 0x00FFFFFF) | 0x8C000000;
        colorDiffAdded = (ContextCompat.getColor(getContext(), R.color.vcode_accent_success) & 0x00FFFFFF) | 0xDC000000;
        colorDiffModified = (colorAccentPrimary & 0x00FFFFFF) | 0xDC000000;
        colorDiffDeleted = (ContextCompat.getColor(getContext(), R.color.vcode_accent_error) & 0x00FFFFFF) | 0xDC000000;
        colorsLoaded = true;

        setClickable(true);
    }

    public void setCursorOffset(int cursorOffset) {
        if (this.cursorOffset != cursorOffset) {
            this.cursorOffset = cursorOffset;
            invalidate();
        }
    }

    /**
     * Replaces active Git gutter diff markers (must be sorted by {@code startLine}).
     */
    public void setDiffMarkers(@Nullable List<GutterDiffMarker> markers) {
        if (markers == null || markers.isEmpty()) {
            if (diffMarkers.length != 0) {
                diffMarkers = EMPTY_DIFF_MARKERS;
                invalidate();
            }
            return;
        }
        diffMarkers = markers.toArray(new GutterDiffMarker[0]);
        invalidate();
    }

    /**
     * Updates active folding ranges and collapsed line states.
     */
    public void setFoldingRanges(List<FoldingRange> ranges, Set<Integer> collapsed) {
        foldingStarts.clear();
        if (ranges != null) {
            for (FoldingRange fr : ranges) {
                if (fr != null && fr.endLine > fr.startLine) {
                    foldingStarts.put(fr.startLine, fr);
                }
            }
        }
        collapsedStartLines.clear();
        if (collapsed != null) {
            collapsedStartLines.addAll(collapsed);
        }
        invalidate();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (editor == null || foldingStarts.isEmpty()) {
            return super.onTouchEvent(event);
        }
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            float y = event.getY() + editor.getScrollY() - editor.getEditorPaddingTop();
            int lineH = this.lineHeightPx > 0 ? this.lineHeightPx : editor.getEditorLineHeight();
            if (lineH > 0) {
                int visualRow = (int) (y / lineH);
                int line = editor.visualRowToLogicalLine(visualRow);
                if (foldingStarts.containsKey(line)) {
                    downX = event.getX();
                    downY = event.getY();
                    isPotentialFoldTap = true;
                    return true;
                }
            }
            isPotentialFoldTap = false;
            return super.onTouchEvent(event);
        } else if (action == MotionEvent.ACTION_MOVE) {
            if (isPotentialFoldTap) {
                float dx = event.getX() - downX;
                float dy = event.getY() - downY;
                if (dx * dx + dy * dy > (float) touchSlop * touchSlop) {
                    isPotentialFoldTap = false;
                }
            }
            return isPotentialFoldTap || super.onTouchEvent(event);
        } else if (action == MotionEvent.ACTION_UP) {
            boolean shouldToggle = isPotentialFoldTap;
            isPotentialFoldTap = false;
            if (shouldToggle) {
                float dx = event.getX() - downX;
                float dy = event.getY() - downY;
                if (dx * dx + dy * dy <= (float) touchSlop * touchSlop) {
                    float y = event.getY() + editor.getScrollY() - editor.getEditorPaddingTop();
                    int lineH = this.lineHeightPx > 0 ? this.lineHeightPx : editor.getEditorLineHeight();
                    if (lineH > 0) {
                        int visualRow = (int) (y / lineH);
                        int line = editor.visualRowToLogicalLine(visualRow);
                        if (foldingStarts.containsKey(line)) {
                            editor.toggleFold(line);
                            return true;
                        }
                    }
                }
            }
        } else if (action == MotionEvent.ACTION_CANCEL) {
            isPotentialFoldTap = false;
        }
        return super.onTouchEvent(event);
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        if (editor == null) return;

        canvas.drawRect(0, 0, getWidth(), getHeight(), bgPaint);

        canvas.drawLine(getWidth() - DIVIDER_WIDTH_PX, 0,
                getWidth() - DIVIDER_WIDTH_PX, getHeight(), dividerPaint);

        int lineH = this.lineHeightPx > 0 ? this.lineHeightPx : editor.getEditorLineHeight();
        if (lineH <= 0) return;

        int scrollY = editor.getScrollY();
        int lineCount = editor.getLogicalLineCount();
        int firstVisualRow = scrollY / lineH;
        int lastVisualRow = (scrollY + getHeight()) / lineH + 1;
        int firstLine = editor.visualRowToLogicalLine(firstVisualRow);
        int lastLine = Math.min(lineCount - 1, editor.visualRowToLogicalLine(lastVisualRow) + 1);

        // Active line for highlighting — getCurrentLine() returns 1-indexed
        int activeLine = editor.getCurrentLine() - 1; // convert to 0-indexed

        float textX = getWidth() - DIVIDER_WIDTH_PX - dpToPx(4);

        // Obtain font metrics from numberPaint to align baseline exactly with editor text
        numberPaint.getFontMetricsInt(fontMetrics);
        int ascent = fontMetrics.ascent;

        int _colorPrimary = colorsLoaded ? colorPrimary : ContextCompat.getColor(getContext(), R.color.vcode_text_primary);
        int _colorSecondary = colorsLoaded ? colorSecondary : ContextCompat.getColor(getContext(), R.color.vcode_line_number_text);

        for (int i = firstLine; i <= lastLine; i++) {
            if (editor.isLineInsideCollapsedBlock(i)) {
                continue;
            }
            int visualRow = editor.getVisualRowStart(i);
            float y = editor.getEditorPaddingTop() + (visualRow * lineH) - ascent - scrollY;

            boolean isActive = (i == activeLine);
            numberPaint.setColor(isActive ? _colorPrimary : _colorSecondary);
            int s = fillLineNum(i + 1, lineNumBuffer);
            canvas.drawText(lineNumBuffer, s, lineNumBuffer.length - s, textX, y, numberPaint);

            if (foldingStarts.containsKey(i)) {
                boolean isCollapsed = collapsedStartLines.contains(i);
                foldChevronPaint.setColor(isCollapsed ? colorAccentPrimary : colorChevronExpanded);
                float cx = dpToPx(8);
                float cy = editor.getEditorPaddingTop() + (visualRow * lineH) - scrollY + lineH * 0.5f;
                float r = Math.min(dpToPx(3.5f), lineH * 0.18f);
                foldChevronPath.rewind();
                if (isCollapsed) {
                    foldChevronPath.moveTo(cx - r * 0.5f, cy - r);
                    foldChevronPath.lineTo(cx + r * 0.6f, cy);
                    foldChevronPath.lineTo(cx - r * 0.5f, cy + r);
                } else {
                    foldChevronPath.moveTo(cx - r, cy - r * 0.45f);
                    foldChevronPath.lineTo(cx, cy + r * 0.55f);
                    foldChevronPath.lineTo(cx + r, cy - r * 0.45f);
                }
                canvas.drawPath(foldChevronPath, foldChevronPaint);
            }
        }

        if (diffMarkers.length > 0) {
            drawDiffMarkers(canvas, firstLine, lastLine, lineH, scrollY);
        }
    }

    private void drawDiffMarkers(@NonNull Canvas canvas, int firstLine, int lastLine, int lineH, int scrollY) {
        float barWidth = dpToPx(2.5f);
        float right = getWidth() - DIVIDER_WIDTH_PX;
        float left = right - barWidth;
        float padTop = editor.getEditorPaddingTop();

        int idx = GutterDiffMarker.findFirstVisibleIndex(diffMarkers, firstLine);
        for (; idx < diffMarkers.length; idx++) {
            GutterDiffMarker m = diffMarkers[idx];
            if (m.startLine > lastLine) {
                break;
            }
            if (m.kind == GutterDiffMarker.Kind.DELETED) {
                if (editor.isLineInsideCollapsedBlock(m.startLine)) {
                    continue;
                }
                int row = editor.getVisualRowStart(m.startLine);
                float tickY = padTop + ((row + 1) * lineH) - scrollY;
                float tickHalfH = dpToPx(3.5f);
                float tickW = dpToPx(5f);
                diffDeletePath.rewind();
                diffDeletePath.moveTo(right - tickW, tickY - tickHalfH);
                diffDeletePath.lineTo(right, tickY);
                diffDeletePath.lineTo(right - tickW, tickY + tickHalfH);
                diffDeletePath.close();
                diffBarPaint.setColor(colorDiffDeleted);
                canvas.drawPath(diffDeletePath, diffBarPaint);
            } else {
                int drawStart = Math.max(m.startLine, firstLine);
                int drawEnd = Math.min(m.endLine, lastLine);
                int startRow = editor.getVisualRowStart(drawStart);
                int endRow = editor.getVisualRowStart(drawEnd);
                float top = padTop + (startRow * lineH) - scrollY;
                float bottom = padTop + ((endRow + 1) * lineH) - scrollY;
                diffBarPaint.setColor(m.kind == GutterDiffMarker.Kind.ADDED ? colorDiffAdded : colorDiffModified);
                canvas.drawRect(left, top, right, bottom, diffBarPaint);
            }
        }
    }

    /**
     * Binds this line number view to a CodeEditText instance.
     */
    public void bindEditor(CodeEditText editor) {
        this.editor = editor;
        if (editor != null) {
            Typeface editorTypeface = editor.getTypeface();
            if (editorTypeface == null) {
                editorTypeface = FontManager.getInstance().getCodeFont(getContext());
            }
            numberPaint.setTypeface(editorTypeface);
            float editorTextSize = editor.getTextSizePx();
            if (editorTextSize > 0f) {
                this.textSizePx = editorTextSize;
                numberPaint.setTextSize(editorTextSize);
            }
            if (editor.getEditorLineHeight() > 0) {
                this.lineHeightPx = editor.getEditorLineHeight();
            }
            editor.setLineNumberView(this);
            updateGutterWidth(editor.getLogicalLineCount());
        }
        invalidate();
    }

    /**
     * Writes an integer into a pre-allocated char[] from the right, returning the start index.
     * Avoids String.valueOf() + allocation per visible line in onDraw.
     */
    private int fillLineNum(int num, char[] buf) {
        int pos = buf.length;
        do {
            buf[--pos] = (char) ('0' + (num % 10));
            num /= 10;
        } while (num > 0);
        return pos;
    }

    public void setLineCount() {
    }

    public void setScrollY(int scrollY) {
        invalidate();
    }

    public void setLineHeight() {
        if (editor != null) {
            setLineHeight(editor.getEditorLineHeight());
        }
    }

    /**
     * Updates the gutter row pitch in pixels to keep line numbers aligned with editor lines.
     */
    public void setLineHeight(int lineHeightPx) {
        if (lineHeightPx > 0 && this.lineHeightPx != lineHeightPx) {
            this.lineHeightPx = lineHeightPx;
            invalidate();
        }
    }

    /**
     * Updates the gutter numeral size (and proportionally scales fold chevrons) to match the editor paint.
     */
    public void setTextSize(float textSizePx) {
        if (textSizePx <= 0f) {
            return;
        }
        if (Math.abs(this.textSizePx - textSizePx) > 0.01f) {
            this.textSizePx = textSizePx;
            numberPaint.setTextSize(textSizePx);
            if (editor != null) {
                updateGutterWidth(editor.getLogicalLineCount());
            }
            invalidate();
        }
    }

    /**
     * Applies the editor code font typeface to gutter numerals and fold indicators.
     */
    public void setTypeface(@Nullable Typeface typeface) {
        if (typeface != null) {
            numberPaint.setTypeface(typeface);
            if (editor != null) {
                updateGutterWidth(editor.getLogicalLineCount());
            }
            invalidate();
        }
    }

    public int getLineHeightPx() {
        return lineHeightPx > 0 ? lineHeightPx : (editor != null ? editor.getEditorLineHeight() : 0);
    }

    public float getTextSizePx() {
        return numberPaint.getTextSize();
    }

    @Nullable
    public Typeface getTypeface() {
        return numberPaint.getTypeface();
    }

    /**
     * Updates the gutter width based on the total line count to accommodate the number of digits.
     */
    public void updateGutterWidth(int maxLines) {
        int digits = String.valueOf(maxLines).length();
        digits = Math.max(digits, 2); // Enforce a minimum 2-digit column width

        int extraChevronSpace = (int) dpToPx(14);
        int newGutterWidth = (int) (numberPaint.measureText("0") * digits + dpToPx(8) * 2 + extraChevronSpace + DIVIDER_WIDTH_PX);

        if (gutterWidth != newGutterWidth) {
            gutterWidth = newGutterWidth;
            requestLayout();
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = gutterWidth > 0 ? gutterWidth : (int) dpToPx(40);
        setMeasuredDimension(w, MeasureSpec.getSize(heightMeasureSpec));
    }

    private float dpToPx(float dp) {
        return dp * density;
    }

    private float spToPx(float sp) {
        return sp * getContext().getResources().getDisplayMetrics().scaledDensity;
    }
}