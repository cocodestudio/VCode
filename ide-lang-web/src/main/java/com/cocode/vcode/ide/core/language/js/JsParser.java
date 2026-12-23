package com.cocode.vcode.ide.core.language.js;


import com.cocode.vcode.ide.core.diagnostic.util.TokenStream;

import java.util.Collections;


/**
 * High-performance, iterative top-down parser that consumes a {@link TokenStream} and builds a {@link JsSyntaxTree}.
 * Traverses module scopes, class declarations, functions, and nested statement blocks, constructing flat AST node
 * arrays with parent/child offset mapping without deep recursive call stacks to ensure sub-millisecond AST construction.
 */
/**
 * Internal pure-Java fallback parser for JavaScript token streams.
 *
 * <p>Primary JavaScript/TypeScript concrete syntax trees, folding ranges, outline symbols,
 * and semantic token generation are powered natively via Tree-Sitter ({@link com.cocode.vcode.ide.core.language.treesitter.TreeSitterSyntaxParser}).
 * This class is retained as an internal pure-Java fallback for offline/headless test execution
 * where the native runtime is unavailable.
 *
 * @deprecated Use Tree-Sitter CST services via {@link com.cocode.vcode.ide.core.service.LanguageServiceFacade}
 *             instead of invoking manual parsing directly.
 */
@Deprecated
public class JsParser {


    private static final int STOP_STMT = 0;
    private static final int STOP_PARAM = 1;
    private static final int STOP_VAR_DECL = 2;
    private static final int STOP_OBJ_PROP = 3;
    private static final int STOP_PAREN = 4;
    private static final long MAX_PARSE_TIME_NANOS = 1_500_000_000L;
    private static final int BUDGET_CHECK_MASK = 0xFF;

    public static JsSyntaxTree parseFull(String source, TokenStream stream) {

        return parseTopLevel(source, stream, null); // backward compatibility alias

    }

    public static JsSyntaxTree parseFull(String source, TokenStream stream, JsSyntaxTree buffer) {

        return parseTopLevel(source, stream, buffer);

    }

    /**
     * @deprecated Use {@link #parseFull(String, TokenStream)} instead. Incremental block replacement
     * in flat parallel-array ASTs produces orphaned ghost nodes and scope resolution corruption.
     */
    @Deprecated
    public static JsSyntaxTree parseIncremental(String newSource, TokenStream newTokens, String oldSource, JsSyntaxTree oldTree, TokenStream oldTokens, int editStart, int editEndOld, int editEndNew) {
        return parseFull(newSource, newTokens);
    }

    public static JsSyntaxTree parseTopLevel(String source, TokenStream stream) {
        return parseTopLevel(source, stream, null);
    }

    public static JsSyntaxTree parseStatementList(String source, TokenStream stream) {
        JsSyntaxTree tree = new JsSyntaxTree(stream.length / 2 + 10);
        int len = stream.length;
        int i = 0;

        while (i < len && (stream.types[i] == TokenStream.TK_NONE || stream.types[i] == TokenStream.TK_WHITESPACE || stream.types[i] == TokenStream.TK_COMMENT)) {
            i = skipToken(stream, i);
        }

        long deadlineNanos = System.nanoTime() + MAX_PARSE_TIME_NANOS;
        int steps = 0;
        while (i < len) {
            if ((++steps & BUDGET_CHECK_MASK) == 0
                    && (Thread.currentThread().isInterrupted() || System.nanoTime() > deadlineNanos)) {
                break;
            }
            if (stream.types[i] == TokenStream.TK_NONE) break; // End of tokenized region
            i = skipWhitespaceAndComments(stream, i);
            if (i >= len || stream.types[i] == TokenStream.TK_NONE) break;
            int nextI = parseNext(source, stream, tree, i, 0);
            i = (nextI <= i) ? skipToken(stream, i) : nextI;
        }

        // We do not resolve class inheritance for inline statements typically,
        // but it's safe to call if a class is somehow defined inline.
        resolveClassInheritance(tree);
        tree.buildNodesByOffset();
        return tree;
    }

    public static JsSyntaxTree parseTopLevel(String source, TokenStream stream, JsSyntaxTree buffer) {

        JsSyntaxTree tree;

        if (buffer == null) {

            tree = new JsSyntaxTree(4096);

        } else {

            tree = buffer;

            tree.reset(4096);

        }

        int len = stream.length;

        int i = 0;


        while (i < len && (stream.types[i] == TokenStream.TK_NONE || stream.types[i] == TokenStream.TK_WHITESPACE || stream.types[i] == TokenStream.TK_COMMENT)) {
            i = skipToken(stream, i);
        }

        long deadlineNanos = System.nanoTime() + MAX_PARSE_TIME_NANOS;
        int steps = 0;
        while (i < len) {
            if ((++steps & BUDGET_CHECK_MASK) == 0
                    && (Thread.currentThread().isInterrupted() || System.nanoTime() > deadlineNanos)) {
                break;
            }
            if (stream.types[i] == TokenStream.TK_NONE) break; // End of tokenized region
            i = skipWhitespaceAndComments(stream, i);
            if (i >= len || stream.types[i] == TokenStream.TK_NONE) break;
            int nextI = parseNext(source, stream, tree, i, 0);
            i = (nextI <= i) ? skipToken(stream, i) : nextI;
        }

        resolveClassInheritance(tree);

        tree.buildNodesByOffset();

        return tree;

    }

    private static int parseNext(String source, TokenStream stream, JsSyntaxTree tree, int i, int parent) {
        if (parent > 0) {
            int depth = 0;
            int p = parent;
            while (p > 0 && p < tree.nodeCount) {
                depth++;
                if (depth > 400) {
                    return skipToken(stream, i);
                }
                p = tree.nodeParent[p];
            }
        }

        byte type = stream.types[i];
        int statementStart = i;


        if (type == TokenStream.TK_KEYWORD || type == TokenStream.TK_IDENTIFIER) {

            String kw = getWord(source, stream, i);

            if ("declare".equals(kw)) {
                int afterDeclare = skipWhitespaceAndComments(stream, skipToken(stream, i));
                if (afterDeclare < stream.length) {
                    String nextKw = getWord(source, stream, afterDeclare);
                    if ("global".equals(nextKw)) {
                        int afterGlobal = skipWhitespaceAndComments(stream, skipToken(stream, afterDeclare));
                        if (afterGlobal < stream.length && stream.types[afterGlobal] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[afterGlobal]) == '{') {
                            int nodeStart = stream.tokenStart[afterGlobal];
                            int blockNode = tree.addNode(JsSyntaxTree.N_BLOCK, nodeStart, 0, parent, "global");
                            int curr = skipToken(stream, afterGlobal);
                            while (curr < stream.length) {
                                curr = skipWhitespaceAndComments(stream, curr);
                                if (curr >= stream.length) break;
                                byte bt = stream.types[curr];
                                if (bt == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[curr]) == '}') {
                                    curr = skipToken(stream, curr);
                                    break;
                                }
                                int nextI = parseNext(source, stream, tree, curr, blockNode);
                                curr = (nextI <= curr) ? skipToken(stream, curr) : nextI;
                            }
                            tree.nodeEnd[blockNode] = getOffset(stream, source, curr);
                            return curr;
                        }
                    }
                    return parseNext(source, stream, tree, afterDeclare, parent);
                }
            }

            if ("import".equals(kw)) return parseImport(source, stream, tree, i, parent);

            if ("export".equals(kw)) return parseExport(source, stream, tree, i, parent);

            if ("function".equals(kw) || "async".equals(kw))
                return parseFunction(source, stream, tree, i, parent);

            if ("class".equals(kw)) return parseClass(source, stream, tree, i, parent);

            if ("const".equals(kw)) {
                int afterConst = skipWhitespaceAndComments(stream, skipToken(stream, i));
                if (afterConst < stream.length && "enum".equals(getWord(source, stream, afterConst))) {
                    return parseClass(source, stream, tree, afterConst, parent);
                }
                return parseVarDecl(source, stream, tree, i, parent);
            }

            if ("let".equals(kw) || "var".equals(kw))
                return parseVarDecl(source, stream, tree, i, parent);

            if ("for".equals(kw)) return parseFor(source, stream, tree, i, parent);

            if ("catch".equals(kw)) return parseCatch(source, stream, tree, i, parent);

            if ("interface".equals(kw) || "enum".equals(kw))
                return parseClass(source, stream, tree, i, parent);

            if ("namespace".equals(kw) || "module".equals(kw))
                return parseNamespace(source, stream, tree, i, parent);

            if ("type".equals(kw)) return parseTypeAlias(source, stream, tree, i, parent);

            if ("if".equals(kw)) return parseIf(source, stream, tree, i, parent);

            if ("while".equals(kw)) return parseWhile(source, stream, tree, i, parent);

            if ("do".equals(kw)) return parseDo(source, stream, tree, i, parent);

            if ("with".equals(kw)) return parseWith(source, stream, tree, i, parent);

            if ("switch".equals(kw)) return parseSwitch(source, stream, tree, i, parent);

            if ("case".equals(kw) || "default".equals(kw))
                return parseCase(source, stream, tree, i, parent);

            if ("try".equals(kw)) return parseTry(source, stream, tree, i, parent);

            if ("finally".equals(kw)) return parseFinally(source, stream, tree, i, parent);

        }

        if (type == TokenStream.TK_OPERATOR && source.charAt(stream.tokenStart[i]) == '@') {
            int curr = skipToken(stream, i);
            curr = skipWhitespaceAndComments(stream, curr);
            if (curr < stream.length && (stream.types[curr] == TokenStream.TK_IDENTIFIER || stream.types[curr] == TokenStream.TK_KEYWORD)) {
                curr = skipToken(stream, curr);
                curr = skipWhitespaceAndComments(stream, curr);
                while (curr < stream.length && stream.types[curr] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[curr]) == '.') {
                    curr = skipToken(stream, curr);
                    curr = skipWhitespaceAndComments(stream, curr);
                    if (curr < stream.length && (stream.types[curr] == TokenStream.TK_IDENTIFIER || stream.types[curr] == TokenStream.TK_KEYWORD)) {
                        curr = skipToken(stream, curr);
                        curr = skipWhitespaceAndComments(stream, curr);
                    } else {
                        break;
                    }
                }
            }
            if (curr < stream.length && stream.types[curr] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[curr]) == '(') {
                curr = skipBlockFast(source, stream, curr, '(', ')');
            }
            curr = skipWhitespaceAndComments(stream, curr);
            if (curr < stream.length) {
                return parseNext(source, stream, tree, curr, parent);
            }
            return curr;
        }

        if (type == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == '{') {

            return parseBlock(source, stream, tree, i, parent);

        }


        if (type == TokenStream.TK_IDENTIFIER) {

            int nextTok = skipWhitespaceAndComments(stream, skipToken(stream, i));

            if (nextTok < stream.length && stream.types[nextTok] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[nextTok]) == ':') {

                int labelNode = tree.addNode(JsSyntaxTree.N_STATEMENT, stream.tokenStart[i], 0, parent, getWord(source, stream, i));

                tree.nodeEnd[labelNode] = getOffset(stream, source, skipToken(stream, nextTok));

                int afterColon = skipWhitespaceAndComments(stream, skipToken(stream, nextTok));

                if (afterColon < stream.length) {

                    return parseNext(source, stream, tree, afterColon, parent);

                }

                return afterColon;

            }

        }


        // Generic statement
        int stmtNode = tree.addNode(JsSyntaxTree.N_STATEMENT, stream.tokenStart[i], 0, parent, null);
        int endIdx = skipToNextStatement(source, stream, tree, i, stmtNode);
        if (endIdx <= i) {
            endIdx = skipToken(stream, i);
        }
        tree.nodeEnd[stmtNode] = getOffset(stream, source, endIdx);
        return endIdx;

    }

    static void resolveClassInheritance(JsSyntaxTree tree) {
        if (tree == null || tree.nodeCount <= 1) return;
        java.util.Map<String, Integer> classByName = new java.util.HashMap<>();
        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == JsSyntaxTree.N_CLASS_DECL && tree.nodeName[i] != null) {
                classByName.put(tree.nodeName[i], i);
            }
        }

        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == JsSyntaxTree.N_CLASS_DECL && tree.nodeTypeAnn[i] != null) {
                Integer baseNodeId = classByName.get(tree.nodeTypeAnn[i]);
                if (baseNodeId != null && baseNodeId > 0 && baseNodeId < tree.nodeCount) {
                    String[] baseShape = tree.shapeTable.get(baseNodeId);
                    String[] myShape = tree.shapeTable.get(i);

                    if (baseShape != null) {
                        java.util.Set<String> merged = new java.util.LinkedHashSet<>();
                        if (myShape != null) {
                            Collections.addAll(merged, myShape);
                        }
                        Collections.addAll(merged, baseShape);

                        tree.shapeTable.put(i, merged.toArray(new String[0]));
                    }
                }
            }
        }
    }

    private static int getOffset(TokenStream stream, String source, int tokIdx) {
        if (tokIdx >= stream.length) return source.length();
        return stream.tokenStart[tokIdx];
    }

    private static int parseFor(String source, TokenStream stream, JsSyntaxTree tree, int startIdx, int parent) {

        int nodeStart = stream.tokenStart[startIdx];

        int forNode = tree.addNode(JsSyntaxTree.N_FOR_STMT, nodeStart, 0, parent, "for");


        int i = skipToken(stream, startIdx); // skip 'for'
        i = skipWhitespaceAndComments(stream, i);

        boolean isAwait = false;
        if (i < stream.length && (stream.types[i] == TokenStream.TK_KEYWORD || stream.types[i] == TokenStream.TK_IDENTIFIER)) {
            String kw = getWord(source, stream, i);
            if ("await".equals(kw)) {
                isAwait = true;
                i = skipToken(stream, i);
                i = skipWhitespaceAndComments(stream, i);
            }
        }

        if (i < stream.length && stream.types[i] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == '(') {

            int headerStart = i;

            int headerEnd = skipBlockFast(source, stream, i, '(', ')');

            if (headerEnd <= stream.length) {
                int endOffset = getOffset(stream, source, headerEnd);
                if (endOffset > nodeStart && source != null && endOffset <= source.length()) {
                    String hdr = source.substring(nodeStart, endOffset).trim().replaceAll("\\s+", " ");
                    if (!hdr.isEmpty()) {
                        tree.nodeName[forNode] = hdr;
                    }
                }
            }


            int inner = skipToken(stream, headerStart);

            while (inner < headerEnd) {

                inner = skipWhitespaceAndComments(stream, inner);

                if (inner >= headerEnd) break;

                byte t = stream.types[inner];

                if (t == TokenStream.TK_KEYWORD) {

                    String kw = getWord(source, stream, inner);

                    if ("let".equals(kw) || "const".equals(kw) || "var".equals(kw)) {

                        inner = parseVarDecl(source, stream, tree, inner, forNode);

                        int loopVarNode = 0;
                        for (int n = tree.nodeCount - 1; n > forNode; n--) {
                            if (tree.nodeParent[n] == forNode && tree.nodeType[n] == JsSyntaxTree.N_VAR_DECL) {
                                loopVarNode = n;
                                break;
                            }
                        }
                        inner = applyForInOrOfAnnotation(source, stream, tree, forNode, loopVarNode, inner, headerEnd, isAwait);
                        continue;

                    }

                } else if (t == TokenStream.TK_IDENTIFIER) {
                    int afterId = skipWhitespaceAndComments(stream, skipToken(stream, inner));
                    if (afterId < headerEnd && (stream.types[afterId] == TokenStream.TK_KEYWORD || stream.types[afterId] == TokenStream.TK_IDENTIFIER)) {
                        String maybeOp = getWord(source, stream, afterId);
                        if ("in".equals(maybeOp) || "of".equals(maybeOp)) {
                            String varName = getWord(source, stream, inner);
                            int varStart = stream.tokenStart[inner];
                            int varEnd = getOffset(stream, source, skipToken(stream, inner));
                            int loopVarNode = tree.addNode(JsSyntaxTree.N_VAR_DECL, varStart, varEnd, forNode, varName);
                            tree.nodeExtra[loopVarNode] = JsSyntaxTree.FLAG_LET;
                            inner = applyForInOrOfAnnotation(source, stream, tree, forNode, loopVarNode, afterId, headerEnd, isAwait);
                            continue;
                        }
                    }
                }

                int nextInner = parseExpressionTokens(source, stream, tree, inner, forNode, STOP_PAREN);
                if (nextInner <= inner) {
                    inner = skipToken(stream, inner);
                } else {
                    inner = nextInner;
                }

            }

            i = headerEnd;

        }


        i = skipWhitespaceAndComments(stream, i);

        if (i < stream.length) {

            if (stream.types[i] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == '{') {

                i = parseBlock(source, stream, tree, i, forNode);

            } else {

                i = parseNext(source, stream, tree, i, forNode);

            }

        }


        tree.nodeEnd[forNode] = getOffset(stream, source, i);

        return i;

    }

    private static int applyForInOrOfAnnotation(
            String source,
            TokenStream stream,
            JsSyntaxTree tree,
            int forNode,
            int loopVarNode,
            int afterDeclTok,
            int headerEnd,
            boolean isAwait) {
        int nextTok = skipWhitespaceAndComments(stream, afterDeclTok);
        if (nextTok >= headerEnd || (stream.types[nextTok] != TokenStream.TK_KEYWORD && stream.types[nextTok] != TokenStream.TK_IDENTIFIER)) {
            return afterDeclTok;
        }
        String loopOp = getWord(source, stream, nextTok);
        if ("in".equals(loopOp)) {
            if (loopVarNode > 0) {
                if ("{destructure}".equals(tree.nodeName[loopVarNode])) {
                    int child = tree.nodeChild[loopVarNode];
                    while (child > 0 && child < tree.nodeCount) {
                        if (tree.nodeType[child] == JsSyntaxTree.N_VAR_DECL && tree.nodeTypeAnn[child] == null) {
                            tree.nodeTypeAnn[child] = "@STRING";
                        }
                        child = tree.nodeSibling[child];
                    }
                } else if (tree.nodeTypeAnn[loopVarNode] == null) {
                    tree.nodeTypeAnn[loopVarNode] = "@STRING";
                }
            }
            return skipToken(stream, nextTok);
        }
        if ("of".equals(loopOp)) {
            int iterTok = skipWhitespaceAndComments(stream, skipToken(stream, nextTok));
            int exprEndTok = headerEnd - 1;
            if (exprEndTok < iterTok) exprEndTok = iterTok;
            int rawStart = iterTok < headerEnd ? stream.tokenStart[iterTok] : -1;
            int rawEnd = getOffset(stream, source, exprEndTok);
            if (rawStart >= 0 && rawEnd > rawStart && rawEnd <= source.length() && loopVarNode > 0) {
                String rightExpr = stripMatchingOuterParens(source.substring(rawStart, rawEnd).trim());
                if (!rightExpr.isEmpty()) {
                    String elemTag = (isAwait ? "@AWAIT_ELEMENT_OF:" : "@ELEMENT_OF:") + rightExpr;
                    if ("{destructure}".equals(tree.nodeName[loopVarNode])) {
                        int patStart = tree.nodeStart[loopVarNode];
                        boolean isArrayPat = patStart >= 0 && patStart < source.length() && source.charAt(patStart) == '[';
                        int child = tree.nodeChild[loopVarNode];
                        while (child > 0 && child < tree.nodeCount) {
                            if (tree.nodeType[child] == JsSyntaxTree.N_VAR_DECL) {
                                String existingAnn = tree.nodeTypeAnn[child];
                                if (isArrayPat) {
                                    int idx = countTopLevelCommas(source, patStart + 1, tree.nodeStart[child]);
                                    tree.nodeTypeAnn[child] = "@TUPLE_ELEM:" + idx + ":" + elemTag;
                                } else if (existingAnn != null && existingAnn.startsWith("@DESTRUCTURE_PROP:")) {
                                    String propName = existingAnn.substring(18);
                                    tree.nodeTypeAnn[child] = "@PROP_OF:" + propName + ":" + elemTag;
                                } else {
                                    String propName = tree.nodeName[child];
                                    if (propName != null && !propName.isEmpty()) {
                                        tree.nodeTypeAnn[child] = "@PROP_OF:" + propName + ":" + elemTag;
                                    }
                                }
                            }
                            child = tree.nodeSibling[child];
                        }
                    } else if (tree.nodeTypeAnn[loopVarNode] == null) {
                        tree.nodeTypeAnn[loopVarNode] = elemTag;
                    }
                }
            }
            return skipToken(stream, nextTok);
        }
        return afterDeclTok;
    }

    private static String stripMatchingOuterParens(String expr) {
        if (expr == null) return "";
        String s = expr.trim();
        while (s.length() >= 2 && s.charAt(0) == '(' && s.charAt(s.length() - 1) == ')') {
            int depth = 0;
            boolean wrapsAll = true;
            for (int k = 0; k < s.length(); k++) {
                char c = s.charAt(k);
                if (c == '(') depth++;
                else if (c == ')') {
                    depth--;
                    if (depth == 0 && k < s.length() - 1) {
                        wrapsAll = false;
                        break;
                    }
                }
            }
            if (!wrapsAll || depth != 0) break;
            s = s.substring(1, s.length() - 1).trim();
        }
        return s;
    }

    private static int countTopLevelCommas(String source, int start, int end) {
        if (source == null || start < 0 || end > source.length() || start >= end) return 0;
        int commas = 0;
        int paren = 0, bracket = 0, brace = 0;
        for (int k = start; k < end; k++) {
            char c = source.charAt(k);
            if (c == '(') paren++;
            else if (c == ')' && paren > 0) paren--;
            else if (c == '[') bracket++;
            else if (c == ']' && bracket > 0) bracket--;
            else if (c == '{') brace++;
            else if (c == '}' && brace > 0) brace--;
            else if (c == ',' && paren == 0 && bracket == 0 && brace == 0) commas++;
        }
        return commas;
    }

    private static int parseCatch(String source, TokenStream stream, JsSyntaxTree tree, int startIdx, int parent) {

        int nodeStart = stream.tokenStart[startIdx];

        int catchNode = tree.addNode(JsSyntaxTree.N_CATCH_CLAUSE, nodeStart, 0, parent, "catch");


        int i = skipToken(stream, startIdx); // skip 'catch'

        i = skipWhitespaceAndComments(stream, i);


        if (i < stream.length && stream.types[i] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == '(') {

            int parenEnd = skipBlockFast(source, stream, i, '(', ')');
            if (parenEnd <= stream.length) {
                int endOffset = getOffset(stream, source, parenEnd);
                if (endOffset > nodeStart && source != null && endOffset <= source.length()) {
                    String hdr = source.substring(nodeStart, endOffset).trim().replaceAll("\\s+", " ");
                    if (!hdr.isEmpty()) {
                        tree.nodeName[catchNode] = hdr;
                    }
                }
            }

            i = skipToken(stream, i);

            i = skipWhitespaceAndComments(stream, i);


            if (i < stream.length && stream.types[i] == TokenStream.TK_IDENTIFIER) {
                String paramName = getWord(source, stream, i);
                int paramStart = stream.tokenStart[i];
                i = skipToken(stream, i);
                int endOffset = getOffset(stream, source, i);
                int paramNode = tree.addNode(JsSyntaxTree.N_PARAM, paramStart, endOffset, catchNode, paramName);
                tree.nodeTypeAnn[paramNode] = "@ERROR";
            } else if (i < stream.length && stream.types[i] == TokenStream.TK_PUNCT &&
                    (source.charAt(stream.tokenStart[i]) == '{' || source.charAt(stream.tokenStart[i]) == '[')) {
                char open = source.charAt(stream.tokenStart[i]);
                char close = open == '{' ? '}' : ']';
                i = parseDestructuredVars(source, stream, tree, i, catchNode, JsSyntaxTree.FLAG_NONE, open, close, JsSyntaxTree.N_PARAM);
            }


            while (i < stream.length) {

                if (stream.types[i] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == ')') {

                    i = skipToken(stream, i);

                    break;

                }

                i = skipToken(stream, i);

            }

        }


        i = skipWhitespaceAndComments(stream, i);

        if (i < stream.length && stream.types[i] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == '{') {

            i = parseBlock(source, stream, tree, i, catchNode);

        } else {

            // If no block, just skip to next statement

            i = skipToNextStatement(source, stream, tree, i, catchNode);

        }


        tree.nodeEnd[catchNode] = getOffset(stream, source, i);

        return i;

    }

    private static int parseTry(String source, TokenStream stream, JsSyntaxTree tree, int startIdx, int parent) {

        int nodeStart = stream.tokenStart[startIdx];

        int node = tree.addNode(JsSyntaxTree.N_TRY_STMT, nodeStart, 0, parent, "try");


        int i = skipToken(stream, startIdx); // skip 'try'

        i = skipWhitespaceAndComments(stream, i);


        if (i < stream.length && stream.types[i] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == '{') {

            i = parseBlock(source, stream, tree, i, node);

        }


        tree.nodeEnd[node] = getOffset(stream, source, i);

        return i;

    }

    private static int parseFinally(String source, TokenStream stream, JsSyntaxTree tree, int startIdx, int parent) {

        int nodeStart = stream.tokenStart[startIdx];

        int node = tree.addNode(JsSyntaxTree.N_FINALLY_CLAUSE, nodeStart, 0, parent, "finally");


        int i = skipToken(stream, startIdx); // skip 'finally'

        i = skipWhitespaceAndComments(stream, i);


        if (i < stream.length && stream.types[i] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == '{') {

            i = parseBlock(source, stream, tree, i, node);

        }


        tree.nodeEnd[node] = getOffset(stream, source, i);

        return i;

    }

    private static int parseConditionAndBody(String source, TokenStream stream, JsSyntaxTree tree, int startIdx, int parent, int nodeType) {

        int nodeStart = stream.tokenStart[startIdx];
        String kw = nodeType == JsSyntaxTree.N_IF_STMT ? "if" : (nodeType == JsSyntaxTree.N_WHILE_STMT ? "while" : "with");

        int node = tree.addNode(nodeType, nodeStart, 0, parent, kw);


        int i = skipToken(stream, startIdx);

        i = skipWhitespaceAndComments(stream, i);


        if (i < stream.length && stream.types[i] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == '(') {

            int condEnd = skipBlockFast(source, stream, i, '(', ')');
            if (condEnd <= stream.length) {
                int endOffset = getOffset(stream, source, condEnd);
                if (endOffset > nodeStart && source != null && endOffset <= source.length()) {
                    String hdr = source.substring(nodeStart, endOffset).trim().replaceAll("\\s+", " ");
                    if (!hdr.isEmpty()) {
                        tree.nodeName[node] = hdr;
                    }
                }
            }

            i = skipToken(stream, i);

            i = parseExpressionTokens(source, stream, tree, i, node, STOP_PAREN);

            if (i < stream.length && stream.types[i] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == ')') {

                i = skipToken(stream, i);

            }

        }


        i = skipWhitespaceAndComments(stream, i);

        if (i < stream.length) {

            if (stream.types[i] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == '{') {

                i = parseBlock(source, stream, tree, i, node);

            } else {

                i = parseNext(source, stream, tree, i, node);

            }

        }


        if (nodeType == JsSyntaxTree.N_IF_STMT) {

            int nextTok = skipWhitespaceAndComments(stream, i);

            if (nextTok < stream.length && stream.types[nextTok] == TokenStream.TK_KEYWORD && "else".equals(getWord(source, stream, nextTok))) {

                i = skipToken(stream, nextTok);

                i = skipWhitespaceAndComments(stream, i);

                if (i < stream.length) {

                    if (stream.types[i] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == '{') {

                        i = parseBlock(source, stream, tree, i, node);

                    } else {

                        i = parseNext(source, stream, tree, i, node);

                    }

                }

            }

        }


        tree.nodeEnd[node] = getOffset(stream, source, i);

        return i;

    }

    private static int parseIf(String source, TokenStream stream, JsSyntaxTree tree, int startIdx, int parent) {

        return parseConditionAndBody(source, stream, tree, startIdx, parent, JsSyntaxTree.N_IF_STMT);

    }

    private static int parseWhile(String source, TokenStream stream, JsSyntaxTree tree, int startIdx, int parent) {

        return parseConditionAndBody(source, stream, tree, startIdx, parent, JsSyntaxTree.N_WHILE_STMT);

    }

    private static int parseWith(String source, TokenStream stream, JsSyntaxTree tree, int startIdx, int parent) {

        return parseConditionAndBody(source, stream, tree, startIdx, parent, JsSyntaxTree.N_WITH_STMT);

    }

    private static int parseDo(String source, TokenStream stream, JsSyntaxTree tree, int startIdx, int parent) {

        int nodeStart = stream.tokenStart[startIdx];

        int node = tree.addNode(JsSyntaxTree.N_DO_STMT, nodeStart, 0, parent, "do...while");


        int i = skipToken(stream, startIdx);

        i = skipWhitespaceAndComments(stream, i);


        if (i < stream.length) {

            if (stream.types[i] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == '{') {

                i = parseBlock(source, stream, tree, i, node);

            } else {

                i = parseNext(source, stream, tree, i, node);

            }

        }


        int nextTok = skipWhitespaceAndComments(stream, i);

        if (nextTok < stream.length && stream.types[nextTok] == TokenStream.TK_KEYWORD && "while".equals(getWord(source, stream, nextTok))) {

            i = skipToken(stream, nextTok);

            i = skipWhitespaceAndComments(stream, i);

            if (i < stream.length && stream.types[i] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == '(') {

                i = skipToken(stream, i);

                i = parseExpressionTokens(source, stream, tree, i, node, STOP_PAREN);

                if (i < stream.length && stream.types[i] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == ')') {

                    i = skipToken(stream, i);

                }

            }

        }


        int semiCheck = skipWhitespaceAndComments(stream, i);

        if (semiCheck < stream.length && stream.types[semiCheck] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[semiCheck]) == ';') {

            i = skipToken(stream, semiCheck);

        }


        tree.nodeEnd[node] = getOffset(stream, source, i);

        return i;

    }

    private static int parseSwitch(String source, TokenStream stream, JsSyntaxTree tree, int startIdx, int parent) {

        int nodeStart = stream.tokenStart[startIdx];

        int node = tree.addNode(JsSyntaxTree.N_SWITCH_STMT, nodeStart, 0, parent, "switch");


        int i = skipToken(stream, startIdx);

        i = skipWhitespaceAndComments(stream, i);


        if (i < stream.length && stream.types[i] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == '(') {

            int condEnd = skipBlockFast(source, stream, i, '(', ')');
            if (condEnd <= stream.length) {
                int endOffset = getOffset(stream, source, condEnd);
                if (endOffset > nodeStart && source != null && endOffset <= source.length()) {
                    String hdr = source.substring(nodeStart, endOffset).trim().replaceAll("\\s+", " ");
                    if (!hdr.isEmpty()) {
                        tree.nodeName[node] = hdr;
                    }
                }
            }

            i = skipToken(stream, i);

            i = parseExpressionTokens(source, stream, tree, i, node, STOP_PAREN);

            if (i < stream.length && stream.types[i] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == ')') {

                i = skipToken(stream, i);

            }

        }


        i = skipWhitespaceAndComments(stream, i);

        if (i < stream.length && stream.types[i] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == '{') {

            i = parseBlock(source, stream, tree, i, node);

        }


        tree.nodeEnd[node] = getOffset(stream, source, i);

        return i;

    }

    private static int parseCase(String source, TokenStream stream, JsSyntaxTree tree, int startIdx, int parent) {

        int nodeStart = stream.tokenStart[startIdx];

        String kw = getWord(source, stream, startIdx);

        int node = tree.addNode(JsSyntaxTree.N_CASE_CLAUSE, nodeStart, 0, parent, kw);


        int i = skipToken(stream, startIdx);


        while (i < stream.length) {

            byte t = stream.types[i];

            if (t == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == ':') {

                int endOffset = stream.tokenStart[i];
                if (endOffset > nodeStart && source != null && endOffset <= source.length()) {
                    String hdr = source.substring(nodeStart, endOffset).trim().replaceAll("\\s+", " ");
                    if (!hdr.isEmpty()) {
                        tree.nodeName[node] = hdr;
                    }
                }

                i = skipToken(stream, i);

                break;

            }

            i = skipToken(stream, i);

        }


        tree.nodeEnd[node] = getOffset(stream, source, i);

        return i;

    }

    private static int parseBlock(String source, TokenStream stream, JsSyntaxTree tree, int startIdx, int parent) {

        int nodeStart = stream.tokenStart[startIdx];

        int blockNode = tree.addNode(JsSyntaxTree.N_BLOCK, nodeStart, 0, parent, null);


        int i = skipToken(stream, startIdx);

        while (i < stream.length) {

            i = skipWhitespaceAndComments(stream, i);

            if (i >= stream.length) break;


            byte t = stream.types[i];

            if (t == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == '}') {

                i = skipToken(stream, i);

                break;

            }


            int nextI = parseNext(source, stream, tree, i, blockNode);
            i = (nextI <= i) ? skipToken(stream, i) : nextI;
        }

        tree.nodeEnd[blockNode] = getOffset(stream, source, i);

        return i;

    }

    private static int parseObjectLiteral(String source, TokenStream stream, JsSyntaxTree tree, int startIdx, int parent) {

        int nodeStart = stream.tokenStart[startIdx];

        int objNode = tree.addNode(JsSyntaxTree.N_OBJECT_LITERAL, nodeStart, 0, parent, null); // Object literals don't create scopes


        int i = skipToken(stream, startIdx);

        while (i < stream.length) {

            i = skipWhitespaceAndComments(stream, i);

            if (i >= stream.length) break;


            byte t = stream.types[i];

            if (t == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == '}') {

                i = skipToken(stream, i);

                break;

            }


            i = parseObjectPropertyOrMethod(source, stream, tree, i, objNode);


            i = skipWhitespaceAndComments(stream, i);

            if (i < stream.length && stream.types[i] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == ',') {

                i = skipToken(stream, i);

            }

        }

        tree.nodeEnd[objNode] = getOffset(stream, source, i);

        java.util.List<String> keys = new java.util.ArrayList<>();
        int child = tree.nodeChild[objNode];
        while (child > 0) {
            String name = tree.nodeName[child];
            if (name != null && !name.isEmpty()) {
                keys.add(name);
            }
            child = tree.nodeSibling[child];
        }
        if (!keys.isEmpty()) {
            String[] keyArray = keys.toArray(new String[0]);
            tree.shapeTable.put(parent, keyArray);
            tree.shapeTable.put(objNode, keyArray);
        }


        return i;

    }

    private static void scanConstructorForThisAssignments(JsSyntaxTree tree, int node, java.util.Set<String> keys) {
        int child = tree.nodeChild[node];
        while (child > 0) {
            if (tree.nodeType[child] == JsSyntaxTree.N_PARAM && (tree.nodeExtra[child] & JsSyntaxTree.FLAG_PARAM_PROP) != 0) {
                String name = tree.nodeName[child];
                if (name != null && !name.isEmpty()) {
                    keys.add(name);
                }
            } else if (tree.nodeType[child] == JsSyntaxTree.N_MEMBER_EXPR) {
                String name = tree.nodeName[child];
                if (name != null && name.startsWith("this.")) {
                    keys.add(name.substring(5));
                }
            } else {
                scanConstructorForThisAssignments(tree, child, keys);
            }
            child = tree.nodeSibling[child];
        }
    }

    private static int parseObjectPropertyOrMethod(String source, TokenStream stream, JsSyntaxTree tree, int startIdx, int parent) {

        int i = startIdx;

        int nodeType = JsSyntaxTree.N_METHOD;

        String name = null;

        int nodeStart = stream.tokenStart[i];


        while (i < stream.length) {

            i = skipWhitespaceAndComments(stream, i);

            if (i >= stream.length) break;


            byte t = stream.types[i];

            if (t == TokenStream.TK_IDENTIFIER || t == TokenStream.TK_KEYWORD || t == TokenStream.TK_STRING) {

                String word = (t == TokenStream.TK_STRING) ? "{string}" : getWord(source, stream, i);

                if ("get".equals(word) && name == null) {

                    int next = skipWhitespaceAndComments(stream, skipToken(stream, i));

                    if (next < stream.length && stream.types[next] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[next]) == '(') {

                        name = "get";

                    } else {

                        nodeType = JsSyntaxTree.N_GETTER;

                    }

                } else if ("set".equals(word) && name == null) {

                    int next = skipWhitespaceAndComments(stream, skipToken(stream, i));

                    if (next < stream.length && stream.types[next] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[next]) == '(') {

                        name = "set";

                    } else {

                        nodeType = JsSyntaxTree.N_SETTER;

                    }

                } else if (name == null && ("async".equals(word) || "function".equals(word))) {
                    int next = skipWhitespaceAndComments(stream, skipToken(stream, i));
                    if (next < stream.length && (stream.types[next] == TokenStream.TK_IDENTIFIER
                            || stream.types[next] == TokenStream.TK_KEYWORD
                            || (stream.types[next] == TokenStream.TK_OPERATOR && (source.charAt(stream.tokenStart[next]) == '*' || source.charAt(stream.tokenStart[next]) == '#')))) {
                        // skip modifier
                    } else {
                        name = word;
                    }
                } else if (name == null) {
                    name = word;
                }

                i = skipToken(stream, i);

            } else if (t == TokenStream.TK_OPERATOR && source.charAt(stream.tokenStart[i]) == '*') {

                i = skipToken(stream, i);

            } else if (t == TokenStream.TK_PUNCT) {

                char c = source.charAt(stream.tokenStart[i]);

                if (c == '(') {

                    int methodNode = tree.addNode(nodeType, nodeStart, 0, parent, name);

                    i = parseParams(source, stream, tree, i, methodNode);


                    while (i < stream.length) {

                        i = skipWhitespaceAndComments(stream, i);

                        if (i >= stream.length) break;

                        if (stream.types[i] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == '{') {

                            i = parseBlock(source, stream, tree, i, methodNode);

                            break;

                        }

                        i = skipToken(stream, i);

                    }

                    tree.nodeEnd[methodNode] = getOffset(stream, source, i);

                    return i;

                } else if (c == ':') {
                    int propNode = tree.addNode(JsSyntaxTree.N_PROPERTY, nodeStart, 0, parent, name);
                    int propStart = skipWhitespaceAndComments(stream, skipToken(stream, i));
                    int propEnd = findExprEnd(source, stream, propStart, STOP_OBJ_PROP);
                    String inferredPropType = inferBaseType(source, stream, propStart, propEnd, tree, null);
                    if (inferredPropType != null) {
                        tree.nodeTypeAnn[propNode] = inferredPropType;
                    }

                    i = skipToken(stream, i);
                    i = parseExpressionTokens(source, stream, tree, i, propNode, STOP_OBJ_PROP);
                    tree.nodeEnd[propNode] = getOffset(stream, source, i);
                    return i;

                } else if (c == '[') {
                    int close = skipBlockFast(source, stream, i, '[', ']');
                    int inner = skipToken(stream, i);
                    while (inner < close) {
                        inner = skipWhitespaceAndComments(stream, inner);
                        if (inner >= close) break;
                        byte it = stream.types[inner];
                        if (it == TokenStream.TK_IDENTIFIER) {
                            String idName = getWord(source, stream, inner);
                            tree.addNode(JsSyntaxTree.N_IDENTIFIER, stream.tokenStart[inner], getOffset(stream, source, skipToken(stream, inner)), parent, idName);
                        }
                        inner = skipToken(stream, inner);
                    }
                    i = close;
                    name = "{computed}";
                    continue;

                } else {
                    if (name != null) {
                        tree.addNode(JsSyntaxTree.N_IDENTIFIER, nodeStart, getOffset(stream, source, i), parent, name);
                        return i;
                    }
                    return skipToken(stream, i);
                }
            } else if (t == TokenStream.TK_OPERATOR && source.charAt(stream.tokenStart[i]) == '=') {
                if (name != null) {
                    int pNode = tree.addNode(JsSyntaxTree.N_STATEMENT, nodeStart, getOffset(stream, source, i), parent, name);
                    tree.nodeExtra[pNode] |= JsSyntaxTree.FLAG_DEFAULT;
                    i = skipToken(stream, i);
                    i = parseExpressionTokens(source, stream, tree, i, pNode, STOP_OBJ_PROP);
                    tree.nodeEnd[pNode] = getOffset(stream, source, i);
                    return i;
                }
                return skipToken(stream, i);
            } else {
                return skipToken(stream, i);
            }

        }

        return i;

    }

    private static int parseImport(String source, TokenStream stream, JsSyntaxTree tree, int startIdx, int parent) {

        int nodeStart = stream.tokenStart[startIdx];

        int importNode = tree.addNode(JsSyntaxTree.N_IMPORT, nodeStart, 0, parent, null);

        int i = skipToken(stream, startIdx); // skip 'import'

        java.util.List<Integer> declNodes = new java.util.ArrayList<>();
        java.util.List<String> importedSymbols = new java.util.ArrayList<>();
        boolean insideBraces = false;
        String pendingImportedName = null;

        while (i < stream.length) {
            i = skipWhitespaceAndComments(stream, i);
            if (i >= stream.length) break;

            byte t = stream.types[i];
            String word = (t == TokenStream.TK_KEYWORD || t == TokenStream.TK_IDENTIFIER) ? getWord(source, stream, i) : null;
            if ("from".equals(word)) {
                break;
            }
            if (t == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == ';') {
                break;
            }
            if (t == TokenStream.TK_STRING) {
                break; // e.g. import "module";
            }

            if (t == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == '{') {
                insideBraces = true;
                i = skipToken(stream, i);
                continue;
            } else if (t == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == '}') {
                insideBraces = false;
                i = skipToken(stream, i);
                continue;
            } else if (t == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == ',') {
                i = skipToken(stream, i);
                continue;
            }

            if (t == TokenStream.TK_OPERATOR && source.charAt(stream.tokenStart[i]) == '*') {
                pendingImportedName = "*";
                i = skipToken(stream, i);
                continue;
            }

            if ("as".equals(word)) {
                i = skipToken(stream, i); // skip 'as'
                i = skipWhitespaceAndComments(stream, i);
                if (i < stream.length && (stream.types[i] == TokenStream.TK_IDENTIFIER || stream.types[i] == TokenStream.TK_KEYWORD)) {
                    String localName = getWord(source, stream, i);
                    if (!declNodes.isEmpty() && pendingImportedName == null) {
                        int lastIdx = declNodes.size() - 1;
                        int lastDeclNode = declNodes.get(lastIdx);
                        String origExport = tree.nodeName[lastDeclNode];
                        tree.nodeName[lastDeclNode] = localName;
                        tree.nodeEnd[lastDeclNode] = getOffset(stream, source, skipToken(stream, i));
                        importedSymbols.set(lastIdx, origExport);
                    } else {
                        int declNode = tree.addNode(JsSyntaxTree.N_VAR_DECL, stream.tokenStart[i], getOffset(stream, source, skipToken(stream, i)), importNode, localName);
                        tree.nodeExtra[declNode] = JsSyntaxTree.FLAG_CONST;
                        declNodes.add(declNode);
                        importedSymbols.add(pendingImportedName != null ? pendingImportedName : "*");
                        pendingImportedName = null;
                    }
                    i = skipToken(stream, i);
                }
                continue;
            }

            if ("type".equals(word)) {
                int nextTok = skipWhitespaceAndComments(stream, skipToken(stream, i));
                if (nextTok < stream.length) {
                    byte nt = stream.types[nextTok];
                    char nc = source.charAt(stream.tokenStart[nextTok]);
                    if (!insideBraces && (nc == '{' || nc == '*')) {
                        i = skipToken(stream, i);
                        continue;
                    }
                    if (!insideBraces && (nt == TokenStream.TK_IDENTIFIER || nt == TokenStream.TK_KEYWORD)) {
                        String nextWord = getWord(source, stream, nextTok);
                        if (!"from".equals(nextWord)) {
                            i = skipToken(stream, i); // skip 'type' modifier in `import type Foo from ...`
                            continue;
                        }
                    }
                    if (insideBraces && (nt == TokenStream.TK_IDENTIFIER || nt == TokenStream.TK_KEYWORD) && !"as".equals(getWord(source, stream, nextTok)) && !"from".equals(getWord(source, stream, nextTok))) {
                        i = skipToken(stream, i);
                        continue;
                    }
                }
            }

            if (t == TokenStream.TK_IDENTIFIER || (t == TokenStream.TK_KEYWORD && "default".equals(word))) {
                String name = word;
                int declNode = tree.addNode(JsSyntaxTree.N_VAR_DECL, stream.tokenStart[i], getOffset(stream, source, skipToken(stream, i)), importNode, name);
                tree.nodeExtra[declNode] = JsSyntaxTree.FLAG_CONST;
                declNodes.add(declNode);
                if (!insideBraces) {
                    importedSymbols.add("default");
                } else {
                    importedSymbols.add(name);
                }
                i = skipToken(stream, i);
                continue;
            }

            i = skipToken(stream, i);
        }

        i = skipWhitespaceAndComments(stream, i);
        String modulePath = null;
        if (i < stream.length) {
            byte ft = stream.types[i];
            String fword = (ft == TokenStream.TK_KEYWORD || ft == TokenStream.TK_IDENTIFIER) ? getWord(source, stream, i) : null;
            if ("from".equals(fword)) {
                i = skipToken(stream, i); // skip 'from'
                i = skipWhitespaceAndComments(stream, i);
                if (i < stream.length && stream.types[i] == TokenStream.TK_STRING) {
                    String raw = getWord(source, stream, i);
                    if (raw != null && raw.length() >= 2) {
                        modulePath = raw.substring(1, raw.length() - 1);
                    }
                    i = skipToken(stream, i);
                }
            } else if (ft == TokenStream.TK_STRING) {
                String raw = getWord(source, stream, i);
                if (raw != null && raw.length() >= 2) {
                    modulePath = raw.substring(1, raw.length() - 1);
                }
                i = skipToken(stream, i);
            }
        }

        if (modulePath != null) {
            tree.nodeName[importNode] = modulePath;
            for (int k = 0; k < declNodes.size(); k++) {
                int dNode = declNodes.get(k);
                String sym = importedSymbols.get(k);
                tree.nodeTypeAnn[dNode] = "@IMPORT:" + modulePath + ":" + sym;
            }
        }

        int endIdx = skipToNextStatement(source, stream, tree, i, importNode);
        tree.nodeEnd[importNode] = getOffset(stream, source, endIdx);
        return endIdx;

    }

    private static int parseExport(String source, TokenStream stream, JsSyntaxTree tree, int startIdx, int parent) {

        int nodeStart = stream.tokenStart[startIdx];

        int exportNode = tree.addNode(JsSyntaxTree.N_EXPORT, nodeStart, 0, parent, null);


        int i = skipToken(stream, startIdx);

        i = skipWhitespaceAndComments(stream, i);


        if (i < stream.length && (stream.types[i] == TokenStream.TK_KEYWORD || stream.types[i] == TokenStream.TK_IDENTIFIER)) {

            String kw = getWord(source, stream, i);

            if ("function".equals(kw) || "async".equals(kw)) {

                i = parseFunction(source, stream, tree, i, exportNode);

                tree.nodeEnd[exportNode] = getOffset(stream, source, i);

                return i;

            } else if ("class".equals(kw) || "interface".equals(kw) || "enum".equals(kw)) {

                i = parseClass(source, stream, tree, i, exportNode);

                tree.nodeEnd[exportNode] = getOffset(stream, source, i);

                return i;

            } else if ("type".equals(kw)) {

                int afterType = skipWhitespaceAndComments(stream, skipToken(stream, i));
                if (afterType < stream.length && stream.types[afterType] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[afterType]) == '{') {
                    i = skipToken(stream, i);
                } else {
                    i = parseTypeAlias(source, stream, tree, i, exportNode);
                    tree.nodeEnd[exportNode] = getOffset(stream, source, i);
                    return i;
                }

            } else if ("namespace".equals(kw) || "module".equals(kw)) {

                i = parseNamespace(source, stream, tree, i, exportNode);

                tree.nodeEnd[exportNode] = getOffset(stream, source, i);

                return i;

            } else if ("const".equals(kw)) {
                int afterConst = skipWhitespaceAndComments(stream, skipToken(stream, i));
                if (afterConst < stream.length && "enum".equals(getWord(source, stream, afterConst))) {
                    i = parseClass(source, stream, tree, afterConst, exportNode);
                    tree.nodeEnd[exportNode] = getOffset(stream, source, i);
                    return i;
                }
                i = parseVarDecl(source, stream, tree, i, exportNode);
                tree.nodeEnd[exportNode] = getOffset(stream, source, i);
                return i;
            } else if ("let".equals(kw) || "var".equals(kw)) {
                i = parseVarDecl(source, stream, tree, i, exportNode);
                tree.nodeEnd[exportNode] = getOffset(stream, source, i);
                return i;

            } else if ("default".equals(kw)) {
                tree.nodeName[exportNode] = "default";
                i = skipToken(stream, i); // skip 'default'
                i = skipWhitespaceAndComments(stream, i);
                if (i < stream.length) {
                    byte dt = stream.types[i];
                    if (dt == TokenStream.TK_KEYWORD) {
                        String dkw = getWord(source, stream, i);
                        if ("function".equals(dkw) || "async".equals(dkw)) {
                            i = parseFunction(source, stream, tree, i, exportNode);
                            tree.nodeEnd[exportNode] = getOffset(stream, source, i);
                            return i;
                        } else if ("class".equals(dkw)) {
                            i = parseClass(source, stream, tree, i, exportNode);
                            tree.nodeEnd[exportNode] = getOffset(stream, source, i);
                            return i;
                        }
                    } else if (dt == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == '{') {
                        i = parseObjectLiteral(source, stream, tree, i, exportNode);
                        tree.nodeEnd[exportNode] = getOffset(stream, source, i);
                        return i;
                    } else if (dt == TokenStream.TK_IDENTIFIER) {
                        String idName = getWord(source, stream, i);
                        tree.addNode(JsSyntaxTree.N_IDENTIFIER, stream.tokenStart[i], getOffset(stream, source, skipToken(stream, i)), exportNode, idName);
                        i = skipToken(stream, i);
                    }
                }
                i = skipToNextStatement(source, stream, tree, i, exportNode);
                tree.nodeEnd[exportNode] = getOffset(stream, source, i);
                return i;
            }

        } else if (i < stream.length && stream.types[i] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == '{') {

            i = skipToken(stream, i);

            String lastName = null;

            int lastNameTok = -1;

            String aliasName = null;

            int aliasTokIdx = -1;

            while (i < stream.length) {

                int tok = skipWhitespaceAndComments(stream, i);

                if (tok >= stream.length) {

                    i = tok;

                    break;

                }

                byte t = stream.types[tok];

                String word = (t == TokenStream.TK_IDENTIFIER || t == TokenStream.TK_KEYWORD) ? getWord(source, stream, tok) : null;

                if ("type".equals(word)) {
                    int afterType = skipWhitespaceAndComments(stream, skipToken(stream, tok));
                    if (afterType < stream.length && (stream.types[afterType] == TokenStream.TK_IDENTIFIER || stream.types[afterType] == TokenStream.TK_KEYWORD)) {
                        i = skipToken(stream, tok);
                        continue;
                    }
                }

                if (t == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[tok]) == '}') {
                    if (lastName != null) {
                        int nameNodeStart = stream.tokenStart[lastNameTok];
                        String nameToExport = aliasName != null ? aliasName : lastName;
                        int id = tree.addNode(JsSyntaxTree.N_IDENTIFIER, nameNodeStart, nameNodeStart + nameToExport.length(), exportNode, nameToExport);
                        if (aliasName != null) {
                            tree.nodeTypeAnn[id] = lastName;
                        }
                    }
                    i = skipToken(stream, tok);
                    break;
                } else if (t == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[tok]) == ',') {
                    if (lastName != null) {
                        int nameNodeStart = stream.tokenStart[lastNameTok];
                        String nameToExport = aliasName != null ? aliasName : lastName;
                        int id = tree.addNode(JsSyntaxTree.N_IDENTIFIER, nameNodeStart, nameNodeStart + nameToExport.length(), exportNode, nameToExport);
                        if (aliasName != null) {
                            tree.nodeTypeAnn[id] = lastName;
                        }
                        lastName = null;
                        lastNameTok = -1;
                        aliasName = null;
                        aliasTokIdx = -1;
                    }
                    i = skipToken(stream, tok);

                } else if ("as".equals(word)) {

                    i = skipToken(stream, tok);

                    int aliasTok = skipWhitespaceAndComments(stream, i);

                    if (aliasTok < stream.length) {

                        byte at = stream.types[aliasTok];

                        if (at == TokenStream.TK_IDENTIFIER || at == TokenStream.TK_KEYWORD) {

                            aliasName = getWord(source, stream, aliasTok);

                            aliasTokIdx = aliasTok;

                            i = skipToken(stream, aliasTok);

                        } else {

                            i = aliasTok;

                        }

                    } else {

                        i = aliasTok;

                    }

                } else if (word != null) {

                    lastName = word;

                    lastNameTok = tok;

                    i = skipToken(stream, tok);

                } else {

                    i = skipToken(stream, tok);

                }

            }

            int endIdx = skipToNextStatement(source, stream, tree, i, exportNode);

            tree.nodeEnd[exportNode] = getOffset(stream, source, endIdx);

            return endIdx;

        }


        int endIdx = skipToNextStatement(source, stream, tree, startIdx, exportNode);

        tree.nodeEnd[exportNode] = getOffset(stream, source, endIdx);

        return endIdx;

    }

    private static int parseFunction(String source, TokenStream stream, JsSyntaxTree tree, int startIdx, int parent) {

        int i = startIdx;

        int nodeStart = stream.tokenStart[i];

        String name = null;


        while (i < stream.length) {

            int nextTok = skipWhitespaceAndComments(stream, i);

            if (nextTok >= stream.length) {

                i = nextTok;

                break;

            }

            int t = stream.types[nextTok];
            if (t == TokenStream.TK_KEYWORD && ("function".equals(getWord(source, stream, nextTok)) || "async".equals(getWord(source, stream, nextTok)))) {
                i = skipToken(stream, nextTok);
            } else if (t == TokenStream.TK_IDENTIFIER || t == TokenStream.TK_KEYWORD) {
                if (name == null) name = getWord(source, stream, nextTok);
                i = skipToken(stream, nextTok);
            } else if (t == TokenStream.TK_OPERATOR && source.charAt(stream.tokenStart[nextTok]) == '*') {
                i = skipToken(stream, nextTok);

            } else if (t == TokenStream.TK_OPERATOR && source.charAt(stream.tokenStart[nextTok]) == '<') {

                i = skipGenericArguments(source, stream, nextTok);

            } else if (t == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[nextTok]) == '(') {

                break;

            } else {

                if (isTopLevelKeyword(source, stream, nextTok) && hasNewlineBetween(source, stream, i, nextTok)) {

                    int funcNode = tree.addNode(JsSyntaxTree.N_FUNC_DECL, nodeStart, stream.tokenStart[nextTok], parent, name);

                    return nextTok;

                }

                i = skipToken(stream, nextTok);

            }

        }


        int funcNode = tree.addNode(JsSyntaxTree.N_FUNC_DECL, nodeStart, 0, parent, name);


        if (i < stream.length && stream.types[i] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == '(') {

            i = parseParams(source, stream, tree, i, funcNode);
            inferCallbackParameters(source, stream, tree, funcNode, nodeStart);

        }


        while (i < stream.length) {

            i = skipWhitespaceAndComments(stream, i);

            if (i >= stream.length) break;

            byte t = stream.types[i];

            if (t == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == ':') {
                int typeStart = skipWhitespaceAndComments(stream, skipToken(stream, i));
                i = parseTypeAnnotation(source, stream, tree, typeStart, funcNode);
                if (i > typeStart) {
                    tree.nodeTypeAnn[funcNode] = cleanTypeAnnotation(source.substring(getOffset(stream, source, typeStart), getOffset(stream, source, i)));
                }
                continue;
            }

            if (t == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == '{') {

                i = parseBlock(source, stream, tree, i, funcNode);

                break;

            } else if (t == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == ';') {

                i = skipToken(stream, i);

                break;

            }

            i = skipToken(stream, i);

        }


        tree.nodeEnd[funcNode] = getOffset(stream, source, i);

        return i;

    }

    private static int parseParams(String source, TokenStream stream, JsSyntaxTree tree, int startIdx, int parent) {
        int i = skipToken(stream, startIdx);
        boolean isRest = false;
        int lastParamNodeId = -1;

        while (i < stream.length) {
            i = skipWhitespaceAndComments(stream, i);
            if (i >= stream.length) break;

            byte t = stream.types[i];
            if (t == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == ')') {
                return skipToken(stream, i);
            }

            int off = stream.tokenStart[i];
            if (off + 2 < source.length() && source.charAt(off) == '.' && source.charAt(off + 1) == '.' && source.charAt(off + 2) == '.') {
                int targetOff = off + 3;
                while (i < stream.length && stream.tokenStart[i] < targetOff) {
                    i = skipToken(stream, i);
                }
                isRest = true;
                continue; // skip spread operator
            }
            boolean isParamProp = false;
            if (t == TokenStream.TK_KEYWORD || t == TokenStream.TK_IDENTIFIER) {
                String kw = getWord(source, stream, i);
                if ("public".equals(kw) || "private".equals(kw) || "protected".equals(kw) || "readonly".equals(kw)) {
                    isParamProp = true;
                    i = skipToken(stream, i);
                    i = skipWhitespaceAndComments(stream, i);
                    if (i < stream.length) {
                        String secondKw = getWord(source, stream, i);
                        if ("readonly".equals(secondKw)) {
                            i = skipToken(stream, i);
                            i = skipWhitespaceAndComments(stream, i);
                        }
                        if (i < stream.length) t = stream.types[i];
                    }
                }
            }
            if (t == TokenStream.TK_IDENTIFIER || t == TokenStream.TK_KEYWORD) {
                String paramName = getWord(source, stream, i);
                int pStart = stream.tokenStart[i];
                i = skipToken(stream, i);
                int paramNodeId = tree.addNode(JsSyntaxTree.N_PARAM, pStart, pStart + paramName.length(), parent, paramName);
                lastParamNodeId = paramNodeId;
                if (isRest) {
                    tree.nodeExtra[paramNodeId] = JsSyntaxTree.FLAG_REST;
                    isRest = false;
                }
                if (isParamProp) {
                    tree.nodeExtra[paramNodeId] |= JsSyntaxTree.FLAG_PARAM_PROP;
                }

                int next = skipWhitespaceAndComments(stream, i);
                if (next < stream.length && (stream.types[next] == TokenStream.TK_PUNCT || stream.types[next] == TokenStream.TK_OPERATOR)
                        && (source.charAt(stream.tokenStart[next]) == ':' || source.charAt(stream.tokenStart[next]) == '?')) {
                    int typeStart = next;
                    if (source.charAt(stream.tokenStart[next]) == '?') {
                        tree.nodeExtra[paramNodeId] |= JsSyntaxTree.FLAG_DEFAULT;
                        int skipNext = skipWhitespaceAndComments(stream, skipToken(stream, next));
                        if (skipNext < stream.length && (stream.types[skipNext] == TokenStream.TK_PUNCT || stream.types[skipNext] == TokenStream.TK_OPERATOR)
                                && source.charAt(stream.tokenStart[skipNext]) == ':') {
                            typeStart = skipWhitespaceAndComments(stream, skipToken(stream, skipNext));
                        } else {
                            typeStart = -1;
                            i = skipNext;
                        }
                    } else {
                        typeStart = skipWhitespaceAndComments(stream, skipToken(stream, next));
                    }
                    if (typeStart != -1 && typeStart < stream.length) {
                        i = parseTypeAnnotation(source, stream, tree, typeStart, paramNodeId);
                        int pNodeId = paramNodeId;
                        if (i > typeStart) {
                            tree.nodeTypeAnn[pNodeId] = cleanTypeAnnotation(source.substring(getOffset(stream, source, typeStart), getOffset(stream, source, i)));
                        }
                    }
                }
            } else if (t == TokenStream.TK_PUNCT && (source.charAt(stream.tokenStart[i]) == '{' || source.charAt(stream.tokenStart[i]) == '[')) {
                char open = source.charAt(stream.tokenStart[i]);
                char close = open == '{' ? '}' : ']';
                int bNodeStart = stream.tokenStart[i];
                int declNode = tree.addNode(JsSyntaxTree.N_PARAM, bNodeStart, 0, parent, "{destructure}");
                lastParamNodeId = declNode;
                if (isRest) {
                    tree.nodeExtra[declNode] = JsSyntaxTree.FLAG_REST;
                    isRest = false;
                }
                i = parseDestructuredVars(source, stream, tree, i, declNode, 0, open, close, JsSyntaxTree.N_PARAM);
                tree.nodeEnd[declNode] = getOffset(stream, source, i);

                int next = skipWhitespaceAndComments(stream, i);
                if (next < stream.length && (stream.types[next] == TokenStream.TK_PUNCT || stream.types[next] == TokenStream.TK_OPERATOR)
                        && (source.charAt(stream.tokenStart[next]) == ':' || source.charAt(stream.tokenStart[next]) == '?')) {
                    int typeStart = next;
                    if (source.charAt(stream.tokenStart[next]) == '?') {
                        tree.nodeExtra[declNode] |= JsSyntaxTree.FLAG_DEFAULT;
                        int skipNext = skipWhitespaceAndComments(stream, skipToken(stream, next));
                        if (skipNext < stream.length && (stream.types[skipNext] == TokenStream.TK_PUNCT || stream.types[skipNext] == TokenStream.TK_OPERATOR)
                                && source.charAt(stream.tokenStart[skipNext]) == ':') {
                            typeStart = skipWhitespaceAndComments(stream, skipToken(stream, skipNext));
                        } else {
                            typeStart = -1;
                            i = skipNext;
                        }
                    } else {
                        typeStart = skipWhitespaceAndComments(stream, skipToken(stream, next));
                    }
                    if (typeStart != -1 && typeStart < stream.length) {
                        i = parseTypeAnnotation(source, stream, tree, typeStart, declNode);
                        int pNodeId = declNode;
                        if (i > typeStart) {
                            tree.nodeTypeAnn[pNodeId] = cleanTypeAnnotation(source.substring(getOffset(stream, source, typeStart), getOffset(stream, source, i)));
                        }
                    }
                }
                continue;
            } else if (t == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == ',') {

                i = skipToken(stream, i);

            } else if (t == TokenStream.TK_OPERATOR && source.charAt(stream.tokenStart[i]) == '=') {
                if (lastParamNodeId > 0 && lastParamNodeId < tree.nodeCount) {
                    tree.nodeExtra[lastParamNodeId] |= JsSyntaxTree.FLAG_DEFAULT;
                }
                i = skipToken(stream, i);

                int depth = 0;

                while (i < stream.length) {

                    byte tt = stream.types[i];

                    if (tt == TokenStream.TK_PUNCT) {

                        char c = source.charAt(stream.tokenStart[i]);

                        if (c == '(' || c == '[' || c == '{') depth++;

                        else if (c == ')' || c == ']' || c == '}') {
                            if (depth == 0) break;
                            depth--;
                        } else if (c == ',' && depth == 0) break;

                    }

                    i = skipToken(stream, i);

                }

            } else {

                i = emitErrorAndSync(source, stream, tree, i, parent); // defensive: always advance, never stall the loop

            }

        }

        return i;

    }

    private static int parseClass(String source, TokenStream stream, JsSyntaxTree tree, int startIdx, int parent) {
        int i = skipToken(stream, startIdx);
        int nodeStart = stream.tokenStart[startIdx];
        String kw = getWord(source, stream, startIdx);
        int nodeType = "interface".equals(kw) ? JsSyntaxTree.N_INTERFACE : ("enum".equals(kw) ? JsSyntaxTree.N_ENUM : JsSyntaxTree.N_CLASS_DECL);

        String name = null;
        String extendsName = null;
        int extendsStart = -1;
        int extendsEnd = -1;

        while (i < stream.length) {
            int nextTok = skipWhitespaceAndComments(stream, i);
            if (nextTok >= stream.length) {
                i = nextTok;
                break;
            }

            byte t = stream.types[nextTok];
            if (t == TokenStream.TK_IDENTIFIER) {
                if (name == null) name = getWord(source, stream, nextTok);
                i = skipToken(stream, nextTok);
            } else if ((t == TokenStream.TK_OPERATOR || t == TokenStream.TK_PUNCT) && source.charAt(stream.tokenStart[nextTok]) == '<') {
                nextTok = skipGenericArguments(source, stream, nextTok);
                i = nextTok;
            } else if (t == TokenStream.TK_KEYWORD && ("extends".equals(getWord(source, stream, nextTok)) || "implements".equals(getWord(source, stream, nextTok)))) {
                int extTok = skipWhitespaceAndComments(stream, skipToken(stream, nextTok));
                while (extTok < stream.length) {
                    byte et = stream.types[extTok];
                    if (et == TokenStream.TK_IDENTIFIER) {
                        String idName = getWord(source, stream, extTok);
                        if (extendsName == null) {
                            extendsName = idName;
                            extendsStart = stream.tokenStart[extTok];
                            extendsEnd = getOffset(stream, source, skipToken(stream, extTok));
                        } else {
                            extendsName += ", " + idName;
                        }
                        int nextAfterId = skipToken(stream, extTok);
                        int checkGen = skipWhitespaceAndComments(stream, nextAfterId);
                        if (checkGen < stream.length && (stream.types[checkGen] == TokenStream.TK_OPERATOR || stream.types[checkGen] == TokenStream.TK_PUNCT) && source.charAt(stream.tokenStart[checkGen]) == '<') {
                            nextAfterId = skipGenericArguments(source, stream, checkGen);
                        }
                        extTok = skipWhitespaceAndComments(stream, nextAfterId);
                        if (extTok < stream.length && stream.types[extTok] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[extTok]) == ',') {
                            extTok = skipWhitespaceAndComments(stream, skipToken(stream, extTok));
                            continue;
                        }
                        break;
                    } else {
                        break;
                    }
                }
                i = extTok;
            } else if (t == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[nextTok]) == '{') {
                int classNode = tree.addNode(nodeType, nodeStart, 0, parent, name);
                tree.nodeTypeAnn[classNode] = extendsName;
                if (extendsName != null && extendsStart >= 0) {
                    tree.addNode(JsSyntaxTree.N_TYPE_REF, extendsStart, extendsEnd, classNode, extendsName);
                }

                if (nodeType == JsSyntaxTree.N_ENUM) {
                    i = parseEnumBody(source, stream, tree, nextTok, classNode);
                } else {
                    i = parseClassBody(source, stream, tree, nextTok, classNode);
                }

                // C.1 pre-populate shape for class/interface
                java.util.Set<String> keys = new java.util.LinkedHashSet<>();
                int child = tree.nodeChild[classNode];
                while (child != 0) {
                    if (tree.nodeType[child] == JsSyntaxTree.N_METHOD || tree.nodeType[child] == JsSyntaxTree.N_PROPERTY) {
                        boolean isStaticMember = (tree.nodeExtra[child] & JsSyntaxTree.FLAG_STATIC) != 0;
                        if (!isStaticMember) {
                            String childName = tree.nodeName[child];
                            if (childName != null && !childName.isEmpty()) {
                                if ("constructor".equals(childName)) {
                                    scanConstructorForThisAssignments(tree, child, keys);
                                } else if (!"prototype".equals(childName) && !isClassMemberModifierOrDecl(childName)) {
                                    keys.add(childName);
                                }
                            }
                        }
                    }
                    child = tree.nodeSibling[child];
                }
                if (!keys.isEmpty()) {
                    tree.shapeTable.put(classNode, keys.toArray(new String[0]));
                }

                tree.nodeEnd[classNode] = getOffset(stream, source, i);
                return i;
            } else {
                if (isTopLevelKeyword(source, stream, nextTok) && hasNewlineBetween(source, stream, i, nextTok)) {
                    int cn = tree.addNode(nodeType, nodeStart, stream.tokenStart[nextTok], parent, name);
                    tree.nodeTypeAnn[cn] = extendsName;

                    return nextTok;

                }

                i = skipToken(stream, nextTok);

            }

        }

        int cn2 = tree.addNode(nodeType, nodeStart, i, parent, name);
        tree.nodeTypeAnn[cn2] = extendsName;

        return i;

    }

    private static int parseNamespace(String source, TokenStream stream, JsSyntaxTree tree, int startIdx, int parent) {
        int i = startIdx;
        int nodeStart = stream.tokenStart[i];
        String name = null;
        i = skipToken(stream, i);
        while (i < stream.length) {
            int nextTok = skipWhitespaceAndComments(stream, i);
            if (nextTok >= stream.length) return nextTok;
            byte t = stream.types[nextTok];
            if (t == TokenStream.TK_IDENTIFIER) {
                if (name == null) name = getWord(source, stream, nextTok);
                i = skipToken(stream, nextTok);
            } else if (t == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[nextTok]) == '{') {
                int nsNode = tree.addNode(JsSyntaxTree.N_CLASS_DECL, nodeStart, 0, parent, name);
                int endIdx = parseBlock(source, stream, tree, nextTok, nsNode);
                tree.nodeEnd[nsNode] = getOffset(stream, source, endIdx);
                return endIdx;
            } else {
                if (isTopLevelKeyword(source, stream, nextTok) && hasNewlineBetween(source, stream, i, nextTok)) {
                    tree.addNode(JsSyntaxTree.N_CLASS_DECL, nodeStart, stream.tokenStart[nextTok], parent, name);
                    return nextTok;
                }
                i = skipToken(stream, nextTok);
            }
        }
        tree.addNode(JsSyntaxTree.N_CLASS_DECL, nodeStart, i, parent, name);
        return i;
    }

    private static int parseTypeAlias(String source, TokenStream stream, JsSyntaxTree tree, int startIdx, int parent) {

        int i = startIdx;

        int nodeStart = stream.tokenStart[i];

        String name = null;

        i = skipToken(stream, i);


        while (i < stream.length) {

            i = skipWhitespaceAndComments(stream, i);

            if (i >= stream.length) break;


            byte t = stream.types[i];

            if (t == TokenStream.TK_IDENTIFIER && name == null) {

                name = getWord(source, stream, i);

                i = skipToken(stream, i);

            } else if ((t == TokenStream.TK_OPERATOR || t == TokenStream.TK_PUNCT) && source.charAt(stream.tokenStart[i]) == '<') {

                i = skipGenericArguments(source, stream, i);

            } else if (t == TokenStream.TK_OPERATOR && source.charAt(stream.tokenStart[i]) == '=') {

                i = skipToken(stream, i);

                int declNode = tree.addNode(JsSyntaxTree.N_TYPE_ALIAS, nodeStart, 0, parent, name);

                tree.nodeExtra[declNode] = JsSyntaxTree.FLAG_CONST;

                int typeStart = skipWhitespaceAndComments(stream, i);
                i = parseTypeAnnotation(source, stream, tree, typeStart, declNode);
                if (i > typeStart) {
                    tree.nodeTypeAnn[declNode] = cleanTypeAnnotation(source.substring(getOffset(stream, source, typeStart), getOffset(stream, source, i)));
                }

                if (i < stream.length && stream.types[i] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == ';') {
                    i = skipToken(stream, i);
                }

                tree.nodeEnd[declNode] = getOffset(stream, source, i);

                return i;

            } else {

                i = skipToken(stream, i);

            }

        }

        tree.addNode(JsSyntaxTree.N_TYPE_ALIAS, nodeStart, i, parent, name);

        return i;

    }

    private static int parseEnumBody(String source, TokenStream stream, JsSyntaxTree tree, int startIdx, int enumNode) {
        int i = skipToken(stream, startIdx); // skip '{'

        while (i < stream.length) {
            i = skipWhitespaceAndComments(stream, i);
            if (i >= stream.length) break;

            byte t = stream.types[i];
            if (t == TokenStream.TK_PUNCT) {
                char c = source.charAt(stream.tokenStart[i]);
                if (c == '}') {
                    return skipToken(stream, i);
                }
                if (c == ',' || c == ';') {
                    i = skipToken(stream, i);
                    continue;
                }
            }

            if (t == TokenStream.TK_IDENTIFIER || t == TokenStream.TK_STRING || t == TokenStream.TK_KEYWORD) {
                int nodeStart = stream.tokenStart[i];
                String name = getWord(source, stream, i);
                if (name.length() >= 2 && ((name.startsWith("\"") && name.endsWith("\"")) || (name.startsWith("'") && name.endsWith("'")))) {
                    name = name.substring(1, name.length() - 1);
                }
                int propNode = tree.addNode(JsSyntaxTree.N_PROPERTY, nodeStart, 0, enumNode, name);
                i = skipToken(stream, i);

                int next = skipWhitespaceAndComments(stream, i);
                if (next < stream.length && stream.types[next] == TokenStream.TK_OPERATOR && source.charAt(stream.tokenStart[next]) == '=') {
                    i = skipToken(stream, next); // skip '='
                    i = parseExpressionTokens(source, stream, tree, i, propNode, STOP_OBJ_PROP);
                } else {
                    i = next;
                }
                tree.nodeEnd[propNode] = getOffset(stream, source, i);

                int afterProp = skipWhitespaceAndComments(stream, i);
                if (afterProp < stream.length && stream.types[afterProp] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[afterProp]) == ',') {
                    i = skipToken(stream, afterProp);
                } else {
                    i = afterProp;
                }
                continue;
            }

            i = skipToken(stream, i);
        }
        return i;
    }

    private static int parseClassBody(String source, TokenStream stream, JsSyntaxTree tree, int startIdx, int parent) {

        int i = skipToken(stream, startIdx); // skip '{'

        while (i < stream.length) {

            i = skipWhitespaceAndComments(stream, i);

            if (i >= stream.length) break;


            byte t = stream.types[i];

            if (t == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == '}') {

                return skipToken(stream, i);

            }


            i = parseMethodOrProperty(source, stream, tree, i, parent);

        }

        return i;

    }

    private static int parseMethodOrProperty(String source, TokenStream stream, JsSyntaxTree tree, int startIdx, int parent) {

        int i = startIdx;

        int nodeType = JsSyntaxTree.N_METHOD;

        String name = null;

        int nodeStart = stream.tokenStart[i];
        boolean isPrivate = false;
        boolean isStatic = false;

        while (i < stream.length) {

            i = skipWhitespaceAndComments(stream, i);

            if (i >= stream.length) break;

            byte t = stream.types[i];

            if (t == TokenStream.TK_OPERATOR && source.charAt(stream.tokenStart[i]) == '@') {
                i = skipToken(stream, i); // skip '@'
                i = skipWhitespaceAndComments(stream, i);
                if (i < stream.length && (stream.types[i] == TokenStream.TK_IDENTIFIER || stream.types[i] == TokenStream.TK_KEYWORD)) {
                    i = skipToken(stream, i);
                    i = skipWhitespaceAndComments(stream, i);
                    while (i < stream.length && stream.types[i] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == '.') {
                        i = skipToken(stream, i);
                        i = skipWhitespaceAndComments(stream, i);
                        if (i < stream.length && (stream.types[i] == TokenStream.TK_IDENTIFIER || stream.types[i] == TokenStream.TK_KEYWORD)) {
                            i = skipToken(stream, i);
                            i = skipWhitespaceAndComments(stream, i);
                        } else {
                            break;
                        }
                    }
                }
                if (i < stream.length && stream.types[i] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == '(') {
                    i = skipBlockFast(source, stream, i, '(', ')');
                }
                continue;
            }

            if (t == TokenStream.TK_OPERATOR && source.charAt(stream.tokenStart[i]) == '#') {
                isPrivate = true;
                i = skipToken(stream, i);
                continue;
            }

            if (t == TokenStream.TK_IDENTIFIER || t == TokenStream.TK_KEYWORD) {
                if (name != null) {
                    if (!isClassMemberModifierOrDecl(name)) {
                        int propNode = tree.addNode(JsSyntaxTree.N_PROPERTY, nodeStart, 0, parent, name);
                        if (isStatic) tree.nodeExtra[propNode] |= JsSyntaxTree.FLAG_STATIC;
                        tree.nodeEnd[propNode] = stream.tokenStart[i];
                    }
                    return i;
                }

                String word = getWord(source, stream, i);
                if (isPrivate) {
                    word = "#" + word;
                    isPrivate = false;
                }

                if ("get".equals(word) && name == null) {
                    int next = skipWhitespaceAndComments(stream, skipToken(stream, i));
                    if (next < stream.length && stream.types[next] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[next]) == '(') {
                        name = "get";
                    } else {
                        nodeType = JsSyntaxTree.N_GETTER;
                    }
                } else if ("set".equals(word) && name == null) {
                    int next = skipWhitespaceAndComments(stream, skipToken(stream, i));
                    if (next < stream.length && stream.types[next] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[next]) == '(') {
                        name = "set";
                    } else {
                        nodeType = JsSyntaxTree.N_SETTER;
                    }
                } else if (name == null && isClassMemberModifierOrDecl(word)) {
                    int next = skipWhitespaceAndComments(stream, skipToken(stream, i));
                    if (next < stream.length && (stream.types[next] == TokenStream.TK_IDENTIFIER
                            || stream.types[next] == TokenStream.TK_KEYWORD
                            || (stream.types[next] == TokenStream.TK_OPERATOR && (source.charAt(stream.tokenStart[next]) == '*' || source.charAt(stream.tokenStart[next]) == '#')))) {
                        if ("static".equals(word)) {
                            isStatic = true;
                        }
                        // skip modifier / declaration keyword
                    } else {
                        name = word;
                    }
                } else if (name == null) {
                    name = word;
                }
                i = skipToken(stream, i);
            } else if (t == TokenStream.TK_OPERATOR && source.charAt(stream.tokenStart[i]) == '*') {
                i = skipToken(stream, i);
            } else if (t == TokenStream.TK_OPERATOR && source.charAt(stream.tokenStart[i]) == '<') {
                i = skipGenericArguments(source, stream, tree, i, parent);
            } else if (t == TokenStream.TK_OPERATOR && source.charAt(stream.tokenStart[i]) == '=') {
                int propNode = tree.addNode(JsSyntaxTree.N_PROPERTY, nodeStart, 0, parent, name);
                if (isStatic) tree.nodeExtra[propNode] |= JsSyntaxTree.FLAG_STATIC;
                int rhsStart = skipWhitespaceAndComments(stream, skipToken(stream, i));
                int rhsEnd = findExprEnd(source, stream, rhsStart, STOP_STMT);
                String inferredPropType = inferBaseType(source, stream, rhsStart, rhsEnd, tree, null);
                if (inferredPropType != null && tree.nodeTypeAnn[propNode] == null) {
                    tree.nodeTypeAnn[propNode] = inferredPropType;
                }
                i = skipToNextStatement(source, stream, tree, i, propNode);
                tree.nodeEnd[propNode] = getOffset(stream, source, i);
                return i;
            } else if (t == TokenStream.TK_PUNCT) {
                char c = source.charAt(stream.tokenStart[i]);
                if (c == '}') {
                    if (name != null && !isClassMemberModifierOrDecl(name)) {
                        int propNode = tree.addNode(JsSyntaxTree.N_PROPERTY, nodeStart, 0, parent, name);
                        if (isStatic) tree.nodeExtra[propNode] |= JsSyntaxTree.FLAG_STATIC;
                        tree.nodeEnd[propNode] = getOffset(stream, source, i);
                    }
                    return i;
                }
                if (c == '[') {
                    if (name == null) {
                        int close = skipBlockFast(source, stream, i, '[', ']');
                        int next = skipWhitespaceAndComments(stream, close);
                        if (next < stream.length && stream.types[next] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[next]) == ':') {
                            int propNode = tree.addNode(JsSyntaxTree.N_PROPERTY, nodeStart, 0, parent, "{index_signature}");
                            int typeStart = skipWhitespaceAndComments(stream, skipToken(stream, next));
                            i = parseTypeAnnotation(source, stream, tree, typeStart, propNode);
                            if (i > typeStart) {
                                tree.nodeTypeAnn[propNode] = cleanTypeAnnotation(source.substring(getOffset(stream, source, typeStart), getOffset(stream, source, i)));
                            }
                            if (i < stream.length && stream.types[i] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == ';') {
                                i = skipToken(stream, i);
                            }
                            tree.nodeEnd[propNode] = getOffset(stream, source, i);
                            return i;
                        }
                        i = close;
                        name = "{computed}";
                        continue;
                    }
                }
                if (c == '(') {
                    int methodNode = tree.addNode(nodeType, nodeStart, 0, parent, name);
                    if (isStatic) tree.nodeExtra[methodNode] |= JsSyntaxTree.FLAG_STATIC;
                    i = parseParams(source, stream, tree, i, methodNode);
                    while (i < stream.length) {
                        i = skipWhitespaceAndComments(stream, i);
                        if (i >= stream.length) break;
                        if (stream.types[i] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == ':') {
                            int typeStart = skipWhitespaceAndComments(stream, skipToken(stream, i));
                            i = parseTypeAnnotation(source, stream, tree, typeStart, methodNode);
                            if (i > typeStart) {
                                tree.nodeTypeAnn[methodNode] = cleanTypeAnnotation(source.substring(getOffset(stream, source, typeStart), getOffset(stream, source, i)));
                            }
                            continue;
                        }
                        if (stream.types[i] == TokenStream.TK_PUNCT) {
                            char pc = source.charAt(stream.tokenStart[i]);
                            if (pc == '{') {
                                i = parseBlock(source, stream, tree, i, methodNode);
                                break;
                            } else if (pc == ';') {
                                i = skipToken(stream, i);
                                break;
                            } else if (pc == '}') {
                                break;
                            }
                        }
                        if (stream.types[i] == TokenStream.TK_IDENTIFIER || stream.types[i] == TokenStream.TK_KEYWORD ||
                                (stream.types[i] == TokenStream.TK_OPERATOR && (source.charAt(stream.tokenStart[i]) == '#' || source.charAt(stream.tokenStart[i]) == '@'))) {
                            break;
                        }
                        i = skipToken(stream, i);
                    }
                    tree.nodeEnd[methodNode] = getOffset(stream, source, i);
                    return i;
                } else if (c == '=' || c == ';' || c == ':') {
                    int propNode = tree.addNode(JsSyntaxTree.N_PROPERTY, nodeStart, 0, parent, name);
                    if (isStatic) tree.nodeExtra[propNode] |= JsSyntaxTree.FLAG_STATIC;
                    if (c == ':') {
                        int typeStart = skipWhitespaceAndComments(stream, skipToken(stream, i));
                        i = parseTypeAnnotation(source, stream, tree, typeStart, propNode);
                        if (i > typeStart) {
                            tree.nodeTypeAnn[propNode] = cleanTypeAnnotation(source.substring(getOffset(stream, source, typeStart), getOffset(stream, source, i)));
                        }
                    }
                    if (tree.nodeTypeAnn[propNode] == null) {
                        int nextTok = skipWhitespaceAndComments(stream, i);
                        if (nextTok < stream.length && stream.types[nextTok] == TokenStream.TK_OPERATOR && source.charAt(stream.tokenStart[nextTok]) == '=') {
                            int rhsStart = skipWhitespaceAndComments(stream, skipToken(stream, nextTok));
                            int rhsEnd = findExprEnd(source, stream, rhsStart, STOP_STMT);
                            String inferredPropType = inferBaseType(source, stream, rhsStart, rhsEnd, tree, null);
                            if (inferredPropType != null) {
                                tree.nodeTypeAnn[propNode] = inferredPropType;
                            }
                        }
                    }
                    i = skipToNextStatement(source, stream, tree, i, propNode);
                    tree.nodeEnd[propNode] = getOffset(stream, source, i);
                    return i;
                } else {
                    i = skipToken(stream, i);
                }
            } else {
                i = skipToken(stream, i);
            }
        }
        return i;
    }

    private static boolean isClassMemberModifierOrDecl(String word) {
        return "static".equals(word) || "async".equals(word)
                || "public".equals(word) || "private".equals(word) || "protected".equals(word)
                || "readonly".equals(word) || "override".equals(word) || "declare".equals(word)
                || "abstract".equals(word) || "accessor".equals(word)
                || "const".equals(word) || "let".equals(word) || "var".equals(word)
                || "function".equals(word);
    }

    private static int parseVarDecl(String source, TokenStream stream, JsSyntaxTree tree, int startIdx, int parent) {

        int nodeStart = stream.tokenStart[startIdx];

        String kw = getWord(source, stream, startIdx);

        int flag = "var".equals(kw) ? JsSyntaxTree.FLAG_VAR : ("let".equals(kw) ? JsSyntaxTree.FLAG_LET : JsSyntaxTree.FLAG_CONST);


        int i = skipToken(stream, startIdx);


        while (i < stream.length) {

            i = skipWhitespaceAndComments(stream, i);

            if (i >= stream.length) break;


            if (stream.types[i] == TokenStream.TK_PUNCT && (source.charAt(stream.tokenStart[i]) == '{' || source.charAt(stream.tokenStart[i]) == '[')) {

                char open = source.charAt(stream.tokenStart[i]);

                char close = open == '{' ? '}' : ']';

                int bNodeStart = stream.tokenStart[i];

                int declNode = tree.addNode(JsSyntaxTree.N_VAR_DECL, bNodeStart, 0, parent, "{destructure}");

                tree.nodeExtra[declNode] = flag;

                i = parseDestructuredVars(source, stream, tree, i, declNode, flag, open, close, JsSyntaxTree.N_VAR_DECL);

                int nextTok = skipWhitespaceAndComments(stream, i);

                if (nextTok < stream.length && stream.types[nextTok] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[nextTok]) == ':') {
                    int typeStart = skipWhitespaceAndComments(stream, skipToken(stream, nextTok));
                    i = parseTypeAnnotation(source, stream, tree, typeStart, declNode);
                    if (i > typeStart) {
                        tree.nodeTypeAnn[declNode] = cleanTypeAnnotation(source.substring(getOffset(stream, source, typeStart), getOffset(stream, source, i)));
                    }
                    nextTok = skipWhitespaceAndComments(stream, i);
                }

                if (nextTok < stream.length && stream.types[nextTok] == TokenStream.TK_OPERATOR && source.charAt(stream.tokenStart[nextTok]) == '=') {

                    int rhsStart = skipWhitespaceAndComments(stream, skipToken(stream, nextTok));
                    int rhsEnd = findExprEnd(source, stream, rhsStart, STOP_VAR_DECL);
                    String inferredType = inferBaseType(source, stream, rhsStart, rhsEnd, tree, null);
                    if (inferredType != null && tree.nodeTypeAnn[declNode] == null) {
                        tree.nodeTypeAnn[declNode] = inferredType;
                        if (inferredType.startsWith("@REQUIRE:")) {
                            String reqMod = inferredType.substring(9);
                            int cChild = tree.nodeChild[declNode];
                            while (cChild > 0) {
                                if (tree.nodeType[cChild] == JsSyntaxTree.N_VAR_DECL && tree.nodeName[cChild] != null) {
                                    tree.nodeTypeAnn[cChild] = "@REQUIRE_PROP:" + reqMod + ":" + tree.nodeName[cChild];
                                }
                                cChild = tree.nodeSibling[cChild];
                            }
                        }
                    }

                    i = parseExpressionTokens(source, stream, tree, nextTok, declNode, STOP_VAR_DECL);

                } else {

                    i = nextTok;

                }

                tree.nodeEnd[declNode] = getOffset(stream, source, i);

            } else if (stream.types[i] == TokenStream.TK_IDENTIFIER ||
                    (stream.types[i] == TokenStream.TK_KEYWORD && !"var".equals(getWord(source, stream, i)) && !"let".equals(getWord(source, stream, i)) && !"const".equals(getWord(source, stream, i)))) {

                String name = getWord(source, stream, i);

                int declNodeStart = stream.tokenStart[i];

                i = skipToken(stream, i);

                int declNode = tree.addNode(JsSyntaxTree.N_VAR_DECL, declNodeStart, 0, parent, name);

                tree.nodeExtra[declNode] = flag;

                int nextTok = skipWhitespaceAndComments(stream, i);

                if (nextTok < stream.length && stream.types[nextTok] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[nextTok]) == ':') {
                    int typeStart = skipWhitespaceAndComments(stream, skipToken(stream, nextTok));
                    i = parseTypeAnnotation(source, stream, tree, typeStart, declNode);
                    if (i > typeStart) {
                        tree.nodeTypeAnn[declNode] = cleanTypeAnnotation(source.substring(getOffset(stream, source, typeStart), getOffset(stream, source, i)));
                    }
                    nextTok = skipWhitespaceAndComments(stream, i);
                }

                if (nextTok < stream.length && stream.types[nextTok] == TokenStream.TK_OPERATOR && source.charAt(stream.tokenStart[nextTok]) == '=') {

                    int rhsStart = skipWhitespaceAndComments(stream, skipToken(stream, nextTok));
                    int rhsEnd = findExprEnd(source, stream, rhsStart, STOP_VAR_DECL);
                    String inferredType = inferBaseType(source, stream, rhsStart, rhsEnd, tree, null);
                    if (inferredType != null && tree.nodeTypeAnn[declNode] == null) {
                        tree.nodeTypeAnn[declNode] = inferredType;
                    }

                    i = parseExpressionTokens(source, stream, tree, nextTok, declNode, STOP_VAR_DECL);

                } else {

                    i = nextTok;

                }

                tree.nodeEnd[declNode] = getOffset(stream, source, i);

            } else {
                int errTok = i;
                int errStart = stream.tokenStart[i];
                int next = skipToken(stream, i);
                int errEnd = getOffset(stream, source, next);
                String tokStr = (source != null && errStart >= 0 && errEnd <= source.length()) ? source.substring(errStart, errEnd) : "";
                tree.addNode(JsSyntaxTree.N_ERROR, errStart, errEnd, parent, "Syntax error: unexpected token '" + tokStr + "' in declaration");
                if (stream.types[errTok] == TokenStream.TK_PUNCT) {
                    char pc = source.charAt(errStart);
                    if (pc == ';') {
                        i = next;
                        break;
                    } else if (pc == '}') {
                        break;
                    } else if (pc == ',') {
                        i = next;
                        continue;
                    }
                }
                if (stream.types[errTok] == TokenStream.TK_OPERATOR && "=".equals(tokStr)) {
                    i = parseExpressionTokens(source, stream, tree, next, parent, STOP_VAR_DECL);
                    if (i < stream.length && stream.types[i] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == ',') {
                        i = skipToken(stream, i);
                        continue;
                    }
                    break;
                }
                int afterErr = skipWhitespaceAndComments(stream, next);
                if (afterErr >= stream.length || hasNewlineBetween(source, stream, errTok, afterErr)) {
                    i = next;
                    break;
                }
                i = next;
                continue;
            }


            if (i < stream.length && stream.types[i] == TokenStream.TK_PUNCT) {

                char c = source.charAt(stream.tokenStart[i]);

                if (c == ',') {

                    i = skipToken(stream, i);

                    continue;

                } else if (c == ';') {

                    i = skipToken(stream, i);

                    break;

                }

            }

            break;

        }

        return i;

    }

    private static int parseDestructuredVars(String source, TokenStream stream, JsSyntaxTree tree, int startIdx, int parent, int flag, char openChar, char closeChar, int emitType) {
        return parseDestructuredVars(source, stream, tree, startIdx, parent, flag, openChar, closeChar, emitType, "");
    }

    private static int parseDestructuredVars(String source, TokenStream stream, JsSyntaxTree tree, int startIdx, int parent, int flag, char openChar, char closeChar, int emitType, String propPrefix) {

        int i = skipToken(stream, startIdx); // skip '{' or '['

        String propName = null;

        String localName = null;

        int pendingNodeStart = -1;

        boolean inAlias = false;

        boolean isRest = false;

        int elemIndex = 0;

        StringBuilder excludedKeys = new StringBuilder();

        while (i < stream.length) {

            i = skipWhitespaceAndComments(stream, i);

            if (i >= stream.length) break;

            byte t = stream.types[i];

            int off = stream.tokenStart[i];
            if (off + 2 < source.length() && source.charAt(off) == '.' && source.charAt(off + 1) == '.' && source.charAt(off + 2) == '.') {
                int targetOff = off + 3;
                while (i < stream.length && stream.tokenStart[i] < targetOff) {
                    i = skipToken(stream, i);
                }
                isRest = true;
                continue;
            }

            if (t == TokenStream.TK_PUNCT) {

                char c = source.charAt(stream.tokenStart[i]);

                if (c == closeChar) {

                    if (localName != null) {

                        int dNode = tree.addNode(emitType, pendingNodeStart, getOffset(stream, source, skipToken(stream, i)), parent, localName);

                        if (emitType == JsSyntaxTree.N_VAR_DECL) tree.nodeExtra[dNode] = flag;
                        if (isRest) tree.nodeExtra[dNode] |= JsSyntaxTree.FLAG_REST;

                        if (openChar == '{') {
                            if (isRest) {
                                tree.nodeTypeAnn[dNode] = "@DESTRUCTURE_REST:" + excludedKeys;
                            } else {
                                String fullProp = (propPrefix != null && !propPrefix.isEmpty()) ? propPrefix + propName : propName;
                                tree.nodeTypeAnn[dNode] = "@DESTRUCTURE_PROP:" + fullProp;
                                if (excludedKeys.length() > 0) excludedKeys.append(',');
                                excludedKeys.append(propName);
                            }
                        } else if (openChar == '[') {
                            tree.nodeTypeAnn[dNode] = isRest
                                    ? "@ARRAY_REST:" + elemIndex + ":"
                                    : "@ARRAY_DESTRUCTURE:" + elemIndex + ":";
                        }

                    }

                    return skipToken(stream, i);

                } else if (c == '{' || c == '[') {

                    if (c == '[' && openChar == '{' && !inAlias) {

                        i = skipBlockFast(source, stream, i, '[', ']');

                        continue;

                    }

                    char nestedClose = c == '{' ? '}' : ']';

                    String nextPrefix = (openChar == '{' && propName != null)
                            ? ((propPrefix != null && !propPrefix.isEmpty()) ? propPrefix + propName + "." : propName + ".")
                            : propPrefix;

                    propName = null;

                    localName = null;

                    inAlias = false;

                    isRest = false;

                    i = parseDestructuredVars(source, stream, tree, i, parent, flag, c, nestedClose, emitType, nextPrefix);

                    continue;

                } else if (c == ':') {

                    inAlias = true;

                } else if (c == ',') {

                    if (localName != null) {

                        int dNode = tree.addNode(emitType, pendingNodeStart, getOffset(stream, source, skipToken(stream, i)), parent, localName);

                        if (emitType == JsSyntaxTree.N_VAR_DECL) tree.nodeExtra[dNode] = flag;
                        if (isRest) tree.nodeExtra[dNode] |= JsSyntaxTree.FLAG_REST;

                        if (openChar == '{') {
                            if (isRest) {
                                tree.nodeTypeAnn[dNode] = "@DESTRUCTURE_REST:" + excludedKeys;
                            } else {
                                String fullProp = (propPrefix != null && !propPrefix.isEmpty()) ? propPrefix + propName : propName;
                                tree.nodeTypeAnn[dNode] = "@DESTRUCTURE_PROP:" + fullProp;
                                if (excludedKeys.length() > 0) excludedKeys.append(',');
                                excludedKeys.append(propName);
                            }
                        } else if (openChar == '[') {
                            tree.nodeTypeAnn[dNode] = isRest
                                    ? "@ARRAY_REST:" + elemIndex + ":"
                                    : "@ARRAY_DESTRUCTURE:" + elemIndex + ":";
                        }

                        propName = null;

                        localName = null;

                    }

                    if (openChar == '[') elemIndex++;
                    inAlias = false;
                    isRest = false;

                }

            } else if (t == TokenStream.TK_OPERATOR && source.charAt(stream.tokenStart[i]) == '=') {

                int dNode = 0;
                if (localName != null) {

                    dNode = tree.addNode(emitType, pendingNodeStart, getOffset(stream, source, skipToken(stream, i)), parent, localName);

                    if (emitType == JsSyntaxTree.N_VAR_DECL) tree.nodeExtra[dNode] = flag;

                    if (openChar == '{') {
                        String fullProp = (propPrefix != null && !propPrefix.isEmpty()) ? propPrefix + propName : propName;
                        tree.nodeTypeAnn[dNode] = "@DESTRUCTURE_PROP:" + fullProp;
                        if (excludedKeys.length() > 0) excludedKeys.append(',');
                        excludedKeys.append(propName);
                    } else if (openChar == '[') {
                        tree.nodeTypeAnn[dNode] = "@ARRAY_DESTRUCTURE:" + elemIndex + ":";
                    }

                    propName = null;

                    localName = null;

                }

                inAlias = false;
                isRest = false;

                i = skipToken(stream, i);
                int defStart = skipWhitespaceAndComments(stream, i);

                int depth = 0;

                while (i < stream.length) {

                    byte dt = stream.types[i];

                    if (dt == TokenStream.TK_PUNCT) {

                        char dc = source.charAt(stream.tokenStart[i]);

                        if (dc == '{' || dc == '[' || dc == '(') depth++;

                        else if (dc == '}' || dc == ']' || dc == ')') {

                            if (depth == 0) break;

                            depth--;

                        } else if (depth == 0 && dc == ',') {

                            break;

                        }

                    }

                    i = skipToken(stream, i);

                }

                if (dNode > 0 && defStart < i && tree.nodeTypeAnn[dNode] != null) {
                    String defType = inferBaseType(source, stream, defStart, i, tree, null);
                    if (defType != null && !defType.isEmpty() && !"@ANY".equals(defType)) {
                        tree.nodeTypeAnn[dNode] = tree.nodeTypeAnn[dNode] + "|" + defType;
                    }
                }

                continue;

            } else if (t == TokenStream.TK_IDENTIFIER || (t == TokenStream.TK_KEYWORD && !"default".equals(getWord(source, stream, i)))) {

                String word = getWord(source, stream, i);

                if (inAlias) {

                    localName = word;

                    inAlias = false;

                } else {

                    propName = word;

                    localName = word;

                    pendingNodeStart = stream.tokenStart[i];

                }

            }

            i = skipToken(stream, i);

        }

        return i;

    }

    private static int emitErrorAndSync(String source, TokenStream stream, JsSyntaxTree tree, int startIdx, int parent) {
        int errStart = stream.tokenStart[startIdx];
        int i = skipToken(stream, startIdx);
        tree.addNode(JsSyntaxTree.N_ERROR, errStart, getOffset(stream, source, i), parent, null);

        while (i < stream.length) {
            byte t = stream.types[i];
            if (t == TokenStream.TK_PUNCT) {
                char c = source.charAt(stream.tokenStart[i]);
                if (c == ';' || c == '}') {
                    break;
                }
            } else if (t == TokenStream.TK_WHITESPACE || t == TokenStream.TK_COMMENT) {
                int wsStart = stream.tokenStart[i];
                int nextI = skipToken(stream, i);
                int wsEnd = getOffset(stream, source, nextI);
                boolean hasNewline = false;
                for (int k = wsStart; k < wsEnd; k++) {
                    if (source.charAt(k) == '\n') {
                        hasNewline = true;
                        break;
                    }
                }
                if (hasNewline) {
                    break;
                }
            }
            i = skipToken(stream, i);
        }
        return i;
    }

    private static int skipToNextStatement(String source, TokenStream stream, JsSyntaxTree tree, int i, int parent) {

        return parseExpressionTokens(source, stream, tree, i, parent, STOP_STMT);

    }


    private static int findExprEnd(String source, TokenStream stream, int startTok, int stopCond) {
        int i = startTok;
        int depth = 0;
        while (i < stream.length) {
            byte t = stream.types[i];
            if (t == TokenStream.TK_PUNCT) {
                char c = source.charAt(stream.tokenStart[i]);
                if (c == '(' || c == '[' || c == '{') {
                    depth++;
                } else if (c == ')' || c == ']' || c == '}') {
                    if (depth <= 0) return i;
                    depth--;
                } else if (c == ',' && depth <= 0 && (stopCond == STOP_VAR_DECL || stopCond == STOP_OBJ_PROP || stopCond == STOP_PARAM)) {
                    return i;
                } else if (c == ';' && depth <= 0) {
                    return i;
                }
            }
            int next = skipToken(stream, i);
            if (depth <= 0 && (stopCond == STOP_STMT || stopCond == STOP_VAR_DECL)) {
                int nextWs = skipWhitespaceAndComments(stream, next);
                if (nextWs < stream.length && hasNewlineBetween(source, stream, i, nextWs)) {
                    if (isTopLevelKeyword(source, stream, nextWs) || canTriggerAsiBefore(source, stream, i, nextWs)) {
                        return i;
                    }
                }
            }
            i = next;
        }
        return i;
    }

    private static String inferBaseType(String source, TokenStream stream, int startTok, int endTok, JsSyntaxTree tree, ScopeTree scopeTree) {
        return JsTypeInference.inferFromTokens(source, stream, startTok, endTok, tree, scopeTree);
    }

    private static String inferBaseType(String source, TokenStream stream, int tokIdx) {
        int i = skipToken(stream, tokIdx);
        i = skipWhitespaceAndComments(stream, i);
        return JsTypeInference.inferFromTokens(source, stream, i, stream.length, null, null);
    }

    private static void convertObjectLiteralToParams(JsSyntaxTree tree, int nodeId) {
        if (tree.nodeType[nodeId] == JsSyntaxTree.N_OBJECT_LITERAL) {
            tree.nodeType[nodeId] = JsSyntaxTree.N_PARAM;
            tree.nodeName[nodeId] = "{destructure}";
            int child = tree.nodeChild[nodeId];
            while (child > 0 && child < tree.nodeCount) {
                if (tree.nodeType[child] == JsSyntaxTree.N_PROPERTY && tree.nodeName[child] != null) {
                    String propName = tree.nodeName[child];
                    int valChild = tree.nodeChild[child];
                    if (valChild > 0 && valChild < tree.nodeCount && tree.nodeType[valChild] == JsSyntaxTree.N_IDENTIFIER) {
                        tree.nodeType[valChild] = JsSyntaxTree.N_PARAM;
                        tree.nodeParent[valChild] = nodeId;
                        tree.nodeTypeAnn[valChild] = "@DESTRUCTURE_PROP:" + propName;
                    } else {
                        tree.nodeType[child] = JsSyntaxTree.N_PARAM;
                        tree.nodeTypeAnn[child] = "@DESTRUCTURE_PROP:" + propName;
                    }
                } else if (tree.nodeType[child] == JsSyntaxTree.N_IDENTIFIER && tree.nodeName[child] != null) {
                    tree.nodeType[child] = JsSyntaxTree.N_PARAM;
                    tree.nodeTypeAnn[child] = "@DESTRUCTURE_PROP:" + tree.nodeName[child];
                } else {
                    convertObjectLiteralToParams(tree, child);
                }
                child = tree.nodeSibling[child];
            }
            return;
        }
        if ((tree.nodeType[nodeId] == JsSyntaxTree.N_STATEMENT || tree.nodeType[nodeId] == JsSyntaxTree.N_IDENTIFIER) && tree.nodeName[nodeId] != null) {
            tree.nodeType[nodeId] = JsSyntaxTree.N_PARAM;
            return;
        } else if (tree.nodeType[nodeId] == JsSyntaxTree.N_PROPERTY && tree.nodeName[nodeId] != null) {
            int child = tree.nodeChild[nodeId];
            if (child != 0 && tree.nodeType[child] == JsSyntaxTree.N_IDENTIFIER) {
                tree.nodeType[child] = JsSyntaxTree.N_PARAM;
                return;
            } else if (child == 0) {
                tree.nodeType[nodeId] = JsSyntaxTree.N_PARAM;
                return;
            }
        }

        int child = tree.nodeChild[nodeId];
        while (child != 0) {
            convertObjectLiteralToParams(tree, child);
            child = tree.nodeSibling[child];
        }
    }

    private static boolean isArrayIterationMethod(String method) {
        return "forEach".equals(method) || "map".equals(method) || "filter".equals(method)
                || "find".equals(method) || "findIndex".equals(method) || "findLast".equals(method)
                || "findLastIndex".equals(method) || "some".equals(method) || "every".equals(method)
                || "flatMap".equals(method) || "reduce".equals(method) || "reduceRight".equals(method)
                || "sort".equals(method) || "toSorted".equals(method);
    }

    private static int skipWsAndCommentsBack(TokenStream stream, int idx) {
        while (idx >= 0 && (stream.types[idx] == TokenStream.TK_WHITESPACE || stream.types[idx] == TokenStream.TK_COMMENT)) {
            idx--;
        }
        return idx;
    }

    private static String extractFullReceiverBeforeDot(String source, TokenStream stream, int dotTok) {
        int endTok = skipWsAndCommentsBack(stream, dotTok - 1);
        if (endTok < 0) return null;
        int endOffset = getOffset(stream, source, endTok);
        int cur = endTok;
        while (cur >= 0) {
            byte t = stream.types[cur];
            if (t == TokenStream.TK_PUNCT) {
                char c = source.charAt(stream.tokenStart[cur]);
                if (c == ')' || c == ']') {
                    char open = (c == ')') ? '(' : '[';
                    int depth = 0;
                    while (cur >= 0) {
                        if (stream.types[cur] == TokenStream.TK_PUNCT) {
                            char pc = source.charAt(stream.tokenStart[cur]);
                            if (pc == c) depth++;
                            else if (pc == open) {
                                depth--;
                                if (depth == 0) {
                                    cur = skipWsAndCommentsBack(stream, cur - 1);
                                    break;
                                }
                            }
                        }
                        cur--;
                    }
                    continue;
                }
                if (c == '.') {
                    cur = skipWsAndCommentsBack(stream, cur - 1);
                    continue;
                }
                break;
            } else if (t == TokenStream.TK_IDENTIFIER || t == TokenStream.TK_KEYWORD) {
                String w = getWord(source, stream, cur);
                if ("return".equals(w) || "const".equals(w) || "let".equals(w) || "var".equals(w)
                        || "await".equals(w) || "typeof".equals(w) || "void".equals(w)) {
                    break;
                }
                int prev = skipWsAndCommentsBack(stream, cur - 1);
                if (prev >= 0 && stream.types[prev] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[prev]) == '.') {
                    cur = skipWsAndCommentsBack(stream, prev - 1);
                    continue;
                }
                if (prev >= 0 && stream.types[prev] == TokenStream.TK_KEYWORD && "new".equals(getWord(source, stream, prev))) {
                    cur = prev;
                }
                int startOffset = stream.tokenStart[cur];
                return source.substring(startOffset, endOffset).trim();
            } else {
                break;
            }
        }
        int startTok = cur + 1;
        while (startTok <= endTok && (stream.types[startTok] == TokenStream.TK_WHITESPACE || stream.types[startTok] == TokenStream.TK_COMMENT)) {
            startTok++;
        }
        if (startTok <= endTok) {
            int startOffset = stream.tokenStart[startTok];
            if (startOffset < endOffset) {
                return source.substring(startOffset, endOffset).trim();
            }
        }
        return null;
    }

    private static void inferCallbackParameters(String source, TokenStream stream, JsSyntaxTree tree, int funcOrArrowNode, int firstParamStartOffset) {
        String cbTagPrefix = null;
        String fixedType = null;

        // Strategy 1: Check AST ancestor nodes for enclosing N_CALL_EXPR
        int callNode = 0;
        int anc = tree.nodeParent[funcOrArrowNode];
        while (anc > 0 && anc < tree.nodeCount) {
            if (tree.nodeType[anc] == JsSyntaxTree.N_CALL_EXPR) {
                callNode = anc;
                break;
            }
            anc = tree.nodeParent[anc];
        }
        if (callNode > 0 && tree.nodeName[callNode] != null) {
            String fullName = tree.nodeName[callNode];
            int lastDot = fullName.lastIndexOf('.');
            if (lastDot > 0) {
                String recName = fullName.substring(0, lastDot).trim();
                String methodName = fullName.substring(lastDot + 1).trim();
                if (isArrayIterationMethod(methodName)) {
                    cbTagPrefix = methodName + ":" + recName;
                } else if ("addEventListener".equals(methodName) || "on".equals(methodName) || "addListener".equals(methodName)) {
                    fixedType = "@DOM_EVENT";
                } else if ("then".equals(methodName)) {
                    if ("fetch".equals(recName) || recName.endsWith(".fetch") || recName.matches(".*\\bfetch\\s*\\([^)]*\\)$")) {
                        fixedType = "@RESPONSE";
                    } else {
                        cbTagPrefix = "then:" + recName;
                    }
                } else if ("catch".equals(methodName)) {
                    fixedType = "@ERROR";
                }
            } else if ("addEventListener".equals(fullName) || "on".equals(fullName)) {
                fixedType = "@DOM_EVENT";
            }
        }

        // Strategy 2: Backward token scan (handles unclosed calls while typing)
        if (cbTagPrefix == null && fixedType == null && stream != null && stream.length > 0) {
            int startOffset = firstParamStartOffset > 0 ? firstParamStartOffset : tree.nodeStart[funcOrArrowNode];
            if (startOffset > 0) {
                int tok = 0;
                int low = 0, high = stream.length - 1;
                while (low <= high) {
                    int mid = (low + high) >>> 1;
                    if (stream.tokenStart[mid] < startOffset) {
                        tok = mid;
                        low = mid + 1;
                    } else {
                        high = mid - 1;
                    }
                }
                int cur = skipWsAndCommentsBack(stream, tok);
                while (cur >= 0 && stream.types[cur] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[cur]) == ')') {
                    int pDepth = 0;
                    while (cur >= 0) {
                        if (stream.types[cur] == TokenStream.TK_PUNCT) {
                            char c = source.charAt(stream.tokenStart[cur]);
                            if (c == ')') pDepth++;
                            else if (c == '(') {
                                pDepth--;
                                if (pDepth <= 0) {
                                    cur--;
                                    break;
                                }
                            }
                        }
                        cur--;
                    }
                    cur = skipWsAndCommentsBack(stream, cur);
                }
                while (cur >= 0 && stream.types[cur] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[cur]) == '(') {
                    cur = skipWsAndCommentsBack(stream, cur - 1);
                }
                if (cur >= 0 && (stream.types[cur] == TokenStream.TK_IDENTIFIER || stream.types[cur] == TokenStream.TK_KEYWORD)) {
                    String methodName = getWord(source, stream, cur);
                    int dotTok = skipWsAndCommentsBack(stream, cur - 1);
                    boolean hasDot = dotTok >= 0 && stream.types[dotTok] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[dotTok]) == '.';
                    if (isArrayIterationMethod(methodName) && hasDot) {
                        String recExpr = extractFullReceiverBeforeDot(source, stream, dotTok);
                        if (recExpr != null && !recExpr.isEmpty()) {
                            cbTagPrefix = methodName + ":" + recExpr;
                        }
                    } else if ("addEventListener".equals(methodName) || "on".equals(methodName) || "addListener".equals(methodName)) {
                        fixedType = "@DOM_EVENT";
                    } else if ("catch".equals(methodName) && hasDot) {
                        fixedType = "@ERROR";
                    } else if ("then".equals(methodName) && hasDot) {
                        String recExpr = extractFullReceiverBeforeDot(source, stream, dotTok);
                        if (recExpr != null && !recExpr.isEmpty()) {
                            if ("fetch".equals(recExpr) || recExpr.endsWith(".fetch") || recExpr.matches(".*\\bfetch\\s*\\([^)]*\\)$")) {
                                fixedType = "@RESPONSE";
                            } else {
                                cbTagPrefix = "then:" + recExpr;
                            }
                        }
                    }
                }
            }
        }

        if (cbTagPrefix != null || fixedType != null) {
            int p = tree.nodeChild[funcOrArrowNode];
            int pIdx = 0;
            while (p > 0 && p < tree.nodeCount) {
                if (tree.nodeType[p] == JsSyntaxTree.N_PARAM) {
                    if (tree.nodeTypeAnn[p] == null) {
                        if (fixedType != null) {
                            if (pIdx == 0) tree.nodeTypeAnn[p] = fixedType;
                        } else {
                            tree.nodeTypeAnn[p] = "@CB_PARAM:" + pIdx + ":" + cbTagPrefix;
                        }
                    }
                    pIdx++;
                }
                p = tree.nodeSibling[p];
            }
        }
    }


    private static int parseExpressionTokens(String source, TokenStream stream, JsSyntaxTree tree, int i, int parent, int stopCond) {

        int depth = 0;

        int initialLastChild = tree.nodeLastChild[parent];


        while (i < stream.length) {
            byte t = stream.types[i];
            if (t == TokenStream.TK_NONE) break; // End of tokenized region

            if (t == TokenStream.TK_OPERATOR && source.charAt(stream.tokenStart[i]) == '=' && stream.tokenStart[i] + 1 < source.length() && source.charAt(stream.tokenStart[i] + 1) == '>') {

                int arrowNode = tree.addNode(JsSyntaxTree.N_ARROW_FUNC, stream.tokenStart[i], 0, parent, null);

                // Detect return type annotation between closing ')' and '=>'
                int colonOffset = Integer.MAX_VALUE;
                int scan = i - 1;
                int bDepth = 0, kDepth = 0, pDepth = 0;
                int parenCloseTok = -1;
                while (scan >= 0) {
                    byte st = stream.types[scan];
                    if (st != TokenStream.TK_WHITESPACE && st != TokenStream.TK_COMMENT) {
                        if (st == TokenStream.TK_PUNCT || st == TokenStream.TK_OPERATOR) {
                            char sc = source.charAt(stream.tokenStart[scan]);
                            if (sc == '}') bDepth++;
                            else if (sc == '{') bDepth--;
                            else if (sc == ']') kDepth++;
                            else if (sc == '[') kDepth--;
                            else if (sc == ')') {
                                if (bDepth == 0 && kDepth == 0) {
                                    parenCloseTok = scan;
                                    break;
                                }
                                pDepth++;
                            } else if (sc == '(') {
                                pDepth--;
                            }
                        }
                    }
                    scan--;
                }

                if (parenCloseTok != -1) {
                    int afterParen = skipWhitespaceAndComments(stream, skipToken(stream, parenCloseTok));
                    if (afterParen < i && stream.types[afterParen] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[afterParen]) == ':') {
                        colonOffset = stream.tokenStart[afterParen];
                        int retStart = skipWhitespaceAndComments(stream, skipToken(stream, afterParen));
                        if (retStart < i) {
                            int rStartOffset = stream.tokenStart[retStart];
                            int rEndOffset = stream.tokenStart[i];
                            tree.nodeTypeAnn[arrowNode] = cleanTypeAnnotation(source.substring(rStartOffset, rEndOffset));
                        }
                    }
                }

                int firstExprChild = (initialLastChild == 0) ? tree.nodeChild[parent] : tree.nodeSibling[initialLastChild];

                if (firstExprChild > 0 && firstExprChild < tree.nodeCount && firstExprChild != arrowNode) {
                    int prev = firstExprChild;
                    int loopPrev = 0;
                    while (prev > 0 && prev < tree.nodeCount && tree.nodeSibling[prev] > 0 && tree.nodeSibling[prev] < tree.nodeCount && tree.nodeSibling[prev] != arrowNode && ++loopPrev <= tree.nodeCount) {
                        prev = tree.nodeSibling[prev];
                    }

                    if (initialLastChild == 0) {
                        tree.nodeChild[parent] = arrowNode;
                    } else if (initialLastChild < tree.nodeCount) {
                        tree.nodeSibling[initialLastChild] = arrowNode;
                    }

                    tree.nodeChild[arrowNode] = firstExprChild;
                    tree.nodeLastChild[arrowNode] = prev;
                    if (prev > 0 && prev < tree.nodeCount) {
                        tree.nodeSibling[prev] = 0;
                    }
                    tree.nodeStart[arrowNode] = tree.nodeStart[firstExprChild];

                    int curr = firstExprChild;
                    int lastParam = 0;
                    int loopCurr = 0;
                    while (curr > 0 && curr < tree.nodeCount && ++loopCurr <= tree.nodeCount) {

                        int next = tree.nodeSibling[curr];

                        tree.nodeParent[curr] = arrowNode;

                        if (tree.nodeStart[curr] >= colonOffset) {
                            // Part of return type annotation, convert to type reference instead of param
                            if (tree.nodeType[curr] == JsSyntaxTree.N_IDENTIFIER) {
                                tree.nodeType[curr] = JsSyntaxTree.N_TYPE_REF;
                            }
                            curr = next;
                            continue;
                        }

                        boolean isDefaultValue = false;

                        if (lastParam != 0) {

                            for (int p = tree.nodeEnd[lastParam]; p < tree.nodeStart[curr]; p++) {

                                char c = source.charAt(p);

                                if (c == ',') break;

                                if (c == '=') {
                                    isDefaultValue = true;
                                    break;
                                }

                            }

                        }


                        if (isDefaultValue) {
                            if (lastParam > 0 && lastParam < tree.nodeCount) {
                                tree.nodeExtra[lastParam] |= JsSyntaxTree.FLAG_DEFAULT;
                            }
                            tree.nodeSibling[lastParam] = next;

                            tree.nodeParent[curr] = lastParam;

                            tree.nodeChild[lastParam] = curr;

                            tree.nodeSibling[curr] = 0;

                        } else {
                            if (tree.nodeType[curr] == JsSyntaxTree.N_IDENTIFIER) {
                                tree.nodeType[curr] = JsSyntaxTree.N_PARAM;
                            } else if (tree.nodeType[curr] == JsSyntaxTree.N_STATEMENT || tree.nodeType[curr] == JsSyntaxTree.N_OBJECT_LITERAL) {
                                convertObjectLiteralToParams(tree, curr);
                            }

                            // Detect rest parameter (...args) preceding this arrow param
                            int scanStart = lastParam > 0 ? tree.nodeEnd[lastParam] : 0;
                            int rp = tree.nodeStart[curr] - 1;
                            while (rp >= scanStart && Character.isWhitespace(source.charAt(rp))) {
                                rp--;
                            }
                            if (rp >= scanStart + 2 && source.charAt(rp) == '.' && source.charAt(rp - 1) == '.' && source.charAt(rp - 2) == '.') {
                                tree.nodeExtra[curr] |= JsSyntaxTree.FLAG_REST;
                            } else if (tree.nodeName[curr] != null && tree.nodeName[curr].startsWith("...")) {
                                tree.nodeExtra[curr] |= JsSyntaxTree.FLAG_REST;
                            }

                            int arrowStart = stream.tokenStart[i];
                            int scanEnd = (next > 0 && next < tree.nodeCount) ? tree.nodeStart[next] : Math.min(arrowStart, colonOffset);
                            scanEnd = Math.min(scanEnd, source.length());
                            for (int p = tree.nodeEnd[curr]; p < scanEnd; p++) {
                                char c = source.charAt(p);
                                if (c == ',') break;
                                if (c == '=') {
                                    if (p + 1 < source.length() && source.charAt(p + 1) == '>')
                                        continue;
                                    tree.nodeExtra[curr] |= JsSyntaxTree.FLAG_DEFAULT;
                                    break;
                                }
                            }

                            lastParam = curr;
                        }

                        curr = next;

                    }

                    inferCallbackParameters(source, stream, tree, arrowNode, tree.nodeStart[arrowNode]);

                }


                i = skipToken(stream, i); // skip '=>' (both chars share same tokenStart)

                i = skipWhitespaceAndComments(stream, i);

                if (i < stream.length && stream.types[i] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == '{') {

                    i = parseBlock(source, stream, tree, i, arrowNode);
                    tree.nodeEnd[arrowNode] = getOffset(stream, source, i);

                } else {

                    i = parseExpressionTokens(source, stream, tree, i, arrowNode, stopCond);
                    tree.nodeEnd[arrowNode] = getOffset(stream, source, i);
                    return i;

                }

                continue;

            }


            if (t == TokenStream.TK_IDENTIFIER || (t == TokenStream.TK_KEYWORD && ("this".equals(getWord(source, stream, i)) || "super".equals(getWord(source, stream, i))))) {

                int startId = i;

                int curr = skipToken(stream, i);

                String name = getWord(source, stream, i);

                boolean isMember = false;


                while (curr < stream.length) {

                    int next = skipWhitespaceAndComments(stream, curr);

                    if (next < stream.length && stream.types[next] == TokenStream.TK_OPERATOR && source.charAt(stream.tokenStart[next]) == '!') {
                        int afterBang = skipWhitespaceAndComments(stream, skipToken(stream, next));
                        if (afterBang < stream.length && stream.types[afterBang] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[afterBang]) == '.') {
                            next = afterBang;
                        }
                    }

                    if (next < stream.length && stream.types[next] == TokenStream.TK_PUNCT &&
                            (source.charAt(stream.tokenStart[next]) == '.' ||
                                    (source.charAt(stream.tokenStart[next]) == '?' && stream.tokenStart[next] + 1 < source.length() && source.charAt(stream.tokenStart[next] + 1) == '.'))) {

                        int afterDot = skipWhitespaceAndComments(stream, skipToken(stream, next));

                        if (afterDot < stream.length && (stream.types[afterDot] == TokenStream.TK_IDENTIFIER || stream.types[afterDot] == TokenStream.TK_KEYWORD)) {

                            isMember = true;

                            name += "." + getWord(source, stream, afterDot);

                            curr = skipToken(stream, afterDot);

                        } else {

                            break;

                        }

                    } else {

                        break;

                    }

                }


                int nextAfterChain = skipWhitespaceAndComments(stream, curr);

                // Allow optional call `fn?.(args)` and generic call `fn<T>(args)`
                if (nextAfterChain < stream.length && stream.types[nextAfterChain] == TokenStream.TK_PUNCT
                        && source.charAt(stream.tokenStart[nextAfterChain]) == '?'
                        && stream.tokenStart[nextAfterChain] + 1 < source.length()
                        && source.charAt(stream.tokenStart[nextAfterChain] + 1) == '.') {
                    int afterOpt = skipWhitespaceAndComments(stream, skipToken(stream, nextAfterChain));
                    if (afterOpt < stream.length && stream.types[afterOpt] == TokenStream.TK_PUNCT
                            && source.charAt(stream.tokenStart[afterOpt]) == '(') {
                        nextAfterChain = afterOpt;
                    }
                } else if (nextAfterChain < stream.length && stream.types[nextAfterChain] == TokenStream.TK_OPERATOR
                        && source.charAt(stream.tokenStart[nextAfterChain]) == '<') {
                    int gIdx = nextAfterChain;
                    int gDepth = 0;
                    boolean validGeneric = false;
                    while (gIdx < stream.length) {
                        byte gt = stream.types[gIdx];
                        if (gt == TokenStream.TK_PUNCT) {
                            char gc = source.charAt(stream.tokenStart[gIdx]);
                            if (gc == ';' || gc == '{' || gc == '}') break;
                        }
                        if (gt == TokenStream.TK_OPERATOR) {
                            int gStart = stream.tokenStart[gIdx];
                            int gEnd = (gIdx + 1 < stream.length) ? stream.tokenStart[gIdx + 1] : source.length();
                            for (int k = gStart; k < gEnd && k < source.length(); k++) {
                                char gc = source.charAt(k);
                                if (gc == '<') gDepth++;
                                else if (gc == '>') gDepth--;
                            }
                            if (gDepth <= 0) {
                                int afterGt = skipWhitespaceAndComments(stream, skipToken(stream, gIdx));
                                if (afterGt < stream.length && stream.types[afterGt] == TokenStream.TK_PUNCT
                                        && source.charAt(stream.tokenStart[afterGt]) == '(') {
                                    nextAfterChain = afterGt;
                                    validGeneric = true;
                                }
                                break;
                            }
                        }
                        gIdx = skipToken(stream, gIdx);
                    }
                    if (!validGeneric) {
                        nextAfterChain = skipWhitespaceAndComments(stream, curr);
                    }
                }

                if (nextAfterChain < stream.length && stream.types[nextAfterChain] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[nextAfterChain]) == '(') {
                    String fullCallName = name;
                    int callStartOffset = stream.tokenStart[startId];
                    int prevNonWs = startId - 1;
                    while (prevNonWs >= 0 && (stream.types[prevNonWs] == TokenStream.TK_WHITESPACE || stream.types[prevNonWs] == TokenStream.TK_COMMENT)) {
                        prevNonWs--;
                    }
                    boolean hasNewPrefix = prevNonWs >= 0 && stream.types[prevNonWs] == TokenStream.TK_KEYWORD
                            && "new".equals(getWord(source, stream, prevNonWs));
                    if (hasNewPrefix) {
                        fullCallName = "new " + name;
                    }

                    int callNode = tree.addNode(JsSyntaxTree.N_CALL_EXPR, callStartOffset, 0, parent, name);
                    curr = parseArguments(source, stream, tree, nextAfterChain, callNode);
                    tree.nodeEnd[callNode] = getOffset(stream, source, curr);

                    // Preserve chained receiver calls like `new Api('url').fetch()`, `getApi().fetch()`, `api.getClient().fetch()`
                    while (curr < stream.length) {
                        int dotTok = skipWhitespaceAndComments(stream, curr);
                        if (dotTok >= stream.length || stream.types[dotTok] != TokenStream.TK_PUNCT
                                || source.charAt(stream.tokenStart[dotTok]) != '.') {
                            break;
                        }
                        int mTok = skipWhitespaceAndComments(stream, skipToken(stream, dotTok));
                        if (mTok >= stream.length || (stream.types[mTok] != TokenStream.TK_IDENTIFIER && stream.types[mTok] != TokenStream.TK_KEYWORD)) {
                            break;
                        }
                        String chainedMember = getWord(source, stream, mTok);
                        int afterMember = skipWhitespaceAndComments(stream, skipToken(stream, mTok));
                        if (afterMember < stream.length && stream.types[afterMember] == TokenStream.TK_PUNCT
                                && source.charAt(stream.tokenStart[afterMember]) == '(') {
                            String recvText = source.substring(hasNewPrefix ? stream.tokenStart[prevNonWs] : callStartOffset,
                                    getOffset(stream, source, curr)).trim();
                            String chainedCallName = recvText + "." + chainedMember;
                            int chainedStart = hasNewPrefix ? stream.tokenStart[prevNonWs] : callStartOffset;
                            int chainedNode = tree.addNode(JsSyntaxTree.N_CALL_EXPR, chainedStart, 0, parent, chainedCallName);
                            curr = parseArguments(source, stream, tree, afterMember, chainedNode);
                            tree.nodeEnd[chainedNode] = getOffset(stream, source, curr);
                            fullCallName = chainedCallName;
                        } else {
                            curr = skipToken(stream, mTok);
                        }
                    }

                    i = curr;

                    continue;

                } else {

                    if (isMember) {

                        tree.addNode(JsSyntaxTree.N_MEMBER_EXPR, stream.tokenStart[startId], getOffset(stream, source, curr), parent, name);

                    } else if ("as".equals(name)) {
                        int nextAs = skipWhitespaceAndComments(stream, curr);
                        if (nextAs < stream.length && (stream.types[nextAs] == TokenStream.TK_IDENTIFIER || stream.types[nextAs] == TokenStream.TK_KEYWORD)) {
                            String firstWord = getWord(source, stream, nextAs);
                            int typeEnd = skipToken(stream, nextAs);
                            int afterFirst = skipWhitespaceAndComments(stream, typeEnd);
                            if (afterFirst < stream.length) {
                                char ac = source.charAt(stream.tokenStart[afterFirst]);
                                if (ac == '[' || ac == '<' || ac == '|' || ac == '&') {
                                    typeEnd = parseTypeAnnotation(source, stream, tree, nextAs, parent);
                                    String fullType = cleanTypeAnnotation(source.substring(stream.tokenStart[nextAs], getOffset(stream, source, typeEnd)));
                                    tree.addNode(JsSyntaxTree.N_TYPE_REF, stream.tokenStart[nextAs], getOffset(stream, source, typeEnd), parent, fullType);
                                    curr = typeEnd;
                                    i = curr;
                                    continue;
                                }
                            }
                            tree.addNode(JsSyntaxTree.N_TYPE_REF, stream.tokenStart[nextAs], getOffset(stream, source, typeEnd), parent, firstWord);
                            curr = typeEnd;
                        } else {
                            tree.addNode(JsSyntaxTree.N_IDENTIFIER, stream.tokenStart[startId], getOffset(stream, source, curr), parent, name);
                        }

                    } else {

                        int idNode = tree.addNode(JsSyntaxTree.N_IDENTIFIER, stream.tokenStart[startId], getOffset(stream, source, curr), parent, name);
                        if (depth > 0) {
                            int nextColon = skipWhitespaceAndComments(stream, curr);
                            if (nextColon < stream.length && stream.types[nextColon] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[nextColon]) == ':') {
                                int typeStart = skipWhitespaceAndComments(stream, skipToken(stream, nextColon));
                                int typeEnd = parseTypeAnnotation(source, stream, tree, typeStart, idNode);
                                if (typeEnd > typeStart) {
                                    tree.nodeTypeAnn[idNode] = cleanTypeAnnotation(source.substring(getOffset(stream, source, typeStart), getOffset(stream, source, typeEnd)));
                                    curr = typeEnd;
                                }
                            }
                        }

                    }

                    i = curr;

                    continue;

                }

            } else if (t == TokenStream.TK_KEYWORD && ("let".equals(getWord(source, stream, i)) || "const".equals(getWord(source, stream, i)) || "var".equals(getWord(source, stream, i)))) {

                i = parseVarDecl(source, stream, tree, i, parent);

                continue;

            } else if (t == TokenStream.TK_KEYWORD && "function".equals(getWord(source, stream, i))) {

                i = parseFunction(source, stream, tree, i, parent);

                continue;

            } else if (t == TokenStream.TK_KEYWORD && "class".equals(getWord(source, stream, i))) {

                i = parseClass(source, stream, tree, i, parent);

                continue;

            }


            if (t == TokenStream.TK_PUNCT) {

                char c = source.charAt(stream.tokenStart[i]);

                if (c == '{') {

                    if (isObjectLiteralStart(source, stream, i)) {

                        i = parseObjectLiteral(source, stream, tree, i, parent);

                    } else {

                        i = parseBlock(source, stream, tree, i, parent);

                    }

                    continue;

                } else if (c == '}') {

                    if (depth <= 0 && (stopCond == STOP_STMT || stopCond == STOP_VAR_DECL || stopCond == STOP_OBJ_PROP))
                        return i;

                } else if (c == '(' || c == '[') {

                    depth++;

                } else if (c == ')' || c == ']') {

                    depth--;

                    if (c == ')' && depth < 0 && (stopCond == STOP_PARAM || stopCond == STOP_PAREN)) {

                        return i;

                    }

                } else if (c == ',' && depth <= 0 && (stopCond == STOP_PARAM || stopCond == STOP_VAR_DECL || stopCond == STOP_OBJ_PROP)) {

                    return i;

                } else if (c == ';' && depth <= 0 && (stopCond == STOP_STMT || stopCond == STOP_VAR_DECL || stopCond == STOP_OBJ_PROP)) {

                    return skipToken(stream, i);

                }

            }


            int nextTok = skipToken(stream, i);


            if (depth <= 0 && (stopCond == STOP_STMT || stopCond == STOP_VAR_DECL)) {

                int next = skipWhitespaceAndComments(stream, nextTok);

                if (next < stream.length && hasNewlineBetween(source, stream, i, next)) {

                    if (isTopLevelKeyword(source, stream, next) || canTriggerAsiBefore(source, stream, i, next)) {

                        return nextTok;

                    }

                }

            }

            i = nextTok;

        }

        return i;

    }


    private static int parseArguments(String source, TokenStream stream, JsSyntaxTree tree, int startIdx, int callNode) {

        int i = skipToken(stream, startIdx); // skip '('

        while (i < stream.length) {
            int prevI = i;

            i = skipWhitespaceAndComments(stream, i);

            if (i >= stream.length) break;


            if (stream.types[i] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == ')') {

                i = skipToken(stream, i);

                break;

            }


            int argStartOff = stream.tokenStart[i];
            boolean isSpreadArg = argStartOff + 2 < source.length()
                    && source.charAt(argStartOff) == '.'
                    && source.charAt(argStartOff + 1) == '.'
                    && source.charAt(argStartOff + 2) == '.';
            int paramNode = (tree.nodeCount < JsSyntaxTree.MAX_NODES)
                    ? tree.addNode(JsSyntaxTree.N_PARAM, argStartOff, 0, callNode, null)
                    : 0;
            if (paramNode > 0 && isSpreadArg) {
                tree.nodeExtra[paramNode] |= JsSyntaxTree.FLAG_REST;
            }

            i = parseExpressionTokens(source, stream, tree, i, paramNode > 0 ? paramNode : callNode, STOP_PARAM);

            if (paramNode > 0) {
                tree.nodeEnd[paramNode] = getOffset(stream, source, i);
            }


            if (i < stream.length && stream.types[i] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == ',') {

                i = skipToken(stream, i);

            } else if (i < stream.length && stream.types[i] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[i]) == ')') {

                i = skipToken(stream, i);

                break;

            }

            // Guarantee forward progress on malformed tokens that STOP_PARAM does not consume.
            if (i <= prevI) {
                i = skipToken(stream, prevI);
            }

        }

        return i;

    }


    private static int skipBlockFast(String source, TokenStream stream, int i, char openChar, char closeChar) {

        int depth = 0;

        while (i < stream.length) {

            byte t = stream.types[i];

            if (t == TokenStream.TK_PUNCT) {

                char c = source.charAt(stream.tokenStart[i]);

                if (c == openChar) depth++;

                else if (c == closeChar) {

                    depth--;

                    if (depth <= 0) {

                        return skipToken(stream, i);

                    }

                }

            }

            i = skipToken(stream, i);

        }

        return i;

    }


    private static boolean isTopLevelKeyword(String source, TokenStream stream, int idx) {
        if (stream.types[idx] != TokenStream.TK_KEYWORD && stream.types[idx] != TokenStream.TK_IDENTIFIER) return false;

        String kw = getWord(source, stream, idx);

        return "import".equals(kw) || "export".equals(kw) || "class".equals(kw) ||
                "function".equals(kw) || "const".equals(kw) || "let".equals(kw) || "var".equals(kw) ||
                "return".equals(kw) || "if".equals(kw) || "for".equals(kw) || "while".equals(kw) ||
                "interface".equals(kw) || "type".equals(kw) || "enum".equals(kw) || "namespace".equals(kw) || "module".equals(kw) ||
                "do".equals(kw) || "with".equals(kw) || "switch".equals(kw) || "case".equals(kw) || "default".equals(kw) ||
                "try".equals(kw) || "finally".equals(kw) || "async".equals(kw);
    }

    private static boolean canTriggerAsiBefore(String source, TokenStream stream, int prevTok, int nextTok) {
        if (!hasNewlineBetween(source, stream, prevTok, nextTok)) return false;
        if (prevTok < 0 || prevTok >= stream.length || nextTok < 0 || nextTok >= stream.length) return false;

        // Disallow ASI when the token on the next line continues the current expression
        byte nextType = stream.types[nextTok];
        if (nextType == TokenStream.TK_PUNCT) {
            char nextChar = source.charAt(stream.tokenStart[nextTok]);
            if (nextChar == '.' || nextChar == '(' || nextChar == '[' || nextChar == ',' || nextChar == ':') {
                return false;
            }
        } else if (nextType == TokenStream.TK_OPERATOR) {
            String op = getWord(source, stream, nextTok);
            if (!"++".equals(op) && !"--".equals(op) && !"!".equals(op) && !"~".equals(op)) {
                return false;
            }
        }

        // Verify that the preceding token can legally conclude an expression
        byte prevType = stream.types[prevTok];
        boolean prevCanEnd = false;
        if (prevType == TokenStream.TK_NUMBER || prevType == TokenStream.TK_STRING || prevType == TokenStream.TK_IDENTIFIER) {
            prevCanEnd = true;
        } else if (prevType == TokenStream.TK_KEYWORD) {
            String kw = getWord(source, stream, prevTok);
            prevCanEnd = "true".equals(kw) || "false".equals(kw) || "null".equals(kw) || "undefined".equals(kw)
                    || "this".equals(kw) || "super".equals(kw) || "yield".equals(kw);
        } else if (prevType == TokenStream.TK_PUNCT) {
            char prevChar = source.charAt(stream.tokenStart[prevTok]);
            prevCanEnd = (prevChar == ')' || prevChar == ']' || prevChar == '}');
        } else if (prevType == TokenStream.TK_OPERATOR) {
            String op = getWord(source, stream, prevTok);
            prevCanEnd = "++".equals(op) || "--".equals(op);
        }

        if (!prevCanEnd) return false;

        // An identifier, keyword, or literal after the newline begins a new statement
        return nextType == TokenStream.TK_IDENTIFIER
                || nextType == TokenStream.TK_NUMBER
                || nextType == TokenStream.TK_STRING
                || nextType == TokenStream.TK_KEYWORD;
    }


    private static boolean hasNewlineBetween(String source, TokenStream stream, int from, int to) {
        int startOffset = (from >= 0 && from < stream.length) ? stream.tokenStart[from] : from;
        int endOffset = (to >= 0 && to < stream.length) ? stream.tokenStart[to] : to;
        for (int k = startOffset; k < endOffset && k < source.length(); k++) {
            if (source.charAt(k) == '\n') return true;
        }
        return false;
    }


    private static boolean isObjectLiteralStart(String source, TokenStream stream, int index) {

        int prev = index - 1;

        while (prev >= 0) {

            byte t = stream.types[prev];

            if (t != TokenStream.TK_WHITESPACE && t != TokenStream.TK_COMMENT) {

                break;

            }

            prev--;

        }

        if (prev < 0) return false;


        byte pt = stream.types[prev];

        if (pt == TokenStream.TK_OPERATOR) return true; // =, ==, =>, +, etc.


        if (pt == TokenStream.TK_PUNCT) {

            char c = source.charAt(stream.tokenStart[prev]);

            if (c == '(' || c == '[' || c == ',' || c == ':') return true;

            if (c == ')' || c == ']' || c == '}' || c == ';') return false;

        }


        if (pt == TokenStream.TK_KEYWORD) {

            String kw = getWord(source, stream, prev);

            return "return".equals(kw) || "yield".equals(kw) || "throw".equals(kw) || "await".equals(kw) || "default".equals(kw);

        }


        return false;

    }


    private static int parseTypeAnnotation(String source, TokenStream stream, JsSyntaxTree tree, int i, int parentNode) {
        int depth = 0;
        int prevNonWsTok = -1;
        while (i < stream.length) {
            byte t = stream.types[i];
            if (t == TokenStream.TK_WHITESPACE || t == TokenStream.TK_COMMENT) {
                i = skipToken(stream, i);
                continue;
            }
            if (depth == 0 && prevNonWsTok != -1 && hasNewlineBetween(source, stream, prevNonWsTok, i) && isTopLevelKeyword(source, stream, i)) {
                return i;
            }
            if (t == TokenStream.TK_PUNCT || t == TokenStream.TK_OPERATOR) {
                char c = source.charAt(stream.tokenStart[i]);
                if (depth == 0) {
                    if (c == '=' && stream.tokenStart[i] + 1 < source.length() && source.charAt(stream.tokenStart[i] + 1) == '>') {
                        // Function type return arrow `() => void`, do not terminate type annotation
                    } else if (c == '=' || c == ',' || c == ';' || c == ')' || c == '}') {
                        return i;
                    }
                    if (c == '{') {
                        if (prevNonWsTok != -1) {
                            char prevC = source.charAt(stream.tokenStart[prevNonWsTok]);
                            if (prevC != ':' && prevC != '|' && prevC != '&') {
                                return i;
                            }
                        }
                    }
                }
                if (c == '{' || c == '[' || c == '(' || c == '<') depth++;
                else if (c == '}' || c == ']' || c == ')' || c == '>') {
                    if (depth > 0) depth--;
                }
            } else if ((t == TokenStream.TK_IDENTIFIER || t == TokenStream.TK_KEYWORD) && tree != null) {
                // Skip object type property keys ('{ key: Type }')
                boolean isPropName = false;
                int nextTok = skipWhitespaceAndComments(stream, skipToken(stream, i));
                if (nextTok < stream.length && stream.types[nextTok] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[nextTok]) == ':') {
                    isPropName = true;
                }
                if (!isPropName) {
                    String typeId = getWord(source, stream, i);
                    tree.addNode(JsSyntaxTree.N_TYPE_REF, stream.tokenStart[i], getOffset(stream, source, skipToken(stream, i)), parentNode, typeId);
                }
            }
            prevNonWsTok = i;
            i = skipToken(stream, i);
        }
        return i;
    }

    public static String cleanTypeAnnotation(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return s;
        // Normalize multiline or space-separated brackets: e.g. "number [\n ]" -> "number[]"
        s = s.replaceAll("\\[\\s*\\]", "[]");
        // Collapse internal newlines and multiple spaces into single space
        s = s.replaceAll("\\s+", " ");
        // Normalize tuple spacing: "[ string , number ]" -> "[string, number]"
        s = s.replaceAll("\\[\\s+", "[").replaceAll("\\s+\\]", "]");
        s = s.replaceAll("\\s*,\\s*", ", ");
        return s;
    }

    private static int skipTypeAnnotation(String source, TokenStream stream, int i) {
        return parseTypeAnnotation(source, stream, null, i, 0);
    }


    private static int skipGenericArguments(String source, TokenStream stream, JsSyntaxTree tree, int i, int parentNode) {

        int depth = 0;

        while (i < stream.length) {

            byte t = stream.types[i];

            if (t == TokenStream.TK_OPERATOR) {

                char c = source.charAt(stream.tokenStart[i]);

                if (c == '<') depth++;

                else if (c == '>') {

                    depth--;

                    if (depth <= 0) {

                        return skipToken(stream, i);

                    }

                }

            } else if (t == TokenStream.TK_PUNCT) {

                char c = source.charAt(stream.tokenStart[i]);

                if (c == '{' || c == '(' || c == ';') break; // safety breakout

            } else if (t == TokenStream.TK_IDENTIFIER && tree != null) {

                String typeId = getWord(source, stream, i);

                tree.addNode(JsSyntaxTree.N_TYPE_REF, stream.tokenStart[i], getOffset(stream, source, skipToken(stream, i)), parentNode, typeId);

            }

            i = skipToken(stream, i);

        }

        return i;

    }

    private static int skipGenericArguments(String source, TokenStream stream, int i) {

        return skipGenericArguments(source, stream, null, i, 0);

    }


    private static int skipToken(TokenStream stream, int i) {

        if (i >= stream.length) return i;

        int start = stream.tokenStart[i];

        while (i < stream.length && stream.tokenStart[i] == start) {

            i++;

        }

        return i;

    }


    private static int skipWhitespaceAndComments(TokenStream stream, int i) {
        while (i < stream.length) {
            byte t = stream.types[i];
            if (t == TokenStream.TK_WHITESPACE || t == TokenStream.TK_COMMENT) {
                i = skipToken(stream, i);

            } else {

                break;

            }

        }

        return i;

    }


    private static String getWord(String source, TokenStream stream, int i) {

        int start = stream.tokenStart[i];

        int end = skipToken(stream, i);

        return source.substring(start, end);

    }

}


