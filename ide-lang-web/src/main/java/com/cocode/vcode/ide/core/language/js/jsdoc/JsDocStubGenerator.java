package com.cocode.vcode.ide.core.language.js.jsdoc;

import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Analyzes declarations immediately following a JSDoc comment and generates
 * TextMate snippets (for {@code /**} completion) or plain-text bodies (for {@code /**} + Enter).
 */
public final class JsDocStubGenerator {

    public static final class ParamInfo {
        public final String name;
        public final String type;
        public final boolean optional;
        @Nullable
        public final String defaultValue;
        public final boolean rest;

        public ParamInfo(@NonNull String name,
                         @NonNull String type,
                         boolean optional,
                         @Nullable String defaultValue,
                         boolean rest) {
            this.name = name;
            this.type = type;
            this.optional = optional;
            this.defaultValue = defaultValue;
            this.rest = rest;
        }
    }

    public static final class DeclInfo {
        public final List<ParamInfo> params = new ArrayList<>();
        public final Map<String, List<String>> destructuredProps = new LinkedHashMap<>();
        public final List<String> typeParams = new ArrayList<>();
        @NonNull
        public String returnType = "";
        public boolean isAsync = false;
        public boolean isGenerator = false;
        public boolean isConstructor = false;
        public boolean isSetter = false;
        public boolean isClass = false;
        public boolean hasReturnValue = false;
    }

    public static final class EnterStub {
        public final String beforeCursor;
        public final String afterCursor;

        public EnterStub(@NonNull String beforeCursor, @NonNull String afterCursor) {
            this.beforeCursor = beforeCursor;
            this.afterCursor = afterCursor;
        }
    }

    private JsDocStubGenerator() {
    }

    @NonNull
    public static String generateSnippet(@NonNull String fullText,
                                         int afterCommentOffset,
                                         boolean isTypeScript) {
        return generateSnippet(fullText, afterCommentOffset, null, isTypeScript);
    }

    @NonNull
    public static String generateSnippet(@NonNull String fullText,
                                         int afterCommentOffset,
                                         @Nullable JsSyntaxTree tree,
                                         boolean isTypeScript) {
        DeclInfo decl = analyzeNextDeclaration(fullText, afterCommentOffset, tree);
        if (decl == null || (!decl.isClass && decl.params.isEmpty()
                && decl.typeParams.isEmpty() && !decl.hasReturnValue
                && !decl.isAsync && decl.returnType.isEmpty())) {
            return "/**\n * $1\n */$0";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("/**\n");
        int tab = 1;
        sb.append(" * ${").append(tab++).append(":Description}\n");

        for (String tp : decl.typeParams) {
            sb.append(" * @template ").append(tp).append('\n');
        }
        for (ParamInfo p : decl.params) {
            String formattedParam = formatParamName(p);
            if (isTypeScript) {
                sb.append(" * @param ").append(formattedParam).append('\n');
            } else {
                String typeText = p.rest ? ("..." + p.type) : p.type;
                sb.append(" * @param {${").append(tab++).append(':').append(typeText).append("}} ")
                        .append(formattedParam).append('\n');
            }
        }
        if (shouldEmitReturns(decl)) {
            if (isTypeScript) {
                sb.append(" * @returns\n");
            } else {
                String retType = !decl.returnType.isEmpty()
                        ? decl.returnType
                        : (decl.isAsync ? "Promise<any>" : "any");
                sb.append(" * @returns {${").append(tab++).append(':').append(retType).append("}}\n");
            }
        }
        sb.append(" */$0");
        return sb.toString();
    }

    @NonNull
    public static EnterStub generatePlainEnterBody(@NonNull String fullText,
                                                   int afterCommentOffset,
                                                   @NonNull String baseIndent,
                                                   boolean isTypeScript,
                                                   boolean needsClosing) {
        DeclInfo decl = analyzeNextDeclaration(fullText, afterCommentOffset, null);
        String linePrefix = baseIndent + " * ";
        String beforeCursor = linePrefix;

        StringBuilder after = new StringBuilder();
        if (decl != null) {
            for (String tp : decl.typeParams) {
                after.append('\n').append(linePrefix).append("@template ").append(tp);
            }
            for (ParamInfo p : decl.params) {
                String formattedParam = formatParamName(p);
                if (isTypeScript) {
                    after.append('\n').append(linePrefix).append("@param ").append(formattedParam);
                } else {
                    String typeText = p.rest ? ("..." + p.type) : p.type;
                    after.append('\n').append(linePrefix).append("@param {").append(typeText).append("} ").append(formattedParam);
                }
            }
            if (shouldEmitReturns(decl)) {
                if (isTypeScript) {
                    after.append('\n').append(linePrefix).append("@returns ");
                } else {
                    String retType = !decl.returnType.isEmpty()
                            ? decl.returnType
                            : (decl.isAsync ? "Promise<any>" : "any");
                    after.append('\n').append(linePrefix).append("@returns {").append(retType).append("} ");
                }
            }
        }
        if (needsClosing) {
            after.append('\n').append(baseIndent).append(" */");
        }
        return new EnterStub(beforeCursor, after.toString());
    }

    @Nullable
    public static DeclInfo analyzeNextDeclaration(@NonNull String text,
                                                    int afterCommentOffset,
                                                    @Nullable JsSyntaxTree tree) {
        if (afterCommentOffset < 0 || afterCommentOffset >= text.length()) {
            return null;
        }
        int len = text.length();
        int pos = afterCommentOffset;
        int blankLines = 0;
        while (pos < len) {
            char c = text.charAt(pos);
            if (c == '\n') {
                blankLines++;
                if (blankLines > 3) return null;
                pos++;
            } else if (Character.isWhitespace(c)) {
                pos++;
            } else {
                break;
            }
        }
        if (pos >= len) {
            return null;
        }

        DeclInfo info = new DeclInfo();
        int scan = pos;
        boolean sawDeclarationKeyword = false;

        while (scan < len) {
            char ch = text.charAt(scan);
            if (ch == '@') {
                // Skip decorator line (or decorator call)
                int lineEnd = text.indexOf('\n', scan);
                if (lineEnd < 0) break;
                scan = lineEnd + 1;
                while (scan < len && Character.isWhitespace(text.charAt(scan))) scan++;
                continue;
            }
            if (!Character.isLetter(ch) && ch != '_') {
                break;
            }
            int wEnd = scan + 1;
            while (wEnd < len && (Character.isLetterOrDigit(text.charAt(wEnd)) || text.charAt(wEnd) == '_')) {
                wEnd++;
            }
            String word = text.substring(scan, wEnd);
            if ("async".equals(word)) {
                info.isAsync = true;
                scan = skipSpaces(text, wEnd, len);
                continue;
            }
            if ("export".equals(word) || "default".equals(word) || "declare".equals(word)
                    || "public".equals(word) || "private".equals(word) || "protected".equals(word)
                    || "readonly".equals(word) || "static".equals(word) || "abstract".equals(word)
                    || "override".equals(word)) {
                scan = skipSpaces(text, wEnd, len);
                continue;
            }
            if ("function".equals(word)) {
                sawDeclarationKeyword = true;
                scan = skipSpaces(text, wEnd, len);
                if (scan < len && text.charAt(scan) == '*') {
                    info.isGenerator = true;
                    scan = skipSpaces(text, scan + 1, len);
                }
                break;
            }
            if ("class".equals(word)) {
                info.isClass = true;
                sawDeclarationKeyword = true;
                scan = skipSpaces(text, wEnd, len);
                break;
            }
            if ("constructor".equals(word)) {
                info.isConstructor = true;
                sawDeclarationKeyword = true;
                break;
            }
            if ("set".equals(word)) {
                int afterSet = skipSpaces(text, wEnd, len);
                if (afterSet < len && Character.isJavaIdentifierStart(text.charAt(afterSet))) {
                    info.isSetter = true;
                }
                break;
            }
            if ("const".equals(word) || "let".equals(word) || "var".equals(word)) {
                sawDeclarationKeyword = true;
                int eqIdx = findTopLevelCharInWindow(text, '=', wEnd, Math.min(len, wEnd + 200));
                if (eqIdx >= 0) {
                    int rhs = skipSpaces(text, eqIdx + 1, len);
                    if (rhs + 5 <= len && text.startsWith("async", rhs)
                            && (rhs + 5 == len || !Character.isLetterOrDigit(text.charAt(rhs + 5)))) {
                        info.isAsync = true;
                        rhs = skipSpaces(text, rhs + 5, len);
                    }
                    if (rhs + 8 <= len && text.startsWith("function", rhs)
                            && (rhs + 8 == len || !Character.isLetterOrDigit(text.charAt(rhs + 8)))) {
                        rhs = skipSpaces(text, rhs + 8, len);
                        if (rhs < len && text.charAt(rhs) == '*') {
                            info.isGenerator = true;
                            rhs = skipSpaces(text, rhs + 1, len);
                        }
                    }
                    scan = rhs;
                }
                break;
            }
            break;
        }

        // Handle class field arrow functions: `handler = async (ev) => ...`
        if (!sawDeclarationKeyword && !info.isClass && !info.isConstructor) {
            int lineEnd = text.indexOf('\n', scan);
            int limit = lineEnd >= 0 ? lineEnd : len;
            int eqIdx = findTopLevelCharInWindow(text, '=', scan, limit);
            int parenIdx = findTopLevelCharInWindow(text, '(', scan, limit);
            if (eqIdx >= 0 && (parenIdx < 0 || eqIdx < parenIdx)) {
                int rhs = skipSpaces(text, eqIdx + 1, len);
                if (rhs + 5 <= len && text.startsWith("async", rhs)
                        && (rhs + 5 == len || !Character.isLetterOrDigit(text.charAt(rhs + 5)))) {
                    info.isAsync = true;
                    rhs = skipSpaces(text, rhs + 5, len);
                }
                scan = rhs;
            }
        }

        int headerLimit = Math.min(len, scan + 500);
        int openAngle = -1;
        int openParen = -1;
        for (int i = scan; i < headerLimit; i++) {
            char c = text.charAt(i);
            if (c == ';' || c == '{') break;
            if (c == '\n' && openAngle < 0 && i > scan + 120) break;
            if (c == '<' && openAngle < 0) {
                openAngle = i;
            } else if (c == '(') {
                openParen = i;
                break;
            }
        }

        if (openAngle >= 0 && (openParen < 0 || openAngle < openParen)) {
            int closeAngle = findMatchingDelim(text, openAngle, '<', '>', headerLimit);
            if (closeAngle > openAngle) {
                parseTypeParams(text.substring(openAngle + 1, closeAngle), info.typeParams);
            }
        }

        if (info.isClass) {
            return info;
        }

        if (openParen >= 0) {
            int closeParen = findMatchingDelim(text, openParen, '(', ')', Math.min(len, openParen + 1200));
            if (closeParen > openParen) {
                parseParameterList(text.substring(openParen + 1, closeParen), info);
                int afterParen = skipSpaces(text, closeParen + 1, len);
                if (afterParen < len && text.charAt(afterParen) == ':') {
                    String retType = readReturnType(text, afterParen + 1, len);
                    if (!retType.isEmpty()) {
                        info.returnType = retType;
                        if (!"void".equals(retType) && !"never".equals(retType)) {
                            info.hasReturnValue = true;
                        }
                    }
                }
                // Arrow expression body without `{ ... }` returns a value implicitly
                int bodyStart = skipSpaces(text, afterParen, len);
                if (bodyStart + 1 < len && text.charAt(bodyStart) == '=' && text.charAt(bodyStart + 1) == '>') {
                    int arrowRhs = skipSpaces(text, bodyStart + 2, len);
                    if (arrowRhs < len && text.charAt(arrowRhs) != '{') {
                        info.hasReturnValue = true;
                    }
                }
            }
        }

        if (!info.hasReturnValue && info.returnType.isEmpty() && !info.isConstructor && !info.isSetter) {
            int searchFrom = openParen >= 0 ? openParen : scan;
            int bodyBrace = findBodyOpenBrace(text, searchFrom, Math.min(len, searchFrom + 500));
            if (bodyBrace >= 0) {
                int bodyEnd = findMatchingDelim(text, bodyBrace, '{', '}', Math.min(len, bodyBrace + 5000));
                if (bodyEnd > bodyBrace && hasNonVoidReturn(text.substring(bodyBrace + 1, bodyEnd))) {
                    info.hasReturnValue = true;
                }
            }
        }

        if (tree != null && info.params.isEmpty() && !info.isClass) {
            populateFromSyntaxTree(tree, afterCommentOffset, info);
        }

        return info;
    }

    private static void populateFromSyntaxTree(JsSyntaxTree tree, int afterCommentOffset, DeclInfo info) {
        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeStart[i] >= afterCommentOffset && tree.nodeStart[i] - afterCommentOffset < 200
                    && (tree.nodeType[i] == JsSyntaxTree.N_FUNC_DECL
                    || tree.nodeType[i] == JsSyntaxTree.N_METHOD
                    || tree.nodeType[i] == JsSyntaxTree.N_ARROW_FUNC)) {
                if ((tree.nodeExtra[i] & JsSyntaxTree.FLAG_ASYNC) != 0) {
                    info.isAsync = true;
                }
                int c = tree.nodeChild[i];
                while (c > 0 && c < tree.nodeCount) {
                    if (tree.nodeType[c] == JsSyntaxTree.N_PARAM && tree.nodeName[c] != null) {
                        String type = (tree.nodeTypeAnn[c] != null && !tree.nodeTypeAnn[c].isEmpty())
                                ? tree.nodeTypeAnn[c] : "any";
                        boolean isRest = (tree.nodeExtra[c] & JsSyntaxTree.FLAG_REST) != 0;
                        boolean isDefault = (tree.nodeExtra[c] & JsSyntaxTree.FLAG_DEFAULT) != 0;
                        info.params.add(new ParamInfo(tree.nodeName[c], type, isDefault, null, isRest));
                    }
                    c = tree.nodeSibling[c];
                }
                break;
            }
        }
    }

    private static String formatParamName(ParamInfo p) {
        if (!p.optional) {
            return p.name;
        }
        if (p.defaultValue != null && !p.defaultValue.isEmpty()) {
            return "[" + p.name + "=" + p.defaultValue + "]";
        }
        return "[" + p.name + "]";
    }

    private static boolean shouldEmitReturns(DeclInfo decl) {
        if (decl.isClass || decl.isConstructor || decl.isSetter) {
            return false;
        }
        if ("void".equals(decl.returnType) || "never".equals(decl.returnType)) {
            return false;
        }
        return decl.hasReturnValue || decl.isAsync || !decl.returnType.isEmpty();
    }

    private static String readReturnType(String text, int start, int len) {
        int retStart = skipSpaces(text, start, len);
        int retEnd = retStart;
        int angle = 0, paren = 0, brace = 0;
        while (retEnd < len) {
            char ch = text.charAt(retEnd);
            if (ch == '<') angle++;
            else if (ch == '>' && angle > 0) angle--;
            else if (ch == '(') paren++;
            else if (ch == ')' && paren > 0) paren--;
            else if (ch == '{') {
                if (angle == 0 && paren == 0 && brace == 0) break;
                brace++;
            } else if (ch == '}' && brace > 0) {
                brace--;
            } else if ((ch == ';' || ch == '\n') && angle == 0 && paren == 0 && brace == 0) {
                break;
            } else if (ch == '=' && retEnd + 1 < len && text.charAt(retEnd + 1) == '>'
                    && angle == 0 && paren == 0 && brace == 0) {
                break;
            }
            retEnd++;
        }
        return text.substring(retStart, retEnd).trim();
    }

    private static int findBodyOpenBrace(String text, int from, int limit) {
        int paren = 0, angle = 0;
        for (int i = from; i < limit; i++) {
            char c = text.charAt(i);
            if (c == '(') paren++;
            else if (c == ')' && paren > 0) paren--;
            else if (c == '<') angle++;
            else if (c == '>' && angle > 0) angle--;
            else if (c == '{' && paren == 0 && angle == 0) return i;
            else if (c == ';' && paren == 0) return -1;
        }
        return -1;
    }

    private static void parseTypeParams(String raw, List<String> out) {
        for (String p : splitTopLevel(raw)) {
            String trimmed = p.trim();
            if (trimmed.isEmpty()) continue;
            int end = 0;
            while (end < trimmed.length() && (Character.isLetterOrDigit(trimmed.charAt(end)) || trimmed.charAt(end) == '_')) {
                end++;
            }
            if (end > 0) {
                out.add(trimmed.substring(0, end));
            }
        }
    }

    private static void parseParameterList(String raw, DeclInfo info) {
        List<String> parts = splitTopLevel(raw);
        for (int idx = 0; idx < parts.size(); idx++) {
            String part = parts.get(idx).trim();
            if (part.isEmpty()) continue;
            boolean isRest = false;
            if (part.startsWith("...")) {
                isRest = true;
                part = part.substring(3).trim();
            }
            if (part.startsWith("{")) {
                int close = findMatchingDelim(part, 0, '{', '}', part.length());
                String alias = "options";
                String type = "Object";
                int colon = (close > 0) ? findTopLevelChar(part, ':', close + 1) : -1;
                if (colon >= 0) {
                    int eq = findTopLevelChar(part, '=', colon + 1);
                    String t = (eq >= 0 ? part.substring(colon + 1, eq) : part.substring(colon + 1)).trim();
                    if (!t.isEmpty()) type = t;
                }
                int eq = (close > 0) ? findTopLevelChar(part, '=', close + 1) : -1;
                boolean optional = eq >= 0;
                String defVal = optional ? part.substring(eq + 1).trim() : null;
                info.params.add(new ParamInfo(alias, type, optional, defVal, isRest));

                if (close > 0) {
                    List<String> props = new ArrayList<>();
                    for (String propPart : splitTopLevel(part.substring(1, close))) {
                        String pt = propPart.trim();
                        if (pt.isEmpty() || pt.startsWith("...")) continue;
                        int end = 0;
                        while (end < pt.length() && (Character.isLetterOrDigit(pt.charAt(end)) || pt.charAt(end) == '_')) {
                            end++;
                        }
                        if (end > 0) props.add(pt.substring(0, end));
                    }
                    if (!props.isEmpty()) info.destructuredProps.put(alias, props);
                }
                continue;
            }
            if (part.startsWith("[")) {
                info.params.add(new ParamInfo("arg" + idx, "Array<any>", false, null, isRest));
                continue;
            }

            int nameEnd = 0;
            while (nameEnd < part.length() && (Character.isLetterOrDigit(part.charAt(nameEnd))
                    || part.charAt(nameEnd) == '_' || part.charAt(nameEnd) == '$')) {
                nameEnd++;
            }
            if (nameEnd > 0) {
                String pName = part.substring(0, nameEnd);
                boolean optional = nameEnd < part.length() && part.charAt(nameEnd) == '?';
                String type = "any";
                String defVal = null;

                int colon = findTopLevelChar(part, ':', nameEnd);
                int eq = findTopLevelChar(part, '=', nameEnd);
                if (colon >= 0 && (eq < 0 || colon < eq)) {
                    String typeAnn = (eq >= 0 ? part.substring(colon + 1, eq) : part.substring(colon + 1)).trim();
                    if (!typeAnn.isEmpty()) type = typeAnn;
                }
                if (eq >= 0) {
                    optional = true;
                    defVal = part.substring(eq + 1).trim();
                    if ("any".equals(type)) {
                        type = inferLiteralType(defVal);
                    }
                }
                info.params.add(new ParamInfo(pName, type, optional, defVal, isRest));
            }
        }
    }

    @NonNull
    private static String inferLiteralType(@Nullable String literal) {
        if (literal == null || literal.isEmpty()) return "any";
        if ((literal.startsWith("\"") && literal.endsWith("\""))
                || (literal.startsWith("'") && literal.endsWith("'"))
                || (literal.startsWith("`") && literal.endsWith("`"))) {
            return "string";
        }
        if ("true".equals(literal) || "false".equals(literal)) {
            return "boolean";
        }
        if (literal.startsWith("[")) {
            return "Array<any>";
        }
        if (literal.startsWith("{")) {
            return "Object";
        }
        char c = literal.charAt(0);
        if (Character.isDigit(c) || (c == '-' && literal.length() > 1 && Character.isDigit(literal.charAt(1)))) {
            return "number";
        }
        return "any";
    }

    private static List<String> splitTopLevel(String s) {
        List<String> out = new ArrayList<>();
        int paren = 0, brace = 0, bracket = 0, angle = 0;
        char quote = 0;
        int start = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                if (c == '\\') { i++; continue; }
                if (c == quote) quote = 0;
                continue;
            }
            if (c == '\'' || c == '"' || c == '`') { quote = c; continue; }
            if (c == '(') paren++;
            else if (c == ')' && paren > 0) paren--;
            else if (c == '{') brace++;
            else if (c == '}' && brace > 0) brace--;
            else if (c == '[') bracket++;
            else if (c == ']' && bracket > 0) bracket--;
            else if (c == '<') angle++;
            else if (c == '>' && angle > 0) angle--;
            else if (c == ',' && paren == 0 && brace == 0 && bracket == 0 && angle == 0) {
                out.add(s.substring(start, i));
                start = i + 1;
            }
        }
        out.add(s.substring(start));
        return out;
    }

    private static int findTopLevelChar(String s, char target, int from) {
        return findTopLevelCharInWindow(s, target, from, s.length());
    }

    private static int findTopLevelCharInWindow(String s, char target, int from, int limit) {
        int paren = 0, brace = 0, bracket = 0, angle = 0;
        for (int i = from; i < limit; i++) {
            char c = s.charAt(i);
            if (c == '(') paren++;
            else if (c == ')' && paren > 0) paren--;
            else if (c == '{') brace++;
            else if (c == '}' && brace > 0) brace--;
            else if (c == '[') bracket++;
            else if (c == ']' && bracket > 0) bracket--;
            else if (c == '<') angle++;
            else if (c == '>' && angle > 0) angle--;
            else if (c == target && paren == 0 && brace == 0 && bracket == 0 && angle == 0) {
                return i;
            }
        }
        return -1;
    }

    private static int findMatchingDelim(String text, int openIdx, char open, char close, int limit) {
        int depth = 0;
        char quote = 0;
        for (int i = openIdx; i < limit; i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == '\\') { i++; continue; }
                if (c == quote) quote = 0;
                continue;
            }
            if (c == '\'' || c == '"' || c == '`') { quote = c; continue; }
            if (c == open) depth++;
            else if (c == close) {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    private static boolean hasNonVoidReturn(String body) {
        int idx = 0;
        while ((idx = body.indexOf("return", idx)) >= 0) {
            boolean leftOk = idx == 0 || !Character.isLetterOrDigit(body.charAt(idx - 1));
            int after = idx + 6;
            boolean rightOk = after >= body.length() || !Character.isLetterOrDigit(body.charAt(after));
            if (leftOk && rightOk) {
                int p = after;
                while (p < body.length() && (body.charAt(p) == ' ' || body.charAt(p) == '\t')) p++;
                if (p < body.length() && body.charAt(p) != ';' && body.charAt(p) != '\n' && body.charAt(p) != '}') {
                    return true;
                }
            }
            idx = after;
        }
        return false;
    }

    private static int skipSpaces(String text, int pos, int end) {
        while (pos < end && Character.isWhitespace(text.charAt(pos))) pos++;
        return pos;
    }
}
