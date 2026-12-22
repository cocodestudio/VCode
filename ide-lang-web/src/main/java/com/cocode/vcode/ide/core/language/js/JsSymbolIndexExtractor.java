package com.cocode.vcode.ide.core.language.js;

import com.cocode.vcode.ide.core.diagnostic.util.TokenStream;
import com.cocode.vcode.ide.core.language.api.ExtractedFileSymbols;
import com.cocode.vcode.ide.core.language.api.SymbolIndexExtractor;
import com.cocode.vcode.ide.core.language.api.SymbolSyntaxUtils;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.lsp.SymbolEntry;
import com.cocode.vcode.ide.core.lsp.index.IndexSymbolEntry;
import com.cocode.vcode.ide.core.lsp.index.SymbolKey;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.presentation.CompletionPresentationNormalizer;
import com.cocode.vcode.ide.core.platform.VfsUri;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Extracts ES6/CommonJS exports, top-level classic-script globals, class/type members,
 * object-literal and return-value shapes, and JSDoc summaries for JS and TS documents.
 */
public final class JsSymbolIndexExtractor implements SymbolIndexExtractor {

    private static final int MAX_SHAPE_SCAN_CHARS = 500 * 1024;

    public static final class ObjectPropDescriptor {
        public final String name;
        public final String detail;
        public final int offset;
        public final int childObjStart;
        public final int childObjEnd;

        public ObjectPropDescriptor(String name, String detail, int offset, int childObjStart, int childObjEnd) {
            this.name = name;
            this.detail = detail != null ? detail : "";
            this.offset = offset;
            this.childObjStart = childObjStart;
            this.childObjEnd = childObjEnd;
        }
    }

    @NonNull
    @Override
    public ExtractedFileSymbols extract(@NonNull VfsUri uri,
                                        @NonNull String relPath,
                                        @NonNull TextSnapshot snapshot,
                                        @Nullable CstLease cst) {
        String text = snapshot.getText();
        if (text.isEmpty()) {
            return ExtractedFileSymbols.EMPTY;
        }
        String cleanRel = relPath.replace('\\', '/');
        String docUri = !snapshot.getUri().isEmpty() ? snapshot.getUri() : uri.getRaw();
        String fileName = uri.getLastPathSegment() != null && !uri.getLastPathSegment().isEmpty()
                ? uri.getLastPathSegment()
                : cleanRel;

        JsSyntaxTree tree = resolveTree(text, cst);
        if (tree == null) {
            Map<String, CompletionItem> fallbackSymbols = new LinkedHashMap<>();
            return new ExtractedFileSymbols.Builder()
                    .jsSymbols(fallbackSymbols)
                    .build();
        }

        List<SymbolEntry> symbolEntries = extractJsSymbolsFromTree(docUri, text, tree);
        Map<String, CompletionItem> jsSymbols = new LinkedHashMap<>();
        extractSymbolsFromJsTree(tree, jsSymbols, fileName);

        String langTag = ("typescript".equals(snapshot.getLanguageId()) || cleanRel.endsWith(".ts") || cleanRel.endsWith(".tsx"))
                ? "typescript" : "javascript";

        Map<String, String> signatures = new HashMap<>();
        Map<String, String> docSummaries = new HashMap<>();
        collectSignaturesAndDocs(text, tree, langTag, signatures, docSummaries);

        JsExportTable exportTable = JsExportTable.build(tree, docUri);
        List<CompletionItem> exports = collectExports(text, tree, fileName, exportTable, signatures);

        Set<String> exportedNames = new HashSet<>();
        for (CompletionItem ci : exports) {
            String expName = ci.getEffectiveInsertText();
            if (expName != null && !expName.isEmpty() && SymbolSyntaxUtils.isValidJsIdentifier(expName)) {
                exportedNames.add(expName);
            }
        }

        List<IndexSymbolEntry> globals = collectTopLevelGlobals(
                text, tree, cleanRel, 0, 0, exportedNames, signatures, docSummaries);

        Map<String, List<CompletionItem>> classMembers = extractClassMembersFromTree(tree);

        List<IndexSymbolEntry> entries = new ArrayList<>();
        appendExportEntries(text, tree, cleanRel, 0, 0, exports, docSummaries, entries);
        appendGlobalEntries(cleanRel, globals, entries);
        if (text.length() <= MAX_SHAPE_SCAN_CHARS) {
            appendObjectShapesAndReturnShapes(text, tree, cleanRel, 0, signatures, entries);
        }
        appendClassAndTsTypeEntries(text, tree, cleanRel, 0, exportedNames, docSummaries, classMembers, entries);

        TokenStream lexTokens = null;
        if (tree != null) {
            lexTokens = JsLexer.tokenize(text);
        }
        File sourceFile = docUri.startsWith("content://") ? null : new File(
                docUri.startsWith("file://") ? docUri.substring(7) : docUri);
        ScopeTree scopeTree = (cst != null && !cst.isClosed() && cst.snapshot().getText().length() == text.length())
                ? JsCstSupport.scope(cst) : null;
        ParseResult parseResult = new ParseResult(sourceFile, text, lexTokens, tree, scopeTree, ParseResult.MODE_FULL);
        JsCrossFileGraphExtractor.Result crossFileGraph = JsCrossFileGraphExtractor.extract(docUri, text, tree);

        return new ExtractedFileSymbols.Builder()
                .entries(entries)
                .symbolEntries(symbolEntries)
                .exportTable(exportTable)
                .parseResult(parseResult)
                .exports(exports)
                .jsGlobals(globals)
                .jsSymbols(jsSymbols)
                .classMembers(classMembers)
                .crossFileExports(crossFileGraph.getExports())
                .crossFileImports(crossFileGraph.getImports())
                .build();
    }

    /**
     * Extracts index entries for a standalone or embedded JS fragment with an optional 0-based {@code lineOffset}.
     */
    @NonNull
    public static List<IndexSymbolEntry> extractJsIndexEntries(@Nullable String text,
                                                               @Nullable String relativePath,
                                                               int fileId,
                                                               int lineOffset,
                                                               @Nullable JsSyntaxTree existingTree) {
        List<IndexSymbolEntry> entries = new ArrayList<>();
        if (text == null || text.isEmpty()) return entries;
        String cleanRel = relativePath != null ? relativePath.replace('\\', '/') : "";

        JsSyntaxTree tree = existingTree;
        if (tree == null) {
            TokenStream stream = JsLexer.tokenize(text);
            tree = JsParser.parseTopLevel(text, stream);
        }
        if (tree == null) return entries;

        Map<String, String> signatures = new HashMap<>();
        Map<String, String> docSummaries = new HashMap<>();
        String langTag = (cleanRel.endsWith(".ts") || cleanRel.endsWith(".tsx")) ? "typescript" : "javascript";
        collectSignaturesAndDocs(text, tree, langTag, signatures, docSummaries);

        String originName = !cleanRel.isEmpty() ? new File(cleanRel).getName() : "script.js";
        JsExportTable exportTable = JsExportTable.build(tree, cleanRel);
        List<CompletionItem> exports = collectExports(text, tree, originName, exportTable, signatures);

        Set<String> exportedNames = new HashSet<>();
        for (CompletionItem ci : exports) {
            String expName = ci.getEffectiveInsertText();
            if (expName != null && !expName.isEmpty() && SymbolSyntaxUtils.isValidJsIdentifier(expName)) {
                exportedNames.add(expName);
            }
        }

        List<IndexSymbolEntry> globals = collectTopLevelGlobals(
                text, tree, cleanRel, fileId, lineOffset, exportedNames, signatures, docSummaries);

        appendExportEntries(text, tree, cleanRel, fileId, lineOffset, exports, docSummaries, entries);
        appendGlobalEntries(cleanRel, globals, entries);
        if (lineOffset == 0 && text.length() <= MAX_SHAPE_SCAN_CHARS) {
            appendObjectShapesAndReturnShapes(text, tree, cleanRel, fileId, signatures, entries);
            Map<String, List<CompletionItem>> classes = extractClassMembersFromTree(tree);
            appendClassAndTsTypeEntries(text, tree, cleanRel, fileId, exportedNames, docSummaries, classes, entries);
        }
        return entries;
    }

    @Nullable
    private static JsSyntaxTree resolveTree(@NonNull String text, @Nullable CstLease cst) {
        if (cst != null && !cst.isClosed() && cst.snapshot().getText().length() == text.length()) {
            JsSyntaxTree cstTree = JsCstSupport.tree(cst);
            if (cstTree != null) {
                return cstTree;
            }
        }
        TokenStream stream = JsLexer.tokenize(text);
        return JsParser.parseTopLevel(text, stream);
    }

    @NonNull
    public static List<SymbolEntry> extractJsSymbolsFromTree(@NonNull String uri,
                                                             @Nullable String text,
                                                             @Nullable JsSyntaxTree tree) {
        List<SymbolEntry> results = new ArrayList<>();
        if (tree == null || text == null) return results;

        for (int i = 1; i < tree.nodeCount; i++) {
            int type = tree.nodeType[i];
            String name = tree.nodeName[i];
            if (name == null || name.isEmpty() || "{destructure}".equals(name)) continue;
            if (!SymbolSyntaxUtils.isValidJsIdentifier(name) && !"constructor".equals(name)) continue;

            int kind = -1;
            if (type == JsSyntaxTree.N_FUNC_DECL || type == JsSyntaxTree.N_ARROW_FUNC) {
                kind = SymbolEntry.KIND_FUNCTION;
            } else if (type == JsSyntaxTree.N_METHOD || type == JsSyntaxTree.N_GETTER || type == JsSyntaxTree.N_SETTER) {
                kind = SymbolEntry.KIND_METHOD;
            } else if (type == JsSyntaxTree.N_CLASS_DECL) {
                kind = SymbolEntry.KIND_CLASS;
            } else if (type == JsSyntaxTree.N_VAR_DECL) {
                if (tree.nodeParent[i] > 0 && tree.nodeType[tree.nodeParent[i]] == JsSyntaxTree.N_IMPORT) {
                    continue;
                }
                if (tree.nodeTypeAnn != null && tree.nodeTypeAnn[i] != null &&
                        (tree.nodeTypeAnn[i].startsWith("@IMPORT:")
                                || tree.nodeTypeAnn[i].startsWith("@REQUIRE:")
                                || tree.nodeTypeAnn[i].startsWith("@REQUIRE_PROP:"))) {
                    continue;
                }
                int start = tree.nodeStart[i];
                int end = Math.min(tree.nodeEnd[i], text.length());
                if (start >= 0 && start < end) {
                    String stmt = text.substring(start, end);
                    kind = (stmt.contains("=>") || stmt.contains("function"))
                            ? SymbolEntry.KIND_FUNCTION : SymbolEntry.KIND_VARIABLE;
                } else {
                    kind = SymbolEntry.KIND_VARIABLE;
                }
            }

            if (kind != -1) {
                int nameStart = tree.nodeStart[i];
                int nameIndex = text.indexOf(name, nameStart);
                if (nameIndex != -1 && nameIndex < tree.nodeEnd[i]) {
                    nameStart = nameIndex;
                }
                String detail = extractParametersDetail(tree, i);
                LspPosition pos = SymbolSyntaxUtils.offsetToPosition(text, nameStart);
                LspRange range = new LspRange(pos, new LspPosition(pos.line, pos.character + name.length()));
                results.add(new SymbolEntry(name, uri, range, kind, detail));
            }
        }
        return results;
    }

    @Nullable
    public static String extractParametersDetail(@Nullable JsSyntaxTree tree, int node) {
        if (tree == null || node <= 0 || node >= tree.nodeCount) return null;
        int type = tree.nodeType[node];
        if (type == JsSyntaxTree.N_FUNC_DECL || type == JsSyntaxTree.N_ARROW_FUNC || type == JsSyntaxTree.N_METHOD) {
            List<String> params = new ArrayList<>();
            int child = tree.nodeChild[node];
            int guard = 0;
            while (child > 0 && child < tree.nodeCount && ++guard <= tree.nodeCount) {
                if (tree.nodeType[child] == JsSyntaxTree.N_PARAM) {
                    String pName = tree.nodeName[child] != null ? tree.nodeName[child] : "arg";
                    if ((tree.nodeExtra[child] & JsSyntaxTree.FLAG_REST) != 0) {
                        pName = "..." + pName;
                    } else if ((tree.nodeExtra[child] & JsSyntaxTree.FLAG_DEFAULT) != 0) {
                        pName = pName + "=?";
                    }
                    params.add(pName);
                }
                child = tree.nodeSibling[child];
            }
            return String.join(", ", params);
        } else if (type == JsSyntaxTree.N_CLASS_DECL) {
            int child = tree.nodeChild[node];
            int guard = 0;
            while (child > 0 && child < tree.nodeCount && ++guard <= tree.nodeCount) {
                if (tree.nodeType[child] == JsSyntaxTree.N_METHOD && "constructor".equals(tree.nodeName[child])) {
                    return extractParametersDetail(tree, child);
                }
                child = tree.nodeSibling[child];
            }
            String superName = tree.nodeTypeAnn[node];
            if (superName != null && !superName.isEmpty()) {
                for (int s = 1; s < tree.nodeCount; s++) {
                    if (tree.nodeType[s] == JsSyntaxTree.N_CLASS_DECL && superName.equals(tree.nodeName[s])) {
                        return extractParametersDetail(tree, s);
                    }
                }
            }
            return "";
        } else if (type == JsSyntaxTree.N_VAR_DECL) {
            int child = tree.nodeChild[node];
            if (child > 0 && child < tree.nodeCount) {
                return extractParametersDetail(tree, child);
            }
        }
        return null;
    }

    private static void collectSignaturesAndDocs(@NonNull String text,
                                                 @NonNull JsSyntaxTree tree,
                                                 @NonNull String langTag,
                                                 @NonNull Map<String, String> signatures,
                                                 @NonNull Map<String, String> docSummaries) {
        for (int i = 1; i < tree.nodeCount; i++) {
            int type = tree.nodeType[i];
            if (type == JsSyntaxTree.N_FUNC_DECL || type == JsSyntaxTree.N_ARROW_FUNC) {
                String name = tree.nodeName[i];
                int ownerNode = i;
                if ((name == null || name.isEmpty())
                        && type == JsSyntaxTree.N_ARROW_FUNC
                        && tree.nodeParent[i] > 0
                        && tree.nodeType[tree.nodeParent[i]] == JsSyntaxTree.N_VAR_DECL) {
                    ownerNode = tree.nodeParent[i];
                    name = tree.nodeName[ownerNode];
                }
                if (name != null && !name.isEmpty() && SymbolSyntaxUtils.isValidJsIdentifier(name)) {
                    String detail = extractParametersDetail(tree, i);
                    String sig = detail != null ? "(" + detail + ")" : "()";
                    signatures.put(name, sig);

                    int docOffset = (tree.nodeParent[ownerNode] > 0
                            && tree.nodeType[tree.nodeParent[ownerNode]] == JsSyntaxTree.N_EXPORT)
                            ? tree.nodeStart[tree.nodeParent[ownerNode]]
                            : tree.nodeStart[ownerNode];
                    DocCommentParser.DocCommentInfo docInfo = DocCommentParser.extractDoc(text, docOffset);
                    if (docInfo != null && !docInfo.isEmpty()) {
                        String docMd = docInfo.toMarkdown("function " + name + sig, "javascript");
                        if (!docMd.isEmpty()) {
                            docSummaries.put(name, docMd);
                        }
                    }
                }
            } else if (type == JsSyntaxTree.N_CLASS_DECL
                    || type == JsSyntaxTree.N_INTERFACE
                    || type == JsSyntaxTree.N_TYPE_ALIAS) {
                String name = tree.nodeName[i];
                if (name != null && !name.isEmpty() && SymbolSyntaxUtils.isValidJsIdentifier(name)) {
                    int docOffset = (tree.nodeParent[i] > 0
                            && tree.nodeType[tree.nodeParent[i]] == JsSyntaxTree.N_EXPORT)
                            ? tree.nodeStart[tree.nodeParent[i]]
                            : tree.nodeStart[i];
                    DocCommentParser.DocCommentInfo docInfo = DocCommentParser.extractDoc(text, docOffset);
                    if (docInfo != null && !docInfo.isEmpty()) {
                        String keyword = (type == JsSyntaxTree.N_INTERFACE) ? "interface "
                                : (type == JsSyntaxTree.N_TYPE_ALIAS ? "type " : "class ");
                        String docLang = (type == JsSyntaxTree.N_CLASS_DECL) ? "javascript" : langTag;
                        String docMd = docInfo.toMarkdown(keyword + name, docLang);
                        if (!docMd.isEmpty()) {
                            docSummaries.put(name, docMd);
                        }
                    }
                }
            }
        }
    }

    private static List<CompletionItem> collectExports(@NonNull String text,
                                                       @NonNull JsSyntaxTree tree,
                                                       @NonNull String originFileName,
                                                       @NonNull JsExportTable exportTable,
                                                       @NonNull Map<String, String> signatures) {
        List<CompletionItem> exports = new ArrayList<>();
        Set<String> seen = new HashSet<>();

        for (int e = 0; e < exportTable.count; e++) {
            String name = exportTable.exportName[e];
            if (name != null && !name.isEmpty() && SymbolSyntaxUtils.isValidJsIdentifier(name) && seen.add(name)) {
                String sig = signatures.getOrDefault(name, "");
                exports.add(new CompletionItem(name + sig, name, "Export", CompletionItem.Type.VALUE, 0));
            }
        }

        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == JsSyntaxTree.N_EXPORT && "default".equals(tree.nodeName[i])) {
                int child = tree.nodeChild[i];
                String defName = (child != 0) ? tree.nodeName[child] : null;
                if (defName == null || defName.isEmpty() || "default".equals(defName)) {
                    int dot = originFileName.lastIndexOf('.');
                    defName = dot > 0 ? originFileName.substring(0, dot) : originFileName;
                }
                if (SymbolSyntaxUtils.isValidJsIdentifier(defName) && seen.add(defName)) {
                    String sig = signatures.getOrDefault(defName, "");
                    exports.add(new CompletionItem(defName + sig, defName, "Default Export", CompletionItem.Type.VALUE, 0));
                }
            }
        }

        scanCommonJsModuleExports(text, originFileName, signatures, seen, exports);
        return exports;
    }

    private static void scanCommonJsModuleExports(@NonNull String text,
                                                  @NonNull String originFileName,
                                                  @NonNull Map<String, String> signatures,
                                                  @NonNull Set<String> seen,
                                                  @NonNull List<CompletionItem> exports) {
        int searchFrom = 0;
        while (searchFrom < text.length()) {
            int idx = text.indexOf("module.exports", searchFrom);
            if (idx < 0) break;
            int after = idx + 14;
            if (after < text.length() && text.charAt(after) == '.') {
                int propStart = after + 1;
                int p = propStart;
                while (p < text.length() && isIdentPart(text.charAt(p))) p++;
                String propName = p > propStart ? text.substring(propStart, p) : "";
                if (SymbolSyntaxUtils.isValidJsIdentifier(propName) && seen.add(propName)) {
                    String sig = signatures.getOrDefault(propName, "");
                    exports.add(new CompletionItem(propName + sig, propName, "module.exports", CompletionItem.Type.VALUE, 0));
                }
                searchFrom = p;
                continue;
            }
            int eq = text.indexOf('=', after);
            if (eq < 0) break;
            int p = eq + 1;
            while (p < text.length() && Character.isWhitespace(text.charAt(p))) p++;
            if (p < text.length() && text.charAt(p) == '{') {
                int close = text.indexOf('}', p + 1);
                if (close > p) {
                    String inner = text.substring(p + 1, close);
                    for (String part : inner.split(",")) {
                        String name = extractObjectExportKey(part);
                        if (SymbolSyntaxUtils.isValidJsIdentifier(name) && seen.add(name)) {
                            String sig = signatures.getOrDefault(name, "");
                            exports.add(new CompletionItem(name + sig, name, "module.exports", CompletionItem.Type.VALUE, 0));
                        }
                    }
                    searchFrom = close + 1;
                    continue;
                }
            } else {
                int start = p;
                while (p < text.length() && isIdentPart(text.charAt(p))) p++;
                String name = p > start ? text.substring(start, p) : "";
                if (name.isEmpty()) {
                    int dot = originFileName.lastIndexOf('.');
                    name = dot > 0 ? originFileName.substring(0, dot) : originFileName;
                }
                if (SymbolSyntaxUtils.isValidJsIdentifier(name) && seen.add(name)) {
                    String sig = signatures.getOrDefault(name, "");
                    exports.add(new CompletionItem(name + sig, name, "module.exports", CompletionItem.Type.VALUE, 0));
                }
            }
            searchFrom = Math.max(after, p);
        }
    }

    @NonNull
    private static String extractObjectExportKey(@NonNull String part) {
        String name = part.trim();
        int commentIdx = name.indexOf("//");
        if (commentIdx >= 0) name = name.substring(0, commentIdx).trim();
        if (name.isEmpty()) return "";
        int colon = name.indexOf(':');
        int paren = name.indexOf('(');
        if (colon > 0 && (paren < 0 || colon < paren)) {
            name = name.substring(0, colon).trim();
        } else if (paren > 0) {
            name = name.substring(0, paren).trim();
        }
        return SymbolSyntaxUtils.stripQuotes(name).trim();
    }

    private static List<IndexSymbolEntry> collectTopLevelGlobals(@NonNull String text,
                                                                @NonNull JsSyntaxTree tree,
                                                                @NonNull String cleanRel,
                                                                int fileId,
                                                                int lineOffset,
                                                                @NonNull Set<String> exportedNames,
                                                                @NonNull Map<String, String> signatures,
                                                                @NonNull Map<String, String> docSummaries) {
        List<IndexSymbolEntry> globals = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int i = 1; i < tree.nodeCount; i++) {
            int parent = tree.nodeParent[i];
            boolean isTopLevel = (parent == 0);
            boolean isTopDestructured = !isTopLevel && parent > 0 && parent < tree.nodeCount
                    && tree.nodeType[parent] == JsSyntaxTree.N_VAR_DECL
                    && "{destructure}".equals(tree.nodeName[parent])
                    && tree.nodeParent[parent] == 0;
            if (!isTopLevel && !isTopDestructured) continue;

            int type = tree.nodeType[i];
            if (type != JsSyntaxTree.N_FUNC_DECL && type != JsSyntaxTree.N_ARROW_FUNC
                    && type != JsSyntaxTree.N_VAR_DECL && type != JsSyntaxTree.N_CLASS_DECL) {
                continue;
            }
            if (tree.nodeTypeAnn != null && tree.nodeTypeAnn[i] != null &&
                    (tree.nodeTypeAnn[i].startsWith("@IMPORT:")
                            || tree.nodeTypeAnn[i].startsWith("@REQUIRE:")
                            || tree.nodeTypeAnn[i].startsWith("@REQUIRE_PROP:"))) {
                continue;
            }

            String name = tree.nodeName[i];
            if (name == null || name.isEmpty() || !SymbolSyntaxUtils.isValidJsIdentifier(name)) continue;
            if (exportedNames.contains(name) || !seen.add(name)) continue;

            int line = SymbolSyntaxUtils.computeLineNumber(text, tree.nodeStart[i]) + lineOffset;
            String defaultDetail = resolveGlobalDetail(tree, i, type);
            String detail = signatures.getOrDefault(name, defaultDetail);
            String inferredType = (type == JsSyntaxTree.N_VAR_DECL) ? inferSimpleGlobalType(text, tree, i) : null;
            String docSummary = docSummaries.get(name);
            String packedDetail = (inferredType != null || (docSummary != null && !docSummary.isEmpty()))
                    ? IndexSymbolEntry.formatDetail(detail, inferredType, docSummary)
                    : detail;
            String key = SymbolKey.jsGlobal(cleanRel, name);
            globals.add(new IndexSymbolEntry(
                    key, name, IndexSymbolEntry.KIND_JS_GLOBAL,
                    IndexSymbolEntry.FLAG_NONE, fileId, line, packedDetail, docSummary));
        }
        return globals;
    }

    @Nullable
    private static String inferSimpleGlobalType(@NonNull String text, @NonNull JsSyntaxTree tree, int nodeIdx) {
        String ann = tree.nodeTypeAnn != null ? tree.nodeTypeAnn[nodeIdx] : null;
        if (ann != null && !ann.isEmpty()
                && !ann.startsWith("@IMPORT:")
                && !ann.startsWith("@REQUIRE:")
                && !ann.startsWith("@REQUIRE_PROP:")) {
            return ann;
        }
        int start = tree.nodeStart[nodeIdx];
        if (start < 0 || start >= text.length()) return null;
        int end = (tree.nodeEnd[nodeIdx] > start) ? Math.min(tree.nodeEnd[nodeIdx], text.length()) : Math.min(start + 256, text.length());
        int eq = text.indexOf('=', start);
        if (eq < 0 || eq >= end) return null;
        int p = eq + 1;
        while (p < end && Character.isWhitespace(text.charAt(p))) p++;
        if (p >= end) return null;
        char c = text.charAt(p);
        if (c == '"' || c == '\'' || c == '`') return "@STRING";
        if (c == '[') return "@ARRAY";
        if (Character.isDigit(c) || (c == '-' && p + 1 < end && Character.isDigit(text.charAt(p + 1)))) return "@NUMBER";
        if (text.startsWith("true", p) || text.startsWith("false", p)) return "@BOOLEAN";
        if (text.startsWith("new ", p)) {
            int clsStart = p + 4;
            while (clsStart < end && Character.isWhitespace(text.charAt(clsStart))) clsStart++;
            int clsEnd = clsStart;
            while (clsEnd < end && isIdentPart(text.charAt(clsEnd))) clsEnd++;
            if (clsEnd > clsStart) {
                return text.substring(clsStart, clsEnd);
            }
        }
        return null;
    }

    private static String resolveGlobalDetail(@NonNull JsSyntaxTree tree, int nodeIdx, int type) {
        if (type == JsSyntaxTree.N_CLASS_DECL) return "class";
        if (type == JsSyntaxTree.N_VAR_DECL) {
            int kindFlag = tree.nodeExtra[nodeIdx] & 0x3;
            if (kindFlag == JsSyntaxTree.FLAG_CONST) return "const";
            if (kindFlag == JsSyntaxTree.FLAG_LET) return "let";
            if (kindFlag == JsSyntaxTree.FLAG_VAR) return "var";
        }
        return "global";
    }

    @NonNull
    public static Map<String, List<CompletionItem>> extractClassMembersFromTree(@NonNull JsSyntaxTree tree) {
        Map<String, List<CompletionItem>> fileClasses = new HashMap<>();
        for (int i = 1; i < tree.nodeCount; i++) {
            int nodeType = tree.nodeType[i];
            if (nodeType != JsSyntaxTree.N_CLASS_DECL && nodeType != JsSyntaxTree.N_INTERFACE
                    && nodeType != JsSyntaxTree.N_ENUM && nodeType != JsSyntaxTree.N_TYPE_ALIAS) {
                continue;
            }
            String className = tree.nodeName[i];
            if (className == null || className.isEmpty()) continue;

            List<CompletionItem> members = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            int child = tree.nodeChild[i];
            while (child != 0) {
                int cType = tree.nodeType[child];
                String name = tree.nodeName[child];
                if (name != null && !name.isEmpty() && !seen.contains(name) && !isIgnoredProp(name)
                        && (SymbolSyntaxUtils.isValidJsIdentifier(name) || "constructor".equals(name))) {
                    if (cType == JsSyntaxTree.N_METHOD || cType == JsSyntaxTree.N_GETTER || cType == JsSyntaxTree.N_SETTER) {
                        seen.add(name);
                        members.add(CompletionPresentationNormalizer.applyOrigin(
                                new CompletionItem(name, name + "(|)", "", CompletionItem.Type.FUNCTION, 0),
                                "()", className));
                    } else if (cType == JsSyntaxTree.N_PROPERTY) {
                        seen.add(name);
                        members.add(CompletionPresentationNormalizer.applyOrigin(
                                new CompletionItem(name, name, "", CompletionItem.Type.VALUE, 0),
                                null, className));
                    }
                }
                child = tree.nodeSibling[child];
            }

            if (nodeType == JsSyntaxTree.N_TYPE_ALIAS && tree.nodeTypeAnn[i] != null) {
                Map<String, String> propMap = JsAutoCompleteEngine.extractObjectTypePropertyMap(tree.nodeTypeAnn[i]);
                for (Map.Entry<String, String> entry : propMap.entrySet()) {
                    String pName = entry.getKey();
                    String pType = entry.getValue();
                    if (pName != null && !pName.isEmpty() && SymbolSyntaxUtils.isValidJsIdentifier(pName) && seen.add(pName)) {
                        boolean isMethod = pType.startsWith("(") || pType.contains("=>");
                        members.add(CompletionPresentationNormalizer.applyOrigin(
                                new CompletionItem(pName, isMethod ? pName + "(|)" : pName, "",
                                        isMethod ? CompletionItem.Type.FUNCTION : CompletionItem.Type.VALUE, 0),
                                isMethod ? "()" : (!pType.isEmpty() ? ": " + pType : null), className));
                    }
                }
            }

            String[] shapes = tree.shapeTable.get(i);
            if (shapes != null) {
                for (String key : shapes) {
                    if (key != null && !key.isEmpty() && !seen.contains(key) && !isIgnoredProp(key)
                            && SymbolSyntaxUtils.isValidJsIdentifier(key)) {
                        seen.add(key);
                        members.add(CompletionPresentationNormalizer.applyOrigin(
                                new CompletionItem(key, key, "", CompletionItem.Type.VALUE, 0),
                                null, className));
                    }
                }
            }
            fileClasses.put(className, members);
        }
        return fileClasses;
    }

    private static void appendExportEntries(@NonNull String text,
                                            @NonNull JsSyntaxTree tree,
                                            @NonNull String cleanRel,
                                            int fileId,
                                            int lineOffset,
                                            @NonNull List<CompletionItem> exports,
                                            @NonNull Map<String, String> docSummaries,
                                            @NonNull List<IndexSymbolEntry> entries) {
        for (CompletionItem ci : exports) {
            String name = ci.getEffectiveInsertText();
            if (name == null || name.isEmpty() || !SymbolSyntaxUtils.isValidJsIdentifier(name)) continue;

            int line = findDeclarationLine(text, tree, name) + lineOffset;
            String detail = ci.getDetail();
            String docSummary = docSummaries.get(name);
            String packedDetail = (docSummary != null && !docSummary.isEmpty())
                    ? IndexSymbolEntry.formatDetail(
                            IndexSymbolEntry.extractSignature(detail),
                            IndexSymbolEntry.extractReturnShape(detail),
                            docSummary)
                    : detail;

            entries.add(new IndexSymbolEntry(
                    SymbolKey.jsExport(cleanRel, name), name,
                    IndexSymbolEntry.KIND_JS_EXPORT, IndexSymbolEntry.FLAG_EXPORTED, fileId, line, packedDetail, docSummary));
            entries.add(new IndexSymbolEntry(
                    SymbolKey.jsExportScoped(name, cleanRel), name,
                    IndexSymbolEntry.KIND_JS_EXPORT, IndexSymbolEntry.FLAG_EXPORTED, fileId, line, packedDetail, docSummary));
            entries.add(new IndexSymbolEntry(
                    SymbolKey.jsSymbolGlobalLookup(name, cleanRel), name,
                    IndexSymbolEntry.KIND_JS_EXPORT, IndexSymbolEntry.FLAG_EXPORTED, fileId, line, packedDetail, docSummary));
        }
    }

    private static void appendGlobalEntries(@NonNull String cleanRel,
                                            @NonNull List<IndexSymbolEntry> globals,
                                            @NonNull List<IndexSymbolEntry> entries) {
        entries.addAll(globals);
        for (IndexSymbolEntry g : globals) {
            entries.add(new IndexSymbolEntry(
                    SymbolKey.jsGlobalSymbol(g.getName(), cleanRel),
                    g.getName(), g.getKind(), g.getFlags(),
                    g.getFileId(), g.getLine(), g.getDetail(), g.getDocSummary()));
        }
    }

    private static void appendObjectShapesAndReturnShapes(@NonNull String text,
                                                          @NonNull JsSyntaxTree tree,
                                                          @NonNull String cleanRel,
                                                          int fileId,
                                                          @NonNull Map<String, String> signatures,
                                                          @NonNull List<IndexSymbolEntry> entries) {
        JsShapeScanner.appendObjectShapesAndReturnShapes(text, tree, cleanRel, fileId, signatures, entries);
    }

    private static void appendClassAndTsTypeEntries(@NonNull String text,
                                                    @NonNull JsSyntaxTree tree,
                                                    @NonNull String cleanRel,
                                                    int fileId,
                                                    @NonNull Set<String> exportedNames,
                                                    @NonNull Map<String, String> docSummaries,
                                                    @NonNull Map<String, List<CompletionItem>> classes,
                                                    @NonNull List<IndexSymbolEntry> entries) {
        for (Map.Entry<String, List<CompletionItem>> entry : classes.entrySet()) {
            String className = entry.getKey();
            if (className == null || className.isEmpty()) continue;

            boolean isTsType = false;
            for (int i = 1; i < tree.nodeCount; i++) {
                if ((tree.nodeType[i] == JsSyntaxTree.N_INTERFACE || tree.nodeType[i] == JsSyntaxTree.N_TYPE_ALIAS)
                        && className.equals(tree.nodeName[i])) {
                    isTsType = true;
                    String tsKey = SymbolKey.tsType(cleanRel, className);
                    byte flags = exportedNames.contains(className) ? IndexSymbolEntry.FLAG_EXPORTED : IndexSymbolEntry.FLAG_NONE;
                    String docSummary = docSummaries.get(className);
                    String packedDetail = (docSummary != null && !docSummary.isEmpty())
                            ? IndexSymbolEntry.formatDetail("interface", null, docSummary) : "interface";
                    int line = SymbolSyntaxUtils.computeLineNumber(text, tree.nodeStart[i]);
                    entries.add(new IndexSymbolEntry(tsKey, className, IndexSymbolEntry.KIND_TS_TYPE, flags, fileId, line, packedDetail, docSummary));
                    break;
                }
            }

            for (CompletionItem member : entry.getValue()) {
                String memberName = member.getLabel();
                if (memberName == null || memberName.isEmpty()) continue;
                if (!isTsType) {
                    entries.add(new IndexSymbolEntry(
                            SymbolKey.jsClassMember(className, memberName),
                            memberName, IndexSymbolEntry.KIND_JS_CLASS_MEMBER, IndexSymbolEntry.FLAG_NONE, fileId, 1, member.getDetail()));
                }
                entries.add(new IndexSymbolEntry(
                        SymbolKey.jsMember(cleanRel, className, memberName),
                        memberName, IndexSymbolEntry.KIND_JS_MEMBER, IndexSymbolEntry.FLAG_NONE, fileId, 1, member.getDetail()));
            }
        }
    }

    public static void extractSymbolsFromJsText(@Nullable String jsContent,
                                                @NonNull Map<String, CompletionItem> result,
                                                @Nullable String origin) {
        if (jsContent == null || jsContent.trim().isEmpty()) return;
        try {
            TokenStream stream = JsLexer.tokenize(jsContent);
            JsSyntaxTree tree = JsParser.parseTopLevel(jsContent, stream);
            if (tree != null) {
                extractSymbolsFromJsTree(tree, result, origin);
            }
        } catch (Exception ignored) {
        }
    }

    public static void extractSymbolsFromJsTree(@Nullable JsSyntaxTree tree,
                                                @NonNull Map<String, CompletionItem> result,
                                                @Nullable String origin) {
        if (tree == null) return;
        Map<String, String> signatures = new HashMap<>();
        for (int i = 1; i < tree.nodeCount; i++) {
            int type = tree.nodeType[i];
            if (type == JsSyntaxTree.N_FUNC_DECL || type == JsSyntaxTree.N_ARROW_FUNC) {
                String name = tree.nodeName[i];
                if (name != null && !name.isEmpty() && SymbolSyntaxUtils.isValidJsIdentifier(name)) {
                    String detail = extractParametersDetail(tree, i);
                    signatures.put(name, detail != null ? "(" + detail + ")" : "()");
                }
            }
        }

        for (int i = 1; i < tree.nodeCount; i++) {
            int parent = tree.nodeParent[i];
            if (parent != 0 && tree.nodeType[parent] != JsSyntaxTree.N_EXPORT) continue;
            int type = tree.nodeType[i];
            String name = tree.nodeName[i];
            if (name == null || name.isEmpty() || !SymbolSyntaxUtils.isValidJsIdentifier(name)) continue;

            if (type == JsSyntaxTree.N_FUNC_DECL) {
                addOrMergeJsSymbol(result, name, name, name, origin, CompletionItem.Type.FUNCTION);
            } else if (type == JsSyntaxTree.N_VAR_DECL) {
                addOrMergeJsSymbol(result, name, name, name, origin,
                        signatures.containsKey(name) ? CompletionItem.Type.FUNCTION : CompletionItem.Type.VALUE);
            } else if (type == JsSyntaxTree.N_CLASS_DECL) {
                addOrMergeJsSymbol(result, name, name, name, origin, CompletionItem.Type.KEYWORD);
            }
        }

        try {
            JsExportTable exportTable = JsExportTable.build(tree, origin);
            for (int e = 0; e < exportTable.count; e++) {
                String expName = exportTable.exportName[e];
                if (expName != null && SymbolSyntaxUtils.isValidJsIdentifier(expName)) {
                    addOrMergeJsSymbol(result, expName, expName, expName, origin,
                            signatures.containsKey(expName) ? CompletionItem.Type.FUNCTION : CompletionItem.Type.VALUE);
                }
            }
        } catch (Exception ignored) {
        }
    }

    public static void addOrMergeJsSymbol(@NonNull Map<String, CompletionItem> result,
                                          @Nullable String key,
                                          @NonNull String label,
                                          @NonNull String insertText,
                                          @Nullable String origin,
                                          @NonNull CompletionItem.Type type) {
        SymbolSyntaxUtils.addOrMergeJsSymbol(result, key, label, insertText, origin, type);
    }

    @NonNull
    public static List<ObjectPropDescriptor> extractObjectLiteralMembers(@Nullable String content, int objStart, int objEnd) {
        return JsShapeScanner.extractObjectLiteralMembers(content, objStart, objEnd);
    }

    @NonNull
    public static List<File> extractJsImports(@Nullable String jsContent,
                                              @Nullable File baseFile,
                                              @Nullable File projectRoot,
                                              @NonNull java.util.function.Predicate<File> liveDocumentCheck) {
        return JsShapeScanner.extractJsImports(jsContent, baseFile, projectRoot, liveDocumentCheck);
    }

    private static int findDeclarationLine(@NonNull String text, @NonNull JsSyntaxTree tree, @NonNull String name) {
        for (int i = 1; i < tree.nodeCount; i++) {
            if (name.equals(tree.nodeName[i])) {
                return SymbolSyntaxUtils.computeLineNumber(text, tree.nodeStart[i]);
            }
        }
        return 1;
    }

    private static int findMatchingBrace(String text, int openIndex) {
        return JsShapeScanner.findMatchingBrace(text, openIndex);
    }

    private static int findReturnedObjectBrace(String content, int start, int end) {
        return JsShapeScanner.findReturnedObjectBrace(content, start, end);
    }

    private static boolean isIgnoredProp(String name) {
        return JsShapeScanner.isIgnoredProp(name);
    }

    private static boolean isIdentPart(char ch) {
        return JsShapeScanner.isIdentPart(ch);
    }

    @NonNull
    public static List<SymbolEntry> extractSymbols(@Nullable TextSnapshot snapshot) {
        if (snapshot == null || snapshot.getText().isEmpty()) {
            return Collections.emptyList();
        }
        String text = snapshot.getText();
        JsSyntaxTree tree = null;
        if (com.cocode.vcode.ide.core.language.treesitter.TreeSitterNativePort.Global.get().isAvailable()
                && !snapshot.getUri().isEmpty()) {
            try (CstLease lease = com.cocode.vcode.ide.core.service.LanguageServiceFacade.getInstance()
                    .acquireCstLease(snapshot.getUri(), snapshot, null)) {
                tree = JsCstSupport.tree(lease);
            } catch (Throwable ignored) {
            }
        }
        if (tree == null) {
            TokenStream stream = JsLexer.tokenize(text);
            tree = JsParser.parseTopLevel(text, stream);
        }
        return extractJsSymbolsFromTree(snapshot.getUri(), text, tree);
    }

    @NonNull
    @Override
    public List<File> extractReferencedImports(@NonNull File file,
                                               @NonNull String content,
                                               @Nullable File projectRoot,
                                               @Nullable Predicate<File> openDocChecker) {
        return openDocChecker != null
                ? extractJsImports(content, file, projectRoot, openDocChecker)
                : extractJsImports(content, file, projectRoot, f -> false);
    }
}
