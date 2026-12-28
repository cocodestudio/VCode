package com.cocode.vcode.ide.views.editor;

import android.graphics.Paint;
import android.os.Build;
import android.text.TextPaint;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.editor.highlight.HighlightToken;
import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentLine;
import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.core.editor.text.TextBoundaries;
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;
import com.cocode.vcode.ide.views.WordWrapHelper;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Owns visual row mapping, word-wrap break arrays, background off-screen wrap recomputation,
 * and bidirectional pixel <-> buffer coordinate projection.
 *
 * <p>Guarantees that {@code lineWrapBreaks.length == content.lineCount()} across every buffer
 * edit and clamps all row/column queries strictly within {@code [0, lineLen]}.
 */
public final class VisualLayoutEngine {

    private static final long VISUAL_LAYOUT_DEBOUNCE_MS = 32L;

    /**
     * Minimal host callback allowing layout computation without coupling to the full Android View
     * subclass.
     */
    public interface Host {
        int getViewWidth();
        int getViewHeight();
        int getPaddingLeftPx();
        int getPaddingTopPx();
        int getPaddingRightPx();
        int getPaddingBottomPx();
        int getScrollXPx();
        int getScrollYPx();
        int getDisplayWidthPx();
        void getWindowLocation(@NonNull int[] outLocation);
        @Nullable Paint getTextPaint();
        void postToUi(@NonNull Runnable action);
        void postDelayedToUi(@NonNull Runnable action, long delayMs);
        void removeUiCallbacks(@NonNull Runnable action);
        void postOnAnimation(@NonNull Runnable action);
        void requestViewLayout();
        void invalidateView();
        void scrollViewTo(int x, int y);
        void scrollAdjustedTo(int x, int y);
        void syncLineMetricsToGutter();
        void repositionVisiblePopups();
    }

    private final EditorState state;
    private final Host host;
    private final AtomicInteger wrapRecomputeSeq = new AtomicInteger(0);
    private final char[] surrogateBuffer = new char[2];
    private char[] scratchChars = new char[1024];

    @Nullable
    private int[] visualRowStarts;
    @Nullable
    private int[][] lineWrapBreaks;
    private int cachedWrapCharsPerRow = -1;
    private int totalVisualRows;
    private boolean visualLayoutPending = false;

    private float charWidth = 8f;
    private float spaceWidth = 8f;
    private int lineHeightPx = 20;

    private final Runnable visualLayoutRunnable = new Runnable() {
        @Override
        public void run() {
            visualLayoutPending = false;
            rebuildVisualLayout();
            host.requestViewLayout();
            host.invalidateView();
        }
    };

    public VisualLayoutEngine(@NonNull EditorState state, @NonNull Host host) {
        this.state = state;
        this.host = host;
    }

    public void updateFontMetrics(int lineHeightPx, float charWidth, float spaceWidth) {
        this.lineHeightPx = Math.max(1, lineHeightPx);
        this.charWidth = Math.max(1f, charWidth);
        this.spaceWidth = spaceWidth > 0f ? spaceWidth : this.charWidth;
    }

    public float getCharWidth() { return charWidth; }
    public float getSpaceWidth() { return spaceWidth; }
    public int getLineHeightPx() { return lineHeightPx; }
    public int getTotalVisualRows() { return totalVisualRows; }
    public int bumpWrapRecomputeSeq() { return wrapRecomputeSeq.incrementAndGet(); }
    public int getLineWrapBreaksCount() { return lineWrapBreaks != null ? lineWrapBreaks.length : 0; }

    public void cancelPendingLayout() {
        host.removeUiCallbacks(visualLayoutRunnable);
        visualLayoutPending = false;
    }

    @Nullable
    public int[] getLineWrapBreaks(int line) {
        if (lineWrapBreaks == null || line < 0 || line >= lineWrapBreaks.length) {
            return null;
        }
        return lineWrapBreaks[line];
    }

    public boolean needsWrapArrayRebuild() {
        Content content = state.getContent();
        return state.getConfig().wordWrap
                && (lineWrapBreaks == null || lineWrapBreaks.length != content.lineCount());
    }

    public void invalidateAndRebuildVisualLayout() {
        lineWrapBreaks = null;
        cachedWrapCharsPerRow = -1;
        visualRowStarts = null;
        rebuildVisualLayout();
    }

    public void scheduleVisualLayoutDebounce() {
        if (!visualLayoutPending) {
            visualLayoutPending = true;
            host.postDelayedToUi(visualLayoutRunnable, VISUAL_LAYOUT_DEBOUNCE_MS);
        }
    }

    private int resolveAvailableWidth() {
        int availableWidth = host.getViewWidth() - host.getPaddingLeftPx() - host.getPaddingRightPx();
        if (availableWidth <= 0) {
            int displayW = host.getDisplayWidthPx();
            if (displayW > 0) {
                availableWidth = displayW - host.getPaddingLeftPx() - host.getPaddingRightPx();
            }
        }
        return availableWidth;
    }

    public void handleContentInsert(int line, int addedNewlines) {
        wrapRecomputeSeq.incrementAndGet();
        Content content = state.getContent();
        int n = content.lineCount();
        if (!state.getConfig().wordWrap) {
            rebuildVisualLayout();
            scheduleVisualLayoutDebounce();
            return;
        }

        int availableWidth = resolveAvailableWidth();
        int charsPerRow = (availableWidth > 0 && charWidth > 0)
                ? Math.max(1, (int) (availableWidth / charWidth))
                : 80;
        cachedWrapCharsPerRow = charsPerRow;
        int tabSize = state.getConfig().tabSize;

        int oldN = n - addedNewlines;
        if (lineWrapBreaks == null || lineWrapBreaks.length != oldN || addedNewlines < 0 || line < 0 || line >= oldN) {
            invalidateAndRebuildVisualLayout();
            scheduleVisualLayoutDebounce();
            return;
        }

        if (addedNewlines == 0) {
            int lineLen = content.lineLength(line);
            lineWrapBreaks[line] = WordWrapHelper.computeLineWrapBreaks(content.getLine(line), lineLen, charsPerRow, tabSize);
            rebuildVisualRowStartsFrom(line);
        } else {
            int[][] newBreaks = new int[n][];
            if (line > 0) {
                System.arraycopy(lineWrapBreaks, 0, newBreaks, 0, line);
            }
            for (int i = line; i <= line + addedNewlines; i++) {
                int lineLen = content.lineLength(i);
                newBreaks[i] = WordWrapHelper.computeLineWrapBreaks(content.getLine(i), lineLen, charsPerRow, tabSize);
            }
            int remaining = oldN - (line + 1);
            if (remaining > 0) {
                System.arraycopy(lineWrapBreaks, line + 1, newBreaks, line + addedNewlines + 1, remaining);
            }
            lineWrapBreaks = newBreaks;
            state.updateLineCollapsedMask(n);
            if (visualRowStarts == null || visualRowStarts.length < n + 1) {
                visualRowStarts = new int[n + 65];
            }
            rebuildVisualRowStartsFrom(line);
        }
        host.syncLineMetricsToGutter();
        scheduleVisualLayoutDebounce();
    }

    public void handleContentDelete(int startLine, int endLine) {
        wrapRecomputeSeq.incrementAndGet();
        Content content = state.getContent();
        int n = content.lineCount();
        if (!state.getConfig().wordWrap) {
            rebuildVisualLayout();
            scheduleVisualLayoutDebounce();
            return;
        }

        int availableWidth = resolveAvailableWidth();
        int charsPerRow = (availableWidth > 0 && charWidth > 0)
                ? Math.max(1, (int) (availableWidth / charWidth))
                : 80;
        cachedWrapCharsPerRow = charsPerRow;
        int tabSize = state.getConfig().tabSize;

        int deletedLines = Math.max(0, endLine - startLine);
        int oldN = n + deletedLines;
        if (lineWrapBreaks == null || lineWrapBreaks.length != oldN || startLine < 0 || startLine >= n) {
            invalidateAndRebuildVisualLayout();
            scheduleVisualLayoutDebounce();
            return;
        }

        if (deletedLines == 0) {
            int lineLen = content.lineLength(startLine);
            lineWrapBreaks[startLine] = WordWrapHelper.computeLineWrapBreaks(content.getLine(startLine), lineLen, charsPerRow, tabSize);
            rebuildVisualRowStartsFrom(startLine);
        } else {
            int[][] newBreaks = new int[n][];
            if (startLine > 0) {
                System.arraycopy(lineWrapBreaks, 0, newBreaks, 0, startLine);
            }
            int lineLen = content.lineLength(startLine);
            newBreaks[startLine] = WordWrapHelper.computeLineWrapBreaks(content.getLine(startLine), lineLen, charsPerRow, tabSize);
            int remaining = oldN - (endLine + 1);
            if (remaining > 0) {
                System.arraycopy(lineWrapBreaks, endLine + 1, newBreaks, startLine + 1, remaining);
            }
            lineWrapBreaks = newBreaks;
            state.updateLineCollapsedMask(n);
            if (visualRowStarts == null || visualRowStarts.length < n + 1) {
                visualRowStarts = new int[n + 65];
            }
            rebuildVisualRowStartsFrom(startLine);
        }
        host.syncLineMetricsToGutter();
        scheduleVisualLayoutDebounce();
    }

    public void handleContentReplace(int startLine, int endLine, int addedNewlines) {
        wrapRecomputeSeq.incrementAndGet();
        Content content = state.getContent();
        int n = content.lineCount();
        if (!state.getConfig().wordWrap) {
            rebuildVisualLayout();
            scheduleVisualLayoutDebounce();
            return;
        }

        int availableWidth = resolveAvailableWidth();
        int charsPerRow = (availableWidth > 0 && charWidth > 0)
                ? Math.max(1, (int) (availableWidth / charWidth))
                : 80;
        cachedWrapCharsPerRow = charsPerRow;
        int tabSize = state.getConfig().tabSize;

        int removedLines = Math.max(0, endLine - startLine);
        int oldN = n - addedNewlines + removedLines;
        if (lineWrapBreaks == null || lineWrapBreaks.length != oldN || startLine < 0 || startLine >= n) {
            invalidateAndRebuildVisualLayout();
            scheduleVisualLayoutDebounce();
            return;
        }

        if (removedLines == 0 && addedNewlines == 0) {
            int lineLen = content.lineLength(startLine);
            lineWrapBreaks[startLine] = WordWrapHelper.computeLineWrapBreaks(content.getLine(startLine), lineLen, charsPerRow, tabSize);
            rebuildVisualRowStartsFrom(startLine);
        } else {
            int[][] newBreaks = new int[n][];
            if (startLine > 0) {
                System.arraycopy(lineWrapBreaks, 0, newBreaks, 0, startLine);
            }
            for (int i = startLine; i <= startLine + addedNewlines; i++) {
                int lineLen = content.lineLength(i);
                newBreaks[i] = WordWrapHelper.computeLineWrapBreaks(content.getLine(i), lineLen, charsPerRow, tabSize);
            }
            int remaining = oldN - (endLine + 1);
            if (remaining > 0) {
                System.arraycopy(lineWrapBreaks, endLine + 1, newBreaks, startLine + addedNewlines + 1, remaining);
            }
            lineWrapBreaks = newBreaks;
            state.updateLineCollapsedMask(n);
            if (visualRowStarts == null || visualRowStarts.length < n + 1) {
                visualRowStarts = new int[n + 65];
            }
            rebuildVisualRowStartsFrom(startLine);
        }
        host.syncLineMetricsToGutter();
        scheduleVisualLayoutDebounce();
    }

    private void rebuildVisualRowStartsFrom(int fromLine) {
        Content content = state.getContent();
        int n = content.lineCount();
        if (visualRowStarts == null || visualRowStarts.length < n + 1) {
            visualRowStarts = new int[n + 65];
            fromLine = 0;
        }
        boolean[] collapsedMask = state.getDecorations().lineCollapsedMask;
        int row = (fromLine > 0 && fromLine < visualRowStarts.length) ? visualRowStarts[fromLine] : 0;
        for (int i = fromLine; i < n; i++) {
            visualRowStarts[i] = row;
            if (collapsedMask != null && i < collapsedMask.length && collapsedMask[i]) {
                continue;
            }
            int[] breaks = (lineWrapBreaks != null && i < lineWrapBreaks.length) ? lineWrapBreaks[i] : null;
            row += (breaks != null ? breaks.length : 1);
        }
        visualRowStarts[n] = row;
        totalVisualRows = row;
    }

    public void rebuildVisualLayout() {
        rebuildVisualLayout(false);
    }

    public void rebuildVisualLayout(boolean reuseExistingBreaks) {
        Content content = state.getContent();
        int n = content.lineCount();
        state.updateLineCollapsedMask(n);
        boolean[] collapsedMask = state.getDecorations().lineCollapsedMask;

        int availableWidth = resolveAvailableWidth();
        boolean wordWrap = state.getConfig().wordWrap;
        int tabSize = state.getConfig().tabSize;

        if (!wordWrap || availableWidth <= 0) {
            if (visualRowStarts == null || visualRowStarts.length < n + 1) {
                visualRowStarts = new int[n + 65];
            }
            int row = 0;
            for (int i = 0; i < n; i++) {
                visualRowStarts[i] = row;
                if (collapsedMask == null || i >= collapsedMask.length || !collapsedMask[i]) {
                    row++;
                }
            }
            visualRowStarts[n] = row;
            totalVisualRows = row;
            lineWrapBreaks = null;
            cachedWrapCharsPerRow = -1;
            return;
        }

        if (visualRowStarts == null || visualRowStarts.length < n + 1) {
            visualRowStarts = new int[n + 65];
        }
        int[][] oldBreaks = lineWrapBreaks;
        if (lineWrapBreaks == null || lineWrapBreaks.length != n) {
            lineWrapBreaks = new int[n][];
        }

        int charsPerRow = Math.max(1, (int) (availableWidth / charWidth));
        boolean widthMatches = (cachedWrapCharsPerRow == charsPerRow);
        cachedWrapCharsPerRow = charsPerRow;

        int row = 0;
        for (int i = 0; i < n; i++) {
            visualRowStarts[i] = row;
            if (collapsedMask != null && i < collapsedMask.length && collapsedMask[i]) {
                lineWrapBreaks[i] = null;
                continue;
            }
            int[] breaks;
            if (reuseExistingBreaks && oldBreaks != null && i < oldBreaks.length && oldBreaks[i] != null) {
                breaks = oldBreaks[i];
                lineWrapBreaks[i] = breaks;
            } else if (widthMatches && oldBreaks != null && i < oldBreaks.length && oldBreaks[i] != null && oldBreaks == lineWrapBreaks) {
                breaks = lineWrapBreaks[i];
            } else {
                int lineLen = content.lineLength(i);
                breaks = WordWrapHelper.computeLineWrapBreaks(content.getLine(i), lineLen, charsPerRow, tabSize);
                lineWrapBreaks[i] = breaks;
            }
            row += (breaks != null ? breaks.length : 1);
        }
        visualRowStarts[n] = row;
        totalVisualRows = row;
    }

    /**
     * Recomputes word-wrap breaks synchronously only within {@code [windowStart, windowEnd]} and
     * offloads remaining lines onto the CPU pool with cloned paint and content snapshot state.
     */
    public void rebuildVisualLayoutViewportWindow(int windowStart, int windowEnd,
                                                  int anchorLogicalLine, int anchorSubRowOffset) {
        Content content = state.getContent();
        int n = content.lineCount();
        state.updateLineCollapsedMask(n);
        boolean[] collapsedMask = state.getDecorations().lineCollapsedMask;

        int availableWidth = resolveAvailableWidth();
        float availableWrapWidth = Math.max(1f, (float) availableWidth);
        int charsPerRow = Math.max(1, (int) (availableWrapWidth / charWidth));
        cachedWrapCharsPerRow = charsPerRow;
        int tabSize = state.getConfig().tabSize;

        if (visualRowStarts == null || visualRowStarts.length < n + 1) {
            visualRowStarts = new int[n + 65];
        }
        if (lineWrapBreaks == null || lineWrapBreaks.length != n) {
            lineWrapBreaks = new int[n][];
        }

        int row = 0;
        for (int i = 0; i < n; i++) {
            visualRowStarts[i] = row;
            if (collapsedMask != null && i < collapsedMask.length && collapsedMask[i]) {
                lineWrapBreaks[i] = null;
                continue;
            }
            if (i >= windowStart && i <= windowEnd) {
                int lineLen = content.lineLength(i);
                lineWrapBreaks[i] = WordWrapHelper.computeLineWrapBreaks(content.getLine(i), lineLen, charsPerRow, tabSize);
            } else {
                lineWrapBreaks[i] = null;
            }
            int[] breaks = lineWrapBreaks[i];
            row += (breaks != null ? breaks.length : 1);
        }
        visualRowStarts[n] = row;
        totalVisualRows = row;

        scheduleOffscreenWordWrapRecompute(windowStart, windowEnd, availableWrapWidth, anchorLogicalLine, anchorSubRowOffset);
    }

    private void scheduleOffscreenWordWrapRecompute(int windowStart, int windowEnd,
                                                    float availableWrapWidth,
                                                    int anchorLogicalLine, int anchorSubRowOffset) {
        Content content = state.getContent();
        final int seq = wrapRecomputeSeq.incrementAndGet();
        final Paint hostPaint = host.getTextPaint();
        final TextPaint workerPaint = hostPaint != null ? new TextPaint(hostPaint) : new TextPaint();
        final Content.ContentSnapshot snapshot = content.snapshot();
        final int targetTabSize = state.getConfig().tabSize;
        final float targetWrapWidth = availableWrapWidth;
        final float targetCharWidth = this.charWidth;
        final int lineCount = snapshot.lineCount();
        final boolean[] collapsedMask = state.getDecorations().lineCollapsedMask;

        IdeScheduler.getInstance().runOnCompute(() -> {
            if (wrapRecomputeSeq.get() != seq) {
                return;
            }
            float charW = workerPaint.measureText("m");
            float effectiveCharWidth = (charW > 2.01f) ? charW : targetCharWidth;
            int workerCharsPerRow = Math.max(1, (int) (targetWrapWidth / Math.max(1f, effectiveCharWidth)));

            int[][] offscreenBreaks = new int[lineCount][];
            for (int i = 0; i < lineCount; i++) {
                if (wrapRecomputeSeq.get() != seq) {
                    return;
                }
                if (i >= windowStart && i <= windowEnd) {
                    continue;
                }
                if (collapsedMask != null && i < collapsedMask.length && collapsedMask[i]) {
                    offscreenBreaks[i] = null;
                    continue;
                }
                int lineLen = snapshot.lineLength(i);
                String lineText = snapshot.getLine(i);
                offscreenBreaks[i] = WordWrapHelper.computeLineWrapBreaks(
                        lineText, lineLen, workerCharsPerRow, targetTabSize);
            }

            if (wrapRecomputeSeq.get() != seq) {
                return;
            }

            host.postToUi(() -> {
                if (wrapRecomputeSeq.get() != seq || !state.getConfig().wordWrap
                        || state.getContent().lineCount() != lineCount) {
                    return;
                }

                if (lineWrapBreaks == null || lineWrapBreaks.length != lineCount) {
                    lineWrapBreaks = new int[lineCount][];
                }
                for (int i = 0; i < lineCount; i++) {
                    if (i < windowStart || i > windowEnd) {
                        lineWrapBreaks[i] = offscreenBreaks[i];
                    }
                }

                rebuildVisualLayout(true);

                int newTopVisualRow = visualRowOf(anchorLogicalLine);
                int restoredScrollY = Math.max(0, newTopVisualRow * lineHeightPx + anchorSubRowOffset);
                host.scrollAdjustedTo(host.getScrollXPx(), restoredScrollY);

                host.syncLineMetricsToGutter();
                host.requestViewLayout();
                host.invalidateView();
                host.postOnAnimation(host::repositionVisiblePopups);
            });
        });
    }

    public int getSubRowCount(int line) {
        if (state.isLineInsideCollapsedBlock(line)) return 0;
        if (!state.getConfig().wordWrap || visualRowStarts == null || line + 1 >= visualRowStarts.length) return 1;
        return Math.max(1, visualRowStarts[line + 1] - visualRowStarts[line]);
    }

    public int getSubRowStart(int line, int sr) {
        Content content = state.getContent();
        if (line < 0 || line >= content.lineCount()) return 0;
        int lineLen = content.lineLength(line);
        if (!state.getConfig().wordWrap || lineWrapBreaks == null || line >= lineWrapBreaks.length) return 0;
        int start = WordWrapHelper.getSubRowStart(lineWrapBreaks[line], sr);
        return Math.max(0, Math.min(start, lineLen));
    }

    public int getSubRowEnd(int line, int sr) {
        Content content = state.getContent();
        if (line < 0 || line >= content.lineCount()) return 0;
        int lineLen = content.lineLength(line);
        if (!state.getConfig().wordWrap || lineWrapBreaks == null || line >= lineWrapBreaks.length) return lineLen;
        int end = WordWrapHelper.getSubRowEnd(lineWrapBreaks[line], sr, lineLen);
        return Math.max(0, Math.min(end, lineLen));
    }

    public int visualRowOf(int logicalLine) {
        if (visualRowStarts == null || logicalLine < 0 || logicalLine >= visualRowStarts.length) {
            return Math.max(0, logicalLine);
        }
        return visualRowStarts[logicalLine];
    }

    public int visualSubRow(int line, int col) {
        return (state.getConfig().wordWrap && lineWrapBreaks != null && line >= 0 && line < lineWrapBreaks.length)
                ? WordWrapHelper.visualSubRow(lineWrapBreaks[line], col) : 0;
    }

    public int colInSubRow(int line, int col) {
        return (state.getConfig().wordWrap && lineWrapBreaks != null && line >= 0 && line < lineWrapBreaks.length)
                ? WordWrapHelper.colInSubRow(lineWrapBreaks[line], col) : col;
    }

    public int absoluteVisualRow(int logicalLine, int col) {
        return visualRowOf(logicalLine) + visualSubRow(logicalLine, col);
    }

    public int visualRowToLogicalLine(int visualRow) {
        Content content = state.getContent();
        if (visualRowStarts == null || content.lineCount() == 0) return Math.max(0, visualRow);
        if (visualRow <= 0) return 0;
        int n = Math.min(content.lineCount(), visualRowStarts.length - 1);
        if (n <= 0) return 0;
        int lo = 0;
        int hi = n - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (visualRowStarts[mid] <= visualRow) lo = mid;
            else hi = mid - 1;
        }
        // Prefer the visible line sharing this visualRowStart; only step back when collapsed at EOF.
        while (lo + 1 < n && state.isLineInsideCollapsedBlock(lo) && visualRowStarts[lo + 1] <= visualRow) {
            lo++;
        }
        while (lo > 0 && state.isLineInsideCollapsedBlock(lo)) {
            lo--;
        }
        return lo;
    }

    public static int computeVisualCol(@NonNull ContentLine line, int fromCol, int toCol, int effectiveTabSize) {
        int visualCol = 0;
        int end = Math.min(toCol, line.length());
        int i = Math.max(0, fromCol);
        while (i < end) {
            char c = line.charAt(i);
            if (c == '\t') {
                int spacesToNextTab = effectiveTabSize - (visualCol % effectiveTabSize);
                visualCol += spacesToNextTab;
                i++;
            } else if (Character.isHighSurrogate(c) && i + 1 < end && Character.isLowSurrogate(line.charAt(i + 1))) {
                visualCol += 2;
                i += 2;
            } else if (Character.isLowSurrogate(c)) {
                i++;
            } else {
                visualCol++;
                i++;
            }
        }
        return visualCol;
    }

    public float getCursorX(int line, int col) {
        return getSubRowCursorX(line, state.getConfig().wordWrap ? visualSubRow(line, col) : 0, col);
    }

    private float measureSurrogateWidth(@NonNull Content content, int line, int col, char high, @Nullable Paint paint) {
        if (paint == null) {
            return charWidth * 2f;
        }
        surrogateBuffer[0] = high;
        surrogateBuffer[1] = content.charAt(line, col + 1);
        return paint.measureText(surrogateBuffer, 0, 2);
    }

    /**
     * Binary-searches for the first token whose {@code startCol >= targetCol}.
     * Callers rely on highlighters emitting tokens ordered by {@code startCol}.
     */
    static int findFirstTokenAtOrAfter(@NonNull List<HighlightToken> tokens, int targetCol) {
        int lo = 0;
        int hi = tokens.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (tokens.get(mid).startCol < targetCol) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    public float getSubRowCursorX(int line, int sr, int col) {
        Content content = state.getContent();
        if (line < 0 || line >= content.lineCount()) return 0f;
        int lineLen = content.lineLength(line);
        int subRowStart = state.getConfig().wordWrap ? getSubRowStart(line, sr) : 0;
        subRowStart = Math.max(0, Math.min(subRowStart, lineLen));
        int targetCol = Math.max(0, Math.min(col, lineLen));
        if (targetCol <= subRowStart) return 0f;

        int effectiveTabSize = Math.max(1, state.getConfig().tabSize);
        float spaceW = spaceWidth > 0 ? spaceWidth : charWidth;
        float cx = 0f;
        int visualCol = 0;
        Paint paint = host.getTextPaint();

        ContentLine contentLine = content.getLine(line);
        if (paint != null && hasNonAscii(contentLine, subRowStart, targetCol)) {
            cx = measureNonAsciiCursorX(content.getLineCopy(line), subRowStart, targetCol, effectiveTabSize, spaceW, paint);
        } else {
            int i = subRowStart;
            while (i < targetCol) {
                int chunkLen = Math.min(targetCol - i, scratchChars.length);
                int copied = content.getLineChars(line, i, i + chunkLen, scratchChars);
                if (copied <= 0) {
                    break;
                }
                int j = 0;
                while (j < copied) {
                    char c = scratchChars[j];
                    if (c == '\t') {
                        int spaces = effectiveTabSize - (visualCol % effectiveTabSize);
                        cx += spaces * spaceW;
                        visualCol += spaces;
                        j++;
                    } else if (Character.isHighSurrogate(c)) {
                        char low = (j + 1 < copied)
                                ? scratchChars[j + 1]
                                : (i + j + 1 < targetCol && i + j + 1 < lineLen ? content.charAt(line, i + j + 1) : 0);
                        if (low != 0 && Character.isLowSurrogate(low)) {
                            surrogateBuffer[0] = c;
                            surrogateBuffer[1] = low;
                            cx += paint != null ? paint.measureText(surrogateBuffer, 0, 2) : charWidth * 2f;
                            visualCol += 2;
                            j += 2;
                        } else {
                            cx += charWidth;
                            visualCol++;
                            j++;
                        }
                    } else if (Character.isLowSurrogate(c)) {
                        j++;
                    } else {
                        cx += charWidth;
                        visualCol++;
                        j++;
                    }
                }
                i += j;
            }
        }

        List<HighlightToken> tokens = content.getLine(line).getTokens();
        if (tokens != null && !tokens.isEmpty()) {
            int tokIdx = findFirstTokenAtOrAfter(tokens, subRowStart);
            int tokenCount = tokens.size();
            for (int ti = tokIdx; ti < tokenCount; ti++) {
                HighlightToken t = tokens.get(ti);
                if (t.startCol >= targetCol) {
                    break;
                }
                if (t.hasPreviewColor) {
                    cx += charWidth * 1.2f;
                }
            }
        }
        return cx;
    }

    @NonNull
    public ContentPosition touchToPosition(float touchX, float touchY) {
        Content content = state.getContent();
        if (content.lineCount() == 0) {
            return ContentPosition.ZERO;
        }
        boolean wordWrap = state.getConfig().wordWrap;
        if (needsWrapArrayRebuild()) {
            invalidateAndRebuildVisualLayout();
        }
        int visualRow = (int) ((touchY + host.getScrollYPx() - host.getPaddingTopPx()) / lineHeightPx);
        int logicalLine = visualRowToLogicalLine(visualRow);
        logicalLine = Math.max(0, Math.min(logicalLine, content.lineCount() - 1));

        int lineLen = content.lineLength(logicalLine);
        int subRow = wordWrap ? Math.max(0, visualRow - visualRowOf(logicalLine)) : 0;
        int colOffset = wordWrap ? getSubRowStart(logicalLine, subRow) : 0;
        int colEnd = wordWrap ? getSubRowEnd(logicalLine, subRow) : lineLen;
        colOffset = Math.max(0, Math.min(colOffset, lineLen));
        colEnd = Math.max(colOffset, Math.min(colEnd, lineLen));

        float relativeX = touchX + (wordWrap ? 0 : host.getScrollXPx()) - host.getPaddingLeftPx();

        List<HighlightToken> tokens = content.getLine(logicalLine).getTokens();
        int tokenCount = tokens != null ? tokens.size() : 0;
        // Advance a monotonic pointer across tokens ordered by startCol to keep hit-testing O(log T + col).
        int tokIdx = tokenCount > 0 ? findFirstTokenAtOrAfter(tokens, colOffset) : 0;

        int effectiveTabSize = Math.max(1, state.getConfig().tabSize);
        float spaceW = spaceWidth > 0 ? spaceWidth : charWidth;
        float currentX = 0f;
        int visualCol = 0;
        int i = colOffset;
        Paint paint = host.getTextPaint();

        if (paint != null && hasNonAscii(content.getLine(logicalLine), colOffset, colEnd)) {
            int hitCol = touchToPositionNonAscii(content.getLineCopy(logicalLine), colOffset, colEnd,
                    relativeX, effectiveTabSize, spaceW, paint, tokens);
            return new ContentPosition(logicalLine, Math.max(0, Math.min(hitCol, lineLen)));
        }

        boolean done = false;
        while (i < colEnd && !done) {
            int chunkLen = Math.min(colEnd - i, scratchChars.length);
            int copied = content.getLineChars(logicalLine, i, i + chunkLen, scratchChars);
            if (copied <= 0) {
                break;
            }
            int j = 0;
            while (j < copied) {
                int absCol = i + j;
                char c = scratchChars[j];
                float circleExtra = 0f;
                if (tokenCount > 0) {
                    while (tokIdx < tokenCount && tokens.get(tokIdx).startCol < absCol) {
                        tokIdx++;
                    }
                    int scan = tokIdx;
                    while (scan < tokenCount && tokens.get(scan).startCol == absCol) {
                        if (tokens.get(scan).hasPreviewColor) {
                            circleExtra = charWidth * 1.2f;
                            break;
                        }
                        scan++;
                    }
                }

                float charAdvance;
                int colAdvance = 0;
                int charStep;
                if (c == '\t') {
                    int spacesToNextTab = effectiveTabSize - (visualCol % effectiveTabSize);
                    charAdvance = circleExtra + (spacesToNextTab * spaceW);
                    colAdvance = spacesToNextTab;
                    charStep = 1;
                } else if (Character.isHighSurrogate(c)) {
                    char low = (j + 1 < copied)
                            ? scratchChars[j + 1]
                            : (absCol + 1 < colEnd && absCol + 1 < lineLen ? content.charAt(logicalLine, absCol + 1) : 0);
                    if (low != 0 && Character.isLowSurrogate(low)) {
                        surrogateBuffer[0] = c;
                        surrogateBuffer[1] = low;
                        float pairW = paint != null ? paint.measureText(surrogateBuffer, 0, 2) : charWidth * 2f;
                        charAdvance = circleExtra + pairW;
                        colAdvance = 2;
                        charStep = 2;
                    } else {
                        charAdvance = circleExtra + charWidth;
                        colAdvance = 1;
                        charStep = 1;
                    }
                } else if (Character.isLowSurrogate(c)) {
                    charAdvance = circleExtra;
                    charStep = 1;
                } else {
                    charAdvance = circleExtra + charWidth;
                    colAdvance = 1;
                    charStep = 1;
                }

                if (relativeX < currentX + charAdvance / 2f) {
                    i = absCol;
                    done = true;
                    break;
                }
                currentX += charAdvance;
                visualCol += colAdvance;
                j += charStep;
            }
            if (!done) {
                i += j;
            }
        }

        int col = Math.max(0, Math.min(i, lineLen));
        return new ContentPosition(logicalLine, col);
    }

    private static boolean hasNonAscii(@NonNull ContentLine line, int start, int end) {
        int safeEnd = Math.min(end, line.length());
        for (int i = Math.max(0, start); i < safeEnd; i++) {
            if (line.charAt(i) >= 0x80) {
                return true;
            }
        }
        return false;
    }

    private float measureRunAdvanceCompat(@NonNull Paint paint,
                                          @NonNull String lineText,
                                          int segStart,
                                          int segEnd,
                                          int contextStart,
                                          int contextEnd,
                                          int targetCol) {
        if (targetCol <= segStart) {
            return 0f;
        }
        int clampedTarget = Math.min(targetCol, segEnd);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            float adv = paint.getRunAdvance(lineText, segStart, segEnd, contextStart, contextEnd, false, clampedTarget);
            if (adv > 0f || clampedTarget == segStart) {
                return adv;
            }
        }
        float measured = paint.measureText(lineText, segStart, clampedTarget);
        return measured > 0f ? measured : (clampedTarget - segStart) * charWidth;
    }

    private float measureNonAsciiCursorX(@NonNull String lineText,
                                         int subRowStart,
                                         int targetCol,
                                         int effectiveTabSize,
                                         float spaceW,
                                         @NonNull Paint paint) {
        float cx = 0f;
        int visualCol = 0;
        int i = subRowStart;
        int lineLen = lineText.length();
        while (i < targetCol && i < lineLen) {
            if (lineText.charAt(i) == '\t') {
                int spaces = effectiveTabSize - (visualCol % effectiveTabSize);
                cx += spaces * spaceW;
                visualCol += spaces;
                i++;
            } else {
                int segStart = i;
                while (i < lineLen && lineText.charAt(i) != '\t') {
                    i++;
                }
                int segEnd = i;
                int runTarget = Math.min(targetCol, segEnd);
                cx += measureRunAdvanceCompat(paint, lineText, segStart, segEnd, segStart, segEnd, runTarget);
                visualCol += (runTarget - segStart);
            }
        }
        return cx;
    }

    private int touchToPositionNonAscii(@NonNull String lineText,
                                        int colOffset,
                                        int colEnd,
                                        float relativeX,
                                        int effectiveTabSize,
                                        float spaceW,
                                        @NonNull Paint paint,
                                        @Nullable List<HighlightToken> tokens) {
        if (relativeX <= 0f || colOffset >= colEnd) {
            return colOffset;
        }
        int tokenCount = tokens != null ? tokens.size() : 0;
        int tokIdx = tokenCount > 0 ? findFirstTokenAtOrAfter(tokens, colOffset) : 0;
        float currentX = 0f;
        int visualCol = 0;
        int pos = colOffset;
        while (pos < colEnd) {
            float circleExtra = 0f;
            if (tokenCount > 0) {
                while (tokIdx < tokenCount && tokens.get(tokIdx).startCol < pos) {
                    tokIdx++;
                }
                int scan = tokIdx;
                while (scan < tokenCount && tokens.get(scan).startCol == pos) {
                    if (tokens.get(scan).hasPreviewColor) {
                        circleExtra = charWidth * 1.2f;
                        break;
                    }
                    scan++;
                }
            }
            if (lineText.charAt(pos) == '\t') {
                int spaces = effectiveTabSize - (visualCol % effectiveTabSize);
                float tabAdvance = circleExtra + spaces * spaceW;
                if (relativeX < currentX + tabAdvance * 0.5f) {
                    return pos;
                }
                currentX += tabAdvance;
                visualCol += spaces;
                pos++;
            } else {
                int nextPos = TextBoundaries.stepRight(lineText, pos);
                if (nextPos > colEnd) {
                    nextPos = colEnd;
                }
                float glyphW = circleExtra + measureRunAdvanceCompat(paint, lineText, pos, nextPos, colOffset, colEnd, nextPos);
                if (relativeX < currentX + glyphW * 0.5f) {
                    return pos;
                }
                currentX += glyphW;
                visualCol += (nextPos - pos);
                pos = nextPos;
            }
        }
        return TextBoundaries.snapBoundary(lineText, colEnd, false);
    }

    @NonNull
    public int[] getCursorScreenCoords(int flatOffset) {
        Content content = state.getContent();
        if (content.lineCount() == 0) {
            return new int[]{0, 0, 0};
        }
        if (needsWrapArrayRebuild()) {
            invalidateAndRebuildVisualLayout();
        }
        int total = content.totalLength();
        int safeOffset = Math.max(0, Math.min(flatOffset, total));
        ContentPosition pos = content.positionAt(safeOffset);
        int line = Math.max(0, Math.min(pos.line, content.lineCount() - 1));
        int lineLen = content.lineLength(line);
        int col = Math.max(0, Math.min(pos.column, lineLen));
        int[] loc = new int[2];
        host.getWindowLocation(loc);
        boolean wordWrap = state.getConfig().wordWrap;
        int screenX = loc[0] + (int) (host.getPaddingLeftPx() + getCursorX(line, col))
                - (wordWrap ? 0 : host.getScrollXPx());
        int screenYTop = loc[1] + host.getPaddingTopPx() + absoluteVisualRow(line, col) * lineHeightPx
                - host.getScrollYPx();
        int screenYBottom = screenYTop + lineHeightPx;
        return new int[]{screenX, screenYTop, screenYBottom};
    }

    public void ensureCursorVisible() {
        ContentPosition cursor = state.getCursor();
        ensureCursorVisible(cursor.line, cursor.column);
    }

    public void ensureCursorVisible(int cursorLine, int cursorCol) {
        int viewH = host.getViewHeight();
        int viewW = host.getViewWidth();
        if (viewH <= 0 || viewW <= 0) return;

        int cursorVisualRow = absoluteVisualRow(cursorLine, cursorCol);
        int cursorYTop = host.getPaddingTopPx() + cursorVisualRow * lineHeightPx;
        int currentScrollY = host.getScrollYPx();
        int innerH = viewH - host.getPaddingTopPx() - host.getPaddingBottomPx();
        int newScrollY = clampViewportAxis(currentScrollY, cursorYTop, cursorYTop + lineHeightPx, lineHeightPx, innerH);

        int newScrollX = host.getScrollXPx();
        if (!state.getConfig().wordWrap) {
            int cursorXLeft = host.getPaddingLeftPx() + (int) getCursorX(cursorLine, cursorCol);
            int innerW = viewW - host.getPaddingLeftPx() - host.getPaddingRightPx();
            newScrollX = clampViewportAxis(newScrollX, cursorXLeft, cursorXLeft + (int) charWidth, (int) (charWidth * 4), innerW);
        }

        if (newScrollX != host.getScrollXPx() || newScrollY != currentScrollY) {
            host.scrollViewTo(newScrollX, newScrollY);
        }
    }

    private static int clampViewportAxis(int current, int start, int end, int buffer, int viewportSpan) {
        if (start - buffer < current) {
            return Math.max(0, start - buffer);
        }
        if (end + buffer > current + viewportSpan) {
            return end + buffer - viewportSpan;
        }
        return current;
    }
}
