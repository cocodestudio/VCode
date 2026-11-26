package com.cocode.vcode.ide.core.lsp;

import com.cocode.vcode.ide.core.diagnostic.util.TokenStream;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.language.css.CssLexer;
import com.cocode.vcode.ide.core.language.css.CssParser;
import com.cocode.vcode.ide.core.language.css.CssSyntaxTree;
import com.cocode.vcode.ide.core.language.css.CssTokenStream;
import com.cocode.vcode.ide.core.language.html.HtmlLexer;
import com.cocode.vcode.ide.core.language.html.HtmlParser;
import com.cocode.vcode.ide.core.language.html.HtmlSyntaxTree;
import com.cocode.vcode.ide.core.language.html.HtmlTokenStream;
import com.cocode.vcode.ide.core.language.js.DocCommentParser;
import com.cocode.vcode.ide.core.language.js.JsExportTable;
import com.cocode.vcode.ide.core.language.js.JsLexer;
import com.cocode.vcode.ide.core.language.js.JsParser;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.ParseResult;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.language.treesitter.NativeTreeSitterBridge;
import com.cocode.vcode.ide.core.lsp.index.IndexSymbolEntry;
import com.cocode.vcode.ide.core.lsp.index.SymbolKey;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * AST-driven, language-aware symbol extractor.
 * <p>
 * Parses a {@link com.cocode.vcode.ide.core.service.TextSnapshot} and returns a list of {@link SymbolEntry} objects
 * representing the declarations found in the file using AST engines.
 */
public final class SymbolExtractor {

    private SymbolExtractor() {
    }

    /**
     * Extracts the word at the given offset.
     */
    public static String extractWord(String text, int offset) {
        if (text == null || offset < 0 || offset > text.length()) return "";
        int start = offset;
        while (start > 0 && (Character.isLetterOrDigit(text.charAt(start - 1)) || text.charAt(start - 1) == '_' || text.charAt(start - 1) == '$')) {
            start--;
        }
        int end = offset;
        while (end < text.length() && (Character.isLetterOrDigit(text.charAt(end)) || text.charAt(end) == '_' || text.charAt(end) == '$')) {
            end++;
        }
        return text.substring(start, end);
    }

    /**
     * Extracts symbols from the given document snapshot via {@link LanguageHub}.
     *
     * @param snapshot the document snapshot to analyse
     * @return list of extracted symbols, never null
     */
    public static List<SymbolEntry> extractSymbols(TextSnapshot snapshot) {
        if (snapshot == null || snapshot.getText().isEmpty()) {
            return new ArrayList<>();
        }
        return LanguageHub.getInstance().extractSymbols(snapshot);
    }

    // -------------------------------------------------------------------------
    // JS / TS
    // -------------------------------------------------------------------------

    public static List<SymbolEntry> extractJsSymbols(TextSnapshot snapshot) {
        String text = snapshot.getText();
        JsSyntaxTree tree = null;
        if (NativeTreeSitterBridge.isAvailable() && !snapshot.getUri().isEmpty()) {
            try (CstLease lease = LanguageServiceFacade.getInstance()
                    .acquireCstLease(snapshot.getUri(), snapshot, null)) {
                if (lease != null && !lease.isClosed()) {
                    tree = lease.getJsSyntaxTree();
                }
            } catch (Throwable ignored) {
            }
        }
        if (tree == null) {
            TokenStream stream = JsLexer.tokenize(text);
            tree = JsParser.parseTopLevel(text, stream);
        }
        return extractJsSymbolsFromTree(snapshot.getUri(), text, tree);
    }

    /**
     * Extracts JS/TS symbols directly from a pre-parsed syntax tree without re-lexing or re-parsing.
     */
    public static List<SymbolEntry> extractJsSymbolsFromTree(String uri, String text, JsSyntaxTree tree) {
        List<SymbolEntry> results = new ArrayList<>();
        if (tree == null || text == null) return results;

        for (int i = 1; i < tree.nodeCount; i++) {
            int type = tree.nodeType[i];
            String name = tree.nodeName[i];
            if (name == null || name.isEmpty() || "{destructure}".equals(name)) continue;
            if (!com.cocode.vcode.ide.core.autocomplete.ProjectSymbolIndex.isValidJsIdentifier(name)
                    && !"constructor".equals(name)) continue;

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
                        (tree.nodeTypeAnn[i].startsWith("@IMPORT:") || tree.nodeTypeAnn[i].startsWith("@REQUIRE:") || tree.nodeTypeAnn[i].startsWith("@REQUIRE_PROP:"))) {
                    continue;
                }
                // Promote variables with arrow functions or function expressions to KIND_FUNCTION
                int start = tree.nodeStart[i];
                int end = Math.min(tree.nodeEnd[i], text.length());
                if (start >= 0 && start < end) {
                    String stmt = text.substring(start, end);
                    if (stmt.contains("=>") || stmt.contains("function")) {
                        kind = SymbolEntry.KIND_FUNCTION;
                    } else {
                        kind = SymbolEntry.KIND_VARIABLE;
                    }
                } else {
                    kind = SymbolEntry.KIND_VARIABLE;
                }
            }

            if (kind != -1) {
                // Find exact offset of the identifier
                int nameStart = tree.nodeStart[i];
                int nameIndex = text.indexOf(name, nameStart);
                if (nameIndex != -1 && nameIndex < tree.nodeEnd[i]) {
                    nameStart = nameIndex;
                }

                String detail = extractParametersDetail(tree, i);

                LspPosition pos = offsetToPosition(text, nameStart);
                LspRange range = new LspRange(pos, new LspPosition(pos.line, pos.character + name.length()));
                results.add(new SymbolEntry(name, uri, range, kind, detail));
            }
        }

        return results;
    }

    private static String extractParametersDetail(JsSyntaxTree tree, int node) {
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
            // Check superclass in the same file if subclass has no explicit constructor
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

    // -------------------------------------------------------------------------
    // CSS / SCSS
    // -------------------------------------------------------------------------

    public static List<SymbolEntry> extractCssSymbols(TextSnapshot snapshot) {
        List<SymbolEntry> results = new ArrayList<>();
        String text = snapshot.getText();
        String uri = snapshot.getUri();

        CssTokenStream stream = CssLexer.tokenize(text);
        CssSyntaxTree tree = CssParser.parse(stream, text);

        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == CssSyntaxTree.N_SELECTOR) {
                int parent = tree.nodeParent[i];
                if (parent > 0 && tree.nodeType[parent] == CssSyntaxTree.N_AT_RULE) {
                    continue; // Skip at-rules (@media, @keyframes, etc.)
                }
                String sel = tree.nodeName[i];
                int selStart = tree.nodeStart[i];
                if (sel == null || sel.isEmpty() || sel.trim().startsWith("@")) continue;
                int len = sel.length();
                int j = 0;
                int bracketDepth = 0;
                while (j < len) {
                    char c = sel.charAt(j);

                    // Skip string literals (e.g. [data-attr="foo.bar#baz"])
                    if (c == '"' || c == '\'') {
                        char quote = c;
                        j++;
                        while (j < len && sel.charAt(j) != quote) {
                            if (sel.charAt(j) == '\\') j++;
                            j++;
                        }
                        if (j < len) j++;
                        continue;
                    }

                    // Skip attribute selectors [ ... ]
                    if (c == '[') {
                        bracketDepth++;
                        j++;
                        continue;
                    } else if (c == ']') {
                        if (bracketDepth > 0) bracketDepth--;
                        j++;
                        continue;
                    }

                    if (bracketDepth > 0) {
                        j++;
                        continue;
                    }

                    if (c == '.' || c == '#') {
                        boolean isClass = (c == '.');
                        int symStartInSel = j;
                        j++;
                        int nameStartInSel = j;
                        while (j < len) {
                            char ch = sel.charAt(j);
                            if (ch == '_' || ch == '-' || Character.isLetterOrDigit(ch) || ch >= 128) {
                                j++;
                            } else {
                                break;
                            }
                        }
                        if (j > nameStartInSel) {
                            String nameWithoutPrefix = sel.substring(nameStartInSel, j);
                            if (j < len && sel.charAt(j) == '[' && nameWithoutPrefix.endsWith("-")) {
                                nameWithoutPrefix = nameWithoutPrefix.substring(0, nameWithoutPrefix.length() - 1);
                            }
                            boolean valid = isClass
                                    ? com.cocode.vcode.ide.core.autocomplete.ProjectSymbolIndex.isValidCssClassName(nameWithoutPrefix)
                                    : com.cocode.vcode.ide.core.autocomplete.ProjectSymbolIndex.isValidCssId(nameWithoutPrefix);
                            if (valid) {
                                String name = sel.substring(symStartInSel, symStartInSel + 1 + nameWithoutPrefix.length());
                                int absStart = selStart + symStartInSel;
                                LspPosition pos = offsetToPosition(text, absStart);
                                LspRange range = new LspRange(pos, new LspPosition(pos.line, pos.character + name.length()));
                                results.add(new SymbolEntry(name, uri, range, isClass ? SymbolEntry.KIND_CSS_CLASS : SymbolEntry.KIND_CSS_ID));
                            }
                        }
                    } else {
                        j++;
                    }
                }
            } else if (tree.nodeType[i] == CssSyntaxTree.N_PROPERTY) {
                String propName = tree.nodeName[i];
                if (propName != null && propName.startsWith("--")) {
                    int propStart = tree.nodeStart[i];
                    LspPosition pos = offsetToPosition(text, propStart);
                    LspRange range = new LspRange(pos, new LspPosition(pos.line, pos.character + propName.length()));

                    String valText = null;
                    int sib = tree.nodeSibling[i];
                    if (sib > 0 && sib < tree.nodeCount && tree.nodeType[sib] == CssSyntaxTree.N_VALUE) {
                        valText = tree.nodeValue[sib];
                    }
                    results.add(new SymbolEntry(propName, uri, range, SymbolEntry.KIND_CSS_VARIABLE, valText));
                }
            }
        }

        return results;
    }

    // -------------------------------------------------------------------------
    // HTML
    // -------------------------------------------------------------------------

    public static List<SymbolEntry> extractHtmlSymbols(TextSnapshot snapshot) {
        List<SymbolEntry> results = new ArrayList<>();
        String text = snapshot.getText();
        String uri = snapshot.getUri();

        HtmlTokenStream stream = HtmlLexer.tokenize(text);
        ParseResult result = HtmlParser.parse(text, stream);
        HtmlSyntaxTree tree = result != null ? result.htmlTree : null;
        if (tree == null) return results;

        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == HtmlSyntaxTree.N_ATTRIBUTE) {
                String attrName = tree.nodeName[i];
                String rawVal = tree.nodeValue[i];
                if (attrName == null || rawVal == null) continue;

                int attrStart = tree.nodeStart[i];
                int attrEnd = tree.nodeEnd[i];
                int equalsIdx = text.indexOf('=', attrStart);
                if (equalsIdx == -1 || equalsIdx >= attrEnd) continue;

                if ("id".equalsIgnoreCase(attrName)) {
                    String id = stripQuotes(rawVal).trim();
                    if (id.startsWith("#")) {
                        id = id.substring(1).trim();
                    }
                    if (!id.isEmpty() && com.cocode.vcode.ide.core.autocomplete.ProjectSymbolIndex.isValidHtmlId(id)) {
                        int valOffset = text.indexOf(id, equalsIdx);
                        if (valOffset != -1 && valOffset < attrEnd) {
                            LspPosition pos = offsetToPosition(text, valOffset);
                            LspRange range = new LspRange(pos, new LspPosition(pos.line, pos.character + id.length()));
                            results.add(new SymbolEntry(id, uri, range, SymbolEntry.KIND_HTML_ID));
                        }
                    }
                } else if ("class".equalsIgnoreCase(attrName)) {
                    String unquoted = stripQuotes(rawVal);
                    int quoteOffset = text.indexOf(unquoted, equalsIdx);
                    if (quoteOffset == -1) quoteOffset = equalsIdx + 1;

                    int vLen = unquoted.length();
                    int start = 0;
                    for (int j = 0; j <= vLen; j++) {
                        if (j == vLen || Character.isWhitespace(unquoted.charAt(j))) {
                            if (j > start) {
                                String cls = unquoted.substring(start, j).trim();
                                if (!cls.isEmpty() && com.cocode.vcode.ide.core.autocomplete.ProjectSymbolIndex.isValidCssClassName(cls)) {
                                    int clsOffset = quoteOffset + start;
                                    LspPosition pos = offsetToPosition(text, clsOffset);
                                    LspRange range = new LspRange(pos, new LspPosition(pos.line, pos.character + cls.length()));
                                    results.add(new SymbolEntry(cls, uri, range, SymbolEntry.KIND_CSS_CLASS));
                                }
                            }
                            start = j + 1;
                        }
                    }
                }
            }
        }

        // Extract symbols from inline <script> blocks in HTML
        boolean extractedEmbeddedScript = false;
        if (result.embeddedResults != null) {
            for (ParseResult.EmbeddedResult emb : result.embeddedResults) {
                if (emb != null && emb.result != null && emb.result.tree != null) {
                    int baseLine = offsetToPosition(text, Math.max(0, emb.startOffset)).line;
                    String scriptSnippet = (emb.startOffset >= 0 && emb.endOffset <= text.length() && emb.endOffset > emb.startOffset)
                            ? text.substring(emb.startOffset, emb.endOffset)
                            : text;
                    List<SymbolEntry> scriptSyms = extractJsSymbolsFromTree(uri, scriptSnippet, emb.result.tree);
                    for (SymbolEntry s : scriptSyms) {
                        LspPosition start = new LspPosition(s.range.start.line + baseLine, s.range.start.character);
                        LspPosition end = new LspPosition(s.range.end.line + baseLine, s.range.end.character);
                        results.add(new SymbolEntry(s.name, s.uri, new LspRange(start, end), s.kind, s.detail));
                    }
                    extractedEmbeddedScript = true;
                }
            }
        }
        if (!extractedEmbeddedScript && text.contains("<script")) {
            for (ScriptBlock block : extractInlineScriptBlocks(text)) {
                TokenStream jsStream = JsLexer.tokenize(block.content);
                JsSyntaxTree jsTree = JsParser.parseTopLevel(block.content, jsStream);
                if (jsTree != null) {
                    List<SymbolEntry> scriptSyms = extractJsSymbolsFromTree(uri, block.content, jsTree);
                    for (SymbolEntry s : scriptSyms) {
                        LspPosition start = new LspPosition(s.range.start.line + block.startLine, s.range.start.character);
                        LspPosition end = new LspPosition(s.range.end.line + block.startLine, s.range.end.character);
                        results.add(new SymbolEntry(s.name, s.uri, new LspRange(start, end), s.kind, s.detail));
                    }
                }
            }
        }

        return results;
    }

    // -------------------------------------------------------------------------
    // Segmented Index Entry Extraction (js:export:, js:sym:, html:id:, css:class:)
    // -------------------------------------------------------------------------

    /**
     * Extracts structured {@link IndexSymbolEntry} records from a document snapshot for the
     * segmented symbol store.
     */
    public static List<IndexSymbolEntry> extractIndexEntries(TextSnapshot snapshot, String relativePath, int fileId) {
        if (snapshot == null || snapshot.getText().isEmpty()) {
            return Collections.emptyList();
        }
        String text = snapshot.getText();
        String rel = relativePath != null ? relativePath.replace('\\', '/') : "";
        String langId = snapshot.getLanguageId();
        switch (langId) {
            case "javascript":
            case "typescript": {
                JsSyntaxTree existingTree = null;
                if (NativeTreeSitterBridge.isAvailable() && !snapshot.getUri().isEmpty()) {
                    try (CstLease lease = LanguageServiceFacade.getInstance()
                            .acquireCstLease(snapshot.getUri(), snapshot, null)) {
                        if (lease != null && !lease.isClosed()) {
                            existingTree = lease.getJsSyntaxTree();
                        }
                    } catch (Throwable ignored) {
                    }
                }
                return extractJsIndexEntries(text, rel, fileId, 0, existingTree);
            }
            case "html":
                return extractHtmlIndexEntries(text, rel, fileId);
            case "css":
            case "scss":
                return extractCssIndexEntries(text, rel, fileId);
            default:
                return extractIndexEntries(snapshot.getUri(), text, rel, fileId);
        }
    }

    /**
     * Extracts structured {@link IndexSymbolEntry} records from raw file text using its filename/path.
     */
    public static List<IndexSymbolEntry> extractIndexEntries(String fileNameOrPath, String text, String relativePath, int fileId) {
        if (text == null || text.isEmpty()) {
            return Collections.emptyList();
        }
        String rel = relativePath != null ? relativePath.replace('\\', '/') : "";
        String langId = fileNameOrPath != null ? FileType.fromFileName(fileNameOrPath).getLspLanguageId() : "plaintext";
        if ("javascript".equals(langId) || "typescript".equals(langId)) {
            return extractJsIndexEntries(text, rel, fileId, 0);
        } else if ("html".equals(langId)) {
            return extractHtmlIndexEntries(text, rel, fileId);
        } else if ("css".equals(langId) || "scss".equals(langId)) {
            return extractCssIndexEntries(text, rel, fileId);
        }
        return Collections.emptyList();
    }

    /**
     * Extracts exported symbols ({@code js:export:<lowerName>#<relPath>}) and top-level root-scope
     * declarations ({@code js:sym:<lowerName>#<relPath>}) from JS/TS source text.
     */
    public static List<IndexSymbolEntry> extractJsIndexEntries(String text, String relativePath, int fileId, int lineOffset) {
        return extractJsIndexEntries(text, relativePath, fileId, lineOffset, null);
    }

    public static List<IndexSymbolEntry> extractJsIndexEntries(String text, String relativePath, int fileId, int lineOffset,
                                                               @Nullable JsSyntaxTree existingTree) {
        List<IndexSymbolEntry> entries = new ArrayList<>();
        if (text == null || text.isEmpty()) return entries;
        String rel = relativePath != null ? relativePath.replace('\\', '/') : "";

        JsSyntaxTree tree = existingTree;
        if (tree == null) {
            TokenStream stream = JsLexer.tokenize(text);
            tree = JsParser.parseTopLevel(text, stream);
        }
        if (tree == null) return entries;

        Map<String, String> signatures = new HashMap<>();
        Map<String, String> docSummaries = new HashMap<>();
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
                if (name != null && !name.isEmpty() && WorkspaceIndexService.isValidJsIdentifier(name)) {
                    String detail = extractParametersDetail(tree, i);
                    signatures.put(name, detail != null ? "(" + detail + ")" : "()");
                    int docOffset = (tree.nodeParent[ownerNode] > 0 && tree.nodeType[tree.nodeParent[ownerNode]] == JsSyntaxTree.N_EXPORT)
                            ? tree.nodeStart[tree.nodeParent[ownerNode]]
                            : tree.nodeStart[ownerNode];
                    DocCommentParser.DocCommentInfo docInfo = DocCommentParser.extractDoc(text, docOffset);
                    if (docInfo != null && !docInfo.isEmpty()) {
                        String docMd = docInfo.toMarkdown("function " + name + signatures.get(name), "javascript");
                        if (!docMd.isEmpty()) {
                            docSummaries.put(name, docMd);
                        }
                    }
                }
            } else if (type == JsSyntaxTree.N_CLASS_DECL) {
                String name = tree.nodeName[i];
                if (name != null && !name.isEmpty() && WorkspaceIndexService.isValidJsIdentifier(name)) {
                    int docOffset = (tree.nodeParent[i] > 0 && tree.nodeType[tree.nodeParent[i]] == JsSyntaxTree.N_EXPORT)
                            ? tree.nodeStart[tree.nodeParent[i]]
                            : tree.nodeStart[i];
                    DocCommentParser.DocCommentInfo docInfo = DocCommentParser.extractDoc(text, docOffset);
                    if (docInfo != null && !docInfo.isEmpty()) {
                        String docMd = docInfo.toMarkdown("class " + name, "javascript");
                        if (!docMd.isEmpty()) {
                            docSummaries.put(name, docMd);
                        }
                    }
                }
            }
        }

        // 1. ES6 exports and CommonJS module.exports -> js:export:<lowerName>#<relPath>
        Set<String> exportedNames = new HashSet<>();
        JsExportTable exportTable = JsExportTable.build(tree, rel);
        for (int e = 0; e < exportTable.count; e++) {
            String name = exportTable.exportName[e];
            if (name != null && !name.isEmpty() && WorkspaceIndexService.isValidJsIdentifier(name) && exportedNames.add(name)) {
                int line = findDeclarationLine(text, tree, name) + lineOffset;
                String sig = signatures.getOrDefault(name, "Export");
                String docSummary = docSummaries.get(name);
                String packedDetail = (docSummary != null && !docSummary.isEmpty())
                        ? IndexSymbolEntry.formatDetail(sig, null, docSummary)
                        : sig;
                entries.add(new IndexSymbolEntry(
                        SymbolKey.jsExportScoped(name, rel),
                        name,
                        IndexSymbolEntry.KIND_JS_EXPORT,
                        IndexSymbolEntry.FLAG_EXPORTED,
                        fileId,
                        line,
                        packedDetail,
                        docSummary
                ));
            }
        }

        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == JsSyntaxTree.N_EXPORT && "default".equals(tree.nodeName[i])) {
                int child = tree.nodeChild[i];
                String defName = (child != 0) ? tree.nodeName[child] : null;
                if (defName != null && !defName.isEmpty() && !"default".equals(defName)
                        && WorkspaceIndexService.isValidJsIdentifier(defName) && exportedNames.add(defName)) {
                    int line = offsetToPosition(text, Math.max(0, tree.nodeStart[i])).line + 1 + lineOffset;
                    String sig = signatures.getOrDefault(defName, "Default Export");
                    String docSummary = docSummaries.get(defName);
                    String packedDetail = (docSummary != null && !docSummary.isEmpty())
                            ? IndexSymbolEntry.formatDetail(sig, null, docSummary)
                            : sig;
                    entries.add(new IndexSymbolEntry(
                            SymbolKey.jsExportScoped(defName, rel),
                            defName,
                            IndexSymbolEntry.KIND_JS_EXPORT,
                            IndexSymbolEntry.FLAG_EXPORTED,
                            fileId,
                            line,
                            packedDetail,
                            docSummary
                    ));
                }
            }
        }

        scanCommonJsExports(text, rel, fileId, lineOffset, signatures, docSummaries, exportedNames, entries);

        // 2. Top-level (root scope) function, class, const, let, var declarations -> js:sym:<lowerName>#<relPath>
        Set<String> seenGlobals = new HashSet<>();
        for (int i = 1; i < tree.nodeCount; i++) {
            int parent = tree.nodeParent[i];
            boolean isRootScope = (parent == 0);
            boolean isRootDestructuredVar = !isRootScope
                    && parent > 0
                    && parent < tree.nodeCount
                    && tree.nodeType[parent] == JsSyntaxTree.N_VAR_DECL
                    && "{destructure}".equals(tree.nodeName[parent])
                    && tree.nodeParent[parent] == 0;
            if (!isRootScope && !isRootDestructuredVar) continue;

            int type = tree.nodeType[i];
            if (type != JsSyntaxTree.N_FUNC_DECL && type != JsSyntaxTree.N_ARROW_FUNC
                    && type != JsSyntaxTree.N_CLASS_DECL && type != JsSyntaxTree.N_VAR_DECL) {
                continue;
            }
            if (tree.nodeTypeAnn != null && tree.nodeTypeAnn[i] != null &&
                    (tree.nodeTypeAnn[i].startsWith("@IMPORT:") || tree.nodeTypeAnn[i].startsWith("@REQUIRE:") || tree.nodeTypeAnn[i].startsWith("@REQUIRE_PROP:"))) {
                continue;
            }

            String name = tree.nodeName[i];
            if (name == null || name.isEmpty() || !WorkspaceIndexService.isValidJsIdentifier(name)) continue;
            if (exportedNames.contains(name) || !seenGlobals.add(name)) continue;

            int line = offsetToPosition(text, Math.max(0, tree.nodeStart[i])).line + 1 + lineOffset;
            String defaultDetail;
            if (type == JsSyntaxTree.N_CLASS_DECL) {
                defaultDetail = "class";
            } else if (type == JsSyntaxTree.N_VAR_DECL) {
                int kindFlag = tree.nodeExtra[i] & 0x3;
                if (kindFlag == JsSyntaxTree.FLAG_CONST) defaultDetail = "const";
                else if (kindFlag == JsSyntaxTree.FLAG_LET) defaultDetail = "let";
                else if (kindFlag == JsSyntaxTree.FLAG_VAR) defaultDetail = "var";
                else defaultDetail = "global";
            } else {
                defaultDetail = "global";
            }
            String detail = signatures.getOrDefault(name, defaultDetail);
            String docSummary = docSummaries.get(name);
            String packedDetail = (docSummary != null && !docSummary.isEmpty())
                    ? IndexSymbolEntry.formatDetail(detail, null, docSummary)
                    : detail;

            entries.add(new IndexSymbolEntry(
                    SymbolKey.jsGlobalSymbol(name, rel),
                    name,
                    IndexSymbolEntry.KIND_JS_GLOBAL,
                    IndexSymbolEntry.FLAG_NONE,
                    fileId,
                    line,
                    packedDetail,
                    docSummary
            ));
        }

        return entries;
    }

    private static List<IndexSymbolEntry> extractHtmlIndexEntries(String text, String relativePath, int fileId) {
        List<IndexSymbolEntry> entries = new ArrayList<>();
        if (text == null || text.isEmpty()) return entries;
        String rel = relativePath != null ? relativePath.replace('\\', '/') : "";

        HtmlTokenStream stream = HtmlLexer.tokenize(text);
        ParseResult result = HtmlParser.parse(text, stream);
        HtmlSyntaxTree tree = result != null ? result.htmlTree : null;
        Set<String> seenIds = new HashSet<>();
        Set<String> seenClasses = new HashSet<>();

        if (tree != null) {
            for (int i = 1; i < tree.nodeCount; i++) {
                if (tree.nodeType[i] == HtmlSyntaxTree.N_ATTRIBUTE) {
                    String attrName = tree.nodeName[i];
                    String rawVal = tree.nodeValue[i];
                    if (attrName == null || rawVal == null) continue;
                    int line = offsetToPosition(text, Math.max(0, tree.nodeStart[i])).line + 1;

                    if ("id".equalsIgnoreCase(attrName)) {
                        String id = stripQuotes(rawVal).trim();
                        if (id.startsWith("#")) id = id.substring(1).trim();
                        if (!id.isEmpty() && WorkspaceIndexService.isValidHtmlId(id) && seenIds.add(id.toLowerCase(Locale.ROOT))) {
                            entries.add(new IndexSymbolEntry(
                                    SymbolKey.htmlIdScoped(id, rel),
                                    id,
                                    IndexSymbolEntry.KIND_HTML_ID,
                                    IndexSymbolEntry.FLAG_NONE,
                                    fileId,
                                    line,
                                    "HTML ID"
                            ));
                        }
                    } else if ("class".equalsIgnoreCase(attrName)) {
                        String unquoted = stripQuotes(rawVal);
                        int vLen = unquoted.length();
                        int start = 0;
                        for (int j = 0; j <= vLen; j++) {
                            if (j == vLen || Character.isWhitespace(unquoted.charAt(j))) {
                                if (j > start) {
                                    String cls = unquoted.substring(start, j).trim();
                                    if (!cls.isEmpty() && WorkspaceIndexService.isValidCssClassName(cls)
                                            && seenClasses.add(cls.toLowerCase(Locale.ROOT))) {
                                        entries.add(new IndexSymbolEntry(
                                                SymbolKey.cssClassScoped(cls, rel),
                                                cls,
                                                IndexSymbolEntry.KIND_CSS_CLASS,
                                                IndexSymbolEntry.FLAG_NONE,
                                                fileId,
                                                line,
                                                "CSS Class"
                                        ));
                                    }
                                }
                                start = j + 1;
                            }
                        }
                    }
                }
            }
        }

        // Embedded <style> classes
        if (text.contains("<style")) {
            Set<String> styleClasses = new HashSet<>();
            Set<String> styleIds = new HashSet<>();
            WorkspaceIndexService.extractEmbeddedStyleSymbolsFromText(text, styleClasses, styleIds, null);
            for (String cls : styleClasses) {
                if (seenClasses.add(cls.toLowerCase(Locale.ROOT))) {
                    entries.add(new IndexSymbolEntry(
                            SymbolKey.cssClassScoped(cls, rel),
                            cls,
                            IndexSymbolEntry.KIND_CSS_CLASS,
                            IndexSymbolEntry.FLAG_NONE,
                            fileId,
                            1,
                            "CSS Class"
                    ));
                }
            }
        }

        // Inline <script> blocks -> top-level & exported JS symbols
        if (text.contains("<script")) {
            for (ScriptBlock block : extractInlineScriptBlocks(text)) {
                entries.addAll(extractJsIndexEntries(block.content, rel, fileId, block.startLine));
            }
        }

        return entries;
    }

    private static List<IndexSymbolEntry> extractCssIndexEntries(String text, String relativePath, int fileId) {
        List<IndexSymbolEntry> entries = new ArrayList<>();
        if (text == null || text.isEmpty()) return entries;
        String rel = relativePath != null ? relativePath.replace('\\', '/') : "";

        Set<String> classes = new HashSet<>();
        Set<String> ids = new HashSet<>();
        Map<String, String> vars = new HashMap<>();
        WorkspaceIndexService.extractSelectorsFromCssText(text, classes, ids, vars);

        for (String cls : classes) {
            entries.add(new IndexSymbolEntry(
                    SymbolKey.cssClassScoped(cls, rel),
                    cls,
                    IndexSymbolEntry.KIND_CSS_CLASS,
                    IndexSymbolEntry.FLAG_NONE,
                    fileId,
                    1,
                    "CSS Class"
            ));
        }
        for (String id : ids) {
            entries.add(new IndexSymbolEntry(
                    SymbolKey.cssId(id),
                    id,
                    IndexSymbolEntry.KIND_CSS_ID,
                    IndexSymbolEntry.FLAG_NONE,
                    fileId,
                    1,
                    "CSS ID"
            ));
        }
        for (Map.Entry<String, String> v : vars.entrySet()) {
            entries.add(new IndexSymbolEntry(
                    SymbolKey.cssVar(v.getKey()),
                    v.getKey(),
                    IndexSymbolEntry.KIND_CSS_VARIABLE,
                    IndexSymbolEntry.FLAG_NONE,
                    fileId,
                    1,
                    v.getValue() != null && !v.getValue().isEmpty() ? v.getValue() : "CSS Variable"
            ));
        }
        return entries;
    }

    private static void scanCommonJsExports(String text, String relPath, int fileId, int lineOffset,
                                            Map<String, String> signatures, Map<String, String> docSummaries,
                                            Set<String> exportedNames, List<IndexSymbolEntry> out) {
        int searchFrom = 0;
        while (searchFrom < text.length()) {
            int idx = text.indexOf("module.exports", searchFrom);
            if (idx < 0) break;
            int after = idx + 14;
            int line = offsetToPosition(text, idx).line + 1 + lineOffset;
            if (after < text.length() && text.charAt(after) == '.') {
                // module.exports.foo = ...
                int propStart = after + 1;
                int p = propStart;
                while (p < text.length() && (Character.isLetterOrDigit(text.charAt(p)) || text.charAt(p) == '_' || text.charAt(p) == '$')) {
                    p++;
                }
                String propName = (p > propStart) ? text.substring(propStart, p) : "";
                if (WorkspaceIndexService.isValidJsIdentifier(propName) && exportedNames.add(propName)) {
                    String sig = signatures.getOrDefault(propName, "module.exports");
                    String doc = docSummaries.get(propName);
                    out.add(new IndexSymbolEntry(SymbolKey.jsExportScoped(propName, relPath), propName,
                            IndexSymbolEntry.KIND_JS_EXPORT, IndexSymbolEntry.FLAG_EXPORTED, fileId, line, sig, doc));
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
                        String name = part.trim();
                        int commentIdx = name.indexOf("//");
                        if (commentIdx >= 0) name = name.substring(0, commentIdx).trim();
                        if (name.isEmpty()) continue;
                        int colon = name.indexOf(':');
                        int paren = name.indexOf('(');
                        if (colon > 0 && (paren < 0 || colon < paren)) {
                            name = name.substring(0, colon).trim();
                        } else if (paren > 0) {
                            name = name.substring(0, paren).trim();
                        }
                        name = stripQuotes(name).trim();
                        if (WorkspaceIndexService.isValidJsIdentifier(name) && exportedNames.add(name)) {
                            String sig = signatures.getOrDefault(name, "module.exports");
                            String doc = docSummaries.get(name);
                            out.add(new IndexSymbolEntry(SymbolKey.jsExportScoped(name, relPath), name,
                                    IndexSymbolEntry.KIND_JS_EXPORT, IndexSymbolEntry.FLAG_EXPORTED, fileId, line, sig, doc));
                        }
                    }
                    searchFrom = close + 1;
                    continue;
                }
            } else {
                int start = p;
                while (p < text.length() && (Character.isLetterOrDigit(text.charAt(p)) || text.charAt(p) == '_' || text.charAt(p) == '$')) {
                    p++;
                }
                String name = (p > start) ? text.substring(start, p) : "";
                if (WorkspaceIndexService.isValidJsIdentifier(name) && exportedNames.add(name)) {
                    String sig = signatures.getOrDefault(name, "module.exports");
                    String doc = docSummaries.get(name);
                    out.add(new IndexSymbolEntry(SymbolKey.jsExportScoped(name, relPath), name,
                            IndexSymbolEntry.KIND_JS_EXPORT, IndexSymbolEntry.FLAG_EXPORTED, fileId, line, sig, doc));
                }
            }
            searchFrom = Math.max(after, p);
        }
    }

    private static int findDeclarationLine(String text, JsSyntaxTree tree, String name) {
        for (int i = 1; i < tree.nodeCount; i++) {
            if (name.equals(tree.nodeName[i])) {
                return offsetToPosition(text, Math.max(0, tree.nodeStart[i])).line + 1;
            }
        }
        return 1;
    }

    private static final class ScriptBlock {
        final String content;
        final int startLine;

        ScriptBlock(String content, int startLine) {
            this.content = content;
            this.startLine = startLine;
        }
    }

    private static List<ScriptBlock> extractInlineScriptBlocks(String html) {
        List<ScriptBlock> blocks = new ArrayList<>();
        if (html == null || !html.contains("<script")) return blocks;
        int len = html.length();
        int p = 0;
        while (p < len) {
            if (html.startsWith("<!--", p)) {
                int end = html.indexOf("-->", p + 4);
                p = (end == -1) ? len : end + 3;
                continue;
            }
            if (p + 7 < len && html.charAt(p) == '<'
                    && (html.charAt(p + 1) == 's' || html.charAt(p + 1) == 'S')
                    && (html.charAt(p + 2) == 'c' || html.charAt(p + 2) == 'C')
                    && (html.charAt(p + 3) == 'r' || html.charAt(p + 3) == 'R')
                    && (html.charAt(p + 4) == 'i' || html.charAt(p + 4) == 'I')
                    && (html.charAt(p + 5) == 'p' || html.charAt(p + 5) == 'P')
                    && (html.charAt(p + 6) == 't' || html.charAt(p + 6) == 'T')
                    && (Character.isWhitespace(html.charAt(p + 7)) || html.charAt(p + 7) == '/' || html.charAt(p + 7) == '>')) {
                int tagEnd = html.indexOf('>', p + 7);
                if (tagEnd == -1) break;
                String tag = html.substring(p, tagEnd);
                if (!tag.toLowerCase(Locale.US).contains("src=")) {
                    int contentStart = tagEnd + 1;
                    int closeIdx = WorkspaceIndexService.indexOfIgnoreCaseStatic(html, "</script", contentStart);
                    if (closeIdx > contentStart) {
                        String js = html.substring(contentStart, closeIdx);
                        int startLine = offsetToPosition(html, contentStart).line;
                        blocks.add(new ScriptBlock(js, startLine));
                    }
                }
                p = tagEnd + 1;
                continue;
            }
            p++;
        }
        return blocks;
    }

    private static String stripQuotes(String str) {
        if (str == null || str.length() < 2) return str != null ? str : "";
        char first = str.charAt(0);
        char last = str.charAt(str.length() - 1);
        if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
            return str.substring(1, str.length() - 1);
        }
        return str;
    }

    /**
     * Converts a flat character offset to a zero-based (line, character) position.
     */
    public static LspPosition offsetToPosition(String text, int offset) {
        int line = 0;
        int lastNewline = -1;
        for (int i = 0; i < offset && i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                line++;
                lastNewline = i;
            }
        }
        int character = offset - lastNewline - 1;
        return new LspPosition(line, Math.max(0, character));
    }
}
