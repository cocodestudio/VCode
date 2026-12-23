package com.cocode.vcode.ide.core.language.js;

import com.cocode.vcode.ide.core.diagnostic.util.TokenStream;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.util.Map;

/**
 * Infers internal type tags for JS global built-in function calls and chained standard-library
 * method invocations directly from tokenized spans.
 */
final class JsBuiltinReturnInference {

    private JsBuiltinReturnInference() {
    }

    @Nullable
    static String checkBuiltinCalls(String source, TokenStream stream, int start, int end) {
        return checkBuiltinCalls(source, stream, start, end, null, null, null);
    }

    @Nullable
    static String checkBuiltinCalls(
            String source,
            TokenStream stream,
            int start,
            int end,
            @Nullable JsSyntaxTree tree,
            @Nullable ScopeTree scopeTree,
            @Nullable Map<String, String> varTypeMap) {
        byte t = stream.types[start];
        if (t != TokenStream.TK_IDENTIFIER && t != TokenStream.TK_KEYWORD) return null;

        String id = JsTypeInference.getWord(source, stream, start);
        if (isShadowedInScope(id, tree, scopeTree, varTypeMap)) {
            return null;
        }
        int dotOrParen = JsTypeInference.skipWs(stream, JsTypeInference.skipToken(stream, start), end);

        if ("Math".equals(id) && dotOrParen < end && source.charAt(stream.tokenStart[dotOrParen]) == '.') {
            return "@NUMBER";
        }
        if ("Date".equals(id) && dotOrParen < end && source.charAt(stream.tokenStart[dotOrParen]) == '.') {
            int methodTok = JsTypeInference.skipWs(stream, JsTypeInference.skipToken(stream, dotOrParen), end);
            if (methodTok < end) {
                String m = JsTypeInference.getWord(source, stream, methodTok);
                if ("now".equals(m) || "parse".equals(m)) return "@NUMBER";
            }
        }
        if ("Number".equals(id) && dotOrParen < end) {
            char c = source.charAt(stream.tokenStart[dotOrParen]);
            if (c == '(') return "@NUMBER";
            if (c == '.') {
                int methodTok = JsTypeInference.skipWs(stream, JsTypeInference.skipToken(stream, dotOrParen), end);
                if (methodTok < end) {
                    String m = JsTypeInference.getWord(source, stream, methodTok);
                    if ("isInteger".equals(m) || "isNaN".equals(m) || "isFinite".equals(m) || "isSafeInteger".equals(m)) return "@BOOLEAN";
                    if ("parseInt".equals(m) || "parseFloat".equals(m)) return "@NUMBER";
                }
            }
        }
        if ("String".equals(id) && dotOrParen < end && source.charAt(stream.tokenStart[dotOrParen]) == '(') {
            return "@STRING";
        }
        if ("Boolean".equals(id) && dotOrParen < end && source.charAt(stream.tokenStart[dotOrParen]) == '(') {
            return "@BOOLEAN";
        }
        if (("parseInt".equals(id) || "parseFloat".equals(id))
                && dotOrParen < end && source.charAt(stream.tokenStart[dotOrParen]) == '(') {
            return "@NUMBER";
        }
        if (("isNaN".equals(id) || "isFinite".equals(id))
                && dotOrParen < end && source.charAt(stream.tokenStart[dotOrParen]) == '(') {
            return "@BOOLEAN";
        }
        if ("JSON".equals(id) && dotOrParen < end && source.charAt(stream.tokenStart[dotOrParen]) == '.') {
            int methodTok = JsTypeInference.skipWs(stream, JsTypeInference.skipToken(stream, dotOrParen), end);
            if (methodTok < end) {
                String m = JsTypeInference.getWord(source, stream, methodTok);
                if ("stringify".equals(m)) return "@STRING";
                if ("isRawJSON".equals(m)) return "@BOOLEAN";
                if ("parse".equals(m) || "rawJSON".equals(m)) return "@OBJECT";
            }
        }
        if (("encodeURI".equals(id) || "encodeURIComponent".equals(id)
                || "decodeURI".equals(id) || "decodeURIComponent".equals(id))
                && dotOrParen < end && source.charAt(stream.tokenStart[dotOrParen]) == '(') {
            return "@STRING";
        }
        if ("Array".equals(id) && dotOrParen < end && source.charAt(stream.tokenStart[dotOrParen]) == '.') {
            int methodTok = JsTypeInference.skipWs(stream, JsTypeInference.skipToken(stream, dotOrParen), end);
            if (methodTok < end) {
                String m = JsTypeInference.getWord(source, stream, methodTok);
                if ("isArray".equals(m)) return "@BOOLEAN";
                if ("from".equals(m) || "of".equals(m)) return "@ARRAY";
                if ("fromAsync".equals(m)) return "@PROMISE";
            }
        }
        if ("Iterator".equals(id) && dotOrParen < end && source.charAt(stream.tokenStart[dotOrParen]) == '.') {
            int methodTok = JsTypeInference.skipWs(stream, JsTypeInference.skipToken(stream, dotOrParen), end);
            if (methodTok < end) {
                String m = JsTypeInference.getWord(source, stream, methodTok);
                if ("from".equals(m)) return "@ITERATOR";
            }
        }
        if ("AbortSignal".equals(id) && dotOrParen < end && source.charAt(stream.tokenStart[dotOrParen]) == '.') {
            int methodTok = JsTypeInference.skipWs(stream, JsTypeInference.skipToken(stream, dotOrParen), end);
            if (methodTok < end) {
                String m = JsTypeInference.getWord(source, stream, methodTok);
                if ("abort".equals(m) || "timeout".equals(m) || "any".equals(m)) return "@ABORT_SIGNAL";
            }
        }
        if ("URL".equals(id) && dotOrParen < end && source.charAt(stream.tokenStart[dotOrParen]) == '.') {
            int methodTok = JsTypeInference.skipWs(stream, JsTypeInference.skipToken(stream, dotOrParen), end);
            if (methodTok < end) {
                String m = JsTypeInference.getWord(source, stream, methodTok);
                if ("canParse".equals(m)) return "@BOOLEAN";
                if ("parse".equals(m)) return "@URL";
            }
        }
        if ("Object".equals(id) && dotOrParen < end && source.charAt(stream.tokenStart[dotOrParen]) == '.') {
            int methodTok = JsTypeInference.skipWs(stream, JsTypeInference.skipToken(stream, dotOrParen), end);
            if (methodTok < end) {
                String m = JsTypeInference.getWord(source, stream, methodTok);
                if ("hasOwn".equals(m) || "is".equals(m) || "isFrozen".equals(m)
                        || "isSealed".equals(m) || "isExtensible".equals(m)) {
                    return "@BOOLEAN";
                }
                if ("keys".equals(m)) return "@ARRAY_OF_STRING";
                if ("values".equals(m) || "entries".equals(m)) return "@ARRAY";
                if ("assign".equals(m) || "create".equals(m)) return "@OBJECT";
            }
        }
        if ("Promise".equals(id) && dotOrParen < end && source.charAt(stream.tokenStart[dotOrParen]) == '.') {
            int methodTok = JsTypeInference.skipWs(stream, JsTypeInference.skipToken(stream, dotOrParen), end);
            if (methodTok < end) {
                String m = JsTypeInference.getWord(source, stream, methodTok);
                if ("resolve".equals(m)) {
                    int openP = JsTypeInference.skipWs(stream, JsTypeInference.skipToken(stream, methodTok), end);
                    if (openP < end && source.charAt(stream.tokenStart[openP]) == '(') {
                        int argStart = JsTypeInference.skipWs(stream, JsTypeInference.skipToken(stream, openP), end);
                        int closeP = findMatchingCloseParen(source, stream, openP, end);
                        if (closeP > argStart) {
                            String inner = JsTypeInference.inferFromTokens(source, stream, argStart, closeP, null, null, null);
                            if (inner != null && !inner.isEmpty() && !"@ANY".equals(inner)) {
                                if ("@OBJECT".equals(inner)) {
                                    String rawArg = source.substring(stream.tokenStart[argStart], stream.tokenStart[closeP]).trim();
                                    if (rawArg.startsWith("{")) {
                                        return "@PROMISE_INLINE_SHAPE:" + extractObjectKeysCsv(rawArg);
                                    }
                                }
                                return "@PROMISE_OF_TS:" + inner;
                            }
                        }
                    }
                    return "@PROMISE";
                }
                if ("reject".equals(m) || "all".equals(m) || "try".equals(m)
                        || "allSettled".equals(m) || "race".equals(m) || "any".equals(m)) {
                    return "@PROMISE";
                }
            }
        }
        if ("document".equals(id) && dotOrParen < end && source.charAt(stream.tokenStart[dotOrParen]) == '.') {
            int methodTok = JsTypeInference.skipWs(stream, JsTypeInference.skipToken(stream, dotOrParen), end);
            if (methodTok < end) {
                String m = JsTypeInference.getWord(source, stream, methodTok);
                if ("getElementById".equals(m) || "querySelector".equals(m) || "createElement".equals(m)) {
                    return "@DOM_ELEMENT";
                }
                if ("querySelectorAll".equals(m) || "getElementsByClassName".equals(m) || "getElementsByTagName".equals(m)) {
                    return "@NODE_LIST";
                }
            }
        }
        if ("fetch".equals(id) && dotOrParen < end && source.charAt(stream.tokenStart[dotOrParen]) == '(') {
            int closeP = findMatchingCloseParen(source, stream, dotOrParen, end);
            if (closeP >= 0) {
                int afterClose = JsTypeInference.skipWs(stream, JsTypeInference.skipToken(stream, closeP), end);
                if (afterClose >= end) {
                    return "@PROMISE<@RESPONSE>";
                }
            }
        }
        return null;
    }

    @Nullable
    static String checkMethodCallReturn(String source, TokenStream stream, int start, int end) {
        return checkMethodCallReturn(source, stream, start, end, null, null, null);
    }

    @Nullable
    static String checkMethodCallReturn(
            String source,
            TokenStream stream,
            int start,
            int end,
            @Nullable JsSyntaxTree tree,
            @Nullable ScopeTree scopeTree,
            @Nullable Map<String, String> varTypeMap) {
        int lastCloseParen = end - 1;
        while (lastCloseParen >= start
                && (stream.types[lastCloseParen] == TokenStream.TK_WHITESPACE
                || stream.types[lastCloseParen] == TokenStream.TK_COMMENT)) {
            lastCloseParen--;
        }
        if (lastCloseParen < start) return null;

        int openParen = -1;
        if (source.charAt(stream.tokenStart[lastCloseParen]) == ')') {
            int depth = 0;
            for (int k = lastCloseParen; k >= start; k--) {
                if (stream.types[k] == TokenStream.TK_PUNCT) {
                    char c = source.charAt(stream.tokenStart[k]);
                    if (c == ')') depth++;
                    else if (c == '(') {
                        depth--;
                        if (depth == 0) {
                            openParen = k;
                            break;
                        }
                    }
                }
            }
        }

        int methodEndTok = (openParen != -1) ? openParen : lastCloseParen + 1;
        int methodTok = JsTypeInference.skipTrailingWs(stream, start, methodEndTok);
        if (methodTok <= start) return null;
        methodTok = stream.tokenStart[methodTok - 1];

        if (stream.types[methodTok] == TokenStream.TK_IDENTIFIER) {
            int dotTok = methodTok - 1;
            while (dotTok >= start && (stream.types[dotTok] == TokenStream.TK_WHITESPACE || stream.types[dotTok] == TokenStream.TK_COMMENT)) {
                dotTok--;
            }
            if (dotTok >= start && stream.types[dotTok] == TokenStream.TK_PUNCT && source.charAt(stream.tokenStart[dotTok]) == '.') {
                String methodName = JsTypeInference.getWord(source, stream, methodTok);
                String recvType = JsTypeInference.inferFromTokens(source, stream, start, dotTok, tree, scopeTree, varTypeMap);
                if (!isBuiltinMethodCompatibleWithReceiver(methodName, recvType)) {
                    return null;
                }
                if (("filter".equals(methodName) || "map".equals(methodName) || "flatMap".equals(methodName))
                        && ("@ITERATOR".equals(recvType) || "iterator".equalsIgnoreCase(recvType))) {
                    return "@ITERATOR";
                }
                if (("slice".equals(methodName) || "concat".equals(methodName))
                        && recvType != null
                        && (recvType.startsWith("@ARRAY") || recvType.startsWith("@TUPLE") || "@TYPED_ARRAY".equals(recvType))) {
                    return recvType;
                }
                switch (methodName) {
                    case "toLowerCase":
                    case "toUpperCase":
                    case "trim":
                    case "trimStart":
                    case "trimEnd":
                    case "slice":
                    case "substring":
                    case "substr":
                    case "charAt":
                    case "repeat":
                    case "replace":
                    case "replaceAll":
                    case "padStart":
                    case "padEnd":
                    case "concat":
                    case "join":
                    case "toFixed":
                    case "toPrecision":
                    case "toExponential":
                    case "toString":
                    case "toLocaleString":
                    case "toISOString":
                    case "toLocaleDateString":
                    case "toLocaleTimeString":
                        return "@STRING";

                    case "indexOf":
                    case "lastIndexOf":
                    case "search":
                    case "charCodeAt":
                    case "codePointAt":
                    case "length":
                    case "size":
                    case "getTime":
                    case "getFullYear":
                    case "getMonth":
                    case "getDate":
                    case "getDay":
                    case "getHours":
                    case "getMinutes":
                    case "getSeconds":
                    case "getMilliseconds":
                    case "findIndex":
                    case "findLastIndex":
                    case "push":
                    case "unshift":
                        return "@NUMBER";

                    case "includes":
                    case "startsWith":
                    case "endsWith":
                    case "test":
                    case "has":
                    case "some":
                    case "every":
                    case "delete":
                    case "matches":
                    case "hasAttribute":
                    case "hasAttributes":
                    case "contains":
                    case "supports":
                    case "hasOwnProperty":
                    case "isPrototypeOf":
                    case "propertyIsEnumerable":
                        return "@BOOLEAN";

                    case "split":
                        return "@ARRAY_OF_STRING";
                    case "match":
                    case "filter":
                    case "map":
                    case "flat":
                    case "flatMap":
                    case "reverse":
                    case "sort":
                    case "splice":
                    case "exec":
                        return "@ARRAY";

                    case "then":
                    case "catch":
                    case "finally":
                        return "@PROMISE";

                    case "getElementById":
                    case "querySelector":
                    case "createElement":
                    case "closest":
                    case "parentElement":
                    case "firstElementChild":
                    case "lastElementChild":
                    case "nextElementSibling":
                    case "previousElementSibling":
                        return "@DOM_ELEMENT";

                    case "querySelectorAll":
                    case "getElementsByClassName":
                    case "getElementsByTagName":
                    case "children":
                    case "childNodes":
                        return "@NODE_LIST";

                    case "classList": return "@DOM_TOKEN_LIST";
                    case "style": return "@CSS_STYLE_DECL";
                    case "dataset": return "@DOM_DATASET";
                    case "json": return "@JSON_DATA";
                    case "blob": return "@PROMISE_OF_TS:@BLOB";
                    case "text": return "@PROMISE_OF_TS:@STRING";
                    case "bytes": return "@PROMISE";
                    case "signal": return "@ABORT_SIGNAL";
                    case "union":
                    case "intersection":
                    case "difference":
                    case "symmetricDifference":
                        return "@SET";
                    case "isSubsetOf":
                    case "isSupersetOf":
                    case "isDisjointFrom":
                        return "@BOOLEAN";
                    case "take":
                    case "drop":
                        return "@ITERATOR";
                    case "toArray":
                        return "@ARRAY";
                    default: return null;
                }
            }
        }
        return null;
    }

    private static int findMatchingCloseParen(String source, TokenStream stream, int openParenTok, int end) {
        int depth = 0;
        for (int k = openParenTok; k < end; k++) {
            if (stream.types[k] == TokenStream.TK_PUNCT) {
                char c = source.charAt(stream.tokenStart[k]);
                if (c == '(') depth++;
                else if (c == ')') {
                    depth--;
                    if (depth == 0) return k;
                }
            }
        }
        return -1;
    }

    private static String extractObjectKeysCsv(String objText) {
        String body = objText.trim();
        if (body.startsWith("{")) body = body.substring(1);
        if (body.endsWith("}")) body = body.substring(0, body.length() - 1);
        StringBuilder sb = new StringBuilder();
        int depth = 0;
        int start = 0;
        for (int i = 0; i <= body.length(); i++) {
            char c = i < body.length() ? body.charAt(i) : ',';
            if (c == '{' || c == '[' || c == '(') depth++;
            else if ((c == '}' || c == ']' || c == ')') && depth > 0) depth--;
            else if (c == ',' && depth == 0) {
                String entry = body.substring(start, i).trim();
                start = i + 1;
                int colon = entry.indexOf(':');
                String key = (colon > 0 ? entry.substring(0, colon) : entry).trim();
                if ((key.startsWith("\"") && key.endsWith("\"")) || (key.startsWith("'") && key.endsWith("'"))) {
                    key = key.substring(1, key.length() - 1);
                }
                if (!key.isEmpty() && Character.isJavaIdentifierStart(key.charAt(0))) {
                    if (sb.length() > 0) sb.append(',');
                    sb.append(key);
                }
            }
        }
        return sb.toString();
    }

    private static boolean isShadowedInScope(
            String id,
            @Nullable JsSyntaxTree tree,
            @Nullable ScopeTree scopeTree,
            @Nullable Map<String, String> varTypeMap) {
        if (id == null || id.isEmpty()) return false;
        if (varTypeMap != null && varTypeMap.containsKey(id)) {
            return true;
        }
        if (scopeTree != null && tree != null) {
            int[] sym = scopeTree.lookupSymbol(id, 0);
            if (sym != null && sym[1] > 0 && sym[1] < tree.nodeCount) {
                return true;
            }
        }
        if (tree != null) {
            for (int i = 1; i < tree.nodeCount; i++) {
                int nt = tree.nodeType[i];
                if ((nt == JsSyntaxTree.N_FUNC_DECL || nt == JsSyntaxTree.N_VAR_DECL
                        || nt == JsSyntaxTree.N_CLASS_DECL || nt == JsSyntaxTree.N_PARAM
                        || nt == JsSyntaxTree.N_IMPORT)
                        && id.equals(tree.nodeName[i])) {
                    return true;
                }
            }
        }
        return false;
    }

    static boolean isBuiltinMethodCompatibleWithReceiver(String methodName, @Nullable String recvType) {
        if (recvType == null || recvType.isEmpty() || "@ANY".equals(recvType) || "@UNKNOWN".equals(recvType)) {
            return true;
        }
        boolean isString = "@STRING".equals(recvType) || "string".equalsIgnoreCase(recvType);
        boolean isNumber = "@NUMBER".equals(recvType) || "number".equalsIgnoreCase(recvType);
        boolean isArray = "@ARRAY".equals(recvType) || "array".equalsIgnoreCase(recvType)
                || recvType.startsWith("@ARRAY_OF_") || recvType.startsWith("@TUPLE")
                || "@TYPED_ARRAY".equals(recvType) || "@NODE_LIST".equals(recvType);
        boolean isDate = "@DATE".equals(recvType) || "date".equalsIgnoreCase(recvType);
        boolean isRegex = "@REGEXP".equals(recvType) || "regexp".equalsIgnoreCase(recvType);
        boolean isPromise = "@PROMISE".equals(recvType) || recvType.startsWith("@PROMISE");
        boolean isResponseLike = "@RESPONSE".equals(recvType) || "@REQUEST".equals(recvType)
                || "@BLOB".equals(recvType) || "@PROMISE<@RESPONSE>".equals(recvType);
        boolean isCollection = "@SET".equals(recvType) || recvType.startsWith("@SET_OF:")
                || "@MAP".equals(recvType) || recvType.startsWith("@MAP_OF:")
                || "@FORMDATA".equals(recvType) || "@HEADERS".equals(recvType)
                || "@URLSEARCHPARAMS".equals(recvType) || "@DOM_TOKEN_LIST".equals(recvType);
        boolean isIterator = "@ITERATOR".equals(recvType) || "iterator".equalsIgnoreCase(recvType);
        boolean isAbortController = "@ABORT_CONTROLLER".equals(recvType) || "abortcontroller".equalsIgnoreCase(recvType);
        boolean isDom = "@DOM_ELEMENT".equals(recvType) || recvType.startsWith("@DOM_ELEMENT:")
                || "@DOCUMENT".equals(recvType) || "@NODE_LIST".equals(recvType)
                || "@DOM_TOKEN_LIST".equals(recvType);

        switch (methodName) {
            case "toLowerCase":
            case "toUpperCase":
            case "trim":
            case "trimStart":
            case "trimEnd":
            case "substring":
            case "substr":
            case "charAt":
            case "repeat":
            case "replace":
            case "replaceAll":
            case "padStart":
            case "padEnd":
            case "split":
            case "match":
            case "search":
            case "charCodeAt":
            case "codePointAt":
            case "startsWith":
            case "endsWith":
                return isString;

            case "slice":
            case "concat":
            case "includes":
            case "indexOf":
            case "lastIndexOf":
                return isString || isArray;

            case "toFixed":
            case "toPrecision":
            case "toExponential":
                return isNumber;

            case "getTime":
            case "getFullYear":
            case "getMonth":
            case "getDate":
            case "getDay":
            case "getHours":
            case "getMinutes":
            case "getSeconds":
            case "getMilliseconds":
            case "toISOString":
            case "toLocaleDateString":
            case "toLocaleTimeString":
                return isDate;

            case "join":
            case "findIndex":
            case "findLastIndex":
            case "push":
            case "unshift":
            case "some":
            case "every":
            case "filter":
            case "map":
            case "flatMap":
                return isArray || isIterator;

            case "flat":
            case "reverse":
            case "sort":
            case "splice":
                return isArray;

            case "test":
            case "exec":
                return isRegex;

            case "has":
            case "delete":
            case "size":
                return isCollection;

            case "then":
            case "catch":
            case "finally":
                return isPromise;

            case "json":
            case "text":
            case "blob":
            case "bytes":
                return isResponseLike;

            case "signal":
                return isAbortController;

            case "union":
            case "intersection":
            case "difference":
            case "symmetricDifference":
            case "isSubsetOf":
            case "isSupersetOf":
            case "isDisjointFrom":
                return isCollection;

            case "take":
            case "drop":
            case "toArray":
                return isIterator;

            case "getElementById":
            case "querySelector":
            case "createElement":
            case "closest":
            case "parentElement":
            case "firstElementChild":
            case "lastElementChild":
            case "nextElementSibling":
            case "previousElementSibling":
            case "querySelectorAll":
            case "getElementsByClassName":
            case "getElementsByTagName":
            case "children":
            case "childNodes":
            case "classList":
            case "style":
            case "dataset":
            case "hasAttribute":
            case "hasAttributes":
            case "contains":
            case "matches":
            case "supports":
                return isDom;

            case "length":
                return isString || isArray || isCollection;

            case "toString":
            case "toLocaleString":
            case "hasOwnProperty":
            case "isPrototypeOf":
            case "propertyIsEnumerable":
                return true;

            default:
                return false;
        }
    }
}
