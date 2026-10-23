package com.cocode.vcode.ide.core.diagnostic;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.autocomplete.ProjectSymbolIndex;
import com.cocode.vcode.ide.core.diagnostic.util.KnownElements;
import com.cocode.vcode.ide.core.diagnostic.util.TokenStream;
import com.cocode.vcode.ide.core.language.js.JsKeywords;
import com.cocode.vcode.ide.core.language.js.JsLexer;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.ParseResult;
import com.cocode.vcode.ide.core.language.js.ScopeTree;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.LspLocation;
import com.cocode.vcode.ide.core.lsp.ProjectIndex;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity;
import com.cocode.vcode.ide.core.vfs.VirtualFile;

import java.io.File;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Slow-lane diagnostic rule detecting undeclared identifiers and variables in JS/TS source.
 * When an unknown symbol is defined in another workspace file, attaches code-keyed quick fix
 * payloads to {@link Diagnostic#data} enabling zero-reparse auto-import generation.
 */
public class UndeclaredVariableRule implements DiagnosticRule {

    public static final String ID = "js-undeclared-variable";

    private static final Set<String> JS_KEYWORDS = JsKeywords.ALL_JS_TS_KEYWORDS;
    private static final Pattern PAT_IMPORT_DEFAULT = Pattern.compile("import\\s+([a-zA-Z0-9_$]+)\\s+from");
    private static final Pattern PAT_IMPORT_NAMESPACE = Pattern.compile("import\\s*\\*\\s*as\\s+([a-zA-Z0-9_$]+)\\s+from");
    private static final Pattern PAT_IMPORT_NAMED = Pattern.compile("import\\s*\\{([^}]+)\\}\\s*from");
    private static final Pattern PAT_REQUIRE_VAR = Pattern.compile("(?:const|let|var)\\s+([a-zA-Z0-9_$]+)\\s*=\\s*require\\s*\\(");
    private static final Pattern PAT_REQUIRE_DESTRUCTURE = Pattern.compile("(?:const|let|var)\\s*\\{([^}]+)\\}\\s*=\\s*require\\s*\\(");

    @NonNull
    @Override
    public String getId() {
        return ID;
    }

    @NonNull
    @Override
    public String[] getSupportedLanguages() {
        return new String[]{"javascript", "typescript"};
    }

    @NonNull
    @Override
    public DiagnosticLane getLane() {
        return DiagnosticLane.SLOW;
    }

    @Override
    public void check(@NonNull VirtualFile file,
                      @NonNull ParseResult parse,
                      @NonNull DiagnosticCollector out,
                      @Nullable CancellationToken token) {
        String text = parse.source;
        if (text == null || text.trim().isEmpty() || parse.tree == null) return;

        KnownElements.ensureLoaded();

        TokenStream mask = parse.tokens != null ? parse.tokens : JsLexer.tokenize(text);
        JsSyntaxTree tree = parse.tree;
        if (tree.nodesByOffset == null) {
            tree.buildNodesByOffset();
        }
        ScopeTree scopeTree = parse.scopeTree != null ? parse.scopeTree : ScopeTree.build(tree);

        boolean isNode = isNodeEnvironment(file, text);
        Set<String> importedSymbols = collectImportedSymbols(text, tree);
        if (scopeTree != null && !importedSymbols.isEmpty()) {
            for (String sym : importedSymbols) {
                if (scopeTree.lookupSymbol(sym, 0) == null) {
                    scopeTree.addSymbol(sym, 0, 0, JsSyntaxTree.N_VAR_DECL);
                }
            }
        }

        // Collect import / export ranges to exclude bindings within clauses
        int ieCount = 0;
        int[] ieStart = new int[16];
        int[] ieEnd = new int[16];
        for (int i = 1; i < tree.nodeCount; i++) {
            boolean isClause = (tree.nodeType[i] == JsSyntaxTree.N_IMPORT);
            if (tree.nodeType[i] == JsSyntaxTree.N_EXPORT) {
                int child = tree.nodeChild[i];
                if (child == 0 || tree.nodeType[child] == JsSyntaxTree.N_IDENTIFIER) {
                    if (!"default".equals(tree.nodeName[i])) {
                        isClause = true;
                    }
                }
            }
            if (isClause) {
                if (ieCount == ieStart.length) {
                    ieStart = java.util.Arrays.copyOf(ieStart, ieCount * 2);
                    ieEnd = java.util.Arrays.copyOf(ieEnd, ieCount * 2);
                }
                ieStart[ieCount] = tree.nodeStart[i];
                ieEnd[ieCount] = tree.nodeEnd[i];
                ieCount++;
            }
        }

        for (int t = 0; t < mask.length; t++) {
            if (token != null && token.isCancelled()) return;

            if (mask.types[t] != TokenStream.TK_IDENTIFIER) continue;
            int offset = mask.tokenStart[t];
            if (mask.isMasked(offset)) continue;

            int nextOffset = (t + 1 < mask.length) ? mask.tokenStart[t + 1] : text.length();
            int idEnd = offset;
            while (idEnd < nextOffset && (Character.isLetterOrDigit(text.charAt(idEnd)) || text.charAt(idEnd) == '_' || text.charAt(idEnd) == '$')) {
                idEnd++;
            }
            if (idEnd <= offset) continue;
            String id = text.substring(offset, idEnd);

            boolean isInsideImportExport = false;
            for (int k = 0; k < ieCount; k++) {
                if (offset >= ieStart[k] && offset < ieEnd[k]) {
                    isInsideImportExport = true;
                    break;
                }
            }
            if (isInsideImportExport) continue;

            t = idEnd - 1;

            if ("of".equals(id) || "from".equals(id) || "as".equals(id) || "target".equals(id) || "meta".equals(id)) {
                continue;
            }

            int preIndex = offset - 1;
            while (preIndex >= 0 && Character.isWhitespace(text.charAt(preIndex))) preIndex--;
            if (preIndex >= 0 && (text.charAt(preIndex) == '.' || text.charAt(preIndex) == '#')) continue;

            // Check preceding token for labels / typeof
            int prevTokenIdx = offset - 1;
            while (prevTokenIdx >= 0 && (mask.types[prevTokenIdx] == TokenStream.TK_WHITESPACE || mask.types[prevTokenIdx] == TokenStream.TK_COMMENT)) {
                prevTokenIdx--;
            }
            if (prevTokenIdx >= 0) {
                int checkTok = prevTokenIdx;
                if (mask.types[checkTok] == TokenStream.TK_PUNCT && text.charAt(mask.tokenStart[checkTok]) == '(') {
                    checkTok--;
                    while (checkTok >= 0 && (mask.types[checkTok] == TokenStream.TK_WHITESPACE || mask.types[checkTok] == TokenStream.TK_COMMENT)) {
                        checkTok--;
                    }
                }
                if (checkTok >= 0 && (mask.types[checkTok] == TokenStream.TK_KEYWORD || mask.types[checkTok] == TokenStream.TK_IDENTIFIER)) {
                    int kwStart = mask.tokenStart[checkTok];
                    int kwEnd = kwStart;
                    while (kwEnd < text.length() && (Character.isLetterOrDigit(text.charAt(kwEnd)) || text.charAt(kwEnd) == '$' || text.charAt(kwEnd) == '_')) kwEnd++;
                    String prevWord = text.substring(kwStart, kwEnd);
                    if ("break".equals(prevWord) || "continue".equals(prevWord) || "typeof".equals(prevWord)) {
                        continue;
                    }
                }
            }

            // Allow object keys in object literals: { key: value }
            int postIndex = idEnd;
            while (postIndex < text.length() && Character.isWhitespace(text.charAt(postIndex))) postIndex++;
            if (postIndex < text.length() && text.charAt(postIndex) == ':') {
                int preTok = offset - 1;
                while (preTok >= 0 && (mask.types[preTok] == TokenStream.TK_WHITESPACE || mask.types[preTok] == TokenStream.TK_COMMENT)) {
                    preTok--;
                }
                if (preTok >= 0 && mask.types[preTok] == TokenStream.TK_PUNCT) {
                    char prevChar = text.charAt(mask.tokenStart[preTok]);
                    if (prevChar == '{' || prevChar == ',') {
                        continue;
                    }
                }
            }

            // Verify AST identifier node
            boolean isAstIdentifier = false;
            boolean isAstDeclaration = false;
            if (tree.nodesByOffset != null) {
                int low = 1, high = tree.nodeCount - 1;
                while (low <= high) {
                    int mid = (low + high) >>> 1;
                    int nodeId = tree.nodesByOffset[mid];
                    if (tree.nodeStart[nodeId] < offset) {
                        low = mid + 1;
                    } else if (tree.nodeStart[nodeId] > offset) {
                        high = mid - 1;
                    } else {
                        int temp = mid;
                        while (temp >= 1 && tree.nodeStart[tree.nodesByOffset[temp]] == offset) {
                            int type = tree.nodeType[tree.nodesByOffset[temp]];
                            if (type == JsSyntaxTree.N_IDENTIFIER || type == JsSyntaxTree.N_CALL_EXPR || type == JsSyntaxTree.N_MEMBER_EXPR) {
                                isAstIdentifier = true;
                            } else if (tree.nodeName[tree.nodesByOffset[temp]] != null && (type == JsSyntaxTree.N_PARAM || type == JsSyntaxTree.N_VAR_DECL || type == JsSyntaxTree.N_FUNC_DECL || type == JsSyntaxTree.N_CLASS_DECL || type == JsSyntaxTree.N_METHOD || type == JsSyntaxTree.N_PROPERTY || type == JsSyntaxTree.N_GETTER || type == JsSyntaxTree.N_SETTER || type == JsSyntaxTree.N_IMPORT || type == JsSyntaxTree.N_ENUM || type == JsSyntaxTree.N_INTERFACE || type == JsSyntaxTree.N_TYPE_ALIAS)) {
                                isAstDeclaration = true;
                            }
                            temp--;
                        }
                        temp = mid + 1;
                        while (temp < tree.nodeCount && tree.nodeStart[tree.nodesByOffset[temp]] == offset) {
                            int type = tree.nodeType[tree.nodesByOffset[temp]];
                            if (type == JsSyntaxTree.N_IDENTIFIER || type == JsSyntaxTree.N_CALL_EXPR || type == JsSyntaxTree.N_MEMBER_EXPR) {
                                isAstIdentifier = true;
                            } else if (tree.nodeName[tree.nodesByOffset[temp]] != null && (type == JsSyntaxTree.N_PARAM || type == JsSyntaxTree.N_VAR_DECL || type == JsSyntaxTree.N_FUNC_DECL || type == JsSyntaxTree.N_CLASS_DECL || type == JsSyntaxTree.N_METHOD || type == JsSyntaxTree.N_PROPERTY || type == JsSyntaxTree.N_GETTER || type == JsSyntaxTree.N_SETTER || type == JsSyntaxTree.N_IMPORT || type == JsSyntaxTree.N_ENUM || type == JsSyntaxTree.N_INTERFACE || type == JsSyntaxTree.N_TYPE_ALIAS)) {
                                isAstDeclaration = true;
                            }
                            temp++;
                        }
                        break;
                    }
                }
            } else {
                isAstIdentifier = true;
            }

            if (isAstDeclaration) continue;
            if (!isAstIdentifier) continue;

            int scopeId = scopeTree.findScopeAt(offset, tree);
            int[] resolved = scopeTree.lookupSymbol(id, scopeId, offset, tree);

            if (resolved == null) {
                if (KnownElements.JS_GLOBALS.contains(id)) continue;
                if (JS_KEYWORDS.contains(id)) continue;
                if (isNode && KnownElements.NODE_GLOBALS.contains(id)) continue;
                if (KnownElements.NODE_GLOBALS.contains(id)) continue;
                if (importedSymbols.contains(id)) continue;
                ProjectSymbolIndex symIndex = ProjectSymbolIndex.getInstance();
                if (symIndex.getDependencyExports().containsKey(id) || symIndex.getDependencyMembers().containsKey(id)) {
                    continue;
                }

                // Check ProjectIndex for auto-import suggestion
                String suggestedModule = resolveSuggestedModule(file, id);
                Map<String, Object> data = null;
                if (suggestedModule != null) {
                    data = new HashMap<>();
                    data.put("missingSymbol", id);
                    data.put("suggestedModule", suggestedModule);
                }

                out.report(new Diagnostic(
                        SyntaxErrorRule.toRange(text, offset, offset + id.length()),
                        DiagnosticSeverity.ERROR,
                        "JS_UNDEFINED_VARIABLE",
                        "javascript",
                        "'" + id + "' is not defined",
                        null,
                        data
                ));
            }
        }
    }

    @Nullable
    private String resolveSuggestedModule(@NonNull VirtualFile currentFile, @NonNull String symbol) {
        try {
            ProjectIndex index = ProjectIndex.getInstance();
            if (index != null) {
                List<LspLocation> defs = index.findDefinitions(symbol);
                if (defs != null && !defs.isEmpty()) {
                    for (LspLocation loc : defs) {
                        if (loc == null || loc.uri == null) continue;
                        if (!loc.uri.equals(currentFile.getPath())) {
                            return computeRelativeModulePath(currentFile.getPath(), loc.uri);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    public static String computeRelativeModulePath(@NonNull String baseUri, @NonNull String targetUri) {
        String cleanBase = baseUri.startsWith("file://") ? baseUri.substring(7) : baseUri;
        String cleanTarget = targetUri.startsWith("file://") ? targetUri.substring(7) : targetUri;

        File baseFile = new File(cleanBase);
        File targetFile = new File(cleanTarget);
        File baseParent = baseFile.getParentFile();
        if (baseParent == null) return "./" + stripExtension(targetFile.getName());

        String targetNameNoExt = stripExtension(targetFile.getName());
        if (targetFile.getParentFile() != null && targetFile.getParentFile().equals(baseParent)) {
            return "./" + targetNameNoExt;
        }

        // Fallback to relative path representation
        String targetParentPath = targetFile.getParent();
        String baseParentPath = baseParent.getPath();
        if (targetParentPath != null && baseParentPath != null) {
            if (targetParentPath.startsWith(baseParentPath)) {
                String sub = targetParentPath.substring(baseParentPath.length()).replace('\\', '/');
                if (sub.startsWith("/")) sub = sub.substring(1);
                return "./" + (sub.isEmpty() ? "" : sub + "/") + targetNameNoExt;
            }
        }

        return "./" + targetNameNoExt;
    }

    private static String stripExtension(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static boolean isNodeEnvironment(VirtualFile file, String text) {
        if (file != null && file.toJavaFile() != null) {
            File root = ProjectSymbolIndex.getProjectRoot(file.toJavaFile());
            if (root != null && new File(root, "package.json").exists()) {
                return true;
            }
        }
        if (text != null) {
            return text.contains("require(") || text.contains("require (") ||
                    text.contains("module.exports") || text.contains("exports.") ||
                    text.contains("process.") || text.contains("__dirname") ||
                    text.contains("__filename") || text.contains("Buffer.") ||
                    text.contains("global.");
        }
        return false;
    }

    private static Set<String> collectImportedSymbols(String text, JsSyntaxTree tree) {
        Set<String> imported = new HashSet<>();
        if (tree != null) {
            for (int i = 1; i < tree.nodeCount; i++) {
                if (tree.nodeType[i] == JsSyntaxTree.N_IMPORT) {
                    int child = tree.nodeChild[i];
                    while (child > 0 && child < tree.nodeCount) {
                        String name = tree.nodeName[child];
                        if (name != null && !name.isEmpty() && !"{destructure}".equals(name)) {
                            imported.add(name);
                        }
                        child = tree.nodeSibling[child];
                    }
                }
            }
        }
        if (text != null) {
            extractImportedSymbolsFromText(text, imported);
        }
        return imported;
    }

    private static void extractImportedSymbolsFromText(String text, Set<String> imported) {
        Matcher m = PAT_IMPORT_DEFAULT.matcher(text);
        while (m.find()) {
            String name = m.group(1);
            if (name != null && !"type".equals(name)) {
                imported.add(name);
            }
        }
        m = PAT_IMPORT_NAMESPACE.matcher(text);
        while (m.find()) {
            imported.add(m.group(1));
        }
        m = PAT_IMPORT_NAMED.matcher(text);
        while (m.find()) {
            String clause = m.group(1);
            if (clause != null) {
                parseNamedClause(clause, imported);
            }
        }
        m = PAT_REQUIRE_VAR.matcher(text);
        while (m.find()) {
            imported.add(m.group(1));
        }
        m = PAT_REQUIRE_DESTRUCTURE.matcher(text);
        while (m.find()) {
            String clause = m.group(1);
            if (clause != null) {
                parseNamedClause(clause, imported);
            }
        }
    }

    private static void parseNamedClause(String clause, Set<String> imported) {
        String[] parts = clause.split(",");
        for (String p : parts) {
            String trimmed = p.trim();
            if (trimmed.isEmpty()) continue;
            if (trimmed.startsWith("type ")) {
                trimmed = trimmed.substring(5).trim();
            }
            if (trimmed.contains(" as ")) {
                String[] asParts = trimmed.split("\\s+as\\s+");
                if (asParts.length > 1) {
                    imported.add(asParts[1].trim());
                    continue;
                }
            } else if (trimmed.contains(":")) {
                String[] colonParts = trimmed.split(":");
                if (colonParts.length > 1) {
                    imported.add(colonParts[1].trim());
                    continue;
                }
            }
            if (trimmed.contains("=")) {
                trimmed = trimmed.substring(0, trimmed.indexOf('=')).trim();
            }
            if (!trimmed.isEmpty()) {
                imported.add(trimmed);
            }
        }
    }
}
