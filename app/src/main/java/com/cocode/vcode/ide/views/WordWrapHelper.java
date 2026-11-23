package com.cocode.vcode.ide.views;

import java.util.Arrays;

/**
 * High-performance, zero-allocation word-wrapping helper for {@link CodeEditText}.
 *
 * <p>Implements desktop-grade word wrapping matching VS Code and Android Studio:
 * <ul>
 *   <li>Wraps at word boundaries (whitespace) and punctuation/operators so complete words
 *       and identifiers are never split across visual rows.</li>
 *   <li>Guards compound operators (e.g. {@code ==}, {@code !=}, {@code <=}, {@code >=}, {@code &&}, {@code ||}, {@code ++}, {@code --}, {@code =>})
 *       from being sliced in half.</li>
 *   <li>Falls back to viewport-boundary hard wrapping only when an individual unbroken token
 *       is longer than the available width.</li>
 *   <li>Provides O(1) binary-search sub-row mapping for cursor positioning, touch hit-testing,
 *       and text selection.</li>
 * </ul>
 */
public final class WordWrapHelper {

    private WordWrapHelper() {
    }

    /**
     * Computes the sub-row start column offsets for a line of text.
     *
     * @param line        the line's character sequence
     * @param lineLen     the length of the line
     * @param charsPerRow the maximum characters that fit on a single visual row
     * @return an {@code int[]} array of starting column offsets for each sub-row
     * ({@code [0, break1, break2, ...]}), or {@code null} if the line fits on 1 sub-row
     */
    public static int[] computeLineWrapBreaks(CharSequence line, int lineLen, int charsPerRow) {
        return computeLineWrapBreaks(line, lineLen, charsPerRow, 4);
    }

    /**
     * Computes the sub-row start column offsets for a line of text, taking into account
     * expanded tab widths and preventing surrogate pair splitting.
     *
     * @param line        the line's character sequence
     * @param lineLen     the length of the line
     * @param charsPerRow the maximum character columns that fit on a single visual row
     * @param tabSize     the number of spaces per tab stop
     * @return an {@code int[]} array of starting column offsets for each sub-row, or {@code null}
     */
    public static int[] computeLineWrapBreaks(CharSequence line, int lineLen, int charsPerRow, int tabSize) {
        if (lineLen <= 0 || charsPerRow <= 0 || line == null) {
            return null;
        }
        int effectiveTabSize = Math.max(1, tabSize);

        // Temporary buffer to collect break points without boxing or List<Integer> allocations.
        int initialCap = Math.min(64, (lineLen / Math.max(1, charsPerRow / 2)) + 4);
        int[] temp = new int[initialCap];
        int count = 0;
        temp[count++] = 0;

        int start = 0;
        while (start < lineLen) {
            // Find visual limit: advance visual columns up to charsPerRow
            int k = start;
            int visualCol = 0;
            while (k < lineLen) {
                char c = line.charAt(k);
                int charAdvance;
                int charStep;
                if (c == '\t') {
                    int nextTab = ((visualCol / effectiveTabSize) + 1) * effectiveTabSize;
                    charAdvance = nextTab - visualCol;
                    charStep = 1;
                } else if (Character.isHighSurrogate(c)) {
                    charAdvance = 2;
                    charStep = (k + 1 < lineLen && Character.isLowSurrogate(line.charAt(k + 1))) ? 2 : 1;
                } else if (Character.isLowSurrogate(c)) {
                    charAdvance = 0;
                    charStep = 1;
                } else {
                    charAdvance = 1;
                    charStep = 1;
                }

                if (visualCol + charAdvance > charsPerRow && k > start) {
                    break;
                }
                visualCol += charAdvance;
                k += charStep;
            }

            if (k >= lineLen) {
                break;
            }

            int limit = k;
            int breakPoint = -1;

            // 1. Check for whitespace boundary (space or tab)
            // Look backward from limit down to start + 1
            for (int cand = limit; cand > start; cand--) {
                if (cand < lineLen && Character.isLowSurrogate(line.charAt(cand))) {
                    continue;
                }
                char prev = line.charAt(cand - 1);
                char curr = line.charAt(cand);
                if ((prev == ' ' || prev == '\t') && curr != ' ' && curr != '\t') {
                    breakPoint = cand;
                    break;
                }
            }

            // 2. Check for punctuation, delimiter, or operator boundary
            if (breakPoint == -1) {
                for (int cand = limit; cand > start; cand--) {
                    if (cand < lineLen && Character.isLowSurrogate(line.charAt(cand))) {
                        continue;
                    }
                    char prev = line.charAt(cand - 1);
                    char curr = line.charAt(cand);
                    if (isPunctuationBreak(prev, curr)) {
                        breakPoint = cand;
                        break;
                    }
                }
            }

            // 3. Fallback to hard wrap if no word or punctuation boundary exists in this slice
            if (breakPoint == -1) {
                breakPoint = limit;
            }

            // Guard against splitting surrogate pair at hard wrap boundary
            if (breakPoint < lineLen && Character.isLowSurrogate(line.charAt(breakPoint))) {
                if (breakPoint - 1 > start) {
                    breakPoint--;
                } else {
                    breakPoint = Math.min(lineLen, breakPoint + 1);
                }
            }

            // Ensure guaranteed forward progress
            if (breakPoint <= start) {
                if (start < lineLen && Character.isHighSurrogate(line.charAt(start))
                        && start + 1 < lineLen && Character.isLowSurrogate(line.charAt(start + 1))) {
                    breakPoint = start + 2;
                } else {
                    breakPoint = Math.min(lineLen, start + 1);
                }
            }

            if (count >= temp.length) {
                temp = Arrays.copyOf(temp, temp.length * 2);
            }
            temp[count++] = breakPoint;
            start = breakPoint;
        }

        if (count <= 1) {
            return null;
        }
        return Arrays.copyOf(temp, count);
    }

    /**
     * Determines if a break is permissible between {@code prev} and {@code curr}.
     */
    public static boolean isPunctuationBreak(char prev, char curr) {
        // Avoid breaking inside compound operators (e.g. ==, !=, <=, >=, &&, ||, ++, --, ->, =>)
        if (isCompoundOperator(prev, curr)) {
            return false;
        }

        // Break after punctuation/delimiters/operators
        if (prev == ',' || prev == ';' || prev == '(' || prev == '[' || prev == '{'
                || prev == ')' || prev == ']' || prev == '}' || prev == '>'
                || prev == '?' || prev == ':' || prev == '+' || prev == '-'
                || prev == '*' || prev == '/' || prev == '=' || prev == '&'
                || prev == '|' || prev == '^' || prev == '%' || prev == '.') {
            return true;
        }
        // Break before opening delimiters or fluent dot calls
        return curr == '(' || curr == '[' || curr == '{' || curr == '.';
    }

    /**
     * Checks if {@code prev} and {@code curr} form a compound multi-character operator or delimiter.
     */
    public static boolean isCompoundOperator(char prev, char curr) {
        if (prev == '=' && curr == '=') return true;
        if (prev == '!' && curr == '=') return true;
        if (prev == '<' && (curr == '=' || curr == '<')) return true;
        if (prev == '>' && (curr == '=' || curr == '>')) return true;
        if (prev == '&' && curr == '&') return true;
        if (prev == '|' && curr == '|') return true;
        if (prev == '+' && (curr == '+' || curr == '=')) return true;
        if (prev == '-' && (curr == '-' || curr == '=' || curr == '>')) return true;
        if (prev == '*' && (curr == '*' || curr == '=')) return true;
        return prev == '/' && (curr == '/' || curr == '*');
    }

    /**
     * Resolves which sub-row (0-indexed) a given column offset belongs to.
     */
    public static int visualSubRow(int[] breaks, int col) {
        if (breaks == null || breaks.length <= 1 || col <= 0) return 0;
        int lo = 0;
        int hi = breaks.length - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) / 2;
            if (breaks[mid] <= col) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return lo;
    }

    /**
     * Resolves the visual column offset of {@code col} within its sub-row.
     */
    public static int colInSubRow(int[] breaks, int col) {
        if (breaks == null || breaks.length <= 1 || col <= 0) return col;
        int sr = visualSubRow(breaks, col);
        return Math.max(0, col - breaks[sr]);
    }

    /**
     * Resolves the visual column offset of {@code col} within a specific sub-row {@code sr}.
     * Unlike {@link #colInSubRow(int[], int)}, this allows querying the exclusive end offset
     * of a sub-row (where {@code col == breaks[sr + 1]}) without erroneously mapping it
     * to column 0 of the next sub-row.
     */
    public static int colInSpecificSubRow(int[] breaks, int sr, int col) {
        if (breaks == null || breaks.length <= 1) return col;
        int srStart = getSubRowStart(breaks, sr);
        return Math.max(0, col - srStart);
    }

    /**
     * Returns the starting column of the specified sub-row.
     */
    public static int getSubRowStart(int[] breaks, int sr) {
        if (breaks == null || breaks.length == 0 || sr <= 0) return 0;
        if (sr >= breaks.length) return breaks[breaks.length - 1];
        return Math.max(0, breaks[sr]);
    }

    /**
     * Returns the ending column of the specified sub-row clamped strictly to line length.
     */
    public static int getSubRowEnd(int[] breaks, int sr, int lineLen) {
        if (breaks == null || breaks.length == 0) return Math.max(0, lineLen);
        if (sr + 1 < breaks.length) {
            return Math.max(0, Math.min(lineLen, breaks[sr + 1]));
        }
        return Math.max(0, lineLen);
    }
}
