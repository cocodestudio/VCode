package com.cocode.vcode.ide.views;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.cocode.vcode.ide.editor.ui.R;
import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
import com.cocode.vcode.ide.utils.FontManager;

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
    private static final String CHEVRON_COLLAPSED = "▶";
    private static final String CHEVRON_EXPANDED = "▼";
    // Perf: reuse char buffer to avoid String alloc per line in draw loop
    private final char[] lineNumBuffer = new char[6];
    // Perf: reuse FontMetricsInt to avoid allocation per frame in onDraw
    private final Paint.FontMetricsInt fontMetrics = new Paint.FontMetricsInt();
    private final Map<Integer, FoldingRange> foldingStarts = new HashMap<>();
    private final Set<Integer> collapsedStartLines = new HashSet<>();
    private float density = 1f;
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
        bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        bgPaint.setColor(ContextCompat.getColor(getContext(), R.color.vcode_line_number_bg));

        textSizePx = spToPx(13);
        numberPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        numberPaint.setTextSize(textSizePx);
        numberPaint.setTextAlign(Paint.Align.RIGHT);

        foldChevronPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        foldChevronPaint.setTextSize(spToPx(11));
        foldChevronPaint.setTextAlign(Paint.Align.LEFT);

        dividerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        dividerPaint.setColor(ContextCompat.getColor(getContext(), R.color.vcode_divider));
        dividerPaint.setStrokeWidth(DIVIDER_WIDTH_PX);

        // Pre-load colors once — ContextCompat.getColor() is non-trivial
        colorPrimary = ContextCompat.getColor(getContext(), R.color.vcode_text_primary);
        colorSecondary = ContextCompat.getColor(getContext(), R.color.vcode_line_number_text);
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
    public boolean onTouchEvent(android.view.MotionEvent event) {
        if (editor == null || foldingStarts.isEmpty()) {
            return super.onTouchEvent(event);
        }
        int action = event.getAction();
        if (action == android.view.MotionEvent.ACTION_DOWN) {
            float y = event.getY() + editor.getScrollY() - editor.getEditorPaddingTop();
            int lineH = this.lineHeightPx > 0 ? this.lineHeightPx : editor.getEditorLineHeight();
            if (lineH > 0) {
                int visualRow = (int) (y / lineH);
                int line = editor.visualRowToLogicalLine(visualRow);
                if (foldingStarts.containsKey(line)) {
                    return true; // Consume ACTION_DOWN so ACTION_UP will be received
                }
            }
            return super.onTouchEvent(event);
        } else if (action == android.view.MotionEvent.ACTION_UP) {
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
                foldChevronPaint.setColor(isActive ? _colorPrimary : _colorSecondary);
                float chevronX = dpToPx(3);
                canvas.drawText(isCollapsed ? CHEVRON_COLLAPSED : CHEVRON_EXPANDED, chevronX, y, foldChevronPaint);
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
            foldChevronPaint.setTypeface(editorTypeface);
            float editorTextSize = editor.getTextSizePx();
            if (editorTextSize > 0f) {
                this.textSizePx = editorTextSize;
                numberPaint.setTextSize(editorTextSize);
                foldChevronPaint.setTextSize(Math.max(spToPx(8), editorTextSize * 0.85f));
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
            foldChevronPaint.setTextSize(Math.max(spToPx(8), textSizePx * 0.85f));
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
            foldChevronPaint.setTypeface(typeface);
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

        int extraChevronSpace = (int) dpToPx(12);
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