package com.cocode.vcode.ide.core.editor.indent;

import com.cocode.vcode.ide.core.diagnostic.util.KnownElements;
import com.cocode.vcode.ide.core.editor.highlight.JsDocLineScanner;
import com.cocode.vcode.ide.core.language.js.JsContextScanner;
import com.cocode.vcode.ide.core.language.js.jsdoc.JsDocContextDetector;
import com.cocode.vcode.ide.core.language.js.jsdoc.JsDocStubGenerator;
import com.cocode.vcode.ide.core.language.md.MarkdownContextScanner;
import com.cocode.vcode.ide.core.lsp.servers.HtmlEmbeddedProjector;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

/**
 * Engine calculating auto-indentation whitespace when a new line is inserted,
 * handling braces, brackets, and open HTML tags.
 */
public class IndentationEngine {
    private final String tabString;

    public IndentationEngine(int tabSize) {
        int tabSize1 = Math.max(1, tabSize);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < tabSize1; i++) sb.append(" ");
        this.tabString = sb.toString();
    }

    public static final class JsDocEnterAction {
        public final String insertBeforeCursor;
        public final String insertAfterCursor;
        public final int deleteAfterCursor;

        public JsDocEnterAction(String insertBeforeCursor, String insertAfterCursor, int deleteAfterCursor) {
            this.insertBeforeCursor = insertBeforeCursor != null ? insertBeforeCursor : "";
            this.insertAfterCursor = insertAfterCursor != null ? insertAfterCursor : "";
            this.deleteAfterCursor = Math.max(0, deleteAfterCursor);
        }
    }

    /**
     * Computes JSDoc-aware Enter-key continuation or {@code /**} stub expansion if the newline
     * at {@code newlineIndex} was inserted inside or at the opener/closer of a {@code /** ... *\/} block.
     */
    @Nullable
    public JsDocEnterAction getJsDocEnterAction(String text, int newlineIndex, FileType lang) {
        if (text == null || newlineIndex <= 0 || newlineIndex >= text.length()) {
            return null;
        }
        if (lang != FileType.JAVASCRIPT && lang != FileType.TYPESCRIPT
                && lang != FileType.HTML && lang != FileType.MARKDOWN) {
            return null;
        }

        boolean isTypeScript = (lang == FileType.TYPESCRIPT);
        if (lang == FileType.HTML) {
            HtmlEmbeddedProjector.EmbeddedRegion region = HtmlEmbeddedProjector.getRegionAt(
                    HtmlEmbeddedProjector.findEmbeddedRegions(text), newlineIndex);
            if (region == null || region.type != HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS) {
                return null;
            }
            isTypeScript = region.isTypeScript;
        } else if (lang == FileType.MARKDOWN) {
            MarkdownContextScanner.MarkdownContext mdCtx = MarkdownContextScanner.scan(text, newlineIndex);
            if (mdCtx.type != MarkdownContextScanner.ContextType.EMBEDDED_CODE_BLOCK || mdCtx.language == null) {
                return null;
            }
            String mdLang = mdCtx.language.toLowerCase(java.util.Locale.ROOT);
            if ("ts".equals(mdLang) || "typescript".equals(mdLang) || "tsx".equals(mdLang)
                    || "mts".equals(mdLang) || "cts".equals(mdLang)) {
                isTypeScript = true;
            } else if (!"js".equals(mdLang) && !"javascript".equals(mdLang) && !"jsx".equals(mdLang)
                    && !"mjs".equals(mdLang) && !"cjs".equals(mdLang)) {
                return null;
            }
        }

        int lineStart = text.lastIndexOf('\n', newlineIndex - 1) + 1;
        String currentLine = text.substring(lineStart, newlineIndex);
        String baseIndent = getLeadingWhitespace(currentLine);
        String trimmed = currentLine.trim();

        // Case A: "/**" + Enter (e.g. "/**|" or "/**|*/")
        if (trimmed.endsWith("/**")
                && JsDocLineScanner.isJsDocOpener(currentLine, currentLine.length() - 3)
                && JsContextScanner.isInsideComment(text, newlineIndex)) {
            int afterNl = newlineIndex + 1;
            int wsAfter = afterNl;
            while (wsAfter < text.length() && (text.charAt(wsAfter) == ' ' || text.charAt(wsAfter) == '\t')) {
                wsAfter++;
            }
            boolean sameLineClose = wsAfter + 2 <= text.length() && text.startsWith("*/", wsAfter);
            int deleteAfter = sameLineClose ? (wsAfter + 2 - afterNl) : 0;
            int afterCloseOffset = sameLineClose ? (wsAfter + 2) : afterNl;
            boolean alreadyClosedLater = !sameLineClose && isCommentAlreadyClosed(text, afterNl);
            boolean needsClosing = !alreadyClosedLater;

            JsDocStubGenerator.EnterStub stub = JsDocStubGenerator.generatePlainEnterBody(
                    text, afterCloseOffset, baseIndent, isTypeScript, needsClosing);
            return new JsDocEnterAction(stub.beforeCursor, stub.afterCursor, deleteAfter);
        }

        // Only continue if we are inside (or just closed) a genuine /** ... */ block
        JsDocContextDetector.JsDocContext ctx = JsDocContextDetector.detect(text, newlineIndex);
        if (ctx.kind == JsDocContextDetector.Kind.NONE) {
            // Check if the line just closed a /** ... */ block (e.g. " */|")
            if (trimmed.endsWith("*/")) {
                int closeIdx = currentLine.lastIndexOf("*/");
                if (closeIdx >= 0) {
                    JsDocContextDetector.JsDocContext beforeClose = JsDocContextDetector.detect(text, lineStart + closeIdx);
                    if (beforeClose.kind != JsDocContextDetector.Kind.NONE) {
                        int openerLineStart = text.lastIndexOf('\n', Math.max(0, beforeClose.commentStart - 1)) + 1;
                        String openerLine = text.substring(openerLineStart, beforeClose.commentStart);
                        return new JsDocEnterAction(getLeadingWhitespace(openerLine), "", 0);
                    }
                }
            }
            return null;
        }

        // Case B: Inside an open /** ... */ block on a "* ..." line
        if (trimmed.startsWith("*")) {
            return new JsDocEnterAction(baseIndent + "* ", "", 0);
        }
        return new JsDocEnterAction(baseIndent + " * ", "", 0);
    }

    private static boolean isCommentAlreadyClosed(String text, int fromOffset) {
        int len = text.length();
        for (int i = fromOffset; i < len - 1; i++) {
            char c = text.charAt(i);
            char next = text.charAt(i + 1);
            if (c == '*' && next == '/') {
                return true;
            }
            if (c == '/' && next == '*') {
                return false;
            }
        }
        return false;
    }

    /**
     * Calculates the leading indentation string for a new line inserted at the cursor position.
     */
    public String getIndentForNewLine(String text, int cursorPos, FileType lang) {
        if (text == null || cursorPos <= 0) return "";

        int minPos = Math.min(cursorPos, text.length());
        int lineStart = text.lastIndexOf('\n', minPos - 1);
        String currentLine = text.substring(lineStart + 1, minPos);

        String baseIndent = getLeadingWhitespace(currentLine);
        String trimmedLine = currentLine.trim();

        if (shouldIncreaseIndent(trimmedLine, lang)) {
            return baseIndent + getTabString();
        }

        return baseIndent;
    }

    public String getTabString() {
        return this.tabString;
    }

    /**
     * Checks whether auto-close is applicable for the given character.
     *
     * @param typed the open delimiter character
     * @return the matching closing delimiter character, or null if not applicable
     */
    public static Character checkAutoClose(char typed) {
        switch (typed) {
            case '(': return ')';
            case '[': return ']';
            case '{': return '}';
            case '"': return '"';
            case '\'': return '\'';
            case '`': return '`';
            default: return null;
        }
    }

    /**
     * Checks whether auto-close should be performed given active user settings.
     */
    public static boolean checkAutoClose(char typed, boolean autoCloseBrackets, boolean autoCloseQuotes) {
        if (typed == '(' || typed == '[' || typed == '{') return autoCloseBrackets;
        if (typed == '"' || typed == '\'' || typed == '`') return autoCloseQuotes;
        return false;
    }

    private boolean shouldIncreaseIndent(String trimmedLine, FileType lang) {
        if (trimmedLine.isEmpty()) return false;
        char last = trimmedLine.charAt(trimmedLine.length() - 1);

        if (last == '{' || last == '(' || last == '[') return true;

        if (lang == FileType.HTML || lang == FileType.TEXT) {
            if (trimmedLine.endsWith(">") && !trimmedLine.contains("</")) {
                int openAngle = trimmedLine.lastIndexOf('<');
                if (openAngle >= 0) {
                    int spaceIdx = trimmedLine.indexOf(' ', openAngle);
                    int closeAngle = trimmedLine.indexOf('>', openAngle);
                    int endIdx = spaceIdx > -1 && spaceIdx < closeAngle ? spaceIdx : closeAngle;

                    if (endIdx > openAngle + 1) {
                        String tag = trimmedLine.substring(openAngle + 1, endIdx);
                        return !KnownElements.isVoidElement(tag);
                    }
                }
            }
        }

        return false;
    }

    private String getLeadingWhitespace(String line) {
        if (line == null) return "";
        int i = 0;
        while (i < line.length() && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) {
            i++;
        }
        return i == 0 ? "" : line.substring(0, i);
    }
}