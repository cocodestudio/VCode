package com.cocode.vcode.ide.core.language.js;

import com.cocode.vcode.ide.core.diagnostic.util.TokenStream;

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

        // 5. 'new' constructor calls: e.g. `new Date()`, `new RegExp()`, `new Promise(...)`
        if (firstType == TokenStream.TK_KEYWORD && "new".equals(getWord(source, stream, start))) {
            int nextTok = skipWs(stream, skipToken(stream, start), end);
            if (nextTok < end && (stream.types[nextTok] == TokenStream.TK_IDENTIFIER || stream.types[nextTok] == TokenStream.TK_KEYWORD)) {
                String cls = getWord(source, stream, nextTok);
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
                    default: return cls;
                }
            }
        }

        // 6. Global built-in calls and runtime functions
        String builtinType = JsBuiltinReturnInference.checkBuiltinCalls(source, stream, start, end);
        if (builtinType != null) {
            return builtinType;
        }

        // 7. Literals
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
            return "@OBJECT";
        }

        // 8. Chained method calls: e.g. `str.toUpperCase()`, `arr.slice()`, `num.toFixed()`
        String chainType = JsBuiltinReturnInference.checkMethodCallReturn(source, stream, start, end);
        if (chainType != null) {
            return chainType;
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
                if ("as".equals(getWord(source, stream, curr))) {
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
                }
            }
        }

        return null;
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
