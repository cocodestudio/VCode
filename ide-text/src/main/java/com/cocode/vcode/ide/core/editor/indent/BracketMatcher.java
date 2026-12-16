package com.cocode.vcode.ide.core.editor.indent;

import com.cocode.vcode.ide.core.editor.highlight.HighlightToken;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.model.Problem;

import java.util.List;

/**
 * Utility for matching paired brackets, parentheses, and braces.
 * Supports rainbow brackets, nesting depth calculation, mismatch detection, and scope matching.
 */
public class BracketMatcher {

    private static final String OPEN_BRACKETS = "({[";
    private static final String CLOSE_BRACKETS = ")}]";
    private static final int MAX_SCAN_DISTANCE = 5000;
    private int cachedCursor = -1;
    private int cachedLength = -1;
    private MatchResult cachedMatch = null;
    private boolean hasCache = false;

    public static void applyRainbowBrackets(List<HighlightToken> tokens, String text, int[] colors, int initialDepth) {
        applyRainbowBrackets(tokens, text, colors, initialDepth, 0, 0, null);
    }

    public static void applyRainbowBrackets(List<HighlightToken> tokens, String text, int[] colors, int initialDepth, int startState) {
        applyRainbowBrackets(tokens, text, colors, initialDepth, startState, 0, null);
    }

    public static void applyRainbowBrackets(List<HighlightToken> tokens, String text, int[] colors, int initialDepth, int startState, int lineIndex) {
        applyRainbowBrackets(tokens, text, colors, initialDepth, startState, lineIndex, null);
    }

    public static void applyRainbowBrackets(List<HighlightToken> tokens, String text, int[] colors, int initialDepth, int startState, int lineIndex, FileType fileType) {
        if (text == null || colors == null || colors.length == 0 || tokens == null) return;

        boolean[] mask = computeStringCommentMask(text, 0, text.length(), startState, fileType);
        int depth = initialDepth;

        for (int i = 0; i < text.length(); i++) {
            if (mask[i]) continue;

            char c = text.charAt(i);
            boolean isOpen = c == '(' || c == '{' || c == '[';
            boolean isClose = c == ')' || c == '}' || c == ']';
            if (!isOpen && !isClose) continue;

            if (isOpen) {
                int colorIdx = Math.abs(depth) % colors.length;
                tokens.add(new HighlightToken(lineIndex, i, i + 1, colors[colorIdx], false));
                depth++;
            } else {
                depth = Math.max(0, depth - 1);
                int colorIdx = Math.abs(depth) % colors.length;
                tokens.add(new HighlightToken(lineIndex, i, i + 1, colors[colorIdx], false));
            }
        }
    }

    public static int computeBracketDepth(CharSequence text, int initialDepth) {
        return computeBracketDepth(text, initialDepth, 0, null);
    }

    public static int computeBracketDepth(CharSequence text, int initialDepth, int startState) {
        return computeBracketDepth(text, initialDepth, startState, null);
    }

    public static int computeBracketDepth(CharSequence text, int initialDepth, int startState, FileType fileType) {
        if (text == null) return initialDepth;
        boolean[] mask = computeStringCommentMask(text, 0, text.length(), startState, fileType);
        int depth = initialDepth;
        for (int i = 0; i < text.length(); i++) {
            if (mask[i]) continue;
            char c = text.charAt(i);
            if (c == '(' || c == '{' || c == '[') depth++;
            else if (c == ')' || c == '}' || c == ']') depth = Math.max(0, depth - 1);
        }
        return depth;
    }

    public static java.util.List<Problem> findMismatches(java.io.File file, String text) {
        java.util.List<Problem> problems = new java.util.ArrayList<>();
        if (text == null || text.isEmpty()) return problems;

        FileType fileType = (file != null) ? FileType.fromFile(file) : null;
        boolean[] mask = computeStringCommentMask(text, 0, text.length(), 0, fileType);

        java.util.List<int[]> stack = new java.util.ArrayList<>();
        // int[]: [type (1='(', 2='[', 3='{'), line, col]

        int line = 1;
        int col = 1;

        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (!mask[i]) {
                if (c == '(') {
                    stack.add(new int[]{1, line, col});
                } else if (c == '[') {
                    stack.add(new int[]{2, line, col});
                } else if (c == '{') {
                    stack.add(new int[]{3, line, col});
                } else if (c == ')') {
                    handleClosing(file, line, col, 1, "parenthesis", ')', '(', stack, problems);
                } else if (c == ']') {
                    handleClosing(file, line, col, 2, "bracket", ']', '[', stack, problems);
                } else if (c == '}') {
                    handleClosing(file, line, col, 3, "brace", '}', '{', stack, problems);
                }
            }

            if (c == '\n') {
                line++;
                col = 1;
            } else {
                col++;
            }
        }

        while (!stack.isEmpty()) {
            int[] pos = stack.remove(stack.size() - 1);
            String name = (pos[0] == 1) ? "parenthesis '('" : (pos[0] == 2) ? "bracket '['" : "brace '{'";
            problems.add(new Problem(file, pos[1], pos[2], 1, "Unclosed " + name, Problem.Severity.ERROR,
                    com.cocode.vcode.ide.core.diagnostic.ProblemCode.BRACKET_MISMATCH));
        }

        return problems;
    }

    private static void handleClosing(java.io.File file, int line, int col, int type, String name, char closeChar, char openChar,
                                      java.util.List<int[]> stack, java.util.List<Problem> problems) {
        if (stack.isEmpty()) {
            problems.add(new Problem(file, line, col, 1, "Unmatched closing " + name + " '" + closeChar + "'", Problem.Severity.ERROR,
                    com.cocode.vcode.ide.core.diagnostic.ProblemCode.BRACKET_MISMATCH));
            return;
        }

        int topIdx = stack.size() - 1;
        int[] top = stack.get(topIdx);
        if (top[0] == type) {
            stack.remove(topIdx);
            return;
        }

        // Look deeper in stack to see if the matching open bracket exists
        int matchIdx = -1;
        for (int k = topIdx - 1; k >= 0; k--) {
            if (stack.get(k)[0] == type) {
                matchIdx = k;
                break;
            }
        }

        if (matchIdx >= 0) {
            // Unclosed brackets exist between match and current closing
            while (stack.size() - 1 > matchIdx) {
                int[] unclosed = stack.remove(stack.size() - 1);
                String uName = (unclosed[0] == 1) ? "parenthesis '('" : (unclosed[0] == 2) ? "bracket '['" : "brace '{'";
                problems.add(new Problem(file, unclosed[1], unclosed[2], 1, "Unclosed " + uName, Problem.Severity.ERROR,
                        com.cocode.vcode.ide.core.diagnostic.ProblemCode.BRACKET_MISMATCH));
            }
            // Pop the matching open bracket
            stack.remove(matchIdx);
        } else {
            // Mismatched closing character
            String expectedClose = (top[0] == 1) ? "')'" : (top[0] == 2) ? "']'" : "'}'";
            problems.add(new Problem(file, line, col, 1,
                    "Mismatched closing " + name + " '" + closeChar + "': expected " + expectedClose,
                    Problem.Severity.ERROR,
                    com.cocode.vcode.ide.core.diagnostic.ProblemCode.BRACKET_MISMATCH));
        }
    }

    private static boolean isInStringOrComment(CharSequence text, int pos) {
        boolean inSingle = false, inDouble = false, inTemplate = false;
        boolean inLineComment = false, inBlockComment = false;
        int templateBraceDepth = 0;

        for (int i = 0; i < pos && i < text.length(); i++) {
            char c = text.charAt(i);
            char n = i < text.length() - 1 ? text.charAt(i + 1) : '\0';

            if (inLineComment) {
                if (c == '\n') inLineComment = false;
                continue;
            }
            if (inBlockComment) {
                if (c == '*' && n == '/') {
                    inBlockComment = false;
                    i++;
                }
                continue;
            }
            if (!inSingle && !inDouble && (!inTemplate || templateBraceDepth > 0)) {
                if (c == '/' && n == '/') {
                    inLineComment = true;
                    i++;
                    continue;
                }
                if (c == '/' && n == '*') {
                    inBlockComment = true;
                    i++;
                    continue;
                }
            }
            if (c == '\\') {
                i++;
                continue;
            } // skip escaped chars
            if (c == '\'' && !inDouble && (!inTemplate || templateBraceDepth > 0))
                inSingle = !inSingle;
            else if (c == '"' && !inSingle && (!inTemplate || templateBraceDepth > 0))
                inDouble = !inDouble;
            else if (!inSingle && !inDouble) {
                if (!inTemplate) {
                    if (c == '`') inTemplate = true;
                } else {
                    if (templateBraceDepth == 0) {
                        if (c == '$' && n == '{') {
                            templateBraceDepth = 1;
                            i++;
                            continue;
                        } else if (c == '`') {
                            inTemplate = false;
                        }
                    } else {
                        if (c == '{') templateBraceDepth++;
                        else if (c == '}') templateBraceDepth--;
                    }
                }
            }
        }
        return inSingle || inDouble || inLineComment || inBlockComment || (inTemplate && templateBraceDepth == 0);
    }

    private static boolean[] computeStringCommentMask(CharSequence text, int from, int to) {
        return computeStringCommentMask(text, from, to, 0, null);
    }

    private static boolean[] computeStringCommentMask(CharSequence text, int from, int to, int startState) {
        return computeStringCommentMask(text, from, to, startState, null);
    }

    public static boolean[] computeStringCommentMask(CharSequence text, int from, int to, int startState, FileType fileType) {
        if (fileType == FileType.CSS || fileType == FileType.SCSS) {
            return computeCssCommentMask(text, from, to, startState);
        } else if (fileType == FileType.HTML || fileType == FileType.SVG) {
            return computeHtmlCommentMask(text, from, to, startState);
        } else if (fileType == FileType.JSON || fileType == FileType.MANIFEST) {
            return computeJsonCommentMask(text, from, to, startState);
        } else if (fileType == FileType.FORMATTERRC) {
            return computeFormatterRcCommentMask(text, from, to, startState);
        } else if (fileType == FileType.MARKDOWN) {
            return computeMarkdownCommentMask(text, from, to, startState);
        } else if (fileType == FileType.YAML) {
            return computeYamlCommentMask(text, from, to, startState);
        } else if (fileType == FileType.TOML) {
            return computeTomlCommentMask(text, from, to, startState);
        } else if (fileType == FileType.ENV || fileType == FileType.GITCONFIG
                || fileType == FileType.GITIGNORE || fileType == FileType.GITATTRIBUTES) {
            return computeHashCommentMask(text, from, to, fileType == FileType.GITCONFIG);
        } else {
            return computeJsCommentMask(text, from, to, startState);
        }
    }

    private static boolean[] computeCssCommentMask(CharSequence text, int from, int to, int startState) {
        boolean[] mask = new boolean[to - from];
        boolean inBlockComment = (startState & 2) != 0;
        boolean inDouble = (startState & (1 << 13)) != 0;
        boolean inSingle = (startState & (1 << 14)) != 0;
        boolean inLineComment = false;

        for (int i = from; i < to; i++) {
            mask[i - from] = inBlockComment || inDouble || inSingle || inLineComment;

            char c = text.charAt(i);
            char n = (i + 1 < text.length()) ? text.charAt(i + 1) : '\0';

            if (inLineComment) {
                if (c == '\n') inLineComment = false;
                continue;
            }
            if (inBlockComment) {
                if (c == '*' && n == '/') {
                    inBlockComment = false;
                    mask[i - from] = true;
                    if (i + 1 < to) mask[i + 1 - from] = true;
                    i++;
                }
                continue;
            }
            if (c == '\\') {
                i++;
                continue;
            }
            if (inDouble) {
                if (c == '"') inDouble = false;
                continue;
            }
            if (inSingle) {
                if (c == '\'') inSingle = false;
                continue;
            }
            if (c == '/' && n == '*') {
                inBlockComment = true;
                mask[i - from] = true;
                if (i + 1 < to) mask[i + 1 - from] = true;
                i++;
                continue;
            }
            if (c == '/' && n == '/') {
                inLineComment = true;
                mask[i - from] = true;
                if (i + 1 < to) mask[i + 1 - from] = true;
                i++;
                continue;
            }
            if (c == '"') {
                inDouble = true;
                mask[i - from] = true;
                continue;
            }
            if (c == '\'') {
                inSingle = true;
                mask[i - from] = true;
                continue;
            }
        }
        return mask;
    }

    private static boolean[] computeHtmlCommentMask(CharSequence text, int from, int to, int startState) {
        int len = to - from;
        boolean[] mask = new boolean[len];
        if (len <= 0) return mask;

        // HtmlSyntaxHighlighter packs (inner << 5) | (outer & 0x1F)
        int outer = startState & 0x1F;
        int inner = startState >>> 5;

        int i = from;
        boolean isFirstWord = false;
        boolean isClosingTag = false;

        while (i < to) {
            if (outer == 5 || outer == 6 || outer == 20) { // STATE_STYLE_CONTENT / STATE_SCRIPT_CONTENT / STATE_SCRIPT_TS_CONTENT
                boolean isStyle = (outer == 5);
                String needle = isStyle ? "</style" : "</script";
                int closeIdx = findHtmlEmbeddedCloseTag(text, i, to, needle, isStyle, inner);
                int contentEnd = (closeIdx == -1) ? to : closeIdx;
                if (contentEnd > i) {
                    boolean[] subMask = isStyle
                            ? computeCssCommentMask(text, i, contentEnd, inner)
                            : computeJsCommentMask(text, i, contentEnd, inner);
                    System.arraycopy(subMask, 0, mask, i - from, contentEnd - i);
                }
                if (closeIdx == -1) {
                    return mask;
                }
                i = closeIdx;
                outer = 0;
                inner = 0;
                continue;
            }

            if (outer == 19) { // STATE_CDATA
                mask[i - from] = true;
                if (i + 2 < to && text.charAt(i) == ']' && text.charAt(i + 1) == ']' && text.charAt(i + 2) == '>') {
                    mask[i + 1 - from] = true;
                    mask[i + 2 - from] = true;
                    outer = 0;
                    i += 3;
                } else {
                    i++;
                }
                continue;
            }

            if (outer == 1) { // STATE_COMMENT
                mask[i - from] = true;
                if (i + 2 < to && text.charAt(i) == '-' && text.charAt(i + 1) == '-' && text.charAt(i + 2) == '>') {
                    mask[i + 1 - from] = true;
                    mask[i + 2 - from] = true;
                    outer = 0;
                    i += 3;
                } else {
                    i++;
                }
                continue;
            }

            boolean inDouble = (outer == 3 || outer == 9 || outer == 11 || outer == 13 || outer == 17 || outer == 22);
            boolean inSingle = (outer == 4 || outer == 10 || outer == 12 || outer == 14 || outer == 18 || outer == 23);
            if (inDouble || inSingle) {
                char quote = inDouble ? '"' : '\'';
                mask[i - from] = true;
                if (text.charAt(i) == quote) {
                    if (outer == 9 || outer == 10) outer = 7;
                    else if (outer == 11 || outer == 12) outer = 8;
                    else if (outer == 22 || outer == 23) outer = 21;
                    else outer = 2;
                }
                i++;
                continue;
            }

            char c = text.charAt(i);
            if (outer == 0) { // STATE_NORMAL
                if (c == '<') {
                    if (i + 9 <= to && regionMatchesIgnoreCase(text, i, "<![cdata[")) {
                        for (int k = 0; k < 9; k++) mask[i + k - from] = true;
                        outer = 19;
                        i += 9;
                    } else if (i + 3 < to && text.charAt(i + 1) == '!' && text.charAt(i + 2) == '-' && text.charAt(i + 3) == '-') {
                        for (int k = 0; k < 4; k++) mask[i + k - from] = true;
                        outer = 1;
                        i += 4;
                    } else {
                        outer = 2;
                        isFirstWord = true;
                        if (i + 1 < to && text.charAt(i + 1) == '/') {
                            isClosingTag = true;
                            i += 2;
                        } else {
                            isClosingTag = false;
                            i++;
                        }
                    }
                    continue;
                }
                i++;
                continue;
            }

            // Inside tag body: outer == 2, 7 (pending style), 8 (pending script), 15, 16
            if (outer == 15 || outer == 16) outer = 2;
            if (c == '>') {
                if (isClosingTag) outer = 0;
                else if (outer == 7) { outer = 5; inner = 0; }
                else if (outer == 8) { outer = 6; inner = 0; }
                else outer = 0;
                i++;
                continue;
            }
            if (c == '/' && i + 1 < to && text.charAt(i + 1) == '>') {
                outer = 0;
                i += 2;
                continue;
            }
            if (c == '"') {
                mask[i - from] = true;
                outer = (outer == 7) ? 9 : (outer == 8) ? 11 : 3;
                i++;
                continue;
            }
            if (c == '\'') {
                mask[i - from] = true;
                outer = (outer == 7) ? 10 : (outer == 8) ? 12 : 4;
                i++;
                continue;
            }
            if (isFirstWord && (Character.isLetter(c) || c == '!' || c == '-' || c == '_' || c == ':')) {
                int j = i;
                while (j < to) {
                    char ch = text.charAt(j);
                    if (Character.isLetterOrDigit(ch) || ch == '-' || ch == '_' || ch == ':') j++;
                    else break;
                }
                isFirstWord = false;
                if (!isClosingTag) {
                    if (j - i == 5 && regionMatchesIgnoreCase(text, i, "style")) outer = 7;
                    else if (j - i == 6 && regionMatchesIgnoreCase(text, i, "script")) outer = 8;
                }
                i = j;
                continue;
            }
            i++;
        }
        return mask;
    }

    private static int findHtmlEmbeddedCloseTag(CharSequence text, int from, int to, String needle, boolean isStyle, int startInner) {
        int nLen = needle.length();
        int searchFrom = from;
        while (searchFrom <= to - nLen) {
            int idx = -1;
            for (int i = searchFrom; i <= to - nLen; i++) {
                if (regionMatchesIgnoreCase(text, i, needle)) {
                    idx = i;
                    break;
                }
            }
            if (idx == -1) return -1;
            if (idx == from) return idx;
            boolean[] prefixMask = isStyle
                    ? computeCssCommentMask(text, from, idx, startInner)
                    : computeJsCommentMask(text, from, idx, startInner);
            if (!prefixMask[prefixMask.length - 1]) {
                return idx;
            }
            searchFrom = idx + nLen;
        }
        return -1;
    }

    private static boolean regionMatchesIgnoreCase(CharSequence text, int offset, String needle) {
        int nLen = needle.length();
        if (offset < 0 || offset + nLen > text.length()) return false;
        for (int k = 0; k < nLen; k++) {
            if (Character.toLowerCase(text.charAt(offset + k)) != needle.charAt(k)) {
                return false;
            }
        }
        return true;
    }

    private static boolean[] computeJsonCommentMask(CharSequence text, int from, int to, int startState) {
        boolean[] mask = new boolean[to - from];
        boolean inDouble = (startState == 1);
        boolean inLineComment = false;

        for (int i = from; i < to; i++) {
            mask[i - from] = inDouble || inLineComment;

            char c = text.charAt(i);
            char n = (i + 1 < text.length()) ? text.charAt(i + 1) : '\0';

            if (inLineComment) {
                if (c == '\n') inLineComment = false;
                continue;
            }
            if (c == '\\') {
                i++;
                continue;
            }
            if (inDouble) {
                if (c == '"') inDouble = false;
                continue;
            }
            if (c == '/' && n == '/') {
                inLineComment = true;
                mask[i - from] = true;
                if (i + 1 < to) mask[i + 1 - from] = true;
                i++;
                continue;
            }
            if (c == '"') {
                inDouble = true;
                mask[i - from] = true;
                continue;
            }
        }
        return mask;
    }

    private static boolean[] computeFormatterRcCommentMask(CharSequence text, int from, int to, int startState) {
        int outer = startState & 0x1;
        int inner = startState >>> 1;
        boolean useJson = (outer == 1) || looksLikeJsonLine(text, from, to);
        return useJson
                ? computeJsonCommentMask(text, from, to, inner)
                : computeYamlCommentMask(text, from, to, inner);
    }

    private static boolean looksLikeJsonLine(CharSequence text, int from, int to) {
        int i = from;
        while (i < to && Character.isWhitespace(text.charAt(i))) i++;
        if (i >= to) return false;
        char c = text.charAt(i);
        if (c == '{' || c == '}' || c == '[' || c == ']' || c == '"') return true;
        return c == '/' && i + 1 < to && (text.charAt(i + 1) == '/' || text.charAt(i + 1) == '*');
    }

    private static boolean[] computeYamlCommentMask(CharSequence text, int from, int to, int startState) {
        int len = to - from;
        boolean[] mask = new boolean[len];
        if (len <= 0) return mask;

        int blockIndent = (startState > 0) ? (startState & 0xFF) : -1;
        int indent = from;
        while (indent < to && (text.charAt(indent) == ' ' || text.charAt(indent) == '\t')) indent++;
        if (blockIndent >= 0 && (indent >= to || (indent - from) > blockIndent)) {
            java.util.Arrays.fill(mask, true);
            return mask;
        }

        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = from; i < to; i++) {
            mask[i - from] = inSingle || inDouble;
            char c = text.charAt(i);
            if (inDouble) {
                if (c == '\\') { i++; continue; }
                if (c == '"') inDouble = false;
            } else if (inSingle) {
                if (c == '\'') inSingle = false;
            } else if (c == '#' && (i == from || Character.isWhitespace(text.charAt(i - 1)))) {
                for (int k = i; k < to; k++) mask[k - from] = true;
                break;
            } else if (c == '"') {
                inDouble = true;
                mask[i - from] = true;
            } else if (c == '\'') {
                inSingle = true;
                mask[i - from] = true;
            }
        }
        return mask;
    }

    private static boolean[] computeTomlCommentMask(CharSequence text, int from, int to, int startState) {
        int len = to - from;
        boolean[] mask = new boolean[len];
        if (len <= 0) return mask;

        int state = startState;
        int i = from;
        if (state == 1 || state == 2) {
            String delim = (state == 1) ? "\"\"\"" : "'''";
            int end = indexOfSubseq(text, delim, i, to);
            int maskEnd = (end == -1) ? to : end + 3;
            for (int k = i; k < maskEnd; k++) mask[k - from] = true;
            if (end == -1) return mask;
            i = maskEnd;
        }

        while (i < to) {
            char c = text.charAt(i);
            if (c == '#') {
                for (int k = i; k < to; k++) mask[k - from] = true;
                break;
            }
            if (c == '"' && i + 2 < to && text.charAt(i + 1) == '"' && text.charAt(i + 2) == '"') {
                int end = indexOfSubseq(text, "\"\"\"", i + 3, to);
                int maskEnd = (end == -1) ? to : end + 3;
                for (int k = i; k < maskEnd; k++) mask[k - from] = true;
                i = maskEnd;
                continue;
            }
            if (c == '\'' && i + 2 < to && text.charAt(i + 1) == '\'' && text.charAt(i + 2) == '\'') {
                int end = indexOfSubseq(text, "'''", i + 3, to);
                int maskEnd = (end == -1) ? to : end + 3;
                for (int k = i; k < maskEnd; k++) mask[k - from] = true;
                i = maskEnd;
                continue;
            }
            if (c == '"' || c == '\'') {
                mask[i - from] = true;
                int j = i + 1;
                while (j < to) {
                    mask[j - from] = true;
                    if (c == '"' && text.charAt(j) == '\\') {
                        if (j + 1 < to) mask[j + 1 - from] = true;
                        j += 2;
                        continue;
                    }
                    if (text.charAt(j) == c) {
                        j++;
                        break;
                    }
                    j++;
                }
                i = j;
                continue;
            }
            i++;
        }
        return mask;
    }

    private static boolean[] computeHashCommentMask(CharSequence text, int from, int to, boolean allowSemicolonComment) {
        int len = to - from;
        boolean[] mask = new boolean[len];
        if (len <= 0) return mask;

        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = from; i < to; i++) {
            mask[i - from] = inSingle || inDouble;
            char c = text.charAt(i);
            if (inDouble) {
                if (c == '\\') { i++; continue; }
                if (c == '"') inDouble = false;
            } else if (inSingle) {
                if (c == '\'') inSingle = false;
            } else if (c == '#' || (allowSemicolonComment && c == ';')) {
                for (int k = i; k < to; k++) mask[k - from] = true;
                break;
            } else if (c == '"') {
                inDouble = true;
                mask[i - from] = true;
            } else if (c == '\'') {
                inSingle = true;
                mask[i - from] = true;
            }
        }
        return mask;
    }

    private static int indexOfSubseq(CharSequence text, String needle, int from, int to) {
        int nLen = needle.length();
        for (int i = from; i <= to - nLen; i++) {
            boolean match = true;
            for (int k = 0; k < nLen; k++) {
                if (text.charAt(i + k) != needle.charAt(k)) {
                    match = false;
                    break;
                }
            }
            if (match) return i;
        }
        return -1;
    }

    private static boolean[] computeMarkdownCommentMask(CharSequence text, int from, int to, int startState) {
        int len = to - from;
        boolean[] mask = new boolean[len];
        if (len <= 0) return mask;

        int mode = startState & 0xF;
        int inner = startState >>> 4;

        if (mode >= 1 && mode <= 7) {
            int indent = from;
            while (indent < to && Character.isWhitespace(text.charAt(indent))) indent++;
            int bt = indent;
            while (bt < to && text.charAt(bt) == '`') bt++;
            if (bt - indent >= 3) {
                java.util.Arrays.fill(mask, true);
                return mask;
            }
            if (mode == 2 || mode == 3) {
                return computeJsCommentMask(text, from, to, inner);
            }
            if (mode == 4) {
                return computeCssCommentMask(text, from, to, inner);
            }
            if (mode == 5) {
                return computeHtmlCommentMask(text, from, to, inner);
            }
            if (mode == 6) {
                return computeJsonCommentMask(text, from, to, inner);
            }
            java.util.Arrays.fill(mask, true);
            return mask;
        }

        if (mode == 8) {
            java.util.Arrays.fill(mask, true);
            return mask;
        }

        // Normal Markdown prose: mask opening ``` fences and inline `...` code spans
        int fenceIndent = from;
        while (fenceIndent < to && fenceIndent - from < 3 && text.charAt(fenceIndent) == ' ') fenceIndent++;
        if (to - fenceIndent >= 3 && text.charAt(fenceIndent) == '`'
                && text.charAt(fenceIndent + 1) == '`' && text.charAt(fenceIndent + 2) == '`') {
            java.util.Arrays.fill(mask, true);
            return mask;
        }

        boolean inInlineCode = false;
        for (int i = from; i < to; i++) {
            char c = text.charAt(i);
            if (!inInlineCode && c == '\\' && i + 1 < to) {
                i++;
                continue;
            }
            if (c == '`') {
                mask[i - from] = true;
                inInlineCode = !inInlineCode;
                continue;
            }
            mask[i - from] = inInlineCode;
        }
        return mask;
    }

    private static int getJsBraceDepthAt(int braceStack, int level) {
        if (level <= 0 || level > 4) return 0;
        return (braceStack >>> ((level - 1) * 6)) & 0x3F;
    }

    private static int setJsBraceDepthAt(int braceStack, int level, int depth) {
        if (level <= 0 || level > 4) return braceStack;
        int shift = (level - 1) * 6;
        int mask = 0x3F << shift;
        return (braceStack & ~mask) | ((Math.max(0, Math.min(depth, 63)) & 0x3F) << shift);
    }

    private static boolean[] computeJsCommentMask(CharSequence text, int from, int to, int startState) {
        boolean[] mask = new boolean[to - from];
        int mode = startState & 0x7;
        int templateDepth = (startState >>> 3) & 0x7;
        int braceStack = (startState >>> 6) & 0xFFFFFF;
        if (mode == 4 && templateDepth == 0) {
            templateDepth = 1;
        }

        boolean inSingle = (mode == 3);
        boolean inDouble = (mode == 2);
        boolean inBlockComment = (mode == 1);
        boolean inTemplate = (mode == 4 || mode == 5 || templateDepth > 0);
        boolean inLineComment = false;
        boolean inHtmlComment = false;
        int templateBraceDepth = (mode == 5) ? Math.max(1, getJsBraceDepthAt(braceStack, templateDepth)) : getJsBraceDepthAt(braceStack, templateDepth);

        for (int i = from; i < to; i++) {
            mask[i - from] = inSingle || inDouble || inLineComment || inBlockComment || inHtmlComment || (inTemplate && templateBraceDepth == 0);

            char c = text.charAt(i);
            char n = (i + 1 < text.length()) ? text.charAt(i + 1) : '\0';

            if (inLineComment) {
                if (c == '\n') inLineComment = false;
                continue;
            }
            if (inBlockComment) {
                if (c == '*' && n == '/') {
                    inBlockComment = false;
                    mask[i - from] = true;
                    if (i + 1 < to) mask[i + 1 - from] = true;
                    i++;
                }
                continue;
            }
            if (inHtmlComment) {
                if (c == '-' && n == '-' && i + 2 < text.length() && text.charAt(i + 2) == '>') {
                    inHtmlComment = false;
                    mask[i - from] = true;
                    if (i + 1 < to) mask[i + 1 - from] = true;
                    if (i + 2 < to) mask[i + 2 - from] = true;
                    i += 2;
                }
                continue;
            }
            if (!inSingle && !inDouble && (!inTemplate || templateBraceDepth > 0)) {
                if (c == '<' && n == '!' && i + 3 < text.length() && text.charAt(i + 2) == '-' && text.charAt(i + 3) == '-') {
                    inHtmlComment = true;
                    mask[i - from] = true;
                    if (i + 1 < to) mask[i + 1 - from] = true;
                    if (i + 2 < to) mask[i + 2 - from] = true;
                    if (i + 3 < to) mask[i + 3 - from] = true;
                    i += 3;
                    continue;
                }
                if (c == '/' && n == '/') {
                    inLineComment = true;
                    mask[i - from] = true;
                    if (i + 1 < to) mask[i + 1 - from] = true;
                    i++;
                    continue;
                }
                if (c == '/' && n == '*') {
                    inBlockComment = true;
                    mask[i - from] = true;
                    if (i + 1 < to) mask[i + 1 - from] = true;
                    i++;
                    continue;
                }
            }
            if (c == '\\') {
                i++;
                continue;
            }
            if (c == '\n' && (!inTemplate || templateBraceDepth > 0)) {
                inSingle = false;
                inDouble = false;
            }
            if (c == '\'' && !inDouble && (!inTemplate || templateBraceDepth > 0))
                inSingle = !inSingle;
            else if (c == '"' && !inSingle && (!inTemplate || templateBraceDepth > 0))
                inDouble = !inDouble;
            else if (!inSingle && !inDouble) {
                if (!inTemplate) {
                    if (c == '`') {
                        inTemplate = true;
                        templateDepth = 1;
                        templateBraceDepth = 0;
                    }
                } else {
                    if (templateBraceDepth == 0) {
                        if (c == '$' && n == '{') {
                            templateBraceDepth = 1;
                            mask[i - from] = true;
                            if (i + 1 < to) {
                                mask[i + 1 - from] = false;
                            }
                            i++;
                            continue;
                        } else if (c == '`') {
                            templateDepth = Math.max(0, templateDepth - 1);
                            if (templateDepth > 0) {
                                templateBraceDepth = getJsBraceDepthAt(braceStack, templateDepth);
                            } else {
                                inTemplate = false;
                                templateBraceDepth = 0;
                                braceStack = 0;
                            }
                        }
                    } else {
                        if (c == '`') {
                            braceStack = setJsBraceDepthAt(braceStack, templateDepth, templateBraceDepth);
                            templateDepth++;
                            templateBraceDepth = 0;
                        } else if (c == '{') {
                            templateBraceDepth++;
                        } else if (c == '}') {
                            templateBraceDepth--;
                        }
                    }
                }
            }
        }
        return mask;
    }

    /**
     * Finds the matching bracket pair for the bracket at cursorPos.
     */
    public MatchResult findMatch(CharSequence text, int cursorPos) {
        if (text == null || cursorPos < 0 || cursorPos >= text.length()) {
            return null;
        }

        if (hasCache && cachedCursor == cursorPos && cachedLength == text.length()) {
            return cachedMatch;
        }

        MatchResult result = findMatchInternal(text, cursorPos);

        cachedCursor = cursorPos;
        cachedLength = text.length();
        cachedMatch = result;
        hasCache = true;

        return result;
    }

    private MatchResult findMatchInternal(CharSequence text, int cursorPos) {
        char c = text.charAt(cursorPos);
        if (isInStringOrComment(text, cursorPos)) {
            return null;
        }

        int openIdx = OPEN_BRACKETS.indexOf(c);
        int closeIdx = CLOSE_BRACKETS.indexOf(c);

        if (openIdx >= 0) {
            char closeChar = CLOSE_BRACKETS.charAt(openIdx);
            int depth = 1;

            int limit = Math.min(text.length(), cursorPos + MAX_SCAN_DISTANCE);
            for (int i = cursorPos + 1; i < limit; i++) {
                char ch = text.charAt(i);
                if (ch == c)
                    depth++;
                if (ch == closeChar)
                    depth--;

                if (depth == 0) return new MatchResult(cursorPos, i, true);
            }
        } else if (closeIdx >= 0) {
            char openChar = OPEN_BRACKETS.charAt(closeIdx);
            int depth = 1;

            int limit = Math.max(0, cursorPos - MAX_SCAN_DISTANCE);
            for (int i = cursorPos - 1; i >= limit; i--) {
                char ch = text.charAt(i);
                if (ch == c)
                    depth++;
                if (ch == openChar) depth--;

                if (depth == 0) return new MatchResult(i, cursorPos, true);
            }
        }

        return null;
    }

    /**
     * Finds the innermost bracket pair that encloses the cursor position.
     */
    public MatchResult findEnclosing(CharSequence text, int cursorPos) {
        if (text == null || cursorPos <= 0) return null;

        if (hasCache && cachedCursor == cursorPos && cachedLength == text.length()) {
            return cachedMatch;
        }

        MatchResult result = findEnclosingInternal(text, cursorPos);
        cachedCursor = cursorPos;
        cachedLength = text.length();
        cachedMatch = result;
        hasCache = true;

        return result;
    }

    private MatchResult findEnclosingInternal(CharSequence text, int cursorPos) {
        if (text == null || cursorPos <= 0 || cursorPos > text.length()) return null;

        int depth_paren = 0;
        int depth_square = 0;
        int depth_brace = 0;

        int scanLimit = Math.max(0, cursorPos - MAX_SCAN_DISTANCE);
        boolean[] mask = computeStringCommentMask(text, scanLimit, cursorPos);

        for (int i = cursorPos - 1; i >= scanLimit; i--) {
            if (mask[i - scanLimit]) continue;

            char c = text.charAt(i);
            if (c == ')') depth_paren++;
            else if (c == ']') depth_square++;
            else if (c == '}') depth_brace++;
            else if (c == '(') {
                if (depth_paren == 0) return findMatchInternal(text, i);
                depth_paren--;
            } else if (c == '[') {
                if (depth_square == 0) return findMatchInternal(text, i);
                depth_square--;
            } else if (c == '{') {
                if (depth_brace == 0) return findMatchInternal(text, i);
                depth_brace--;
            }
        }
        return null;
    }

    /**
     * Result of a bracket match operation.
     */
    public static class MatchResult {
        public final int openPos;
        public final int closePos;
        public final boolean found;

        public MatchResult(int openPos, int closePos, boolean found) {
            this.openPos = openPos;
            this.closePos = closePos;
            this.found = found;
        }
    }
}