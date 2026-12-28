package com.cocode.vcode.ide.views.editor;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.core.editor.text.TextBoundaries;

/**
 * Coordinates caret movement, word/line/document/page traversal, selection updates, and scroll-to
 * navigation against {@link EditorState} and {@link VisualLayoutEngine}.
 */
public final class EditorNavigationController {

    /**
     * Editor callbacks required after cursor or viewport navigation.
     */
    public interface Host {
        int getViewWidth();
        int getViewHeight();
        int getPaddingLeftPx();
        int getPaddingTopPx();
        int getPaddingRightPx();
        int getPaddingBottomPx();
        void flushActiveComposingToUndo();
        default void flushActiveComposingToUndo(boolean syncIme) { flushActiveComposingToUndo(); }
        void setCursor(@NonNull ContentPosition cursor);
        void setSelectionAnchor(@Nullable ContentPosition anchor);
        void setCursorVisible(boolean visible);
        void scheduleBlink();
        void ensureCursorVisible();
        void postEnsureCursorVisible();
        void scrollToCoords(int x, int y);
        void invalidateView();
        void notifySelectionChanged();
        default boolean unfoldRangesContaining(int line) { return false; }
    }

    private final EditorState state;
    private final VisualLayoutEngine layout;
    private final Host host;

    public EditorNavigationController(@NonNull EditorState state,
                                      @NonNull VisualLayoutEngine layout,
                                      @NonNull Host host) {
        this.state = state;
        this.layout = layout;
        this.host = host;
    }

    public void setCursorPosition(int line, int col, boolean select) {
        setCursorPositionInternal(line, col, select, true);
    }

    private void setCursorPositionInternal(int line, int col, boolean select, boolean clearPreferredX) {
        host.flushActiveComposingToUndo(false);
        if (clearPreferredX) {
            state.clearPreferredVisualX();
        }
        Content content = state.getContent();
        if (content.lineCount() == 0) return;
        int safeLine = Math.max(0, Math.min(line, content.lineCount() - 1));
        int lineLen = content.lineLength(safeLine);
        int clampedCol = Math.max(0, Math.min(col, lineLen));
        int safeCol = lineLen > 0
                ? TextBoundaries.snapBoundary(content.getLineCopy(safeLine), clampedCol, false)
                : 0;
        ContentPosition newPos = new ContentPosition(safeLine, safeCol);

        if (select) {
            if (state.getSelectionAnchor() == null) {
                host.setSelectionAnchor(state.getCursor());
            }
            host.setCursor(newPos);
        } else {
            host.setSelectionAnchor(null);
            host.setCursor(newPos);
        }

        host.setCursorVisible(!state.getConfig().readOnly);
        host.scheduleBlink();
        host.postEnsureCursorVisible();
        host.invalidateView();
        host.notifySelectionChanged();
    }

    public void moveCursorHorizontal(boolean right, boolean select) {
        host.flushActiveComposingToUndo(false);
        state.clearPreferredVisualX();
        ContentPosition cursor = state.getCursor();
        ContentPosition selectionAnchor = state.getSelectionAnchor();
        if (!select && state.hasSelection() && selectionAnchor != null) {
            collapseToCursor(right ? ContentPosition.max(cursor, selectionAnchor)
                    : ContentPosition.min(cursor, selectionAnchor));
            return;
        }
        Content content = state.getContent();
        int lineCount = content.lineCount();
        if (right) {
            int lineLen = content.lineLength(cursor.line);
            if (cursor.column < lineLen) {
                int nextCol = TextBoundaries.stepRight(content.getLineCopy(cursor.line), cursor.column);
                setCursorPosition(cursor.line, nextCol, select);
            } else {
                int nextLine = cursor.line + 1;
                while (nextLine < lineCount && state.isLineInsideCollapsedBlock(nextLine)) {
                    nextLine++;
                }
                if (nextLine < lineCount) {
                    setCursorPosition(nextLine, 0, select);
                }
            }
        } else {
            if (cursor.column > 0) {
                int prevCol = TextBoundaries.stepLeft(content.getLineCopy(cursor.line), cursor.column);
                setCursorPosition(cursor.line, prevCol, select);
            } else {
                int prevLine = cursor.line - 1;
                while (prevLine > 0 && state.isLineInsideCollapsedBlock(prevLine)) {
                    prevLine--;
                }
                if (prevLine >= 0 && !state.isLineInsideCollapsedBlock(prevLine)) {
                    setCursorPosition(prevLine, content.lineLength(prevLine), select);
                }
            }
        }
    }

    public void moveCursorVertical(boolean up, boolean select) {
        host.flushActiveComposingToUndo(false);
        ContentPosition cursor = state.getCursor();
        ContentPosition selectionAnchor = state.getSelectionAnchor();
        if (!select && state.hasSelection() && selectionAnchor != null) {
            collapseToCursor(up ? ContentPosition.min(cursor, selectionAnchor)
                    : ContentPosition.max(cursor, selectionAnchor));
            return;
        }

        float preferredX = state.getPreferredVisualX();
        if (preferredX < 0f) {
            preferredX = layout.getCursorX(cursor.line, cursor.column);
            state.setPreferredVisualX(preferredX);
        }

        Content content = state.getContent();
        if (!state.getConfig().wordWrap) {
            int targetLine = up ? cursor.line - 1 : cursor.line + 1;
            while (targetLine >= 0 && targetLine < content.lineCount() && state.isLineInsideCollapsedBlock(targetLine)) {
                targetLine = up ? targetLine - 1 : targetLine + 1;
            }
            if (targetLine >= 0 && targetLine < content.lineCount()) {
                int targetCol = resolveColumnForVisualX(targetLine, 0, content.lineLength(targetLine), preferredX);
                setCursorPositionInternal(targetLine, targetCol, select, false);
            }
            return;
        }

        int curVisRow = layout.absoluteVisualRow(cursor.line, cursor.column);
        int targetVisRow = up ? curVisRow - 1 : curVisRow + 1;
        if (targetVisRow >= 0 && targetVisRow < layout.getTotalVisualRows()) {
            moveCursorToVisualRowWithPreferredX(targetVisRow, preferredX, select);
        }
    }

    @NonNull
    public ContentPosition findWordBoundary(@NonNull ContentPosition from, boolean forward) {
        Content content = state.getContent();
        int line = from.line;
        int col = from.column;
        int lineLen = content.lineLength(line);

        if (forward) {
            if (col >= lineLen) {
                int nextLine = line + 1;
                int lineCount = content.lineCount();
                while (nextLine < lineCount && state.isLineInsideCollapsedBlock(nextLine)) {
                    nextLine++;
                }
                return nextLine < lineCount ? new ContentPosition(nextLine, 0) : from;
            }
            int nextCol = TextBoundaries.findNextWordBoundary(content.getLineCopy(line), col);
            return new ContentPosition(line, nextCol);
        }

        if (col <= 0) {
            int prevLine = line - 1;
            while (prevLine > 0 && state.isLineInsideCollapsedBlock(prevLine)) {
                prevLine--;
            }
            return (prevLine >= 0 && !state.isLineInsideCollapsedBlock(prevLine))
                    ? new ContentPosition(prevLine, content.lineLength(prevLine))
                    : from;
        }
        int prevCol = TextBoundaries.findPreviousWordBoundary(content.getLineCopy(line), col);
        return new ContentPosition(line, prevCol);
    }

    public void moveCursorWord(boolean forward, boolean select) {
        host.flushActiveComposingToUndo(false);
        state.clearPreferredVisualX();
        ContentPosition cursor = state.getCursor();
        ContentPosition selectionAnchor = state.getSelectionAnchor();
        if (!select && state.hasSelection() && selectionAnchor != null) {
            collapseToCursor(forward ? ContentPosition.max(cursor, selectionAnchor)
                    : ContentPosition.min(cursor, selectionAnchor));
            return;
        }
        ContentPosition target = findWordBoundary(cursor, forward);
        setCursorPosition(target.line, target.column, select);
    }

    public void moveCursorLineBoundary(boolean toStart, boolean select) {
        state.clearPreferredVisualX();
        ContentPosition cursor = state.getCursor();
        Content content = state.getContent();
        if (toStart) {
            int lineLen = content.lineLength(cursor.line);
            int firstNonWs = 0;
            while (firstNonWs < lineLen && Character.isWhitespace(content.charAt(cursor.line, firstNonWs))) {
                firstNonWs++;
            }
            int targetCol = (cursor.column == firstNonWs) ? 0 : firstNonWs;
            setCursorPosition(cursor.line, targetCol, select);
        } else {
            setCursorPosition(cursor.line, content.lineLength(cursor.line), select);
        }
    }

    public void moveCursorDocumentBoundary(boolean toStart, boolean select) {
        state.clearPreferredVisualX();
        if (toStart) {
            setCursorPosition(0, 0, select);
        } else {
            Content content = state.getContent();
            int lastLine = Math.max(0, content.lineCount() - 1);
            setCursorPosition(lastLine, content.lineLength(lastLine), select);
        }
    }

    public void moveCursorPage(boolean up, boolean select) {
        Content content = state.getContent();
        ContentPosition cursor = state.getCursor();
        float preferredX = state.getPreferredVisualX();
        if (preferredX < 0f) {
            preferredX = layout.getCursorX(cursor.line, cursor.column);
            state.setPreferredVisualX(preferredX);
        }
        int innerH = host.getViewHeight() - host.getPaddingTopPx() - host.getPaddingBottomPx();
        int linesPerPage = Math.max(1, innerH / Math.max(1, layout.getLineHeightPx()));
        if (!state.getConfig().wordWrap) {
            int lineCount = content.lineCount();
            int targetLine = up ? Math.max(0, cursor.line - linesPerPage)
                    : Math.min(lineCount - 1, cursor.line + linesPerPage);
            while (targetLine >= 0 && targetLine < lineCount && state.isLineInsideCollapsedBlock(targetLine)) {
                targetLine = up ? targetLine - 1 : targetLine + 1;
            }
            if (targetLine >= lineCount) {
                targetLine = lineCount - 1;
                while (targetLine > 0 && state.isLineInsideCollapsedBlock(targetLine)) {
                    targetLine--;
                }
            }
            if (targetLine < 0) {
                targetLine = 0;
            }
            int targetCol = resolveColumnForVisualX(targetLine, 0, content.lineLength(targetLine), preferredX);
            setCursorPositionInternal(targetLine, targetCol, select, false);
            return;
        }
        int curVisRow = layout.absoluteVisualRow(cursor.line, cursor.column);
        int targetVisRow = up ? Math.max(0, curVisRow - linesPerPage)
                : Math.min(layout.getTotalVisualRows() - 1, curVisRow + linesPerPage);
        moveCursorToVisualRowWithPreferredX(targetVisRow, preferredX, select);
    }

    public void setSelection(int index) {
        host.flushActiveComposingToUndo(false);
        state.clearPreferredVisualX();
        Content content = state.getContent();
        ContentPosition pos = content.positionAt(Math.max(0, Math.min(index, content.totalLength())));
        int safeCol = TextBoundaries.snapBoundary(content.getLineCopy(pos.line), pos.column, false);
        pos = new ContentPosition(pos.line, safeCol);
        host.unfoldRangesContaining(pos.line);
        host.setCursor(pos);
        host.setSelectionAnchor(null);
        host.setCursorVisible(!state.getConfig().readOnly);
        host.scheduleBlink();
        host.postEnsureCursorVisible();
        host.invalidateView();
        host.notifySelectionChanged();
    }

    public void setSelection(int start, int end) {
        host.flushActiveComposingToUndo(false);
        state.clearPreferredVisualX();
        Content content = state.getContent();
        int total = content.totalLength();
        if (start == end) {
            ContentPosition pos = content.positionAt(Math.max(0, Math.min(start, total)));
            pos = new ContentPosition(pos.line, TextBoundaries.snapBoundary(content.getLineCopy(pos.line), pos.column, false));
            host.unfoldRangesContaining(pos.line);
            host.setSelectionAnchor(null);
            host.setCursor(pos);
        } else {
            ContentPosition startPos = content.positionAt(Math.max(0, Math.min(start, total)));
            ContentPosition endPos = content.positionAt(Math.max(0, Math.min(end, total)));
            startPos = new ContentPosition(startPos.line, TextBoundaries.snapBoundary(content.getLineCopy(startPos.line), startPos.column, false));
            endPos = new ContentPosition(endPos.line, TextBoundaries.snapBoundary(content.getLineCopy(endPos.line), endPos.column, true));
            host.unfoldRangesContaining(startPos.line);
            host.unfoldRangesContaining(endPos.line);
            host.setSelectionAnchor(startPos);
            host.setCursor(endPos);
        }
        host.postEnsureCursorVisible();
        host.invalidateView();
        host.notifySelectionChanged();
    }

    public void selectAll() {
        host.flushActiveComposingToUndo(false);
        state.clearPreferredVisualX();
        host.setSelectionAnchor(ContentPosition.ZERO);
        host.setCursor(state.getContent().positionAt(state.getContent().totalLength()));
        host.invalidateView();
        host.notifySelectionChanged();
    }

    public void collapseSelection() {
        host.flushActiveComposingToUndo(false);
        state.clearPreferredVisualX();
        host.setSelectionAnchor(null);
        host.invalidateView();
        host.notifySelectionChanged();
    }

    public void scrollToOffset(int flatOffset) {
        ContentPosition pos = state.getContent().positionAt(flatOffset);
        host.unfoldRangesContaining(pos.line);
        int targetY = layout.visualRowOf(pos.line) * layout.getLineHeightPx();
        host.scrollToCoords(0, Math.max(0, targetY - host.getViewHeight() / 3));
    }

    public void goToPosition(int line, int column) {
        Content content = state.getContent();
        if (content.lineCount() == 0) return;
        host.flushActiveComposingToUndo(false);
        state.clearPreferredVisualX();
        int targetLine = Math.max(0, Math.min(line - 1, content.lineCount() - 1));
        host.unfoldRangesContaining(targetLine);
        int lineLen = content.lineLength(targetLine);
        int rawCol = Math.max(0, Math.min(column > 0 ? column - 1 : 0, lineLen));
        int targetCol = lineLen > 0
                ? TextBoundaries.snapBoundary(content.getLineCopy(targetLine), rawCol, false)
                : 0;
        host.setCursor(new ContentPosition(targetLine, targetCol));
        host.setSelectionAnchor(null);

        int lineHeightPx = layout.getLineHeightPx();
        int visualRow = layout.absoluteVisualRow(targetLine, targetCol);
        int targetScrollY = visualRow * lineHeightPx;
        int newScrollY = Math.max(0, targetScrollY - host.getViewHeight() / 3);

        int newScrollX = 0;
        if (!state.getConfig().wordWrap) {
            int cursorXLeft = host.getPaddingLeftPx() + (int) layout.getCursorX(targetLine, targetCol);
            int viewWidth = host.getViewWidth() - host.getPaddingLeftPx() - host.getPaddingRightPx();
            if (viewWidth > 0) {
                int bufferX = (int) (layout.getCharWidth() * 6);
                if (cursorXLeft + bufferX > viewWidth && cursorXLeft - bufferX >= 0) {
                    newScrollX = Math.max(0, cursorXLeft - viewWidth / 3);
                }
            }
        }

        host.scrollToCoords(newScrollX, newScrollY);
        host.setCursorVisible(true);
        host.scheduleBlink();
        host.invalidateView();
        host.notifySelectionChanged();
        host.postEnsureCursorVisible();
    }

    private void collapseToCursor(@NonNull ContentPosition collapsed) {
        state.clearPreferredVisualX();
        host.setCursor(collapsed);
        host.setSelectionAnchor(null);
        host.setCursorVisible(!state.getConfig().readOnly);
        host.scheduleBlink();
        host.postEnsureCursorVisible();
        host.invalidateView();
        host.notifySelectionChanged();
    }

    private void moveCursorToVisualRowWithPreferredX(int targetVisRow, float preferredX, boolean select) {
        int targetLine = layout.visualRowToLogicalLine(targetVisRow);
        int targetSubRow = targetVisRow - layout.visualRowOf(targetLine);
        int colStart = layout.getSubRowStart(targetLine, targetSubRow);
        int colEnd = layout.getSubRowEnd(targetLine, targetSubRow);
        int targetCol = resolveColumnForVisualX(targetLine, colStart, colEnd, preferredX);
        setCursorPositionInternal(targetLine, targetCol, select, false);
    }

    private int resolveColumnForVisualX(int line, int colStart, int colEnd, float targetX) {
        if (colEnd <= colStart || targetX <= 0f) {
            return colStart;
        }
        String lineText = state.getContent().getLineCopy(line);
        int bestCol = colStart;
        float bestDist = Float.MAX_VALUE;
        int col = colStart;
        int sr = state.getConfig().wordWrap ? layout.visualSubRow(line, colStart) : 0;
        while (col <= colEnd) {
            float x = layout.getSubRowCursorX(line, sr, col);
            float dist = Math.abs(x - targetX);
            if (dist < bestDist) {
                bestDist = dist;
                bestCol = col;
            } else if (x > targetX) {
                break;
            }
            if (col == colEnd) {
                break;
            }
            col = TextBoundaries.stepRight(lineText, col);
            if (col > colEnd) {
                col = colEnd;
            }
        }
        return TextBoundaries.snapBoundary(lineText, bestCol, false);
    }
}
