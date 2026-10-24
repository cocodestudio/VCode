package com.cocode.vcode.ide.core.lsp;

import com.cocode.vcode.ide.core.lsp.model.LspPosition;

import java.util.Arrays;

/**
 * High-performance line offset cache providing O(1) position ↔ flat offset mapping.
 * Precomputes line boundary offsets in a compact primitive int[] array to eliminate linear
 * string iteration across LSP document operations.
 */
public final class OffsetIndexCache {

    private final int[] lineStarts;
    private final int textLength;

    public OffsetIndexCache(CharSequence text) {
        if (text == null || text.length() == 0) {
            this.lineStarts = new int[]{0};
            this.textLength = 0;
            return;
        }

        this.textLength = text.length();
        int newlineCount = 0;
        for (int i = 0; i < textLength; i++) {
            if (text.charAt(i) == '\n') {
                newlineCount++;
            }
        }

        int[] starts = new int[newlineCount + 1];
        starts[0] = 0;
        int line = 1;
        for (int i = 0; i < textLength; i++) {
            if (text.charAt(i) == '\n') {
                starts[line++] = i + 1;
            }
        }
        this.lineStarts = starts;
    }

    public OffsetIndexCache(String text) {
        this((CharSequence) text);
    }

    public OffsetIndexCache(int[] lineStarts, int textLength) {
        this.lineStarts = (lineStarts != null && lineStarts.length > 0) ? lineStarts : new int[]{0};
        this.textLength = Math.max(textLength, 0);
    }

    /**
     * Incrementally updates line boundaries following a text edit.
     * For edits without newline mutations (e.g. single-character typing or word replacements),
     * shifts subsequent line boundary offsets by delta in O(lines) without buffer rescanning
     * or array allocations. Slices and splices boundary entries when newlines are added or removed.
     *
     * @param editStartOffset character offset where modification began
     * @param oldLength       length of replaced character span
     * @param newLength       length of newly inserted character span
     * @param insertedText    inserted character sequence, or null/empty for deletions
     * @return updated cache instance
     */
    public OffsetIndexCache update(int editStartOffset, int oldLength, int newLength, CharSequence insertedText) {
        if (editStartOffset < 0) editStartOffset = 0;
        if (editStartOffset > textLength) editStartOffset = textLength;
        if (oldLength < 0) oldLength = 0;
        if (editStartOffset + oldLength > textLength) oldLength = textLength - editStartOffset;
        if (newLength < 0) newLength = 0;

        int delta = newLength - oldLength;
        int newTotalLength = textLength + delta;
        if (newTotalLength < 0) newTotalLength = 0;

        int insertedNewlines = 0;
        if (insertedText != null && newLength > 0) {
            int len = Math.min(newLength, insertedText.length());
            for (int i = 0; i < len; i++) {
                if (insertedText.charAt(i) == '\n') {
                    insertedNewlines++;
                }
            }
        }

        int editEndOffset = editStartOffset + oldLength;
        int startLine = toLine(editStartOffset);

        int delStart = startLine + 1;
        while (delStart < lineStarts.length && lineStarts[delStart] <= editStartOffset) {
            delStart++;
        }

        int delEnd = delStart;
        while (delEnd < lineStarts.length && lineStarts[delEnd] <= editEndOffset) {
            delEnd++;
        }

        int deletedNewlines = delEnd - delStart;

        // Fast path: typing/deleting characters within a line without adding or removing newlines
        if (deletedNewlines == 0 && insertedNewlines == 0) {
            if (delta == 0) {
                return this;
            }
            int[] newStarts = lineStarts.clone();
            for (int i = delStart; i < newStarts.length; i++) {
                newStarts[i] += delta;
            }
            return new OffsetIndexCache(newStarts, newTotalLength);
        }

        // Multiline path: rebuild line starts array via array splice
        int newCount = lineStarts.length - deletedNewlines + insertedNewlines;
        if (newCount < 1) newCount = 1;
        int[] newStarts = new int[newCount];
        newStarts[0] = 0;

        int prefixCount = Math.min(delStart, newCount);
        if (prefixCount > 0) {
            System.arraycopy(lineStarts, 0, newStarts, 0, prefixCount);
        }

        int curIdx = delStart;
        if (insertedText != null && insertedNewlines > 0) {
            int len = Math.min(newLength, insertedText.length());
            for (int i = 0; i < len && curIdx < newCount; i++) {
                if (insertedText.charAt(i) == '\n') {
                    newStarts[curIdx++] = editStartOffset + i + 1;
                }
            }
        }

        int suffixSrc = delEnd;
        int suffixLen = lineStarts.length - suffixSrc;
        for (int i = 0; i < suffixLen && (curIdx + i) < newCount; i++) {
            newStarts[curIdx + i] = lineStarts[suffixSrc + i] + delta;
        }

        return new OffsetIndexCache(newStarts, newTotalLength);
    }

    /**
     * Returns the number of lines in the document (at least 1).
     */
    public int getLineCount() {
        return lineStarts.length;
    }

    /**
     * Returns the total text length in characters.
     */
    public int getTextLength() {
        return textLength;
    }

    /**
     * Returns the 0-based character offset of the start of the given line.
     */
    public int getLineStartOffset(int line) {
        if (line < 0 || line >= lineStarts.length) return -1;
        return lineStarts[line];
    }

    /**
     * Returns the 0-based character offset of the end of the given line (inclusive of line chars, exclusive of newline).
     */
    public int getLineEndOffset(int line) {
        if (line < 0 || line >= lineStarts.length) return -1;
        int nextStart = (line + 1 < lineStarts.length) ? lineStarts[line + 1] : textLength;
        return nextStart;
    }

    /**
     * Returns the line text without trailing line terminator.
     */
    public String getLine(CharSequence text, int line) {
        if (text == null || line < 0 || line >= lineStarts.length) return "";
        int start = lineStarts[line];
        int end = (line + 1 < lineStarts.length) ? lineStarts[line + 1] : text.length();
        if (end > start && text.charAt(end - 1) == '\n') {
            end--;
            if (end > start && text.charAt(end - 1) == '\r') {
                end--;
            }
        }
        return (start <= end && end <= text.length()) ? text.subSequence(start, end).toString() : "";
    }

    public String getLine(String text, int line) {
        return getLine((CharSequence) text, line);
    }

    /**
     * Converts a 0-based (line, character) coordinate to a flat character offset in O(1).
     * Returns -1 if line or character is invalid.
     */
    public int toOffset(int line, int character) {
        if (line < 0 || line >= lineStarts.length) return -1;
        if (character < 0) return -1;
        int start = lineStarts[line];
        int offset = start + character;
        return Math.min(offset, textLength);
    }

    /**
     * Converts an {@link LspPosition} to a flat character offset in O(1).
     */
    public int toOffset(LspPosition pos) {
        if (pos == null) return -1;
        return toOffset(pos.line, pos.character);
    }

    /**
     * Converts a flat character offset into an {@link com.cocode.vcode.ide.core.lsp.LspPosition}.
     */
    public com.cocode.vcode.ide.core.lsp.LspPosition toPosition(int offset) {
        if (offset <= 0 || textLength == 0) {
            return new com.cocode.vcode.ide.core.lsp.LspPosition(0, 0);
        }
        int target = Math.min(offset, textLength);
        int idx = Arrays.binarySearch(lineStarts, target);
        if (idx >= 0) {
            return new com.cocode.vcode.ide.core.lsp.LspPosition(idx, 0);
        }
        int line = (-idx - 1) - 1;
        if (line < 0) line = 0;
        int col = target - lineStarts[line];
        return new com.cocode.vcode.ide.core.lsp.LspPosition(line, col);
    }

    /**
     * Converts a flat character offset into a 0-based line number without object allocations.
     */
    public int toLine(int offset) {
        if (offset <= 0 || textLength == 0) {
            return 0;
        }
        int target = Math.min(offset, textLength);
        int idx = Arrays.binarySearch(lineStarts, target);
        if (idx >= 0) {
            return idx;
        }
        int line = (-idx - 1) - 1;
        return Math.max(0, line);
    }
}
