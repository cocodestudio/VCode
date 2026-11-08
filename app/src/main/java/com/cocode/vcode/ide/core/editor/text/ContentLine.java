package com.cocode.vcode.ide.core.editor.text;

/**
 * A single logical line of text inside a {@link Content} document.
 *
 * <p>Backed by a Gap Buffer, providing O(1) time complexity for sequential character insertions
 * and deletions at the cursor. This solves massive performance bottlenecks on very long lines
 * (e.g. minified code) by avoiding O(N) array copies on every keystroke.
 *
 * <p>This class is <strong>not thread-safe</strong>. All mutations must occur under the write lock
 * of the owning {@link Content} instance, and all reads that need a stable snapshot must occur
 * under its read lock.
 */
public final class ContentLine implements CharSequence {

    private static final int MIN_CAPACITY = 32;
    public java.util.List<com.cocode.vcode.ide.core.editor.highlight.HighlightToken> tokens;
    char[] buffer;
    int gapStart;
    int gapEnd;
    int tokenizerStartState;
    int tokenizerEndState;
    private int utf8ByteLen;

    public ContentLine() {
        this.buffer = new char[MIN_CAPACITY];
        this.gapStart = 0;
        this.gapEnd = MIN_CAPACITY;
        this.tokenizerEndState = 0;
        this.utf8ByteLen = 0;
    }

    public ContentLine(CharSequence text) {
        int len = text.length();
        this.buffer = new char[Math.max(MIN_CAPACITY, len + MIN_CAPACITY)];
        int bytes = 0;
        for (int i = 0; i < len; i++) {
            char c = text.charAt(i);
            this.buffer[i] = c;
            bytes += utf8BytesForChar(c);
        }
        this.utf8ByteLen = bytes;
        this.gapStart = len;
        this.gapEnd = this.buffer.length;
        this.tokenizerEndState = 0;
    }

    ContentLine(char[] src, int offset, int count) {
        this.buffer = new char[Math.max(MIN_CAPACITY, count + MIN_CAPACITY)];
        System.arraycopy(src, offset, this.buffer, 0, count);
        int bytes = 0;
        for (int i = 0; i < count; i++) {
            bytes += utf8BytesForChar(src[offset + i]);
        }
        this.utf8ByteLen = bytes;
        this.gapStart = count;
        this.gapEnd = this.buffer.length;
        this.tokenizerEndState = 0;
    }

    private void moveGap(int target) {
        target = Math.max(0, Math.min(target, length()));
        if (target == gapStart) return;
        if (target < gapStart) {
            int moveCount = gapStart - target;
            System.arraycopy(buffer, target, buffer, gapEnd - moveCount, moveCount);
            gapStart -= moveCount;
            gapEnd -= moveCount;
        } else {
            int moveCount = target - gapStart;
            System.arraycopy(buffer, gapEnd, buffer, gapStart, moveCount);
            gapStart += moveCount;
            gapEnd += moveCount;
        }
    }

    private void ensureGapSize(int required) {
        if (gapEnd - gapStart >= required) return;
        int currentLength = length();
        int newCap = Math.max(currentLength + required + MIN_CAPACITY, buffer.length * 2);
        char[] newBuffer = new char[newCap];

        System.arraycopy(buffer, 0, newBuffer, 0, gapStart);
        int afterGapCount = buffer.length - gapEnd;
        int newGapEnd = newCap - afterGapCount;
        System.arraycopy(buffer, gapEnd, newBuffer, newGapEnd, afterGapCount);

        buffer = newBuffer;
        gapEnd = newGapEnd;
    }

    public void insert(int column, char[] src, int srcOffset, int count) {
        if (count <= 0) return;
        int col = Math.max(0, Math.min(column, length()));
        moveGap(col);
        ensureGapSize(count);
        System.arraycopy(src, srcOffset, buffer, gapStart, count);
        int addedBytes = 0;
        for (int i = 0; i < count; i++) {
            addedBytes += utf8BytesForChar(src[srcOffset + i]);
        }
        utf8ByteLen += addedBytes;
        gapStart += count;
        tokenizerEndState = 0;
    }

    public void insert(int column, CharSequence text) {
        int count = text.length();
        if (count == 0) return;
        int col = Math.max(0, Math.min(column, length()));
        moveGap(col);
        ensureGapSize(count);
        int addedBytes = 0;
        for (int i = 0; i < count; i++) {
            char c = text.charAt(i);
            buffer[gapStart + i] = c;
            addedBytes += utf8BytesForChar(c);
        }
        utf8ByteLen += addedBytes;
        gapStart += count;
        tokenizerEndState = 0;
    }

    public void delete(int startColumn, int endColumn) {
        int len = length();
        int s = Math.max(0, Math.min(len, startColumn));
        int e = Math.max(0, Math.min(len, endColumn));
        if (s >= e) return;
        int deletedBytes = 0;
        for (int i = s; i < e; i++) {
            deletedBytes += utf8BytesForChar(charAt(i));
        }
        moveGap(s);
        gapEnd += (e - s);
        utf8ByteLen -= deletedBytes;
        tokenizerEndState = 0;
    }

    void appendFrom(ContentLine other, int otherColumn) {
        int count = other.length() - otherColumn;
        if (count <= 0) return;
        moveGap(length());
        ensureGapSize(count);
        other.getChars(otherColumn, other.length(), buffer, gapStart);
        int addedBytes = 0;
        for (int i = otherColumn; i < other.length(); i++) {
            addedBytes += utf8BytesForChar(other.charAt(i));
        }
        utf8ByteLen += addedBytes;
        gapStart += count;
        tokenizerEndState = 0;
    }

    ContentLine splitAt(int column) {
        int len = length();
        int newLen = len - column;
        char[] tailBuffer = new char[Math.max(MIN_CAPACITY, newLen + MIN_CAPACITY)];
        getChars(column, len, tailBuffer, 0);
        ContentLine tail = new ContentLine(tailBuffer, 0, newLen);
        delete(column, len);
        return tail;
    }

    public char charAt(int column) {
        if (column < gapStart) return buffer[column];
        return buffer[column + (gapEnd - gapStart)];
    }

    public int length() {
        return buffer.length - (gapEnd - gapStart);
    }

    @androidx.annotation.NonNull
    @Override
    public CharSequence subSequence(int start, int end) {
        int len = end - start;
        if (len <= 0) return "";
        char[] dst = new char[len];
        getChars(start, end, dst, 0);
        return new String(dst);
    }

    public void getChars(int start, int end, char[] dest, int destOffset) {
        int count = end - start;
        if (start < gapStart) {
            int beforeGap = Math.min(count, gapStart - start);
            System.arraycopy(buffer, start, dest, destOffset, beforeGap);
            if (beforeGap < count) {
                System.arraycopy(buffer, gapEnd, dest, destOffset + beforeGap, count - beforeGap);
            }
        } else {
            System.arraycopy(buffer, start + (gapEnd - gapStart), dest, destOffset, count);
        }
    }

    public void appendTo(StringBuilder sb, int start, int end) {
        int count = end - start;
        if (count <= 0) return;
        if (start < gapStart) {
            int beforeGap = Math.min(count, gapStart - start);
            sb.append(buffer, start, beforeGap);
            if (beforeGap < count) {
                sb.append(buffer, gapEnd, count - beforeGap);
            }
        } else {
            sb.append(buffer, start + (gapEnd - gapStart), count);
        }
    }

    public void appendTo(StringBuilder sb) {
        appendTo(sb, 0, length());
    }

    public String toLineString() {
        int len = length();
        if (len == 0) return "";
        char[] tmp = new char[len];
        getChars(0, len, tmp, 0);
        return new String(tmp);
    }

    public int getTokenizerEndState() {
        return tokenizerEndState;
    }

    public void setTokenizerEndState(int state) {
        this.tokenizerEndState = state;
    }

    public int getTokenizerStartState() {
        return tokenizerStartState;
    }

    public void setTokenizerStartState(int state) {
        this.tokenizerStartState = state;
    }

    /**
     * Returns the total UTF-8 byte length of this line, maintained incrementally.
     */
    public int getUtf8ByteLength() {
        return utf8ByteLen;
    }

    /**
     * Converts a UTF-16 column index on this line into its exact UTF-8 byte offset
     * without heap or string allocations.
     *
     * @param utf16Col column index in UTF-16 code units
     * @return exact byte offset in UTF-8
     */
    public int getUtf8ByteOffset(int utf16Col) {
        int len = length();
        int col = Math.max(0, Math.min(utf16Col, len));
        if (col == 0) return 0;
        if (col == len) return utf8ByteLen;

        int offset = 0;
        int firstPart = Math.min(col, gapStart);
        for (int i = 0; i < firstPart; i++) {
            offset += utf8BytesForChar(buffer[i]);
        }
        if (col > gapStart) {
            int secondPart = col - gapStart;
            int startIdx = gapEnd;
            for (int i = 0; i < secondPart; i++) {
                offset += utf8BytesForChar(buffer[startIdx + i]);
            }
        }
        return offset;
    }

    /**
     * Determines the UTF-8 byte length for a given UTF-16 character.
     * High surrogates contribute 4 bytes, low surrogates contribute 0 bytes,
     * ensuring that surrogate pairs are measured as 4 bytes in total.
     */
    public static int utf8BytesForChar(char c) {
        if (c <= 0x7F) {
            return 1;
        } else if (c <= 0x7FF) {
            return 2;
        } else if (Character.isHighSurrogate(c)) {
            return 4;
        } else if (Character.isLowSurrogate(c)) {
            return 0;
        } else {
            return 3;
        }
    }
}
