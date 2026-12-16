package com.cocode.vcode.ide.core.language.js;

import com.cocode.vcode.ide.core.diagnostic.util.TokenStream;
import com.cocode.vcode.ide.core.diagnostic.util.ViewportHighlighter;
import com.cocode.vcode.ide.core.editor.highlight.HighlightToken;
import com.cocode.vcode.ide.core.editor.highlight.JsDocLineScanner;
import com.cocode.vcode.ide.core.language.base.SyntaxColorPalette;
import com.cocode.vcode.ide.core.language.base.SyntaxHighlighter;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.utils.ColorParser;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Syntax highlighter for JavaScript source code.
 */
public class JsSyntaxHighlighter extends SyntaxHighlighter {

    public static final int STATE_NORMAL = 0;
    public static final int STATE_BLOCK_COMMENT = 1;
    public static final int STATE_STRING_DOUBLE = 2;
    public static final int STATE_STRING_SINGLE = 3;
    public static final int STATE_TEMPLATE_LITERAL = 4;
    public static final int STATE_TEMPLATE_EXPR = 5;

    private static final Set<String> JS_KEYWORDS = new HashSet<>();
    private static final Set<String> JS_BOOLEANS = JsKeywords.JS_BOOLEANS;

    static {
        JS_KEYWORDS.addAll(JsKeywords.JS_KEYWORDS);
        JS_KEYWORDS.addAll(JsKeywords.JS_BUILTINS);
    }

    protected final int colorFunction;
    protected final int colorBoolean;
    protected final int colorType;
    protected final int colorTag;
    protected final int colorAttribute;
    protected final int colorProperty;
    private final JsDocLineScanner.JsDocColors jsDocColors;

    public JsSyntaxHighlighter() {
        this(SyntaxColorPalette.Global.get());
    }

    public JsSyntaxHighlighter(@Nullable SyntaxColorPalette palette) {
        super(palette);
        colorFunction = getColor(SyntaxColorPalette.COLOR_JS_FUNCTION);
        colorBoolean = getColor(SyntaxColorPalette.COLOR_JS_BOOLEAN);
        int typeCol = getColor(SyntaxColorPalette.COLOR_CSS_PROPERTY);
        colorType = typeCol != 0 ? typeCol : colorKeyword;
        int tagCol = getColor(SyntaxColorPalette.COLOR_HTML_TAG);
        colorTag = tagCol != 0 ? tagCol : colorKeyword;
        int attrCol = getColor(SyntaxColorPalette.COLOR_HTML_ATTRIBUTE);
        colorAttribute = attrCol != 0 ? attrCol : colorFunction;
        colorProperty = attrCol != 0 ? attrCol : colorFunction;
        this.jsDocColors = new JsDocLineScanner.JsDocColors(
                colorComment, colorKeyword, colorType, colorOperator,
                colorString, colorNumber, colorBoolean, colorAttribute);
    }

    /**
     * Test-only constructor: skips colour resolution so unit tests
     * can construct a highlighter without a real Android {@code
     * Context}. Colours will be {@code 0} and should be overridden
     * via the resolver-supplied {@code highlightViewport} overload.
     */
    protected JsSyntaxHighlighter(Void unusedForTest) {
        super((Void) null);
        this.colorFunction = 0;
        this.colorBoolean = 0;
        this.colorType = 0;
        this.colorTag = 0;
        this.colorAttribute = 0;
        this.colorProperty = 0;
        this.jsDocColors = new JsDocLineScanner.JsDocColors(0, 0, 0, 0, 0, 0, 0, 0);
    }

    protected JsSyntaxHighlighter(int comment, int string, int keyword, int number, int function, int booleanCol, int operator) {
        super(comment, string, keyword, number, operator);
        this.colorFunction = function;
        this.colorBoolean = booleanCol;
        this.colorType = keyword;
        this.colorTag = keyword;
        this.colorAttribute = function;
        this.colorProperty = function;
        this.jsDocColors = new JsDocLineScanner.JsDocColors(
                comment, keyword, keyword, operator, string, number, booleanCol, function);
    }

    /**
     * Test-only factory: returns a highlighter that skips colour
     * resolution so unit tests can construct one without a real
     * Android {@code Context}. Colours will be {@code 0}; callers
     * that need actual colours must use the resolver-supplied
     * {@code highlightViewport} overload.
     */
    public static JsSyntaxHighlighter forTest() {
        return new JsSyntaxHighlighter((Void) null);
    }

    /**
     * Test-only factory allowing explicit test colors for JVM testing.
     */
    public static JsSyntaxHighlighter forTestWithColors(int comment, int string, int keyword, int number, int function, int booleanCol, int operator) {
        return new JsSyntaxHighlighter(comment, string, keyword, number, function, booleanCol, operator);
    }

    public static int getMode(int state) {
        return state & 0x7;
    }

    public static int getTemplateDepth(int state) {
        return (state >>> 3) & 0x7;
    }

    public static int getBraceDepth(int state) {
        int depth = getTemplateDepth(state);
        if (depth <= 1) {
            return (state >>> 6) & 0x3F;
        }
        return (state >>> (6 + (Math.min(depth, 4) - 1) * 6)) & 0x3F;
    }

    public static int packState(int mode, int templateDepth, int braceDepth) {
        return (mode & 0x7) | ((templateDepth & 0x7) << 3) | ((braceDepth & 0x3F) << 6);
    }

    private static int getBraceDepthAt(int braceStack, int level) {
        if (level <= 0 || level > 4) return 0;
        return (braceStack >>> ((level - 1) * 6)) & 0x3F;
    }

    private static int setBraceDepthAt(int braceStack, int level, int depth) {
        if (level <= 0 || level > 4) return braceStack;
        int shift = (level - 1) * 6;
        int mask = 0x3F << shift;
        return (braceStack & ~mask) | ((Math.max(0, Math.min(depth, 63)) & 0x3F) << shift);
    }

    private static final int JSDOC_FLAG_BIT = 1 << 26;
    private static final int JSDOC_BRACE_SHIFT = 23;
    private static final int JSDOC_BRACE_MASK = 0x7;

    public static boolean isInJsDocState(int state) {
        return (state & JSDOC_FLAG_BIT) != 0;
    }

    public static int getJsDocTypeBraceDepth(int state) {
        return isInJsDocState(state) ? ((state >>> JSDOC_BRACE_SHIFT) & JSDOC_BRACE_MASK) : 0;
    }

    private static int packFullState(int mode, int templateDepth, int braceStack, boolean inJsDoc, int jsDocTypeBraceDepth) {
        if (inJsDoc) {
            // Keep bits 0..26 only so JSDoc state survives HtmlSyntaxHighlighter (<< 5) and MarkdownSyntaxHighlighter (<< 4).
            return (mode & 0x7)
                    | ((Math.min(templateDepth, 7) & 0x7) << 3)
                    | ((braceStack & 0x1FFFF) << 6)
                    | ((Math.max(0, Math.min(jsDocTypeBraceDepth, 7)) & JSDOC_BRACE_MASK) << JSDOC_BRACE_SHIFT)
                    | JSDOC_FLAG_BIT;
        }
        return (mode & 0x7)
                | ((Math.min(templateDepth, 7) & 0x7) << 3)
                | ((braceStack & 0xFFFFFF) << 6);
    }

    private static boolean isRegexAllowedAfterKeyword(CharSequence cs, int start, int end) {
        int len = end - start;
        if (len < 2 || len > 10) return false;
        char c0 = cs.charAt(start);
        switch (len) {
            case 2:
                return (c0 == 'i' && match(cs, start, end, "in")) || (c0 == 'o' && match(cs, start, end, "of"));
            case 3:
                return c0 == 'n' && match(cs, start, end, "new");
            case 4:
                return (c0 == 'c' && match(cs, start, end, "case")) || (c0 == 'v' && match(cs, start, end, "void"));
            case 5:
                return (c0 == 'y' && match(cs, start, end, "yield")) || (c0 == 'a' && match(cs, start, end, "await")) || (c0 == 't' && match(cs, start, end, "throw"));
            case 6:
                return (c0 == 'r' && match(cs, start, end, "return")) || (c0 == 't' && match(cs, start, end, "typeof")) || (c0 == 'd' && match(cs, start, end, "delete"));
            case 10:
                return match(cs, start, end, "instanceof");
            default:
                return false;
        }
    }

    private static boolean isRegexAllowedAfterKeyword(String word) {
        return word != null && isRegexAllowedAfterKeyword(word, 0, word.length());
    }

    private static int matchOperator(String s, int pos, int len) {
        if (pos >= len) return 0;
        char c1 = s.charAt(pos);
        char c2 = (pos + 1 < len) ? s.charAt(pos + 1) : '\0';
        char c3 = (pos + 2 < len) ? s.charAt(pos + 2) : '\0';
        char c4 = (pos + 3 < len) ? s.charAt(pos + 3) : '\0';

        // 4-char operators
        if (c1 == '>' && c2 == '>' && c3 == '>' && c4 == '=') return 4;

        // 3-char operators
        if (c1 == '.' && c2 == '.' && c3 == '.') return 3;
        if (c1 == '=' && c2 == '=' && c3 == '=') return 3;
        if (c1 == '!' && c2 == '=' && c3 == '=') return 3;
        if (c1 == '>' && c2 == '>' && c3 == '>') return 3;
        if (c1 == '<' && c2 == '<' && c3 == '=') return 3;
        if (c1 == '>' && c2 == '>' && c3 == '=') return 3;
        if (c1 == '*' && c2 == '*' && c3 == '=') return 3;
        if (c1 == '&' && c2 == '&' && c3 == '=') return 3;
        if (c1 == '|' && c2 == '|' && c3 == '=') return 3;
        if (c1 == '?' && c2 == '?' && c3 == '=') return 3;

        // 2-char operators
        if (c1 == '=' && c2 == '>') return 2;
        if (c1 == '=' && c2 == '=') return 2;
        if (c1 == '!' && c2 == '=') return 2;
        if (c1 == '<' && c2 == '=') return 2;
        if (c1 == '>' && c2 == '=') return 2;
        if (c1 == '&' && c2 == '&') return 2;
        if (c1 == '|' && c2 == '|') return 2;
        if (c1 == '?' && c2 == '?') return 2;
        if (c1 == '?' && c2 == '.') return 2;
        if (c1 == '+' && c2 == '+') return 2;
        if (c1 == '-' && c2 == '-') return 2;
        if (c1 == '+' && c2 == '=') return 2;
        if (c1 == '-' && c2 == '=') return 2;
        if (c1 == '*' && c2 == '=') return 2;
        if (c1 == '/' && c2 == '=') return 2;
        if (c1 == '%' && c2 == '=') return 2;
        if (c1 == '&' && c2 == '=') return 2;
        if (c1 == '|' && c2 == '=') return 2;
        if (c1 == '^' && c2 == '=') return 2;
        if (c1 == '<' && c2 == '<') return 2;
        if (c1 == '>' && c2 == '>') return 2;
        if (c1 == '*' && c2 == '*') return 2;

        // 1-char operators
        switch (c1) {
            case '+':
            case '-':
            case '*':
            case '%':
            case '&':
            case '|':
            case '^':
            case '~':
            case '!':
            case '<':
            case '>':
            case '=':
            case '?':
            case ':':
            case '.':
                return 1;
            default:
                return 0;
        }
    }

    @Override
    protected boolean isKeyword(String word) {
        return JS_KEYWORDS.contains(word) || JS_BOOLEANS.contains(word)
                || "as".equals(word) || "using".equals(word) || "accessor".equals(word);
    }

    protected boolean isTypeIdentifier(CharSequence cs, int start, int end) {
        return false;
    }

    private static boolean isControlParenKeyword(CharSequence cs, int start, int end) {
        int len = end - start;
        if (len == 2) return match(cs, start, end, "if");
        if (len == 3) return match(cs, start, end, "for");
        if (len == 4) return match(cs, start, end, "with");
        if (len == 5) return match(cs, start, end, "while");
        return false;
    }

    private int emitCommentWithJsDocTags(List<HighlightToken> tokens, String lineStr, int lineIndex,
                                         int start, int end, boolean isJsDoc, int jsDocTypeBraceDepth) {
        if (!isJsDoc || end <= start) {
            tokens.add(new HighlightToken(lineIndex, start, end, colorComment, HighlightToken.TYPE_COMMENT, false, false, 0, null));
            return 0;
        }
        return JsDocLineScanner.scanLine(lineIndex, lineStr, start, end, jsDocTypeBraceDepth, jsDocColors, tokens);
    }

    protected boolean isBoolean(CharSequence cs, int start, int end) {
        int len = end - start;
        if (len == 4) return match(cs, start, end, "true");
        if (len == 5) return match(cs, start, end, "false");
        return false;
    }

    protected boolean isBoolean(String word) {
        return word != null && isBoolean(word, 0, word.length());
    }

    @Override
    public List<HighlightToken> tokenizeLine(String lineStr, int lineIndex, int startState) {
        List<HighlightToken> tokens = new ArrayList<>();
        int len = lineStr.length();
        int mode = getMode(startState);
        int templateDepth = getTemplateDepth(startState);
        boolean inJsDoc = isInJsDocState(startState);
        int braceStack = (startState >>> 6) & (inJsDoc ? 0x1FFFF : 0xFFFFFF);
        int jsDocTypeBraceDepth = getJsDocTypeBraceDepth(startState);

        if (mode == STATE_TEMPLATE_LITERAL && templateDepth == 0) {
            templateDepth = 1;
        }
        int braceDepth = getBraceDepthAt(braceStack, templateDepth);

        int i = 0;
        int lastTokenType = 0;
        int parenDepth = 0;
        int controlParenMask = 0;
        boolean pendingControlParen = false;

        while (i < len) {
            char c = lineStr.charAt(i);

            // Block comment continuation
            if (mode == STATE_BLOCK_COMMENT) {
                int commentEnd = lineStr.indexOf("*/", i);
                if (commentEnd != -1) {
                    emitCommentWithJsDocTags(tokens, lineStr, lineIndex, i, commentEnd + 2, inJsDoc, jsDocTypeBraceDepth);
                    i = commentEnd + 2;
                    inJsDoc = false;
                    jsDocTypeBraceDepth = 0;
                    mode = (templateDepth > 0 && braceDepth > 0) ? STATE_TEMPLATE_EXPR : (templateDepth > 0 ? STATE_TEMPLATE_LITERAL : STATE_NORMAL);
                } else {
                    jsDocTypeBraceDepth = emitCommentWithJsDocTags(tokens, lineStr, lineIndex, i, len, inJsDoc, jsDocTypeBraceDepth);
                    i = len;
                }
                continue;
            }

            // String continuation
            if (mode == STATE_STRING_DOUBLE || mode == STATE_STRING_SINGLE) {
                char quote = (mode == STATE_STRING_DOUBLE) ? '"' : '\'';
                int j = i;
                while (j < len) {
                    if (lineStr.charAt(j) == '\\') {
                        j += 2;
                        continue;
                    }
                    if (lineStr.charAt(j) == quote) {
                        j++;
                        break;
                    }
                    j++;
                }
                tokens.add(new HighlightToken(lineIndex, i, Math.min(j, len), colorString, false));
                if (j < len || (j == len && lineStr.charAt(len - 1) == quote && (len < 2 || lineStr.charAt(len - 2) != '\\'))) {
                    mode = (templateDepth > 0 && braceDepth > 0) ? STATE_TEMPLATE_EXPR : (templateDepth > 0 ? STATE_TEMPLATE_LITERAL : STATE_NORMAL);
                }
                i = j;
                lastTokenType = 1;
                continue;
            }

            // Template literal string continuation
            if (mode == STATE_TEMPLATE_LITERAL) {
                int j = i;
                int tokenEnd = -1;
                boolean openedExpr = false;
                boolean closedTemplate = false;

                while (j < len) {
                    char ch = lineStr.charAt(j);
                    if (ch == '\\') {
                        j += 2;
                        continue;
                    }
                    if (ch == '$' && j + 1 < len && lineStr.charAt(j + 1) == '{') {
                        tokenEnd = j;
                        openedExpr = true;
                        break;
                    }
                    if (ch == '`') {
                        tokenEnd = j + 1;
                        closedTemplate = true;
                        break;
                    }
                    j++;
                }

                if (openedExpr) {
                    if (tokenEnd > i) {
                        tokens.add(new HighlightToken(lineIndex, i, tokenEnd, colorString, false));
                    }
                    tokens.add(new HighlightToken(lineIndex, tokenEnd, tokenEnd + 2, colorOperator, false));
                    i = tokenEnd + 2;
                    mode = STATE_TEMPLATE_EXPR;
                    braceDepth = 1;
                    lastTokenType = 0;
                    continue;
                } else if (closedTemplate) {
                    tokens.add(new HighlightToken(lineIndex, i, tokenEnd, colorString, false));
                    i = tokenEnd;
                    templateDepth--;
                    if (templateDepth > 0) {
                        mode = STATE_TEMPLATE_EXPR;
                        braceDepth = getBraceDepthAt(braceStack, templateDepth);
                    } else {
                        mode = STATE_NORMAL;
                        templateDepth = 0;
                        braceDepth = 0;
                        braceStack = 0;
                    }
                    lastTokenType = 1;
                    continue;
                } else {
                    tokens.add(new HighlightToken(lineIndex, i, len, colorString, false));
                    i = len;
                    continue;
                }
            }

            // Comments
            if (c == '/' && i + 1 < len) {
                if (lineStr.charAt(i + 1) == '*') {
                    boolean jsDoc = JsDocLineScanner.isJsDocOpener(lineStr, i);
                    int commentEnd = lineStr.indexOf("*/", i + 2);
                    if (commentEnd != -1) {
                        emitCommentWithJsDocTags(tokens, lineStr, lineIndex, i, commentEnd + 2, jsDoc, 0);
                        i = commentEnd + 2;
                    } else {
                        jsDocTypeBraceDepth = emitCommentWithJsDocTags(tokens, lineStr, lineIndex, i, len, jsDoc, 0);
                        mode = STATE_BLOCK_COMMENT;
                        inJsDoc = jsDoc;
                        i = len;
                    }
                    continue;
                } else if (lineStr.charAt(i + 1) == '/') {
                    tokens.add(new HighlightToken(lineIndex, i, len, colorComment, HighlightToken.TYPE_COMMENT, false, false, 0, null));
                    i = len;
                    continue;
                }
            }

            // Opening template literal in code mode
            if (c == '`') {
                if (templateDepth > 0) {
                    braceStack = setBraceDepthAt(braceStack, templateDepth, braceDepth);
                }
                templateDepth++;
                braceDepth = 0;
                mode = STATE_TEMPLATE_LITERAL;
                int j = i + 1;
                int tokenEnd = -1;
                boolean openedExpr = false;
                boolean closedTemplate = false;

                while (j < len) {
                    char ch = lineStr.charAt(j);
                    if (ch == '\\') {
                        j += 2;
                        continue;
                    }
                    if (ch == '$' && j + 1 < len && lineStr.charAt(j + 1) == '{') {
                        tokenEnd = j;
                        openedExpr = true;
                        break;
                    }
                    if (ch == '`') {
                        tokenEnd = j + 1;
                        closedTemplate = true;
                        break;
                    }
                    j++;
                }

                if (openedExpr) {
                    tokens.add(new HighlightToken(lineIndex, i, tokenEnd, colorString, false));
                    tokens.add(new HighlightToken(lineIndex, tokenEnd, tokenEnd + 2, colorOperator, false));
                    i = tokenEnd + 2;
                    mode = STATE_TEMPLATE_EXPR;
                    braceDepth = 1;
                    lastTokenType = 0;
                    continue;
                } else if (closedTemplate) {
                    tokens.add(new HighlightToken(lineIndex, i, tokenEnd, colorString, false));
                    i = tokenEnd;
                    templateDepth--;
                    if (templateDepth > 0) {
                        mode = STATE_TEMPLATE_EXPR;
                        braceDepth = getBraceDepthAt(braceStack, templateDepth);
                    } else {
                        mode = STATE_NORMAL;
                        templateDepth = 0;
                        braceDepth = 0;
                        braceStack = 0;
                    }
                    lastTokenType = 1;
                    continue;
                } else {
                    tokens.add(new HighlightToken(lineIndex, i, len, colorString, false));
                    i = len;
                    continue;
                }
            }

            // Regular strings
            if (c == '"' || c == '\'') {
                int j = i + 1;
                boolean closed = false;
                while (j < len) {
                    if (lineStr.charAt(j) == '\\') {
                        j += 2;
                        continue;
                    }
                    if (lineStr.charAt(j) == c) {
                        closed = true;
                        j++;
                        break;
                    }
                    j++;
                }
                tokens.add(new HighlightToken(lineIndex, i, Math.min(j, len), colorString, false));
                if (!closed) {
                    mode = (c == '"') ? STATE_STRING_DOUBLE : STATE_STRING_SINGLE;
                }
                i = j;
                lastTokenType = 1;
                continue;
            }

            // Braces inside template expressions
            if (mode == STATE_TEMPLATE_EXPR) {
                if (c == '{') {
                    braceDepth++;
                    tokens.add(new HighlightToken(lineIndex, i, i + 1, colorOperator, false));
                    i++;
                    lastTokenType = 0;
                    continue;
                }
                if (c == '}') {
                    braceDepth--;
                    if (braceDepth == 0) {
                        tokens.add(new HighlightToken(lineIndex, i, i + 1, colorOperator, false));
                        i++;
                        mode = STATE_TEMPLATE_LITERAL;
                        lastTokenType = 0;
                        continue;
                    } else {
                        tokens.add(new HighlightToken(lineIndex, i, i + 1, colorOperator, false));
                        i++;
                        lastTokenType = 1;
                        continue;
                    }
                }
            }

            // Decorators (@dec)
            if (c == '@' && i + 1 < len && (Character.isLetter(lineStr.charAt(i + 1)) || lineStr.charAt(i + 1) == '_' || lineStr.charAt(i + 1) == '$')) {
                int j = i + 1;
                while (j < len && (Character.isLetterOrDigit(lineStr.charAt(j)) || lineStr.charAt(j) == '_' || lineStr.charAt(j) == '$')) {
                    j++;
                }
                tokens.add(new HighlightToken(lineIndex, i, j, colorKeyword, false));
                i = j;
                lastTokenType = 1;
                continue;
            }

            // Private class fields/methods (#secret) and hex colors (#RGB, #RRGGBB, #RRGGBBAA)
            if (c == '#') {
                int j = i + 1;
                boolean allHex = true;
                while (j < len && (Character.isLetterOrDigit(lineStr.charAt(j)) || lineStr.charAt(j) == '_' || lineStr.charAt(j) == '$')) {
                    if (!isHex(lineStr.charAt(j))) {
                        allHex = false;
                    }
                    j++;
                }
                if (allHex && (j - i == 4 || j - i == 7 || j - i == 9)) {
                    Integer colorVal = ColorParser.parse(lineStr.substring(i, j));
                    if (colorVal != null) {
                        tokens.add(new HighlightToken(lineIndex, i, j, colorNumber, false, true, colorVal));
                    } else {
                        tokens.add(new HighlightToken(lineIndex, i, j, colorNumber, false));
                    }
                    i = j;
                    lastTokenType = 1;
                    continue;
                } else if (j > i + 1) {
                    tokens.add(new HighlightToken(lineIndex, i, j, colorProperty, false));
                    i = j;
                    lastTokenType = 1;
                    continue;
                }
            }

            // JSX/TSX tag & attribute highlighting in expression position
            if (c == '<' && lastTokenType == 0 && i + 1 < len) {
                char nextC = lineStr.charAt(i + 1);
                boolean isClosing = (nextC == '/');
                int nameStart = isClosing ? i + 2 : i + 1;
                if (nextC == '>' || (isClosing && nameStart < len && lineStr.charAt(nameStart) == '>')) {
                    int endFrag = isClosing ? i + 3 : i + 2;
                    tokens.add(new HighlightToken(lineIndex, i, endFrag, colorOperator, false));
                    i = endFrag;
                    lastTokenType = isClosing ? 1 : 0;
                    continue;
                }
                if (nameStart < len && (Character.isLetter(lineStr.charAt(nameStart)) || lineStr.charAt(nameStart) == '_' || lineStr.charAt(nameStart) == '$')) {
                    int tagEnd = nameStart;
                    while (tagEnd < len && (Character.isLetterOrDigit(lineStr.charAt(tagEnd)) || lineStr.charAt(tagEnd) == '_' || lineStr.charAt(tagEnd) == '$' || lineStr.charAt(tagEnd) == '.' || lineStr.charAt(tagEnd) == '-')) {
                        tagEnd++;
                    }
                    tokens.add(new HighlightToken(lineIndex, i, nameStart, colorOperator, false));
                    tokens.add(new HighlightToken(lineIndex, nameStart, tagEnd, colorTag, false));
                    int j = tagEnd;
                    while (j < len) {
                        char jc = lineStr.charAt(j);
                        if (jc == '/' && j + 1 < len && lineStr.charAt(j + 1) == '>') {
                            tokens.add(new HighlightToken(lineIndex, j, j + 2, colorOperator, false));
                            j += 2;
                            lastTokenType = 1;
                            break;
                        }
                        if (jc == '>') {
                            tokens.add(new HighlightToken(lineIndex, j, j + 1, colorOperator, false));
                            j++;
                            lastTokenType = isClosing ? 1 : 0;
                            break;
                        }
                        if (jc == '"' || jc == '\'') {
                            int sEnd = j + 1;
                            while (sEnd < len) {
                                if (lineStr.charAt(sEnd) == '\\') {
                                    sEnd += 2;
                                    continue;
                                }
                                if (lineStr.charAt(sEnd) == jc) {
                                    sEnd++;
                                    break;
                                }
                                sEnd++;
                            }
                            tokens.add(new HighlightToken(lineIndex, j, Math.min(sEnd, len), colorString, false));
                            j = Math.min(sEnd, len);
                            continue;
                        }
                        if (jc == '{') {
                            j++;
                            break;
                        }
                        if (Character.isLetter(jc) || jc == '_' || jc == '$' || jc == '-') {
                            int aEnd = j;
                            while (aEnd < len && (Character.isLetterOrDigit(lineStr.charAt(aEnd)) || lineStr.charAt(aEnd) == '_' || lineStr.charAt(aEnd) == '$' || lineStr.charAt(aEnd) == '-')) {
                                aEnd++;
                            }
                            tokens.add(new HighlightToken(lineIndex, j, aEnd, colorAttribute, false));
                            j = aEnd;
                            continue;
                        }
                        if (jc == '=') {
                            tokens.add(new HighlightToken(lineIndex, j, j + 1, colorOperator, false));
                        }
                        j++;
                    }
                    i = j;
                    continue;
                }
            }

            // Regex literal vs division
            if (c == '/') {
                if (lastTokenType == 0) {
                    int j = i + 1;
                    boolean inCharClass = false;
                    boolean closed = false;
                    while (j < len) {
                        char rc = lineStr.charAt(j);
                        if (rc == '\\') {
                            j += 2;
                            continue;
                        }
                        if (rc == '[') inCharClass = true;
                        else if (rc == ']') inCharClass = false;
                        else if (rc == '/' && !inCharClass) {
                            closed = true;
                            j++;
                            break;
                        }
                        j++;
                    }
                    if (closed) {
                        while (j < len && Character.isLetter(lineStr.charAt(j))) j++;
                        tokens.add(new HighlightToken(lineIndex, i, j, colorString, false));
                        i = j;
                        lastTokenType = 1;
                        continue;
                    }
                }
                if (i + 1 < len && lineStr.charAt(i + 1) == '=') {
                    tokens.add(new HighlightToken(lineIndex, i, i + 2, colorOperator, false));
                    i += 2;
                } else {
                    tokens.add(new HighlightToken(lineIndex, i, i + 1, colorOperator, false));
                    i++;
                }
                lastTokenType = 0;
                continue;
            }

            // Numbers (with greedy dot fix)
            if (Character.isDigit(c)) {
                int j = i;
                if (c == '0' && j + 1 < len && (lineStr.charAt(j + 1) == 'x' || lineStr.charAt(j + 1) == 'X')) {
                    j += 2;
                    while (j < len && (isHex(lineStr.charAt(j)) || lineStr.charAt(j) == '_')) j++;
                } else if (c == '0' && j + 1 < len && (lineStr.charAt(j + 1) == 'b' || lineStr.charAt(j + 1) == 'B')) {
                    j += 2;
                    while (j < len && (lineStr.charAt(j) == '0' || lineStr.charAt(j) == '1' || lineStr.charAt(j) == '_'))
                        j++;
                } else if (c == '0' && j + 1 < len && (lineStr.charAt(j + 1) == 'o' || lineStr.charAt(j + 1) == 'O')) {
                    j += 2;
                    while (j < len && ((lineStr.charAt(j) >= '0' && lineStr.charAt(j) <= '7') || lineStr.charAt(j) == '_'))
                        j++;
                } else {
                    boolean hasDot = false;
                    while (j < len) {
                        char ch = lineStr.charAt(j);
                        if (Character.isDigit(ch) || ch == '_') {
                            j++;
                        } else if (ch == '.' && !hasDot && j + 1 < len && Character.isDigit(lineStr.charAt(j + 1))) {
                            hasDot = true;
                            j++;
                        } else if ((ch == 'e' || ch == 'E') && j + 1 < len) {
                            j++;
                            if (j < len && (lineStr.charAt(j) == '+' || lineStr.charAt(j) == '-'))
                                j++;
                            while (j < len && Character.isDigit(lineStr.charAt(j))) j++;
                            break;
                        } else {
                            break;
                        }
                    }
                }
                if (j < len && lineStr.charAt(j) == 'n') j++;
                tokens.add(new HighlightToken(lineIndex, i, j, colorNumber, false));
                i = j;
                lastTokenType = 1;
                continue;
            }

            // Keywords and identifiers
            if (Character.isLetter(c) || c == '_' || c == '$') {
                int j = i;
                while (j < len && (Character.isLetterOrDigit(lineStr.charAt(j)) || lineStr.charAt(j) == '_' || lineStr.charAt(j) == '$')) {
                    j++;
                }
                if (isKeyword(lineStr, i, j)) {
                    if (isBoolean(lineStr, i, j)) {
                        tokens.add(new HighlightToken(lineIndex, i, j, colorBoolean, HighlightToken.TYPE_BOOLEAN, false, false, 0, null));
                    } else {
                        tokens.add(new HighlightToken(lineIndex, i, j, colorKeyword, HighlightToken.TYPE_KEYWORD, false, false, 0, null));
                    }
                    pendingControlParen = isControlParenKeyword(lineStr, i, j);
                    lastTokenType = isRegexAllowedAfterKeyword(lineStr, i, j) ? 0 : 1;
                } else if (isTypeIdentifier(lineStr, i, j)) {
                    tokens.add(new HighlightToken(lineIndex, i, j, colorType, HighlightToken.TYPE_TYPE, false, false, 0, null));
                    pendingControlParen = false;
                    lastTokenType = 1;
                } else {
                    int k = j;
                    while (k < len && Character.isWhitespace(lineStr.charAt(k))) {
                        k++;
                    }
                    if (k < len && lineStr.charAt(k) == '(') {
                        tokens.add(new HighlightToken(lineIndex, i, j, colorFunction, false));
                    } else if ((match(lineStr, i, j, "rgb") || match(lineStr, i, j, "rgba") || match(lineStr, i, j, "hsl") || match(lineStr, i, j, "hsla")) && j < len && lineStr.charAt(j) == '(') {
                        int closeIdx = lineStr.indexOf(')', j);
                        if (closeIdx != -1) {
                            Integer fnColor = ColorParser.parse(lineStr.substring(i, closeIdx + 1));
                            if (fnColor != null) {
                                tokens.add(new HighlightToken(lineIndex, i, closeIdx + 1, colorNumber, false, true, fnColor));
                                j = closeIdx + 1;
                            }
                        }
                    } else {
                        String word = lineStr.substring(i, j);
                        Integer cssColor = ColorParser.parse(word);
                        if (cssColor != null) {
                            tokens.add(new HighlightToken(lineIndex, i, j, colorNumber, false, true, cssColor));
                        }
                    }
                    lastTokenType = 1;
                }
                i = j;
                continue;
            }

            // Operators
            int opLen = matchOperator(lineStr, i, len);
            if (opLen > 0) {
                tokens.add(new HighlightToken(lineIndex, i, i + opLen, colorOperator, false));
                char firstOp = lineStr.charAt(i);
                char secondOp = (opLen >= 2) ? lineStr.charAt(i + 1) : '\0';
                boolean isIncDec = (opLen == 2) && ((firstOp == '+' && secondOp == '+') || (firstOp == '-' && secondOp == '-'));
                i += opLen;
                lastTokenType = isIncDec ? 1 : 0;
                pendingControlParen = false;
                continue;
            }

            // Single punctuation
            if (c == '(') {
                if (pendingControlParen && parenDepth < 30) {
                    controlParenMask |= (1 << parenDepth);
                }
                pendingControlParen = false;
                parenDepth++;
                lastTokenType = 0;
            } else if (c == ')') {
                if (parenDepth > 0) parenDepth--;
                boolean wasControl = (parenDepth < 30) && ((controlParenMask & (1 << parenDepth)) != 0);
                if (parenDepth < 30) {
                    controlParenMask &= ~(1 << parenDepth);
                }
                lastTokenType = wasControl ? 0 : 1;
                pendingControlParen = false;
            } else if (c == '[') {
                lastTokenType = 0;
                pendingControlParen = false;
            } else if (c == ']') {
                lastTokenType = 1;
                pendingControlParen = false;
            } else if (c == ',' || c == ';') {
                lastTokenType = 0;
                pendingControlParen = false;
            } else if (c == '{' && mode != STATE_TEMPLATE_EXPR) {
                lastTokenType = 0;
                pendingControlParen = false;
            } else if (c == '}' && mode != STATE_TEMPLATE_EXPR) {
                lastTokenType = 1;
                pendingControlParen = false;
            }

            i++;
        }

        braceStack = setBraceDepthAt(braceStack, templateDepth, braceDepth);
        lastLineState = packFullState(mode, templateDepth, braceStack, inJsDoc, jsDocTypeBraceDepth);
        return tokens;
    }

    @Override
    public int computeEndState(com.cocode.vcode.ide.core.editor.text.ContentLine line, int startState) {
        int len = line.length();
        int mode = getMode(startState);
        int templateDepth = getTemplateDepth(startState);
        boolean inJsDoc = isInJsDocState(startState);
        int braceStack = (startState >>> 6) & (inJsDoc ? 0x1FFFF : 0xFFFFFF);
        int jsDocTypeBraceDepth = getJsDocTypeBraceDepth(startState);

        if (mode == STATE_TEMPLATE_LITERAL && templateDepth == 0) {
            templateDepth = 1;
        }
        int braceDepth = getBraceDepthAt(braceStack, templateDepth);

        int i = 0;
        while (i < len) {
            char c = line.charAt(i);

            if (mode == STATE_BLOCK_COMMENT) {
                int commentEnd = -1;
                for (int k = i; k < len - 1; k++) {
                    if (line.charAt(k) == '*' && line.charAt(k + 1) == '/') {
                        commentEnd = k;
                        break;
                    }
                }
                if (commentEnd != -1) {
                    i = commentEnd + 2;
                    inJsDoc = false;
                    jsDocTypeBraceDepth = 0;
                    mode = (templateDepth > 0 && braceDepth > 0) ? STATE_TEMPLATE_EXPR : (templateDepth > 0 ? STATE_TEMPLATE_LITERAL : STATE_NORMAL);
                } else {
                    if (inJsDoc) {
                        jsDocTypeBraceDepth = JsDocLineScanner.scanLine(0, line, i, len, jsDocTypeBraceDepth, jsDocColors, null);
                    }
                    i = len;
                }
                continue;
            }

            if (mode == STATE_STRING_DOUBLE || mode == STATE_STRING_SINGLE) {
                char quote = (mode == STATE_STRING_DOUBLE) ? '"' : '\'';
                int j = i;
                while (j < len) {
                    if (line.charAt(j) == '\\') {
                        j += 2;
                        continue;
                    }
                    if (line.charAt(j) == quote) {
                        j++;
                        break;
                    }
                    j++;
                }
                if (j < len || (j == len && line.charAt(len - 1) == quote && (len < 2 || line.charAt(len - 2) != '\\'))) {
                    mode = (templateDepth > 0 && braceDepth > 0) ? STATE_TEMPLATE_EXPR : (templateDepth > 0 ? STATE_TEMPLATE_LITERAL : STATE_NORMAL);
                }
                i = j;
                continue;
            }

            if (mode == STATE_TEMPLATE_LITERAL) {
                int j = i;
                int tokenEnd = -1;
                boolean openedExpr = false;
                boolean closedTemplate = false;

                while (j < len) {
                    char ch = line.charAt(j);
                    if (ch == '\\') {
                        j += 2;
                        continue;
                    }
                    if (ch == '$' && j + 1 < len && line.charAt(j + 1) == '{') {
                        tokenEnd = j;
                        openedExpr = true;
                        break;
                    }
                    if (ch == '`') {
                        tokenEnd = j + 1;
                        closedTemplate = true;
                        break;
                    }
                    j++;
                }

                if (openedExpr) {
                    i = tokenEnd + 2;
                    mode = STATE_TEMPLATE_EXPR;
                    braceDepth = 1;
                    continue;
                } else if (closedTemplate) {
                    i = tokenEnd;
                    templateDepth--;
                    if (templateDepth > 0) {
                        mode = STATE_TEMPLATE_EXPR;
                        braceDepth = getBraceDepthAt(braceStack, templateDepth);
                    } else {
                        mode = STATE_NORMAL;
                        templateDepth = 0;
                        braceDepth = 0;
                        braceStack = 0;
                    }
                    continue;
                } else {
                    i = len;
                    continue;
                }
            }

            if (c == '/' && i + 1 < len) {
                if (line.charAt(i + 1) == '*') {
                    boolean jsDoc = JsDocLineScanner.isJsDocOpener(line, i);
                    int commentEnd = -1;
                    for (int k = i + 2; k < len - 1; k++) {
                        if (line.charAt(k) == '*' && line.charAt(k + 1) == '/') {
                            commentEnd = k;
                            break;
                        }
                    }
                    if (commentEnd != -1) {
                        i = commentEnd + 2;
                    } else {
                        mode = STATE_BLOCK_COMMENT;
                        inJsDoc = jsDoc;
                        if (jsDoc) {
                            jsDocTypeBraceDepth = JsDocLineScanner.scanLine(0, line, i, len, 0, jsDocColors, null);
                        } else {
                            jsDocTypeBraceDepth = 0;
                        }
                        i = len;
                    }
                    continue;
                } else if (line.charAt(i + 1) == '/') {
                    i = len;
                    continue;
                }
            }

            if (c == '`') {
                if (templateDepth > 0) {
                    braceStack = setBraceDepthAt(braceStack, templateDepth, braceDepth);
                }
                templateDepth++;
                braceDepth = 0;
                mode = STATE_TEMPLATE_LITERAL;
                int j = i + 1;
                int tokenEnd = -1;
                boolean openedExpr = false;
                boolean closedTemplate = false;

                while (j < len) {
                    char ch = line.charAt(j);
                    if (ch == '\\') {
                        j += 2;
                        continue;
                    }
                    if (ch == '$' && j + 1 < len && line.charAt(j + 1) == '{') {
                        tokenEnd = j;
                        openedExpr = true;
                        break;
                    }
                    if (ch == '`') {
                        tokenEnd = j + 1;
                        closedTemplate = true;
                        break;
                    }
                    j++;
                }

                if (openedExpr) {
                    i = tokenEnd + 2;
                    mode = STATE_TEMPLATE_EXPR;
                    braceDepth = 1;
                    continue;
                } else if (closedTemplate) {
                    i = tokenEnd;
                    templateDepth--;
                    if (templateDepth > 0) {
                        mode = STATE_TEMPLATE_EXPR;
                        braceDepth = getBraceDepthAt(braceStack, templateDepth);
                    } else {
                        mode = STATE_NORMAL;
                        templateDepth = 0;
                        braceDepth = 0;
                        braceStack = 0;
                    }
                    continue;
                } else {
                    i = len;
                    continue;
                }
            }

            if (c == '"' || c == '\'') {
                int j = i + 1;
                boolean closed = false;
                while (j < len) {
                    if (line.charAt(j) == '\\') {
                        j += 2;
                        continue;
                    }
                    if (line.charAt(j) == c) {
                        closed = true;
                        j++;
                        break;
                    }
                    j++;
                }
                if (!closed) {
                    mode = (c == '"') ? STATE_STRING_DOUBLE : STATE_STRING_SINGLE;
                }
                i = j;
                continue;
            }

            if (mode == STATE_TEMPLATE_EXPR) {
                if (c == '{') {
                    braceDepth++;
                    i++;
                    continue;
                }
                if (c == '}') {
                    braceDepth--;
                    if (braceDepth == 0) {
                        mode = STATE_TEMPLATE_LITERAL;
                    }
                    i++;
                    continue;
                }
            }

            i++;
        }

        braceStack = setBraceDepthAt(braceStack, templateDepth, braceDepth);
        return packFullState(mode, templateDepth, braceStack, inJsDoc, jsDocTypeBraceDepth);
    }

    // ---------------------------------------------------------------
    // Token-stream viewport highlighter
    //
    // Uses the pre-lexed TokenStream from JsLexer / SyntaxTreeManager
    // and the shared ViewportHighlighter utility to colour only the
    // visible byte range, without re-tokenising and without touching
    // the AST. Designed to be called once per scroll frame from the
    // editor's draw layer.
    // ---------------------------------------------------------------

    /**
     * Compute highlight tokens for the visible byte range
     * {@code [startOffset, endOffset)} in {@code source}, using the
     * pre-lexed {@link TokenStream}.
     *
     * <p>The returned tokens are in {@code (line, startCol, endCol)}
     * form, ready to feed the existing draw pipeline.
     * {@code firstVisibleLine} is the line index of the byte at
     * {@code startOffset}; it lets the conversion skip counting
     * newlines from the top of the file.
     *
     * <p>Bytes outside the visible range are never visited.
     */
    public List<HighlightToken> highlightViewport(
            String source, TokenStream stream,
            int startOffset, int endOffset, int firstVisibleLine) {
        ViewportHighlighter.ColorResolver resolver = new ViewportHighlighter.ColorResolver() {
            @Override
            public int colorFor(byte tokenType) {
                if (tokenType == TokenStream.TK_KEYWORD) return colorKeyword;
                if (tokenType == TokenStream.TK_STRING) return colorString;
                if (tokenType == TokenStream.TK_TEMPLATE) return colorString;
                if (tokenType == TokenStream.TK_REGEX) return colorString;
                if (tokenType == TokenStream.TK_COMMENT) return colorComment;
                if (tokenType == TokenStream.TK_NUMBER) return colorNumber;
                return -1;
            }
        };
        return highlightViewport(source, stream, startOffset, endOffset, firstVisibleLine, resolver);
    }

    /**
     * Same as {@link #highlightViewport(String, TokenStream, int, int, int)}
     * but takes a caller-supplied {@link ViewportHighlighter.ColorResolver}.
     * This overload exists so J.1 wiring tests can run with a hand-rolled
     * resolver and avoid needing a real Android {@code Context} for
     * colour resolution.
     */
    public List<HighlightToken> highlightViewport(
            String source, TokenStream stream,
            int startOffset, int endOffset, int firstVisibleLine,
            ViewportHighlighter.ColorResolver resolver) {
        if (source == null || stream == null || resolver == null) return new ArrayList<>();
        int sourceLen = source.length();
        if (sourceLen == 0 || startOffset >= endOffset) return new ArrayList<>();
        if (startOffset < 0) startOffset = 0;
        if (endOffset > sourceLen) endOffset = sourceLen;

        List<ViewportHighlighter.ViewportSpan> spans = ViewportHighlighter.highlight(
                stream.types, stream.tokenStart, stream.length,
                startOffset, endOffset, resolver);

        // Convert byte offsets to (line, col). Walk the visible slice
        // once, tracking current line and column. O(visible length),
        // which is what the editor already spends drawing the slice.
        List<HighlightToken> out = new ArrayList<>(spans.size());
        int line = firstVisibleLine;
        int col = 0;
        int cursor = startOffset;
        for (ViewportHighlighter.ViewportSpan s : spans) {
            while (cursor < s.startOffset) {
                if (source.charAt(cursor) == '\n') {
                    line++;
                    col = 0;
                } else {
                    col++;
                }
                cursor++;
            }
            int endCol = col;
            int scanEnd = Math.min(s.endOffset, endOffset);
            int scanCursor = cursor;
            while (scanCursor < scanEnd) {
                if (source.charAt(scanCursor) == '\n') {
                    // Clip spans that cross a line boundary to the
                    // first line. J.1 is byte-range based; multi-line
                    // highlight emission can be added later.
                    break;
                }
                endCol++;
                scanCursor++;
            }
            if (endCol > col) {
                out.add(new HighlightToken(line, col, endCol, s.color, false));
            }
            // Advance cursor to scanEnd so the next span starts on
            // the right line.
            while (cursor < scanEnd) {
                if (source.charAt(cursor) == '\n') {
                    line++;
                    col = 0;
                } else {
                    col++;
                }
                cursor++;
            }
        }
        return out;
    }
}
