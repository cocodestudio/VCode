package com.cocode.vcode.ide.core.language.md;

import com.cocode.vcode.ide.core.editor.highlight.HighlightToken;
import com.cocode.vcode.ide.core.editor.text.ContentLine;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.language.base.SyntaxColorPalette;
import com.cocode.vcode.ide.core.language.base.SyntaxHighlighter;
import com.cocode.vcode.ide.core.language.css.CssSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.html.HtmlSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.js.JsSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.json.JsonSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.ts.TsSyntaxHighlighter;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Syntax highlighter for Markdown documents.
 */
public class MarkdownSyntaxHighlighter extends SyntaxHighlighter {

    // States for multi-line code blocks (``` fences) and frontmatter
    private static final int STATE_NORMAL = 0;
    private static final int STATE_FENCE = 1; // generic ``` block
    private static final int STATE_FENCE_JS = 2;
    private static final int STATE_FENCE_TS = 3;
    private static final int STATE_FENCE_CSS = 4;
    private static final int STATE_FENCE_HTML = 5;
    private static final int STATE_FENCE_JSON = 6;
    private static final int STATE_FENCE_DYNAMIC = 7;
    private static final int STATE_FRONTMATTER = 8;

    private final int colorHeader;
    private final int colorBold;
    private final int colorItalic;
    private final int colorCode;
    private final int colorQuote;
    private final int colorList;
    private final int colorLink;
    private final int colorStrikethrough;
    private final HtmlSyntaxHighlighter htmlHighlighter;
    private final JsSyntaxHighlighter jsHighlighter;
    private final TsSyntaxHighlighter tsHighlighter;
    private final CssSyntaxHighlighter cssHighlighter;
    private final JsonSyntaxHighlighter jsonHighlighter;
    private final Map<String, SyntaxHighlighter> dynamicHighlighters = new ConcurrentHashMap<>();
    private final List<String> dynamicLangIds = new ArrayList<>();

    public MarkdownSyntaxHighlighter() {
        this(SyntaxColorPalette.Global.get());
    }

    public MarkdownSyntaxHighlighter(@Nullable SyntaxColorPalette palette) {
        super(palette);
        colorHeader = getColor(SyntaxColorPalette.COLOR_MD_HEADER);
        colorBold = getColor(SyntaxColorPalette.COLOR_MD_BOLD);
        colorItalic = getColor(SyntaxColorPalette.COLOR_MD_ITALIC);
        colorCode = getColor(SyntaxColorPalette.COLOR_MD_CODE);
        colorQuote = getColor(SyntaxColorPalette.COLOR_MD_QUOTE);
        colorList = getColor(SyntaxColorPalette.COLOR_MD_LIST);
        colorLink = getColor(SyntaxColorPalette.COLOR_MD_LINK);
        colorStrikethrough = getColor(SyntaxColorPalette.COLOR_MD_STRIKETHROUGH);
        htmlHighlighter = new HtmlSyntaxHighlighter(this.palette);
        jsHighlighter = new JsSyntaxHighlighter(this.palette);
        tsHighlighter = new TsSyntaxHighlighter(this.palette);
        cssHighlighter = new CssSyntaxHighlighter(this.palette);
        jsonHighlighter = new JsonSyntaxHighlighter(this.palette);
    }

    MarkdownSyntaxHighlighter(Void unusedForTest) {
        super((Void) null);
        this.colorHeader = 0;
        this.colorBold = 0;
        this.colorItalic = 0;
        this.colorCode = 0;
        this.colorQuote = 0;
        this.colorList = 0;
        this.colorLink = 0;
        this.colorStrikethrough = 0;
        this.htmlHighlighter = HtmlSyntaxHighlighter.forTest();
        this.jsHighlighter = JsSyntaxHighlighter.forTest();
        this.tsHighlighter = TsSyntaxHighlighter.forTest();
        this.cssHighlighter = CssSyntaxHighlighter.forTest();
        this.jsonHighlighter = JsonSyntaxHighlighter.forTest();
    }

    MarkdownSyntaxHighlighter(int header, int bold, int italic, int code, int quote, int list, int link, int strikethrough) {
        super(quote, code, header, bold, link);
        this.colorHeader = header;
        this.colorBold = bold;
        this.colorItalic = italic;
        this.colorCode = code;
        this.colorQuote = quote;
        this.colorList = list;
        this.colorLink = link;
        this.colorStrikethrough = strikethrough;
        this.htmlHighlighter = HtmlSyntaxHighlighter.forTestWithColors(header, bold, italic, code, quote);
        this.jsHighlighter = JsSyntaxHighlighter.forTestWithColors(quote, code, code, bold, header, bold, link);
        this.tsHighlighter = TsSyntaxHighlighter.forTestWithColors(quote, code, code, bold, header, bold, link);
        this.cssHighlighter = CssSyntaxHighlighter.forTestWithColors(quote, bold, header, code, list, link);
        this.jsonHighlighter = JsonSyntaxHighlighter.forTestWithColors(header, code, bold, list, italic, link, link, link);
    }

    public static MarkdownSyntaxHighlighter forTest() {
        return new MarkdownSyntaxHighlighter((Void) null);
    }

    public static MarkdownSyntaxHighlighter forTestWithColors(int header, int bold, int italic, int code, int quote, int list, int link, int strikethrough) {
        return new MarkdownSyntaxHighlighter(header, bold, italic, code, quote, list, link, strikethrough);
    }

    private static int outerMode(int state) {
        return state & 0xF;
    }

    private static int innerState(int state) {
        return state >>> 4;
    }

    private static int packFence(int mode, int inner) {
        return (inner << 4) | (mode & 0xF);
    }

    private int resolveFenceState(String info) {
        String lang = info.trim().toLowerCase(Locale.ROOT);
        int sp = lang.indexOf(' ');
        if (sp > 0) lang = lang.substring(0, sp);
        switch (lang) {
            case "js":
            case "javascript":
            case "jsx":
            case "mjs":
            case "cjs":
                return STATE_FENCE_JS;
            case "ts":
            case "typescript":
            case "tsx":
            case "mts":
            case "cts":
                return STATE_FENCE_TS;
            case "css":
            case "scss":
            case "less":
                return STATE_FENCE_CSS;
            case "html":
            case "htm":
            case "svg":
                return STATE_FENCE_HTML;
            case "json":
            case "jsonc":
                return STATE_FENCE_JSON;
            case "xml":
            case "sh":
            case "bash":
            case "shell":
            case "firebase":
            case "":
                return STATE_FENCE;
            default:
                SyntaxHighlighter dyn = getDynamicHighlighter(lang);
                if (dyn != null) {
                    int idx = getOrRegisterDynamicIndex(lang);
                    if (idx >= 0 && idx < 16) {
                        return STATE_FENCE_DYNAMIC | (idx << 4);
                    }
                }
                return STATE_FENCE;
        }
    }

    @Nullable
    private SyntaxHighlighter getDynamicHighlighter(String lang) {
        SyntaxHighlighter cached = dynamicHighlighters.get(lang);
        if (cached != null) return cached;
        try {
            SyntaxHighlighter created = LanguageHub.getInstance().createHighlighter(palette, lang);
            if (created != null) {
                dynamicHighlighters.put(lang, created);
            }
            return created;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private synchronized int getOrRegisterDynamicIndex(String lang) {
        int idx = dynamicLangIds.indexOf(lang);
        if (idx >= 0) return idx;
        if (dynamicLangIds.size() >= 16) return -1;
        dynamicLangIds.add(lang);
        return dynamicLangIds.size() - 1;
    }

    @Nullable
    private SyntaxHighlighter highlighterForFenceMode(int mode, int state) {
        switch (mode) {
            case STATE_FENCE_JS: return jsHighlighter;
            case STATE_FENCE_TS: return tsHighlighter;
            case STATE_FENCE_CSS: return cssHighlighter;
            case STATE_FENCE_HTML: return htmlHighlighter;
            case STATE_FENCE_JSON: return jsonHighlighter;
            case STATE_FENCE_DYNAMIC:
                int idx = (state >>> 4) & 0xF;
                synchronized (this) {
                    if (idx >= 0 && idx < dynamicLangIds.size()) {
                        return getDynamicHighlighter(dynamicLangIds.get(idx));
                    }
                }
                return null;
            default:
                return null;
        }
    }

    private static boolean isRepeatedRuleChar(String s, char ch) {
        int count = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == ch) count++;
            else if (!Character.isWhitespace(c)) return false;
        }
        return count >= 3;
    }

    private static boolean isSetextUnderline(String s) {
        String trimmed = s.trim();
        if (trimmed.isEmpty()) return false;
        char first = trimmed.charAt(0);
        if (first != '=' && first != '-') return false;
        for (int i = 0; i < trimmed.length(); i++) {
            if (trimmed.charAt(i) != first) return false;
        }
        return true;
    }

    @Override
    public List<HighlightToken> tokenizeLine(String lineStr, int lineIndex, int startState) {
        List<HighlightToken> tokens = new ArrayList<>();
        int len = lineStr.length();
        int mode = outerMode(startState);
        int inner = (mode == STATE_FENCE_DYNAMIC) ? (startState >>> 8) : innerState(startState);

        // YAML frontmatter body
        if (mode == STATE_FRONTMATTER) {
            String trimmed = lineStr.trim();
            if ("---".equals(trimmed) || "...".equals(trimmed)) {
                tokens.add(new HighlightToken(lineIndex, 0, len, colorQuote, false));
                lastLineState = STATE_NORMAL;
                return tokens;
            }
            int colon = lineStr.indexOf(':');
            if (colon > 0 && !lineStr.trim().startsWith("#")) {
                tokens.add(new HighlightToken(lineIndex, 0, colon + 1, colorHeader, false));
                if (colon + 1 < len) {
                    tokens.add(new HighlightToken(lineIndex, colon + 1, len, colorCode, false));
                }
            } else if (lineStr.trim().startsWith("#")) {
                tokens.add(new HighlightToken(lineIndex, 0, len, colorQuote, false));
            }
            lastLineState = STATE_FRONTMATTER;
            return tokens;
        }

        // Fenced code block body
        if (mode >= STATE_FENCE && mode <= STATE_FENCE_DYNAMIC) {
            int indent = 0;
            while (indent < len && Character.isWhitespace(lineStr.charAt(indent))) indent++;
            int bt = indent;
            while (bt < len && lineStr.charAt(bt) == '`') bt++;
            if (bt - indent >= 3) {
                tokens.add(new HighlightToken(lineIndex, 0, len, colorCode, false));
                lastLineState = STATE_NORMAL;
                return tokens;
            }
            SyntaxHighlighter embedded = highlighterForFenceMode(mode, startState);
            if (embedded != null) {
                tokens.addAll(embedded.tokenizeLine(lineStr, lineIndex, inner));
                int nextInner = embedded.getLastLineState();
                lastLineState = (mode == STATE_FENCE_DYNAMIC)
                        ? ((nextInner << 8) | (startState & 0xFF))
                        : packFence(mode, nextInner);
            } else {
                tokens.add(new HighlightToken(lineIndex, 0, len, colorCode, false));
                lastLineState = startState;
            }
            return tokens;
        }

        // YAML frontmatter opening at line 0
        if (lineIndex == 0 && "---".equals(lineStr.trim())) {
            tokens.add(new HighlightToken(lineIndex, 0, len, colorQuote, false));
            lastLineState = STATE_FRONTMATTER;
            return tokens;
        }

        // Opening fence (with optional leading indent)
        int fenceIndent = 0;
        while (fenceIndent < len && fenceIndent < 3 && lineStr.charAt(fenceIndent) == ' ') fenceIndent++;
        if (len - fenceIndent >= 3 && lineStr.charAt(fenceIndent) == '`'
                && lineStr.charAt(fenceIndent + 1) == '`' && lineStr.charAt(fenceIndent + 2) == '`') {
            int b = fenceIndent;
            while (b < len && lineStr.charAt(b) == '`') b++;
            tokens.add(new HighlightToken(lineIndex, fenceIndent, b, colorCode, false));
            if (b < len) {
                tokens.add(new HighlightToken(lineIndex, b, len, colorHeader, false));
            }
            lastLineState = resolveFenceState(b < len ? lineStr.substring(b) : "");
            return tokens;
        }

        // Blank line
        if (len == 0) {
            lastLineState = STATE_NORMAL;
            return tokens;
        }

        int i = 0;
        while (i < len && Character.isWhitespace(lineStr.charAt(i))) i++;
        if (i >= len) {
            lastLineState = STATE_NORMAL;
            return tokens;
        }

        // Horizontal rule (---, ***, ___) or Setext heading underline (===, ---)
        if (isRepeatedRuleChar(lineStr, '-') || isRepeatedRuleChar(lineStr, '*') || isRepeatedRuleChar(lineStr, '_') || isSetextUnderline(lineStr)) {
            tokens.add(new HighlightToken(lineIndex, 0, len, isSetextUnderline(lineStr) ? colorHeader : colorList, false));
            lastLineState = STATE_NORMAL;
            return tokens;
        }

        // ATX Header: # ## ###
        if (lineStr.charAt(i) == '#') {
            tokens.add(new HighlightToken(lineIndex, i, len, colorHeader, false));
            lastLineState = STATE_NORMAL;
            return tokens;
        }

        // Block quote: >
        if (lineStr.charAt(i) == '>') {
            tokens.add(new HighlightToken(lineIndex, i, len, colorQuote, false));
            lastLineState = STATE_NORMAL;
            return tokens;
        }

        // HTML block: line starts with <
        if (lineStr.charAt(i) == '<') {
            List<HighlightToken> htmlTokens = htmlHighlighter.tokenizeLine(lineStr, lineIndex, 0);
            tokens.addAll(htmlTokens);
            lastLineState = STATE_NORMAL;
            return tokens;
        }

        // Reference link definition: [ref]: url
        if (lineStr.charAt(i) == '[') {
            int closeBr = lineStr.indexOf("]:", i + 1);
            if (closeBr != -1) {
                tokens.add(new HighlightToken(lineIndex, i, len, colorLink, false));
                lastLineState = STATE_NORMAL;
                return tokens;
            }
        }

        // Unordered list (including indented & task checkboxes): - * +
        if ((lineStr.charAt(i) == '-' || lineStr.charAt(i) == '*' || lineStr.charAt(i) == '+')
                && i + 1 < len && lineStr.charAt(i + 1) == ' ') {
            tokens.add(new HighlightToken(lineIndex, i, i + 1, colorList, false));
            i += 2;
            if (i + 2 < len && lineStr.charAt(i) == '['
                    && (lineStr.charAt(i + 1) == ' ' || lineStr.charAt(i + 1) == 'x' || lineStr.charAt(i + 1) == 'X')
                    && lineStr.charAt(i + 2) == ']') {
                tokens.add(new HighlightToken(lineIndex, i, i + 3, colorBold, false));
                i += 3;
            }
        } else if (Character.isDigit(lineStr.charAt(i))) {
            // Ordered list: 1. 2. (including indented)
            int j = i;
            while (j < len && Character.isDigit(lineStr.charAt(j))) j++;
            if (j < len && lineStr.charAt(j) == '.' && (j + 1 >= len || lineStr.charAt(j + 1) == ' ')) {
                tokens.add(new HighlightToken(lineIndex, i, j + 1, colorList, false));
                i = j + 1;
            }
        }

        // Inline scanning
        while (i < len) {
            char delim = lineStr.charAt(i);

            // Escape next character
            if (delim == '\\' && i + 1 < len) {
                i += 2;
                continue;
            }

            // Inline code: `...`
            if (delim == '`') {
                int j = i + 1;
                while (j < len && lineStr.charAt(j) != '`') j++;
                if (j < len) j++; // include closing `
                tokens.add(new HighlightToken(lineIndex, i, j, colorCode, false));
                i = j;
                continue;
            }

            // Inline HTML: <tag ...> — delegate the tag substring to HtmlSyntaxHighlighter
            if (delim == '<') {
                // Find the closing '>' (handle attributes with quoted '>' inside them)
                int j = i + 1;
                boolean inQuote = false;
                char quoteChar = 0;
                while (j < len) {
                    char ch = lineStr.charAt(j);
                    if (inQuote) {
                        if (ch == quoteChar) inQuote = false;
                    } else {
                        if (ch == '"' || ch == '\'') {
                            inQuote = true;
                            quoteChar = ch;
                        } else if (ch == '>') {
                            j++;
                            break;
                        }
                    }
                    j++;
                }
                // Tokenize the tag substring with the HTML highlighter
                String tagSub = lineStr.substring(i, Math.min(j, len));
                List<HighlightToken> htmlTokens = htmlHighlighter.tokenizeLine(tagSub, lineIndex, 0);
                for (HighlightToken t : htmlTokens) {
                    t.startCol += i;
                    t.endCol += i;
                    tokens.add(t);
                }
                i = Math.min(j, len);
                continue;
            }

            // Bold+italic: ***text*** or ___text___
            if ((delim == '*' || delim == '_') && i + 2 < len && lineStr.charAt(i + 1) == delim && lineStr.charAt(i + 2) == delim) {
                String closing = "" + delim + delim + delim;
                int j = lineStr.indexOf(closing, i + 3);
                if (j != -1) {
                    tokens.add(new HighlightToken(lineIndex, i, j + 3, colorBold, false));
                    i = j + 3;
                    continue;
                }
            }

            // Bold: **text** or __text__
            if ((delim == '*' || delim == '_') && i + 1 < len && lineStr.charAt(i + 1) == delim) {
                String closing = "" + delim + delim;
                int j = lineStr.indexOf(closing, i + 2);
                if (j != -1) {
                    tokens.add(new HighlightToken(lineIndex, i, j + 2, colorBold, false));
                    i = j + 2;
                    continue;
                }
            }

            // Italic: *text* or _text_
            if (delim == '*' || delim == '_') {
                int j = i + 1;
                while (j < len && lineStr.charAt(j) != delim) j++;
                if (j < len) {
                    tokens.add(new HighlightToken(lineIndex, i, j + 1, colorItalic, false));
                    i = j + 1;
                    continue;
                }
            }

            // Strikethrough: ~~text~~
            if (delim == '~' && i + 1 < len && lineStr.charAt(i + 1) == '~') {
                int j = lineStr.indexOf("~~", i + 2);
                if (j != -1) {
                    tokens.add(new HighlightToken(lineIndex, i, j + 2, colorStrikethrough, false));
                    i = j + 2;
                    continue;
                }
            }

            // Table pipe delimiter
            if (delim == '|') {
                tokens.add(new HighlightToken(lineIndex, i, i + 1, colorList, false));
                i++;
                continue;
            }

            // Link/image: [text](url), ![text](url), or reference link [text][ref]
            if (delim == '[' || (delim == '!' && i + 1 < len && lineStr.charAt(i + 1) == '[')) {
                int start = i;
                if (delim == '!') i++;
                int closeBracket = lineStr.indexOf(']', i + 1);
                if (closeBracket != -1 && closeBracket + 1 < len) {
                    char after = lineStr.charAt(closeBracket + 1);
                    if (after == '(') {
                        int closeParen = lineStr.indexOf(')', closeBracket + 2);
                        if (closeParen != -1) {
                            tokens.add(new HighlightToken(lineIndex, start, closeParen + 1, colorLink, false));
                            i = closeParen + 1;
                            continue;
                        }
                    } else if (after == '[') {
                        int closeRef = lineStr.indexOf(']', closeBracket + 2);
                        if (closeRef != -1) {
                            tokens.add(new HighlightToken(lineIndex, start, closeRef + 1, colorLink, false));
                            i = closeRef + 1;
                            continue;
                        }
                    }
                }
                i = start + 1;
                continue;
            }

            i++;
        }

        lastLineState = STATE_NORMAL;
        return tokens;
    }

    @Override
    public int computeEndState(ContentLine line, int startState) {
        int len = line.length();
        int mode = outerMode(startState);
        int inner = (mode == STATE_FENCE_DYNAMIC) ? (startState >>> 8) : innerState(startState);

        if (mode == STATE_FRONTMATTER) {
            String trimmed = line.toLineString().trim();
            return ("---".equals(trimmed) || "...".equals(trimmed)) ? STATE_NORMAL : STATE_FRONTMATTER;
        }

        if (mode >= STATE_FENCE && mode <= STATE_FENCE_DYNAMIC) {
            int indent = 0;
            while (indent < len && Character.isWhitespace(line.charAt(indent))) indent++;
            int bt = indent;
            while (bt < len && line.charAt(bt) == '`') bt++;
            if (bt - indent >= 3) {
                return STATE_NORMAL;
            }
            SyntaxHighlighter embedded = highlighterForFenceMode(mode, startState);
            if (embedded != null) {
                int nextInner = embedded.computeEndState(line, inner);
                return (mode == STATE_FENCE_DYNAMIC)
                        ? ((nextInner << 8) | (startState & 0xFF))
                        : packFence(mode, nextInner);
            }
            return startState;
        }

        int fenceIndent = 0;
        while (fenceIndent < len && fenceIndent < 3 && line.charAt(fenceIndent) == ' ') fenceIndent++;
        if (len - fenceIndent >= 3 && line.charAt(fenceIndent) == '`'
                && line.charAt(fenceIndent + 1) == '`' && line.charAt(fenceIndent + 2) == '`') {
            int b = fenceIndent;
            while (b < len && line.charAt(b) == '`') b++;
            String info = b < len ? line.toLineString().substring(b) : "";
            return resolveFenceState(info);
        }

        return STATE_NORMAL;
    }
}
