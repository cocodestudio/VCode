package com.cocode.vcode.ide.core.editor.highlight;

import java.util.List;

/**
 * Pure-JVM line-by-line sub-scanner for JSDoc block comments ({@code /** ... *\/}).
 *
 * <p>Emits strictly non-overlapping, column-sorted {@link HighlightToken} spans for block tags,
 * nested {@code {Type}} expressions, parameter names (including optional {@code [name=default]}
 * and dotted paths), inline {@code {@link ...}} tags, and inline {@code `code`} spans while
 * keeping plain block comments ({@code /* ... *\/}) and empty/banner comments ({@code /**\/},
 * {@code /***}) as {@link HighlightToken#TYPE_COMMENT}.
 */
public final class JsDocLineScanner {

    /**
     * Resolved ARGB colors for JSDoc sub-tokens, decoupled from {@code SyntaxColorPalette}
     * so {@code :ide-text} remains independent of {@code :ide-lsp-api}.
     */
    public static final class JsDocColors {
        public final int comment;
        public final int keyword;
        public final int type;
        public final int operator;
        public final int string;
        public final int number;
        public final int booleanLiteral;
        public final int attribute;

        public JsDocColors(int comment,
                           int keyword,
                           int type,
                           int operator,
                           int string,
                           int number,
                           int booleanLiteral,
                           int attribute) {
            this.comment = comment;
            this.keyword = keyword != 0 ? keyword : comment;
            this.type = type != 0 ? type : this.keyword;
            this.operator = operator != 0 ? operator : comment;
            this.string = string != 0 ? string : comment;
            this.number = number != 0 ? number : comment;
            this.booleanLiteral = booleanLiteral != 0 ? booleanLiteral : this.keyword;
            this.attribute = attribute != 0 ? attribute : this.keyword;
        }
    }

    private JsDocLineScanner() {
    }

    /**
     * Returns {@code true} only for genuine JSDoc openers ({@code /**} not followed by {@code *} or {@code /}).
     */
    public static boolean isJsDocOpener(CharSequence line, int slashCol) {
        if (line == null || slashCol < 0 || slashCol + 2 >= line.length()) {
            return false;
        }
        if (line.charAt(slashCol) != '/' || line.charAt(slashCol + 1) != '*' || line.charAt(slashCol + 2) != '*') {
            return false;
        }
        if (slashCol + 3 == line.length()) {
            return true;
        }
        char fourth = line.charAt(slashCol + 3);
        if (fourth == '*') {
            return slashCol + 4 < line.length() && line.charAt(slashCol + 4) == '/';
        }
        return fourth != '/';
    }

    /**
     * Scans a comment slice {@code [startCol, endCol)} on {@code lineIndex} and appends
     * non-overlapping, sorted {@link HighlightToken}s to {@code out} (if non-null).
     *
     * @return updated {@code typeBraceDepth} at {@code endCol} for multi-line {@code { ... }} types
     */
    public static int scanLine(int lineIndex,
                               CharSequence lineText,
                               int startCol,
                               int endCol,
                               int initialTypeBraceDepth,
                               JsDocColors colors,
                               List<HighlightToken> out) {
        if (lineText == null || colors == null) {
            return initialTypeBraceDepth;
        }
        int len = lineText.length();
        int safeStart = Math.max(0, startCol);
        int safeEnd = Math.min(len, endCol);
        if (safeStart >= safeEnd) {
            return initialTypeBraceDepth;
        }

        int pos = safeStart;
        int effectiveEnd = safeEnd;
        boolean hasClosingDelimiter = false;
        if (effectiveEnd - 2 >= pos
                && lineText.charAt(effectiveEnd - 2) == '*'
                && lineText.charAt(effectiveEnd - 1) == '/') {
            // Avoid treating "/**/" as both opener and closer at the same index.
            if (!(pos + 3 <= effectiveEnd && lineText.charAt(pos) == '/' && lineText.charAt(pos + 1) == '*' && effectiveEnd - pos <= 3)) {
                effectiveEnd -= 2;
                hasClosingDelimiter = true;
            }
        }

        // 1. Opening "/**" delimiter
        if (pos + 3 <= effectiveEnd && isJsDocOpener(lineText, pos)) {
            emit(out, lineIndex, pos, pos + 3, colors.comment, HighlightToken.TYPE_COMMENT);
            pos += 3;
        } else {
            // 2. Leading whitespace + "*" doc-line prefix
            int wsStart = pos;
            while (pos < effectiveEnd && Character.isWhitespace(lineText.charAt(pos))) {
                pos++;
            }
            if (pos < effectiveEnd && lineText.charAt(pos) == '*') {
                pos++;
                emit(out, lineIndex, wsStart, pos, colors.comment, HighlightToken.TYPE_COMMENT);
            } else {
                pos = wsStart;
            }
        }

        int braceDepth = Math.max(0, initialTypeBraceDepth);

        // 3. Continue an open multi-line "{ ... }" type expression
        if (braceDepth > 0 && pos < effectiveEnd) {
            TypeScanResult res = scanTypeExpression(lineIndex, lineText, pos, effectiveEnd, braceDepth, colors, out);
            pos = res.nextPos;
            braceDepth = res.braceDepth;
            if (braceDepth == 0 && pos < effectiveEnd) {
                pos = skipSpacesEmit(lineIndex, lineText, pos, effectiveEnd, colors, out);
                if (pos < effectiveEnd && (lineText.charAt(pos) == '[' || isIdentStart(lineText.charAt(pos)))) {
                    pos = scanTagTarget(lineIndex, lineText, pos, effectiveEnd, "param", colors, out);
                }
                if (pos < effectiveEnd) {
                    scanProse(lineIndex, lineText, pos, effectiveEnd, colors, out);
                }
                if (hasClosingDelimiter) {
                    emit(out, lineIndex, effectiveEnd, safeEnd, colors.comment, HighlightToken.TYPE_COMMENT);
                }
                return 0;
            }
        }

        // 4. Skip leading spaces before checking for a block @tag
        int proseStart = pos;
        while (pos < effectiveEnd && (lineText.charAt(pos) == ' ' || lineText.charAt(pos) == '\t')) {
            pos++;
        }

        if (braceDepth == 0 && pos < effectiveEnd && lineText.charAt(pos) == '@' && pos + 1 < effectiveEnd && isTagStart(lineText.charAt(pos + 1))) {
            if (pos > proseStart) {
                emit(out, lineIndex, proseStart, pos, colors.comment, HighlightToken.TYPE_COMMENT);
            }
            int tagStart = pos;
            pos += 2;
            while (pos < effectiveEnd && isTagPart(lineText.charAt(pos))) {
                pos++;
            }
            emit(out, lineIndex, tagStart, pos, colors.keyword, HighlightToken.TYPE_KEYWORD);

            String tagName = lineText.subSequence(tagStart + 1, pos).toString();
            pos = skipSpacesEmit(lineIndex, lineText, pos, effectiveEnd, colors, out);

            if (pos < effectiveEnd && lineText.charAt(pos) == '{' && !"@import".equals(tagName)) {
                emit(out, lineIndex, pos, pos + 1, colors.operator, HighlightToken.TYPE_OPERATOR);
                pos++;
                TypeScanResult res = scanTypeExpression(lineIndex, lineText, pos, effectiveEnd, 1, colors, out);
                pos = res.nextPos;
                braceDepth = res.braceDepth;
                if (braceDepth == 0) {
                    pos = skipSpacesEmit(lineIndex, lineText, pos, effectiveEnd, colors, out);
                }
            }

            if (braceDepth == 0 && pos < effectiveEnd) {
                pos = scanTagTarget(lineIndex, lineText, pos, effectiveEnd, tagName, colors, out);
            }
        } else {
            pos = proseStart;
        }

        // 5. Remaining doc prose (with inline {@link ...} and `code` spans)
        if (pos < effectiveEnd) {
            scanProse(lineIndex, lineText, pos, effectiveEnd, colors, out);
        }

        // 6. Trailing "*/" delimiter
        if (hasClosingDelimiter) {
            emit(out, lineIndex, effectiveEnd, safeEnd, colors.comment, HighlightToken.TYPE_COMMENT);
            braceDepth = 0;
        }

        return braceDepth;
    }

    private static int scanTagTarget(int lineIndex,
                                     CharSequence text,
                                     int pos,
                                     int end,
                                     String tagName,
                                     JsDocColors colors,
                                     List<HighlightToken> out) {
        if ("param".equals(tagName) || "arg".equals(tagName) || "argument".equals(tagName)
                || "property".equals(tagName) || "prop".equals(tagName)) {
            if (pos < end && text.charAt(pos) == '[') {
                emit(out, lineIndex, pos, pos + 1, colors.operator, HighlightToken.TYPE_OPERATOR);
                pos++;
                pos = skipSpacesEmit(lineIndex, text, pos, end, colors, out);
                pos = scanDottedIdentifier(lineIndex, text, pos, end, colors, out);
                pos = skipSpacesEmit(lineIndex, text, pos, end, colors, out);
                if (pos < end && text.charAt(pos) == '=') {
                    emit(out, lineIndex, pos, pos + 1, colors.operator, HighlightToken.TYPE_OPERATOR);
                    pos++;
                    pos = skipSpacesEmit(lineIndex, text, pos, end, colors, out);
                    pos = scanDefaultValue(lineIndex, text, pos, end, colors, out);
                    pos = skipSpacesEmit(lineIndex, text, pos, end, colors, out);
                }
                if (pos < end && text.charAt(pos) == ']') {
                    emit(out, lineIndex, pos, pos + 1, colors.operator, HighlightToken.TYPE_OPERATOR);
                    pos++;
                }
            } else {
                pos = scanDottedIdentifier(lineIndex, text, pos, end, colors, out);
            }
            pos = skipSpacesEmit(lineIndex, text, pos, end, colors, out);
            if (pos < end && text.charAt(pos) == '-' && (pos + 1 >= end || Character.isWhitespace(text.charAt(pos + 1)))) {
                emit(out, lineIndex, pos, pos + 1, colors.operator, HighlightToken.TYPE_OPERATOR);
                pos++;
            }
            return pos;
        }

        if ("template".equals(tagName) || "typeParam".equals(tagName)) {
            while (pos < end) {
                pos = skipSpacesEmit(lineIndex, text, pos, end, colors, out);
                if (pos >= end || !isIdentStart(text.charAt(pos))) break;
                int idEnd = scanIdentEnd(text, pos, end);
                emit(out, lineIndex, pos, idEnd, colors.attribute, HighlightToken.TYPE_ATTRIBUTE);
                pos = idEnd;
                pos = skipSpacesEmit(lineIndex, text, pos, end, colors, out);
                if (pos < end && text.charAt(pos) == ',') {
                    emit(out, lineIndex, pos, pos + 1, colors.operator, HighlightToken.TYPE_OPERATOR);
                    pos++;
                } else {
                    break;
                }
            }
            return pos;
        }

        if ("typedef".equals(tagName) || "callback".equals(tagName)
                || "class".equals(tagName) || "interface".equals(tagName)
                || "namespace".equals(tagName) || "module".equals(tagName)
                || "alias".equals(tagName) || "memberof".equals(tagName)
                || "fires".equals(tagName) || "emits".equals(tagName)
                || "event".equals(tagName) || "listens".equals(tagName)
                || "mixes".equals(tagName) || "borrows".equals(tagName)) {
            return scanDottedIdentifier(lineIndex, text, pos, end, colors, out);
        }

        if ("extends".equals(tagName) || "augments".equals(tagName) || "implements".equals(tagName)) {
            if (pos < end && isIdentStart(text.charAt(pos))) {
                int idEnd = scanIdentEnd(text, pos, end);
                emit(out, lineIndex, pos, idEnd, colors.type, HighlightToken.TYPE_TYPE);
                pos = idEnd;
                if (pos < end && text.charAt(pos) == '<') {
                    pos = scanAngleGenerics(lineIndex, text, pos, end, colors, out);
                }
            }
            return pos;
        }

        if ("access".equals(tagName) || "kind".equals(tagName)) {
            if (pos < end && isIdentStart(text.charAt(pos))) {
                int idEnd = scanIdentEnd(text, pos, end);
                emit(out, lineIndex, pos, idEnd, colors.keyword, HighlightToken.TYPE_KEYWORD);
                return idEnd;
            }
            return pos;
        }

        if ("import".equals(tagName)) {
            return scanImportClause(lineIndex, text, pos, end, colors, out);
        }

        return pos;
    }

    private static int scanImportClause(int lineIndex,
                                        CharSequence text,
                                        int pos,
                                        int end,
                                        JsDocColors colors,
                                        List<HighlightToken> out) {
        while (pos < end) {
            char c = text.charAt(pos);
            if (c == ' ' || c == '\t') {
                pos = skipSpacesEmit(lineIndex, text, pos, end, colors, out);
                continue;
            }
            if (c == '{' || c == '}' || c == ',' || c == '*') {
                emit(out, lineIndex, pos, pos + 1, colors.operator, HighlightToken.TYPE_OPERATOR);
                pos++;
                continue;
            }
            if (c == '\'' || c == '"') {
                int sEnd = scanQuotedEnd(text, pos, end, c);
                emit(out, lineIndex, pos, sEnd, colors.string, HighlightToken.TYPE_STRING);
                pos = sEnd;
                continue;
            }
            if (isIdentStart(c)) {
                int idEnd = scanIdentEnd(text, pos, end);
                String w = text.subSequence(pos, idEnd).toString();
                if ("from".equals(w) || "as".equals(w) || "type".equals(w)) {
                    emit(out, lineIndex, pos, idEnd, colors.keyword, HighlightToken.TYPE_KEYWORD);
                } else {
                    emit(out, lineIndex, pos, idEnd, colors.type, HighlightToken.TYPE_TYPE);
                }
                pos = idEnd;
                continue;
            }
            break;
        }
        return pos;
    }

    private static int scanAngleGenerics(int lineIndex,
                                         CharSequence text,
                                         int pos,
                                         int end,
                                         JsDocColors colors,
                                         List<HighlightToken> out) {
        int angleDepth = 0;
        while (pos < end) {
            char c = text.charAt(pos);
            if (c == '<') {
                angleDepth++;
                emit(out, lineIndex, pos, pos + 1, colors.operator, HighlightToken.TYPE_OPERATOR);
                pos++;
            } else if (c == '>') {
                emit(out, lineIndex, pos, pos + 1, colors.operator, HighlightToken.TYPE_OPERATOR);
                pos++;
                angleDepth--;
                if (angleDepth <= 0) break;
            } else if (c == '\'' || c == '"') {
                int sEnd = scanQuotedEnd(text, pos, end, c);
                emit(out, lineIndex, pos, sEnd, colors.string, HighlightToken.TYPE_STRING);
                pos = sEnd;
            } else if (isIdentStart(c)) {
                int idEnd = scanIdentEnd(text, pos, end);
                emit(out, lineIndex, pos, idEnd, colors.type, HighlightToken.TYPE_TYPE);
                pos = idEnd;
            } else if (c == ' ' || c == '\t') {
                pos = skipSpacesEmit(lineIndex, text, pos, end, colors, out);
            } else {
                emit(out, lineIndex, pos, pos + 1, colors.operator, HighlightToken.TYPE_OPERATOR);
                pos++;
            }
        }
        return pos;
    }

    private static final class TypeScanResult {
        final int nextPos;
        final int braceDepth;

        TypeScanResult(int nextPos, int braceDepth) {
            this.nextPos = nextPos;
            this.braceDepth = braceDepth;
        }
    }

    private static TypeScanResult scanTypeExpression(int lineIndex,
                                                     CharSequence text,
                                                     int pos,
                                                     int end,
                                                     int braceDepth,
                                                     JsDocColors colors,
                                                     List<HighlightToken> out) {
        while (pos < end && braceDepth > 0) {
            char c = text.charAt(pos);
            if (c == ' ' || c == '\t') {
                pos = skipSpacesEmit(lineIndex, text, pos, end, colors, out);
                continue;
            }
            if (c == '{') {
                braceDepth++;
                emit(out, lineIndex, pos, pos + 1, colors.operator, HighlightToken.TYPE_OPERATOR);
                pos++;
                continue;
            }
            if (c == '}') {
                braceDepth--;
                emit(out, lineIndex, pos, pos + 1, colors.operator, HighlightToken.TYPE_OPERATOR);
                pos++;
                continue;
            }
            if (c == '\'' || c == '"') {
                int sEnd = scanQuotedEnd(text, pos, end, c);
                emit(out, lineIndex, pos, sEnd, colors.string, HighlightToken.TYPE_STRING);
                pos = sEnd;
                continue;
            }
            if (Character.isDigit(c)) {
                int nEnd = pos + 1;
                while (nEnd < end && (Character.isLetterOrDigit(text.charAt(nEnd)) || text.charAt(nEnd) == '.' || text.charAt(nEnd) == '_')) {
                    if (text.charAt(nEnd) == '.' && (nEnd + 1 >= end || !Character.isDigit(text.charAt(nEnd + 1)))) {
                        break;
                    }
                    nEnd++;
                }
                emit(out, lineIndex, pos, nEnd, colors.number, HighlightToken.TYPE_NUMBER);
                pos = nEnd;
                continue;
            }
            if (isIdentStart(c)) {
                int idEnd = scanIdentEnd(text, pos, end);
                String word = text.subSequence(pos, idEnd).toString();
                if ("true".equals(word) || "false".equals(word) || "null".equals(word) || "undefined".equals(word)) {
                    emit(out, lineIndex, pos, idEnd, colors.booleanLiteral, HighlightToken.TYPE_BOOLEAN);
                } else if (isTypeKeyword(word)) {
                    emit(out, lineIndex, pos, idEnd, colors.keyword, HighlightToken.TYPE_KEYWORD);
                } else {
                    emit(out, lineIndex, pos, idEnd, colors.type, HighlightToken.TYPE_TYPE);
                }
                pos = idEnd;
                continue;
            }
            if (c == '=' && pos + 1 < end && text.charAt(pos + 1) == '>') {
                emit(out, lineIndex, pos, pos + 2, colors.operator, HighlightToken.TYPE_OPERATOR);
                pos += 2;
                continue;
            }
            if (c == '.' && pos + 2 < end && text.charAt(pos + 1) == '.' && text.charAt(pos + 2) == '.') {
                emit(out, lineIndex, pos, pos + 3, colors.operator, HighlightToken.TYPE_OPERATOR);
                pos += 3;
                continue;
            }
            if (isTypeOperatorChar(c)) {
                emit(out, lineIndex, pos, pos + 1, colors.operator, HighlightToken.TYPE_OPERATOR);
                pos++;
                continue;
            }
            emit(out, lineIndex, pos, pos + 1, colors.comment, HighlightToken.TYPE_COMMENT);
            pos++;
        }
        return new TypeScanResult(pos, braceDepth);
    }

    private static void scanProse(int lineIndex,
                                  CharSequence text,
                                  int start,
                                  int end,
                                  JsDocColors colors,
                                  List<HighlightToken> out) {
        int proseStart = start;
        int i = start;
        while (i < end) {
            char c = text.charAt(i);
            if (c == '{' && i + 1 < end && text.charAt(i + 1) == '@') {
                int closeBrace = findInlineTagClose(text, i + 2, end);
                if (closeBrace != -1) {
                    if (i > proseStart) {
                        emit(out, lineIndex, proseStart, i, colors.comment, HighlightToken.TYPE_COMMENT);
                    }
                    scanInlineTag(lineIndex, text, i, closeBrace, colors, out);
                    i = closeBrace + 1;
                    proseStart = i;
                    continue;
                }
            }
            if (c == '`') {
                int closeTick = indexOfChar(text, '`', i + 1, end);
                if (closeTick != -1) {
                    if (i > proseStart) {
                        emit(out, lineIndex, proseStart, i, colors.comment, HighlightToken.TYPE_COMMENT);
                    }
                    emit(out, lineIndex, i, closeTick + 1, colors.string, HighlightToken.TYPE_STRING);
                    i = closeTick + 1;
                    proseStart = i;
                    continue;
                }
            }
            i++;
        }
        if (proseStart < end) {
            emit(out, lineIndex, proseStart, end, colors.comment, HighlightToken.TYPE_COMMENT);
        }
    }

    private static void scanInlineTag(int lineIndex,
                                      CharSequence text,
                                      int openBrace,
                                      int closeBrace,
                                      JsDocColors colors,
                                      List<HighlightToken> out) {
        emit(out, lineIndex, openBrace, openBrace + 1, colors.operator, HighlightToken.TYPE_OPERATOR);
        int pos = openBrace + 1;

        int tagEnd = pos + 1;
        while (tagEnd < closeBrace && isTagPart(text.charAt(tagEnd))) {
            tagEnd++;
        }
        emit(out, lineIndex, pos, tagEnd, colors.keyword, HighlightToken.TYPE_KEYWORD);
        pos = tagEnd;

        pos = skipSpacesEmit(lineIndex, text, pos, closeBrace, colors, out);
        if (pos < closeBrace) {
            int pipeIdx = indexOfChar(text, '|', pos, closeBrace);
            int targetEnd = (pipeIdx != -1) ? pipeIdx : closeBrace;
            int trimmedTargetEnd = targetEnd;
            while (trimmedTargetEnd > pos && Character.isWhitespace(text.charAt(trimmedTargetEnd - 1))) {
                trimmedTargetEnd--;
            }
            if (trimmedTargetEnd > pos) {
                String target = text.subSequence(pos, trimmedTargetEnd).toString();
                boolean isUrl = target.startsWith("http://") || target.startsWith("https://");
                if (isUrl) {
                    emit(out, lineIndex, pos, trimmedTargetEnd, colors.string, HighlightToken.TYPE_STRING);
                } else {
                    emit(out, lineIndex, pos, trimmedTargetEnd, colors.attribute, HighlightToken.TYPE_ATTRIBUTE);
                }
            }
            if (trimmedTargetEnd < targetEnd) {
                emit(out, lineIndex, trimmedTargetEnd, targetEnd, colors.comment, HighlightToken.TYPE_COMMENT);
            }
            if (pipeIdx != -1) {
                emit(out, lineIndex, pipeIdx, pipeIdx + 1, colors.operator, HighlightToken.TYPE_OPERATOR);
                if (pipeIdx + 1 < closeBrace) {
                    emit(out, lineIndex, pipeIdx + 1, closeBrace, colors.comment, HighlightToken.TYPE_COMMENT);
                }
            }
        }
        emit(out, lineIndex, closeBrace, closeBrace + 1, colors.operator, HighlightToken.TYPE_OPERATOR);
    }

    private static int scanDottedIdentifier(int lineIndex,
                                            CharSequence text,
                                            int pos,
                                            int end,
                                            JsDocColors colors,
                                            List<HighlightToken> out) {
        while (pos < end && isIdentStart(text.charAt(pos))) {
            int idEnd = scanIdentEnd(text, pos, end);
            emit(out, lineIndex, pos, idEnd, colors.attribute, HighlightToken.TYPE_ATTRIBUTE);
            pos = idEnd;
            if (pos < end && text.charAt(pos) == '.' && pos + 1 < end && isIdentStart(text.charAt(pos + 1))) {
                emit(out, lineIndex, pos, pos + 1, colors.operator, HighlightToken.TYPE_OPERATOR);
                pos++;
            } else {
                break;
            }
        }
        return pos;
    }

    private static int scanDefaultValue(int lineIndex,
                                        CharSequence text,
                                        int pos,
                                        int end,
                                        JsDocColors colors,
                                        List<HighlightToken> out) {
        if (pos >= end) return pos;
        char c = text.charAt(pos);
        if (c == '\'' || c == '"') {
            int sEnd = scanQuotedEnd(text, pos, end, c);
            emit(out, lineIndex, pos, sEnd, colors.string, HighlightToken.TYPE_STRING);
            return sEnd;
        }
        if (Character.isDigit(c) || (c == '-' && pos + 1 < end && Character.isDigit(text.charAt(pos + 1)))) {
            int nEnd = pos + 1;
            while (nEnd < end && (Character.isLetterOrDigit(text.charAt(nEnd)) || text.charAt(nEnd) == '.')) {
                nEnd++;
            }
            emit(out, lineIndex, pos, nEnd, colors.number, HighlightToken.TYPE_NUMBER);
            return nEnd;
        }
        if (isIdentStart(c)) {
            int idEnd = scanIdentEnd(text, pos, end);
            String w = text.subSequence(pos, idEnd).toString();
            if ("true".equals(w) || "false".equals(w) || "null".equals(w) || "undefined".equals(w)) {
                emit(out, lineIndex, pos, idEnd, colors.booleanLiteral, HighlightToken.TYPE_BOOLEAN);
            } else {
                emit(out, lineIndex, pos, idEnd, colors.attribute, HighlightToken.TYPE_ATTRIBUTE);
            }
            return idEnd;
        }
        return pos;
    }

    private static int findInlineTagClose(CharSequence text, int from, int end) {
        for (int i = from; i < end; i++) {
            char c = text.charAt(i);
            if (c == '}') return i;
            if (c == '{' || c == '\n') return -1;
        }
        return -1;
    }

    private static int indexOfChar(CharSequence text, char target, int from, int end) {
        for (int i = from; i < end; i++) {
            if (text.charAt(i) == target) return i;
        }
        return -1;
    }

    private static int skipSpacesEmit(int lineIndex,
                                      CharSequence text,
                                      int pos,
                                      int end,
                                      JsDocColors colors,
                                      List<HighlightToken> out) {
        int s = pos;
        while (pos < end && (text.charAt(pos) == ' ' || text.charAt(pos) == '\t')) {
            pos++;
        }
        if (pos > s) {
            emit(out, lineIndex, s, pos, colors.comment, HighlightToken.TYPE_COMMENT);
        }
        return pos;
    }

    private static int scanQuotedEnd(CharSequence text, int pos, int end, char quote) {
        int i = pos + 1;
        while (i < end) {
            char c = text.charAt(i);
            if (c == '\\') {
                i += 2;
                continue;
            }
            if (c == quote) {
                return i + 1;
            }
            i++;
        }
        return end;
    }

    private static int scanIdentEnd(CharSequence text, int start, int end) {
        int i = start + 1;
        while (i < end && isIdentPart(text.charAt(i))) {
            i++;
        }
        return i;
    }

    private static boolean isTagStart(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    private static boolean isTagPart(char c) {
        return isTagStart(c) || (c >= '0' && c <= '9') || c == '_' || c == '-';
    }

    private static boolean isIdentStart(char c) {
        return Character.isLetter(c) || c == '_' || c == '$';
    }

    private static boolean isIdentPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    private static boolean isTypeKeyword(String word) {
        switch (word) {
            case "keyof":
            case "typeof":
            case "readonly":
            case "infer":
            case "extends":
            case "function":
            case "new":
            case "in":
            case "is":
            case "asserts":
            case "import":
                return true;
            default:
                return false;
        }
    }

    private static boolean isTypeOperatorChar(char c) {
        switch (c) {
            case '{':
            case '}':
            case '[':
            case ']':
            case '<':
            case '>':
            case '|':
            case '&':
            case '?':
            case '!':
            case '=':
            case ':':
            case ',':
            case '.':
            case '(':
            case ')':
            case '*':
                return true;
            default:
                return false;
        }
    }

    private static void emit(List<HighlightToken> out,
                             int lineIndex,
                             int startCol,
                             int endCol,
                             int color,
                             int tokenType) {
        if (out != null && endCol > startCol) {
            out.add(new HighlightToken(lineIndex, startCol, endCol, color, tokenType, false, false, 0, null));
        }
    }
}
