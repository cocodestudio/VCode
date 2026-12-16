package com.cocode.vcode.ide.core.language.js.jsdoc;

import com.cocode.vcode.ide.core.completion.staticdata.JsDocSpec;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.editor.highlight.JsDocLineScanner;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Fast, non-backtracking context detector for JSDoc {@code /** ... *\/} blocks.
 * Distinguishes genuine JSDoc blocks from plain {@code /* ... *\/} and {@code // ...} comments,
 * and classifies the exact sub-context at {@code cursorPos}.
 */
public final class JsDocContextDetector {

    public enum Kind {
        NONE,
        DOC_STUB_TRIGGER,
        BLOCK_TAG,
        INLINE_TAG,
        TYPE_EXPR,
        PARAM_NAME,
        TEMPLATE_NAME,
        SYMBOL_LINK,
        TAG_KEYWORD_VALUE,
        PROSE
    }

    public static final class JsDocContext {
        public static final JsDocContext NONE = new JsDocContext(
                Kind.NONE, -1, -1, -1, "", "", "", "", Collections.emptySet(), Collections.emptySet());

        public final Kind kind;
        public final int commentStart;
        public final int commentEnd;
        public final int replaceStartOffset;
        @NonNull
        public final String tagName;
        @NonNull
        public final String prefix;
        @NonNull
        public final String qualifierPrefix;
        @NonNull
        public final String inlineTagName;
        @NonNull
        public final Set<String> documentedParams;
        @NonNull
        public final Set<String> documentedTemplates;

        public JsDocContext(@NonNull Kind kind,
                            int commentStart,
                            int commentEnd,
                            int replaceStartOffset,
                            @NonNull String tagName,
                            @NonNull String prefix,
                            @NonNull String qualifierPrefix,
                            @NonNull String inlineTagName,
                            @NonNull Set<String> documentedParams,
                            @NonNull Set<String> documentedTemplates) {
            this.kind = kind;
            this.commentStart = commentStart;
            this.commentEnd = commentEnd;
            this.replaceStartOffset = replaceStartOffset;
            this.tagName = tagName;
            this.prefix = prefix;
            this.qualifierPrefix = qualifierPrefix;
            this.inlineTagName = inlineTagName;
            this.documentedParams = documentedParams;
            this.documentedTemplates = documentedTemplates;
        }
    }

    private static final int MAX_SCAN_WINDOW = 32768;

    private JsDocContextDetector() {
    }

    @NonNull
    public static JsDocContext detect(@Nullable String text, int cursorPos) {
        if (text == null || cursorPos <= 0 || cursorPos > text.length()) {
            return JsDocContext.NONE;
        }

        int blockStart = findEnclosingBlockCommentStart(text, cursorPos);
        if (blockStart < 0 || !JsDocLineScanner.isJsDocOpener(text, blockStart)) {
            return JsDocContext.NONE;
        }

        int blockEnd = findBlockCommentEnd(text, blockStart + 3);

        // Check "/**|" or "/**|*/" stub trigger
        if (cursorPos == blockStart + 3) {
            boolean onlyWsBeforeClose = true;
            int lineEnd = text.indexOf('\n', cursorPos);
            int endCheck = (blockEnd < text.length() || text.endsWith("*/"))
                    ? Math.min(lineEnd >= 0 ? lineEnd : blockEnd - 2, blockEnd - 2)
                    : (lineEnd >= 0 ? lineEnd : text.length());
            for (int k = cursorPos; k < endCheck; k++) {
                if (!Character.isWhitespace(text.charAt(k))) {
                    onlyWsBeforeClose = false;
                    break;
                }
            }
            if (onlyWsBeforeClose) {
                boolean sameLineClose = (blockEnd < text.length() || text.endsWith("*/"))
                        && (lineEnd < 0 || blockEnd <= lineEnd);
                int afterStubOffset = sameLineClose ? blockEnd : cursorPos;
                return new JsDocContext(
                        Kind.DOC_STUB_TRIGGER, blockStart, afterStubOffset, blockStart,
                        "", "/**", "", "", Collections.emptySet(), Collections.emptySet());
            }
        }

        // Check inline tag "{@..." or "{@link symbol|"
        JsDocContext inlineCtx = detectInlineTagContext(text, cursorPos, blockStart, blockEnd);
        if (inlineCtx != null) {
            return inlineCtx;
        }

        // Check multi-line or single-line {Type} expression
        JsDocContext typeCtx = detectTypeExprContext(text, cursorPos, blockStart, blockEnd);
        if (typeCtx != null) {
            return typeCtx;
        }

        // Check current line after optional leading "*"
        int lineStart = text.lastIndexOf('\n', cursorPos - 1) + 1;
        int docLineStart = Math.max(lineStart, blockStart + 3);
        int p = docLineStart;
        while (p < cursorPos && Character.isWhitespace(text.charAt(p))) p++;
        if (p < cursorPos && text.charAt(p) == '*') {
            p++;
            while (p < cursorPos && (text.charAt(p) == ' ' || text.charAt(p) == '\t')) p++;
        }

        if (p >= cursorPos) {
            return proseContext(blockStart, blockEnd, cursorPos);
        }

        // Block tag at line start: "@..."
        if (text.charAt(p) == '@') {
            int tagEnd = p + 1;
            while (tagEnd < cursorPos && isTagPart(text.charAt(tagEnd))) {
                tagEnd++;
            }
            if (tagEnd == cursorPos) {
                String prefix = text.substring(p, cursorPos);
                return new JsDocContext(
                        Kind.BLOCK_TAG, blockStart, blockEnd, p,
                        "", prefix, "", "", Collections.emptySet(), Collections.emptySet());
            }

            String tagName = text.substring(p, tagEnd);
            int afterTag = tagEnd;
            while (afterTag < cursorPos && (text.charAt(afterTag) == ' ' || text.charAt(afterTag) == '\t')) {
                afterTag++;
            }
            if (afterTag == tagEnd) {
                return proseContext(blockStart, blockEnd, cursorPos);
            }

            // Tag keyword values driven by jsdoc.json tagValues
            JsDocSpec spec = StaticCompletionLoader.getJsDocSpecification();
            if (spec.tagValues.containsKey(tagName)) {
                String prefix = extractWordBefore(text, cursorPos, afterTag);
                return new JsDocContext(
                        Kind.TAG_KEYWORD_VALUE, blockStart, blockEnd, cursorPos - prefix.length(),
                        tagName, prefix, "", "", Collections.emptySet(), Collections.emptySet());
            }

            // @param / @arg / @argument / @property / @prop
            if (isParamLikeTag(tagName)) {
                return detectParamNameContext(text, cursorPos, blockStart, blockEnd, tagName, afterTag);
            }

            // @template / @typeParam
            if ("@template".equals(tagName) || "@typeParam".equals(tagName)) {
                String prefix = extractWordBefore(text, cursorPos, afterTag);
                Set<String> documentedTemplates = collectDocumentedTemplates(
                        text, blockStart, Math.max(blockStart, cursorPos - prefix.length()));
                return new JsDocContext(
                        Kind.TEMPLATE_NAME, blockStart, blockEnd, cursorPos - prefix.length(),
                        tagName, prefix, "", "", Collections.emptySet(), documentedTemplates);
            }

            // Symbol-link block tags
            if (isSymbolBlockTag(tagName)) {
                int scan = afterTag;
                if (scan < cursorPos && text.charAt(scan) == '{') {
                    // {Type} already handled by detectTypeExprContext if unclosed
                    int close = findMatchingBraceForward(text, scan, cursorPos);
                    if (close > 0 && close < cursorPos) {
                        scan = close + 1;
                        while (scan < cursorPos && (text.charAt(scan) == ' ' || text.charAt(scan) == '\t')) scan++;
                    }
                }
                String prefix = extractWordBefore(text, cursorPos, scan);
                return new JsDocContext(
                        Kind.SYMBOL_LINK, blockStart, blockEnd, cursorPos - prefix.length(),
                        tagName, prefix, "", "", Collections.emptySet(), Collections.emptySet());
            }
        }

        return proseContext(blockStart, blockEnd, cursorPos);
    }

    /**
     * Extracts local {@code @typedef}, {@code @callback}, and enclosing {@code @template} /
     * {@code @typeParam} type names defined in JSDoc comments within {@code text}.
     */
    @NonNull
    public static Set<String> extractLocalJsDocTypes(@Nullable String text, int cursorPos) {
        if (text == null || text.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> result = new LinkedHashSet<>();
        int len = text.length();
        int i = 0;
        while (i < len) {
            int open = text.indexOf("/**", i);
            if (open < 0) break;
            if (!JsDocLineScanner.isJsDocOpener(text, open)) {
                i = open + 3;
                continue;
            }
            int close = text.indexOf("*/", open + 3);
            int end = (close >= 0) ? close : len;
            boolean isEnclosing = cursorPos >= open && cursorPos <= end;
            extractTypesFromDocBlock(text, open + 3, end, isEnclosing, result);
            i = (close >= 0) ? close + 2 : len;
        }
        return result;
    }

    private static void extractTypesFromDocBlock(String text,
                                                 int start,
                                                 int end,
                                                 boolean includeTemplates,
                                                 Set<String> out) {
        int lineStart = start;
        while (lineStart < end) {
            int nl = text.indexOf('\n', lineStart);
            int lineEnd = (nl >= 0 && nl < end) ? nl : end;
            int p = lineStart;
            while (p < lineEnd && Character.isWhitespace(text.charAt(p))) p++;
            if (p < lineEnd && text.charAt(p) == '*') {
                p++;
                while (p < lineEnd && (text.charAt(p) == ' ' || text.charAt(p) == '\t')) p++;
            }
            if (p < lineEnd && text.charAt(p) == '@') {
                int tagEnd = p + 1;
                while (tagEnd < lineEnd && isTagPart(text.charAt(tagEnd))) tagEnd++;
                String tag = text.substring(p, tagEnd);
                if ("@typedef".equals(tag) || "@callback".equals(tag)) {
                    int s = skipSpaces(text, tagEnd, lineEnd);
                    if (s < lineEnd && text.charAt(s) == '{') {
                        int closeBrace = findMatchingBraceForward(text, s, lineEnd);
                        if (closeBrace > 0) {
                            s = skipSpaces(text, closeBrace + 1, lineEnd);
                        }
                    }
                    if (s < lineEnd && isIdentStart(text.charAt(s))) {
                        int idEnd = scanIdentEnd(text, s, lineEnd);
                        out.add(text.substring(s, idEnd));
                    }
                } else if (includeTemplates && ("@template".equals(tag) || "@typeParam".equals(tag))) {
                    int s = skipSpaces(text, tagEnd, lineEnd);
                    while (s < lineEnd && isIdentStart(text.charAt(s))) {
                        int idEnd = scanIdentEnd(text, s, lineEnd);
                        out.add(text.substring(s, idEnd));
                        s = skipSpaces(text, idEnd, lineEnd);
                        if (s < lineEnd && text.charAt(s) == ',') {
                            s = skipSpaces(text, s + 1, lineEnd);
                        } else {
                            break;
                        }
                    }
                }
            }
            lineStart = lineEnd + 1;
        }
    }

    @Nullable
    private static JsDocContext detectInlineTagContext(String text, int cursorPos, int blockStart, int blockEnd) {
        int lineStart = text.lastIndexOf('\n', cursorPos - 1) + 1;
        int scanFrom = Math.max(lineStart, blockStart + 3);
        int openBrace = -1;
        for (int i = cursorPos - 1; i >= scanFrom; i--) {
            char c = text.charAt(i);
            if (c == '}') break;
            if (c == '{' && i + 1 < text.length() && text.charAt(i + 1) == '@') {
                openBrace = i;
                break;
            }
        }
        if (openBrace < 0) return null;

        int tagEnd = openBrace + 2;
        while (tagEnd < cursorPos && isTagPart(text.charAt(tagEnd))) {
            tagEnd++;
        }
        if (tagEnd == cursorPos) {
            String prefix = text.substring(openBrace, cursorPos);
            return new JsDocContext(
                    Kind.INLINE_TAG, blockStart, blockEnd, openBrace,
                    "", prefix, "", "", Collections.emptySet(), Collections.emptySet());
        }

        String inlineTag = text.substring(openBrace + 1, tagEnd);
        int afterTag = tagEnd;
        while (afterTag < cursorPos && (text.charAt(afterTag) == ' ' || text.charAt(afterTag) == '\t')) {
            afterTag++;
        }
        if (afterTag > tagEnd && ("@link".equals(inlineTag) || "@linkcode".equals(inlineTag)
                || "@linkplain".equals(inlineTag) || "@tutorial".equals(inlineTag))) {
            // Do not suggest symbols after "|" display label separator
            for (int k = afterTag; k < cursorPos; k++) {
                if (text.charAt(k) == '|') {
                    return proseContext(blockStart, blockEnd, cursorPos);
                }
            }
            String prefix = extractWordBefore(text, cursorPos, afterTag);
            return new JsDocContext(
                    Kind.SYMBOL_LINK, blockStart, blockEnd, cursorPos - prefix.length(),
                    inlineTag, prefix, "", inlineTag, Collections.emptySet(), Collections.emptySet());
        }
        return null;
    }

    @Nullable
    private static JsDocContext detectTypeExprContext(String text, int cursorPos, int blockStart, int blockEnd) {
        int braceDepth = 0;
        int openTypeBrace = -1;
        String activeTag = "";

        int lineStart = blockStart + 3;
        while (lineStart < cursorPos) {
            int nl = text.indexOf('\n', lineStart);
            int lineEnd = (nl >= 0 && nl < cursorPos) ? nl : cursorPos;
            int p = lineStart;
            while (p < lineEnd && Character.isWhitespace(text.charAt(p))) p++;
            if (p < lineEnd && text.charAt(p) == '*') {
                p++;
                while (p < lineEnd && (text.charAt(p) == ' ' || text.charAt(p) == '\t')) p++;
            }

            if (braceDepth == 0 && p < lineEnd && text.charAt(p) == '@') {
                int tagEnd = p + 1;
                while (tagEnd < lineEnd && isTagPart(text.charAt(tagEnd))) tagEnd++;
                String tag = text.substring(p, tagEnd);
                int s = skipSpaces(text, tagEnd, lineEnd);
                if (s < lineEnd && text.charAt(s) == '{' && !"@import".equals(tag)) {
                    activeTag = tag;
                    openTypeBrace = s;
                    braceDepth = 1;
                    p = s + 1;
                } else {
                    p = lineEnd;
                }
            }

            while (p < lineEnd && braceDepth > 0) {
                char c = text.charAt(p);
                if (c == '\'' || c == '"') {
                    p = scanQuotedEnd(text, p, lineEnd, c);
                    continue;
                }
                if (c == '{') {
                    braceDepth++;
                } else if (c == '}') {
                    braceDepth--;
                    if (braceDepth == 0) {
                        openTypeBrace = -1;
                        activeTag = "";
                    }
                }
                p++;
            }

            if (lineEnd == cursorPos) {
                break;
            }
            lineStart = lineEnd + 1;
        }

        if (braceDepth > 0 && openTypeBrace >= 0) {
            String prefix = extractWordBefore(text, cursorPos, openTypeBrace + 1);
            return new JsDocContext(
                    Kind.TYPE_EXPR, blockStart, blockEnd, cursorPos - prefix.length(),
                    activeTag, prefix, "", "", Collections.emptySet(), Collections.emptySet());
        }
        return null;
    }

    @NonNull
    private static JsDocContext detectParamNameContext(String text,
                                                       int cursorPos,
                                                       int blockStart,
                                                       int blockEnd,
                                                       String tagName,
                                                       int afterTag) {
        int scan = afterTag;
        if (scan < cursorPos && text.charAt(scan) == '{') {
            int closeBrace = findMatchingBraceForward(text, scan, cursorPos);
            if (closeBrace < 0) {
                return proseContext(blockStart, blockEnd, cursorPos);
            }
            scan = skipSpaces(text, closeBrace + 1, cursorPos);
        }

        // Allow optional "[param"
        if (scan < cursorPos && text.charAt(scan) == '[') {
            scan++;
            scan = skipSpaces(text, scan, cursorPos);
        }

        // If there is already a space or '-' after a param name, we are in description prose
        int p = scan;
        String qualifier = "";
        int tokenStart = p;
        while (p < cursorPos) {
            char c = text.charAt(p);
            if (isIdentPart(c)) {
                p++;
            } else if (c == '.') {
                qualifier = text.substring(scan, p);
                p++;
                tokenStart = p;
            } else {
                // We hit whitespace, '=', ']', or '-' — no longer in param name position
                return proseContext(blockStart, blockEnd, cursorPos);
            }
        }

        String prefix = text.substring(tokenStart, cursorPos);
        Set<String> documented = collectDocumentedParams(text, blockStart, blockEnd, cursorPos);
        return new JsDocContext(
                Kind.PARAM_NAME, blockStart, blockEnd, tokenStart,
                tagName, prefix, qualifier, "", documented, Collections.emptySet());
    }

    private static Set<String> collectDocumentedParams(String text, int blockStart, int blockEnd, int cursorPos) {
        Set<String> params = new HashSet<>();
        int end = (blockEnd > 0) ? blockEnd - 2 : text.length();
        int lineStart = blockStart + 3;
        while (lineStart < end) {
            int nl = text.indexOf('\n', lineStart);
            int lineEnd = (nl >= 0 && nl < end) ? nl : end;
            boolean isCursorLine = cursorPos >= lineStart && cursorPos <= lineEnd;
            if (!isCursorLine) {
                int p = lineStart;
                while (p < lineEnd && Character.isWhitespace(text.charAt(p))) p++;
                if (p < lineEnd && text.charAt(p) == '*') {
                    p++;
                    while (p < lineEnd && (text.charAt(p) == ' ' || text.charAt(p) == '\t')) p++;
                }
                if (p < lineEnd && text.charAt(p) == '@') {
                    int tagEnd = p + 1;
                    while (tagEnd < lineEnd && isTagPart(text.charAt(tagEnd))) tagEnd++;
                    String tag = text.substring(p, tagEnd);
                    if ("@param".equals(tag) || "@arg".equals(tag) || "@argument".equals(tag)) {
                        int s = skipSpaces(text, tagEnd, lineEnd);
                        if (s < lineEnd && text.charAt(s) == '{') {
                            int close = findMatchingBraceForward(text, s, lineEnd);
                            if (close > 0) s = skipSpaces(text, close + 1, lineEnd);
                        }
                        if (s < lineEnd && text.charAt(s) == '[') {
                            s = skipSpaces(text, s + 1, lineEnd);
                        }
                        if (s < lineEnd && isIdentStart(text.charAt(s))) {
                            int idEnd = scanIdentEnd(text, s, lineEnd);
                            params.add(text.substring(s, idEnd));
                        }
                    }
                }
            }
            lineStart = lineEnd + 1;
        }
        return params;
    }

    private static Set<String> collectDocumentedTemplates(String text, int blockStart, int blockEnd) {
        Set<String> out = new LinkedHashSet<>();
        int end = (blockEnd > 0) ? blockEnd - 2 : text.length();
        extractTypesFromDocBlock(text, blockStart + 3, end, true, out);
        return out;
    }

    private static int findEnclosingBlockCommentStart(String text, int cursorPos) {
        int scanStart = Math.max(0, cursorPos - MAX_SCAN_WINDOW);
        if (scanStart > 0) {
            int nextNl = text.indexOf('\n', scanStart);
            if (nextNl != -1 && nextNl + 1 < cursorPos) {
                scanStart = nextNl + 1;
            }
        }

        int activeBlockStart = -1;
        boolean inLineComment = false;
        char activeQuote = 0;

        for (int i = scanStart; i < cursorPos; i++) {
            char c = text.charAt(i);
            if (inLineComment) {
                if (c == '\n') inLineComment = false;
                continue;
            }
            if (activeBlockStart >= 0) {
                if (c == '*' && i + 1 < cursorPos && text.charAt(i + 1) == '/') {
                    activeBlockStart = -1;
                    i++;
                }
                continue;
            }
            if (activeQuote != 0) {
                if (c == '\\') {
                    i++;
                    continue;
                }
                if (c == activeQuote) {
                    activeQuote = 0;
                }
                continue;
            }
            if (c == '/' && i + 1 < cursorPos) {
                char next = text.charAt(i + 1);
                if (next == '/') {
                    inLineComment = true;
                    i++;
                    continue;
                }
                if (next == '*') {
                    activeBlockStart = i;
                    i++;
                    continue;
                }
            }
            if (c == '"' || c == '\'' || c == '`') {
                activeQuote = c;
            }
        }
        return activeBlockStart;
    }

    private static int findBlockCommentEnd(String text, int from) {
        int idx = text.indexOf("*/", from);
        return idx >= 0 ? idx + 2 : text.length();
    }

    private static int findMatchingBraceForward(String text, int openBrace, int limit) {
        int depth = 0;
        for (int i = openBrace; i < limit; i++) {
            char c = text.charAt(i);
            if (c == '\'' || c == '"') {
                i = scanQuotedEnd(text, i, limit, c) - 1;
                continue;
            }
            if (c == '{') depth++;
            else if (c == '}') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    private static String extractWordBefore(String text, int cursorPos, int minOffset) {
        int s = cursorPos;
        while (s > minOffset && isIdentPart(text.charAt(s - 1))) {
            s--;
        }
        return text.substring(s, cursorPos);
    }

    private static JsDocContext proseContext(int blockStart, int blockEnd, int cursorPos) {
        return new JsDocContext(
                Kind.PROSE, blockStart, blockEnd, cursorPos,
                "", "", "", "", Collections.emptySet(), Collections.emptySet());
    }

    private static boolean isParamLikeTag(String tag) {
        return "@param".equals(tag) || "@arg".equals(tag) || "@argument".equals(tag)
                || "@property".equals(tag) || "@prop".equals(tag);
    }

    private static boolean isSymbolBlockTag(String tag) {
        return "@see".equals(tag) || "@extends".equals(tag) || "@augments".equals(tag)
                || "@implements".equals(tag) || "@memberof".equals(tag)
                || "@mixes".equals(tag) || "@borrows".equals(tag)
                || "@fires".equals(tag) || "@emits".equals(tag);
    }

    private static int skipSpaces(String text, int pos, int end) {
        while (pos < end && (text.charAt(pos) == ' ' || text.charAt(pos) == '\t')) pos++;
        return pos;
    }

    private static int scanQuotedEnd(String text, int pos, int end, char quote) {
        int i = pos + 1;
        while (i < end) {
            char c = text.charAt(i);
            if (c == '\\') {
                i += 2;
                continue;
            }
            if (c == quote) return i + 1;
            i++;
        }
        return end;
    }

    private static boolean isTagPart(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9') || c == '_' || c == '-';
    }

    private static boolean isIdentStart(char c) {
        return Character.isLetter(c) || c == '_' || c == '$';
    }

    private static boolean isIdentPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    private static int scanIdentEnd(String text, int start, int end) {
        int i = start + 1;
        while (i < end && isIdentPart(text.charAt(i))) i++;
        return i;
    }
}
