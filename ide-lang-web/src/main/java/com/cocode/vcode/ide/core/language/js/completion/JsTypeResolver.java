package com.cocode.vcode.ide.core.language.js.completion;

import com.cocode.vcode.ide.core.language.js.DocCommentParser;
import com.cocode.vcode.ide.core.language.js.JsDocumentAnalysis;
import com.cocode.vcode.ide.core.language.js.JsStandardLibrary;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.JsTypeInference;
import com.cocode.vcode.ide.core.language.js.OverloadResolver;
import com.cocode.vcode.ide.core.language.js.ScopeTree;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.File;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves declared variable types, callback parameter types, async/Promise return types,
 * destructured property shapes, array/iterable element types, and union step transitions.
 */
public final class JsTypeResolver {

    private static final Pattern PAT_JSDOC_TYPE = Pattern.compile("@(?:type|returns?|param)\\s*\\{([^}]+)\\}");
    private static final Pattern PAT_DOM_ON_ASSIGN = Pattern.compile(
            "\\bon([a-z]+)\\s*=\\s*(?:function\\s*\\(\\s*([a-zA-Z_$][a-zA-Z0-9_$]*)|\\(\\s*([a-zA-Z_$][a-zA-Z0-9_$]*)(?:\\s*:[^)]*)?\\)\\s*=>|([a-zA-Z_$][a-zA-Z0-9_$]*)\\s*=>)");

    private JsTypeResolver() {
    }

    @Nullable
    public static String inferCallbackParamType(
            String paramName,
            int dotPos,
            String text,
            @NonNull JsDocumentAnalysis analysis,
            @Nullable File currentFile) {
        if (paramName == null || paramName.isEmpty()) return null;

        JsSyntaxTree cachedTree = analysis.getSyntaxTree();
        ScopeTree cachedScopeTree = analysis.getScopeTree();
        Map<String, String> varTypeMap = analysis.getVarTypeMap();

        boolean isKnownParam = false;
        int targetParamId = 0;
        String destructureAnn = null;
        if (cachedScopeTree != null && cachedTree != null) {
            int scopeId = cachedScopeTree.findScopeAt(dotPos, cachedTree);
            int[] sym = cachedScopeTree.lookupSymbol(paramName, scopeId, dotPos, cachedTree);
            if (sym != null) {
                int declNodeId = sym[1];
                if (declNodeId > 0 && declNodeId < cachedTree.nodeCount) {
                    if (cachedTree.nodeType[declNodeId] != JsSyntaxTree.N_PARAM) {
                        return null;
                    }
                    isKnownParam = true;
                    targetParamId = declNodeId;
                    int pNode = cachedTree.nodeParent[declNodeId];
                    if (pNode > 0 && pNode < cachedTree.nodeCount && cachedTree.nodeType[pNode] == JsSyntaxTree.N_PARAM
                            && ("{destructure}".equals(cachedTree.nodeName[pNode]) || "[destructure]".equals(cachedTree.nodeName[pNode]))) {
                        String ownAnn = cachedTree.nodeTypeAnn[declNodeId];
                        if (ownAnn != null && !ownAnn.isEmpty()
                                && !ownAnn.startsWith("@DESTRUCTURE_PROP:") && !ownAnn.startsWith("@DESTRUCTURE_INDEX:")) {
                            return ownAnn;
                        }
                        targetParamId = pNode;
                        destructureAnn = ownAnn;
                        if (destructureAnn == null) destructureAnn = "@DESTRUCTURE_PROP:" + paramName;
                    }

                    String ann = cachedTree.nodeTypeAnn[targetParamId];
                    String resolvedBase = null;
                    if (ann != null && ann.startsWith("@CB_PARAM:")) {
                        resolvedBase = resolveCbParamTag(ann, dotPos, text, cachedTree, cachedScopeTree, varTypeMap, currentFile);
                    } else if (ann != null && !ann.isEmpty() && !"@DOM_EVENT".equals(ann)) {
                        resolvedBase = ann;
                    }

                    if (resolvedBase == null) {
                        int parentFunc = cachedTree.nodeParent[targetParamId];
                        int paramIndex = computeParamIndex(cachedTree, parentFunc, targetParamId);
                        if (parentFunc > 0 && parentFunc < cachedTree.nodeCount) {
                            int anc = cachedTree.nodeParent[parentFunc];
                            while (anc > 0 && anc < cachedTree.nodeCount) {
                                if (cachedTree.nodeType[anc] == JsSyntaxTree.N_CALL_EXPR) {
                                    String callName = cachedTree.nodeName[anc];
                                    if (callName != null) {
                                        if (callName.endsWith("addEventListener") || callName.endsWith("addListener") || "on".equals(callName)) {
                                            String evName = extractEventArgNearCall(text, cachedTree.nodeStart[anc]);
                                            resolvedBase = mapEventNameToDomEventType(evName);
                                        } else if (callName.endsWith(".catch")) {
                                            resolvedBase = "@ERROR";
                                        } else if (callName.endsWith(".then")) {
                                            String targetCallee = callName.substring(0, callName.length() - 5).trim();
                                            resolvedBase = resolveThenCallbackType(targetCallee, dotPos, text, cachedTree, cachedScopeTree, varTypeMap, currentFile);
                                        } else if (callName.contains(".")) {
                                            int lastDot = callName.lastIndexOf('.');
                                            String mName = callName.substring(lastDot + 1).trim();
                                            String rec = callName.substring(0, lastDot).trim();
                                            resolvedBase = resolveCallbackParamByMethod(
                                                    rec, mName, paramIndex, dotPos, text, cachedTree, cachedScopeTree, varTypeMap, currentFile);
                                        }
                                    }
                                    break;
                                }
                                anc = cachedTree.nodeParent[anc];
                            }
                        }
                    }

                    if (resolvedBase != null) {
                        if (destructureAnn != null) {
                            String normBase = JsTypeGuardAndAstResolver.normalizeTypeScriptType(resolvedBase);
                            if (normBase != null) resolvedBase = normBase;
                        }
                        return unwrapDestructuredCallbackType(resolvedBase, destructureAnn, text, dotPos, cachedTree, cachedScopeTree, varTypeMap);
                    }
                }
            }
        }

        if (!isKnownParam && varTypeMap.containsKey(paramName)) return null;

        if (text != null && dotPos > 0) {
            int searchLimit = Math.max(0, dotPos - 1500);
            String snippet = text.substring(searchLimit, dotPos);

            int evIdx = snippet.lastIndexOf("addEventListener");
            if (evIdx != -1 && isCursorInsideCallback(snippet, evIdx)) {
                String afterEv = snippet.substring(evIdx);
                int pOpen = afterEv.indexOf('(');
                if (pOpen != -1) {
                    boolean matches = false;
                    int cbOpen = afterEv.indexOf('(', pOpen + 1);
                    int cbClose = cbOpen != -1 ? afterEv.indexOf(')', cbOpen) : -1;
                    if (cbOpen != -1 && cbClose != -1) {
                        String rawParam = afterEv.substring(cbOpen + 1, cbClose).trim();
                        int colon = rawParam.indexOf(':');
                        if (colon > 0) rawParam = rawParam.substring(0, colon).trim();
                        matches = rawParam.equals(paramName);
                    } else if (afterEv.contains("=>")) {
                        int commaIdx = afterEv.indexOf(',', pOpen + 1);
                        if (commaIdx != -1) {
                            int arrowIdx = afterEv.indexOf("=>", commaIdx + 1);
                            if (arrowIdx != -1) {
                                matches = afterEv.substring(commaIdx + 1, arrowIdx).trim().equals(paramName);
                            }
                        }
                    }
                    if (!matches && afterEv.contains("handleEvent")) {
                        int heIdx = afterEv.lastIndexOf("handleEvent");
                        int heOpen = afterEv.indexOf('(', heIdx);
                        int heClose = heOpen != -1 ? afterEv.indexOf(')', heOpen) : -1;
                        if (heOpen != -1 && heClose != -1) {
                            matches = afterEv.substring(heOpen + 1, heClose).trim().equals(paramName);
                        }
                    }
                    if (matches) {
                        String evName = extractEventArgNearCall(afterEv, 0);
                        return mapEventNameToDomEventType(evName);
                    }
                }
            }

            String domAssignEvent = matchAssignedDomEventCallback(PAT_DOM_ON_ASSIGN, snippet, paramName);
            if (domAssignEvent != null) return domAssignEvent;

            // Unified text fallback for unclosed callbacks (.forEach, .map, .filter, .find*, .some, .every, .flatMap, .reduce*, .sort, .then, .catch)
            String fallbackResolved = inferCallbackParamFromSnippet(
                    snippet, paramName, destructureAnn, dotPos, text, cachedTree, cachedScopeTree, varTypeMap, currentFile);
            if (fallbackResolved != null) {
                return fallbackResolved;
            }
        }
        return null;
    }

    private static int computeParamIndex(JsSyntaxTree tree, int parentFunc, int targetParamId) {
        if (tree == null || parentFunc <= 0 || parentFunc >= tree.nodeCount) return 0;
        int idx = 0;
        int c = tree.nodeChild[parentFunc];
        int guard = 0;
        while (c > 0 && c < tree.nodeCount && ++guard <= tree.nodeCount) {
            if (c == targetParamId) return idx;
            if (tree.nodeType[c] == JsSyntaxTree.N_PARAM) idx++;
            c = tree.nodeSibling[c];
        }
        return 0;
    }

    @Nullable
    private static String resolveCbParamTag(
            String tag,
            int dotPos,
            String text,
            @Nullable JsSyntaxTree tree,
            @Nullable ScopeTree scopeTree,
            @NonNull Map<String, String> varTypeMap,
            @Nullable File currentFile) {
        // Format: @CB_PARAM:<paramIndex>:<methodName>:<receiverExpr>
        int c1 = tag.indexOf(':', 10);
        if (c1 < 0) return null;
        int c2 = tag.indexOf(':', c1 + 1);
        if (c2 < 0) return null;
        int paramIdx;
        try {
            paramIdx = Integer.parseInt(tag.substring(10, c1));
        } catch (NumberFormatException e) {
            return null;
        }
        String methodName = tag.substring(c1 + 1, c2);
        String recExpr = tag.substring(c2 + 1);
        return resolveCallbackParamByMethod(recExpr, methodName, paramIdx, dotPos, text, tree, scopeTree, varTypeMap, currentFile);
    }

    @Nullable
    private static String resolveThenCallbackType(
            String targetCallee,
            int dotPos,
            String text,
            @Nullable JsSyntaxTree tree,
            @Nullable ScopeTree scopeTree,
            @NonNull Map<String, String> varTypeMap,
            @Nullable File currentFile) {
        if (targetCallee == null || targetCallee.isEmpty()) return null;
        if ("fetch".equals(targetCallee) || targetCallee.endsWith(".fetch")
                || targetCallee.matches(".*\\bfetch\\s*\\([^)]*\\)$")) {
            return "@RESPONSE";
        }
        String resolvedPromise = resolveCallReturnType(targetCallee, dotPos, text, tree, scopeTree, varTypeMap, currentFile);
        if (resolvedPromise != null) {
            return unwrapPromiseInternalType(resolvedPromise);
        }
        return null;
    }

    @Nullable
    public static String resolveCallbackParamByMethod(
            String receiverExpr,
            String methodName,
            int paramIndex,
            int dotPos,
            String text,
            @Nullable JsSyntaxTree tree,
            @Nullable ScopeTree scopeTree,
            @NonNull Map<String, String> varTypeMap,
            @Nullable File currentFile) {
        if (receiverExpr == null || receiverExpr.isEmpty() || methodName == null) return null;

        if ("then".equals(methodName)) {
            return paramIndex == 0 ? resolveThenCallbackType(receiverExpr, dotPos, text, tree, scopeTree, varTypeMap, currentFile) : null;
        }
        if ("catch".equals(methodName)) {
            return paramIndex == 0 ? "@ERROR" : null;
        }
        if ("reduce".equals(methodName) || "reduceRight".equals(methodName)) {
            if (paramIndex == 0 || paramIndex == 1) return "@ELEMENT_OF:" + receiverExpr;
            if (paramIndex == 2) return "@NUMBER";
            if (paramIndex == 3) return resolveExprContainerType(receiverExpr, text, dotPos, tree, scopeTree, varTypeMap);
            return null;
        }
        if ("sort".equals(methodName) || "toSorted".equals(methodName)) {
            return (paramIndex == 0 || paramIndex == 1) ? "@ELEMENT_OF:" + receiverExpr : null;
        }
        if (!isHofIterationMethod(methodName)) return null;

        String containerType = resolveExprContainerType(receiverExpr, text, dotPos, tree, scopeTree, varTypeMap);
        if (varTypeMap != null && ("@SET".equals(containerType) || "@MAP".equals(containerType) || "@ARRAY".equals(containerType))) {
            String refined = varTypeMap.get(receiverExpr);
            if (refined != null && (refined.startsWith("@SET_OF:") || refined.startsWith("@MAP_OF:") || refined.startsWith("@ARRAY_OF_"))) {
                containerType = refined;
            }
        }
        if (containerType != null) {
            String normContainer = JsTypeGuardAndAstResolver.normalizeTypeScriptType(containerType);
            if ("@MAP".equals(normContainer) || (normContainer != null && normContainer.startsWith("@MAP_OF:"))) {
                if ("forEach".equals(methodName)) {
                    if (normContainer.startsWith("@MAP_OF:")) {
                        List<String> kv = JsTypeGuardAndAstResolver.splitTopLevelCommas(normContainer.substring(8));
                        if (paramIndex == 0) return kv.size() >= 2 ? JsTypeGuardAndAstResolver.normalizeTypeScriptType(kv.get(1)) : "@ANY";
                        if (paramIndex == 1) return !kv.isEmpty() ? JsTypeGuardAndAstResolver.normalizeTypeScriptType(kv.get(0)) : "@ANY";
                        if (paramIndex == 2) return normContainer;
                    }
                    return paramIndex == 2 ? "@MAP" : "@ANY";
                }
            }
            if ("@SET".equals(normContainer) || (normContainer != null && normContainer.startsWith("@SET_OF:"))) {
                if ("forEach".equals(methodName)) {
                    if (paramIndex == 0 || paramIndex == 1) {
                        if (normContainer.startsWith("@SET_OF:")) {
                            return JsTypeGuardAndAstResolver.normalizeTypeScriptType(normContainer.substring(8).trim());
                        }
                        return "@ELEMENT_OF:" + receiverExpr;
                    }
                    if (paramIndex == 2) return normContainer;
                }
            }
            if (paramIndex == 2) {
                return normContainer != null ? normContainer : "@ARRAY";
            }
        }
        if (paramIndex == 0) return "@ELEMENT_OF:" + receiverExpr;
        if (paramIndex == 1) return "@NUMBER";
        if (paramIndex == 2) return "@ARRAY";
        return null;
    }

    private static boolean isHofIterationMethod(String m) {
        return "forEach".equals(m) || "map".equals(m) || "filter".equals(m)
                || "find".equals(m) || "findIndex".equals(m) || "findLast".equals(m)
                || "findLastIndex".equals(m) || "some".equals(m) || "every".equals(m)
                || "flatMap".equals(m);
    }

    @Nullable
    private static String unwrapDestructuredCallbackType(
            String baseType,
            @Nullable String destructureAnn,
            String text,
            int dotPos,
            @Nullable JsSyntaxTree tree,
            @Nullable ScopeTree scopeTree,
            @NonNull Map<String, String> varTypeMap) {
        if (destructureAnn == null || destructureAnn.isEmpty()) return baseType;
        String resolvedBase = baseType;
        if (resolvedBase.startsWith("@ELEMENT_OF:") || resolvedBase.startsWith("@AWAIT_ELEMENT_OF:")
                || resolvedBase.startsWith("@TUPLE_ELEM:") || resolvedBase.startsWith("@PROP_OF:")) {
            resolvedBase = resolveElementType(text, resolvedBase, dotPos, tree, scopeTree, varTypeMap);
        }
        if (destructureAnn.startsWith("@DESTRUCTURE_PROP:")) {
            String propPath = destructureAnn.substring(18).trim();
            String cur = resolvedBase;
            for (String seg : propPath.split("\\.")) {
                String p = seg.trim();
                if (p.isEmpty()) continue;
                cur = resolvePropOfElementType(p, cur, baseType, text, dotPos, tree, scopeTree, varTypeMap);
            }
            return cur;
        }
        if (destructureAnn.startsWith("@DESTRUCTURE_INDEX:")) {
            try {
                int idx = Integer.parseInt(destructureAnn.substring(19).trim());
                return extractTupleIndexType(resolvedBase, idx);
            } catch (NumberFormatException ignored) {
            }
        }
        return baseType;
    }

    @Nullable
    private static String inferCallbackParamFromSnippet(
            String snippet,
            String paramName,
            @Nullable String destructureAnn,
            int dotPos,
            String text,
            @Nullable JsSyntaxTree tree,
            @Nullable ScopeTree scopeTree,
            @NonNull Map<String, String> varTypeMap,
            @Nullable File currentFile) {
        String[] methods = {
                ".forEach", ".map", ".filter", ".findIndex", ".findLastIndex", ".findLast", ".find",
                ".some", ".every", ".flatMap", ".reduceRight", ".reduce", ".toSorted", ".sort",
                ".then", ".catch"
        };
        int bestIdx = -1;
        String bestMethod = null;
        for (String m : methods) {
            int idx = snippet.lastIndexOf(m);
            if (idx > bestIdx && isCursorInsideCallback(snippet, idx)) {
                int afterM = idx + m.length();
                while (afterM < snippet.length() && Character.isWhitespace(snippet.charAt(afterM))) afterM++;
                if (afterM < snippet.length() && snippet.charAt(afterM) == '(') {
                    bestIdx = idx;
                    bestMethod = m.substring(1);
                }
            }
        }
        if (bestIdx < 0 || bestMethod == null) return null;

        String afterCall = snippet.substring(bestIdx + 1 + bestMethod.length());
        int pOpen = afterCall.indexOf('(');
        if (pOpen < 0) return null;

        int paramIndex = findParamIndexInCallbackSnippet(afterCall.substring(pOpen + 1), paramName);
        if (paramIndex < 0) return null;

        String recExpr = extractReceiverExpressionBackward(snippet, bestIdx);
        if (recExpr == null || recExpr.isEmpty()) return null;

        String base = resolveCallbackParamByMethod(
                recExpr, bestMethod, paramIndex, dotPos, text, tree, scopeTree, varTypeMap, currentFile);
        if (base == null) return null;
        return unwrapDestructuredCallbackType(base, destructureAnn, text, dotPos, tree, scopeTree, varTypeMap);
    }

    private static int findParamIndexInCallbackSnippet(String afterOpenParen, String paramName) {
        String s = afterOpenParen.trim();
        if (s.startsWith("async ")) s = s.substring(6).trim();
        if (s.startsWith("function")) {
            int fOpen = s.indexOf('(');
            int fClose = fOpen >= 0 ? s.indexOf(')', fOpen + 1) : -1;
            if (fOpen >= 0 && fClose > fOpen) {
                return matchParamInParamList(s.substring(fOpen + 1, fClose), paramName);
            }
            return -1;
        }
        if (s.startsWith("(")) {
            int close = findMatchingCloseParenInText(s, 0);
            if (close > 0) {
                return matchParamInParamList(s.substring(1, close), paramName);
            }
            return -1;
        }
        int arrow = s.indexOf("=>");
        if (arrow > 0) {
            String single = s.substring(0, arrow).trim();
            return single.equals(paramName) ? 0 : -1;
        }
        return -1;
    }

    private static int matchParamInParamList(String paramList, String paramName) {
        List<String> parts = JsTypeGuardAndAstResolver.splitTopLevelCommas(paramList);
        for (int i = 0; i < parts.size(); i++) {
            String p = parts.get(i).trim();
            if (p.equals(paramName)) return i;
            if ((p.startsWith("{") && p.endsWith("}")) || (p.startsWith("[") && p.endsWith("]"))) {
                Matcher m = Pattern.compile("\\b" + Pattern.quote(paramName) + "\\b").matcher(p);
                if (m.find()) return i;
            }
            int colon = p.indexOf(':');
            if (colon > 0 && p.substring(0, colon).trim().equals(paramName)) return i;
        }
        return -1;
    }

    private static int findMatchingCloseParenInText(String s, int openIdx) {
        int depth = 0;
        for (int i = openIdx; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(') depth++;
            else if (c == ')') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    @Nullable
    private static String extractReceiverExpressionBackward(String snippet, int dotPos) {
        int i = dotPos - 1;
        while (i >= 0 && Character.isWhitespace(snippet.charAt(i))) i--;
        if (i < 0) return null;
        int end = i + 1;
        while (i >= 0) {
            char c = snippet.charAt(i);
            if (c == ')' || c == ']') {
                char open = (c == ')') ? '(' : '[';
                int depth = 0;
                while (i >= 0) {
                    char pc = snippet.charAt(i);
                    if (pc == c) depth++;
                    else if (pc == open) {
                        depth--;
                        if (depth == 0) {
                            i--;
                            break;
                        }
                    }
                    i--;
                }
                while (i >= 0 && Character.isWhitespace(snippet.charAt(i))) i--;
                continue;
            }
            if (Character.isLetterOrDigit(c) || c == '_' || c == '$' || c == '.') {
                i--;
                continue;
            }
            break;
        }
        int start = i + 1;
        if (start >= end) return null;
        String expr = snippet.substring(start, end).trim();
        if (start >= 4 && snippet.substring(0, start).trim().endsWith("new")) {
            int newIdx = snippet.lastIndexOf("new", start);
            if (newIdx >= 0) expr = snippet.substring(newIdx, end).trim();
        }
        return expr;
    }

    private static boolean isCursorInsideCallback(String snippet, int startIdx) {
        int parenCount = 0;
        int braceCount = 0;
        boolean hasBraces = false;
        for (int i = startIdx; i < snippet.length(); i++) {
            char c = snippet.charAt(i);
            if (c == '(') parenCount++;
            else if (c == ')') {
                parenCount--;
                if (parenCount <= 0 && !hasBraces) return false;
            } else if (c == '{') {
                braceCount++;
                hasBraces = true;
            } else if (c == '}') {
                braceCount--;
                if (hasBraces && braceCount <= 0) return false;
            }
        }
        return hasBraces ? braceCount > 0 : parenCount > 0;
    }

    private static int findMatchingOpenParen(String s, int closeIdx) {
        if (s == null || closeIdx < 0 || closeIdx >= s.length() || s.charAt(closeIdx) != ')') return -1;
        int depth = 0;
        for (int i = closeIdx; i >= 0; i--) {
            char c = s.charAt(i);
            if (c == ')') depth++;
            else if (c == '(') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    @Nullable
    public static String findReturnTypeForDeclNode(
            @NonNull JsSyntaxTree tree,
            @Nullable String currentBufferText,
            int funcNodeId,
            @Nullable File currentFile) {
        if (funcNodeId <= 0 || funcNodeId >= tree.nodeCount) return null;
        if (tree.nodeType[funcNodeId] == JsSyntaxTree.N_VAR_DECL) {
            int child = tree.nodeChild[funcNodeId];
            int guard = 0;
            while (child > 0 && child < tree.nodeCount && ++guard <= tree.nodeCount) {
                int ct = tree.nodeType[child];
                if (ct == JsSyntaxTree.N_ARROW_FUNC || ct == JsSyntaxTree.N_FUNC_DECL) {
                    funcNodeId = child;
                    break;
                }
                child = tree.nodeSibling[child];
            }
        }
        String directAnn = tree.nodeTypeAnn[funcNodeId];
        String retType = null;
        if (directAnn != null && !directAnn.isEmpty()) {
            retType = directAnn;
        } else {
            int retObj = JsChainResolver.findReturnObjectLiteralNode(tree, funcNodeId);
            if (retObj > 0) {
                retType = "@INLINE_SHAPE_NODE:" + retObj;
            } else {
                String[] retShape = JsChainResolver.findReturnShapeDFS(tree, funcNodeId);
                if (retShape != null && retShape.length > 0) {
                    retType = "@INLINE_SHAPE:" + String.join(",", retShape);
                } else {
                    String docRet = JsTypeGuardAndAstResolver.resolveJsDocReturnType(tree, currentBufferText, funcNodeId, currentFile);
                    if (docRet != null) {
                        retType = docRet;
                    } else {
                        String bodyRet = JsTypeGuardAndAstResolver.inferFunctionReturnTypeFromBody(tree, currentBufferText, funcNodeId, currentFile);
                        if (bodyRet != null) retType = bodyRet;
                    }
                }
            }
        }
        return wrapAsyncReturnTypeIfNeeded(tree, funcNodeId, retType);
    }

    @Nullable
    public static String wrapAsyncReturnTypeIfNeeded(@NonNull JsSyntaxTree tree, int funcNodeId, @Nullable String retType) {
        if (funcNodeId <= 0 || funcNodeId >= tree.nodeCount) return retType;
        if ((tree.nodeExtra[funcNodeId] & JsSyntaxTree.FLAG_ASYNC) == 0) return retType;
        if (retType == null || retType.isEmpty()) return "@PROMISE";
        if (retType.startsWith("@PROMISE")) return retType;
        String norm = JsTypeGuardAndAstResolver.normalizeTypeScriptType(retType);
        if (norm != null && norm.startsWith("@PROMISE")) return norm;
        if (retType.startsWith("@INLINE_SHAPE_NODE:")) {
            try {
                int shapeNodeId = Integer.parseInt(retType.substring(19));
                String[] shape = tree.shapeTable != null ? tree.shapeTable.get(shapeNodeId) : null;
                if (shape != null && shape.length > 0) return "@PROMISE_INLINE_SHAPE:" + String.join(",", shape);
            } catch (NumberFormatException ignored) {
            }
            return "@PROMISE_INLINE_SHAPE_NODE:" + retType.substring(19);
        }
        if (retType.startsWith("@INLINE_SHAPE:")) return "@PROMISE_INLINE_SHAPE:" + retType.substring(14);
        return "@PROMISE_OF_TS:" + retType;
    }

    @Nullable
    public static String unwrapPromiseInternalType(@Nullable String internalType) {
        if (internalType == null) return null;
        if (internalType.startsWith("@PROMISE<") && internalType.endsWith(">")) {
            return internalType.substring(9, internalType.length() - 1);
        }
        if (internalType.startsWith("@PROMISE_OF_TS:")) {
            return JsTypeGuardAndAstResolver.normalizeTypeScriptType(internalType.substring(15));
        }
        if (internalType.startsWith("@PROMISE_INLINE_SHAPE:")) {
            return "@INLINE_SHAPE:" + internalType.substring(22);
        }
        if (internalType.startsWith("@PROMISE_INLINE_SHAPE_NODE:")) {
            return "@INLINE_SHAPE_NODE:" + internalType.substring(27);
        }
        if ("@PROMISE".equals(internalType)) return "@ANY";
        return JsTypeGuardAndAstResolver.normalizeTypeScriptType(internalType);
    }

    @Nullable
    public static String resolveCallReturnType(
            String callExpr,
            int dotPos,
            String text,
            @Nullable JsSyntaxTree cachedTree,
            @Nullable ScopeTree cachedScopeTree,
            @NonNull Map<String, String> varTypeMap,
            @Nullable File currentFile) {
        if (callExpr == null || callExpr.isEmpty()) return null;
        boolean callShadowed = cachedTree != null && cachedScopeTree != null
                && cachedScopeTree.lookupSymbol(callExpr, cachedScopeTree.findScopeAt(dotPos, cachedTree), dotPos, cachedTree) != null;
        if (!callShadowed) {
            if ("fetch".equals(callExpr)) return "@PROMISE<@RESPONSE>";
            if ("getComputedStyle".equals(callExpr) || "window.getComputedStyle".equals(callExpr)) return "@CSS_STYLE_DECL";
            if (JsStandardLibrary.PROMISE_FUNCTIONS.contains(callExpr)) return "@PROMISE";
        }
        if (cachedTree != null && cachedScopeTree != null) {
            String lookupName = callExpr;
            int parenIdx = lookupName.indexOf('(');
            if (parenIdx > 0 && callExpr.endsWith(")")) {
                lookupName = callExpr.substring(0, parenIdx).trim();
                String argsRaw = callExpr.substring(parenIdx + 1, callExpr.length() - 1).trim();
                List<String> argTypes = new java.util.ArrayList<>();
                if (!argsRaw.isEmpty()) {
                    for (String argPart : argsRaw.split(",")) {
                        String a = argPart.trim();
                        if ((a.startsWith("\"") && a.endsWith("\""))
                                || (a.startsWith("'") && a.endsWith("'"))
                                || (a.startsWith("`") && a.endsWith("`"))) {
                            argTypes.add("string");
                        } else if (a.matches("-?\\d+(?:\\.\\d+)?")) {
                            argTypes.add("number");
                        } else if ("true".equals(a) || "false".equals(a)) {
                            argTypes.add("boolean");
                        } else {
                            argTypes.add(varTypeMap.get(a));
                        }
                    }
                }
                OverloadResolver.ResolvedOverloadSet overloadSet = OverloadResolver.resolveCallOverloads(
                        lookupName,
                        dotPos,
                        currentFile,
                        currentFile != null ? currentFile.getAbsolutePath() : "",
                        text,
                        cachedTree,
                        cachedScopeTree,
                        WorkspaceIndex.getInstance());
                if (overloadSet != null && overloadSet.getOverloads().size() > 1) {
                    String resolvedOvRet = OverloadResolver.resolveReturnTypeForCall(overloadSet, argTypes.size(), argTypes);
                    if (resolvedOvRet != null) return resolvedOvRet;
                }
            }
            if (!lookupName.contains(".")) {
                int scopeId = cachedScopeTree.findScopeAt(dotPos, cachedTree);
                int[] sym = cachedScopeTree.lookupSymbol(lookupName, scopeId, dotPos, cachedTree);
                if (sym != null && sym[1] > 0 && sym[1] < cachedTree.nodeCount) {
                    int declId = sym[1];
                    String ann = cachedTree.nodeTypeAnn[declId];
                    if (ann != null && (ann.startsWith("@IMPORT:") || ann.startsWith("@REQUIRE:") || ann.startsWith("@REQUIRE_PROP:"))) {
                        JsChainResolver.ResolvedSymbol imp = JsChainResolver.resolveImport(ann, currentFile);
                        if (imp != null && imp.tree != null && imp.nodeId > 0) {
                            return findReturnTypeForDeclNode(imp.tree, imp.source, imp.nodeId, currentFile);
                        }
                    }
                    String declRet = findReturnTypeForDeclNode(cachedTree, text, declId, currentFile);
                    if (declRet != null) return declRet;
                }
            }
        }
        if (callExpr.contains(".") || callExpr.contains("(")) {
            String exprInferred = JsTypeInference.inferFromText(callExpr, cachedTree, cachedScopeTree, varTypeMap);
            if (exprInferred != null && !"@ANY".equals(exprInferred)) return exprInferred;
        }
        return varTypeMap.get(callExpr);
    }

    @Nullable
    public static String resolveDestructuredType(
            JsSyntaxTree tree,
            ScopeTree scopeTree,
            int declNodeId,
            int dotPos,
            int depth,
            @Nullable File currentFile) {
        if (tree == null || scopeTree == null || declNodeId <= 0 || declNodeId >= tree.nodeCount || depth > 8) return null;

        int parentId = tree.nodeParent[declNodeId];
        if (parentId <= 0 || parentId >= tree.nodeCount || !"{destructure}".equals(tree.nodeName[parentId])) return null;

        String typeAnn = tree.nodeTypeAnn[declNodeId];
        String defaultFallbackType = null;
        if (typeAnn != null && typeAnn.contains("|")) {
            int pipe = typeAnn.indexOf('|');
            defaultFallbackType = typeAnn.substring(pipe + 1).trim();
            typeAnn = typeAnn.substring(0, pipe).trim();
        }

        String rhsType = null;
        int rhsTypeNode = 0;
        int child = tree.nodeChild[parentId];
        int rhsNode = 0;
        int childLoop = 0;
        while (child > 0 && child < tree.nodeCount && ++childLoop <= tree.nodeCount) {
            if (tree.nodeType[child] != JsSyntaxTree.N_VAR_DECL && tree.nodeType[child] != JsSyntaxTree.N_PARAM) {
                rhsNode = child;
                break;
            }
            child = tree.nodeSibling[child];
        }
        if (rhsNode <= 0 || rhsNode >= tree.nodeCount) {
            if (tree.nodeTypeAnn[parentId] != null && !tree.nodeTypeAnn[parentId].isEmpty()) {
                rhsType = JsTypeGuardAndAstResolver.normalizeTypeScriptType(tree.nodeTypeAnn[parentId]);
            } else {
                return defaultFallbackType;
            }
        } else if (tree.nodeType[rhsNode] == JsSyntaxTree.N_OBJECT_LITERAL) {
            rhsType = "@INLINE_SHAPE_NODE:" + rhsNode;
            rhsTypeNode = rhsNode;
        } else {
            if (tree.nodeTypeAnn[rhsNode] != null && !tree.nodeTypeAnn[rhsNode].isEmpty()) {
                rhsType = tree.nodeTypeAnn[rhsNode];
            }
            String rhsExpr = tree.nodeName[rhsNode];
            if (rhsType == null && rhsExpr != null && !rhsExpr.isEmpty()) {
                String[] segments = rhsExpr.split("\\.");
                if (segments.length > 0) {
                    String base = segments[0].trim();
                    int currentScope = scopeTree.findScopeAt(tree.nodeStart[rhsNode], tree);
                    int[] resolved = scopeTree.lookupSymbol(base, currentScope, tree.nodeStart[rhsNode], tree);
                    if (resolved != null && resolved[1] > 0 && resolved[1] < tree.nodeCount) {
                        int baseDeclId = resolved[1];
                        int baseParent = tree.nodeParent[baseDeclId];
                        if (baseParent > 0 && baseParent < tree.nodeCount && "{destructure}".equals(tree.nodeName[baseParent])) {
                            rhsType = resolveDestructuredType(tree, scopeTree, baseDeclId, dotPos, depth + 1, currentFile);
                            if (rhsType != null && rhsType.startsWith("@INLINE_SHAPE_NODE:")) {
                                try {
                                    rhsTypeNode = Integer.parseInt(rhsType.substring(19));
                                } catch (NumberFormatException ignored) {
                                }
                            }
                        } else if (tree.shapeTable.containsKey(baseDeclId)) {
                            rhsType = "@INLINE_SHAPE_NODE:" + baseDeclId;
                            rhsTypeNode = baseDeclId;
                        } else {
                            int objLit = JsChainResolver.findChildObjectLiteral(tree, baseDeclId);
                            if (objLit > 0) {
                                rhsType = "@INLINE_SHAPE_NODE:" + objLit;
                                rhsTypeNode = objLit;
                            } else {
                                int nt = tree.nodeType[baseDeclId];
                                if (nt == JsSyntaxTree.N_INTERFACE || nt == JsSyntaxTree.N_CLASS_DECL || nt == JsSyntaxTree.N_TYPE_ALIAS) {
                                    rhsType = tree.nodeName[baseDeclId];
                                } else {
                                    rhsType = tree.nodeTypeAnn[baseDeclId];
                                }
                                rhsTypeNode = baseDeclId;
                            }
                        }
                    } else if (JsStandardLibrary.DOT_METHODS != null) {
                        for (String[] pair : JsStandardLibrary.DOT_METHODS) {
                            if (pair[0].equalsIgnoreCase(base)) {
                                rhsType = "@" + base.toUpperCase();
                                break;
                            }
                        }
                    }

                    for (int s = 1; s < segments.length && rhsType != null; s++) {
                        String member = segments[s].trim();
                        if (member.isEmpty()) continue;
                        String memberName = member.endsWith("()") ? member.substring(0, member.length() - 2) : member;
                        StepResult step = stepResolvedType(tree, rhsType, rhsTypeNode, member, memberName, dotPos, currentFile);
                        rhsType = step.type;
                        rhsTypeNode = step.nodeId;
                    }
                }
            }
            if ((rhsType == null || "@ANY".equals(rhsType)) && rhsExpr != null && !rhsExpr.isEmpty()) {
                String exprInferred = JsTypeInference.inferFromText(rhsExpr, tree, scopeTree, null);
                if (exprInferred != null && !"@ANY".equals(exprInferred)) {
                    rhsType = exprInferred;
                }
            }
        }
        if (rhsType == null) return defaultFallbackType;

        if (typeAnn != null && typeAnn.startsWith("@ARRAY_DESTRUCTURE:")) {
            int idx = 0;
            try {
                String raw = typeAnn.substring(19);
                int c = raw.indexOf(':');
                idx = Integer.parseInt(c >= 0 ? raw.substring(0, c) : raw);
            } catch (NumberFormatException ignored) {
            }
            String elem = extractTupleIndexType(JsTypeGuardAndAstResolver.normalizeTypeScriptType(rhsType), idx);
            if ((elem == null || "@ANY".equals(elem)) && defaultFallbackType != null) elem = defaultFallbackType;
            if (elem != null && !"@ANY".equals(elem)) {
                tree.nodeTypeAnn[declNodeId] = elem;
                return elem;
            }
            return defaultFallbackType;
        }
        if (typeAnn != null && typeAnn.startsWith("@ARRAY_REST:")) {
            String normRhs = JsTypeGuardAndAstResolver.normalizeTypeScriptType(rhsType);
            String res = (normRhs != null && (normRhs.startsWith("@ARRAY") || normRhs.startsWith("@TUPLE_OF_TS:")))
                    ? normRhs : "@ARRAY";
            tree.nodeTypeAnn[declNodeId] = res;
            return res;
        }
        if (typeAnn != null && typeAnn.startsWith("@DESTRUCTURE_REST:")) {
            String excludedCsv = typeAnn.substring(18);
            java.util.Set<String> excluded = new java.util.HashSet<>();
            for (String k : excludedCsv.split(",")) {
                String tk = k.trim();
                if (!tk.isEmpty()) excluded.add(tk);
            }
            String[] keys = null;
            if (rhsTypeNode > 0 && tree.shapeTable.containsKey(rhsTypeNode)) {
                keys = tree.shapeTable.get(rhsTypeNode);
            } else if (rhsType.startsWith("@INLINE_SHAPE:")) {
                keys = rhsType.substring(14).split(",");
            }
            if (keys != null) {
                java.util.List<String> remaining = new java.util.ArrayList<>();
                for (String k : keys) {
                    String tk = k != null ? k.trim() : "";
                    if (!tk.isEmpty() && !excluded.contains(tk)) remaining.add(tk);
                }
                if (!remaining.isEmpty()) {
                    String restShape = "@INLINE_SHAPE:" + String.join(",", remaining);
                    tree.nodeTypeAnn[declNodeId] = restShape;
                    return restShape;
                }
            }
            return "@OBJECT";
        }

        String propPath = (typeAnn != null && typeAnn.startsWith("@DESTRUCTURE_PROP:"))
                ? typeAnn.substring(18) : tree.nodeName[declNodeId];
        if (propPath == null || propPath.isEmpty()) return defaultFallbackType;

        String currentResolvedType = rhsType;
        int currentNode = rhsTypeNode;
        for (String segment : propPath.split("\\.")) {
            String propName = segment.trim();
            if (propName.isEmpty() || currentResolvedType == null) continue;
            StepResult step = stepResolvedType(tree, currentResolvedType, currentNode, propName, propName, dotPos, currentFile);
            currentResolvedType = step.type;
            currentNode = step.nodeId;
        }

        if ((currentResolvedType == null || "@ANY".equals(currentResolvedType)) && defaultFallbackType != null) {
            currentResolvedType = defaultFallbackType;
        }

        if (currentResolvedType != null) {
            if (currentResolvedType.startsWith("@INLINE_SHAPE_NODE:")) {
                try {
                    int targetNode = Integer.parseInt(currentResolvedType.substring(19));
                    String[] shape = tree.shapeTable.get(targetNode);
                    if (shape == null) {
                        int childObj = JsChainResolver.findChildObjectLiteral(tree, targetNode);
                        if (childObj > 0) shape = tree.shapeTable.get(childObj);
                    }
                    if (shape != null) tree.shapeTable.put(declNodeId, shape);
                } catch (NumberFormatException ignored) {
                }
            }
            tree.nodeTypeAnn[declNodeId] = currentResolvedType;
        }
        return currentResolvedType;
    }

    private static final class StepResult {
        final String type;
        final int nodeId;

        StepResult(String type, int nodeId) {
            this.type = type;
            this.nodeId = nodeId;
        }
    }

    private static StepResult stepResolvedType(
            JsSyntaxTree tree,
            String curType,
            int curNode,
            String rawMember,
            String memberName,
            int dotPos,
            @Nullable File currentFile) {
        if (curType.startsWith("@INLINE_SHAPE_NODE:")) {
            int node = curNode > 0 ? curNode : Integer.parseInt(curType.substring(19));
            int propNode = JsChainResolver.findPropertyNodeId(tree, node, memberName);
            if (propNode > 0) {
                int childObj = JsChainResolver.findChildObjectLiteral(tree, propNode);
                if (childObj > 0) return new StepResult("@INLINE_SHAPE_NODE:" + childObj, childObj);
                if (tree.shapeTable.containsKey(propNode)) return new StepResult("@INLINE_SHAPE_NODE:" + propNode, propNode);
                if (tree.nodeTypeAnn[propNode] != null) return new StepResult(tree.nodeTypeAnn[propNode], propNode);
            }
            return new StepResult(null, 0);
        }
        if (curType.startsWith("@UNION_TYPES:")) {
            return new StepResult(resolveUnionStepType(curType, rawMember, tree, currentFile), 0);
        }
        if (!curType.startsWith("@")) {
            String mType = JsTypeGuardAndAstResolver.resolveMemberTypeFromAst(tree, curType, memberName, currentFile);
            return new StepResult(mType != null ? JsTypeGuardAndAstResolver.normalizeTypeScriptType(mType) : null, 0);
        }
        return new StepResult(JsBuiltinMemberCatalog.getBuiltinType(curType, memberName), 0);
    }

    public static String resolveUnionStepType(
            String unionType,
            String member,
            @Nullable JsSyntaxTree activeTree,
            @Nullable File currentFile) {
        List<String> branches = JsTypeGuardAndAstResolver.splitUnionTypes(unionType.substring(13));
        Set<String> resolved = new LinkedHashSet<>();
        boolean isMethod = member.endsWith("()");
        String memberName = isMethod ? member.substring(0, member.length() - 2) : member;

        for (String branch : branches) {
            if ("!AWAIT".equals(member)) {
                if (branch.startsWith("@PROMISE<") && branch.endsWith(">")) resolved.add(branch.substring(9, branch.length() - 1));
                else if (branch.startsWith("@PROMISE_OF_TS:")) resolved.add(JsTypeGuardAndAstResolver.normalizeTypeScriptType(branch.substring(15)));
                else if (branch.startsWith("@PROMISE_INLINE_SHAPE:")) resolved.add("@INLINE_SHAPE:" + branch.substring(22));
                continue;
            }
            if (memberName.startsWith("[")) {
                if (branch.startsWith("@ARRAY_OF_TS:")) resolved.add(JsTypeGuardAndAstResolver.normalizeTypeScriptType(branch.substring(13)));
                else if (branch.startsWith("@ARRAY_OF_INLINE_SHAPE:")) resolved.add("@INLINE_SHAPE:" + branch.substring(23));
                else if ("@ARRAY_OF_NUMBER".equals(branch)) resolved.add("@NUMBER");
                else if ("@ARRAY_OF_STRING".equals(branch)) resolved.add("@STRING");
                else if ("@ARRAY_OF_BOOLEAN".equals(branch)) resolved.add("@BOOLEAN");
                else if ("@NODE_LIST".equals(branch) || "nodelist".equalsIgnoreCase(branch)) resolved.add("@DOM_ELEMENT");
                continue;
            }
            if (branch.startsWith("@INLINE_SHAPE_NODE:") && activeTree != null) {
                try {
                    int nodeId = Integer.parseInt(branch.substring(19));
                    int nested = JsChainResolver.findPropertyNodeId(activeTree, nodeId, memberName);
                    if (nested > 0) {
                        int childObj = JsChainResolver.findChildObjectLiteral(activeTree, nested);
                        if (childObj > 0) resolved.add("@INLINE_SHAPE_NODE:" + childObj);
                        else if (activeTree.shapeTable.containsKey(nested)) resolved.add("@INLINE_SHAPE_NODE:" + nested);
                        else if (activeTree.nodeTypeAnn[nested] != null) resolved.add(activeTree.nodeTypeAnn[nested]);
                    }
                } catch (NumberFormatException ignored) {
                }
                continue;
            }
            if (!branch.startsWith("@") && activeTree != null) {
                String memberType = JsTypeGuardAndAstResolver.resolveMemberTypeFromAst(activeTree, branch, memberName, currentFile);
                if (memberType != null) resolved.add(JsTypeGuardAndAstResolver.normalizeTypeScriptType(memberType));
                continue;
            }
            String lookupType = branch.startsWith("@") ? branch : "@" + branch.toUpperCase();
            if (lookupType.startsWith("@ARRAY_OF_") || lookupType.startsWith("@TUPLE_OF_")) lookupType = "@ARRAY";
            else if (lookupType.startsWith("@DOM_ELEMENT:")) lookupType = "@DOM_ELEMENT";
            String next = JsBuiltinMemberCatalog.getBuiltinType(lookupType, memberName);
            if (next != null && !"@ANY".equals(next)) resolved.add(next);
        }
        if (resolved.size() == 1) return resolved.iterator().next();
        if (resolved.size() > 1) return "@UNION_TYPES:" + String.join(",", resolved);
        return "@ANY";
    }

    public static String resolveElementType(
            String text,
            String typeAnn,
            int dotPos,
            @Nullable JsSyntaxTree cachedTree,
            @Nullable ScopeTree cachedScopeTree,
            @NonNull Map<String, String> varTypeMap) {
        return resolveElementTypeInternal(text, typeAnn, dotPos, cachedTree, cachedScopeTree, varTypeMap, 0);
    }

    private static String resolveElementTypeInternal(
            String text,
            String typeAnn,
            int dotPos,
            @Nullable JsSyntaxTree cachedTree,
            @Nullable ScopeTree cachedScopeTree,
            @NonNull Map<String, String> varTypeMap,
            int depth) {
        if (typeAnn == null || depth > 6) return typeAnn;

        if (typeAnn.startsWith("@TUPLE_ELEM:")) {
            int secondColon = typeAnn.indexOf(':', 12);
            if (secondColon > 12) {
                int elemIndex;
                try {
                    elemIndex = Integer.parseInt(typeAnn.substring(12, secondColon));
                } catch (NumberFormatException e) {
                    return "@ANY";
                }
                String innerTag = typeAnn.substring(secondColon + 1);
                String innerResolved = resolveElementTypeInternal(
                        text, innerTag, dotPos, cachedTree, cachedScopeTree, varTypeMap, depth + 1);
                return extractTupleIndexType(innerResolved, elemIndex);
            }
            return "@ANY";
        }

        if (typeAnn.startsWith("@PROP_OF:")) {
            int secondColon = typeAnn.indexOf(':', 9);
            if (secondColon > 9) {
                String propName = typeAnn.substring(9, secondColon).trim();
                String innerTag = typeAnn.substring(secondColon + 1);
                String elemType = resolveElementTypeInternal(
                        text, innerTag, dotPos, cachedTree, cachedScopeTree, varTypeMap, depth + 1);
                return resolvePropOfElementType(propName, elemType, innerTag, text, dotPos, cachedTree, cachedScopeTree, varTypeMap);
            }
            return "@ANY";
        }

        boolean isAwait = typeAnn.startsWith("@AWAIT_ELEMENT_OF:");
        if (!isAwait && !typeAnn.startsWith("@ELEMENT_OF:")) return typeAnn;

        String rawExpr = isAwait ? typeAnn.substring(18) : typeAnn.substring(12);
        String expr = stripMatchingOuterParens(rawExpr);
        if (expr.isEmpty()) return "@ANY";

        // Fast-path direct string/template literals and querySelectorAll-family calls
        if ((expr.startsWith("\"") && expr.endsWith("\""))
                || (expr.startsWith("'") && expr.endsWith("'"))
                || (expr.startsWith("`") && expr.endsWith("`"))) {
            return "@STRING";
        }
        if (expr.startsWith("Object.keys(")) {
            return "@STRING";
        }
        if (expr.startsWith("Object.entries(") && expr.endsWith(")")) {
            String arg = expr.substring(15, expr.length() - 1).trim();
            String valType = inferObjectValueType(arg, text, dotPos, cachedTree, cachedScopeTree, varTypeMap);
            return "@TUPLE_OF_TS:string," + valType;
        }
        if (expr.startsWith("Object.values(") && expr.endsWith(")")) {
            String arg = expr.substring(14, expr.length() - 1).trim();
            String valType = inferObjectValueType(arg, text, dotPos, cachedTree, cachedScopeTree, varTypeMap);
            return "any".equals(valType) ? "@ANY" : JsTypeGuardAndAstResolver.normalizeTypeScriptType(valType);
        }
        if (expr.startsWith("document.querySelectorAll(") || expr.startsWith("document.getElementsBy")) {
            return "@DOM_ELEMENT";
        }

        // Method calls on iterables: <recv>.entries(), <recv>.keys(), <recv>.values()
        if (expr.endsWith(".entries()") || expr.endsWith(".keys()") || expr.endsWith(".values()")) {
            String recvExpr = null;
            String method = null;
            if (expr.endsWith(".entries()")) {
                recvExpr = expr.substring(0, expr.length() - 10).trim();
                method = "entries";
            } else if (expr.endsWith(".keys()")) {
                recvExpr = expr.substring(0, expr.length() - 7).trim();
                method = "keys";
            } else {
                recvExpr = expr.substring(0, expr.length() - 9).trim();
                method = "values";
            }
            String recvType = resolveExprContainerType(recvExpr, text, dotPos, cachedTree, cachedScopeTree, varTypeMap);
            if (recvType != null) {
                String normRecv = JsTypeGuardAndAstResolver.normalizeTypeScriptType(recvType);
                if ("entries".equals(method)) {
                    if (normRecv != null && normRecv.startsWith("@MAP_OF:")) {
                        return "@TUPLE_OF_TS:" + normRecv.substring(8);
                    }
                    String elem = unwrapContainerToElementType(normRecv, isAwait, 0, text, cachedTree, cachedScopeTree, varTypeMap);
                    return "@TUPLE_OF_TS:number," + (elem != null ? elem : "@ANY");
                } else if ("keys".equals(method)) {
                    if (normRecv != null && normRecv.startsWith("@MAP_OF:")) {
                        List<String> kv = JsTypeGuardAndAstResolver.splitTopLevelCommas(normRecv.substring(8));
                        return !kv.isEmpty() ? JsTypeGuardAndAstResolver.normalizeTypeScriptType(kv.get(0)) : "@ANY";
                    }
                    if (normRecv != null && normRecv.startsWith("@SET_OF:")) {
                        return JsTypeGuardAndAstResolver.normalizeTypeScriptType(normRecv.substring(8));
                    }
                    return "@NUMBER";
                } else {
                    if (normRecv != null && normRecv.startsWith("@MAP_OF:")) {
                        List<String> kv = JsTypeGuardAndAstResolver.splitTopLevelCommas(normRecv.substring(8));
                        return kv.size() >= 2 ? JsTypeGuardAndAstResolver.normalizeTypeScriptType(kv.get(1)) : "@ANY";
                    }
                    return unwrapContainerToElementType(normRecv, isAwait, 0, text, cachedTree, cachedScopeTree, varTypeMap);
                }
            }
        }

        // Direct array literal expression: e.g. ["a", "b"], [1, 2], [{ name: "Amit", age: 25 }]
        if (expr.startsWith("[") && expr.endsWith("]")) {
            String arrInferred = JsTypeInference.inferFromText(expr, cachedTree, cachedScopeTree, varTypeMap);
            String unwrapped = unwrapContainerToElementType(arrInferred, isAwait, 0, text, cachedTree, cachedScopeTree, varTypeMap);
            if (unwrapped != null && !"@ANY".equals(unwrapped)) {
                return unwrapped;
            }
        }

        int iterDeclId = 0;
        String iterType = null;
        if (isSimpleIdentifier(expr)) {
            if (cachedTree != null && cachedScopeTree != null) {
                int currentScope = cachedScopeTree.findScopeAt(dotPos, cachedTree);
                int[] resolved = cachedScopeTree.lookupSymbol(expr, currentScope, dotPos, cachedTree);
                if (resolved != null) {
                    iterDeclId = resolved[1];
                    iterType = cachedTree.nodeTypeAnn[iterDeclId];
                    if (iterType == null && cachedTree.shapeTable != null && cachedTree.shapeTable.containsKey(iterDeclId)) {
                        iterType = "@INLINE_SHAPE_NODE:" + iterDeclId;
                    }
                }
            }
            if (iterType == null) iterType = varTypeMap.get(expr);
        } else {
            iterType = resolveExprContainerType(expr, text, dotPos, cachedTree, cachedScopeTree, varTypeMap);
        }

        if (iterType == null) return "@ANY";
        return unwrapContainerToElementType(iterType, isAwait, iterDeclId, text, cachedTree, cachedScopeTree, varTypeMap);
    }

    private static String extractTupleIndexType(@Nullable String innerResolved, int elemIndex) {
        if (innerResolved == null) return "@ANY";
        if (innerResolved.startsWith("@TUPLE_OF_TS:")) {
            List<String> elems = JsTypeGuardAndAstResolver.splitTopLevelCommas(innerResolved.substring(13));
            if (elemIndex >= 0 && elemIndex < elems.size()) {
                return JsTypeGuardAndAstResolver.normalizeTypeScriptType(elems.get(elemIndex));
            }
            return "@ANY";
        }
        if ("@ARRAY_OF_STRING".equals(innerResolved)) return "@STRING";
        if ("@ARRAY_OF_NUMBER".equals(innerResolved)) return "@NUMBER";
        if ("@ARRAY_OF_BOOLEAN".equals(innerResolved)) return "@BOOLEAN";
        if (innerResolved.startsWith("@ARRAY_OF_INLINE_SHAPE:")) return "@INLINE_SHAPE:" + innerResolved.substring(23);
        if (innerResolved.startsWith("@ARRAY_OF_TS:")) {
            return JsTypeGuardAndAstResolver.normalizeTypeScriptType(innerResolved.substring(13).trim());
        }
        return "@ANY";
    }

    private static String resolvePropOfElementType(
            String propName,
            @Nullable String elemType,
            String innerTag,
            String text,
            int dotPos,
            @Nullable JsSyntaxTree cachedTree,
            @Nullable ScopeTree cachedScopeTree,
            @NonNull Map<String, String> varTypeMap) {
        if (propName == null || propName.isEmpty()) return "@ANY";
        if (elemType != null) {
            if (elemType.startsWith("@INLINE_TS_OBJECT:")) {
                Map<String, String> propMap = JsTypeGuardAndAstResolver.extractObjectTypePropertyMap(elemType.substring(18));
                String pt = propMap.get(propName);
                if (pt != null) return JsTypeGuardAndAstResolver.normalizeTypeScriptType(pt);
            }
            if (!elemType.startsWith("@") && cachedTree != null) {
                String astMember = JsTypeGuardAndAstResolver.resolveMemberTypeFromAst(cachedTree, elemType, propName, null);
                if (astMember != null) return JsTypeGuardAndAstResolver.normalizeTypeScriptType(astMember);
            }
        }
        // Check object-literal array declaration (e.g. `const users = [{ name: "A", age: 25 }]`)
        String rawIter = innerTag.startsWith("@AWAIT_ELEMENT_OF:") ? innerTag.substring(18)
                : (innerTag.startsWith("@ELEMENT_OF:") ? innerTag.substring(12) : "");
        String expr = stripMatchingOuterParens(rawIter);
        if (expr.startsWith("[") && expr.contains("{")) {
            String litProp = resolvePropertyFromObjectLiteralText(expr, propName, cachedTree, cachedScopeTree, varTypeMap);
            if (litProp != null) return litProp;
        }
        if (isSimpleIdentifier(expr) && cachedTree != null && cachedScopeTree != null && text != null) {
            int scope = cachedScopeTree.findScopeAt(dotPos, cachedTree);
            int[] resolved = cachedScopeTree.lookupSymbol(expr, scope, dotPos, cachedTree);
            if (resolved != null) {
                int declId = resolved[1];
                int start = cachedTree.nodeStart[declId];
                int end = Math.min(text.length(), Math.max(start, cachedTree.nodeEnd[declId]));
                if (start >= 0 && start < end) {
                    String declSlice = text.substring(start, end);
                    if (declSlice.contains("{")) {
                        String litProp = resolvePropertyFromObjectLiteralText(declSlice, propName, cachedTree, cachedScopeTree, varTypeMap);
                        if (litProp != null) return litProp;
                    }
                }
            }
        }
        return "@ANY";
    }

    @Nullable
    private static String resolvePropertyFromObjectLiteralText(
            String containerText,
            String propName,
            @Nullable JsSyntaxTree cachedTree,
            @Nullable ScopeTree cachedScopeTree,
            @NonNull Map<String, String> varTypeMap) {
        int braceOpen = containerText.indexOf('{');
        if (braceOpen < 0) return null;
        int braceClose = JsSemanticModelBuilder.findClosingBrace(containerText, braceOpen);
        if (braceClose <= braceOpen) return null;
        String objBody = containerText.substring(braceOpen + 1, braceClose);
        List<String> entries = JsTypeGuardAndAstResolver.splitTopLevelCommas(objBody);
        for (String entry : entries) {
            int colon = entry.indexOf(':');
            if (colon <= 0) continue;
            String key = entry.substring(0, colon).trim();
            if ((key.startsWith("\"") && key.endsWith("\"")) || (key.startsWith("'") && key.endsWith("'"))) {
                key = key.substring(1, key.length() - 1);
            }
            if (propName.equals(key)) {
                String rhs = entry.substring(colon + 1).trim();
                String inferred = JsTypeInference.inferFromText(rhs, cachedTree, cachedScopeTree, varTypeMap);
                if (inferred != null && !"@ANY".equals(inferred)) return inferred;
            }
        }
        return null;
    }

    private static String resolveExprContainerType(
            String expr,
            String text,
            int dotPos,
            @Nullable JsSyntaxTree cachedTree,
            @Nullable ScopeTree cachedScopeTree,
            @NonNull Map<String, String> varTypeMap) {
        if (expr == null || expr.isEmpty()) return null;
        if (isSimpleIdentifier(expr)) {
            if (cachedTree != null && cachedScopeTree != null) {
                int currentScope = cachedScopeTree.findScopeAt(dotPos, cachedTree);
                int[] resolved = cachedScopeTree.lookupSymbol(expr, currentScope, dotPos, cachedTree);
                if (resolved != null) {
                    String ann = cachedTree.nodeTypeAnn[resolved[1]];
                    if (ann != null && !ann.isEmpty()) return ann;
                }
            }
            return varTypeMap.get(expr);
        }
        String inferred = JsTypeInference.inferFromText(expr, cachedTree, cachedScopeTree, varTypeMap);
        if (inferred != null && !"@ANY".equals(inferred)) return inferred;
        if (expr.contains(".") && !expr.contains("(")) {
            int dot = expr.lastIndexOf('.');
            String recv = expr.substring(0, dot).trim();
            String prop = expr.substring(dot + 1).trim();
            String recvType = resolveExprContainerType(recv, text, dotPos, cachedTree, cachedScopeTree, varTypeMap);
            if (recvType != null && !recvType.startsWith("@") && cachedTree != null) {
                String memberType = JsTypeGuardAndAstResolver.resolveMemberTypeFromAst(cachedTree, recvType, prop, null);
                if (memberType != null) return memberType;
            }
        }
        return inferred;
    }

    private static String inferObjectValueType(
            String argExpr,
            String text,
            int dotPos,
            @Nullable JsSyntaxTree cachedTree,
            @Nullable ScopeTree cachedScopeTree,
            @NonNull Map<String, String> varTypeMap) {
        if (argExpr == null || argExpr.isEmpty()) return "any";
        if (argExpr.startsWith("{") && argExpr.endsWith("}")) {
            return inferUniformValueTypeFromObjectBody(argExpr.substring(1, argExpr.length() - 1), cachedTree, cachedScopeTree, varTypeMap);
        }
        if (isSimpleIdentifier(argExpr) && cachedTree != null && cachedScopeTree != null && text != null) {
            int scope = cachedScopeTree.findScopeAt(dotPos, cachedTree);
            int[] resolved = cachedScopeTree.lookupSymbol(argExpr, scope, dotPos, cachedTree);
            if (resolved != null) {
                int declId = resolved[1];
                int start = cachedTree.nodeStart[declId];
                int end = Math.min(text.length(), Math.max(start, cachedTree.nodeEnd[declId]));
                if (start >= 0 && start < end) {
                    String declSlice = text.substring(start, end);
                    int braceOpen = declSlice.indexOf('{');
                    if (braceOpen >= 0) {
                        int braceClose = JsSemanticModelBuilder.findClosingBrace(declSlice, braceOpen);
                        if (braceClose > braceOpen) {
                            return inferUniformValueTypeFromObjectBody(
                                    declSlice.substring(braceOpen + 1, braceClose), cachedTree, cachedScopeTree, varTypeMap);
                        }
                    }
                }
            }
        }
        return "any";
    }

    private static String inferUniformValueTypeFromObjectBody(
            String objBody,
            @Nullable JsSyntaxTree cachedTree,
            @Nullable ScopeTree cachedScopeTree,
            @NonNull Map<String, String> varTypeMap) {
        List<String> entries = JsTypeGuardAndAstResolver.splitTopLevelCommas(objBody);
        String common = null;
        for (String entry : entries) {
            int colon = entry.indexOf(':');
            if (colon <= 0) continue;
            String rhs = entry.substring(colon + 1).trim();
            String t = JsTypeInference.inferFromText(rhs, cachedTree, cachedScopeTree, varTypeMap);
            if (t == null || "@ANY".equals(t)) return "any";
            if (common == null) common = t;
            else if (!common.equals(t)) return "any";
        }
        return common != null ? common : "any";
    }

    private static String unwrapContainerToElementType(
            @Nullable String rawIterType,
            boolean isAwait,
            int iterDeclId,
            @Nullable String text,
            @Nullable JsSyntaxTree cachedTree,
            @Nullable ScopeTree cachedScopeTree,
            @NonNull Map<String, String> varTypeMap) {
        if (rawIterType == null) return "@ANY";
        String iterType = JsTypeGuardAndAstResolver.normalizeTypeScriptType(rawIterType);
        if (iterType == null) return "@ANY";

        String elemType = "@ANY";
        if ("@ARRAY_OF_STRING".equals(iterType)) elemType = "@STRING";
        else if ("@ARRAY_OF_NUMBER".equals(iterType)) elemType = "@NUMBER";
        else if ("@ARRAY_OF_BOOLEAN".equals(iterType)) elemType = "@BOOLEAN";
        else if ("@TYPED_ARRAY".equals(iterType)) elemType = "@NUMBER";
        else if ("@NODE_LIST".equals(iterType) || "@HTML_COLLECTION".equals(iterType)
                || "NodeList".equals(iterType) || "HTMLCollection".equals(iterType)) {
            elemType = "@DOM_ELEMENT";
        } else if (iterType.startsWith("@ARRAY_OF_INLINE_SHAPE:")) elemType = "@INLINE_SHAPE:" + iterType.substring(23);
        else if (iterType.startsWith("@ARRAY_OF_TS:")) elemType = JsTypeGuardAndAstResolver.normalizeTypeScriptType(iterType.substring(13).trim());
        else if (iterType.startsWith("@ARRAY_OF_PROMISE_OF:")) elemType = isAwait ? iterType.substring(21).trim() : "@PROMISE";
        else if ("@ARRAY_OF_PROMISE".equals(iterType)) elemType = isAwait ? "@ANY" : "@PROMISE";
        else if (iterType.startsWith("@SET_OF:")) elemType = JsTypeGuardAndAstResolver.normalizeTypeScriptType(iterType.substring(8).trim());
        else if (iterType.startsWith("@MAP_OF:")) elemType = "@TUPLE_OF_TS:" + iterType.substring(8).trim();
        else if (iterType.startsWith("@ARRAY_OF_TUPLE:")) elemType = "@TUPLE_OF_TS:" + iterType.substring(16).trim();
        else if (iterType.startsWith("@ITERABLE_OF:")) elemType = JsTypeGuardAndAstResolver.normalizeTypeScriptType(iterType.substring(13).trim());
        else if (iterType.startsWith("@ASYNC_ITERABLE_OF:")) {
            elemType = isAwait ? JsTypeGuardAndAstResolver.normalizeTypeScriptType(iterType.substring(19).trim()) : "@PROMISE";
        } else if ("@STRING".equals(iterType) || "string".equals(iterType)) {
            elemType = "@STRING";
        } else if (("@ARRAY".equals(iterType) || "array".equals(iterType)) && iterDeclId > 0 && cachedTree != null && text != null) {
            int start = cachedTree.nodeStart[iterDeclId];
            int end = cachedTree.nodeEnd[iterDeclId];
            if (start >= 0 && end <= text.length() && start < end) {
                String declText = text.substring(start, end);
                int bOpen = declText.indexOf('[');
                if (bOpen != -1) {
                    String arrBody = declText.substring(bOpen + 1).trim();
                    if (arrBody.startsWith("'") || arrBody.startsWith("\"") || arrBody.startsWith("`")) elemType = "@STRING";
                    else if (!arrBody.isEmpty() && Character.isDigit(arrBody.charAt(0))) elemType = "@NUMBER";
                    else if (arrBody.startsWith("Promise.resolve")) {
                        if (isAwait) {
                            int pStart = arrBody.indexOf('(');
                            if (pStart != -1) {
                                String arg = arrBody.substring(pStart + 1).trim();
                                if (arg.startsWith("'") || arg.startsWith("\"") || arg.startsWith("`")) elemType = "@STRING";
                                else if (!arg.isEmpty() && Character.isDigit(arg.charAt(0))) elemType = "@NUMBER";
                            }
                        } else {
                            elemType = "@PROMISE";
                        }
                    }
                }
            }
        }
        if (isAwait) {
            elemType = unwrapPromiseInternalType(elemType);
            if (elemType != null && elemType.startsWith("@PROMISE_OF_TS:")) {
                elemType = JsTypeGuardAndAstResolver.normalizeTypeScriptType(elemType.substring(15).trim());
            } else if (elemType != null && elemType.startsWith("@PROMISE_OF:")) {
                elemType = JsTypeGuardAndAstResolver.normalizeTypeScriptType(elemType.substring(12).trim());
            }
        }
        return elemType;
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

    private static boolean isSimpleIdentifier(String s) {
        if (s == null || s.isEmpty() || !Character.isJavaIdentifierStart(s.charAt(0))) return false;
        for (int i = 1; i < s.length(); i++) {
            if (!Character.isJavaIdentifierPart(s.charAt(i))) return false;
        }
        return true;
    }

    @Nullable
    public static String extractJsDocType(String text, int declStart) {
        int limit = Math.max(0, declStart - 2000);
        String window = text.substring(limit, declStart);
        int commentEndInWindow = window.lastIndexOf("*/");
        if (commentEndInWindow != -1) {
            int commentEnd = limit + commentEndInWindow;
            String between = text.substring(commentEnd + 2, declStart);
            if (between.trim().isEmpty()) {
                int commentStartInWindow = window.lastIndexOf("/**", commentEndInWindow);
                if (commentStartInWindow != -1) {
                    int commentStart = limit + commentStartInWindow;
                    Matcher m = PAT_JSDOC_TYPE.matcher(text.substring(commentStart, commentEnd));
                    if (m.find()) return m.group(1);
                }
            }
        }
        return null;
    }

    @Nullable
    public static String extractJsDocParamType(
            @Nullable String text,
            @Nullable JsSyntaxTree tree,
            int paramNodeId,
            @Nullable String paramName) {
        if (text == null || tree == null || paramNodeId <= 0 || paramNodeId >= tree.nodeCount
                || paramName == null || paramName.isEmpty()) {
            return null;
        }
        int cur = tree.nodeParent[paramNodeId];
        int guard = 0;
        while (cur > 0 && cur < tree.nodeCount && ++guard <= 16) {
            int nt = tree.nodeType[cur];
            if (nt == JsSyntaxTree.N_FUNC_DECL || nt == JsSyntaxTree.N_ARROW_FUNC || nt == JsSyntaxTree.N_METHOD) {
                int declOffset = tree.nodeStart[cur];
                int parent = tree.nodeParent[cur];
                if (parent > 0 && parent < tree.nodeCount && (tree.nodeType[parent] == JsSyntaxTree.N_VAR_DECL || tree.nodeType[parent] == JsSyntaxTree.N_EXPORT)) {
                    declOffset = tree.nodeStart[parent];
                }
                DocCommentParser.DocCommentInfo doc = DocCommentParser.extractDoc(text, declOffset);
                if (doc != null && doc.paramTypes != null) {
                    String pType = doc.paramTypes.get(paramName);
                    if (pType != null && !pType.trim().isEmpty()) {
                        return JsTypeGuardAndAstResolver.normalizeTypeScriptType(pType.trim());
                    }
                }
                return null;
            }
            cur = tree.nodeParent[cur];
        }
        return null;
    }

    public static void inferVariableType(
            String text,
            int afterDeclEnd,
            String varName,
            int scanLimit,
            @Nullable JsSyntaxTree cachedTree,
            @Nullable ScopeTree cachedScopeTree,
            @NonNull ConcurrentHashMap<String, String> varTypeMap,
            @Nullable File currentFile) {
        if (afterDeclEnd >= scanLimit) return;
        int maxEnd = Math.min(afterDeclEnd + 500, scanLimit);
        int eqPos = findDeclarationInitializerEquals(text, afterDeclEnd, maxEnd);

        int colonScan = afterDeclEnd;
        while (colonScan < maxEnd && Character.isWhitespace(text.charAt(colonScan))) colonScan++;
        if (colonScan < maxEnd && text.charAt(colonScan) == ':') {
            int annEnd = (eqPos > colonScan) ? eqPos : maxEnd;
            if (eqPos == -1) {
                for (int k = colonScan + 1; k < maxEnd; k++) {
                    char ch = text.charAt(k);
                    if (ch == ';' || ch == '\n') {
                        annEnd = k;
                        break;
                    }
                }
            }
            String explicitAnn = text.substring(colonScan, annEnd).trim();
            String normExplicit = JsTypeGuardAndAstResolver.normalizeTypeScriptType(explicitAnn);
            if (normExplicit != null && !normExplicit.isEmpty()) {
                varTypeMap.put(varName, explicitAnn);
                return;
            }
        }

        if (eqPos == -1) {
            int p = afterDeclEnd;
            while (p < maxEnd && Character.isWhitespace(text.charAt(p))) p++;
            if (p + 2 < maxEnd && text.charAt(p) == 'o' && text.charAt(p + 1) == 'f' && Character.isWhitespace(text.charAt(p + 2))) {
                p += 3;
                while (p < maxEnd && Character.isWhitespace(text.charAt(p))) p++;
                int iterStart = p;
                while (p < maxEnd && JsChainResolver.isWordChar(text.charAt(p))) p++;
                if (p > iterStart) varTypeMap.put(varName, "@ELEMENT_OF:" + text.substring(iterStart, p));
            } else {
                String assignedType = inferSubsequentAssignmentType(text, afterDeclEnd, varName, scanLimit, cachedTree, cachedScopeTree, varTypeMap);
                if (assignedType != null) {
                    storeInferredVarType(varTypeMap, varName, assignedType);
                }
            }
            return;
        }

        int exprStart = eqPos + 1;
        while (exprStart < maxEnd && Character.isWhitespace(text.charAt(exprStart))) exprStart++;
        if (exprStart >= maxEnd) return;

        String snippet = extractInitializerStatement(text, exprStart, maxEnd);
        if (snippet.isEmpty()) return;

        String inferred = JsTypeInference.inferFromText(snippet, cachedTree, cachedScopeTree, varTypeMap);
        if ((inferred == null || "@ANY".equals(inferred) || "@PROMISE".equals(inferred)) && snippet.startsWith("await ")) {
            String awaited = snippet.substring(6).trim();
            if (awaited.startsWith("fetch(")) {
                inferred = "@RESPONSE";
            } else if (awaited.endsWith(")")) {
                int openP = findMatchingOpenParen(awaited, awaited.length() - 1);
                if (openP > 0) {
                    int cStart = openP - 1;
                    while (cStart >= 0 && (JsChainResolver.isWordChar(awaited.charAt(cStart)) || awaited.charAt(cStart) == '.')) cStart--;
                    String callee = awaited.substring(cStart + 1, openP).trim();
                    if (!callee.isEmpty()) {
                        String resolvedCall = resolveCallReturnType(callee, afterDeclEnd, text, cachedTree, cachedScopeTree, varTypeMap, currentFile);
                        if (resolvedCall != null) inferred = unwrapPromiseInternalType(resolvedCall);
                    }
                }
            }
        } else if ((inferred == null || "@ANY".equals(inferred)) && snippet.endsWith(")")) {
            int openP = findMatchingOpenParen(snippet, snippet.length() - 1);
            if (openP > 0) {
                int cStart = openP - 1;
                while (cStart >= 0 && (JsChainResolver.isWordChar(snippet.charAt(cStart)) || snippet.charAt(cStart) == '.')) cStart--;
                String callee = snippet.substring(cStart + 1, openP).trim();
                if (!callee.isEmpty()) {
                    String resolvedCall = resolveCallReturnType(callee, afterDeclEnd, text, cachedTree, cachedScopeTree, varTypeMap, currentFile);
                    if (resolvedCall != null) inferred = resolvedCall;
                }
            }
        }

        if (inferred != null) {
            storeInferredVarType(varTypeMap, varName, inferred);
        } else if (snippet.startsWith("new ")) {
            String afterNew = snippet.substring(4).trim();
            int paren = afterNew.indexOf('(');
            String cls = paren != -1 ? afterNew.substring(0, paren).trim() : afterNew;
            if (!cls.isEmpty() && JsChainResolver.isWordChar(cls.charAt(0))) varTypeMap.put(varName, cls);
        } else if (snippet.contains("getContext('2d')") || snippet.contains("getContext(\"2d\")")) {
            varTypeMap.put(varName, "canvascontext");
        } else if (snippet.startsWith("document.querySelector") || snippet.startsWith("document.getElementById")
                || snippet.startsWith("document.createElement") || "document.body".equals(snippet)
                || "document.documentElement".equals(snippet) || "document.head".equals(snippet)
                || "document.activeElement".equals(snippet)) {
            varTypeMap.put(varName, "element");
        } else if (snippet.startsWith("document.querySelectorAll") || snippet.startsWith("document.getElementsBy")) {
            varTypeMap.put(varName, "nodelist");
        } else if (snippet.startsWith("getComputedStyle(") || snippet.startsWith("window.getComputedStyle(")) {
            varTypeMap.put(varName, "css_style_decl");
        }
    }

    private static void storeInferredVarType(@NonNull ConcurrentHashMap<String, String> varTypeMap, String varName, String inferred) {
        if (inferred.startsWith("@ARRAY_OF_") || inferred.startsWith("@TUPLE_OF_")
                || inferred.startsWith("@SET_OF:") || inferred.startsWith("@MAP_OF:")
                || inferred.startsWith("@UNION_TYPES:") || inferred.startsWith("@PROMISE")
                || inferred.startsWith("@REQUIRE:") || inferred.startsWith("@REQUIRE_PROP:")
                || inferred.startsWith("@IMPORT:") || inferred.startsWith("@INLINE_")
                || !inferred.startsWith("@")) {
            varTypeMap.put(varName, inferred);
        } else {
            varTypeMap.put(varName, inferred.substring(1).toLowerCase());
        }
    }

    @Nullable
    private static String inferSubsequentAssignmentType(
            String text,
            int afterDeclEnd,
            String varName,
            int scanLimit,
            @Nullable JsSyntaxTree cachedTree,
            @Nullable ScopeTree cachedScopeTree,
            @NonNull ConcurrentHashMap<String, String> varTypeMap) {
        int searchEnd = Math.min(afterDeclEnd + 1500, scanLimit);
        if (afterDeclEnd >= searchEnd) return null;
        String window = text.substring(afterDeclEnd, searchEnd);
        Matcher m = Pattern.compile("(?<![.\\w$])" + Pattern.quote(varName) + "\\s*=\\s*([^=;\n][^;\n]*)").matcher(window);
        while (m.find()) {
            int eqIdx = window.indexOf('=', m.start());
            if (eqIdx > 0 && (window.charAt(eqIdx - 1) == '!' || window.charAt(eqIdx - 1) == '<' || window.charAt(eqIdx - 1) == '>')) {
                continue;
            }
            String rhs = m.group(1).trim();
            if (rhs.isEmpty() || rhs.startsWith(">")) continue;
            String inferred = JsTypeInference.inferFromText(rhs, cachedTree, cachedScopeTree, varTypeMap);
            if (inferred != null && !"@ANY".equals(inferred)) {
                return inferred;
            }
        }
        return null;
    }

    private static int findDeclarationInitializerEquals(String text, int start, int maxEnd) {
        int angleDepth = 0;
        int parenDepth = 0;
        int bracketDepth = 0;
        int braceDepth = 0;
        boolean inTypeAnnotation = false;
        char inQuote = 0;

        for (int i = start; i < maxEnd; i++) {
            char c = text.charAt(i);
            if (inQuote != 0) {
                if (c == '\\') {
                    i++;
                    continue;
                }
                if (c == inQuote) inQuote = 0;
                continue;
            }
            if (c == '\'' || c == '"' || c == '`') {
                if (!inTypeAnnotation) return -1;
                inQuote = c;
                continue;
            }
            if (inTypeAnnotation) {
                if (c == '<') angleDepth++;
                else if (c == '>' && angleDepth > 0) angleDepth--;
                else if (c == '(') parenDepth++;
                else if (c == ')' && parenDepth > 0) parenDepth--;
                else if (c == ')' && parenDepth == 0 && braceDepth == 0 && bracketDepth == 0 && angleDepth == 0) return -1;
                else if (c == '[') bracketDepth++;
                else if (c == ']' && bracketDepth > 0) bracketDepth--;
                else if (c == '{') braceDepth++;
                else if (c == '}' && braceDepth > 0) braceDepth--;
                else if (angleDepth == 0 && parenDepth == 0 && bracketDepth == 0 && braceDepth == 0) {
                    if (c == '=') {
                        if (i + 1 < maxEnd && (text.charAt(i + 1) == '>' || text.charAt(i + 1) == '=')) {
                            i++;
                            continue;
                        }
                        return i;
                    }
                    if (c == ';' || c == '\n' || c == ',') return -1;
                }
                continue;
            }
            if (c == ':') {
                inTypeAnnotation = true;
                continue;
            }
            if (c == '=') {
                if (i + 1 < maxEnd && (text.charAt(i + 1) == '>' || text.charAt(i + 1) == '=')) return -1;
                return i;
            }
            if (c == ';' || c == '\n' || c == ',' || c == ')' || c == '{' || c == '}') return -1;
        }
        return -1;
    }

    private static String extractInitializerStatement(String text, int start, int maxEnd) {
        int braceDepth = 0;
        int bracketDepth = 0;
        int parenDepth = 0;
        char inQuote = 0;
        for (int i = start; i < maxEnd; i++) {
            char c = text.charAt(i);
            if (inQuote != 0) {
                if (c == '\\') {
                    i++;
                    continue;
                }
                if (c == inQuote) inQuote = 0;
                continue;
            }
            if (c == '\'' || c == '"' || c == '`') inQuote = c;
            else if (c == '{') braceDepth++;
            else if (c == '}' && braceDepth > 0) braceDepth--;
            else if (c == '[') bracketDepth++;
            else if (c == ']' && bracketDepth > 0) bracketDepth--;
            else if (c == '(') parenDepth++;
            else if (c == ')' && parenDepth > 0) parenDepth--;
            else if (braceDepth == 0 && bracketDepth == 0 && parenDepth == 0 && (c == ';' || c == '\n')) {
                return text.substring(start, i).trim();
            }
        }
        return text.substring(start, maxEnd).trim();
    }

    @Nullable
    private static String extractEventArgNearCall(@Nullable String text, int callStart) {
        if (text == null || callStart < 0 || callStart >= text.length()) return null;
        int openParen = text.indexOf('(', callStart);
        if (openParen < 0 || openParen - callStart > 120) return null;
        int i = openParen + 1;
        while (i < text.length() && Character.isWhitespace(text.charAt(i))) i++;
        if (i >= text.length()) return null;
        char q = text.charAt(i);
        if (q != '\'' && q != '"') return null;
        int end = text.indexOf(q, i + 1);
        return (end > i + 1 && end - i < 64) ? text.substring(i + 1, end).trim() : null;
    }

    @Nullable
    private static String matchAssignedDomEventCallback(
            Pattern pattern, String snippet, String paramName) {
        Matcher m = pattern.matcher(snippet);
        int lastStart = -1;
        int lastBodyStart = -1;
        String lastEv = null;
        while (m.find()) {
            String candidateParam = m.group(2) != null ? m.group(2)
                    : (m.group(3) != null ? m.group(3) : m.group(4));
            if (paramName.equals(candidateParam)) {
                lastStart = m.start();
                lastBodyStart = m.end();
                lastEv = m.group(1);
            }
        }
        if (lastStart == -1 || lastEv == null) return null;
        if (isInsideAssignedHandlerBody(snippet, lastBodyStart)) {
            return mapEventNameToDomEventType(lastEv);
        }
        return null;
    }

    private static boolean isInsideAssignedHandlerBody(String snippet, int bodyStart) {
        int i = Math.max(0, bodyStart);
        while (i < snippet.length() && Character.isWhitespace(snippet.charAt(i))) i++;
        if (i < snippet.length() && snippet.charAt(i) == '{') {
            int depth = 0;
            char quote = 0;
            for (; i < snippet.length(); i++) {
                char c = snippet.charAt(i);
                if (quote != 0) {
                    if (c == '\\') { i++; continue; }
                    if (c == quote) quote = 0;
                } else {
                    if (c == '\'' || c == '"' || c == '`') quote = c;
                    else if (c == '{') depth++;
                    else if (c == '}') {
                        depth--;
                        if (depth <= 0) return false;
                    }
                }
            }
            return depth > 0;
        }
        // Concise single-expression arrow callback `(e) => e.target...`: active while on same statement
        for (int j = i; j < snippet.length(); j++) {
            char c = snippet.charAt(j);
            if (c == ';' || c == '\n' || c == '\r') return false;
        }
        return true;
    }

    private static String mapEventNameToDomEventType(@Nullable String rawEventName) {
        if (rawEventName == null || rawEventName.isEmpty()) return "@DOM_EVENT";
        String name = rawEventName.toLowerCase(Locale.ROOT);
        switch (name) {
            case "click":
            case "dblclick":
            case "mousedown":
            case "mouseup":
            case "mousemove":
            case "mouseenter":
            case "mouseleave":
            case "mouseover":
            case "mouseout":
            case "contextmenu":
                return "@DOM_EVENT:MouseEvent";
            case "pointerdown":
            case "pointerup":
            case "pointermove":
            case "pointerenter":
            case "pointerleave":
            case "pointerover":
            case "pointerout":
            case "pointercancel":
                return "@DOM_EVENT:PointerEvent";
            case "keydown":
            case "keyup":
            case "keypress":
                return "@DOM_EVENT:KeyboardEvent";
            case "change":
                return "@DOM_EVENT:Event";
            case "input":
            case "beforeinput":
                return "@DOM_EVENT:InputEvent";
            case "submit":
                return "@DOM_EVENT:SubmitEvent";
            case "focus":
            case "blur":
            case "focusin":
            case "focusout":
                return "@DOM_EVENT:FocusEvent";
            case "wheel":
                return "@DOM_EVENT:WheelEvent";
            case "touchstart":
            case "touchmove":
            case "touchend":
            case "touchcancel":
                return "@DOM_EVENT:TouchEvent";
            case "drag":
            case "dragstart":
            case "dragend":
            case "dragenter":
            case "dragleave":
            case "dragover":
            case "drop":
                return "@DOM_EVENT:DragEvent";
            case "copy":
            case "cut":
            case "paste":
                return "@DOM_EVENT:ClipboardEvent";
            case "message":
            case "messageerror":
                return "@DOM_EVENT:MessageEvent";
            case "storage":
                return "@DOM_EVENT:StorageEvent";
            case "error":
                return "@DOM_EVENT:ErrorEvent";
            default:
                return "@DOM_EVENT";
        }
    }
}
