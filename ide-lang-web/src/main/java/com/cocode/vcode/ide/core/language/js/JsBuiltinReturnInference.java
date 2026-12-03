package com.cocode.vcode.ide.core.language.js;

import com.cocode.vcode.ide.core.diagnostic.util.TokenStream;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

/**
 * Infers internal type tags for JS global built-in function calls and chained standard-library
 * method invocations directly from tokenized spans.
 */
final class JsBuiltinReturnInference {

    private JsBuiltinReturnInference() {
    }

    @Nullable
    static String checkBuiltinCalls(String source, TokenStream stream, int start, int end) {
        byte t = stream.types[start];
        if (t != TokenStream.TK_IDENTIFIER && t != TokenStream.TK_KEYWORD) return null;

        String id = JsTypeInference.getWord(source, stream, start);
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
                if ("reject".equals(m) || "all".equals(m)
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
                switch (JsTypeInference.getWord(source, stream, methodTok)) {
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
}
