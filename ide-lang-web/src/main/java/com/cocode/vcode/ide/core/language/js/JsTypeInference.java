package com.cocode.vcode.ide.core.language.js;

import com.cocode.vcode.ide.core.diagnostic.util.TokenStream;
import com.cocode.vcode.ide.core.language.js.completion.JsTypeGuardAndAstResolver;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * High-performance expression type inference engine for JavaScript and TypeScript.
 * Evaluates token spans directly without AST allocation overhead, with text-based fallback
 * for autocomplete snippets and LSP hover/completion pipelines.
 */
public final class JsTypeInference {

    private JsTypeInference() {
    }

    public static String inferFromTokens(String source, TokenStream stream, int startTok, int endTok, JsSyntaxTree tree, ScopeTree scopeTree) {
        return inferFromTokens(source, stream, startTok, endTok, tree, scopeTree, null);
    }

    public static String inferFromTokens(String source, TokenStream stream, int startTok, int endTok, JsSyntaxTree tree, ScopeTree scopeTree, Map<String, String> varTypeMap) {
        if (source == null || stream == null || startTok >= endTok || startTok < 0) {
            return null;
        }

        int start = skipWs(stream, startTok, endTok);
        int end = skipTrailingExpressionTerminators(source, stream, start, endTok);
        if (start >= end) return null;

        // 1. TypeScript 'as <type>' cast at top level (e.g. `expr as number`)
        String asCast = checkAsCast(source, stream, start, end);
        if (asCast != null) {
            return asCast;
        }

        // 2. Unwrap enclosing outer parentheses: e.g. `((10 - 6) * 3)` -> `(10 - 6) * 3`
        boolean unwrapped;
        do {
            unwrapped = false;
            if (start < end && stream.types[start] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[start]) == '(') {
                int matchingClose = findMatchingParen(source, stream, start, end);
                if (matchingClose != -1) {
                    int after = skipWs(stream, skipToken(stream, matchingClose), end);
                    if (after >= end) {
                        start = skipWs(stream, skipToken(stream, start), matchingClose);
                        end = skipTrailingExpressionTerminators(source, stream, start, matchingClose);
                        unwrapped = true;
                    }
                }
            }
        } while (unwrapped && start < end);

        if (start >= end) return null;

        // Re-check 'as' cast after parens unwrap in case inner expression had cast
        asCast = checkAsCast(source, stream, start, end);
        if (asCast != null) {
            return asCast;
        }

        // 3. Scan for top-level binary and relational operators (depth 0)
        String opInferred = scanTopLevelOperators(source, stream, start, end, tree, scopeTree, varTypeMap);
        if (opInferred != null) {
            return opInferred;
        }

        // 4. Unary prefix operators at start of expression
        byte firstType = stream.types[start];
        if (firstType == TokenStream.TK_KEYWORD) {
            String kw = getWord(source, stream, start);
            if ("typeof".equals(kw)) return "@STRING";
            if ("void".equals(kw)) return "@UNDEFINED";
            if ("await".equals(kw)) {
                int nextTok = skipWs(stream, skipToken(stream, start), end);
                String innerType = inferFromTokens(source, stream, nextTok, end, tree, scopeTree, varTypeMap);
                if (innerType != null) {
                    if (innerType.startsWith("@PROMISE<") && innerType.endsWith(">")) {
                        return innerType.substring(9, innerType.length() - 1);
                    } else if (innerType.startsWith("@PROMISE_OF_TS:")) {
                        return innerType.substring(15);
                    } else if (innerType.startsWith("@PROMISE_INLINE_SHAPE:")) {
                        return "@INLINE_SHAPE:" + innerType.substring(22);
                    } else if ("@PROMISE".equals(innerType)) {
                        return "@ANY";
                    }
                    return innerType;
                }
            }
        } else if (firstType == TokenStream.TK_OPERATOR) {
            char opChar = source.charAt(stream.tokenStart[start]);
            if (opChar == '!') return "@BOOLEAN";
            if (opChar == '+' || opChar == '-' || opChar == '~') return "@NUMBER";
        }

        // 5. 'new' constructor calls: e.g. `new Date()`, `new Box<User>(u)`, `new mod.Api('url')`
        // Only short-circuit when the entire expression is the `new` call itself (no trailing `.method()` or `[idx]`).
        if (firstType == TokenStream.TK_KEYWORD && "new".equals(getWord(source, stream, start))) {
            int nextTok = skipWs(stream, skipToken(stream, start), end);
            if (nextTok < end && (stream.types[nextTok] == TokenStream.TK_IDENTIFIER || stream.types[nextTok] == TokenStream.TK_KEYWORD)) {
                int clsStartOffset = stream.tokenStart[nextTok];
                int scan = skipWs(stream, skipToken(stream, nextTok), end);
                while (scan < end && stream.types[scan] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[scan]) == '.') {
                    int seg = skipWs(stream, skipToken(stream, scan), end);
                    if (seg < end && (stream.types[seg] == TokenStream.TK_IDENTIFIER || stream.types[seg] == TokenStream.TK_KEYWORD)) {
                        scan = skipWs(stream, skipToken(stream, seg), end);
                    } else {
                        break;
                    }
                }
                int clsEndTok = scan;
                String cls = source.substring(clsStartOffset, stream.tokenStart[clsEndTok < stream.length ? clsEndTok : end - 1]).trim();
                if (clsEndTok >= end) {
                    cls = source.substring(clsStartOffset, skipToken(stream, end - 1)).trim();
                } else {
                    int prev = skipTrailingWs(stream, start, clsEndTok);
                    cls = prev > nextTok ? source.substring(clsStartOffset, skipToken(stream, prev - 1)).trim() : getWord(source, stream, nextTok);
                }
                String genericSuffix = "";
                if (scan < end && stream.types[scan] == TokenStream.TK_OPERATOR && "<".equals(getWord(source, stream, scan))) {
                    int afterGeneric = skipBalancedGenericTypeArgs(source, stream, scan, end);
                    if (afterGeneric > scan) {
                        int gPrev = skipTrailingWs(stream, scan, afterGeneric);
                        if (gPrev > scan) {
                            genericSuffix = source.substring(stream.tokenStart[scan], skipToken(stream, gPrev - 1)).trim();
                        }
                        scan = afterGeneric;
                    }
                }
                int afterCtor = scan;
                if (afterCtor < end && stream.types[afterCtor] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[afterCtor]) == '(') {
                    int closeP = findMatchingParen(source, stream, afterCtor, end);
                    if (closeP != -1) {
                        afterCtor = skipWs(stream, skipToken(stream, closeP), end);
                    }
                }
                if (afterCtor >= end) {
                    switch (cls) {
                        case "Date": return "@DATE";
                        case "RegExp": return "@REGEXP";
                        case "Map": return inferNewMapType(source, stream, nextTok, end, tree, scopeTree, varTypeMap);
                        case "Set": return inferNewSetType(source, stream, nextTok, end, tree, scopeTree, varTypeMap);
                        case "Promise": return "@PROMISE";
                        case "Int8Array":
                        case "Uint8Array":
                        case "Uint8ClampedArray":
                        case "Int16Array":
                        case "Uint16Array":
                        case "Int32Array":
                        case "Uint32Array":
                        case "Float32Array":
                        case "Float64Array":
                        case "BigInt64Array":
                        case "BigUint64Array":
                            return "@TYPED_ARRAY";
                        case "URL": return "@URL";
                        case "URLSearchParams": return "@URLSEARCHPARAMS";
                        case "FormData": return "@FORMDATA";
                        case "Headers": return "@HEADERS";
                        case "Request": return "@REQUEST";
                        case "Response": return "@RESPONSE";
                        case "Blob": return "@BLOB";
                        case "AbortController": return "@ABORT_CONTROLLER";
                        case "Error":
                        case "TypeError":
                        case "RangeError":
                        case "SyntaxError":
                        case "ReferenceError":
                            return "@ERROR";
                        case "Number": return "@NUMBER";
                        case "String": return "@STRING";
                        case "Boolean": return "@BOOLEAN";
                        case "Array": return "@ARRAY";
                        default: return genericSuffix.isEmpty() ? cls : cls + genericSuffix;
                    }
                }
            }
        }

        // 6. Global built-in calls and runtime functions
        String assignShape = inferObjectAssignShape(source, stream, start, end, tree, scopeTree, varTypeMap);
        if (assignShape != null) {
            return assignShape;
        }
        String builtinType = JsBuiltinReturnInference.checkBuiltinCalls(source, stream, start, end, tree, scopeTree, varTypeMap);
        if (builtinType != null) {
            return builtinType;
        }

        // 7. Literals (only when standalone; chained calls like `"a,b".split(",")` fall through to step 8)
        int afterLiteral = skipWs(stream, skipToken(stream, start), end);
        if (afterLiteral >= end) {
            if (firstType == TokenStream.TK_STRING) {
                return "@STRING";
            }
            if (firstType == TokenStream.TK_TEMPLATE || source.charAt(stream.tokenStart[start]) == '`') {
                return "@STRING";
            }
            if (firstType == TokenStream.TK_NUMBER) {
                return "@NUMBER";
            }
            if (firstType == TokenStream.TK_REGEX) {
                return "@REGEXP";
            }
            if (firstType == TokenStream.TK_KEYWORD) {
                String kw = getWord(source, stream, start);
                if ("true".equals(kw) || "false".equals(kw)) return "@BOOLEAN";
                if ("null".equals(kw)) return "@NULL";
                if ("undefined".equals(kw)) return "@UNDEFINED";
                if ("async".equals(kw)) return "@PROMISE";
            }
        }

        // Regex literal starting with '/'
        if (source.charAt(stream.tokenStart[start]) == '/') {
            int after = skipToken(stream, start);
            if (after >= end || (firstType == TokenStream.TK_REGEX)) {
                return "@REGEXP";
            }
        }

        // Array literal: `[...]`
        if (firstType == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[start]) == '[') {
            return inferArrayLiteralType(source, stream, start, end);
        }

        // Object literal: `{...}`
        if (firstType == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[start]) == '{') {
            return inferObjectLiteralShape(source, stream, start, end, tree, scopeTree, varTypeMap);
        }

        // 8. Chained HOF & method calls: e.g. `users.filter(...).map(u => u.name)`, `str.toUpperCase()`
        String hofType = inferHigherOrderMethodReturn(source, stream, start, end, tree, scopeTree, varTypeMap);
        if (hofType != null) {
            return hofType;
        }
        String chainType = JsBuiltinReturnInference.checkMethodCallReturn(source, stream, start, end, tree, scopeTree, varTypeMap);
        if (chainType != null) {
            return chainType;
        }
        String astMemberType = inferChainedAstMemberReturn(source, stream, start, end, tree, scopeTree, varTypeMap);
        if (astMemberType != null) {
            return astMemberType;
        }

        // 9. CommonJS require: `require('...')`
        if (firstType == TokenStream.TK_IDENTIFIER && "require".equals(getWord(source, stream, start))) {
            int paren = skipWs(stream, skipToken(stream, start), end);
            if (paren < end && source.charAt(stream.tokenStart[paren]) == '(') {
                int arg = skipWs(stream, skipToken(stream, paren), end);
                if (arg < end && stream.types[arg] == TokenStream.TK_STRING) {
                    String raw = getWord(source, stream, arg);
                    if (raw.length() >= 2) {
                        return "@REQUIRE:" + raw.substring(1, raw.length() - 1);
                    }
                }
            }
        }

        // 10. Single identifier variable aliasing / scope resolution
        if (firstType == TokenStream.TK_IDENTIFIER || (firstType == TokenStream.TK_KEYWORD && !"var".equals(getWord(source, stream, start)) && !"let".equals(getWord(source, stream, start)) && !"const".equals(getWord(source, stream, start)))) {
            int nextTok = skipWs(stream, skipToken(stream, start), end);
            if (nextTok >= end) {
                String id = getWord(source, stream, start);
                return resolveIdentifierType(id, tree, scopeTree, varTypeMap);
            }
        }

        return null;
    }

    private static String inferHigherOrderMethodReturn(
            String source,
            TokenStream stream,
            int start,
            int end,
            JsSyntaxTree tree,
            ScopeTree scopeTree,
            Map<String, String> varTypeMap) {
        int lastTok = skipTrailingWs(stream, start, end);
        if (lastTok <= start) return null;
        int closeParen = stream.tokenStart[lastTok - 1];
        if (closeParen < start || source.charAt(stream.tokenStart[closeParen]) != ')') return null;

        int openParen = -1;
        int pDepth = 0;
        for (int k = closeParen; k >= start; k--) {
            if (stream.types[k] == TokenStream.TK_PUNCT) {
                char c = source.charAt(stream.tokenStart[k]);
                if (c == ')') pDepth++;
                else if (c == '(') {
                    pDepth--;
                    if (pDepth == 0) {
                        openParen = k;
                        break;
                    }
                }
            }
        }
        if (openParen <= start) return null;

        int beforeOpen = skipTrailingWs(stream, start, openParen);
        if (beforeOpen <= start) return null;
        int methodTok = stream.tokenStart[beforeOpen - 1];
        if (methodTok <= start || (stream.types[methodTok] != TokenStream.TK_IDENTIFIER && stream.types[methodTok] != TokenStream.TK_KEYWORD)) {
            return null;
        }
        String methodName = getWord(source, stream, methodTok);
        boolean isPreserving = "filter".equals(methodName) || "slice".equals(methodName)
                || "concat".equals(methodName) || "reverse".equals(methodName)
                || "sort".equals(methodName) || "toSorted".equals(methodName) || "toReversed".equals(methodName);
        boolean isElementUnwrap = "find".equals(methodName) || "findLast".equals(methodName)
                || "pop".equals(methodName) || "shift".equals(methodName) || "at".equals(methodName);
        boolean isMap = "map".equals(methodName) || "flatMap".equals(methodName);
        boolean isThen = "then".equals(methodName);
        if (!isPreserving && !isElementUnwrap && !isMap && !isThen) return null;

        int beforeMethod = skipTrailingWs(stream, start, methodTok);
        if (beforeMethod <= start) return null;
        int dotTok = stream.tokenStart[beforeMethod - 1];
        if (dotTok <= start || stream.types[dotTok] != TokenStream.TK_PUNCT || source.charAt(stream.tokenStart[dotTok]) != '.') {
            return null;
        }

        String recvType = inferFromTokens(source, stream, start, dotTok, tree, scopeTree, varTypeMap);
        if (recvType == null || "@ANY".equals(recvType)) return null;

        if (isPreserving) {
            if ("@ITERATOR".equals(recvType) && "filter".equals(methodName)) {
                return "@ITERATOR";
            }
            if (recvType.startsWith("@ARRAY_OF_") || recvType.startsWith("@TUPLE_OF_")
                    || "@NODE_LIST".equals(recvType) || "@TYPED_ARRAY".equals(recvType) || "@ARRAY".equals(recvType)) {
                return recvType;
            }
            return null;
        }

        String elemType = unwrapArrayElementTypeTag(recvType);
        if (isElementUnwrap) {
            return elemType;
        }

        String argText = source.substring(stream.tokenStart[openParen] + 1, stream.tokenStart[closeParen]).trim();
        if (isThen) {
            if ("@PROMISE<@RESPONSE>".equals(recvType)) {
                if (argText.contains(".json(")) return "@PROMISE<@JSON_DATA>";
                if (argText.contains(".text(")) return "@PROMISE_OF_TS:@STRING";
            }
            String unwrapped = unwrapPromiseTypeTag(recvType);
            String cbRet = inferCallbackBodyReturnType(argText, unwrapped, tree, scopeTree, varTypeMap);
            if (cbRet != null && !"@ANY".equals(cbRet)) {
                return cbRet.startsWith("@PROMISE") ? cbRet : "@PROMISE_OF_TS:" + cbRet;
            }
            return "@PROMISE";
        }

        if (isMap) {
            if ("@ITERATOR".equals(recvType)) {
                return "@ITERATOR";
            }
            String cbRet = inferCallbackBodyReturnType(argText, elemType, tree, scopeTree, varTypeMap);
            if (cbRet != null && !"@ANY".equals(cbRet)) {
                if ("flatMap".equals(methodName) && cbRet.startsWith("@ARRAY_OF_")) return cbRet;
                return wrapElementTypeAsArrayTag(cbRet);
            }
            return "@ARRAY";
        }
        return null;
    }

    private static int skipBalancedGenericTypeArgs(String source, TokenStream stream, int angleTok, int end) {
        if (angleTok < 0 || angleTok >= end || !"<".equals(getWord(source, stream, angleTok))) {
            return -1;
        }
        int depth = 0;
        int scan = angleTok;
        while (scan < end) {
            byte t = stream.types[scan];
            if (t == TokenStream.TK_PUNCT) {
                char c = source.charAt(stream.tokenStart[scan]);
                if (c == ';' || c == '{' || c == '}' || c == '(' || c == ')') {
                    return -1;
                }
            } else if (t == TokenStream.TK_OPERATOR) {
                int sOff = stream.tokenStart[scan];
                int eOff = (scan + 1 < stream.length) ? stream.tokenStart[scan + 1] : source.length();
                for (int k = sOff; k < eOff && k < source.length(); k++) {
                    char c = source.charAt(k);
                    if (c == '<') depth++;
                    else if (c == '>') depth--;
                }
                if (depth <= 0) {
                    int after = skipWs(stream, skipToken(stream, scan), end);
                    if (after >= end) return after;
                    char nextC = source.charAt(stream.tokenStart[after]);
                    if (nextC == '(' || nextC == '.') {
                        return after;
                    }
                    return -1;
                }
            }
            scan = skipToken(stream, scan);
        }
        return -1;
    }

    private static String inferChainedAstMemberReturn(
            String source,
            TokenStream stream,
            int start,
            int end,
            JsSyntaxTree tree,
            ScopeTree scopeTree,
            Map<String, String> varTypeMap) {
        if (tree == null) return null;
        int lastTok = skipTrailingWs(stream, start, end);
        if (lastTok <= start) return null;
        int tailTok = stream.tokenStart[lastTok - 1];
        if (tailTok < start) return null;

        int memberTok = tailTok;
        if (stream.types[tailTok] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[tailTok]) == ')') {
            int openParen = -1;
            int pDepth = 0;
            for (int k = tailTok; k >= start; k--) {
                if (stream.types[k] == TokenStream.TK_PUNCT) {
                    char c = source.charAt(stream.tokenStart[k]);
                    if (c == ')') pDepth++;
                    else if (c == '(') {
                        pDepth--;
                        if (pDepth == 0) {
                            openParen = k;
                            break;
                        }
                    }
                }
            }
            if (openParen <= start) return null;
            int beforeOpen = skipTrailingWs(stream, start, openParen);
            if (beforeOpen <= start) return null;
            memberTok = stream.tokenStart[beforeOpen - 1];
        }

        if (memberTok <= start || (stream.types[memberTok] != TokenStream.TK_IDENTIFIER && stream.types[memberTok] != TokenStream.TK_KEYWORD)) {
            return null;
        }
        int beforeMember = skipTrailingWs(stream, start, memberTok);
        if (beforeMember <= start) return null;
        int dotTok = stream.tokenStart[beforeMember - 1];
        if (dotTok <= start || stream.types[dotTok] != TokenStream.TK_PUNCT || source.charAt(stream.tokenStart[dotTok]) != '.') {
            return null;
        }

        String memberName = getWord(source, stream, memberTok);
        String recvType = inferFromTokens(source, stream, start, dotTok, tree, scopeTree, varTypeMap);
        if (recvType == null || recvType.isEmpty() || recvType.startsWith("@") || "@ANY".equals(recvType)) {
            return null;
        }
        String resolved = JsTypeGuardAndAstResolver.resolveMemberTypeFromAst(tree, recvType, memberName, null);
        return resolved != null ? JsTypeGuardAndAstResolver.normalizeTypeScriptType(resolved) : null;
    }

    private static String unwrapArrayElementTypeTag(String recvType) {
        if (recvType == null) return "@ANY";
        if ("@ARRAY_OF_STRING".equals(recvType)) return "@STRING";
        if ("@ARRAY_OF_NUMBER".equals(recvType)) return "@NUMBER";
        if ("@ARRAY_OF_BOOLEAN".equals(recvType)) return "@BOOLEAN";
        if ("@TYPED_ARRAY".equals(recvType)) return "@NUMBER";
        if ("@NODE_LIST".equals(recvType) || "@HTML_COLLECTION".equals(recvType)) return "@DOM_ELEMENT";
        if (recvType.startsWith("@ARRAY_OF_INLINE_SHAPE:")) return "@INLINE_SHAPE:" + recvType.substring(23);
        if (recvType.startsWith("@ARRAY_OF_TS:")) return recvType.substring(13).trim();
        if (recvType.startsWith("@SET_OF:")) return recvType.substring(8).trim();
        return "@ANY";
    }

    private static String unwrapPromiseTypeTag(String recvType) {
        if (recvType == null) return "@ANY";
        if ("@PROMISE<@RESPONSE>".equals(recvType)) return "@RESPONSE";
        if (recvType.startsWith("@PROMISE<") && recvType.endsWith(">")) return recvType.substring(9, recvType.length() - 1);
        if (recvType.startsWith("@PROMISE_OF_TS:")) return recvType.substring(15).trim();
        if (recvType.startsWith("@PROMISE_INLINE_SHAPE:")) return "@INLINE_SHAPE:" + recvType.substring(22);
        return "@ANY";
    }

    private static String wrapElementTypeAsArrayTag(String elemType) {
        if ("@STRING".equals(elemType) || "string".equals(elemType)) return "@ARRAY_OF_STRING";
        if ("@NUMBER".equals(elemType) || "number".equals(elemType)) return "@ARRAY_OF_NUMBER";
        if ("@BOOLEAN".equals(elemType) || "boolean".equals(elemType)) return "@ARRAY_OF_BOOLEAN";
        if (elemType.startsWith("@INLINE_SHAPE:")) return "@ARRAY_OF_INLINE_SHAPE:" + elemType.substring(14);
        return "@ARRAY_OF_TS:" + elemType;
    }

    private static String inferCallbackBodyReturnType(
            String cbText,
            String paramType,
            JsSyntaxTree tree,
            ScopeTree scopeTree,
            Map<String, String> varTypeMap) {
        if (cbText == null || cbText.isEmpty()) return null;
        String paramName = null;
        String body = null;
        int arrowIdx = cbText.indexOf("=>");
        if (arrowIdx > 0) {
            String pPart = cbText.substring(0, arrowIdx).trim();
            if (pPart.startsWith("(") && pPart.endsWith(")")) pPart = pPart.substring(1, pPart.length() - 1).trim();
            int comma = pPart.indexOf(',');
            if (comma > 0) pPart = pPart.substring(0, comma).trim();
            int colon = pPart.indexOf(':');
            if (colon > 0) pPart = pPart.substring(0, colon).trim();
            if (!pPart.isEmpty() && Character.isJavaIdentifierStart(pPart.charAt(0))) {
                paramName = pPart;
                body = cbText.substring(arrowIdx + 2).trim();
            }
        } else if (cbText.startsWith("function")) {
            int pOpen = cbText.indexOf('(');
            int pClose = pOpen > 0 ? cbText.indexOf(')', pOpen) : -1;
            int bOpen = pClose > 0 ? cbText.indexOf('{', pClose) : -1;
            if (pOpen > 0 && pClose > pOpen && bOpen > pClose) {
                String pPart = cbText.substring(pOpen + 1, pClose).trim();
                int comma = pPart.indexOf(',');
                if (comma > 0) pPart = pPart.substring(0, comma).trim();
                if (!pPart.isEmpty() && Character.isJavaIdentifierStart(pPart.charAt(0))) {
                    paramName = pPart;
                    body = cbText.substring(bOpen).trim();
                }
            }
        }
        if (paramName == null || body == null || body.isEmpty()) return null;

        String retExpr = body;
        if (retExpr.startsWith("{")) {
            int retIdx = retExpr.indexOf("return ");
            if (retIdx < 0) return null;
            int semi = retExpr.indexOf(';', retIdx + 7);
            int rBrace = retExpr.lastIndexOf('}');
            int endIdx = (semi > retIdx) ? semi : (rBrace > retIdx ? rBrace : retExpr.length());
            retExpr = retExpr.substring(retIdx + 7, endIdx).trim();
        } else if (retExpr.startsWith("(") && retExpr.endsWith(")")) {
            retExpr = retExpr.substring(1, retExpr.length() - 1).trim();
        }
        if (retExpr.isEmpty()) return null;

        if (retExpr.startsWith(paramName + ".") && paramType != null && !"@ANY".equals(paramType)) {
            String prop = retExpr.substring(paramName.length() + 1).trim();
            if (prop.indexOf('.') < 0 && prop.indexOf('(') < 0 && tree != null) {
                if (paramType.startsWith("@INLINE_SHAPE:")) {
                    for (int i = 1; i < tree.nodeCount; i++) {
                        if (tree.nodeType[i] == JsSyntaxTree.N_PROPERTY && prop.equals(tree.nodeName[i])
                                && tree.nodeTypeAnn[i] != null && !tree.nodeTypeAnn[i].isEmpty()) {
                            return tree.nodeTypeAnn[i];
                        }
                    }
                } else if (!paramType.startsWith("@")) {
                    for (int i = 1; i < tree.nodeCount; i++) {
                        if (paramType.equals(tree.nodeName[i]) && (tree.nodeType[i] == JsSyntaxTree.N_CLASS_DECL || tree.nodeType[i] == JsSyntaxTree.N_INTERFACE)) {
                            int c = tree.nodeChild[i];
                            while (c > 0 && c < tree.nodeCount) {
                                if (prop.equals(tree.nodeName[c]) && tree.nodeTypeAnn[c] != null) return tree.nodeTypeAnn[c];
                                c = tree.nodeSibling[c];
                            }
                        }
                    }
                }
            }
        }

        java.util.HashMap<String, String> aug = new java.util.HashMap<>();
        if (varTypeMap != null) aug.putAll(varTypeMap);
        if (paramType != null) aug.put(paramName, paramType);
        return inferFromText(retExpr, tree, scopeTree, aug);
    }

    public static String inferFromText(String exprText, JsSyntaxTree tree, ScopeTree scopeTree, Map<String, String> varTypeMap) {
        if (exprText == null) return null;
        String trimmed = exprText.trim();
        if (trimmed.isEmpty()) return null;
        if (trimmed.endsWith(";")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1).trim();
        }
        if (trimmed.isEmpty()) return null;

        TokenStream stream = JsLexer.tokenize(trimmed);
        return inferFromTokens(trimmed, stream, 0, stream.length, tree, scopeTree, varTypeMap);
    }

    public static String toDisplayType(String internal) {
        if (internal == null || internal.isEmpty()) return null;
        switch (internal) {
            case "@NUMBER":
                return "number";
            case "@STRING":
                return "string";
            case "@BOOLEAN":
                return "boolean";
            case "@ARRAY":
                return "any[]";
            case "@REGEXP":
                return "RegExp";
            case "@DATE":
                return "Date";
            case "@PROMISE":
                return "Promise<any>";
            case "@MAP":
                return "Map<any, any>";
            case "@SET":
                return "Set<any>";
            case "@ERROR":
                return "Error";
            case "@OBJECT":
                return "object";
            case "@NULL":
                return "null";
            case "@UNDEFINED":
                return "undefined";
            case "@ARRAY_OF_NUMBER":
                return "number[]";
            case "@ARRAY_OF_STRING":
                return "string[]";
            case "@ARRAY_OF_BOOLEAN":
                return "boolean[]";
            default:
                if (internal.startsWith("@ARRAY_OF_PROMISE_OF:")) {
                    return "Promise<" + toDisplayType(internal.substring(21)) + ">[]";
                }
                if (internal.startsWith("@ARRAY_OF_PROMISE")) {
                    return "Promise<any>[]";
                }
                if (internal.startsWith("@ARRAY_OF_INLINE_SHAPE:")) {
                    return "{ " + internal.substring(23).replace(",", ", ") + " }[]";
                }
                if (internal.startsWith("@ARRAY_OF_")) {
                    return toDisplayType(internal.substring(10)) + "[]";
                }
                if (internal.startsWith("@INLINE_SHAPE:")) {
                    return "{ " + internal.substring(14).replace(",", ", ") + " }";
                }
                if (internal.startsWith("@UNION_TYPES:")) {
                    String[] parts = internal.substring(13).split(",");
                    StringBuilder sb = new StringBuilder();
                    for (String part : parts) {
                        String disp = toDisplayType(part.trim());
                        if (disp != null && !disp.isEmpty()) {
                            if (sb.length() > 0) sb.append(" | ");
                            sb.append(disp);
                        }
                    }
                    return sb.length() > 0 ? sb.toString() : "any";
                }
                if (internal.startsWith("@REQUIRE:")) {
                    return "any";
                }
                if (internal.startsWith("@")) {
                    return internal.substring(1).toLowerCase();
                }
                return internal;
        }
    }

    public static String normalizeToInternalType(String type) {
        if (type == null || type.isEmpty()) return null;
        if (type.startsWith("@")) return type;
        switch (type.toLowerCase()) {
            case "number":
                return "@NUMBER";
            case "string":
                return "@STRING";
            case "boolean":
                return "@BOOLEAN";
            case "array":
                return "@ARRAY";
            case "date":
                return "@DATE";
            case "regexp":
                return "@REGEXP";
            case "map":
                return "@MAP";
            case "set":
                return "@SET";
            case "promise":
                return "@PROMISE";
            case "error":
                return "@ERROR";
            case "object":
                return "@OBJECT";
            case "null":
                return "@NULL";
            case "undefined":
                return "@UNDEFINED";
            default:
                return type;
        }
    }

    private static String checkAsCast(String source, TokenStream stream, int start, int end) {
        int curr = start;
        int depth = 0;
        int lastAsTok = -1;

        while (curr < end) {
            byte t = stream.types[curr];
            if (t == TokenStream.TK_PUNCT) {
                char c = source.charAt(stream.tokenStart[curr]);
                if (c == '(' || c == '[' || c == '{') depth++;
                else if (c == ')' || c == ']' || c == '}') {
                    if (depth > 0) depth--;
                }
            } else if (depth == 0 && (t == TokenStream.TK_KEYWORD || t == TokenStream.TK_IDENTIFIER)) {
                String w = getWord(source, stream, curr);
                if ("as".equals(w) || "satisfies".equals(w)) {
                    lastAsTok = curr;
                }
            }
            curr = skipToken(stream, curr);
        }

        if (lastAsTok != -1) {
            int afterAs = skipWs(stream, skipToken(stream, lastAsTok), end);
            if (afterAs < end) {
                String castType = getWord(source, stream, afterAs);
                int afterType = skipWs(stream, skipToken(stream, afterAs), end);
                if (afterType < end && "<".equals(getWord(source, stream, afterType))) {
                    int typeStartOffset = stream.tokenStart[afterAs];
                    int angleDepth = 0;
                    int scan = afterType;
                    int typeEndOffset = skipToken(stream, afterAs);
                    while (scan < end) {
                        String tokText = getWord(source, stream, scan);
                        if ("<".equals(tokText)) angleDepth++;
                        else if (">".equals(tokText)) {
                            angleDepth--;
                            if (angleDepth == 0) {
                                typeEndOffset = skipToken(stream, scan);
                                break;
                            }
                        }
                        scan = skipToken(stream, scan);
                    }
                    if (typeEndOffset > typeStartOffset) {
                        return JsTypeGuardAndAstResolver.normalizeTypeScriptType(
                                source.substring(typeStartOffset, typeEndOffset).trim());
                    }
                }
                boolean isArray = false;
                if (afterType < end && source.charAt(stream.tokenStart[afterType]) == '[') {
                    isArray = true;
                }

                switch (castType) {
                    case "number": return isArray ? "@ARRAY_OF_NUMBER" : "@NUMBER";
                    case "string": return isArray ? "@ARRAY_OF_STRING" : "@STRING";
                    case "boolean": return isArray ? "@ARRAY_OF_BOOLEAN" : "@BOOLEAN";
                    case "any":
                    case "Array":
                        return "@ARRAY";
                    case "Date": return "@DATE";
                    case "RegExp": return "@REGEXP";
                    case "Map": return "@MAP";
                    case "Set": return "@SET";
                    case "Promise": return "@PROMISE";
                    case "Int8Array":
                    case "Uint8Array":
                    case "Uint8ClampedArray":
                    case "Int16Array":
                    case "Uint16Array":
                    case "Int32Array":
                    case "Uint32Array":
                    case "Float32Array":
                    case "Float64Array":
                    case "BigInt64Array":
                    case "BigUint64Array":
                        return "@TYPED_ARRAY";
                    case "object": return "@OBJECT";
                    case "Error": return "@ERROR";
                    default:
                        if (isArray) return "@ARRAY";
                        return castType;
                }
            }
        }
        return null;
    }

    private static String mergeBranchTypes(java.util.List<String> branchTypes) {
        java.util.LinkedHashSet<String> concrete = new java.util.LinkedHashSet<>();
        boolean sawNull = false;
        boolean sawUndefined = false;
        for (String t : branchTypes) {
            if (t == null || t.isEmpty() || "@ANY".equals(t) || "@UNKNOWN".equals(t)) {
                continue;
            }
            if ("@NULL".equals(t)) {
                sawNull = true;
                continue;
            }
            if ("@UNDEFINED".equals(t)) {
                sawUndefined = true;
                continue;
            }
            if (t.startsWith("@UNION_TYPES:")) {
                for (String sub : t.substring(13).split(",")) {
                    String trimmed = sub.trim();
                    if (!trimmed.isEmpty() && !"@NULL".equals(trimmed) && !"@UNDEFINED".equals(trimmed)) {
                        concrete.add(trimmed);
                    }
                }
            } else {
                concrete.add(t);
            }
        }
        if (concrete.size() == 1) {
            return concrete.iterator().next();
        }
        if (concrete.size() > 1) {
            return "@UNION_TYPES:" + String.join(",", concrete);
        }
        if (sawNull && !sawUndefined) return "@NULL";
        if (sawUndefined && !sawNull) return "@UNDEFINED";
        return null;
    }

    private static String evaluateConditionalOrUnion(String source, TokenStream stream, int start, int end, JsSyntaxTree tree, ScopeTree scopeTree, Map<String, String> varTypeMap) {
        // 1. Check top-level ternary `? :` first (lowest precedence among expressions here)
        int curr = start;
        int depth = 0;
        int questionTok = -1;
        int colonTok = -1;
        int ternaryDepth = 0;
        while (curr < end) {
            byte t = stream.types[curr];
            char c = source.charAt(stream.tokenStart[curr]);
            if (t == TokenStream.TK_PUNCT && (c == '(' || c == '[' || c == '{')) {
                depth++;
            } else if (t == TokenStream.TK_PUNCT && (c == ')' || c == ']' || c == '}')) {
                if (depth > 0) depth--;
            } else if (depth == 0) {
                String tok = getWord(source, stream, curr);
                if ("?".equals(tok)) {
                    int nextRaw = skipToken(stream, curr);
                    boolean isOptOrNullish = (nextRaw < end && (source.charAt(stream.tokenStart[nextRaw]) == '.' || source.charAt(stream.tokenStart[nextRaw]) == '?'));
                    if (!isOptOrNullish) {
                        if (questionTok == -1) {
                            questionTok = curr;
                        } else {
                            ternaryDepth++;
                        }
                    }
                } else if (":".equals(tok) && questionTok != -1) {
                    if (ternaryDepth == 0) {
                        colonTok = curr;
                        break;
                    }
                    ternaryDepth--;
                }
            }
            curr = skipToken(stream, curr);
        }
        if (questionTok != -1 && colonTok != -1) {
            String trueType = inferFromTokens(source, stream, skipToken(stream, questionTok), colonTok, tree, scopeTree, varTypeMap);
            String falseType = inferFromTokens(source, stream, skipToken(stream, colonTok), end, tree, scopeTree, varTypeMap);
            java.util.List<String> branches = new java.util.ArrayList<>(2);
            branches.add(trueType);
            branches.add(falseType);
            String merged = mergeBranchTypes(branches);
            if (merged != null) return merged;
        }

        // 2. Check top-level fallback unions: `a || b` and `a ?? b`
        curr = start;
        depth = 0;
        java.util.List<int[]> slices = new java.util.ArrayList<>();
        int sliceStart = start;
        while (curr < end) {
            byte t = stream.types[curr];
            char c = source.charAt(stream.tokenStart[curr]);
            if (t == TokenStream.TK_PUNCT && (c == '(' || c == '[' || c == '{')) {
                depth++;
            } else if (t == TokenStream.TK_PUNCT && (c == ')' || c == ']' || c == '}')) {
                if (depth > 0) depth--;
            } else if (depth == 0 && (t == TokenStream.TK_OPERATOR || t == TokenStream.TK_PUNCT)) {
                String op = getWord(source, stream, curr);
                int nextRaw = skipToken(stream, curr);
                boolean isDoublePipe = "||".equals(op)
                        || ("|".equals(op) && nextRaw < end && source.charAt(stream.tokenStart[nextRaw]) == '|');
                boolean isNullish = "??".equals(op)
                        || ("?".equals(op) && nextRaw < end && source.charAt(stream.tokenStart[nextRaw]) == '?');
                if (isDoublePipe || isNullish) {
                    int afterOp = ("|".equals(op) || "?".equals(op)) ? skipToken(stream, nextRaw) : nextRaw;
                    slices.add(new int[]{sliceStart, curr});
                    sliceStart = afterOp;
                    curr = afterOp;
                    continue;
                }
            }
            curr = skipToken(stream, curr);
        }
        if (!slices.isEmpty()) {
            slices.add(new int[]{sliceStart, end});
            java.util.List<String> inferred = new java.util.ArrayList<>(slices.size());
            for (int[] slice : slices) {
                inferred.add(inferFromTokens(source, stream, slice[0], slice[1], tree, scopeTree, varTypeMap));
            }
            String merged = mergeBranchTypes(inferred);
            if (merged != null) return merged;
        }

        // 3. Check top-level logical AND `a && b` (boolean when every resolved branch is boolean)
        curr = start;
        depth = 0;
        slices.clear();
        sliceStart = start;
        while (curr < end) {
            byte t = stream.types[curr];
            char c = source.charAt(stream.tokenStart[curr]);
            if (t == TokenStream.TK_PUNCT && (c == '(' || c == '[' || c == '{')) {
                depth++;
            } else if (t == TokenStream.TK_PUNCT && (c == ')' || c == ']' || c == '}')) {
                if (depth > 0) depth--;
            } else if (depth == 0 && t == TokenStream.TK_OPERATOR) {
                String op = getWord(source, stream, curr);
                int nextRaw = skipToken(stream, curr);
                boolean isDoubleAmp = "&&".equals(op)
                        || ("&".equals(op) && nextRaw < end && source.charAt(stream.tokenStart[nextRaw]) == '&');
                if (isDoubleAmp) {
                    int afterOp = "&".equals(op) ? skipToken(stream, nextRaw) : nextRaw;
                    slices.add(new int[]{sliceStart, curr});
                    sliceStart = afterOp;
                    curr = afterOp;
                    continue;
                }
            }
            curr = skipToken(stream, curr);
        }
        if (!slices.isEmpty()) {
            slices.add(new int[]{sliceStart, end});
            java.util.List<String> inferred = new java.util.ArrayList<>(slices.size());
            for (int[] slice : slices) {
                inferred.add(inferFromTokens(source, stream, slice[0], slice[1], tree, scopeTree, varTypeMap));
            }
            String merged = mergeBranchTypes(inferred);
            if ("@BOOLEAN".equals(merged)) return "@BOOLEAN";
        }
        return null;
    }

    private static String scanTopLevelOperators(String source, TokenStream stream, int start, int end, JsSyntaxTree tree, ScopeTree scopeTree, Map<String, String> varTypeMap) {
        String unionOrCond = evaluateConditionalOrUnion(source, stream, start, end, tree, scopeTree, varTypeMap);
        if (unionOrCond != null) {
            return unionOrCond;
        }

        int curr = start;
        int depth = 0;
        boolean hasPrecedingOperand = false;

        boolean hasRelational = false;
        boolean hasArithmetic = false;
        boolean hasStringConcat = false;
        boolean hasPlus = false;

        while (curr < end) {
            byte t = stream.types[curr];

            if (t == TokenStream.TK_PUNCT) {
                char c = source.charAt(stream.tokenStart[curr]);
                if (c == '(' || c == '[' || c == '{') {
                    depth++;
                    hasPrecedingOperand = false;
                } else if (c == ')' || c == ']' || c == '}') {
                    if (depth > 0) depth--;
                    hasPrecedingOperand = true;
                } else if (c == ',' || c == ';') {
                    hasPrecedingOperand = false;
                }
            } else if (depth == 0) {
                if (t == TokenStream.TK_OPERATOR) {
                    String op = getWord(source, stream, curr);
                    if ("===".equals(op) || "!==".equals(op) || "==".equals(op) || "!=".equals(op)
                            || "<=".equals(op) || ">=".equals(op)) {
                        hasRelational = true;
                    } else if ("=".equals(op)) {
                        // JsLexer emits each '=' as its own operator token, so collapse '==' and '==='.
                        int nextTok = skipToken(stream, curr);
                        if (nextTok < end && stream.types[nextTok] == TokenStream.TK_OPERATOR && source.charAt(stream.tokenStart[nextTok]) == '=') {
                            hasRelational = true;
                            while (nextTok < end && stream.types[nextTok] == TokenStream.TK_OPERATOR && source.charAt(stream.tokenStart[nextTok]) == '=') {
                                curr = nextTok;
                                nextTok = skipToken(stream, curr);
                            }
                        }
                    } else if ("!".equals(op)) {
                        int nextTok = skipToken(stream, curr);
                        if (nextTok < end && stream.types[nextTok] == TokenStream.TK_OPERATOR && source.charAt(stream.tokenStart[nextTok]) == '=') {
                            hasRelational = true;
                            while (nextTok < end && stream.types[nextTok] == TokenStream.TK_OPERATOR && source.charAt(stream.tokenStart[nextTok]) == '=') {
                                curr = nextTok;
                                nextTok = skipToken(stream, curr);
                            }
                        }
                    } else if ("<".equals(op)) {
                        int nextTok = skipToken(stream, curr);
                        if (nextTok >= end || stream.types[nextTok] != TokenStream.TK_OPERATOR || source.charAt(stream.tokenStart[nextTok]) != '<') {
                            int afterGeneric = hasPrecedingOperand ? skipBalancedGenericTypeArgs(source, stream, curr, end) : -1;
                            if (afterGeneric > curr) {
                                curr = afterGeneric;
                                hasPrecedingOperand = true;
                                continue;
                            }
                            hasRelational = true;
                        } else {
                            hasArithmetic = true; // '<<' bitwise shift
                        }
                    } else if (">".equals(op)) {
                        int nextTok = skipToken(stream, curr);
                        if (nextTok >= end || stream.types[nextTok] != TokenStream.TK_OPERATOR || source.charAt(stream.tokenStart[nextTok]) != '>') {
                            hasRelational = true;
                        } else {
                            hasArithmetic = true; // '>>' or '>>>' bitwise shift
                        }
                    } else if ("-".equals(op)) {
                        if (hasPrecedingOperand) {
                            hasArithmetic = true; // binary subtraction
                        }
                    } else if ("*".equals(op) || "**".equals(op) || "/".equals(op) || "%".equals(op)
                            || "^".equals(op) || "<<".equals(op) || ">>".equals(op) || ">>>".equals(op)) {
                        hasArithmetic = true;
                    } else if ("&".equals(op)) {
                        int nextTok = skipToken(stream, curr);
                        if (nextTok >= end || stream.types[nextTok] != TokenStream.TK_OPERATOR || source.charAt(stream.tokenStart[nextTok]) != '&') {
                            hasArithmetic = true; // bitwise AND, not logical &&
                        }
                    } else if ("|".equals(op)) {
                        int nextTok = skipToken(stream, curr);
                        if (nextTok >= end || stream.types[nextTok] != TokenStream.TK_OPERATOR || source.charAt(stream.tokenStart[nextTok]) != '|') {
                            hasArithmetic = true; // bitwise OR, not logical ||
                        }
                    } else if ("+".equals(op)) {
                        if (hasPrecedingOperand) {
                            hasPlus = true;
                            // Check if either side is a string literal / template or infers to string
                            if (isOperandString(source, stream, start, curr, tree, scopeTree, varTypeMap)
                                    || isOperandString(source, stream, skipToken(stream, curr), end, tree, scopeTree, varTypeMap)) {
                                hasStringConcat = true;
                            }
                        }
                    }
                    hasPrecedingOperand = false;
                } else if (t == TokenStream.TK_KEYWORD || t == TokenStream.TK_IDENTIFIER) {
                    String kw = getWord(source, stream, curr);
                    if ("instanceof".equals(kw) || "in".equals(kw)) {
                        hasRelational = true;
                    }
                    hasPrecedingOperand = true;
                } else if (t == TokenStream.TK_NUMBER || t == TokenStream.TK_STRING || t == TokenStream.TK_TEMPLATE || t == TokenStream.TK_REGEX) {
                    hasPrecedingOperand = true;
                }
            } else {
                hasPrecedingOperand = (t != TokenStream.TK_WHITESPACE && t != TokenStream.TK_COMMENT);
            }

            curr = skipToken(stream, curr);
        }

        if (hasRelational) return "@BOOLEAN";
        if (hasStringConcat) return "@STRING";
        if (hasArithmetic || hasPlus) return "@NUMBER";
        return null;
    }

    private static boolean isOperandString(String source, TokenStream stream, int opStart, int opEnd, JsSyntaxTree tree, ScopeTree scopeTree, Map<String, String> varTypeMap) {
        int curr = skipWs(stream, opStart, opEnd);
        if (curr >= opEnd) return false;
        byte t = stream.types[curr];
        if (t == TokenStream.TK_STRING || t == TokenStream.TK_TEMPLATE || source.charAt(stream.tokenStart[curr]) == '`') {
            return true;
        }
        if (t == TokenStream.TK_IDENTIFIER) {
            String id = getWord(source, stream, curr);
            String resolved = resolveIdentifierType(id, tree, scopeTree, varTypeMap);
            return "@STRING".equals(resolved);
        }
        return false;
    }

    private static String inferNewSetType(String source, TokenStream stream, int clsTok, int end,
                                          JsSyntaxTree tree, ScopeTree scopeTree, Map<String, String> varTypeMap) {
        int afterCls = skipWs(stream, skipToken(stream, clsTok), end);
        if (afterCls < end && source.charAt(stream.tokenStart[afterCls]) == '<') {
            int closeAngle = findMatchingAngle(source, stream, afterCls, end);
            if (closeAngle > afterCls) {
                int innerStart = stream.tokenStart[afterCls] + 1;
                int innerEnd = stream.tokenStart[closeAngle];
                if (innerEnd > innerStart) {
                    return "@SET_OF:" + source.substring(innerStart, innerEnd).trim();
                }
            }
        }
        int openParen = afterCls;
        if (openParen < end && source.charAt(stream.tokenStart[openParen]) == '<') {
            int closeAngle = findMatchingAngle(source, stream, openParen, end);
            if (closeAngle > openParen) openParen = skipWs(stream, skipToken(stream, closeAngle), end);
        }
        if (openParen < end && stream.types[openParen] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[openParen]) == '(') {
            int argTok = skipWs(stream, skipToken(stream, openParen), end);
            if (argTok < end && stream.types[argTok] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[argTok]) == '[') {
                String arrType = inferArrayLiteralType(source, stream, argTok, end);
                if ("@ARRAY_OF_STRING".equals(arrType)) return "@SET_OF:@STRING";
                if ("@ARRAY_OF_NUMBER".equals(arrType)) return "@SET_OF:@NUMBER";
                if ("@ARRAY_OF_BOOLEAN".equals(arrType)) return "@SET_OF:@BOOLEAN";
                if (arrType != null && arrType.startsWith("@ARRAY_OF_INLINE_SHAPE:")) {
                    return "@SET_OF:@INLINE_SHAPE:" + arrType.substring(23);
                }
            }
        }
        return "@SET";
    }

    private static String inferNewMapType(String source, TokenStream stream, int clsTok, int end,
                                          JsSyntaxTree tree, ScopeTree scopeTree, Map<String, String> varTypeMap) {
        int afterCls = skipWs(stream, skipToken(stream, clsTok), end);
        if (afterCls < end && source.charAt(stream.tokenStart[afterCls]) == '<') {
            int closeAngle = findMatchingAngle(source, stream, afterCls, end);
            if (closeAngle > afterCls) {
                int innerStart = stream.tokenStart[afterCls] + 1;
                int innerEnd = stream.tokenStart[closeAngle];
                if (innerEnd > innerStart) {
                    return "@MAP_OF:" + source.substring(innerStart, innerEnd).trim();
                }
            }
        }
        if (afterCls < end && stream.types[afterCls] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[afterCls]) == '(') {
            int outerArr = skipWs(stream, skipToken(stream, afterCls), end);
            if (outerArr < end && stream.types[outerArr] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[outerArr]) == '[') {
                int entryArr = skipWs(stream, skipToken(stream, outerArr), end);
                if (entryArr < end && stream.types[entryArr] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[entryArr]) == '[') {
                    int kTok = skipWs(stream, skipToken(stream, entryArr), end);
                    int commaTok = findTopLevelComma(source, stream, kTok, end);
                    if (commaTok > kTok) {
                        int vTok = skipWs(stream, skipToken(stream, commaTok), end);
                        int entryClose = findMatchingBracket(source, stream, entryArr, end);
                        int vEnd = entryClose > vTok ? entryClose : end;
                        String kType = inferFromTokens(source, stream, kTok, commaTok, tree, scopeTree, varTypeMap);
                        String vType = inferFromTokens(source, stream, vTok, vEnd, tree, scopeTree, varTypeMap);
                        if (kType != null || vType != null) {
                            return "@MAP_OF:" + (kType != null ? kType : "@ANY") + "," + (vType != null ? vType : "@ANY");
                        }
                    }
                }
            }
        }
        return "@MAP";
    }

    private static int findMatchingAngle(String source, TokenStream stream, int openTok, int end) {
        int depth = 0;
        int curr = openTok;
        while (curr < end) {
            char c = source.charAt(stream.tokenStart[curr]);
            if (c == '<') depth++;
            else if (c == '>') {
                depth--;
                if (depth == 0) return curr;
            }
            curr = skipToken(stream, curr);
        }
        return -1;
    }

    private static int findMatchingBracket(String source, TokenStream stream, int openTok, int end) {
        int depth = 0;
        int curr = openTok;
        while (curr < end) {
            if (stream.types[curr] == TokenStream.TK_PUNCT) {
                char c = source.charAt(stream.tokenStart[curr]);
                if (c == '[') depth++;
                else if (c == ']') {
                    depth--;
                    if (depth == 0) return curr;
                }
            }
            curr = skipToken(stream, curr);
        }
        return -1;
    }

    private static int findTopLevelComma(String source, TokenStream stream, int start, int end) {
        int curr = start;
        int depth = 0;
        while (curr < end) {
            if (stream.types[curr] == TokenStream.TK_PUNCT) {
                char c = source.charAt(stream.tokenStart[curr]);
                if (c == '(' || c == '[' || c == '{') depth++;
                else if (c == ')' || c == ']' || c == '}') {
                    if (depth == 0) return -1;
                    depth--;
                } else if (c == ',' && depth == 0) {
                    return curr;
                }
            }
            curr = skipToken(stream, curr);
        }
        return -1;
    }

    private static String inferArrayLiteralType(String source, TokenStream stream, int start, int end) {
        int next = skipWs(stream, skipToken(stream, start), end);
        if (next < end && stream.types[next] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[next]) == '{') {
            java.util.List<String> keys = new java.util.ArrayList<>();
            int curr = skipToken(stream, next);
            int depth = 1;
            while (curr < end && depth > 0) {
                curr = skipWs(stream, curr, end);
                if (curr >= end) break;
                byte tt = stream.types[curr];
                if (tt == TokenStream.TK_PUNCT) {
                    char cc = source.charAt(stream.tokenStart[curr]);
                    if (cc == '{') depth++;
                    else if (cc == '}') depth--;
                } else if (tt == TokenStream.TK_IDENTIFIER || tt == TokenStream.TK_STRING) {
                    if (depth == 1) {
                        int colonNext = skipWs(stream, skipToken(stream, curr), end);
                        if (colonNext < end && stream.types[colonNext] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[colonNext]) == ':') {
                            String key = getWord(source, stream, curr);
                            if (tt == TokenStream.TK_STRING && key.length() >= 2) {
                                key = key.substring(1, key.length() - 1);
                            }
                            if (!keys.contains(key)) keys.add(key);
                        }
                    }
                }
                curr = skipToken(stream, curr);
            }
            if (!keys.isEmpty()) {
                return "@ARRAY_OF_INLINE_SHAPE:" + String.join(",", keys);
            }
        } else if (next < end && stream.types[next] == TokenStream.TK_NUMBER) {
            return "@ARRAY_OF_NUMBER";
        } else if (next < end && stream.types[next] == TokenStream.TK_STRING) {
            return "@ARRAY_OF_STRING";
        } else if (next < end && (stream.types[next] == TokenStream.TK_IDENTIFIER || stream.types[next] == TokenStream.TK_KEYWORD)) {
            String firstWord = getWord(source, stream, next);
            if ("true".equals(firstWord) || "false".equals(firstWord)) {
                return "@ARRAY_OF_BOOLEAN";
            }
            if ("new".equals(firstWord)) {
                int clsTok = skipWs(stream, skipToken(stream, next), end);
                if (clsTok < end && (stream.types[clsTok] == TokenStream.TK_IDENTIFIER || stream.types[clsTok] == TokenStream.TK_KEYWORD)) {
                    String clsName = getWord(source, stream, clsTok);
                    if (!clsName.isEmpty()) {
                        return "@ARRAY_OF_TS:" + clsName;
                    }
                }
            }
            if ("Promise".equals(firstWord)) {
                int dotTok = skipWs(stream, skipToken(stream, next), end);
                if (dotTok < end && stream.types[dotTok] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[dotTok]) == '.') {
                    int methodTok = skipWs(stream, skipToken(stream, dotTok), end);
                    if (methodTok < end && "resolve".equals(getWord(source, stream, methodTok))) {
                        int parenTok = skipWs(stream, skipToken(stream, methodTok), end);
                        if (parenTok < end && stream.types[parenTok] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[parenTok]) == '(') {
                            int argTok = skipWs(stream, skipToken(stream, parenTok), end);
                            if (argTok < end) {
                                if (stream.types[argTok] == TokenStream.TK_STRING) {
                                    return "@ARRAY_OF_PROMISE_OF:@STRING";
                                } else if (stream.types[argTok] == TokenStream.TK_NUMBER) {
                                    return "@ARRAY_OF_PROMISE_OF:@NUMBER";
                                } else if (stream.types[argTok] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[argTok]) == '{') {
                                    return "@ARRAY_OF_PROMISE_OF:@OBJECT";
                                }
                            }
                        }
                    }
                }
                return "@ARRAY_OF_PROMISE";
            }
        }
        return "@ARRAY";
    }

    private static String resolveIdentifierType(String id, JsSyntaxTree tree, ScopeTree scopeTree, Map<String, String> varTypeMap) {
        if (id == null || id.isEmpty()) return null;

        if (varTypeMap != null && varTypeMap.containsKey(id)) {
            return normalizeToInternalType(varTypeMap.get(id));
        }

        if (scopeTree != null && tree != null) {
            int[] sym = scopeTree.lookupSymbol(id, 0);
            if (sym != null) {
                int declNodeId = sym[1];
                if (declNodeId > 0 && declNodeId < tree.nodeCount) {
                    String ann = tree.nodeTypeAnn != null ? tree.nodeTypeAnn[declNodeId] : null;
                    if (ann != null && !ann.isEmpty()) {
                        return normalizeToInternalType(ann);
                    }
                    int childObj = findChildObjectLiteralNode(tree, declNodeId);
                    if (childObj > 0) {
                        return "@INLINE_SHAPE_NODE:" + childObj;
                    }
                }
            }
        }

        if (tree != null) {
            for (int i = 1; i < tree.nodeCount; i++) {
                if (id.equals(tree.nodeName[i]) && (tree.nodeType[i] == JsSyntaxTree.N_VAR_DECL || tree.nodeType[i] == JsSyntaxTree.N_PARAM)) {
                    String ann = tree.nodeTypeAnn != null ? tree.nodeTypeAnn[i] : null;
                    if (ann != null && !ann.isEmpty()) {
                        return normalizeToInternalType(ann);
                    }
                    int childObj = findChildObjectLiteralNode(tree, i);
                    if (childObj > 0) {
                        return "@INLINE_SHAPE_NODE:" + childObj;
                    }
                }
            }
        }

        return null;
    }

    private static int findChildObjectLiteralNode(JsSyntaxTree tree, int nodeId) {
        if (tree == null || nodeId <= 0 || nodeId >= tree.nodeCount) return 0;
        int child = tree.nodeChild[nodeId];
        int guard = 0;
        while (child > 0 && child < tree.nodeCount && ++guard <= tree.nodeCount) {
            if (tree.nodeType[child] == JsSyntaxTree.N_OBJECT_LITERAL) {
                return child;
            }
            child = tree.nodeSibling[child];
        }
        return 0;
    }

    private static String inferObjectAssignShape(
            String source,
            TokenStream stream,
            int start,
            int end,
            JsSyntaxTree tree,
            ScopeTree scopeTree,
            Map<String, String> varTypeMap) {
        if (start >= end || !"Object".equals(getWord(source, stream, start))) return null;
        int dotTok = skipWs(stream, skipToken(stream, start), end);
        if (dotTok >= end || stream.types[dotTok] != TokenStream.TK_PUNCT || source.charAt(stream.tokenStart[dotTok]) != '.') {
            return null;
        }
        int methodTok = skipWs(stream, skipToken(stream, dotTok), end);
        if (methodTok >= end || !"assign".equals(getWord(source, stream, methodTok))) {
            return null;
        }
        int openP = skipWs(stream, skipToken(stream, methodTok), end);
        if (openP >= end || stream.types[openP] != TokenStream.TK_PUNCT || source.charAt(stream.tokenStart[openP]) != '(') {
            return null;
        }
        int closeP = findMatchingParen(source, stream, openP, end);
        if (closeP == -1) return null;
        int afterClose = skipWs(stream, skipToken(stream, closeP), end);
        if (afterClose < end) return null;

        Map<String, String> merged = new LinkedHashMap<>();
        int curr = skipWs(stream, skipToken(stream, openP), closeP);
        int argStart = curr;
        int depth = 0;
        while (curr <= closeP) {
            boolean atComma = false;
            if (curr < closeP && stream.types[curr] == TokenStream.TK_PUNCT) {
                char c = source.charAt(stream.tokenStart[curr]);
                if (c == '(' || c == '[' || c == '{') depth++;
                else if (c == ')' || c == ']' || c == '}') depth--;
                else if (c == ',' && depth == 0) atComma = true;
            }
            if (atComma || curr == closeP) {
                if (argStart < curr) {
                    String argType = inferFromTokens(source, stream, argStart, curr, tree, scopeTree, varTypeMap);
                    if (argType != null) {
                        collectPropertiesIntoShape(argType, tree, merged);
                    }
                }
                argStart = skipWs(stream, skipToken(stream, curr), closeP);
            }
            if (curr == closeP) break;
            curr = skipToken(stream, curr);
        }
        return merged.isEmpty() ? "@OBJECT" : formatInlineTsObject(merged);
    }

    private static String inferObjectLiteralShape(
            String source,
            TokenStream stream,
            int start,
            int end,
            JsSyntaxTree tree,
            ScopeTree scopeTree,
            Map<String, String> varTypeMap) {
        Map<String, String> props = new LinkedHashMap<>();
        int curr = skipToken(stream, start);
        int depth = 1;
        while (curr < end && depth > 0) {
            curr = skipWs(stream, curr, end);
            if (curr >= end) break;
            byte t = stream.types[curr];
            if (t == TokenStream.TK_PUNCT) {
                char c = source.charAt(stream.tokenStart[curr]);
                if (c == '{') {
                    depth++;
                    curr = skipToken(stream, curr);
                    continue;
                }
                if (c == '}') {
                    depth--;
                    curr = skipToken(stream, curr);
                    continue;
                }
                if (c == ',' && depth == 1) {
                    curr = skipToken(stream, curr);
                    continue;
                }
            }
            if (depth != 1) {
                curr = skipToken(stream, curr);
                continue;
            }

            // Spread property: `...expr` (tokenized either as single `...` or three `.` tokens)
            if ("...".equals(getWord(source, stream, curr))) {
                int exprStart = skipWs(stream, skipToken(stream, curr), end);
                int exprEnd = findTopLevelEntryEnd(source, stream, exprStart, end);
                if (exprStart < exprEnd) {
                    String spreadType = inferFromTokens(source, stream, exprStart, exprEnd, tree, scopeTree, varTypeMap);
                    if (spreadType != null) {
                        collectPropertiesIntoShape(spreadType, tree, props);
                    }
                }
                curr = exprEnd;
                continue;
            }
            if (source.charAt(stream.tokenStart[curr]) == '.') {
                int d2 = skipToken(stream, curr);
                int d3 = d2 < end ? skipToken(stream, d2) : end;
                if (d2 < end && d3 < end
                        && source.charAt(stream.tokenStart[d2]) == '.'
                        && source.charAt(stream.tokenStart[d3]) == '.') {
                    int exprStart = skipWs(stream, skipToken(stream, d3), end);
                    int exprEnd = findTopLevelEntryEnd(source, stream, exprStart, end);
                    if (exprStart < exprEnd) {
                        String spreadType = inferFromTokens(source, stream, exprStart, exprEnd, tree, scopeTree, varTypeMap);
                        if (spreadType != null) {
                            collectPropertiesIntoShape(spreadType, tree, props);
                        }
                    }
                    curr = exprEnd;
                    continue;
                }
            }

            // Named or shorthand property at top level of `{ ... }`
            if (t == TokenStream.TK_IDENTIFIER || t == TokenStream.TK_KEYWORD || t == TokenStream.TK_STRING) {
                String key = getWord(source, stream, curr);
                if (t == TokenStream.TK_STRING && key.length() >= 2) {
                    key = key.substring(1, key.length() - 1);
                }
                int afterKey = skipWs(stream, skipToken(stream, curr), end);
                if (afterKey < end && stream.types[afterKey] == TokenStream.TK_PUNCT) {
                    char nextCh = source.charAt(stream.tokenStart[afterKey]);
                    if (nextCh == ':') {
                        int valStart = skipWs(stream, skipToken(stream, afterKey), end);
                        int valEnd = findTopLevelEntryEnd(source, stream, valStart, end);
                        String valType = valStart < valEnd
                                ? inferFromTokens(source, stream, valStart, valEnd, tree, scopeTree, varTypeMap)
                                : null;
                        props.put(key, valType != null && !valType.isEmpty() ? valType : "@ANY");
                        curr = valEnd;
                        continue;
                    } else if (nextCh == ',' || nextCh == '}') {
                        String shorthandType = resolveIdentifierType(key, tree, scopeTree, varTypeMap);
                        props.put(key, shorthandType != null && !shorthandType.isEmpty() ? shorthandType : "@ANY");
                        curr = afterKey;
                        continue;
                    } else if (nextCh == '(') {
                        int closeP = findMatchingParen(source, stream, afterKey, end);
                        if (closeP != -1) {
                            props.put(key, "@FUNCTION");
                            curr = findTopLevelEntryEnd(source, stream, skipToken(stream, closeP), end);
                            continue;
                        }
                    }
                }
            }
            curr = skipToken(stream, curr);
        }
        return props.isEmpty() ? "@OBJECT" : formatInlineTsObject(props);
    }

    private static int findTopLevelEntryEnd(String source, TokenStream stream, int start, int limit) {
        int curr = start;
        int dBrace = 0;
        int dParen = 0;
        int dBracket = 0;
        while (curr < limit) {
            if (stream.types[curr] == TokenStream.TK_PUNCT) {
                char c = source.charAt(stream.tokenStart[curr]);
                if (c == '{') dBrace++;
                else if (c == '}') {
                    if (dBrace == 0 && dParen == 0 && dBracket == 0) return curr;
                    if (dBrace > 0) dBrace--;
                } else if (c == '(') dParen++;
                else if (c == ')') {
                    if (dParen > 0) dParen--;
                } else if (c == '[') dBracket++;
                else if (c == ']') {
                    if (dBracket > 0) dBracket--;
                } else if (c == ',' && dBrace == 0 && dParen == 0 && dBracket == 0) {
                    return curr;
                }
            }
            curr = skipToken(stream, curr);
        }
        return limit;
    }

    private static void collectPropertiesIntoShape(String typeTag, JsSyntaxTree tree, Map<String, String> out) {
        if (typeTag == null || typeTag.isEmpty()) return;
        if (typeTag.startsWith("@INLINE_TS_OBJECT:")) {
            out.putAll(JsTypeGuardAndAstResolver.extractObjectTypePropertyMap(typeTag.substring(18)));
            return;
        }
        if (typeTag.startsWith("@INLINE_SHAPE:")) {
            for (String k : typeTag.substring(14).split(",")) {
                String trimmed = k.trim();
                if (!trimmed.isEmpty()) out.put(trimmed, "@ANY");
            }
            return;
        }
        if (typeTag.startsWith("@INLINE_SHAPE_NODE:") && tree != null) {
            try {
                int nodeId = Integer.parseInt(typeTag.substring(19));
                int child = (nodeId > 0 && nodeId < tree.nodeCount) ? tree.nodeChild[nodeId] : 0;
                int guard = 0;
                while (child > 0 && child < tree.nodeCount && ++guard <= tree.nodeCount) {
                    int nt = tree.nodeType[child];
                    String nm = tree.nodeName[child];
                    if (nm != null && !nm.isEmpty() && (nt == JsSyntaxTree.N_PROPERTY || nt == JsSyntaxTree.N_METHOD || nt == JsSyntaxTree.N_IDENTIFIER)) {
                        String ann = tree.nodeTypeAnn != null ? tree.nodeTypeAnn[child] : null;
                        if (ann != null && !ann.isEmpty()) {
                            out.put(nm, ann);
                        } else {
                            int nestedObj = findChildObjectLiteralNode(tree, child);
                            if (nestedObj > 0) {
                                out.put(nm, "@INLINE_SHAPE_NODE:" + nestedObj);
                            } else {
                                out.put(nm, nt == JsSyntaxTree.N_METHOD ? "@FUNCTION" : "@ANY");
                            }
                        }
                    }
                    child = tree.nodeSibling[child];
                }
            } catch (NumberFormatException ignored) {
            }
            return;
        }
        if (!typeTag.startsWith("@") && tree != null) {
            for (int i = 1; i < tree.nodeCount; i++) {
                int nt = tree.nodeType[i];
                if (typeTag.equals(tree.nodeName[i])) {
                    if (nt == JsSyntaxTree.N_TYPE_ALIAS && tree.nodeTypeAnn[i] != null) {
                        out.putAll(JsTypeGuardAndAstResolver.extractObjectTypePropertyMap(tree.nodeTypeAnn[i]));
                        return;
                    }
                    if (nt == JsSyntaxTree.N_INTERFACE || nt == JsSyntaxTree.N_CLASS_DECL) {
                        int child = tree.nodeChild[i];
                        int guard = 0;
                        while (child > 0 && child < tree.nodeCount && ++guard <= tree.nodeCount) {
                            String nm = tree.nodeName[child];
                            if (nm != null && !nm.isEmpty() && !"constructor".equals(nm)) {
                                String ann = tree.nodeTypeAnn != null ? tree.nodeTypeAnn[child] : null;
                                out.put(nm, ann != null && !ann.isEmpty() ? ann : "@ANY");
                            }
                            child = tree.nodeSibling[child];
                        }
                        return;
                    }
                }
            }
        }
    }

    private static String formatInlineTsObject(Map<String, String> props) {
        StringBuilder sb = new StringBuilder("@INLINE_TS_OBJECT:{");
        boolean first = true;
        for (Map.Entry<String, String> entry : props.entrySet()) {
            if (!first) sb.append(',');
            first = false;
            sb.append(entry.getKey()).append(':').append(entry.getValue());
        }
        sb.append('}');
        return sb.toString();
    }

    private static int findMatchingParen(String source, TokenStream stream, int openParenIdx, int limit) {
        int depth = 0;
        int curr = openParenIdx;
        while (curr < limit) {
            byte t = stream.types[curr];
            if (t == TokenStream.TK_PUNCT) {
                char c = source.charAt(stream.tokenStart[curr]);
                if (c == '(') {
                    depth++;
                } else if (c == ')') {
                    depth--;
                    if (depth == 0) {
                        return curr;
                    }
                }
            }
            curr = skipToken(stream, curr);
        }
        return -1;
    }

    static int skipWs(TokenStream stream, int i, int limit) {
        while (i < limit) {
            byte t = stream.types[i];
            if (t == TokenStream.TK_WHITESPACE || t == TokenStream.TK_COMMENT) {
                i = skipToken(stream, i);
            } else {
                break;
            }
        }
        return i;
    }

    static int skipTrailingWs(TokenStream stream, int start, int limit) {
        int end = limit;
        while (end > start) {
            int prev = end - 1;
            int tokenStart = stream.tokenStart[prev];
            byte t = stream.types[tokenStart];
            if (t == TokenStream.TK_WHITESPACE || t == TokenStream.TK_COMMENT) {
                end = tokenStart;
            } else {
                break;
            }
        }
        return end;
    }

    private static int skipTrailingExpressionTerminators(String source, TokenStream stream, int start, int limit) {
        int end = limit;
        while (end > start) {
            int prev = end - 1;
            int tokenStart = stream.tokenStart[prev];
            byte t = stream.types[tokenStart];
            if (t == TokenStream.TK_WHITESPACE || t == TokenStream.TK_COMMENT) {
                end = tokenStart;
            } else if (t == TokenStream.TK_PUNCT && source != null && tokenStart < source.length()) {
                char c = source.charAt(tokenStart);
                if (c == ';' || c == ',') {
                    end = tokenStart;
                } else {
                    break;
                }
            } else {
                break;
            }
        }
        return end;
    }

    static int skipToken(TokenStream stream, int i) {
        if (i >= stream.length) return i;
        int start = stream.tokenStart[i];
        while (i < stream.length && stream.tokenStart[i] == start) {
            i++;
        }
        return i;
    }

    static String getWord(String source, TokenStream stream, int i) {
        if (i >= stream.length) return "";
        int start = stream.tokenStart[i];
        int end = skipToken(stream, i);
        return source.substring(start, end);
    }
}
