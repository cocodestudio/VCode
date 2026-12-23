package com.cocode.vcode.ide.core.language.js.completion;

import com.cocode.vcode.ide.core.language.js.JsDocumentAnalysis;
import com.cocode.vcode.ide.core.language.js.JsCstSupport;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.language.js.JsExportTable;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.JsTypeInference;
import com.cocode.vcode.ide.core.language.js.ParseResult;
import com.cocode.vcode.ide.core.language.js.ScopeTree;
import com.cocode.vcode.ide.core.lsp.ModuleResolver;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Extracts dot-receiver chains backward from cursor offsets, traverses inline object
 * shapes in {@link JsSyntaxTree}, and resolves ES/CJS/JSON cross-file module imports.
 */
public final class JsChainResolver {

    /**
     * Resolved target AST node or synthetic inline shape produced by module import resolution.
     */
    public static final class ResolvedSymbol {
        public final JsSyntaxTree tree;
        public final int nodeId;
        public final String typeAnn;
        public final boolean isNamespace;
        @Nullable
        public final String source;

        public ResolvedSymbol(JsSyntaxTree tree, int nodeId, String typeAnn, boolean isNamespace) {
            this(tree, nodeId, typeAnn, isNamespace, null);
        }

        public ResolvedSymbol(JsSyntaxTree tree, int nodeId, String typeAnn, boolean isNamespace, @Nullable String source) {
            this.tree = tree;
            this.nodeId = nodeId;
            this.typeAnn = typeAnn;
            this.isNamespace = isNamespace;
            this.source = source;
        }
    }

    private JsChainResolver() {
    }

    public static boolean isWordChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    /**
     * Scans backward from {@code i}, skipping whitespace, block comments, and single-line comments.
     */
    public static int skipWhitespaceAndCommentsBack(String text, int i) {
        if (text == null) return -1;
        while (i >= 0) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c)) {
                i--;
                continue;
            }
            if (c == '/' && i > 0 && text.charAt(i - 1) == '*') {
                i -= 2;
                while (i > 0 && !(text.charAt(i) == '*' && text.charAt(i - 1) == '/')) {
                    i--;
                }
                if (i > 0) {
                    i -= 2;
                } else {
                    return -1;
                }
                continue;
            }
            int lineStart = text.lastIndexOf('\n', i) + 1;
            int commentIdx = findLineCommentOnLine(text, lineStart, i);
            if (commentIdx != -1 && commentIdx <= i) {
                i = commentIdx - 1;
                continue;
            }
            break;
        }
        return i;
    }

    public static int findLineCommentOnLine(String text, int lineStart, int maxPos) {
        boolean inSingle = false;
        boolean inDouble = false;
        boolean inBacktick = false;
        for (int k = lineStart; k <= maxPos; k++) {
            char c = text.charAt(k);
            if (c == '\\' && (inSingle || inDouble)) {
                k++;
                continue;
            }
            if (c == '\'' && !inDouble && !inBacktick) {
                inSingle = !inSingle;
            } else if (c == '"' && !inSingle && !inBacktick) {
                inDouble = !inDouble;
            } else if (c == '`' && !inSingle && !inDouble) {
                inBacktick = !inBacktick;
            } else if (!inSingle && !inDouble && !inBacktick) {
                if (c == '/' && k + 1 <= maxPos && text.charAt(k + 1) == '/') {
                    return k;
                }
            }
        }
        return -1;
    }

    private static int skipQuotedBackward(String text, int quotePos) {
        char quote = text.charAt(quotePos);
        int i = quotePos - 1;
        while (i >= 0) {
            if (text.charAt(i) == quote) {
                int escCount = 0;
                int e = i - 1;
                while (e >= 0 && text.charAt(e) == '\\') {
                    escCount++;
                    e--;
                }
                if (escCount % 2 == 0) {
                    return i - 1;
                }
            }
            i--;
        }
        return -1;
    }

    private static boolean endsWithAwaitKeyword(String text, int idx) {
        if (idx < 4 || text == null || idx >= text.length()) return false;
        return text.charAt(idx) == 't'
                && text.charAt(idx - 1) == 'i'
                && text.charAt(idx - 2) == 'a'
                && text.charAt(idx - 3) == 'w'
                && text.charAt(idx - 4) == 'a'
                && (idx == 4 || !(Character.isLetterOrDigit(text.charAt(idx - 5))
                || text.charAt(idx - 5) == '_' || text.charAt(idx - 5) == '$'));
    }

    private static int findMatchingOpenBrace(String text, int closeBrace) {
        int depth = 0;
        int i = closeBrace;
        while (i >= 0) {
            char ch = text.charAt(i);
            if (ch == '"' || ch == '\'' || ch == '`') {
                i = skipQuotedBackward(text, i);
                continue;
            }
            if (ch == '/' && i > 0 && text.charAt(i - 1) == '*') {
                i -= 2;
                while (i > 0 && !(text.charAt(i) == '*' && text.charAt(i - 1) == '/')) {
                    i--;
                }
                i -= 2;
                continue;
            }
            int lineStart = text.lastIndexOf('\n', i) + 1;
            int lineComment = findLineCommentOnLine(text, lineStart, i);
            if (lineComment != -1 && lineComment <= i) {
                i = lineComment - 1;
                continue;
            }
            if (ch == '}') {
                depth++;
            } else if (ch == '{') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
            i--;
        }
        return -1;
    }

    private static void appendInlineObjectLiteralToChain(
            List<String> chain,
            String text,
            int openBrace,
            int closeBrace,
            @Nullable JsSyntaxTree cachedTree) {
        if (openBrace < 0 || closeBrace <= openBrace || isLikelyBlockStatement(text, openBrace, closeBrace)) {
            return;
        }
        int existingObjNode = findObjectLiteralNodeAtSpan(cachedTree, openBrace, closeBrace + 1);
        if (existingObjNode > 0) {
            chain.add(0, "@INLINE_SHAPE_NODE:" + existingObjNode);
            return;
        }
        String objSrc = text.substring(openBrace, closeBrace + 1);
        if (objSrc.length() <= 8192) {
            chain.add(0, "@OBJECT_LITERAL_SRC:" + objSrc);
            return;
        }
        String inner = text.substring(openBrace + 1, closeBrace).trim();
        List<String> keys = JsSemanticModelBuilder.extractObjectLiteralKeys(inner);
        chain.add(0, "@OBJECT_LITERAL:" + String.join(",", keys));
    }

    private static int findObjectLiteralNodeAtSpan(@Nullable JsSyntaxTree tree, int start, int endPlusOne) {
        if (tree == null) return 0;
        for (int n = 1; n < tree.nodeCount; n++) {
            if (tree.nodeType[n] == JsSyntaxTree.N_OBJECT_LITERAL
                    && tree.nodeStart[n] == start && tree.nodeEnd[n] == endPlusOne) {
                return n;
            }
        }
        return 0;
    }

    private static boolean isLikelyBlockStatement(String text, int openBrace, int closeBrace) {
        int prev = skipWhitespaceAndCommentsBack(text, openBrace - 1);
        if (prev >= 0) {
            char pc = text.charAt(prev);
            if (pc == '>' && prev > 0 && text.charAt(prev - 1) == '=') {
                return true; // Unparenthesized arrow function block: () => { ... }
            }
            if (pc == ')') {
                int pDepth = 0;
                int scan = prev;
                int openParen = -1;
                while (scan >= 0) {
                    char ch = text.charAt(scan);
                    if (ch == '"' || ch == '\'' || ch == '`') {
                        scan = skipQuotedBackward(text, scan);
                        continue;
                    }
                    if (ch == ')') pDepth++;
                    else if (ch == '(') {
                        pDepth--;
                        if (pDepth == 0) {
                            openParen = scan;
                            break;
                        }
                    }
                    scan--;
                }
                if (openParen >= 0) {
                    int beforeParen = skipWhitespaceAndCommentsBack(text, openParen - 1);
                    if (beforeParen >= 0 && isWordChar(text.charAt(beforeParen))) {
                        int wStart = beforeParen;
                        while (wStart >= 0 && isWordChar(text.charAt(wStart))) wStart--;
                        String kw = text.substring(wStart + 1, beforeParen + 1);
                        if (!"return".equals(kw) && !"await".equals(kw) && !"throw".equals(kw) && !"yield".equals(kw)) {
                            return true; // Control flow header (if/for/while/switch/catch) or function declaration
                        }
                    }
                }
            } else if (isWordChar(pc)) {
                int wStart = prev;
                while (wStart >= 0 && isWordChar(text.charAt(wStart))) wStart--;
                String kw = text.substring(wStart + 1, prev + 1);
                if ("else".equals(kw) || "try".equals(kw) || "finally".equals(kw) || "do".equals(kw)) {
                    return true;
                }
                if (!"return".equals(kw) && !"throw".equals(kw) && !"yield".equals(kw)
                        && !"await".equals(kw) && !"default".equals(kw) && !"export".equals(kw)
                        && !"in".equals(kw) && !"of".equals(kw) && !"case".equals(kw)) {
                    return true; // class Foo { ... }, namespace Bar { ... }, etc.
                }
            }
        }
        return hasTopLevelSemicolon(text, openBrace + 1, closeBrace);
    }

    private static boolean hasTopLevelSemicolon(String text, int start, int end) {
        int braceDepth = 0;
        int bracketDepth = 0;
        int parenDepth = 0;
        boolean inQuote = false;
        char quote = 0;
        for (int p = start; p < end; p++) {
            char c = text.charAt(p);
            if (inQuote) {
                if (c == '\\' && p + 1 < end) {
                    p++;
                    continue;
                }
                if (c == quote) inQuote = false;
                continue;
            }
            if (c == '"' || c == '\'' || c == '`') {
                inQuote = true;
                quote = c;
            } else if (c == '/' && p + 1 < end && text.charAt(p + 1) == '/') {
                int nl = text.indexOf('\n', p + 2);
                if (nl < 0 || nl >= end) break;
                p = nl;
            } else if (c == '/' && p + 1 < end && text.charAt(p + 1) == '*') {
                int close = text.indexOf("*/", p + 2);
                if (close < 0 || close >= end) break;
                p = close + 1;
            } else if (c == '{') braceDepth++;
            else if (c == '}' && braceDepth > 0) braceDepth--;
            else if (c == '[') bracketDepth++;
            else if (c == ']' && bracketDepth > 0) bracketDepth--;
            else if (c == '(') parenDepth++;
            else if (c == ')' && parenDepth > 0) parenDepth--;
            else if (c == ';' && braceDepth == 0 && bracketDepth == 0 && parenDepth == 0) {
                return true;
            }
        }
        return false;
    }

    private static boolean isPrefixKeywordBeforeParen(String word) {
        return "await".equals(word) || "return".equals(word) || "typeof".equals(word)
                || "void".equals(word) || "delete".equals(word) || "yield".equals(word)
                || "throw".equals(word) || "new".equals(word) || "if".equals(word)
                || "while".equals(word) || "for".equals(word) || "switch".equals(word)
                || "catch".equals(word);
    }

    public static List<String> extractChainBeforeDot(String text, int dotPos, @Nullable JsDocumentAnalysis analysis) {
        JsSyntaxTree cachedTree = analysis != null ? analysis.getSyntaxTree() : null;
        ScopeTree cachedScopeTree = analysis != null ? analysis.getScopeTree() : null;
        Map<String, String> varTypeMap = analysis != null ? analysis.getVarTypeMap() : java.util.Collections.emptyMap();

        List<String> chain = new ArrayList<>();
        int i = dotPos - 1;
        while (i >= 0) {
            i = skipWhitespaceAndCommentsBack(text, i);
            if (i >= 0 && (text.charAt(i) == '?' || text.charAt(i) == '!')) {
                i = skipWhitespaceAndCommentsBack(text, i - 1);
            }
            if (i < 0) break;

            char c = text.charAt(i);
            if (c == '"' || c == '\'' || c == '`') {
                skipQuotedBackward(text, i);
                chain.add(0, "@STRING_LITERAL");
                break;
            }

            if (c == '/' || isRegexWithFlagsAt(text, i)) {
                int slashEnd = i;
                if (c != '/') {
                    while (slashEnd >= 0 && isWordChar(text.charAt(slashEnd))) {
                        slashEnd--;
                    }
                }
                if (slashEnd > 0 && text.charAt(slashEnd) == '/' && findRegexOpenSlash(text, slashEnd) >= 0) {
                    chain.add(0, "@REGEXP");
                    break;
                }
            }

            if (c == '}') {
                int endBrace = i;
                int openBrace = findMatchingOpenBrace(text, endBrace);
                if (openBrace >= 0) {
                    appendInlineObjectLiteralToChain(chain, text, openBrace, endBrace, cachedTree);
                }
                break;
            }

            if (c == ']') {
                int depth = 0;
                int endBracket = i;
                while (i >= 0) {
                    char ch = text.charAt(i);
                    if (ch == '"' || ch == '\'' || ch == '`') {
                        i = skipQuotedBackward(text, i);
                        continue;
                    }
                    if (ch == ']') depth++;
                    else if (ch == '[') {
                        depth--;
                        if (depth == 0) {
                            int openPos = i;
                            i--;
                            i = skipWhitespaceAndCommentsBack(text, i);
                            if (i >= 0 && (isWordChar(text.charAt(i)) || text.charAt(i) == ')' || text.charAt(i) == ']')) {
                                String inner = text.substring(openPos + 1, endBracket).trim();
                                chain.add(0, "[" + inner + "]");
                            } else {
                                chain.add(0, "@ARRAY_LITERAL");
                                break;
                            }
                            break;
                        }
                    }
                    i--;
                }
                if (!chain.isEmpty() && "@ARRAY_LITERAL".equals(chain.get(0))) break;
                if (i < 0) break;
                continue;
            }

            if (c >= '0' && c <= '9') {
                int end = i + 1;
                while (i >= 0 && ((text.charAt(i) >= '0' && text.charAt(i) <= '9') || text.charAt(i) == '.')) {
                    i--;
                }
                if (i >= 0 && isWordChar(text.charAt(i)) && !(text.charAt(i) >= '0' && text.charAt(i) <= '9')) {
                    i = end - 1;
                } else {
                    chain.add(0, "@NUMBER_LITERAL");
                    break;
                }
            }

            boolean isMethodCall = false;
            String genericSuffix = "";
            int parenStart = -1;
            int parenEnd = -1;
            if (text.charAt(i) == ')') {
                parenEnd = i;
                int depth = 0;
                while (i >= 0) {
                    char ch = text.charAt(i);
                    if (ch == '"' || ch == '\'' || ch == '`') {
                        i = skipQuotedBackward(text, i);
                        continue;
                    }
                    if (ch == ')') depth++;
                    else if (ch == '(') {
                        depth--;
                        if (depth == 0) {
                            i--;
                            break;
                        }
                    }
                    i--;
                }
                parenStart = i + 1;
                int beforeParen = skipWhitespaceAndCommentsBack(text, i);
                if (beforeParen >= 0 && text.charAt(beforeParen) == '>') {
                    int aDepth = 0;
                    int aPos = beforeParen;
                    while (aPos >= 0) {
                        char ac = text.charAt(aPos);
                        if (ac == '>') aDepth++;
                        else if (ac == '<') {
                            aDepth--;
                            if (aDepth == 0) break;
                        } else if (ac == ';' || ac == '{' || ac == '}' || ac == '(' || ac == ')') {
                            aPos = -1;
                            break;
                        }
                        aPos--;
                    }
                    if (aPos > 0) {
                        int beforeAngle = skipWhitespaceAndCommentsBack(text, aPos - 1);
                        if (beforeAngle >= 0 && isWordChar(text.charAt(beforeAngle))) {
                            genericSuffix = text.substring(aPos, beforeParen + 1).trim();
                            beforeParen = beforeAngle;
                        }
                    }
                }

                boolean parenIsGrouping = true;
                if (beforeParen >= 0 && isWordChar(text.charAt(beforeParen))) {
                    int wEnd = beforeParen + 1;
                    int wStart = beforeParen;
                    while (wStart >= 0 && isWordChar(text.charAt(wStart))) wStart--;
                    String wordBeforeParen = text.substring(wStart + 1, wEnd);
                    if (!isPrefixKeywordBeforeParen(wordBeforeParen)) {
                        isMethodCall = true;
                        parenIsGrouping = false;
                        i = beforeParen;
                    }
                }

                if (parenIsGrouping) {
                    i = parenStart - 1;
                    String inner = text.substring(parenStart + 1, parenEnd).trim();
                    boolean hasInnerAwait = false;
                    if (inner.startsWith("await ")) {
                        hasInnerAwait = true;
                        inner = inner.substring(6).trim();
                    }
                    if (hasInnerAwait) {
                        List<String> innerChain = extractChainBeforeDot(inner + ".", inner.length(), analysis);
                        if (!innerChain.isEmpty()) {
                            innerChain.add("!AWAIT");
                            chain.addAll(0, innerChain);
                        } else {
                            chain.add(0, "@EXPR");
                        }
                    } else {
                        List<String> innerChain = extractChainBeforeDot(inner + ".", inner.length(), analysis);
                        if (!innerChain.isEmpty() && (isSimpleChain(inner) || inner.startsWith("new ") || innerChain.size() > 1)) {
                            chain.addAll(0, innerChain);
                        } else {
                            String evaluatedType = JsTypeInference.inferFromText(inner, cachedTree, cachedScopeTree, varTypeMap);
                            if (evaluatedType != null) {
                                if ("@NUMBER".equals(evaluatedType)) {
                                    chain.add(0, "@NUMBER_LITERAL");
                                } else if ("@OBJECT".equals(evaluatedType) && inner.startsWith("{") && inner.endsWith("}")) {
                                    int innerOpen = text.indexOf('{', parenStart + 1);
                                    int innerClose = text.lastIndexOf('}', parenEnd - 1);
                                    if (innerOpen >= 0 && innerClose > innerOpen) {
                                        appendInlineObjectLiteralToChain(chain, text, innerOpen, innerClose, cachedTree);
                                    } else {
                                        chain.add(0, "@OBJECT_LITERAL_SRC:" + inner);
                                    }
                                } else {
                                    chain.add(0, evaluatedType);
                                }
                            } else if (!innerChain.isEmpty()) {
                                chain.addAll(0, innerChain);
                            } else {
                                chain.add(0, "@EXPR");
                            }
                        }
                    }
                    break;
                }
            }

            if (!isWordChar(text.charAt(i))) break;
            int end = i + 1;
            while (i >= 0 && isWordChar(text.charAt(i))) i--;

            String identifier = text.substring(i + 1, end);
            int prevIdx = skipWhitespaceAndCommentsBack(text, i);
            boolean isNew = false;
            if (prevIdx >= 2 && text.charAt(prevIdx) == 'w' && text.charAt(prevIdx - 1) == 'e' && text.charAt(prevIdx - 2) == 'n'
                    && (prevIdx == 2 || !isWordChar(text.charAt(prevIdx - 3)))) {
                isNew = true;
                i = prevIdx - 3;
            }

            if (isNew) {
                String mappedCtor = mapConstructorTypeToken(identifier);
                if (!genericSuffix.isEmpty() && !mappedCtor.startsWith("@")) {
                    mappedCtor = mappedCtor + genericSuffix;
                }
                chain.add(0, mappedCtor);
                break;
            } else if (isMethodCall && "then".equals(identifier)) {
                String args = text.substring(parenStart + 1, parenEnd).trim();
                chain.add(0, "!THEN:" + args);
            } else if (!isMethodCall && ("true".equals(identifier) || "false".equals(identifier))) {
                int beforeLit = skipWhitespaceAndCommentsBack(text, i);
                if (beforeLit >= 0 && text.charAt(beforeLit) == '.') {
                    chain.add(0, identifier);
                } else {
                    chain.add(0, "@BOOLEAN_LITERAL");
                    break;
                }
            } else {
                chain.add(0, isMethodCall ? identifier + "()" : identifier);
            }

            i = skipWhitespaceAndCommentsBack(text, i);
            if (i >= 0 && text.charAt(i) == '.') {
                if (i >= 2 && text.charAt(i - 1) == '.' && text.charAt(i - 2) == '.') {
                    // Stop before `...` spread operator so `...config.` resolves `config`.
                    break;
                }
                i--;
                i = skipWhitespaceAndCommentsBack(text, i);
                if (i >= 0 && text.charAt(i) == '?') {
                    i = skipWhitespaceAndCommentsBack(text, i - 1);
                }
            } else {
                break;
            }
        }

        if (!chain.isEmpty() && i >= 0) {
            int kwIdx = skipWhitespaceAndCommentsBack(text, i);
            if (endsWithAwaitKeyword(text, kwIdx)) {
                chain.add("!AWAIT");
            }
        }
        return chain;
    }

    private static String mapConstructorTypeToken(String identifier) {
        switch (identifier) {
            case "Map": return "@MAP";
            case "Set": return "@SET";
            case "Date": return "@DATE";
            case "RegExp": return "@REGEXP";
            case "Promise": return "@PROMISE";
            case "URL": return "@URL";
            case "URLSearchParams": return "@URLSEARCHPARAMS";
            case "FormData": return "@FORMDATA";
            case "AbortController": return "@ABORT_CONTROLLER";
            case "AbortSignal": return "@ABORT_SIGNAL";
            case "Headers": return "@HEADERS";
            case "Request": return "@REQUEST";
            case "Response": return "@RESPONSE";
            case "Blob": return "@BLOB";
            case "Iterator": return "@ITERATOR";
            case "Array": return "@ARRAY";
            case "String": return "@STRING";
            case "Number": return "@NUMBER";
            case "Boolean": return "@BOOLEAN";
            default: return identifier;
        }
    }

    private static boolean isSimpleChain(String str) {
        if (str == null || str.isEmpty()) return false;
        for (int i = 0; i < str.length(); i++) {
            char c = str.charAt(i);
            if (!isWordChar(c) && c != '.') return false;
        }
        return true;
    }

    private static boolean isRegexWithFlagsAt(String text, int endIdx) {
        if (endIdx < 2 || !isWordChar(text.charAt(endIdx))) return false;
        int p = endIdx;
        while (p >= 0 && isWordChar(text.charAt(p))) {
            char fc = text.charAt(p);
            if (fc != 'g' && fc != 'i' && fc != 'm' && fc != 's'
                    && fc != 'u' && fc != 'y' && fc != 'd' && fc != 'v') {
                return false;
            }
            p--;
        }
        return p >= 1 && text.charAt(p) == '/';
    }

    private static int findRegexOpenSlash(String text, int closeSlashIdx) {
        int p = closeSlashIdx - 1;
        while (p >= 0) {
            char ch = text.charAt(p);
            if (ch == '\n' || ch == '\r') return -1;
            if (ch == '/') {
                int bs = 0;
                for (int k = p - 1; k >= 0 && text.charAt(k) == '\\'; k--) bs++;
                if ((bs & 1) == 0) return p;
            }
            p--;
        }
        return -1;
    }

    public static String[] findReturnShapeDFS(JsSyntaxTree tree, int nodeId) {
        return findReturnShapeDFS(tree, nodeId, 0);
    }

    private static String[] findReturnShapeDFS(JsSyntaxTree tree, int nodeId, int depth) {
        if (tree == null || nodeId <= 0 || nodeId >= tree.nodeCount || depth > 50) return null;
        int child = tree.nodeChild[nodeId];
        int childLoop = 0;
        while (child > 0 && child < tree.nodeCount && ++childLoop <= tree.nodeCount) {
            if (tree.nodeType[child] == JsSyntaxTree.N_OBJECT_LITERAL) {
                String[] shape = tree.shapeTable.get(child);
                if (shape != null) return shape;
            }
            if (tree.nodeType[child] != JsSyntaxTree.N_FUNC_DECL
                    && tree.nodeType[child] != JsSyntaxTree.N_ARROW_FUNC
                    && tree.nodeType[child] != JsSyntaxTree.N_METHOD) {
                String[] found = findReturnShapeDFS(tree, child, depth + 1);
                if (found != null) return found;
            }
            child = tree.nodeSibling[child];
        }
        return null;
    }

    public static int findReturnObjectLiteralNode(JsSyntaxTree tree, int nodeId) {
        return findReturnObjectLiteralNode(tree, nodeId, 0);
    }

    private static int findReturnObjectLiteralNode(JsSyntaxTree tree, int nodeId, int depth) {
        if (tree == null || nodeId <= 0 || nodeId >= tree.nodeCount || depth > 50) return 0;
        int child = tree.nodeChild[nodeId];
        int childLoop = 0;
        while (child > 0 && child < tree.nodeCount && ++childLoop <= tree.nodeCount) {
            if (tree.nodeType[child] == JsSyntaxTree.N_OBJECT_LITERAL) {
                return child;
            }
            if (tree.nodeType[child] != JsSyntaxTree.N_FUNC_DECL
                    && tree.nodeType[child] != JsSyntaxTree.N_ARROW_FUNC
                    && tree.nodeType[child] != JsSyntaxTree.N_METHOD) {
                int found = findReturnObjectLiteralNode(tree, child, depth + 1);
                if (found > 0) return found;
            }
            child = tree.nodeSibling[child];
        }
        return 0;
    }

    public static int findPropertyNodeId(JsSyntaxTree tree, int parentNodeId, String propName) {
        if (tree == null || parentNodeId <= 0 || parentNodeId >= tree.nodeCount || propName == null) return 0;
        int target = parentNodeId;
        if (tree.nodeType[target] != JsSyntaxTree.N_OBJECT_LITERAL) {
            int child = tree.nodeChild[target];
            int childLoop = 0;
            while (child > 0 && child < tree.nodeCount && ++childLoop <= tree.nodeCount) {
                if (tree.nodeType[child] == JsSyntaxTree.N_OBJECT_LITERAL) {
                    target = child;
                    break;
                }
                child = tree.nodeSibling[child];
            }
        }
        if (target <= 0 || target >= tree.nodeCount) return 0;
        int propChild = tree.nodeChild[target];
        int propLoop = 0;
        while (propChild > 0 && propChild < tree.nodeCount && ++propLoop <= tree.nodeCount) {
            int cType = tree.nodeType[propChild];
            if ((cType == JsSyntaxTree.N_PROPERTY || cType == JsSyntaxTree.N_METHOD
                    || cType == JsSyntaxTree.N_GETTER || cType == JsSyntaxTree.N_SETTER
                    || cType == JsSyntaxTree.N_IDENTIFIER || cType == JsSyntaxTree.N_STATEMENT)
                    && propName.equals(tree.nodeName[propChild])) {
                return propChild;
            }
            propChild = tree.nodeSibling[propChild];
        }
        return 0;
    }

    public static int findChildObjectLiteral(JsSyntaxTree tree, int nodeId) {
        if (tree == null || nodeId <= 0 || nodeId >= tree.nodeCount) return 0;
        if (tree.nodeType[nodeId] == JsSyntaxTree.N_OBJECT_LITERAL) return nodeId;
        int child = tree.nodeChild[nodeId];
        int childLoop = 0;
        while (child > 0 && child < tree.nodeCount && ++childLoop <= tree.nodeCount) {
            int ct = tree.nodeType[child];
            if (ct == JsSyntaxTree.N_OBJECT_LITERAL) {
                return child;
            }
            if (ct != JsSyntaxTree.N_FUNC_DECL && ct != JsSyntaxTree.N_ARROW_FUNC
                    && ct != JsSyntaxTree.N_METHOD && ct != JsSyntaxTree.N_GETTER
                    && ct != JsSyntaxTree.N_SETTER && ct != JsSyntaxTree.N_CLASS_DECL) {
                int grandChild = tree.nodeChild[child];
                int gcLoop = 0;
                while (grandChild > 0 && grandChild < tree.nodeCount && ++gcLoop <= tree.nodeCount) {
                    if (tree.nodeType[grandChild] == JsSyntaxTree.N_OBJECT_LITERAL) {
                        return grandChild;
                    }
                    grandChild = tree.nodeSibling[grandChild];
                }
            }
            child = tree.nodeSibling[child];
        }
        return 0;
    }

    /**
     * Extracts the value expression substring from an object literal property node
     * (e.g. {@code lang: 'py'} -> {@code 'py'}, shorthand {@code lang} -> {@code lang}).
     */
    @Nullable
    public static String extractPropertyValueExpression(JsSyntaxTree tree, int propNodeId, @Nullable String text) {
        if (tree == null || text == null || propNodeId <= 0 || propNodeId >= tree.nodeCount) return null;
        int start = Math.max(0, Math.min(tree.nodeStart[propNodeId], text.length()));
        int end = Math.max(start, Math.min(tree.nodeEnd[propNodeId], text.length()));
        if (start >= end) return null;

        int colon = -1;
        boolean inQuote = false;
        char qChar = 0;
        int depth = 0;
        for (int p = start; p < end; p++) {
            char c = text.charAt(p);
            if (inQuote) {
                if (c == '\\') {
                    p++;
                    continue;
                }
                if (c == qChar) inQuote = false;
                continue;
            }
            if (c == '\'' || c == '"' || c == '`') {
                inQuote = true;
                qChar = c;
            } else if (c == '(' || c == '[' || c == '{') {
                depth++;
            } else if (c == ')' || c == ']' || c == '}') {
                if (depth > 0) depth--;
            } else if (c == ':' && depth == 0) {
                colon = p;
                break;
            }
        }
        String raw = colon >= 0 ? text.substring(colon + 1, end).trim() : text.substring(start, end).trim();
        while (raw.endsWith(",") || raw.endsWith(";")) {
            raw = raw.substring(0, raw.length() - 1).trim();
        }
        return raw.isEmpty() ? null : raw;
    }

    public static int findExportInTree(JsSyntaxTree tree, String exportName) {
        return JsExportTable.findExportNode(tree, exportName);
    }

    @Nullable
    public static ResolvedSymbol resolveImport(String typeAnn, @Nullable File currentFile) {
        return resolveImport(typeAnn, currentFile, 0, new java.util.HashSet<>());
    }

    @Nullable
    private static ResolvedSymbol resolveImport(
            String typeAnn,
            @Nullable File currentFile,
            int depth,
            java.util.Set<String> visited) {
        if (typeAnn == null || currentFile == null || depth > 5) return null;

        String modulePath = null;
        String exportName = null;
        boolean isNamespace = false;
        boolean isRequire = false;

        if (typeAnn.startsWith("@IMPORT:")) {
            int colon = typeAnn.indexOf(':', 8);
            if (colon != -1) {
                modulePath = typeAnn.substring(8, colon);
                exportName = typeAnn.substring(colon + 1);
                if ("*".equals(exportName)) isNamespace = true;
            }
        } else if (typeAnn.startsWith("@REQUIRE_PROP:")) {
            int colon = typeAnn.indexOf(':', 14);
            if (colon != -1) {
                modulePath = typeAnn.substring(14, colon);
                exportName = typeAnn.substring(colon + 1);
            }
        } else if (typeAnn.startsWith("@REQUIRE:")) {
            modulePath = typeAnn.substring(9);
            isRequire = true;
        }

        if (modulePath == null || modulePath.isEmpty()) return null;

        LspLocation loc = ModuleResolver.resolveModulePath(currentFile.getAbsolutePath(), modulePath);
        if (loc == null || loc.uri == null) return null;

        File targetFile = new File(loc.uri);
        boolean isCached = JsCstSupport.getParseResult(WorkspaceIndex.getInstance(), loc.uri) != null;
        if (!targetFile.exists() && !isCached) return null;

        if (targetFile.getName().toLowerCase(Locale.ROOT).endsWith(".json")) {
            return resolveJsonFile(targetFile, exportName);
        }

        ParseResult targetResult = JsCstSupport.getOrParseJsFile(WorkspaceIndex.getInstance(), targetFile);
        if (targetResult == null || targetResult.tree == null) return null;

        JsSyntaxTree targetTree = targetResult.tree;
        if (isNamespace) {
            return new ResolvedSymbol(targetTree, 0, "@NAMESPACE", true, targetResult.source);
        }
        if (isRequire) {
            int exportNode = findExportInTree(targetTree, "default");
            if (exportNode > 0) {
                return new ResolvedSymbol(targetTree, exportNode, targetTree.nodeTypeAnn[exportNode], false, targetResult.source);
            }
            return new ResolvedSymbol(targetTree, 0, "@NAMESPACE", true, targetResult.source);
        }

        String visitKey = targetFile.getAbsolutePath() + ":" + (exportName != null ? exportName : "*");
        if (!visited.add(visitKey)) return null;

        int exportNode = findExportInTree(targetTree, exportName);
        if (exportNode > 0) {
            String expAnn = targetTree.nodeTypeAnn[exportNode];
            if (expAnn != null && (expAnn.startsWith("@IMPORT:") || expAnn.startsWith("@REQUIRE:") || expAnn.startsWith("@REQUIRE_PROP:"))) {
                ResolvedSymbol chained = resolveImport(expAnn, targetFile, depth + 1, visited);
                if (chained != null) return chained;
            }
            return new ResolvedSymbol(targetTree, exportNode, expAnn, false, targetResult.source);
        }

        if (targetResult.source != null && exportName != null) {
            ResolvedSymbol barrel = resolveBarrelReExport(targetResult.source, exportName, targetFile, depth, visited);
            if (barrel != null) return barrel;
        }
        return null;
    }

    @Nullable
    private static ResolvedSymbol resolveBarrelReExport(
            String source,
            String exportName,
            File currentFile,
            int depth,
            java.util.Set<String> visited) {
        java.util.regex.Matcher namedM = java.util.regex.Pattern.compile(
                "export\\s*\\{([^}]+)\\}\\s*from\\s*['\"]([^'\"]+)['\"]").matcher(source);
        while (namedM.find()) {
            String specifiers = namedM.group(1);
            String fromPath = namedM.group(2);
            for (String spec : specifiers.split(",")) {
                String trimmed = spec.trim();
                if (trimmed.isEmpty()) continue;
                String origName = trimmed;
                String aliasName = trimmed;
                int asIdx = trimmed.indexOf(" as ");
                if (asIdx > 0) {
                    origName = trimmed.substring(0, asIdx).trim();
                    aliasName = trimmed.substring(asIdx + 4).trim();
                }
                if (exportName.equals(aliasName)) {
                    ResolvedSymbol res = resolveImport("@IMPORT:" + fromPath + ":" + origName, currentFile, depth + 1, visited);
                    if (res != null) return res;
                }
            }
        }
        java.util.regex.Matcher starM = java.util.regex.Pattern.compile(
                "export\\s*\\*\\s*from\\s*['\"]([^'\"]+)['\"]").matcher(source);
        while (starM.find()) {
            String fromPath = starM.group(1);
            ResolvedSymbol res = resolveImport("@IMPORT:" + fromPath + ":" + exportName, currentFile, depth + 1, visited);
            if (res != null) return res;
        }
        return null;
    }

    @Nullable
    private static ResolvedSymbol resolveJsonFile(File jsonFile, String exportName) {
        return JsonShapeTreeBuilder.resolveJsonFile(jsonFile, exportName);
    }
}
