package com.cocode.vcode.ide.core.editor.text;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

/**
 * Pure-JVM helpers for Unicode surrogate-pair, CRLF, code-point, IME cursor-position,
 * and word/token boundary calculations.
 */
public final class TextBoundaries {

    /**
     * Half-open character range {@code [start, end)} in UTF-16 code units.
     */
    public static final class Range {
        public final int start;
        public final int end;

        public Range(int start, int end) {
            this.start = start;
            this.end = end;
        }

        public int length() {
            return Math.max(0, end - start);
        }

        public boolean isEmpty() {
            return start >= end;
        }

        @Override
        public boolean equals(@Nullable Object obj) {
            if (this == obj) return true;
            if (!(obj instanceof Range)) return false;
            Range other = (Range) obj;
            return start == other.start && end == other.end;
        }

        @Override
        public int hashCode() {
            return 31 * start + end;
        }

        @NonNull
        @Override
        public String toString() {
            return "[" + start + ", " + end + ")";
        }
    }

    private enum CharCategory {
        IDENTIFIER,
        WHITESPACE,
        PUNCTUATION
    }

    private TextBoundaries() {
    }

    /**
     * Clamps {@code offset} strictly into {@code [0, text.length()]}.
     */
    public static int clampOffset(@Nullable CharSequence text, int offset) {
        if (text == null || text.length() == 0) {
            return 0;
        }
        if (offset < 0) return 0;
        int len = text.length();
        return Math.min(offset, len);
    }

    /**
     * Ensures {@code offset} does not land inside a UTF-16 surrogate pair or between
     * {@code '\r'} and {@code '\n'}.
     */
    public static int snapBoundary(@Nullable CharSequence text, int offset, boolean biasForward) {
        if (text == null || text.length() == 0) {
            return 0;
        }
        int clamped = clampOffset(text, offset);
        int len = text.length();
        if (clamped > 0 && clamped < len) {
            char prev = text.charAt(clamped - 1);
            char curr = text.charAt(clamped);
            boolean insideSurrogate = Character.isHighSurrogate(prev) && Character.isLowSurrogate(curr);
            boolean insideCrlf = prev == '\r' && curr == '\n';
            if (insideSurrogate || insideCrlf) {
                return biasForward ? clamped + 1 : clamped - 1;
            }
        }
        return clamped;
    }

    /**
     * Steps backward by one full Unicode code point or one atomic {@code "\r\n"} pair.
     */
    public static int stepLeft(@Nullable CharSequence text, int offset) {
        if (text == null || text.length() == 0) {
            return 0;
        }
        int pos = snapBoundary(text, offset, false);
        if (pos <= 0) {
            return 0;
        }
        if (pos >= 2 && text.charAt(pos - 1) == '\n' && text.charAt(pos - 2) == '\r') {
            return pos - 2;
        }
        int codePoint = Character.codePointBefore(text, pos);
        return Math.max(0, pos - Character.charCount(codePoint));
    }

    /**
     * Steps forward by one full Unicode code point or one atomic {@code "\r\n"} pair.
     */
    public static int stepRight(@Nullable CharSequence text, int offset) {
        if (text == null || text.length() == 0) {
            return 0;
        }
        int len = text.length();
        int pos = snapBoundary(text, offset, true);
        if (pos >= len) {
            return len;
        }
        if (pos + 1 < len && text.charAt(pos) == '\r' && text.charAt(pos + 1) == '\n') {
            return pos + 2;
        }
        int codePoint = Character.codePointAt(text, pos);
        return Math.min(len, pos + Character.charCount(codePoint));
    }

    /**
     * Walks {@code |codePointDelta|} code points backward (negative) or forward (positive),
     * clamping cleanly at {@code 0} and {@code text.length()} without splitting surrogate pairs
     * or {@code "\r\n"} pairs.
     */
    public static int offsetByCodePointsClamped(@Nullable CharSequence text,
                                                 int startOffset,
                                                 int codePointDelta) {
        if (text == null || text.length() == 0) {
            return 0;
        }
        int len = text.length();
        int pos = snapBoundary(text, startOffset, codePointDelta > 0);
        if (codePointDelta < 0) {
            int remaining = -codePointDelta;
            while (remaining > 0 && pos > 0) {
                pos = stepLeft(text, pos);
                remaining--;
            }
        } else if (codePointDelta > 0) {
            int remaining = codePointDelta;
            while (remaining > 0 && pos < len) {
                pos = stepRight(text, pos);
                remaining--;
            }
        }
        return pos;
    }

    /**
     * Resolves the resulting caret offset per the Android {@code InputConnection}
     * {@code newCursorPosition} contract for {@code commitText} and {@code setComposingText}.
     *
     * <p>Positive values are relative to the end of the inserted text
     * ({@code replaceStart + insertedLength + newCursorPosition - 1}); zero or negative values
     * are relative to the start ({@code replaceStart + newCursorPosition}).
     */
    public static int resolveImeCursorPosition(int replaceStart,
                                                 int insertedLength,
                                                 int newCursorPosition,
                                                 @Nullable CharSequence resultingText) {
        if (resultingText == null || resultingText.length() == 0) {
            return 0;
        }
        long safeStart = Math.max(0L, replaceStart);
        long safeInserted = Math.max(0L, insertedLength);
        long raw = newCursorPosition > 0
                ? safeStart + safeInserted + newCursorPosition - 1L
                : safeStart + newCursorPosition;
        int clamped;
        if (raw <= 0L) {
            clamped = 0;
        } else if (raw >= resultingText.length()) {
            clamped = resultingText.length();
        } else {
            clamped = (int) raw;
        }
        return snapBoundary(resultingText, clamped, newCursorPosition > 0);
    }

    /**
     * Returns the contiguous identifier, whitespace, or punctuation run containing {@code column},
     * aligned to full Unicode code-point boundaries.
     *
     * <p>When {@code column} sits between an identifier and another category, identifier wins so
     * double-tapping just after a word still selects the word.
     */
    @NonNull
    public static Range findWordOrTokenRange(@Nullable CharSequence line, int column) {
        if (line == null || line.length() == 0) {
            return new Range(0, 0);
        }
        int len = line.length();
        int col = snapBoundary(line, column, false);

        CharCategory rightCat = col < len ? classify(Character.codePointAt(line, col)) : null;
        CharCategory leftCat = col > 0 ? classify(Character.codePointBefore(line, col)) : null;

        int anchor;
        CharCategory targetCat;
        if (rightCat == CharCategory.IDENTIFIER) {
            anchor = col;
            targetCat = rightCat;
        } else if (leftCat == CharCategory.IDENTIFIER) {
            anchor = stepLeft(line, col);
            targetCat = leftCat;
        } else if (rightCat != null) {
            anchor = col;
            targetCat = rightCat;
        } else if (leftCat != null) {
            anchor = stepLeft(line, col);
            targetCat = leftCat;
        } else {
            return new Range(col, col);
        }

        int start = anchor;
        while (start > 0) {
            int cp = Character.codePointBefore(line, start);
            if (classify(cp) != targetCat) {
                break;
            }
            start -= Character.charCount(cp);
        }

        int end = stepRight(line, anchor);
        while (end < len) {
            int cp = Character.codePointAt(line, end);
            if (classify(cp) != targetCat) {
                break;
            }
            end += Character.charCount(cp);
        }
        return new Range(start, end);
    }

    /**
     * Finds the previous code-word boundary before {@code offset} without splitting surrogates.
     */
    public static int findPreviousWordBoundary(@Nullable CharSequence text, int offset) {
        if (text == null || text.length() == 0) {
            return 0;
        }
        int pos = snapBoundary(text, offset, false);
        while (pos > 0) {
            int cp = Character.codePointBefore(text, pos);
            if (!Character.isWhitespace(cp)) {
                break;
            }
            pos -= Character.charCount(cp);
        }
        if (pos <= 0) {
            return 0;
        }
        CharCategory cat = classify(Character.codePointBefore(text, pos));
        while (pos > 0) {
            int cp = Character.codePointBefore(text, pos);
            if (classify(cp) != cat) {
                break;
            }
            pos -= Character.charCount(cp);
        }
        return pos;
    }

    /**
     * Finds the next code-word boundary after {@code offset} without splitting surrogates.
     */
    public static int findNextWordBoundary(@Nullable CharSequence text, int offset) {
        if (text == null || text.length() == 0) {
            return 0;
        }
        int len = text.length();
        int pos = snapBoundary(text, offset, true);
        while (pos < len) {
            int cp = Character.codePointAt(text, pos);
            if (!Character.isWhitespace(cp)) {
                break;
            }
            pos += Character.charCount(cp);
        }
        if (pos >= len) {
            return len;
        }
        CharCategory cat = classify(Character.codePointAt(text, pos));
        while (pos < len) {
            int cp = Character.codePointAt(text, pos);
            if (classify(cp) != cat) {
                break;
            }
            pos += Character.charCount(cp);
        }
        return pos;
    }

    private static CharCategory classify(int codePoint) {
        if (Character.isLetterOrDigit(codePoint) || codePoint == '_' || codePoint == '$') {
            return CharCategory.IDENTIFIER;
        }
        if (Character.isWhitespace(codePoint)) {
            return CharCategory.WHITESPACE;
        }
        return CharCategory.PUNCTUATION;
    }
}
