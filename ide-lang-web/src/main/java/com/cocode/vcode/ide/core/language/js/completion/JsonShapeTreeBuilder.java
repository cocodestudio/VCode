package com.cocode.vcode.ide.core.language.js.completion;

import com.cocode.vcode.ide.core.language.js.JsCstSupport;
import com.cocode.vcode.ide.core.language.js.JsDocumentAnalysis;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.ParseResult;
import com.cocode.vcode.ide.core.language.js.ScopeTree;
import com.cocode.vcode.ide.core.lsp.ModuleResolver;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.platform.PlatformFileOps;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.File;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Builds navigable {@link JsSyntaxTree} object hierarchies from JSON payloads and resolves
 * parsed JSON expressions across inline literals, local string variables, imported JS modules,
 * direct {@code .json} imports, {@code readFileSync}, and {@code fetch(...).then(r => r.json())}.
 */
public final class JsonShapeTreeBuilder {

    private static final int MAX_JSON_NODES = 2048;
    private static final Pattern READ_FILE_JSON_PATTERN = Pattern.compile(
            "(?:fs\\.)?readFileSync\\s*\\(\\s*(['\"])([^'\"]+\\.json)\\1",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern FETCH_JSON_CHAIN_PATTERN = Pattern.compile(
            "fetch\\s*\\(\\s*(['\"])([^'\"]+\\.json)\\1\\s*\\)\\s*\\.\\s*then\\s*\\([^)]*\\.json\\s*\\(\\s*\\)\\s*\\)\\s*\\.\\s*then\\s*\\(\\s*(?:\\(\\s*)?([a-zA-Z_$][a-zA-Z0-9_$]*)\\s*(?:\\)\\s*)?=>"
    );

    private JsonShapeTreeBuilder() {
    }

    /**
     * Parses raw JSON text into a synthetic {@link JsSyntaxTree} so multi-level property
     * access, nested primitives, and array element shapes resolve uniformly.
     */
    @Nullable
    public static JsChainResolver.ResolvedSymbol buildSymbolFromJsonText(
            @Nullable String jsonText,
            @Nullable String exportName) {
        if (jsonText == null) return null;
        String trimmed = jsonText.trim();
        if (trimmed.isEmpty()) return null;

        try {
            Object parsed = new JSONTokener(trimmed).nextValue();
            JsSyntaxTree tree = new JsSyntaxTree(256);

            if (parsed instanceof JSONObject) {
                JSONObject rootObj = (JSONObject) parsed;
                if (exportName != null && !exportName.isEmpty()
                        && !"default".equals(exportName) && !"*".equals(exportName)) {
                    Object selected = rootObj.opt(exportName);
                    return buildSymbolForValue(tree, 0, selected);
                }
                return buildSymbolForValue(tree, 0, rootObj);
            }
            if (parsed instanceof JSONArray) {
                return buildSymbolForValue(tree, 0, parsed);
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    @Nullable
    private static JsChainResolver.ResolvedSymbol buildSymbolForValue(
            JsSyntaxTree tree, int parentId, @Nullable Object value) {
        if (value instanceof JSONObject) {
            int objNode = populateJsonObject(tree, parentId, (JSONObject) value);
            if (objNode > 0) {
                return new JsChainResolver.ResolvedSymbol(tree, objNode, "@INLINE_SHAPE_NODE:" + objNode, false);
            }
            return new JsChainResolver.ResolvedSymbol(tree, 0, "@OBJECT", false);
        }
        if (value instanceof JSONArray) {
            String arrAnn = buildArrayAnnotation(tree, parentId, (JSONArray) value);
            return new JsChainResolver.ResolvedSymbol(tree, parentId, arrAnn, false);
        }
        String prim = mapPrimitiveType(value);
        return prim != null ? new JsChainResolver.ResolvedSymbol(null, 0, prim, false) : null;
    }

    private static int populateJsonObject(JsSyntaxTree tree, int parentId, JSONObject obj) {
        if (tree.nodeCount >= MAX_JSON_NODES) return 0;
        int objId = tree.addNode(JsSyntaxTree.N_OBJECT_LITERAL, 0, 0, parentId, null);
        if (objId <= 0) return 0;

        List<String> keys = new ArrayList<>();
        Iterator<String> it = obj.keys();
        while (it.hasNext() && tree.nodeCount < MAX_JSON_NODES - 4) {
            String key = it.next();
            keys.add(key);
            Object val = obj.opt(key);

            int propId = tree.addNode(JsSyntaxTree.N_PROPERTY, 0, 0, objId, key);
            if (propId <= 0) break;

            if (val instanceof JSONObject) {
                int nestedObjId = populateJsonObject(tree, propId, (JSONObject) val);
                tree.nodeTypeAnn[propId] = nestedObjId > 0
                        ? "@INLINE_SHAPE_NODE:" + nestedObjId
                        : "@OBJECT";
            } else if (val instanceof JSONArray) {
                tree.nodeTypeAnn[propId] = buildArrayAnnotation(tree, propId, (JSONArray) val);
            } else {
                tree.nodeTypeAnn[propId] = mapPrimitiveType(val);
            }
        }
        if (!keys.isEmpty()) {
            tree.shapeTable.put(objId, keys.toArray(new String[0]));
        }
        return objId;
    }

    private static String buildArrayAnnotation(JsSyntaxTree tree, int parentId, JSONArray arr) {
        if (arr.length() == 0) return "@ARRAY";
        Object first = arr.opt(0);
        if (first instanceof JSONObject) {
            int elemObjId = populateJsonObject(tree, parentId, (JSONObject) first);
            if (elemObjId > 0) {
                return "@ARRAY_OF_INLINE_SHAPE_NODE:" + elemObjId;
            }
        }
        if (first instanceof String) return "@ARRAY_OF_STRING";
        if (first instanceof Number) return "@ARRAY_OF_NUMBER";
        if (first instanceof Boolean) return "@ARRAY_OF_BOOLEAN";
        return "@ARRAY";
    }

    @Nullable
    private static String mapPrimitiveType(@Nullable Object val) {
        if (val == null || JSONObject.NULL.equals(val)) return "@NULL";
        if (val instanceof String) return "@STRING";
        if (val instanceof Number) return "@NUMBER";
        if (val instanceof Boolean) return "@BOOLEAN";
        return null;
    }

    /**
     * Resolves an inline {@code JSON.parse(...).a.b} chain at {@code dotPos}, returning the parsed
     * symbol plus the number of consumed leading segments ({@code JSON} and {@code parse()}).
     */
    @Nullable
    public static JsChainResolver.ResolvedSymbol tryResolveInlineJsonParseBeforeDot(
            String text,
            int dotPos,
            List<String> chain,
            @Nullable JsDocumentAnalysis analysis,
            @Nullable File currentFile) {
        if (text == null || chain == null || chain.size() < 2) return null;
        if (!"JSON".equals(chain.get(0)) || !"parse()".equals(chain.get(1))) return null;

        int chainDepth = chain.size() - 2; // Segments after JSON.parse(...)
        int pos = dotPos;
        for (int s = 0; s < chainDepth && pos > 0; s++) {
            int segDot = text.lastIndexOf('.', pos - 1);
            if (segDot < 0) return null;
            pos = segDot;
        }
        int closeParen = pos - 1;
        while (closeParen >= 0 && Character.isWhitespace(text.charAt(closeParen))) closeParen--;
        if (closeParen < 0 || text.charAt(closeParen) != ')') return null;

        int openParen = findMatchingOpenParen(text, closeParen);
        if (openParen < 0) return null;

        String argExpr = text.substring(openParen + 1, closeParen).trim();
        return resolveJsonParseArg(argExpr, text, openParen, analysis, currentFile, 0);
    }

    /**
     * Resolves a variable initializer expression (RHS of {@code const x = ...}) when it produces
     * a parsed JSON payload or reads/fetches a workspace {@code .json} file.
     */
    @Nullable
    public static JsChainResolver.ResolvedSymbol resolveJsonVariableRhs(
            String rhsExpr,
            String text,
            int offset,
            @Nullable JsDocumentAnalysis analysis,
            @Nullable File currentFile) {
        if (rhsExpr == null || rhsExpr.trim().isEmpty()) return null;
        String trimmed = stripAwaitAndParens(rhsExpr.trim());

        if (trimmed.startsWith("JSON.parse(")) {
            int openParen = trimmed.indexOf('(');
            int closeParen = findMatchingCloseParen(trimmed, openParen);
            if (closeParen > openParen) {
                String arg = trimmed.substring(openParen + 1, closeParen).trim();
                JsChainResolver.ResolvedSymbol sym = resolveJsonParseArg(
                        arg, text, offset, analysis, currentFile, 0);
                if (sym != null && closeParen + 1 < trimmed.length() && trimmed.charAt(closeParen + 1) == '.') {
                    // Support `const lang = JSON.parse('{"name":{"lang":"py"}}').name.lang`
                    String suffix = trimmed.substring(closeParen + 2);
                    return walkJsonSuffix(sym, suffix);
                }
                return sym;
            }
        }

        Matcher readMatcher = READ_FILE_JSON_PATTERN.matcher(trimmed);
        if (readMatcher.find()) {
            return resolveRelativeJsonFile(readMatcher.group(2), currentFile);
        }

        if (trimmed.endsWith(".json()")) {
            // Pattern: `const data = await res.json()` where `res = await fetch('./config.json')`
            String receiver = trimmed.substring(0, trimmed.length() - 7).trim();
            if (receiver.startsWith("fetch(")) {
                String relJson = extractQuotedFirstArg(receiver.substring(6));
                if (relJson != null) return resolveRelativeJsonFile(relJson, currentFile);
            } else if (!receiver.isEmpty()) {
                String initExpr = findLocalVarInitializer(text, offset, receiver);
                if (initExpr != null) {
                    String unwrapped = stripAwaitAndParens(initExpr.trim());
                    if (unwrapped.startsWith("fetch(")) {
                        String relJson = extractQuotedFirstArg(unwrapped.substring(6));
                        if (relJson != null) return resolveRelativeJsonFile(relJson, currentFile);
                    }
                }
            }
        }
        return null;
    }

    /**
     * Resolves {@code fetch('./config.json').then(r => r.json()).then(data => data.|)} callbacks.
     */
    @Nullable
    public static JsChainResolver.ResolvedSymbol resolveFetchJsonCallbackParam(
            String paramName,
            int dotPos,
            String text,
            @Nullable File currentFile) {
        if (paramName == null || text == null || currentFile == null) return null;
        int searchStart = Math.max(0, dotPos - 1500);
        String window = text.substring(searchStart, Math.min(dotPos, text.length()));
        Matcher m = FETCH_JSON_CHAIN_PATTERN.matcher(window);
        String matchedJsonPath = null;
        while (m.find()) {
            if (paramName.equals(m.group(3))) {
                matchedJsonPath = m.group(2);
            }
        }
        return matchedJsonPath != null ? resolveRelativeJsonFile(matchedJsonPath, currentFile) : null;
    }

    @Nullable
    private static JsChainResolver.ResolvedSymbol resolveJsonParseArg(
            String argExpr,
            String text,
            int cursorPos,
            @Nullable JsDocumentAnalysis analysis,
            @Nullable File currentFile,
            int depth) {
        if (argExpr == null || argExpr.isEmpty() || depth > 4) return null;
        String arg = argExpr.trim();

        // Split off optional reviver argument at depth 0
        int comma = findTopLevelComma(arg);
        if (comma > 0) arg = arg.substring(0, comma).trim();

        // 1. Direct string literal: '{"a":{"b":"py"}}' / "..." / `...`
        String literal = unquoteStringLiteral(arg);
        if (literal != null) {
            return buildSymbolFromJsonText(literal, null);
        }

        // 2. readFileSync('./config.json', 'utf8')
        Matcher readMatcher = READ_FILE_JSON_PATTERN.matcher(arg);
        if (readMatcher.find()) {
            return resolveRelativeJsonFile(readMatcher.group(2), currentFile);
        }

        // 3. JSON.stringify(...)
        if (arg.startsWith("JSON.stringify(")) {
            int openParen = arg.indexOf('(');
            int closeParen = findMatchingCloseParen(arg, openParen);
            if (closeParen > openParen) {
                String inner = arg.substring(openParen + 1, closeParen).trim();
                int innerComma = findTopLevelComma(inner);
                if (innerComma > 0) inner = inner.substring(0, innerComma).trim();
                return resolveVariableSymbol(inner, text, cursorPos, analysis, currentFile);
            }
        }

        // 4. Local or imported variable identifier (e.g., JSON.parse(rawJson))
        if (isIdentifier(arg)) {
            // 4a. Check same-file initializer first
            String localRhs = findLocalVarInitializer(text, cursorPos, arg);
            if (localRhs != null) {
                String localLiteral = unquoteStringLiteral(localRhs.trim());
                if (localLiteral != null) {
                    return buildSymbolFromJsonText(localLiteral, null);
                }
                Matcher localRead = READ_FILE_JSON_PATTERN.matcher(localRhs);
                if (localRead.find()) {
                    return resolveRelativeJsonFile(localRead.group(2), currentFile);
                }
                if (localRhs.trim().startsWith("JSON.stringify(")) {
                    return resolveJsonParseArg(localRhs.trim(), text, cursorPos, analysis, currentFile, depth + 1);
                }
            }

            // 4b. Check imported identifier whose target module exports a JSON string or readFileSync
            if (analysis != null && currentFile != null) {
                JsSyntaxTree tree = analysis.getSyntaxTree();
                ScopeTree scopeTree = analysis.getScopeTree();
                if (tree != null && scopeTree != null) {
                    int scope = scopeTree.findScopeAt(cursorPos, tree);
                    int[] sym = scopeTree.lookupSymbol(arg, scope, cursorPos, tree);
                    if (sym != null && sym[1] > 0 && sym[1] < tree.nodeCount) {
                        String ann = tree.nodeTypeAnn[sym[1]];
                        if (ann != null && (ann.startsWith("@IMPORT:") || ann.startsWith("@REQUIRE:") || ann.startsWith("@REQUIRE_PROP:"))) {
                            return resolveImportedJsonString(ann, currentFile, depth + 1);
                        }
                    }
                }
            }
        }

        return null;
    }

    @Nullable
    private static JsChainResolver.ResolvedSymbol resolveImportedJsonString(
            String importAnn, File currentFile, int depth) {
        if (depth > 4) return null;
        String modulePath = null;
        String exportName = "default";
        if (importAnn.startsWith("@IMPORT:")) {
            int colon = importAnn.indexOf(':', 8);
            if (colon != -1) {
                modulePath = importAnn.substring(8, colon);
                exportName = importAnn.substring(colon + 1);
            }
        } else if (importAnn.startsWith("@REQUIRE_PROP:")) {
            int colon = importAnn.indexOf(':', 14);
            if (colon != -1) {
                modulePath = importAnn.substring(14, colon);
                exportName = importAnn.substring(colon + 1);
            }
        } else if (importAnn.startsWith("@REQUIRE:")) {
            modulePath = importAnn.substring(9);
        }
        if (modulePath == null || modulePath.isEmpty()) return null;

        LspLocation loc = ModuleResolver.resolveModulePath(currentFile.getAbsolutePath(), modulePath);
        if (loc == null || loc.uri == null) return null;
        File targetFile = new File(loc.uri);
        if (targetFile.getName().toLowerCase(Locale.ROOT).endsWith(".json")) {
            return resolveJsonFile(targetFile, exportName);
        }
        ParseResult targetRes = JsCstSupport.getOrParseJsFile(WorkspaceIndex.getInstance(), targetFile);
        if (targetRes == null || targetRes.source == null) return null;

        String exportedRhs = findExportedInitializerInSource(targetRes.source, exportName);
        if (exportedRhs == null) return null;
        String strVal = unquoteStringLiteral(exportedRhs.trim());
        if (strVal != null) {
            return buildSymbolFromJsonText(strVal, null);
        }
        if (exportedRhs.trim().startsWith("JSON.stringify(")) {
            return resolveJsonParseArg(exportedRhs.trim(), targetRes.source, targetRes.source.length(),
                    null, targetFile, depth + 1);
        }
        return null;
    }

    @Nullable
    public static JsChainResolver.ResolvedSymbol resolveJsonFile(File jsonFile, @Nullable String exportName) {
        if (jsonFile == null || !jsonFile.exists()) return null;
        try {
            String content = PlatformFileOps.readFile(jsonFile);
            return buildSymbolFromJsonText(content, exportName);
        } catch (Exception ignored) {
            return null;
        }
    }

    @Nullable
    private static JsChainResolver.ResolvedSymbol resolveRelativeJsonFile(String relPath, @Nullable File currentFile) {
        if (relPath == null || currentFile == null) return null;
        File parent = currentFile.getParentFile();
        File target = parent != null ? new File(parent, relPath) : null;
        if (target == null || !target.exists()) {
            LspLocation loc = ModuleResolver.resolveModulePath(currentFile.getAbsolutePath(), relPath);
            if (loc != null && loc.uri != null) {
                target = new File(loc.uri);
            }
        }
        return target != null && target.exists() ? resolveJsonFile(target, null) : null;
    }

    @Nullable
    private static JsChainResolver.ResolvedSymbol resolveVariableSymbol(
            String varName, String text, int cursorPos,
            @Nullable JsDocumentAnalysis analysis, @Nullable File currentFile) {
        if (!isIdentifier(varName) || analysis == null) return null;
        JsSyntaxTree tree = analysis.getSyntaxTree();
        ScopeTree scopeTree = analysis.getScopeTree();
        if (tree == null || scopeTree == null) return null;
        int scope = scopeTree.findScopeAt(cursorPos, tree);
        int[] sym = scopeTree.lookupSymbol(varName, scope, cursorPos, tree);
        if (sym == null || sym[1] <= 0 || sym[1] >= tree.nodeCount) return null;
        int nodeId = sym[1];
        String ann = tree.nodeTypeAnn[nodeId];
        if (ann != null && (ann.startsWith("@IMPORT:") || ann.startsWith("@REQUIRE:") || ann.startsWith("@REQUIRE_PROP:"))) {
            return JsChainResolver.resolveImport(ann, currentFile);
        }
        int objLit = JsChainResolver.findChildObjectLiteral(tree, nodeId);
        if (objLit > 0) {
            return new JsChainResolver.ResolvedSymbol(tree, objLit, "@INLINE_SHAPE_NODE:" + objLit, false);
        }
        return null;
    }

    @Nullable
    private static JsChainResolver.ResolvedSymbol walkJsonSuffix(
            JsChainResolver.ResolvedSymbol base, String suffix) {
        if (suffix == null || suffix.isEmpty() || base.tree == null || base.nodeId <= 0) return base;
        String[] parts = suffix.split("\\.");
        JsMemberChainResolver.ChainState state = new JsMemberChainResolver.ChainState(base.tree);
        state.activeNodeId = base.nodeId;
        state.inferredType = base.typeAnn;
        for (String p : parts) {
            String prop = p.trim();
            if (prop.isEmpty()) continue;
            JsMemberChainResolver.stepIntoInlineShapeNode(state, prop, false, null, null, null);
            if (state.exactMissingProperty) return null;
        }
        return new JsChainResolver.ResolvedSymbol(state.activeTree, state.activeNodeId, state.inferredType, false);
    }

    @Nullable
    static String findLocalVarInitializer(String text, int maxOffset, String varName) {
        if (text == null || varName == null || varName.isEmpty()) return null;
        int limit = Math.min(text.length(), Math.max(0, maxOffset));
        Pattern p = Pattern.compile(
                "(?:const|let|var)\\s+" + Pattern.quote(varName) + "\\s*(?::[^=]+)?=\\s*");
        Matcher m = p.matcher(text.substring(0, limit));
        int eqEnd = -1;
        while (m.find()) {
            eqEnd = m.end();
        }
        if (eqEnd < 0) return null;
        return extractStatementRhs(text, eqEnd);
    }

    @Nullable
    private static String findExportedInitializerInSource(String source, String exportName) {
        if (source == null) return null;
        Pattern p;
        if (exportName == null || exportName.isEmpty() || "default".equals(exportName)) {
            p = Pattern.compile("export\\s+default\\s+");
        } else {
            p = Pattern.compile("export\\s+(?:const|let|var)\\s+" + Pattern.quote(exportName) + "\\s*(?::[^=]+)?=\\s*");
        }
        Matcher m = p.matcher(source);
        if (m.find()) {
            return extractStatementRhs(source, m.end());
        }
        return null;
    }

    @Nullable
    static String extractStatementRhs(String text, int start) {
        int paren = 0, brace = 0, bracket = 0;
        char quote = 0;
        int i = start;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == '\\' && i + 1 < text.length()) {
                    i += 2;
                    continue;
                }
                if (c == quote) quote = 0;
            } else {
                if (c == '\'' || c == '"' || c == '`') quote = c;
                else if (c == '(') paren++;
                else if (c == ')') paren--;
                else if (c == '{') brace++;
                else if (c == '}') brace--;
                else if (c == '[') bracket++;
                else if (c == ']') bracket--;
                else if (c == ';' && paren <= 0 && brace <= 0 && bracket <= 0) break;
                else if ((c == '\n' || c == '\r') && paren <= 0 && brace <= 0 && bracket <= 0) break;
            }
            i++;
        }
        return text.substring(start, i).trim();
    }

    @Nullable
    static String unquoteStringLiteral(String s) {
        if (s == null || s.length() < 2) return null;
        char first = s.charAt(0);
        char last = s.charAt(s.length() - 1);
        if ((first == '\'' || first == '"' || first == '`') && first == last) {
            String inner = s.substring(1, s.length() - 1);
            // Unescape backslash-escaped quotes/escapes commonly used in JS string JSON payloads
            StringBuilder out = new StringBuilder(inner.length());
            for (int i = 0; i < inner.length(); i++) {
                char ch = inner.charAt(i);
                if (ch == '\\' && i + 1 < inner.length()) {
                    char next = inner.charAt(i + 1);
                    if (next == first || next == '\\' || next == '\'') {
                        out.append(next);
                        i++;
                        continue;
                    }
                }
                out.append(ch);
            }
            return out.toString();
        }
        return null;
    }

    private static String stripAwaitAndParens(String s) {
        String cur = s.trim();
        if (cur.startsWith("await ")) cur = cur.substring(6).trim();
        while (cur.startsWith("(") && cur.endsWith(")")) {
            int close = findMatchingCloseParen(cur, 0);
            if (close == cur.length() - 1) cur = cur.substring(1, cur.length() - 1).trim();
            else break;
        }
        return cur;
    }

    private static int findMatchingOpenParen(String text, int closePos) {
        int depth = 1;
        char quote = 0;
        for (int i = closePos - 1; i >= 0; i--) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == quote && !isEscaped(text, i)) quote = 0;
            } else {
                if (c == '\'' || c == '"' || c == '`') quote = c;
                else if (c == ')') depth++;
                else if (c == '(') {
                    depth--;
                    if (depth == 0) return i;
                }
            }
        }
        return -1;
    }

    static int findMatchingCloseParen(String text, int openPos) {
        int depth = 1;
        char quote = 0;
        for (int i = openPos + 1; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == '\\') {
                    i++;
                    continue;
                }
                if (c == quote) quote = 0;
            } else {
                if (c == '\'' || c == '"' || c == '`') quote = c;
                else if (c == '(') depth++;
                else if (c == ')') {
                    depth--;
                    if (depth == 0) return i;
                }
            }
        }
        return -1;
    }

    private static int findTopLevelComma(String s) {
        int p = 0, b = 0, k = 0;
        char quote = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                if (c == '\\') {
                    i++;
                    continue;
                }
                if (c == quote) quote = 0;
            } else {
                if (c == '\'' || c == '"' || c == '`') quote = c;
                else if (c == '(') p++;
                else if (c == ')') p--;
                else if (c == '{') b++;
                else if (c == '}') b--;
                else if (c == '[') k++;
                else if (c == ']') k--;
                else if (c == ',' && p == 0 && b == 0 && k == 0) return i;
            }
        }
        return -1;
    }

    @Nullable
    private static String extractQuotedFirstArg(String text) {
        int i = 0;
        while (i < text.length() && Character.isWhitespace(text.charAt(i))) i++;
        if (i >= text.length()) return null;
        char q = text.charAt(i);
        if (q != '\'' && q != '"') return null;
        int end = text.indexOf(q, i + 1);
        return end > i + 1 ? text.substring(i + 1, end) : null;
    }

    private static boolean isEscaped(String text, int idx) {
        int bs = 0;
        for (int j = idx - 1; j >= 0 && text.charAt(j) == '\\'; j--) bs++;
        return (bs & 1) == 1;
    }

    private static boolean isIdentifier(String s) {
        if (s == null || s.isEmpty() || !Character.isJavaIdentifierStart(s.charAt(0))) return false;
        for (int i = 1; i < s.length(); i++) {
            if (!Character.isJavaIdentifierPart(s.charAt(i))) return false;
        }
        return true;
    }
}
