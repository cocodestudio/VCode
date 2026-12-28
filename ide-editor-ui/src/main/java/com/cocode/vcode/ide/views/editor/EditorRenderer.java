package com.cocode.vcode.ide.views.editor;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.Typeface;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.cocode.vcode.ide.editor.ui.R;
import com.cocode.vcode.ide.core.editor.highlight.GradientPreview;
import com.cocode.vcode.ide.core.editor.highlight.HighlightToken;
import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentLine;
import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.model.SearchResult;
import com.cocode.vcode.ide.core.snippet.SnippetSession;
import com.cocode.vcode.ide.utils.FontManager;
import com.cocode.vcode.ide.views.TextDecoration;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Stateless Canvas renderer for editor text, decorations, diagnostics, snippet ranges, cursor,
 * and selection handles.
 *
 * <p>All paints, wave paths, snippet highlight rectangles, and line scratch arrays are
 * pre-allocated during initialization so {@link #draw} performs zero heap allocations per frame
 * and never mutates {@link EditorState}.
 */
public final class EditorRenderer {

    private static final float WAVE_SEGMENT_WIDTH = 40f;
    private static final float WAVE_AMPLITUDE = 4f;
    private static final String DEFAULT_FOLD_PILL_LABEL = "\u22EF";
    private static final GutterDiffMarker.ConflictHighlightRange[] EMPTY_CONFLICT_RANGES =
            new GutterDiffMarker.ConflictHighlightRange[0];

    private final EditorState state;
    private final VisualLayoutEngine layout;

    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lineHighlightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cursorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint selectionPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint diagnosticPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint searchMatchPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint searchActivePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bracketHighlightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tabstopHighlightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mirrorHighlightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint reusableBgDecorationPaint = new Paint();
    private final Paint reusableGenericDecorationPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint foldLineBgPaint = new Paint();
    private final Paint foldPillBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint foldPillBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint foldPillTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint foldPillDotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint conflictBgPaint = new Paint();
    private GutterDiffMarker.ConflictHighlightRange[] conflictRanges = EMPTY_CONFLICT_RANGES;
    private int conflictCurrentTint;
    private int conflictCurrentHeaderTint;
    private int conflictIncomingTint;
    private int conflictIncomingHeaderTint;

    private final Path staticWavePath = new Path();
    private final Path teardropPath = new Path();
    private final RectF teardropCircleRect = new RectF();
    private final RectF snippetHighlightRect = new RectF();
    private final RectF foldPillRect = new RectF();
    private final Paint.FontMetricsInt foldPillFm = new Paint.FontMetricsInt();
    private final Matrix reusableGradientMatrix = new Matrix();
    private final ContentPosition reusableSnippetStartPos = new ContentPosition(0, 0);
    private final ContentPosition reusableSnippetEndPos = new ContentPosition(0, 0);
    private final ContentPosition reusableSearchStartPos = new ContentPosition(0, 0);
    private final ContentPosition reusableSearchEndPos = new ContentPosition(0, 0);

    private float density = 1f;
    private float charWidth = 8f;
    private float spaceWidth = 8f;
    private int lineHeightPx = 20;
    private float snippetHighlightCornerRadius = 3f;
    private int drawVisualCol = 0;

    private int defaultTextColor;
    private int cachedErrorColor;
    private int cachedWarningColor;
    private int cachedInfoColor;
    private int cachedBracketHighlightColor;
    private int foldPillBorderDefaultColor;
    private volatile int[] rainbowColors;

    private int[] hitPillStartLines = new int[64];
    private float[] hitPillBounds = new float[64 * 4];
    private int hitPillCount = 0;

    private int[] colorBuffer = new int[1024];
    private boolean[] underlineBuffer = new boolean[1024];
    private boolean[] unnecessaryBuffer = new boolean[1024];
    private boolean[] deprecatedBuffer = new boolean[1024];
    private boolean[] previewBuffer = new boolean[1024];
    private int[] previewColorBuffer = new int[1024];
    private GradientPreview[] previewGradientBuffer = new GradientPreview[1024];
    private char[] lineBuffer = new char[1024];

    public EditorRenderer(@NonNull Context context,
                          @NonNull EditorState state,
                          @NonNull VisualLayoutEngine layout,
                          boolean headless) {
        this.state = state;
        this.layout = layout;
        this.diagnosticPaint.setStyle(Paint.Style.STROKE);
        this.diagnosticPaint.setStrokeWidth(3f);

        initWavePath();

        if (headless) {
            this.textPaint.setTextSize(14f);
            this.foldPillTextPaint.setTextSize(11f);
            this.foldPillBorderPaint.setStyle(Paint.Style.STROKE);
            this.foldPillBorderPaint.setStrokeWidth(1f);
            this.layout.updateFontMetrics(this.lineHeightPx, this.charWidth, this.spaceWidth);
            return;
        }

        this.density = context.getResources().getDisplayMetrics().density;
        Typeface codeFont = FontManager.getInstance().getCodeFont(context);
        Typeface pillFont = FontManager.getInstance().getUiMedium(context);
        this.defaultTextColor = ContextCompat.getColor(context, R.color.vcode_text_primary);
        this.textPaint.setColor(this.defaultTextColor);
        this.foldPillTextPaint.setTypeface(pillFont);
        this.foldPillTextPaint.setColor(ContextCompat.getColor(context, R.color.vcode_fold_pill_text));
        applyFontMetrics(context, 14f, codeFont);

        initFillPaint(context, this.lineHighlightPaint, R.color.vcode_active_line_highlight);
        initFillPaint(context, this.selectionPaint, R.color.vcode_selection_color);
        initFillPaint(context, this.handlePaint, R.color.vcode_accent_primary);
        initFillPaint(context, this.searchMatchPaint, R.color.vcode_search_match_bg);
        initFillPaint(context, this.searchActivePaint, R.color.vcode_search_active_bg);
        initFillPaint(context, this.foldLineBgPaint, R.color.vcode_fold_line_bg);
        initFillPaint(context, this.foldPillBgPaint, R.color.vcode_fold_pill_bg);
        this.foldPillBorderDefaultColor = ContextCompat.getColor(context, R.color.vcode_fold_pill_border);
        this.foldPillBorderPaint.setStyle(Paint.Style.STROKE);
        this.foldPillBorderPaint.setStrokeWidth(1f * this.density);
        this.foldPillBorderPaint.setColor(this.foldPillBorderDefaultColor);
        this.foldPillDotPaint.setStyle(Paint.Style.FILL);

        this.cursorPaint.setColor(ContextCompat.getColor(context, R.color.vcode_accent_primary));
        this.cursorPaint.setStrokeWidth(2f * this.density);
        this.cursorPaint.setStyle(Paint.Style.STROKE);

        this.cachedErrorColor = ContextCompat.getColor(context, R.color.vcode_accent_error);
        this.cachedWarningColor = ContextCompat.getColor(context, R.color.vcode_accent_warning);
        this.cachedInfoColor = ContextCompat.getColor(context, R.color.vcode_accent_primary);
        this.cachedBracketHighlightColor = ContextCompat.getColor(context, R.color.vcode_bracket_match_bg);
        int successColor = ContextCompat.getColor(context, R.color.vcode_accent_success);
        this.conflictCurrentTint = (successColor & 0x00FFFFFF) | 0x1A000000;
        this.conflictCurrentHeaderTint = (successColor & 0x00FFFFFF) | 0x2E000000;
        this.conflictIncomingTint = (this.cachedInfoColor & 0x00FFFFFF) | 0x1A000000;
        this.conflictIncomingHeaderTint = (this.cachedInfoColor & 0x00FFFFFF) | 0x2E000000;
        this.conflictBgPaint.setStyle(Paint.Style.FILL);
        this.rainbowColors = new int[]{
                ContextCompat.getColor(context, R.color.vcode_rainbow_1),
                ContextCompat.getColor(context, R.color.vcode_rainbow_2),
                ContextCompat.getColor(context, R.color.vcode_rainbow_3),
                ContextCompat.getColor(context, R.color.vcode_rainbow_4)
        };

        this.bracketHighlightPaint.setStyle(Paint.Style.STROKE);
        this.bracketHighlightPaint.setStrokeWidth(3f);

        this.tabstopHighlightPaint.setStyle(Paint.Style.STROKE);
        this.tabstopHighlightPaint.setStrokeWidth(1.5f * this.density);
        this.tabstopHighlightPaint.setColor(ContextCompat.getColor(context, R.color.vcode_snippet_tabstop_active));

        this.mirrorHighlightPaint.setStyle(Paint.Style.STROKE);
        this.mirrorHighlightPaint.setStrokeWidth(1.5f * this.density);
        this.mirrorHighlightPaint.setPathEffect(new DashPathEffect(new float[]{3f * this.density, 3f * this.density}, 0));
        this.mirrorHighlightPaint.setColor(ContextCompat.getColor(context, R.color.vcode_snippet_tabstop_mirror));

        this.snippetHighlightCornerRadius = 3f * this.density;
    }

    private static void initFillPaint(@NonNull Context context, @NonNull Paint paint, int colorRes) {
        paint.setColor(ContextCompat.getColor(context, colorRes));
        paint.setStyle(Paint.Style.FILL);
    }

    private void initWavePath() {
        staticWavePath.reset();
        staticWavePath.moveTo(0f, 0f);
        staticWavePath.quadTo(5f, -WAVE_AMPLITUDE, 10f, 0f);
        staticWavePath.quadTo(15f, WAVE_AMPLITUDE, 20f, 0f);
        staticWavePath.quadTo(25f, -WAVE_AMPLITUDE, 30f, 0f);
        staticWavePath.quadTo(35f, WAVE_AMPLITUDE, WAVE_SEGMENT_WIDTH, 0f);
    }

    @NonNull public Path getStaticWavePath() { return staticWavePath; }
    @NonNull public Paint getTextPaint() { return textPaint; }
    @NonNull public Paint getCursorPaint() { return cursorPaint; }
    public int[] getRainbowColors() { return rainbowColors; }
    public float getDensity() { return density; }
    public float getCharWidth() { return charWidth; }
    public float getSpaceWidth() { return spaceWidth; }
    public int getLineHeightPx() { return lineHeightPx; }
    public void updateCornerRadius(float cornerRadiusPx) { this.snippetHighlightCornerRadius = cornerRadiusPx; }

    public void applyFontMetrics(@NonNull Context context, float sizeSp, @Nullable Typeface typeface) {
        state.getConfig().fontSizeSp = sizeSp;
        if (typeface != null) {
            textPaint.setTypeface(typeface);
        }
        float textSizePx = sizeSp * context.getResources().getDisplayMetrics().scaledDensity;
        textPaint.setTextSize(textSizePx);
        foldPillTextPaint.setTextSize(Math.max(8f * density, textSizePx * 0.78f));
        Paint.FontMetricsInt fm = textPaint.getFontMetricsInt();
        int measuredHeight = fm.descent - fm.ascent + 2;
        float measuredChar = textPaint.measureText("m");
        float measuredSpace = textPaint.measureText(" ");
        boolean isStubbedPaint = textSizePx > 4f
                && (measuredChar <= 0f || textPaint.measureText("mm") <= 2.01f);
        lineHeightPx = (!isStubbedPaint && measuredHeight > 2)
                ? measuredHeight
                : Math.max(1, Math.round(textSizePx * 1.3f));
        charWidth = !isStubbedPaint ? measuredChar : Math.max(1f, textSizePx * 0.6f);
        spaceWidth = (!isStubbedPaint && measuredSpace > 0f) ? measuredSpace : charWidth;
        layout.updateFontMetrics(lineHeightPx, charWidth, spaceWidth);
    }

    /**
     * Replaces sorted merge-conflict highlight ranges rendered behind editor text.
     */
    public void setConflictRanges(@Nullable List<GutterDiffMarker.ConflictHighlightRange> ranges) {
        if (ranges == null || ranges.isEmpty()) {
            conflictRanges = EMPTY_CONFLICT_RANGES;
            return;
        }
        conflictRanges = ranges.toArray(new GutterDiffMarker.ConflictHighlightRange[0]);
    }

    private void drawConflictBackgrounds(@NonNull Canvas canvas,
                                         int firstLine,
                                         int lastLine,
                                         int scrollX,
                                         int viewW,
                                         float paddingTop,
                                         boolean wordWrap) {
        int idx = GutterDiffMarker.ConflictHighlightRange.findFirstVisibleConflictIndex(conflictRanges, firstLine);
        for (; idx < conflictRanges.length; idx++) {
            GutterDiffMarker.ConflictHighlightRange r = conflictRanges[idx];
            if (r.startLine > lastLine) {
                break;
            }
            int from = Math.max(firstLine, r.startLine);
            int to = Math.min(lastLine, r.endLine);
            for (int line = from; line <= to; line++) {
                if (state.isLineInsideCollapsedBlock(line)) {
                    continue;
                }
                int color;
                if (line == r.startLine) {
                    color = conflictCurrentHeaderTint;
                } else if (line < r.separatorLine) {
                    color = conflictCurrentTint;
                } else if (line == r.endLine) {
                    color = conflictIncomingHeaderTint;
                } else {
                    color = conflictIncomingTint;
                }
                conflictBgPaint.setColor(color);
                int visualRow = layout.visualRowOf(line);
                int subRows = wordWrap ? layout.getSubRowCount(line) : 1;
                float top = paddingTop + visualRow * lineHeightPx;
                canvas.drawRect(scrollX, top, scrollX + viewW, top + subRows * lineHeightPx, conflictBgPaint);
            }
        }
    }

    public void draw(@NonNull Canvas canvas,
                     int scrollX,
                     int scrollY,
                     int viewW,
                     int viewH,
                     float paddingLeft,
                     float paddingTop,
                     boolean isFocused,
                     float handleRadiusPx) {
        Content content = state.getContent();
        hitPillCount = 0;
        if (content.lineCount() == 0) return;

        int firstVisualRow = scrollY / lineHeightPx;
        int lastVisualRow = (scrollY + viewH) / lineHeightPx + 1;
        int firstLine = layout.visualRowToLogicalLine(firstVisualRow);
        int lastLine = Math.min(content.lineCount() - 1, layout.visualRowToLogicalLine(lastVisualRow) + 1);

        ContentPosition cursor = state.getCursor();
        ContentPosition selectionAnchor = state.getSelectionAnchor();
        boolean wordWrap = state.getConfig().wordWrap;
        int tabSize = state.getConfig().tabSize;

        // 1a. Translucent tint bands for merge conflict blocks (sorted, O(log C) lookup)
        if (conflictRanges.length > 0) {
            drawConflictBackgrounds(canvas, firstLine, lastLine, scrollX, viewW, paddingTop, wordWrap);
        }

        // 1. Line highlight for cursor line
        if (isFocused) {
            int cursorVisualRow = layout.absoluteVisualRow(cursor.line, cursor.column);
            float rectTop = paddingTop + cursorVisualRow * lineHeightPx;
            canvas.drawRect(scrollX, rectTop, scrollX + viewW, rectTop + lineHeightPx, lineHighlightPaint);
        }

        // 1b. Subtle background band on folded header lines (under selection & search highlights)
        if (!state.getDecorations().collapsedStartLines.isEmpty()) {
            for (int line = firstLine; line <= lastLine; line++) {
                if (state.isLineInsideCollapsedBlock(line)
                        || !state.getDecorations().collapsedStartLines.contains(line)) {
                    continue;
                }
                int visualRow = layout.visualRowOf(line);
                int subRows = wordWrap ? layout.getSubRowCount(line) : 1;
                float bandTop = paddingTop + visualRow * lineHeightPx;
                canvas.drawRect(scrollX, bandTop, scrollX + viewW, bandTop + subRows * lineHeightPx, foldLineBgPaint);
            }
        }

        // 2. Selection background
        drawSelection(canvas, firstLine, lastLine, paddingLeft, paddingTop, cursor, selectionAnchor, wordWrap);

        // 3. Search decorations background
        drawSearchDecorations(canvas, firstLine, lastLine, paddingLeft, paddingTop, wordWrap);

        // 3b. Generic background decorations
        drawBackgroundDecorations(canvas, firstLine, lastLine, paddingLeft, paddingTop, wordWrap);

        // 4. Syntax-colored text
        textPaint.setStyle(Paint.Style.FILL);
        Paint.FontMetricsInt fm = textPaint.getFontMetricsInt();
        int ascent = fm.ascent;

        for (int line = firstLine; line <= lastLine; line++) {
            if (state.isLineInsideCollapsedBlock(line)) {
                continue;
            }
            int lineLen = content.lineLength(line);
            int subRows = wordWrap ? layout.getSubRowCount(line) : 1;
            if (lineLen > 0) {
                ContentLine contentLine = content.getLine(line);
                List<HighlightToken> lineTokens = contentLine.getTokens();
                int lineStartVisualRow = layout.visualRowOf(line);
                int firstSr = wordWrap ? Math.max(0, firstVisualRow - lineStartVisualRow) : 0;
                int lastSr = wordWrap ? Math.min(subRows - 1, lastVisualRow - lineStartVisualRow) : 0;

                for (int sr = firstSr; sr <= lastSr; sr++) {
                    int srStart = wordWrap ? layout.getSubRowStart(line, sr) : 0;
                    int srEnd = wordWrap ? layout.getSubRowEnd(line, sr) : lineLen;
                    srStart = Math.max(0, Math.min(srStart, lineLen));
                    srEnd = Math.max(srStart, Math.min(srEnd, lineLen));

                    int startVisCol;
                    int endVisCol;
                    if (wordWrap) {
                        startVisCol = srStart;
                        endVisCol = srEnd;
                    } else {
                        startVisCol = Math.max(0, (int) (scrollX / charWidth) - 20);
                        endVisCol = Math.min(lineLen, (int) ((scrollX + viewW) / charWidth) + 20);
                    }
                    startVisCol = Math.max(srStart, Math.min(startVisCol, lineLen));
                    endVisCol = Math.max(startVisCol, Math.min(srEnd, Math.min(endVisCol, lineLen)));
                    if (startVisCol > srStart && startVisCol < srEnd
                            && Character.isLowSurrogate(contentLine.charAt(startVisCol))
                            && Character.isHighSurrogate(contentLine.charAt(startVisCol - 1))) {
                        startVisCol--;
                    }
                    if (endVisCol > startVisCol && endVisCol < srEnd
                            && Character.isHighSurrogate(contentLine.charAt(endVisCol - 1))
                            && Character.isLowSurrogate(contentLine.charAt(endVisCol))) {
                        endVisCol++;
                    }

                    int renderLen = Math.max(0, endVisCol - startVisCol);
                    if (renderLen <= 0) continue;

                    ensureScratchCapacity(renderLen);
                    int copied = content.getLineChars(line, startVisCol, endVisCol, lineBuffer);
                    renderLen = Math.min(renderLen, copied);
                    if (renderLen <= 0) continue;

                    int visualRow = lineStartVisualRow + sr;
                    float x = paddingLeft + (wordWrap ? 0 : layout.getCursorX(line, startVisCol));
                    float baseY = paddingTop + (visualRow * lineHeightPx) - ascent;

                    int effectiveTabSize = Math.max(1, tabSize);
                    float spaceW = spaceWidth > 0 ? spaceWidth : charWidth;
                    drawVisualCol = VisualLayoutEngine.computeVisualCol(contentLine, srStart, startVisCol, effectiveTabSize);

                    if ((lineTokens == null || lineTokens.isEmpty()) && !hasTagProblemsOnLine(line)) {
                        textPaint.setColor(defaultTextColor);
                        drawLineSegment(canvas, lineBuffer, 0, renderLen, x, baseY, spaceW, effectiveTabSize, defaultTextColor, false, false);
                    } else {
                        drawTokenizedSubRow(canvas, line, lineTokens != null ? lineTokens : Collections.emptyList(),
                                startVisCol, renderLen, x, baseY, spaceW, effectiveTabSize);
                    }
                }
            }
            if (state.getDecorations().collapsedStartLines.contains(line)) {
                drawFoldPlaceholderPill(canvas, line, lineLen, subRows, paddingLeft, paddingTop);
            }
        }

        // 5. Bracket match highlights
        drawBracketHighlights(canvas, paddingLeft, paddingTop);

        // 5b. Snippet session active and mirror highlights
        drawSnippetSessionHighlights(canvas, firstLine, lastLine, paddingLeft, paddingTop);

        // 6. Cursor
        if (isFocused && state.isCursorVisible() && selectionAnchor == null && !state.getConfig().readOnly) {
            float cx = paddingLeft + layout.getCursorX(cursor.line, cursor.column);
            if (cx >= paddingLeft) {
                int cursorVisualRow = layout.absoluteVisualRow(cursor.line, cursor.column);
                float cy = paddingTop + cursorVisualRow * lineHeightPx;
                canvas.drawLine(cx, cy, cx, cy + lineHeightPx, cursorPaint);
            }
        }

        // 7. Diagnostic squiggles
        drawDiagnostics(canvas, firstLine, lastLine, paddingLeft, paddingTop);
        drawGenericDecorations(canvas, firstLine, lastLine, paddingLeft, paddingTop);

        // 8. Selection handles or insertion teardrop
        if (selectionAnchor != null) {
            drawSelectionHandle(canvas, ContentPosition.min(cursor, selectionAnchor),
                    paddingLeft, paddingTop, true, handleRadiusPx);
            drawSelectionHandle(canvas, ContentPosition.max(cursor, selectionAnchor),
                    paddingLeft, paddingTop, false, handleRadiusPx);
        } else if (isFocused && !state.getConfig().readOnly && state.isInsertionHandleVisible()) {
            drawInsertionHandle(canvas, cursor, paddingLeft, paddingTop, handleRadiusPx);
        }
    }

    /**
     * Returns the fold header {@code startLine} whose rendered pill bounds contain
     * {@code (docX, docY)} expanded by {@code slopPx}, or {@code -1} if none matches.
     */
    public int findFoldPillAt(float docX, float docY, float slopPx) {
        for (int i = 0; i < hitPillCount; i++) {
            int base = i * 4;
            if (docX >= hitPillBounds[base] - slopPx
                    && docX <= hitPillBounds[base + 2] + slopPx
                    && docY >= hitPillBounds[base + 1] - slopPx
                    && docY <= hitPillBounds[base + 3] + slopPx) {
                return hitPillStartLines[i];
            }
        }
        return -1;
    }

    private void drawFoldPlaceholderPill(@NonNull Canvas canvas,
                                         int line,
                                         int lineLen,
                                         int subRows,
                                         float paddingLeft,
                                         float paddingTop) {
        float lastX = paddingLeft + layout.getCursorX(line, lineLen);
        int visualRow = layout.visualRowOf(line) + Math.max(0, subRows - 1);
        float rowTop = paddingTop + visualRow * lineHeightPx;
        float pillHeight = lineHeightPx * 0.76f;
        float pillTop = rowTop + (lineHeightPx - pillHeight) * 0.5f;
        float pillBottom = pillTop + pillHeight;
        float cornerRadius = 4f * density;
        float hPad = 6f * density;
        float pillLeft = lastX + 6f * density;

        String label = state.getDecorations().foldPillLabels.get(line);
        if (label == null) {
            label = DEFAULT_FOLD_PILL_LABEL;
        }
        Integer sevObj = state.getDecorations().foldHiddenSeverity.get(line);
        int severity = sevObj != null ? sevObj : 0;

        float dotRadius = 2.5f * density;
        float dotReserve = severity > 0 ? (dotRadius * 2f + 4f * density) : 0f;
        float textW = foldPillTextPaint.measureText(label);
        float pillRight = pillLeft + hPad + dotReserve + textW + hPad;

        foldPillRect.set(pillLeft, pillTop, pillRight, pillBottom);
        canvas.drawRoundRect(foldPillRect, cornerRadius, cornerRadius, foldPillBgPaint);

        if (severity == 2) {
            foldPillBorderPaint.setColor((cachedErrorColor & 0x00FFFFFF) | 0xA6000000);
        } else if (severity == 1) {
            foldPillBorderPaint.setColor((cachedWarningColor & 0x00FFFFFF) | 0xA6000000);
        } else {
            foldPillBorderPaint.setColor(foldPillBorderDefaultColor);
        }
        canvas.drawRoundRect(foldPillRect, cornerRadius, cornerRadius, foldPillBorderPaint);

        if (severity > 0) {
            foldPillDotPaint.setColor(severity == 2 ? cachedErrorColor : cachedWarningColor);
            canvas.drawCircle(pillLeft + hPad + dotRadius, (pillTop + pillBottom) * 0.5f, dotRadius, foldPillDotPaint);
        }

        foldPillTextPaint.getFontMetricsInt(foldPillFm);
        float textY = (pillTop + pillBottom) * 0.5f - (foldPillFm.ascent + foldPillFm.descent) * 0.5f;
        canvas.drawText(label, pillLeft + hPad + dotReserve, textY, foldPillTextPaint);

        recordHitPill(line, pillLeft, pillTop, pillRight, pillBottom);
    }

    private void recordHitPill(int startLine, float left, float top, float right, float bottom) {
        if (hitPillCount >= hitPillStartLines.length) {
            int nextCap = hitPillStartLines.length * 2;
            hitPillStartLines = Arrays.copyOf(hitPillStartLines, nextCap);
            hitPillBounds = Arrays.copyOf(hitPillBounds, nextCap * 4);
        }
        int base = hitPillCount * 4;
        hitPillStartLines[hitPillCount] = startLine;
        hitPillBounds[base] = left;
        hitPillBounds[base + 1] = top;
        hitPillBounds[base + 2] = right;
        hitPillBounds[base + 3] = bottom;
        hitPillCount++;
    }

    private void ensureScratchCapacity(int renderLen) {
        if (lineBuffer == null || lineBuffer.length < renderLen) {
            int newCap = Math.max(1024, renderLen * 2);
            lineBuffer = new char[newCap];
            colorBuffer = new int[newCap];
            underlineBuffer = new boolean[newCap];
            unnecessaryBuffer = new boolean[newCap];
            deprecatedBuffer = new boolean[newCap];
            previewBuffer = new boolean[newCap];
            previewColorBuffer = new int[newCap];
            previewGradientBuffer = new GradientPreview[newCap];
        }
    }

    private boolean hasTagProblemsOnLine(int lineIdx) {
        List<Problem> problems = state.getDecorations().currentProblems;
        for (int i = 0; i < problems.size(); i++) {
            Problem p = problems.get(i);
            if (p != null && p.getLine() - 1 == lineIdx && (p.isUnnecessary() || p.isDeprecated())) {
                return true;
            }
        }
        return false;
    }

    private void applyDiagnosticSpanTags(int lineIdx, int startVisCol, int renderLen) {
        List<Problem> problems = state.getDecorations().currentProblems;
        for (int pIdx = 0; pIdx < problems.size(); pIdx++) {
            Problem p = problems.get(pIdx);
            if (p == null || p.getLine() - 1 != lineIdx) continue;
            boolean isUnnecessary = p.isUnnecessary();
            boolean isDeprecated = p.isDeprecated();
            if (!isUnnecessary && !isDeprecated) continue;

            int colStart = Math.max(0, p.getColumn() - 1);
            int colEnd = colStart + Math.max(1, p.getLength());
            int s = Math.max(0, Math.min(renderLen, colStart - startVisCol));
            int e = Math.max(0, Math.min(renderLen, colEnd - startVisCol));
            for (int i = s; i < e; i++) {
                if (isUnnecessary) unnecessaryBuffer[i] = true;
                if (isDeprecated) deprecatedBuffer[i] = true;
            }
        }
    }

    /**
     * Returns the first token index that may intersect {@code [startVisCol, endVisCol)}.
     * Binary-searches by {@code startCol}, then walks backward across any straddling tokens
     * whose {@code endCol} extends past {@code startVisCol}.
     */
    static int findFirstTokenForRange(@NonNull List<HighlightToken> tokens, int startVisCol) {
        int idx = VisualLayoutEngine.findFirstTokenAtOrAfter(tokens, startVisCol);
        while (idx > 0 && tokens.get(idx - 1).endCol > startVisCol) {
            idx--;
        }
        return idx;
    }

    /**
     * Computes the inclusive visible sub-row range {@code [firstSr, lastSr]} for a wrapped line.
     */
    static int[] computeVisibleSubRowRange(int lineStartVisualRow,
                                           int subRows,
                                           int firstVisualRow,
                                           int lastVisualRow) {
        int firstSr = Math.max(0, firstVisualRow - lineStartVisualRow);
        int lastSr = Math.min(subRows - 1, lastVisualRow - lineStartVisualRow);
        return new int[]{firstSr, lastSr};
    }

    private void drawTokenizedSubRow(@NonNull Canvas canvas,
                                     int lineIdx,
                                     @NonNull List<HighlightToken> lineTokens,
                                     int startVisCol,
                                     int renderLen,
                                     float x,
                                     float baseY,
                                     float spaceW,
                                     int effectiveTabSize) {
        Arrays.fill(colorBuffer, 0, renderLen, defaultTextColor);
        Arrays.fill(underlineBuffer, 0, renderLen, false);
        Arrays.fill(unnecessaryBuffer, 0, renderLen, false);
        Arrays.fill(deprecatedBuffer, 0, renderLen, false);
        Arrays.fill(previewBuffer, 0, renderLen, false);
        Arrays.fill(previewGradientBuffer, 0, renderLen, null);

        int endVisCol = startVisCol + renderLen;
        int tokenCount = lineTokens.size();
        int startTokIdx = tokenCount > 0 ? findFirstTokenForRange(lineTokens, startVisCol) : 0;
        for (int ti = startTokIdx; ti < tokenCount; ti++) {
            HighlightToken tok = lineTokens.get(ti);
            if (tok.startCol >= endVisCol) {
                break;
            }
            if (tok.endCol <= startVisCol) {
                continue;
            }
            int s = Math.max(0, Math.min(renderLen, tok.startCol - startVisCol));
            int e = Math.max(0, Math.min(renderLen, tok.endCol - startVisCol));
            for (int i = s; i < e; i++) {
                if (tok.color != 0) {
                    colorBuffer[i] = tok.color;
                }
                if (tok.underline) {
                    underlineBuffer[i] = true;
                }
            }
            if (tok.hasPreviewColor && s < renderLen && tok.startCol >= startVisCol) {
                previewBuffer[s] = true;
                previewColorBuffer[s] = tok.previewColor;
                previewGradientBuffer[s] = tok.gradientPreview;
            }
        }
        applyDiagnosticSpanTags(lineIdx, startVisCol, renderLen);

        int start = 0;
        float currentX = x;
        while (start < renderLen) {
            if (previewBuffer[start]) {
                float circleRadius = charWidth * 0.45f;
                float circleX = currentX + circleRadius + charWidth * 0.05f;
                float circleY = baseY + (textPaint.ascent() + textPaint.descent()) / 2f;

                textPaint.setStyle(Paint.Style.FILL);
                GradientPreview grad = previewGradientBuffer[start];
                if (grad != null) {
                    Shader shader = createGradientShader(grad, circleX, circleY, circleRadius);
                    textPaint.setShader(shader);
                    canvas.drawCircle(circleX, circleY, circleRadius, textPaint);
                    textPaint.setShader(null);
                } else {
                    textPaint.setColor(previewColorBuffer[start]);
                    canvas.drawCircle(circleX, circleY, circleRadius, textPaint);
                }

                textPaint.setStyle(Paint.Style.STROKE);
                textPaint.setColor(Color.argb(50, 128, 128, 128));
                textPaint.setStrokeWidth(2f);
                canvas.drawCircle(circleX, circleY, circleRadius, textPaint);
                textPaint.setStyle(Paint.Style.FILL);

                currentX += charWidth * 1.2f;
            }

            int c = colorBuffer[start];
            boolean u = underlineBuffer[start];
            boolean unnec = unnecessaryBuffer[start];
            boolean dep = deprecatedBuffer[start];
            int end = start + 1;
            while (end < renderLen && !previewBuffer[end]
                    && colorBuffer[end] == c
                    && underlineBuffer[end] == u
                    && unnecessaryBuffer[end] == unnec
                    && deprecatedBuffer[end] == dep) {
                end++;
            }

            int drawColor = unnec
                    ? Color.argb(Math.round(Color.alpha(c) * 0.58f), Color.red(c), Color.green(c), Color.blue(c))
                    : c;
            currentX = drawLineSegment(canvas, lineBuffer, start, end - start, currentX, baseY, spaceW, effectiveTabSize, drawColor, u, dep);
            start = end;
        }
        textPaint.setColor(defaultTextColor);
        textPaint.setStyle(Paint.Style.FILL);
    }

    private float drawLineSegment(Canvas canvas, char[] buffer, int start, int count,
                                  float startX, float baseY, float spaceW, int effectiveTabSize,
                                  int color, boolean underline, boolean strikethrough) {
        textPaint.setColor(color);
        float curX = startX;
        int visualCol = drawVisualCol;
        int i = start;
        int end = start + count;

        while (i < end) {
            char c = buffer[i];
            if (c == '\t') {
                int spacesToNextTab = effectiveTabSize - (visualCol % effectiveTabSize);
                curX += spacesToNextTab * spaceW;
                visualCol += spacesToNextTab;
                i++;
            } else if (Character.isHighSurrogate(c) && i + 1 < end && Character.isLowSurrogate(buffer[i + 1])) {
                float pairW = textPaint.measureText(buffer, i, 2);
                canvas.drawText(buffer, i, 2, curX, baseY, textPaint);
                if (underline) {
                    drawUnderlineStroke(canvas, curX, curX + pairW, baseY);
                }
                curX += pairW;
                visualCol += 2;
                i += 2;
            } else if (Character.isLowSurrogate(c)) {
                i++;
            } else {
                int runStart = i;
                while (i < end && buffer[i] != '\t'
                        && !(Character.isHighSurrogate(buffer[i]) && i + 1 < end && Character.isLowSurrogate(buffer[i + 1]))
                        && !Character.isLowSurrogate(buffer[i])) {
                    i++;
                }
                int runLen = i - runStart;
                float runW = runLen * charWidth;
                canvas.drawText(buffer, runStart, runLen, curX, baseY, textPaint);
                if (underline) {
                    drawUnderlineStroke(canvas, curX, curX + runW, baseY);
                }
                if (strikethrough) {
                    drawStrikethroughStroke(canvas, curX, curX + runW, baseY);
                }
                curX += runW;
                visualCol += runLen;
            }
        }
        drawVisualCol = visualCol;
        return curX;
    }

    private void drawUnderlineStroke(Canvas canvas, float startX, float endX, float baseY) {
        textPaint.setStyle(Paint.Style.STROKE);
        textPaint.setStrokeWidth(1f);
        canvas.drawLine(startX, baseY + 2, endX, baseY + 2, textPaint);
        textPaint.setStyle(Paint.Style.FILL);
    }

    private void drawSelection(Canvas canvas, int firstLine, int lastLine,
                               float paddingLeft, float paddingTop,
                               @NonNull ContentPosition cursor,
                               @Nullable ContentPosition selectionAnchor,
                               boolean wordWrap) {
        if (selectionAnchor == null) return;
        Content content = state.getContent();
        ContentPosition selStart = ContentPosition.min(cursor, selectionAnchor);
        ContentPosition selEnd = ContentPosition.max(cursor, selectionAnchor);

        for (int line = Math.max(firstLine, selStart.line); line <= Math.min(lastLine, selEnd.line); line++) {
            if (state.isLineInsideCollapsedBlock(line)) continue;
            int lineLen = content.lineLength(line);
            int colStart = (line == selStart.line) ? selStart.column : 0;
            int colEnd = (line == selEnd.line) ? selEnd.column : lineLen;
            drawRangeBox(canvas, line, colStart, colEnd, paddingLeft, paddingTop, wordWrap, selectionPaint, 0f, false);
        }
    }

    private void drawSearchDecorations(Canvas canvas, int firstLine, int lastLine,
                                       float paddingLeft, float paddingTop, boolean wordWrap) {
        List<SearchResult> searchDecorations = state.getDecorations().searchDecorations;
        if (searchDecorations.isEmpty()) return;

        Content content = state.getContent();
        int total = content.totalLength();
        int firstLineFlat = content.flatOffset(firstLine, 0);
        int lastLineEndCol = content.lineLength(lastLine);
        int lastLineFlat = content.flatOffset(lastLine, lastLineEndCol);

        int low = 0;
        int high = searchDecorations.size() - 1;
        int startIndex = searchDecorations.size();
        while (low <= high) {
            int mid = (low + high) >>> 1;
            if (searchDecorations.get(mid).absoluteEnd >= firstLineFlat) {
                startIndex = mid;
                high = mid - 1;
            } else {
                low = mid + 1;
            }
        }

        int searchActiveIndex = state.getDecorations().searchActiveIndex;
        for (int i = startIndex; i < searchDecorations.size(); i++) {
            SearchResult r = searchDecorations.get(i);
            if (r.absoluteStart > lastLineFlat) break;
            if (r.absoluteStart < 0 || r.absoluteEnd > total || r.absoluteStart >= r.absoluteEnd) continue;

            content.positionAt(r.absoluteStart, reusableSearchStartPos);
            content.positionAt(r.absoluteEnd, reusableSearchEndPos);
            if (reusableSearchEndPos.line < firstLine || reusableSearchStartPos.line > lastLine) continue;

            Paint paint = (i == searchActiveIndex) ? searchActivePaint : searchMatchPaint;
            for (int line = Math.max(reusableSearchStartPos.line, firstLine); line <= Math.min(reusableSearchEndPos.line, lastLine); line++) {
                if (state.isLineInsideCollapsedBlock(line)) continue;
                int lineLen = content.lineLength(line);
                int colStart = (line == reusableSearchStartPos.line) ? reusableSearchStartPos.column : 0;
                int colEnd = (line == reusableSearchEndPos.line) ? reusableSearchEndPos.column : lineLen;
                drawRangeBox(canvas, line, colStart, colEnd, paddingLeft, paddingTop, wordWrap, paint, 0f, false);
            }
        }
    }

    private void drawBackgroundDecorations(Canvas canvas, int firstLine, int lastLine,
                                           float paddingLeft, float paddingTop, boolean wordWrap) {
        List<TextDecoration> list = state.getDecorations().textDecorationManager.getDecorationsInRangeAndType(
                firstLine, lastLine, TextDecoration.Type.BACKGROUND_HIGHLIGHT);
        if (list.isEmpty()) return;

        Content content = state.getContent();
        reusableBgDecorationPaint.setStyle(Paint.Style.FILL);
        for (TextDecoration dec : list) {
            reusableBgDecorationPaint.setColor(dec.getColor());
            int startL = Math.max(dec.getStartLine(), firstLine);
            int endL = Math.min(dec.getEndLine(), lastLine);
            for (int line = startL; line <= endL; line++) {
                if (state.isLineInsideCollapsedBlock(line)) continue;
                int lineLen = content.lineLength(line);
                int colStart = (line == dec.getStartLine()) ? dec.getStartCol() : 0;
                int colEnd = (line == dec.getEndLine()) ? dec.getEndCol() : lineLen;
                drawRangeBox(canvas, line, colStart, colEnd, paddingLeft, paddingTop, wordWrap, reusableBgDecorationPaint, 0f, false);
            }
        }
    }

    private void drawRangeBox(Canvas canvas, int line, int colStart, int colEnd,
                              float paddingLeft, float paddingTop, boolean wordWrap, Paint paint,
                              float cornerRadius, boolean zeroLenCaret) {
        if (!wordWrap) {
            drawBoxCoords(canvas,
                    paddingLeft + layout.getCursorX(line, colStart),
                    paddingLeft + layout.getCursorX(line, colEnd),
                    paddingTop + layout.visualRowOf(line) * lineHeightPx,
                    paint, cornerRadius, zeroLenCaret);
            return;
        }
        int subRows = layout.getSubRowCount(line);
        int baseVisualRow = layout.visualRowOf(line);
        for (int sr = 0; sr < subRows; sr++) {
            int srStart = layout.getSubRowStart(line, sr);
            int srEndRow = layout.getSubRowEnd(line, sr);
            if (colEnd <= srStart || colStart >= srEndRow) continue;
            int s = Math.max(colStart, srStart);
            int e = Math.min(colEnd, srEndRow);
            drawBoxCoords(canvas,
                    paddingLeft + layout.getSubRowCursorX(line, sr, s),
                    paddingLeft + layout.getSubRowCursorX(line, sr, e),
                    paddingTop + (baseVisualRow + sr) * lineHeightPx,
                    paint, cornerRadius, zeroLenCaret);
        }
    }

    private void drawBoxCoords(Canvas canvas, float x0, float x1, float y0,
                               Paint paint, float cornerRadius, boolean zeroLenCaret) {
        if (cornerRadius > 0f) {
            if (x1 > x0) {
                snippetHighlightRect.set(x0, y0, x1, y0 + lineHeightPx);
                canvas.drawRoundRect(snippetHighlightRect, cornerRadius, cornerRadius, paint);
            } else if (zeroLenCaret) {
                canvas.drawLine(x0, y0, x0, y0 + lineHeightPx, paint);
            }
        } else {
            canvas.drawRect(x0, y0, x1, y0 + lineHeightPx, paint);
        }
    }

    private void drawBracketHighlights(Canvas canvas, float paddingLeft, float paddingTop) {
        if (!state.getConfig().bracketHighlighting) return;
        bracketHighlightPaint.setColor(cachedBracketHighlightColor);
        ContentPosition open = state.getDecorations().bracketMatchOpen;
        ContentPosition close = state.getDecorations().bracketMatchClose;

        if (open != null) {
            float x = paddingLeft + layout.getCursorX(open.line, open.column);
            float y = paddingTop + layout.absoluteVisualRow(open.line, open.column) * lineHeightPx;
            canvas.drawRect(x, y, x + charWidth, y + lineHeightPx, bracketHighlightPaint);
        }
        if (close != null) {
            float x = paddingLeft + layout.getCursorX(close.line, close.column);
            float y = paddingTop + layout.absoluteVisualRow(close.line, close.column) * lineHeightPx;
            canvas.drawRect(x, y, x + charWidth, y + lineHeightPx, bracketHighlightPaint);
        }
    }

    private void drawSnippetSessionHighlights(Canvas canvas, int firstLine, int lastLine,
                                              float paddingLeft, float paddingTop) {
        SnippetSession session = state.getActiveSnippetSession();
        if (session == null || !session.isActive()) return;
        SnippetSession.TabstopGroup group = session.getActiveGroup();
        if (group == null) return;

        int mirrorCount = group.getMirrorCount();
        for (int i = 0; i < mirrorCount; i++) {
            drawTextRangeHighlight(canvas, group.getMirrorRange(i), firstLine, lastLine, paddingLeft, paddingTop,
                    mirrorHighlightPaint, snippetHighlightCornerRadius);
        }
        drawTextRangeHighlight(canvas, group.getPrimaryRange(), firstLine, lastLine, paddingLeft, paddingTop,
                tabstopHighlightPaint, snippetHighlightCornerRadius);
    }

    private void drawTextRangeHighlight(Canvas canvas, @Nullable SnippetSession.TextRange range,
                                        int firstLine, int lastLine,
                                        float paddingLeft, float paddingTop,
                                        Paint paint, float cornerRadius) {
        if (range == null) return;
        Content content = state.getContent();
        content.positionAt(range.getStart(), reusableSnippetStartPos);
        content.positionAt(range.getEnd(), reusableSnippetEndPos);

        int startLine = reusableSnippetStartPos.line;
        int startCol = reusableSnippetStartPos.column;
        int endLine = reusableSnippetEndPos.line;
        int endCol = reusableSnippetEndPos.column;
        if (endLine < firstLine || startLine > lastLine) return;

        boolean wordWrap = state.getConfig().wordWrap;
        boolean emptyRange = range.getLength() == 0;
        float radius = cornerRadius > 0f ? cornerRadius : 1f;
        for (int line = Math.max(startLine, firstLine); line <= Math.min(endLine, lastLine); line++) {
            if (state.isLineInsideCollapsedBlock(line)) continue;
            int lineLen = content.lineLength(line);
            int colStart = (line == startLine) ? startCol : 0;
            int colEnd = (line == endLine) ? endCol : lineLen;
            drawRangeBox(canvas, line, colStart, colEnd, paddingLeft, paddingTop, wordWrap, paint, radius, emptyRange);
        }
    }

    private void drawWaveUnderline(Canvas canvas, float startX, float endX, float baselineY, Paint paint) {
        if (endX <= startX || paint == null) return;
        float width = endX - startX;
        float clipPadding = WAVE_AMPLITUDE + paint.getStrokeWidth() + 1f;
        canvas.save();
        canvas.clipRect(startX, baselineY - clipPadding, endX, baselineY + clipPadding);
        canvas.translate(startX, baselineY);
        for (float x = 0; x < width; x += WAVE_SEGMENT_WIDTH) {
            canvas.drawPath(staticWavePath, paint);
            canvas.translate(WAVE_SEGMENT_WIDTH, 0f);
        }
        canvas.restore();
    }

    private void drawLineWave(Canvas canvas, int lineIdx, int colStart, int colEnd,
                              float paddingLeft, float paddingTop, Paint paint) {
        if (colEnd <= colStart) return;
        if (!state.getConfig().wordWrap) {
            float x0 = paddingLeft + layout.getCursorX(lineIdx, colStart);
            float x1 = paddingLeft + layout.getCursorX(lineIdx, colEnd);
            float baselineY = paddingTop + layout.visualRowOf(lineIdx) * lineHeightPx + lineHeightPx + 2;
            drawWaveUnderline(canvas, x0, x1, baselineY, paint);
            return;
        }
        int subRows = layout.getSubRowCount(lineIdx);
        int baseVisualRow = layout.visualRowOf(lineIdx);
        for (int sr = 0; sr < subRows; sr++) {
            int srStart = layout.getSubRowStart(lineIdx, sr);
            int srEndRow = layout.getSubRowEnd(lineIdx, sr);
            if (colEnd <= srStart || colStart >= srEndRow) continue;
            int s = Math.max(colStart, srStart);
            int e = Math.min(colEnd, srEndRow);
            float x0 = paddingLeft + layout.getSubRowCursorX(lineIdx, sr, s);
            float x1 = paddingLeft + layout.getSubRowCursorX(lineIdx, sr, e);
            float baselineY = paddingTop + (baseVisualRow + sr) * lineHeightPx + lineHeightPx + 2;
            drawWaveUnderline(canvas, x0, x1, baselineY, paint);
        }
    }

    private void drawStrikethroughStroke(Canvas canvas, float startX, float endX, float baseY) {
        float strikeY = baseY + (textPaint.ascent() + textPaint.descent()) * 0.45f;
        textPaint.setStyle(Paint.Style.STROKE);
        textPaint.setStrokeWidth(1.5f);
        canvas.drawLine(startX, strikeY, endX, strikeY, textPaint);
        textPaint.setStyle(Paint.Style.FILL);
    }

    public static boolean shouldDrawSquiggly(@Nullable Problem problem) {
        return problem != null && shouldDrawSquiggly(problem.getSeverity());
    }

    public static boolean shouldDrawSquiggly(@Nullable Problem.Severity severity) {
        return severity == Problem.Severity.ERROR || severity == Problem.Severity.WARNING;
    }

    private void drawDiagnostics(Canvas canvas, int firstLine, int lastLine,
                                 float paddingLeft, float paddingTop) {
        List<Problem> currentProblems = state.getDecorations().currentProblems;
        if (!state.getConfig().showSquigglyLines || currentProblems.isEmpty()) return;

        Content content = state.getContent();
        int lineCount = content.lineCount();
        for (Problem problem : currentProblems) {
            if (!shouldDrawSquiggly(problem)) continue;
            int lineIdx = problem.getLine() - 1;
            if (lineIdx < firstLine || lineIdx > lastLine) continue;
            if (lineIdx < 0 || lineIdx >= lineCount) continue;
            if (state.isLineInsideCollapsedBlock(lineIdx)) continue;

            int colStart = Math.max(0, problem.getColumn() - 1);
            int lineLen = content.lineLength(lineIdx);
            if (lineLen > 0 && colStart >= lineLen) {
                colStart = lineLen - 1;
            }
            int colEnd = Math.min(colStart + Math.max(1, problem.getLength()), lineLen);
            if (colStart >= colEnd && lineLen > 0) {
                colEnd = Math.min(colStart + 1, lineLen);
            }

            int color;
            if (problem.getSeverity() == Problem.Severity.ERROR) {
                color = cachedErrorColor;
            } else if (problem.getSeverity() == Problem.Severity.WARNING) {
                color = cachedWarningColor;
            } else {
                color = cachedInfoColor;
            }
            diagnosticPaint.setColor(color);
            drawLineWave(canvas, lineIdx, colStart, colEnd, paddingLeft, paddingTop, diagnosticPaint);
        }
    }

    private void drawGenericDecorations(Canvas canvas, int firstLine, int lastLine,
                                        float paddingLeft, float paddingTop) {
        List<TextDecoration> list = state.getDecorations().textDecorationManager.getDecorationsInRangeAndType(
                firstLine, lastLine, TextDecoration.Type.SQUIGGLY_UNDERLINE);
        if (list.isEmpty()) return;

        Content content = state.getContent();
        reusableGenericDecorationPaint.setStyle(Paint.Style.STROKE);
        reusableGenericDecorationPaint.setStrokeWidth(3f);

        for (TextDecoration dec : list) {
            reusableGenericDecorationPaint.setColor(dec.getColor());
            int lineIdx = dec.getStartLine();
            if (lineIdx < firstLine || lineIdx > lastLine || lineIdx < 0 || lineIdx >= content.lineCount()) {
                continue;
            }
            if (state.isLineInsideCollapsedBlock(lineIdx)) continue;

            int colStart = Math.max(0, dec.getStartCol());
            int colEnd = Math.min(dec.getEndCol(), content.lineLength(lineIdx));
            drawLineWave(canvas, lineIdx, colStart, colEnd, paddingLeft, paddingTop, reusableGenericDecorationPaint);
        }
    }

    private void drawSelectionHandle(Canvas canvas, ContentPosition pos,
                                     float paddingLeft, float paddingTop,
                                     boolean isStart, float handleRadiusPx) {
        float cx = paddingLeft + layout.getCursorX(pos.line, pos.column);
        if (cx < paddingLeft) return;
        int vRow = layout.absoluteVisualRow(pos.line, pos.column);
        float cy = paddingTop + vRow * lineHeightPx;
        float bottomY = cy + lineHeightPx;

        canvas.drawLine(cx, cy, cx, bottomY, cursorPaint);
        float r = Math.max(4f * density, handleRadiusPx * 1.6f);
        // Tilt start handle bottom-left and end handle bottom-right to prevent overlap on 1-char selections.
        float angleDeg = isStart ? 45f : -45f;
        drawTeardrop(canvas, cx, bottomY, r, angleDeg);
    }

    private void drawInsertionHandle(Canvas canvas, ContentPosition pos,
                                     float paddingLeft, float paddingTop,
                                     float handleRadiusPx) {
        float cx = paddingLeft + layout.getCursorX(pos.line, pos.column);
        if (cx < paddingLeft) return;
        int vRow = layout.absoluteVisualRow(pos.line, pos.column);
        float bottomY = paddingTop + (vRow + 1) * lineHeightPx;
        float r = Math.max(4f * density, handleRadiusPx * 1.6f);
        drawTeardrop(canvas, cx, bottomY, r, 0f);
    }

    private void drawTeardrop(Canvas canvas, float tipX, float tipY, float radius, float rotationDeg) {
        teardropPath.reset();
        float centerY = tipY + radius;
        teardropPath.moveTo(tipX, tipY);
        teardropPath.lineTo(tipX - radius, centerY);
        teardropCircleRect.set(tipX - radius, centerY - radius, tipX + radius, centerY + radius);
        teardropPath.arcTo(teardropCircleRect, 180f, -180f, false);
        teardropPath.lineTo(tipX, tipY);
        teardropPath.close();

        if (rotationDeg != 0f) {
            canvas.save();
            canvas.rotate(rotationDeg, tipX, tipY);
            canvas.drawPath(teardropPath, handlePaint);
            canvas.restore();
        } else {
            canvas.drawPath(teardropPath, handlePaint);
        }
    }

    private Shader createGradientShader(@NonNull GradientPreview grad, float cx, float cy, float radius) {
        Shader.TileMode tileMode = grad.repeating ? Shader.TileMode.REPEAT : Shader.TileMode.CLAMP;
        switch (grad.type) {
            case GradientPreview.TYPE_RADIAL:
                return new RadialGradient(cx, cy, Math.max(1f, radius), grad.colors, grad.positions, tileMode);
            case GradientPreview.TYPE_CONIC:
                SweepGradient sweep = new SweepGradient(cx, cy, grad.colors, grad.positions);
                if (grad.angleDegrees != 0f) {
                    reusableGradientMatrix.reset();
                    reusableGradientMatrix.setRotate(grad.angleDegrees, cx, cy);
                    sweep.setLocalMatrix(reusableGradientMatrix);
                }
                return sweep;
            case GradientPreview.TYPE_LINEAR:
            default:
                double radians = Math.toRadians(grad.angleDegrees);
                float dx = (float) (radius * Math.sin(radians));
                float dy = (float) (-radius * Math.cos(radians));
                return new LinearGradient(cx - dx, cy - dy, cx + dx, cy + dy, grad.colors, grad.positions, tileMode);
        }
    }
}
