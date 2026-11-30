package com.cocode.vcode.ide.core.language.js.completion;

import com.cocode.vcode.ide.core.language.js.JsDocumentAnalysis;
import com.cocode.vcode.ide.core.language.js.JsCstSupport;
import com.cocode.vcode.ide.core.platform.PlatformFileOps;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.language.js.JsExportTable;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.JsTypeInference;
import com.cocode.vcode.ide.core.language.js.ParseResult;
import com.cocode.vcode.ide.core.language.js.ScopeTree;
import com.cocode.vcode.ide.core.lsp.ModuleResolver;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Iterator;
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

        public ResolvedSymbol(JsSyntaxTree tree, int nodeId, String typeAnn, boolean isNamespace) {
            this.tree = tree;
            this.nodeId = nodeId;
            this.typeAnn = typeAnn;
            this.isNamespace = isNamespace;
        }
    }

    private JsChainResolver() {
    }

    public static boolean isWordChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '-' || c == '$';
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
            if (i >= 0 && text.charAt(i) == '?') {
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
                int depth = 0;
                int endBrace = i;
                while (i >= 0) {
                    char ch = text.charAt(i);
                    if (ch == '"' || ch == '\'' || ch == '`') {
                        i = skipQuotedBackward(text, i);
                        continue;
                    }
                    if (ch == '}') depth++;
                    else if (ch == '{') {
                        depth--;
                        if (depth == 0) {
                            String inner = text.substring(i + 1, endBrace).trim();
                            List<String> keys = JsBuiltinMemberCatalog.extractObjectKeys(inner, false);
                            chain.add(0, "@OBJECT_LITERAL:" + String.join(",", keys));
                            i--;
                            break;
                        }
                    }
                    i--;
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
                        if (!innerChain.isEmpty() && isSimpleChain(inner)) {
                            chain.addAll(0, innerChain);
                        } else {
                            String evaluatedType = JsTypeInference.inferFromText(inner, cachedTree, cachedScopeTree, varTypeMap);
                            if (evaluatedType != null) {
                                if ("@NUMBER".equals(evaluatedType)) {
                                    chain.add(0, "@NUMBER_LITERAL");
                                } else if ("@OBJECT".equals(evaluatedType) && inner.startsWith("{") && inner.endsWith("}")) {
                                    List<String> keys = JsBuiltinMemberCatalog.extractObjectKeys(inner.substring(1, inner.length() - 1), false);
                                    chain.add(0, !keys.isEmpty() ? "@OBJECT_LITERAL:" + String.join(",", keys) : "@OBJECT");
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
                chain.add(0, mapConstructorTypeToken(identifier));
                break;
            } else if (isMethodCall && "then".equals(identifier)) {
                String args = text.substring(parenStart + 1, parenEnd).trim();
                chain.add(0, "!THEN:" + args);
            } else {
                chain.add(0, isMethodCall ? identifier + "()" : identifier);
            }

            i = skipWhitespaceAndCommentsBack(text, i);
            if (i >= 0 && text.charAt(i) == '.') {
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
                    || cType == JsSyntaxTree.N_STATEMENT) && propName.equals(tree.nodeName[propChild])) {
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
            if (tree.nodeType[child] == JsSyntaxTree.N_OBJECT_LITERAL) {
                return child;
            }
            int grandChild = tree.nodeChild[child];
            int gcLoop = 0;
            while (grandChild > 0 && grandChild < tree.nodeCount && ++gcLoop <= tree.nodeCount) {
                if (tree.nodeType[grandChild] == JsSyntaxTree.N_OBJECT_LITERAL) {
                    return grandChild;
                }
                grandChild = tree.nodeSibling[grandChild];
            }
            child = tree.nodeSibling[child];
        }
        return 0;
    }

    public static int findExportInTree(JsSyntaxTree tree, String exportName) {
        return JsExportTable.findExportNode(tree, exportName);
    }

    @Nullable
    public static ResolvedSymbol resolveImport(String typeAnn, @Nullable File currentFile) {
        if (typeAnn == null || currentFile == null) return null;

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
            return new ResolvedSymbol(targetTree, 0, "@NAMESPACE", true);
        }
        if (isRequire) {
            int exportNode = findExportInTree(targetTree, "default");
            if (exportNode > 0) {
                return new ResolvedSymbol(targetTree, exportNode, targetTree.nodeTypeAnn[exportNode], false);
            }
            return new ResolvedSymbol(targetTree, 0, "@NAMESPACE", true);
        }

        int exportNode = findExportInTree(targetTree, exportName);
        if (exportNode > 0) {
            return new ResolvedSymbol(targetTree, exportNode, targetTree.nodeTypeAnn[exportNode], false);
        }
        return null;
    }

    @Nullable
    private static ResolvedSymbol resolveJsonFile(File jsonFile, String exportName) {
        try {
            String content = PlatformFileOps.readFile(jsonFile);
            if (content == null) return null;
            content = content.trim();
            if (content.startsWith("{")) {
                JSONObject obj = new JSONObject(content);
                Iterator<String> keys = obj.keys();
                List<String> keyList = new ArrayList<>();
                while (keys.hasNext()) keyList.add(keys.next());
                if (!keyList.isEmpty()) {
                    if (exportName != null && !"default".equals(exportName) && !"*".equals(exportName)) {
                        Object val = obj.opt(exportName);
                        if (val instanceof JSONObject) {
                            JSONObject subObj = (JSONObject) val;
                            Iterator<String> subKeys = subObj.keys();
                            List<String> subKeyList = new ArrayList<>();
                            while (subKeys.hasNext()) subKeyList.add(subKeys.next());
                            return new ResolvedSymbol(null, 0, "@INLINE_SHAPE:" + String.join(",", subKeyList), false);
                        } else if (val instanceof JSONArray) {
                            return new ResolvedSymbol(null, 0, "@ARRAY", false);
                        } else if (val instanceof String) {
                            return new ResolvedSymbol(null, 0, "@STRING", false);
                        } else if (val instanceof Number) {
                            return new ResolvedSymbol(null, 0, "@NUMBER", false);
                        } else if (val instanceof Boolean) {
                            return new ResolvedSymbol(null, 0, "@BOOLEAN", false);
                        }
                    }
                    return new ResolvedSymbol(null, 0, "@INLINE_SHAPE:" + String.join(",", keyList), false);
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }
}
