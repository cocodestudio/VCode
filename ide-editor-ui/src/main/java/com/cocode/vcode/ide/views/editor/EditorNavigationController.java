package com.cocode.vcode.ide.views.editor;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentPosition;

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
        host.flushActiveComposingToUndo();
        Content content = state.getContent();
        if (content.lineCount() == 0) return;
        int safeLine = Math.max(0, Math.min(line, content.lineCount() - 1));
        int safeCol = Math.max(0, Math.min(col, content.lineLength(safeLine)));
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

        host.setCursorVisible(true);
        host.scheduleBlink();
        host.postEnsureCursorVisible();
        host.invalidateView();
        host.notifySelectionChanged();
    }

    public void moveCursorHorizontal(boolean right, boolean select) {
        host.flushActiveComposingToUndo();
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
            if (cursor.column < content.lineLength(cursor.line)) {
                setCursorPosition(cursor.line, cursor.column + 1, select);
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
                setCursorPosition(cursor.line, cursor.column - 1, select);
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
        host.flushActiveComposingToUndo();
        ContentPosition cursor = state.getCursor();
        ContentPosition selectionAnchor = state.getSelectionAnchor();
        if (!select && state.hasSelection() && selectionAnchor != null) {
            collapseToCursor(up ? ContentPosition.min(cursor, selectionAnchor)
                    : ContentPosition.max(cursor, selectionAnchor));
            return;
        }

        Content content = state.getContent();
        if (!state.getConfig().wordWrap) {
            int targetLine = up ? cursor.line - 1 : cursor.line + 1;
            while (targetLine >= 0 && targetLine < content.lineCount() && state.isLineInsideCollapsedBlock(targetLine)) {
                targetLine = up ? targetLine - 1 : targetLine + 1;
            }
            if (targetLine >= 0 && targetLine < content.lineCount()) {
                setCursorPosition(targetLine, Math.min(cursor.column, content.lineLength(targetLine)), select);
            }
            return;
        }

        int curVisRow = layout.absoluteVisualRow(cursor.line, cursor.column);
        int targetVisRow = up ? curVisRow - 1 : curVisRow + 1;
        if (targetVisRow >= 0 && targetVisRow < layout.getTotalVisualRows()) {
            moveCursorToVisualRow(targetVisRow, cursor, select);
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
            while (col < lineLen && Character.isWhitespace(content.charAt(line, col))) col++;
            if (col >= lineLen) return new ContentPosition(line, lineLen);
            boolean isWord = isWordChar(content.charAt(line, col));
            while (col < lineLen) {
                char ch = content.charAt(line, col);
                if (Character.isWhitespace(ch) || isWordChar(ch) != isWord) break;
                col++;
            }
            return new ContentPosition(line, col);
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
        while (col > 0 && Character.isWhitespace(content.charAt(line, col - 1))) col--;
        if (col <= 0) return new ContentPosition(line, 0);
        boolean isWord = isWordChar(content.charAt(line, col - 1));
        while (col > 0) {
            char ch = content.charAt(line, col - 1);
            if (Character.isWhitespace(ch) || isWordChar(ch) != isWord) break;
            col--;
        }
        return new ContentPosition(line, col);
    }

    public void moveCursorWord(boolean forward, boolean select) {
        host.flushActiveComposingToUndo();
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
            setCursorPosition(targetLine, Math.min(cursor.column, content.lineLength(targetLine)), select);
            return;
        }
        int curVisRow = layout.absoluteVisualRow(cursor.line, cursor.column);
        int targetVisRow = up ? Math.max(0, curVisRow - linesPerPage)
                : Math.min(layout.getTotalVisualRows() - 1, curVisRow + linesPerPage);
        moveCursorToVisualRow(targetVisRow, cursor, select);
    }

    public void setSelection(int index) {
        host.flushActiveComposingToUndo();
        Content content = state.getContent();
        ContentPosition pos = content.positionAt(Math.max(0, Math.min(index, content.totalLength())));
        host.unfoldRangesContaining(pos.line);
        host.setCursor(pos);
        host.setSelectionAnchor(null);
        host.setCursorVisible(true);
        host.scheduleBlink();
        host.postEnsureCursorVisible();
        host.invalidateView();
        host.notifySelectionChanged();
    }

    public void setSelection(int start, int end) {
        host.flushActiveComposingToUndo();
        Content content = state.getContent();
        int total = content.totalLength();
        if (start == end) {
            ContentPosition pos = content.positionAt(Math.max(0, Math.min(start, total)));
            host.unfoldRangesContaining(pos.line);
            host.setSelectionAnchor(null);
            host.setCursor(pos);
        } else {
            ContentPosition startPos = content.positionAt(Math.max(0, Math.min(start, total)));
            ContentPosition endPos = content.positionAt(Math.max(0, Math.min(end, total)));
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
        host.flushActiveComposingToUndo();
        host.setSelectionAnchor(ContentPosition.ZERO);
        host.setCursor(state.getContent().positionAt(state.getContent().totalLength()));
        host.invalidateView();
        host.notifySelectionChanged();
    }

    public void collapseSelection() {
        host.flushActiveComposingToUndo();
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
        host.flushActiveComposingToUndo();
        int targetLine = Math.max(0, Math.min(line - 1, content.lineCount() - 1));
        host.unfoldRangesContaining(targetLine);
        int lineLen = content.lineLength(targetLine);
        int targetCol = Math.max(0, Math.min(column > 0 ? column - 1 : 0, lineLen));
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
        host.setCursor(collapsed);
        host.setSelectionAnchor(null);
        host.setCursorVisible(true);
        host.scheduleBlink();
        host.postEnsureCursorVisible();
        host.invalidateView();
        host.notifySelectionChanged();
    }

    private void moveCursorToVisualRow(int targetVisRow, @NonNull ContentPosition cursor, boolean select) {
        int targetLine = layout.visualRowToLogicalLine(targetVisRow);
        int targetSubRow = targetVisRow - layout.visualRowOf(targetLine);
        int colOffset = layout.getSubRowStart(targetLine, targetSubRow);
        int colEnd = layout.getSubRowEnd(targetLine, targetSubRow);
        int subRowLen = Math.max(0, colEnd - colOffset);
        int colInSub = layout.colInSubRow(cursor.line, cursor.column);
        setCursorPosition(targetLine, colOffset + Math.min(colInSub, subRowLen), select);
    }

    private static boolean isWordChar(char ch) {
        return Character.isLetterOrDigit(ch) || ch == '_' || ch == '$';
    }
}
