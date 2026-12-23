package com.cocode.vcode.ide.core.language.js;

/**
 * High-performance, zero-allocation lexical state scanner for JavaScript and TypeScript documents.
 * Accurately determines the active grammatical context at the cursor to isolate dot-member access,
 * lexical scope, import/require paths, DOM selectors, event names, and TypeScript type declarations.
 */
public final class JsContextScanner {

    public enum ContextType {
        DOT_MEMBER,        // Cursor immediately follows '.' or '?.' (e.g. obj.|, obj.fo|)
        SCOPE,             // Lexical scope: statement begin or expression identifier position
        IMPORT_PATH,       // Inside from '...', require('...'), or import('...')
        IMPORT_CLAUSE,     // Inside import { ... } or export { ... }
        DOM_SELECTOR,      // Inside querySelector('...'), querySelectorAll('...'), closest('...')
        GET_ELEMENT_BY_ID, // Inside getElementById('...')
        DOM_CLASS_NAME,    // Inside getElementsByClassName('...'), classList.add/remove/toggle/contains/replace('...')
        EVENT_NAME,        // Inside addEventListener('...'), removeEventListener('...'), on('...')
        STRING_OR_COMMENT, // Inside regular string literal or comment (suppress completions)
        // TypeScript-specific contexts
        TYPE_ANNOTATION,   // After ':' in type position, type alias '=', union '|', intersection '&'
        GENERIC_TYPE,      // Inside generic '<...>'
        TYPE_ASSERTION,    // After 'as ' keyword
        INTERFACE_MEMBER,  // Inside interface Foo { ... } or type Foo = { ... }
        IMPORT_TYPE        // Inside import type { ... }
    }

    public static final class JsContext {
        public final ContextType type;
        public final String word;
        public final int dotOffset;
        public final String receiverExpression;
        public final String importPath;
        public final boolean isRelativeImport;
        public final String calleeName;
        public final boolean isInsideTemplateExpr;
        public final boolean isInsideComment;
        public final boolean isInsideString;

        public JsContext(ContextType type, String word, int dotOffset,
                         String receiverExpression, String importPath,
                         boolean isRelativeImport, String calleeName,
                         boolean isInsideTemplateExpr, boolean isInsideComment,
                         boolean isInsideString) {
            this.type = type;
            this.word = word != null ? word : "";
            this.dotOffset = dotOffset;
            this.receiverExpression = receiverExpression;
            this.importPath = importPath;
            this.isRelativeImport = isRelativeImport;
            this.calleeName = calleeName;
            this.isInsideTemplateExpr = isInsideTemplateExpr;
            this.isInsideComment = isInsideComment;
            this.isInsideString = isInsideString;
        }
    }

    private JsContextScanner() {
    }

    /**
     * Scans the document up to {@code cursorPos} and determines the active grammatical context.
     *
     * @param fullText     the full document content
     * @param cursorPos    current cursor offset
     * @param isTypeScript true if scanning a TypeScript / TSX document
     * @return the resolved {@link JsContext}
     */
    public static JsContext scan(String fullText, int cursorPos, boolean isTypeScript) {
        if (fullText == null || cursorPos < 0 || cursorPos > fullText.length()) {
            return new JsContext(ContextType.SCOPE, "", -1, null, null, false, null, false, false, false);
        }

        int scanLen = Math.min(cursorPos, fullText.length());
        String word = extractWordBeforeCursor(fullText, scanLen);

        LexicalAnalysis lex = analyzeLexicalState(fullText, scanLen);

        // 1. Line and block comment check
        if (lex.inComment) {
            return new JsContext(ContextType.STRING_OR_COMMENT, word, -1, null, null, false, null, false, true, false);
        }

        // 2. String literal & template literal check
        JsContext stringCtx = checkStringContext(fullText, scanLen, word);
        if (stringCtx != null) {
            return stringCtx;
        }

        // 3. Dot-member access check (e.g. obj. or obj.foo or obj?. or obj?.foo)
        JsContext memberCtx = checkDotMemberContext(fullText, scanLen, word, lex.insideTemplateExpr);
        if (memberCtx != null) {
            return memberCtx;
        }

        // 4. Named import / export clause check
        JsContext importClauseCtx = checkImportClauseContext(fullText, scanLen, word);
        if (importClauseCtx != null) {
            return importClauseCtx;
        }

        // 5. TypeScript-specific contexts
        if (isTypeScript) {
            JsContext tsCtx = checkTypeScriptContext(fullText, scanLen, word);
            if (tsCtx != null) {
                return tsCtx;
            }
        }

        // 6. Default to lexical scope
        return new JsContext(ContextType.SCOPE, word, -1, null, null, false, null, lex.insideTemplateExpr, false, false);
    }

    private static String extractWordBeforeCursor(String text, int pos) {
        if (text == null || pos <= 0) return "";
        int start = pos;
        while (start > 0) {
            char c = text.charAt(start - 1);
            if (Character.isLetterOrDigit(c) || c == '_' || c == '$') {
                start--;
            } else {
                break;
            }
        }
        return text.substring(start, pos);
    }

    private static final int LEX_NORMAL = 0;
    private static final int LEX_SINGLE_QUOTE = 1;
    private static final int LEX_DOUBLE_QUOTE = 2;
    private static final int LEX_BACKTICK = 3;
    private static final int LEX_TEMPLATE_EXPR = 4;

    private static final int COMMENT_NONE = 0;
    private static final int COMMENT_LINE = 1;
    private static final int COMMENT_BLOCK = 2;

    private static final class LexicalAnalysis {
        final boolean inComment;
        final char openQuote;
        final int quoteStart;
        final boolean insideTemplateExpr;

        LexicalAnalysis(boolean inComment, char openQuote, int quoteStart, boolean insideTemplateExpr) {
            this.inComment = inComment;
            this.openQuote = openQuote;
            this.quoteStart = quoteStart;
            this.insideTemplateExpr = insideTemplateExpr;
        }
    }

    /**
     * Scans forward across the active window while maintaining nested comment, quote, and template
     * interpolation states so line/block comments never leak quotes and {@code `${...}`} nests properly.
     */
    private static LexicalAnalysis analyzeLexicalState(String text, int pos) {
        if (pos <= 0) {
            return new LexicalAnalysis(false, (char) 0, -1, false);
        }

        int scanStart = Math.max(0, pos - 50000);
        if (scanStart > 0) {
            int nextNl = text.indexOf('\n', scanStart);
            if (nextNl != -1 && nextNl + 1 < pos) {
                scanStart = nextNl + 1;
            }
        }

        int[] stack = new int[32];
        int[] startStack = new int[32];
        int[] braceDepth = new int[32];
        int sp = 0;
        int comment = COMMENT_NONE;

        for (int i = scanStart; i < pos; i++) {
            char c = text.charAt(i);

            if (comment == COMMENT_LINE) {
                if (c == '\n') {
                    comment = COMMENT_NONE;
                }
                continue;
            }
            if (comment == COMMENT_BLOCK) {
                if (c == '*' && i + 1 < pos && text.charAt(i + 1) == '/') {
                    comment = COMMENT_NONE;
                    i++;
                }
                continue;
            }

            int top = sp > 0 ? stack[sp - 1] : LEX_NORMAL;
            if (top == LEX_SINGLE_QUOTE || top == LEX_DOUBLE_QUOTE) {
                if (c == '\\' && i + 1 < pos) {
                    i++;
                    continue;
                }
                if (c == '\n') {
                    sp--;
                    continue;
                }
                if ((top == LEX_SINGLE_QUOTE && c == '\'') || (top == LEX_DOUBLE_QUOTE && c == '"')) {
                    sp--;
                }
                continue;
            }

            if (top == LEX_BACKTICK) {
                if (c == '\\' && i + 1 < pos) {
                    i++;
                    continue;
                }
                if (c == '`') {
                    sp--;
                    continue;
                }
                if (c == '$' && i + 1 < pos && text.charAt(i + 1) == '{') {
                    if (sp == stack.length) {
                        int[] ns = new int[stack.length * 2];
                        int[] nss = new int[startStack.length * 2];
                        int[] nb = new int[braceDepth.length * 2];
                        System.arraycopy(stack, 0, ns, 0, sp);
                        System.arraycopy(startStack, 0, nss, 0, sp);
                        System.arraycopy(braceDepth, 0, nb, 0, sp);
                        stack = ns;
                        startStack = nss;
                        braceDepth = nb;
                    }
                    stack[sp] = LEX_TEMPLATE_EXPR;
                    startStack[sp] = i + 1;
                    braceDepth[sp] = 1;
                    sp++;
                    i++;
                }
                continue;
            }

            // Check for unescaped comment triggers outside quotes
            if (c == '/' && i + 1 < pos && (i == 0 || text.charAt(i - 1) != '\\')) {
                char next = text.charAt(i + 1);
                if (next == '/') {
                    comment = COMMENT_LINE;
                    i++;
                    continue;
                }
                if (next == '*') {
                    comment = COMMENT_BLOCK;
                    i++;
                    continue;
                }
            }

            if (c == '\'' || c == '"' || c == '`') {
                if (sp == stack.length) {
                    int[] ns = new int[stack.length * 2];
                    int[] nss = new int[startStack.length * 2];
                    int[] nb = new int[braceDepth.length * 2];
                    System.arraycopy(stack, 0, ns, 0, sp);
                    System.arraycopy(startStack, 0, nss, 0, sp);
                    System.arraycopy(braceDepth, 0, nb, 0, sp);
                    stack = ns;
                    startStack = nss;
                    braceDepth = nb;
                }
                stack[sp] = (c == '\'') ? LEX_SINGLE_QUOTE : (c == '"' ? LEX_DOUBLE_QUOTE : LEX_BACKTICK);
                startStack[sp] = i;
                braceDepth[sp] = 0;
                sp++;
                continue;
            }

            if (top == LEX_TEMPLATE_EXPR) {
                if (c == '{') {
                    braceDepth[sp - 1]++;
                } else if (c == '}') {
                    braceDepth[sp - 1]--;
                    if (braceDepth[sp - 1] == 0) {
                        sp--;
                    }
                }
            }
        }

        if (comment != COMMENT_NONE) {
            return new LexicalAnalysis(true, (char) 0, -1, false);
        }

        int finalTop = sp > 0 ? stack[sp - 1] : LEX_NORMAL;
        if (finalTop == LEX_SINGLE_QUOTE) {
            return new LexicalAnalysis(false, '\'', startStack[sp - 1], false);
        }
        if (finalTop == LEX_DOUBLE_QUOTE) {
            return new LexicalAnalysis(false, '"', startStack[sp - 1], false);
        }
        if (finalTop == LEX_BACKTICK) {
            return new LexicalAnalysis(false, '`', startStack[sp - 1], false);
        }
        return new LexicalAnalysis(false, (char) 0, -1, finalTop == LEX_TEMPLATE_EXPR);
    }

    /**
     * Determines whether the given character offset lies inside a single-line or multi-line comment.
     */
    public static boolean isInsideComment(String text, int pos) {
        return analyzeLexicalState(text, pos).inComment;
    }

    /**
     * Returns true when {@code pos} is lexically inside a quoted or template string literal,
     * excluding template substitution {@code ${...}} expressions where normal JS code resumes.
     */
    public static boolean isInsidePlainStringLiteral(String text, int pos) {
        if (text == null || pos <= 0) return false;
        LexicalAnalysis state = analyzeLexicalState(text, pos);
        return !state.inComment
                && !state.insideTemplateExpr
                && (state.openQuote == '"' || state.openQuote == '\'' || state.openQuote == '`');
    }

    private static JsContext checkStringContext(String text, int pos, String word) {
        if (pos <= 0) return null;

        LexicalAnalysis state = analyzeLexicalState(text, pos);
        if (state.insideTemplateExpr) {
            return null;
        }
        if (state.openQuote == '`') {
            return new JsContext(ContextType.STRING_OR_COMMENT, word, -1, null, null, false, null, true, false, true);
        }
        if (state.openQuote != '\'' && state.openQuote != '"') {
            return null;
        }

        int quoteStart = state.quoteStart;
        int lineStart = Math.max(0, quoteStart);
        while (lineStart > 0 && text.charAt(lineStart - 1) != '\n') {
            lineStart--;
        }

        // Include a short multi-line window before the opening quote so calls split across lines still resolve.
        int contextWindowStart = Math.max(0, quoteStart - 200);
        String lineBeforeQuote = text.substring(lineStart, quoteStart).trim();
        String windowBeforeQuote = text.substring(contextWindowStart, quoteStart).trim();
        String typedInsideQuote = text.substring(quoteStart + 1, pos);

        // 1. Import / Require path context
        if (lineBeforeQuote.endsWith("from") ||
                windowBeforeQuote.endsWith("require(") ||
                windowBeforeQuote.endsWith("import(")) {
            boolean isRel = typedInsideQuote.isEmpty()
                    || typedInsideQuote.startsWith(".")
                    || typedInsideQuote.startsWith("/");
            return new JsContext(ContextType.IMPORT_PATH, word, -1, null, typedInsideQuote, isRel, null, false, false, true);
        }

        int lastParen = windowBeforeQuote.lastIndexOf('(');
        if (lastParen != -1) {
            String between = windowBeforeQuote.substring(lastParen);
            if (between.indexOf(')') == -1 && between.indexOf(';') == -1 && between.indexOf('{') == -1 && between.indexOf('}') == -1) {
                String callee = windowBeforeQuote.substring(0, lastParen).trim();
                if (callee.endsWith("require") || callee.endsWith("import")) {
                    boolean isRel = typedInsideQuote.isEmpty()
                            || typedInsideQuote.startsWith(".")
                            || typedInsideQuote.startsWith("/");
                    return new JsContext(ContextType.IMPORT_PATH, word, -1, null, typedInsideQuote, isRel, null, false, false, true);
                }
                if (callee.endsWith("addEventListener") || callee.endsWith("removeEventListener") || callee.endsWith("on")) {
                    return new JsContext(ContextType.EVENT_NAME, typedInsideQuote, -1, null, null, false, "addEventListener", false, false, true);
                }
                if (callee.endsWith("getElementById")) {
                    return new JsContext(ContextType.GET_ELEMENT_BY_ID, typedInsideQuote, -1, null, null, false, "getElementById", false, false, true);
                }
                if (callee.endsWith("getElementsByClassName") ||
                        (callee.contains("classList") && (callee.endsWith("add") || callee.endsWith("remove") ||
                                callee.endsWith("toggle") || callee.endsWith("contains") || callee.endsWith("replace")))) {
                    return new JsContext(ContextType.DOM_CLASS_NAME, typedInsideQuote, -1, null, null, false, callee, false, false, true);
                }
                if (callee.endsWith("querySelector") || callee.endsWith("querySelectorAll") || callee.endsWith("closest")) {
                    return new JsContext(ContextType.DOM_SELECTOR, typedInsideQuote, -1, null, null, false, "querySelector", false, false, true);
                }
            }
        }

        // General string literal: suppress all keyword/scope completions
        return new JsContext(ContextType.STRING_OR_COMMENT, word, -1, null, null, false, null, false, false, true);
    }

    private static JsContext checkDotMemberContext(String text, int pos, String word, boolean insideTemplateExpr) {
        int idx = pos - word.length() - 1;
        idx = JsAutoCompleteEngine.skipWhitespaceAndCommentsBack(text, idx);
        if (idx < 0) return null;

        char c = text.charAt(idx);
        if (c != '.') return null;

        // Guard against spread operator (...)
        if (idx >= 2 && text.charAt(idx - 1) == '.' && text.charAt(idx - 2) == '.') {
            return null;
        }

        // Optional chaining (?.)
        boolean isOptionalChain = idx > 0 && text.charAt(idx - 1) == '?';
        int dotOffset = idx;

        // Guard against numeric literal with decimal point (e.g. 123. or 123.45)
        int preDot = isOptionalChain ? idx - 2 : idx - 1;
        if (preDot >= 0 && Character.isDigit(text.charAt(preDot)) && !isOptionalChain) {
            // Check if there is another dot before this digit (like 5..toFixed())
            int numStart = preDot;
            while (numStart > 0 && Character.isDigit(text.charAt(numStart - 1))) {
                numStart--;
            }
            if (numStart == 0 || (!Character.isJavaIdentifierPart(text.charAt(numStart - 1)) && text.charAt(numStart - 1) != '.')) {
                return null; // Numeric literal, not member access
            }
        }

        // Extract receiver expression before the dot or '?.'
        String receiver = extractReceiverBeforeDot(text, isOptionalChain ? dotOffset - 1 : dotOffset);
        return new JsContext(ContextType.DOT_MEMBER, word, dotOffset, receiver, null, false, null, insideTemplateExpr, false, false);
    }

    private static String extractReceiverBeforeDot(String text, int dotPos) {
        int i = dotPos - 1;
        i = JsAutoCompleteEngine.skipWhitespaceAndCommentsBack(text, i);
        if (i < 0) return "";

        int end = i + 1;
        int depthParen = 0;
        int depthBracket = 0;
        int depthBrace = 0;

        while (i >= 0) {
            char c = text.charAt(i);
            if ((c == '"' || c == '\'' || c == '`') && (depthParen > 0 || depthBracket > 0 || depthBrace > 0)) {
                char quote = c;
                i--;
                while (i >= 0) {
                    if (text.charAt(i) == quote) {
                        int slashes = 0;
                        int s = i - 1;
                        while (s >= 0 && text.charAt(s) == '\\') {
                            slashes++;
                            s--;
                        }
                        if (slashes % 2 == 0) {
                            break;
                        }
                    }
                    i--;
                }
            } else if (c == ')') depthParen++;
            else if (c == '(') {
                if (depthParen > 0) depthParen--;
                else {
                    i++;
                    break;
                }
            } else if (c == ']') depthBracket++;
            else if (c == '[') {
                if (depthBracket > 0) depthBracket--;
                else {
                    i++;
                    break;
                }
            } else if (c == '}') depthBrace++;
            else if (c == '{') {
                if (depthBrace > 0) depthBrace--;
                else {
                    i++;
                    break;
                }
            } else if (depthParen == 0 && depthBracket == 0 && depthBrace == 0) {
                if (Character.isWhitespace(c) || c == '/') {
                    int prev = JsAutoCompleteEngine.skipWhitespaceAndCommentsBack(text, i);
                    int next = i + 1;
                    while (next < end && Character.isWhitespace(text.charAt(next))) {
                        next++;
                    }
                    boolean precededByDot = (prev >= 0 && (text.charAt(prev) == '.' || (text.charAt(prev) == '?' && prev > 0 && text.charAt(prev - 1) == '.')));
                    boolean followedByDot = (next < end && (text.charAt(next) == '.' || (text.charAt(next) == '?' && next + 1 < end && text.charAt(next + 1) == '.')));
                    boolean precededByAwait = prev >= 4
                            && text.charAt(prev) == 't' && text.charAt(prev - 1) == 'i'
                            && text.charAt(prev - 2) == 'a' && text.charAt(prev - 3) == 'w'
                            && text.charAt(prev - 4) == 'a'
                            && (prev == 4 || !Character.isJavaIdentifierPart(text.charAt(prev - 5)));
                    boolean precededByNew = prev >= 2
                            && text.charAt(prev) == 'w' && text.charAt(prev - 1) == 'e'
                            && text.charAt(prev - 2) == 'n'
                            && (prev == 2 || !Character.isJavaIdentifierPart(text.charAt(prev - 3)));

                    // Permitted when adjacent to a dot or leading 'await'/'new' keyword; terminates at statement boundaries
                    if (precededByDot || followedByDot) {
                        i = prev + 1;
                    } else if (precededByAwait) {
                        i = prev - 4;
                        break;
                    } else if (precededByNew) {
                        i = prev - 2;
                        continue;
                    } else {
                        i++;
                        break;
                    }
                } else if (c == '.' && i >= 2 && text.charAt(i - 1) == '.' && text.charAt(i - 2) == '.') {
                    // Spread operator `...` terminates the receiver expression cleanly.
                    i++;
                    break;
                } else if (!Character.isJavaIdentifierPart(c) && c != '.' && c != '?' && c != '$') {
                    i++;
                    break;
                }
            }
            i--;
        }

        if (i < 0) i = 0;
        return text.substring(i, end).trim();
    }

    private static JsContext checkImportClauseContext(String text, int pos, String word) {
        int limit = Math.max(0, pos - 1000);
        int braceDepth = 0;
        int openBracePos = -1;

        for (int i = pos - 1; i >= limit; i--) {
            char c = text.charAt(i);
            if (c == ';') break; // passed statement boundary
            if (c == '}') braceDepth++;
            else if (c == '{') {
                if (braceDepth > 0) {
                    braceDepth--;
                } else {
                    openBracePos = i;
                    break;
                }
            }
        }

        if (openBracePos == -1) return null;

        // Check keyword before the opening brace
        int j = openBracePos - 1;
        while (j >= limit && Character.isWhitespace(text.charAt(j))) j--;
        if (j < 0) return null;

        int wEnd = j + 1;
        int wStart = j;
        while (wStart >= limit && Character.isJavaIdentifierPart(text.charAt(wStart))) wStart--;
        String kw = text.substring(wStart + 1, wEnd);

        if ("import".equals(kw) || "export".equals(kw)) {
            // Check if preceded by 'type' for TS: import type { ... }
            int k = wStart;
            while (k >= limit && Character.isWhitespace(text.charAt(k))) k--;
            if (k >= 0) {
                int preEnd = k + 1;
                int preStart = k;
                while (preStart >= limit && Character.isJavaIdentifierPart(text.charAt(preStart))) preStart--;
                String preKw = text.substring(preStart + 1, preEnd);
                if ("import".equals(preKw) && "type".equals(kw)) {
                    return new JsContext(ContextType.IMPORT_TYPE, word, -1, null, null, false, null, false, false, false);
                }
            }
            return new JsContext(ContextType.IMPORT_CLAUSE, word, -1, null, null, false, null, false, false, false);
        }

        if ("type".equals(kw)) {
            int k = wStart;
            while (k >= limit && Character.isWhitespace(text.charAt(k))) k--;
            if (k >= 0) {
                int preEnd = k + 1;
                int preStart = k;
                while (preStart >= limit && Character.isJavaIdentifierPart(text.charAt(preStart))) preStart--;
                if ("import".equals(text.substring(preStart + 1, preEnd))) {
                    return new JsContext(ContextType.IMPORT_TYPE, word, -1, null, null, false, null, false, false, false);
                }
            }
        }

        return null;
    }

    private static JsContext checkTypeScriptContext(String text, int pos, String word) {
        if (isTypeAnnotationPosition(text, pos, word)) {
            int idx = pos - word.length() - 1;
            while (idx >= 0 && Character.isWhitespace(text.charAt(idx))) {
                idx--;
            }
            if (idx >= 0) {
                int wEnd = idx + 1;
                int wStart = idx;
                while (wStart >= 0 && Character.isJavaIdentifierPart(text.charAt(wStart))) wStart--;
                wStart++;
                if (wStart < wEnd && "as".equals(text.substring(wStart, wEnd))) {
                    return new JsContext(ContextType.TYPE_ASSERTION, word, -1, null, null, false, null, false, false, false);
                }
                char c = text.charAt(idx);
                if (c == '<' || isInsideGenericAngle(text, idx)) {
                    return new JsContext(ContextType.GENERIC_TYPE, word, -1, null, null, false, null, false, false, false);
                }
            }
            return new JsContext(ContextType.TYPE_ANNOTATION, word, -1, null, null, false, null, false, false, false);
        }

        return null;
    }

    private static boolean isInsideGenericAngle(String text, int idx) {
        int angleDepth = 0;
        int limit = Math.max(0, idx - 500);
        for (int j = idx; j >= limit; j--) {
            char ch = text.charAt(j);
            if (ch == '>') angleDepth++;
            else if (ch == '<') {
                if (angleDepth > 0) angleDepth--;
                else return true;
            } else if (ch == ';' || ch == '{' || ch == '}') {
                break;
            }
        }
        return false;
    }

    /**
     * Checks if the cursor is at a position expecting a type annotation, such as after
     * a colon, generic bracket, union/intersection operator, type alias assignment,
     * tuple bracket, or type assertion keyword.
     */
    public static boolean isTypeAnnotationPosition(String text, int cursorPos, String word) {
        if (text == null || cursorPos <= 0 || cursorPos > text.length()) return false;

        int idx = cursorPos - word.length() - 1;
        while (idx >= 0 && Character.isWhitespace(text.charAt(idx))) {
            idx--;
        }
        if (idx < 0) return false;

        char c = text.charAt(idx);

        // Union or intersection ('A | ' or 'A & ')
        if (c == '|' || c == '&') {
            if (idx > 0 && text.charAt(idx - 1) == c) return false;
            return true;
        }

        // Tuple type opening bracket (e.g. 'let tuple: [' or 'type Tuple = [')
        if (c == '[') {
            int pre = idx - 1;
            while (pre >= 0 && Character.isWhitespace(text.charAt(pre))) pre--;
            if (pre >= 0) {
                char preC = text.charAt(pre);
                if (preC == ':' || preC == '=' || preC == '<' || preC == ',' || preC == '|' || preC == '&') {
                    return true;
                }
                int wStart = pre;
                while (wStart >= 0 && Character.isJavaIdentifierPart(text.charAt(wStart))) wStart--;
                wStart++;
                if (wStart <= pre) {
                    String prevWord = text.substring(wStart, pre + 1);
                    if ("as".equals(prevWord) || "is".equals(prevWord) ||
                            "extends".equals(prevWord) || "implements".equals(prevWord)) {
                        return true;
                    }
                }
            }
        }

        // Generic type argument ('Promise<' or 'Map<string, ') or tuple element position ('[string, ')
        if (c == '<' || c == ',') {
            int angleDepth = 0;
            int bracketDepth = 0;
            for (int j = idx; j >= 0; j--) {
                char ch = text.charAt(j);
                if (ch == '>') angleDepth++;
                else if (ch == '<') {
                    if (angleDepth > 0) angleDepth--;
                    else return true;
                } else if (ch == ']') bracketDepth++;
                else if (ch == '[') {
                    if (bracketDepth > 0) bracketDepth--;
                    else {
                        int pre = j - 1;
                        while (pre >= 0 && Character.isWhitespace(text.charAt(pre))) pre--;
                        if (pre >= 0) {
                            char preC = text.charAt(pre);
                            if (preC == ':' || preC == '=' || preC == '<' || preC == ',' || preC == '|' || preC == '&') {
                                return true;
                            }
                            int wStart = pre;
                            while (wStart >= 0 && Character.isJavaIdentifierPart(text.charAt(wStart))) wStart--;
                            wStart++;
                            if (wStart <= pre) {
                                String prevWord = text.substring(wStart, pre + 1);
                                if ("as".equals(prevWord) || "is".equals(prevWord) ||
                                        "extends".equals(prevWord) || "implements".equals(prevWord)) {
                                    return true;
                                }
                            }
                        }
                    }
                } else if (ch == ';' || ch == '{' || ch == '}') {
                    break;
                }
            }
        }

        // Type assertion or heritage keywords ('as', 'is', 'extends', 'implements', 'satisfies', 'keyof', 'infer', 'asserts', 'readonly')
        int wordEnd = idx + 1;
        int wordStart = idx;
        while (wordStart >= 0 && Character.isJavaIdentifierPart(text.charAt(wordStart))) {
            wordStart--;
        }
        wordStart++;
        if (wordStart < wordEnd) {
            String prevWord = text.substring(wordStart, wordEnd);
            if ("as".equals(prevWord) || "is".equals(prevWord)
                    || "extends".equals(prevWord) || "implements".equals(prevWord)
                    || "satisfies".equals(prevWord) || "keyof".equals(prevWord)
                    || "infer".equals(prevWord) || "asserts".equals(prevWord)) {
                return true;
            }
            // 'readonly' in type position (e.g. ': readonly ', 'type T = readonly ', '<readonly ')
            if ("readonly".equals(prevWord) && isPrecededByTypeContextToken(text, wordStart)) {
                return true;
            }
            // 'typeof' is only a type-query operator when preceded by a type-context token,
            // never in runtime expressions such as 'if (typeof x === "string")' or 'const t = typeof foo'.
            if ("typeof".equals(prevWord) && isPrecededByTypeContextToken(text, wordStart)) {
                return true;
            }
        }

        // Type alias assignment ('type Foo = ')
        if (c == '=') {
            int lineStart = idx;
            while (lineStart > 0 && text.charAt(lineStart - 1) != '\n' && text.charAt(lineStart - 1) != ';') {
                lineStart--;
            }
            String stmt = text.substring(lineStart, idx).trim();
            if (stmt.matches(".*\\btype\\s+[A-Za-z0-9_$]+(\\s*<[^>]*>)?\\s*")) {
                return true;
            }
        }

        // Variable, parameter, or return type annotation
        if (c == ':') {
            int lineStart = idx;
            while (lineStart > 0 && text.charAt(lineStart - 1) != '\n' && text.charAt(lineStart - 1) != ';') {
                lineStart--;
            }
            String stmt = text.substring(lineStart, idx).trim();
            if (stmt.startsWith("case ") || stmt.startsWith("default:")) {
                return false;
            }
            return true;
        }

        return false;
    }

    private static boolean isPrecededByTypeContextToken(String text, int tokenStart) {
        int pre = tokenStart - 1;
        while (pre >= 0 && Character.isWhitespace(text.charAt(pre))) {
            pre--;
        }
        if (pre < 0) return false;
        char c = text.charAt(pre);
        if (c == ':' || c == '<' || c == '|' || c == '&') {
            return true;
        }
        if (c == '=') {
            int lineStart = pre;
            while (lineStart > 0 && text.charAt(lineStart - 1) != '\n' && text.charAt(lineStart - 1) != ';') {
                lineStart--;
            }
            String stmt = text.substring(lineStart, pre).trim();
            return stmt.matches(".*\\btype\\s+[A-Za-z0-9_$]+(\\s*<[^>]*>)?\\s*");
        }
        if (c == ',' || c == '(' || c == '[') {
            return isInsideTypeDelimiterContext(text, pre);
        }
        int wEnd = pre + 1;
        int wStart = pre;
        while (wStart >= 0 && Character.isJavaIdentifierPart(text.charAt(wStart))) {
            wStart--;
        }
        wStart++;
        if (wStart < wEnd) {
            String prevWord = text.substring(wStart, wEnd);
            return "as".equals(prevWord) || "satisfies".equals(prevWord)
                    || "extends".equals(prevWord) || "implements".equals(prevWord)
                    || "keyof".equals(prevWord);
        }
        return false;
    }

    private static boolean isInsideTypeDelimiterContext(String text, int delimPos) {
        char delim = text.charAt(delimPos);
        if (delim == '<') return true;
        int limit = Math.max(0, delimPos - 500);
        int angleDepth = 0;
        int parenDepth = 0;
        int bracketDepth = 0;
        for (int j = delimPos - 1; j >= limit; j--) {
            char ch = text.charAt(j);
            if (ch == '>') angleDepth++;
            else if (ch == '<') {
                if (angleDepth > 0) angleDepth--;
                else return true;
            } else if (ch == ')') parenDepth++;
            else if (ch == '(') {
                if (parenDepth > 0) parenDepth--;
            } else if (ch == ']') bracketDepth++;
            else if (ch == '[') {
                if (bracketDepth > 0) bracketDepth--;
                else {
                    int pre = j - 1;
                    while (pre >= limit && Character.isWhitespace(text.charAt(pre))) pre--;
                    if (pre >= limit && (text.charAt(pre) == ':' || text.charAt(pre) == '=' || text.charAt(pre) == '<'
                            || text.charAt(pre) == '|' || text.charAt(pre) == '&')) {
                        return true;
                    }
                }
            } else if (ch == ':' && parenDepth == 0 && bracketDepth == 0 && angleDepth == 0) {
                return true;
            } else if (ch == ';' || ch == '{' || ch == '}') {
                break;
            }
        }
        return false;
    }

    private static boolean isInsideTernary(String text, int colonPos) {
        int depth = 0;
        int limit = Math.max(0, colonPos - 1000);
        for (int i = colonPos - 1; i >= limit; i--) {
            char ch = text.charAt(i);
            if (ch == ';') return false;
            if (ch == ':') depth++;
            else if (ch == '?') {
                if (depth == 0) return true;
                depth--;
            }
        }
        return false;
    }

    private static boolean isObjectLiteralValuePosition(String text, int colonPos) {
        int limit = Math.max(0, colonPos - 500);
        int braceDepth = 0;
        for (int i = colonPos - 1; i >= limit; i--) {
            char ch = text.charAt(i);
            if (ch == ';') return false;
            if (ch == '}') braceDepth++;
            else if (ch == '{') {
                if (braceDepth > 0) {
                    braceDepth--;
                } else {
                    // Check if { is preceded by = or return or ( (indicating object literal)
                    int pre = i - 1;
                    while (pre >= limit && Character.isWhitespace(text.charAt(pre))) pre--;
                    if (pre >= limit) {
                        char p = text.charAt(pre);
                        return p == '=' || p == '(' || p == ',' || p == ':' || p == '[';
                    }
                    return true;
                }
            }
        }
        return false;
    }
}
