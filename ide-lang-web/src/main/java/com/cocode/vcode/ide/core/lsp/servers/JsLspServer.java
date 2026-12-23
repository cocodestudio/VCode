package com.cocode.vcode.ide.core.lsp.servers;

import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionItem;
import com.cocode.vcode.ide.core.language.js.JsCstSupport;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterNativePort;
import com.cocode.vcode.ide.core.platform.PlatformFileOps;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.diagnostic.DiagnosticCollector;
import com.cocode.vcode.ide.core.diagnostic.DiagnosticEngine;
import com.cocode.vcode.ide.core.diagnostic.analyzers.JsTsDiagnosticAnalyzer;
import com.cocode.vcode.ide.core.diagnostic.util.TokenStream;
import com.cocode.vcode.ide.core.editor.indent.BracketMatcher;
import com.cocode.vcode.ide.core.language.js.CompletionRequestContext;
import com.cocode.vcode.ide.core.language.js.DocCommentParser;
import com.cocode.vcode.ide.core.language.js.JsAutoCompleteEngine;
import com.cocode.vcode.ide.core.language.js.JsDocumentationProvider;
import com.cocode.vcode.ide.core.language.js.JsSemanticLinter;
import com.cocode.vcode.ide.core.language.js.JsExportTable;
import com.cocode.vcode.ide.core.language.js.OverloadResolver;
import com.cocode.vcode.ide.core.language.js.JsFormatter;
import com.cocode.vcode.ide.core.language.js.JsLexer;
import com.cocode.vcode.ide.core.language.js.JsLinter;
import com.cocode.vcode.ide.core.language.js.JsParser;
import com.cocode.vcode.ide.core.language.js.JsStandardLibrary;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.JsTypeInference;
import com.cocode.vcode.ide.core.language.js.ParseResult;
import com.cocode.vcode.ide.core.language.js.ScopeTree;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterCursor;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterDiagnosticProvider;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.platform.IdeStringProvider;
import com.cocode.vcode.ide.core.quickfix.QuickFixEngine;
import com.cocode.vcode.ide.core.lsp.LspServer;
import com.cocode.vcode.ide.core.lsp.ModuleResolver;
import com.cocode.vcode.ide.core.lsp.ServerCapabilities;
import com.cocode.vcode.ide.core.lsp.SymbolExtractor;
import com.cocode.vcode.ide.core.lsp.index.IndexSymbolEntry;
import com.cocode.vcode.ide.core.lsp.index.SymbolKey;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.lsp.model.CodeAction;
import com.cocode.vcode.ide.core.lsp.model.CodeActionKind;
import com.cocode.vcode.ide.core.lsp.model.CodeActionParams;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.CompletionParams;
import com.cocode.vcode.ide.core.lsp.model.DefinitionParams;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity;
import com.cocode.vcode.ide.core.lsp.model.DocumentDiagnosticParams;
import com.cocode.vcode.ide.core.lsp.model.DocumentFormattingParams;
import com.cocode.vcode.ide.core.lsp.model.DocumentRangeFormattingParams;
import com.cocode.vcode.ide.core.lsp.model.DocumentSymbol;
import com.cocode.vcode.ide.core.lsp.model.DocumentSymbolParams;
import com.cocode.vcode.ide.core.lsp.model.Hover;
import com.cocode.vcode.ide.core.lsp.model.HoverParams;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.model.MarkupContent;
import com.cocode.vcode.ide.core.lsp.model.PrepareRenameParams;
import com.cocode.vcode.ide.core.lsp.model.ReferenceParams;
import com.cocode.vcode.ide.core.lsp.model.RenameParams;
import com.cocode.vcode.ide.core.lsp.model.SemanticTokens;
import com.cocode.vcode.ide.core.lsp.model.SemanticTokensParams;
import com.cocode.vcode.ide.core.lsp.model.SignatureHelp;
import com.cocode.vcode.ide.core.lsp.model.SignatureHelpParams;
import com.cocode.vcode.ide.core.lsp.model.SymbolKind;
import com.cocode.vcode.ide.core.lsp.model.TextDocumentContentChangeEvent;
import com.cocode.vcode.ide.core.lsp.model.TextDocumentIdentifier;
import com.cocode.vcode.ide.core.lsp.model.TextDocumentItem;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;
import com.cocode.vcode.ide.core.lsp.model.VersionedTextDocumentIdentifier;
import com.cocode.vcode.ide.core.lsp.model.WorkspaceEdit;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * In-process Language Server for JavaScript files implementing LSP 3.17 capabilities.
 */
public final class JsLspServer implements LspServer {

    private static final ServerCapabilities CAPABILITIES = new ServerCapabilities.Builder()
            .setHoverProvider(true)
            .setCompletionProvider(true)
            .setDefinitionProvider(true)
            .setReferencesProvider(true)
            .setDocumentHighlightProvider(true)
            .setDocumentSymbolProvider(true)
            .setCodeActionProvider(true)
            .setFormattingProvider(true)
            .setRangeFormattingProvider(true)
            .setFoldingRangeProvider(true)
            .setSignatureHelpProvider(true)
            .setSemanticTokensProvider(true)
            .setRenameProvider(true)
            .build();

    private final JsAutoCompleteEngine autoCompleteEngine;
    private final ConcurrentHashMap<String, TextSnapshot> openDocs = new ConcurrentHashMap<>();
    private volatile boolean ready = false;
    private WorkspaceIndex projectIndex;

    public JsLspServer(Object ignoredContext) {
        this();
    }

    public JsLspServer() {
        this.autoCompleteEngine = new JsAutoCompleteEngine();
    }

    // -------------------------------------------------------------------------
    // Lifecycle & Capabilities
    // -------------------------------------------------------------------------

    @Override
    public void initialize(WorkspaceIndex index) {
        this.projectIndex = index;
        ready = true;
    }

    @Override
    public void shutdown() {
        openDocs.clear();
        ready = false;
    }

    @Override
    public boolean isReady() {
        return ready;
    }

    @Override
    public String getLanguageId() {
        return "javascript";
    }

    @Override
    public String getTriggerCharacters() {
        return ".'\"`/@({*:<$";
    }

    @Override
    public ServerCapabilities getCapabilities() {
        return CAPABILITIES;
    }

    // -------------------------------------------------------------------------
    // Document Synchronization
    // -------------------------------------------------------------------------

    @Override
    public void didOpen(TextDocumentItem document) {
        LspServerSupport.applyDidOpen(document, "javascript", openDocs);
    }

    @Override
    public void didChange(VersionedTextDocumentIdentifier document, List<TextDocumentContentChangeEvent> contentChanges) {
        LspServerSupport.applyDidChange(document, contentChanges, "javascript", openDocs, projectIndex, true);
    }

    @Override
    public void didSave(TextDocumentIdentifier document) {
        LspServerSupport.applyDidSave(document, "javascript", openDocs, projectIndex);
    }

    @Override
    public void didClose(TextDocumentIdentifier document) {
        if (document == null || document.uri == null) return;
        openDocs.remove(document.uri);
    }

    private TextSnapshot getDocument(String uri) {
        return LspServerSupport.resolveDocument(uri, "javascript", openDocs, projectIndex);
    }

    // -------------------------------------------------------------------------
    // Completions & Auto-Imports
    // -------------------------------------------------------------------------

    @Override
    public List<CompletionItem> completion(CompletionParams params, CancellationToken token) {
        if (params == null || params.textDocument == null) return Collections.emptyList();
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null) return Collections.emptyList();
        return completionInternal(doc, params.position, token, null);
    }

    @Override
    public List<CompletionItem> completion(TextSnapshot doc, LspPosition pos) {
        if (doc == null) return Collections.emptyList();
        return completionInternal(doc, pos, null, null);
    }

    public List<CompletionItem> completion(TextSnapshot doc,
                                           LspPosition pos,
                                           @Nullable CompletionRequestContext overrideCtx) {
        if (doc == null) return Collections.emptyList();
        return completionInternal(doc, pos, null, overrideCtx);
    }

    private List<CompletionItem> completionInternal(TextSnapshot doc,
                                                    LspPosition pos,
                                                    CancellationToken token,
                                                    @Nullable CompletionRequestContext overrideCtx) {
        String docText = doc.getText();
        if (token != null && token.isCancelled()) return Collections.emptyList();

        int offset = pos != null ? doc.toOffset(pos) : docText.length();
        if (offset < 0) offset = docText.length();

        String cleanPath = LspServerSupport.canonicalize(doc.getUri());
        File resolvedFile = (overrideCtx != null && overrideCtx.getCurrentFile() != null)
                ? overrideCtx.getCurrentFile()
                : (cleanPath != null ? new File(cleanPath) : null);
        autoCompleteEngine.setCurrentFile(resolvedFile);
        CompletionRequestContext reqCtx = (overrideCtx != null)
                ? overrideCtx
                : new CompletionRequestContext.Builder()
                        .normalizedUri(doc.getUri())
                        .docVersion(doc.getVersion())
                        .currentFile(resolvedFile)
                        .build();
        List<CompletionItem> suggestions = autoCompleteEngine.getSuggestions(docText, offset, reqCtx);
        if (suggestions == null || suggestions.isEmpty()) return Collections.emptyList();

        List<CompletionItem> out = new ArrayList<>(suggestions.size());
        for (CompletionItem item : suggestions) {
            if (token != null && token.isCancelled()) break;
            if (item == null) continue;
            out.add(item.withResolvedTextEdit(doc, offset, LspServerSupport.mapCompletionKind(item.getType()), null, null));
        }
        return out;
    }

    // -------------------------------------------------------------------------
    // Diagnostics
    // -------------------------------------------------------------------------

    @Override
    public List<Diagnostic> diagnostics(DocumentDiagnosticParams params, CancellationToken token) {
        if (params == null || params.textDocument == null) return Collections.emptyList();
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null) return Collections.emptyList();
        if (token != null && token.isCancelled()) return Collections.emptyList();
        return diagnostics(doc);
    }

    @Override
    public List<Diagnostic> diagnostics(TextSnapshot doc) {
        if (doc == null) return Collections.emptyList();
        String text = doc.getText();
        if (text.trim().isEmpty()) {
            return Collections.emptyList();
        }
        try {
            File file = new File(doc.getHostUri());
            JsTsDiagnosticAnalyzer analyzer = new JsTsDiagnosticAnalyzer();
            List<Diagnostic> combined = new ArrayList<>();
            combined.addAll(analyzer.analyzeFast(doc, null));
            combined.addAll(analyzer.analyzeSlow(doc, null));
            List<Problem> deduped = DiagnosticEngine.deduplicateAndSort(
                    file, DiagnosticCollector.toProblems(combined, file));
            return DiagnosticCollector.toDiagnostics(deduped);
        } catch (Throwable t) {
            return Collections.emptyList();
        }
    }

    // -------------------------------------------------------------------------
    // Code Actions
    // -------------------------------------------------------------------------

    @Override
    public List<CodeAction> codeAction(CodeActionParams params, CancellationToken token) {
        if (params == null || params.textDocument == null) return Collections.emptyList();
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null) return Collections.emptyList();
        if (token != null && token.isCancelled()) return Collections.emptyList();
        List<Diagnostic> diags = (params.context != null && params.context.diagnostics != null)
                ? params.context.diagnostics : Collections.emptyList();
        return QuickFixEngine.provideQuickFixes(doc, params.range, diags, IdeStringProvider.fallback(), token);
    }

    private TextEdit computeUnusedVariableRemovalEdit(TextSnapshot doc, LspRange range) {
        if (doc == null || range == null || range.start == null) {
            return new TextEdit(range, "");
        }
        String text = doc.getText();
        int startOff = doc.toOffset(range.start);
        int endOff = doc.toOffset(range.end);
        if (startOff < 0 || endOff < startOff || startOff >= text.length()) {
            return new TextEdit(range, "");
        }

        int lineStart = startOff;
        while (lineStart > 0 && text.charAt(lineStart - 1) != '\n') {
            lineStart--;
        }
        int lineEnd = endOff;
        while (lineEnd < text.length() && text.charAt(lineEnd) != '\n') {
            lineEnd++;
        }
        int lineEndWithNewline = (lineEnd < text.length() && text.charAt(lineEnd) == '\n') ? lineEnd + 1 : lineEnd;

        String beforeOnLine = text.substring(lineStart, startOff);
        String trimmedBefore = beforeOnLine.trim();

        int initEnd = endOff;
        int p = endOff;
        while (p < lineEnd && Character.isWhitespace(text.charAt(p))) {
            p++;
        }
        if (p < lineEnd && text.charAt(p) == '=') {
            p++;
            int parenDepth = 0;
            int braceDepth = 0;
            int bracketDepth = 0;
            while (p < lineEnd) {
                char c = text.charAt(p);
                if (c == '(') parenDepth++;
                else if (c == ')' && parenDepth > 0) parenDepth--;
                else if (c == '{') braceDepth++;
                else if (c == '}' && braceDepth > 0) braceDepth--;
                else if (c == '[') bracketDepth++;
                else if (c == ']' && bracketDepth > 0) bracketDepth--;
                else if (parenDepth == 0 && braceDepth == 0 && bracketDepth == 0) {
                    if (c == ',' || c == ';') break;
                }
                p++;
            }
            initEnd = p;
        }

        int afterInit = initEnd;
        while (afterInit < lineEnd && Character.isWhitespace(text.charAt(afterInit))) {
            afterInit++;
        }
        boolean hasTrailingComma = (afterInit < lineEnd && text.charAt(afterInit) == ',');

        int commaBefore = -1;
        int b = startOff - 1;
        while (b >= lineStart) {
            char c = text.charAt(b);
            if (c == ',') {
                commaBefore = b;
                break;
            } else if (!Character.isWhitespace(c)) {
                break;
            }
            b--;
        }

        if (hasTrailingComma) {
            int removeEnd = afterInit + 1;
            while (removeEnd < lineEnd && Character.isWhitespace(text.charAt(removeEnd))) {
                removeEnd++;
            }
            return new TextEdit(doc.toRange(startOff, removeEnd), "");
        } else if (commaBefore >= 0) {
            return new TextEdit(doc.toRange(commaBefore, initEnd), "");
        }

        if (trimmedBefore.equals("const") || trimmedBefore.equals("let") || trimmedBefore.equals("var") || trimmedBefore.isEmpty()) {
            return new TextEdit(doc.toRange(lineStart, lineEndWithNewline), "");
        }

        return new TextEdit(doc.toRange(startOff, initEnd), "");
    }

    // -------------------------------------------------------------------------
    // Document Symbols
    // -------------------------------------------------------------------------

    @Override
    public List<DocumentSymbol> documentSymbol(DocumentSymbolParams params, CancellationToken token) {
        if (params == null || params.textDocument == null) return Collections.emptyList();
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null) return Collections.emptyList();
        if (token != null && token.isCancelled()) return Collections.emptyList();

        JsSyntaxTree tree = getOrComputeSyntaxTree(doc, token);
        if (tree == null || tree.nodeCount <= 1) return Collections.emptyList();

        List<DocumentSymbol> symbols = new ArrayList<>();
        for (int i = 1; i < tree.nodeCount; i++) {
            if (token != null && token.isCancelled()) break;
            if (tree.nodeParent[i] == 0) {
                DocumentSymbol sym = buildDocumentSymbol(tree, i, doc);
                if (sym != null) {
                    symbols.add(sym);
                }
            }
        }
        return symbols;
    }

    private DocumentSymbol buildDocumentSymbol(JsSyntaxTree tree, int node, TextSnapshot doc) {
        if (node <= 0 || node >= tree.nodeCount) return null;
        int type = tree.nodeType[node];
        String name = tree.nodeName[node];
        SymbolKind kind;
        String detail = null;

        switch (type) {
            case JsSyntaxTree.N_CLASS_DECL:
                kind = SymbolKind.CLASS;
                detail = tree.nodeTypeAnn != null ? tree.nodeTypeAnn[node] : null;
                break;
            case JsSyntaxTree.N_FUNC_DECL:
            case JsSyntaxTree.N_ARROW_FUNC:
                kind = SymbolKind.FUNCTION;
                detail = "()";
                break;
            case JsSyntaxTree.N_METHOD:
                kind = "constructor".equals(name) ? SymbolKind.CONSTRUCTOR : SymbolKind.METHOD;
                break;
            case JsSyntaxTree.N_PROPERTY:
                kind = SymbolKind.PROPERTY;
                break;
            case JsSyntaxTree.N_VAR_DECL:
                kind = SymbolKind.VARIABLE;
                break;
            case JsSyntaxTree.N_INTERFACE:
                kind = SymbolKind.INTERFACE;
                break;
            case JsSyntaxTree.N_ENUM:
                kind = SymbolKind.ENUM;
                break;
            case JsSyntaxTree.N_IMPORT:
                kind = SymbolKind.MODULE;
                break;
            case JsSyntaxTree.N_EXPORT:
                int child = tree.nodeChild[node];
                if (child > 0) return buildDocumentSymbol(tree, child, doc);
                return null;
            default:
                return null;
        }

        if (name == null || name.isEmpty()) {
            if (type == JsSyntaxTree.N_IMPORT) name = "import";
            else if (type == JsSyntaxTree.N_ARROW_FUNC) name = "anonymous";
            else return null;
        }

        String text = doc.getText();
        int start = Math.max(0, Math.min(tree.nodeStart[node], text.length()));
        int end = Math.max(start, Math.min(tree.nodeEnd[node], text.length()));
        LspRange range = doc.toRange(start, end);
        LspRange selRange = doc.toRange(start, Math.min(start + name.length(), end));

        List<DocumentSymbol> children = new ArrayList<>();
        int ch = tree.nodeChild[node];
        while (ch > 0 && ch < tree.nodeCount) {
            DocumentSymbol childSym = buildDocumentSymbol(tree, ch, doc);
            if (childSym != null) {
                children.add(childSym);
            }
            ch = tree.nodeSibling[ch];
        }

        return new DocumentSymbol(name, detail, kind, null, range, selRange, children);
    }

    // -------------------------------------------------------------------------
    // Semantic Tokens
    // -------------------------------------------------------------------------

    private static final class RawToken implements Comparable<RawToken> {
        final int line;
        final int character;
        final int length;
        final int typeIndex;
        final int modifierMask;

        RawToken(int line, int character, int length, int typeIndex, int modifierMask) {
            this.line = line;
            this.character = character;
            this.length = length;
            this.typeIndex = typeIndex;
            this.modifierMask = modifierMask;
        }

        @Override
        public int compareTo(RawToken o) {
            if (this.line != o.line) return Integer.compare(this.line, o.line);
            return Integer.compare(this.character, o.character);
        }
    }

    @Override
    public SemanticTokens semanticTokens(SemanticTokensParams params, CancellationToken token) {
        if (params == null || params.textDocument == null) return null;
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null || doc.getText().isEmpty()) return new SemanticTokens(new int[0]);
        if (token != null && token.isCancelled()) return null;

        String text = doc.getText();
        TokenStream stream = JsLexer.tokenize(text);
        JsSyntaxTree tree = getOrComputeSyntaxTree(doc, token);

        List<RawToken> rawTokens = new ArrayList<>();
        int len = text.length();

        for (int i = 0; i < stream.length && i < len; ) {
            if (token != null && token.isCancelled()) return null;
            byte t = stream.types[i];

            if (t == TokenStream.TK_WHITESPACE || t == TokenStream.TK_NONE || t == TokenStream.TK_PUNCT) {
                i++;
                continue;
            }

            int start = stream.tokenStart[i];
            if (start != i) {
                i++;
                continue;
            }

            int end = i;
            while (end < stream.length && stream.types[end] == t && stream.tokenStart[end] == start) {
                end++;
            }
            int tLen = end - start;
            if (tLen <= 0) {
                i++;
                continue;
            }

            int typeIdx = -1;
            int modMask = 0;

            if (t == TokenStream.TK_KEYWORD) {
                typeIdx = 14; // keyword
            } else if (t == TokenStream.TK_STRING || t == TokenStream.TK_TEMPLATE) {
                typeIdx = 17; // string
            } else if (t == TokenStream.TK_NUMBER) {
                typeIdx = 18; // number
            } else if (t == TokenStream.TK_COMMENT) {
                typeIdx = 16; // comment
            } else if (t == TokenStream.TK_REGEX) {
                typeIdx = 19; // regexp
            } else if (t == TokenStream.TK_OPERATOR) {
                typeIdx = 20; // operator
            } else if (t == TokenStream.TK_IDENTIFIER) {
                typeIdx = 7; // variable (default)
                if (tree != null) {
                    for (int k = 1; k < tree.nodeCount; k++) {
                        if (tree.nodeStart[k] == start) {
                            int nType = tree.nodeType[k];
                            if (nType == JsSyntaxTree.N_CLASS_DECL) {
                                typeIdx = 1; // class
                                modMask = 1; // declaration
                            } else if (nType == JsSyntaxTree.N_FUNC_DECL || nType == JsSyntaxTree.N_ARROW_FUNC) {
                                typeIdx = 11; // function
                                modMask = 1;
                            } else if (nType == JsSyntaxTree.N_METHOD) {
                                typeIdx = 12; // method
                                modMask = 1;
                            } else if (nType == JsSyntaxTree.N_PARAM) {
                                typeIdx = 6; // parameter
                                modMask = 1;
                            } else if (nType == JsSyntaxTree.N_PROPERTY) {
                                typeIdx = 8; // property
                            } else if (nType == JsSyntaxTree.N_INTERFACE) {
                                typeIdx = 3; // interface
                                modMask = 1;
                            } else if (nType == JsSyntaxTree.N_ENUM) {
                                typeIdx = 2; // enum
                                modMask = 1;
                            }
                            break;
                        }
                    }
                }
            }

            if (typeIdx >= 0) {
                LspPosition p = doc.toPosition(start);
                rawTokens.add(new RawToken(p.line, p.character, tLen, typeIdx, modMask));
            }

            i = Math.max(end, i + 1);
        }

        Collections.sort(rawTokens);

        int[] data = new int[rawTokens.size() * 5];
        int prevLine = 0;
        int prevChar = 0;
        int idx = 0;

        for (RawToken rt : rawTokens) {
            int deltaLine = rt.line - prevLine;
            int deltaChar = (deltaLine == 0) ? (rt.character - prevChar) : rt.character;
            data[idx++] = deltaLine;
            data[idx++] = deltaChar;
            data[idx++] = rt.length;
            data[idx++] = rt.typeIndex;
            data[idx++] = rt.modifierMask;
            prevLine = rt.line;
            prevChar = rt.character;
        }

        return new SemanticTokens(data);
    }

    // -------------------------------------------------------------------------
    // Formatting
    // -------------------------------------------------------------------------

    @Override
    public List<TextEdit> formatting(DocumentFormattingParams params, CancellationToken token) {
        if (params == null || params.textDocument == null) return Collections.emptyList();
        TextSnapshot doc = getDocument(params.textDocument.uri);
        return LspFormattingSupport.formatDocument(doc, new JsFormatter(), params, projectIndex, "javascript", token);
    }

    @Override
    public List<TextEdit> rangeFormatting(DocumentRangeFormattingParams params, CancellationToken token) {
        if (params == null || params.textDocument == null) return Collections.emptyList();
        TextSnapshot doc = getDocument(params.textDocument.uri);
        return LspFormattingSupport.formatRange(doc, new JsFormatter(), params, projectIndex, "javascript", token);
    }

    // -------------------------------------------------------------------------
    // Definition
    // -------------------------------------------------------------------------

    @Override
    public List<LspLocation> definition(DefinitionParams params, CancellationToken token) {
        if (params == null || params.textDocument == null || params.position == null) return Collections.emptyList();
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null) return Collections.emptyList();
        if (token != null && token.isCancelled()) return Collections.emptyList();

        LspLocation loc = definition(doc, params.position);
        return loc != null ? Collections.singletonList(loc) : Collections.emptyList();
    }

    @Override
    public LspLocation definition(TextSnapshot doc, LspPosition pos) {
        if (doc == null || pos == null) return null;

        String text = doc.getText();
        String uri = doc.getUri();
        int offset = doc.toOffset(pos);
        if (offset < 0 || offset > text.length()) return null;

        JsSyntaxTree tree = getOrComputeSyntaxTree(doc, null);
        if (tree == null) return null;

        String word = extractWord(text, offset);

        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == JsSyntaxTree.N_IMPORT) {
                if (offset >= tree.nodeStart[i] && offset <= tree.nodeEnd[i]) {
                    boolean onSymbol = false;
                    for (int k = 1; k < tree.nodeCount; k++) {
                        if (tree.nodeParent[k] == i || (tree.nodeType[k] == JsSyntaxTree.N_VAR_DECL && offset >= tree.nodeStart[k] && offset <= tree.nodeEnd[k])) {
                            if ((offset >= tree.nodeStart[k] && offset <= tree.nodeEnd[k]) || (!word.isEmpty() && word.equals(tree.nodeName[k]))) {
                                onSymbol = true;
                                String modPath = tree.nodeName[i];
                                String expName = !word.isEmpty() ? word : tree.nodeName[k];
                                String typeAnn = tree.nodeTypeAnn != null ? tree.nodeTypeAnn[k] : null;
                                if (typeAnn != null && typeAnn.startsWith("@IMPORT:")) {
                                    int colon = typeAnn.indexOf(':', 8);
                                    if (colon != -1) {
                                        modPath = typeAnn.substring(8, colon);
                                        expName = typeAnn.substring(colon + 1);
                                    }
                                }
                                LspLocation loc = resolveImportedSymbolDefinition(uri, modPath, expName);
                                if (loc != null) return loc;
                            }
                        }
                    }
                    if (!onSymbol && !word.isEmpty() && !"from".equals(word) && !"import".equals(word) && !"as".equals(word) && !"default".equals(word)) {
                        int fromOffset = text.indexOf("from", tree.nodeStart[i]);
                        if (fromOffset != -1 && offset < fromOffset) {
                            String modPath = tree.nodeName[i];
                            LspLocation loc = resolveImportedSymbolDefinition(uri, modPath, word);
                            if (loc != null) return loc;
                        }
                    }

                    String importPath = tree.nodeName[i];
                    if (importPath != null && !importPath.isEmpty()) {
                        LspLocation resolved = ModuleResolver.resolveModulePath(uri, importPath);
                        if (resolved != null) return resolved;
                    }
                }
            }
        }

        if (word.isEmpty()) return null;

        ScopeTree scopeTree = ScopeTree.build(tree);
        int scopeId = scopeTree.findScopeAt(offset, tree);
        int[] resolved = scopeTree.lookupSymbol(word, scopeId);

        if (resolved != null) {
            int declNodeId = resolved[1];

            boolean isImportDecl = (tree.nodeParent[declNodeId] > 0 && tree.nodeType[tree.nodeParent[declNodeId]] == JsSyntaxTree.N_IMPORT)
                    || (tree.nodeTypeAnn != null && tree.nodeTypeAnn[declNodeId] != null &&
                        (tree.nodeTypeAnn[declNodeId].startsWith("@IMPORT:") || tree.nodeTypeAnn[declNodeId].startsWith("@REQUIRE:") || tree.nodeTypeAnn[declNodeId].startsWith("@REQUIRE_PROP:")));

            if (isImportDecl) {
                String modPath = null;
                String expName = word;
                String typeAnn = tree.nodeTypeAnn != null ? tree.nodeTypeAnn[declNodeId] : null;
                if (typeAnn != null && typeAnn.startsWith("@IMPORT:")) {
                    int colon = typeAnn.indexOf(':', 8);
                    if (colon != -1) {
                        modPath = typeAnn.substring(8, colon);
                        expName = typeAnn.substring(colon + 1);
                    }
                } else if (typeAnn != null && typeAnn.startsWith("@REQUIRE_PROP:")) {
                    int colon = typeAnn.indexOf(':', 14);
                    if (colon != -1) {
                        modPath = typeAnn.substring(14, colon);
                        expName = typeAnn.substring(colon + 1);
                    }
                } else if (typeAnn != null && typeAnn.startsWith("@REQUIRE:")) {
                    modPath = typeAnn.substring(9);
                    expName = "default";
                } else if (tree.nodeParent[declNodeId] > 0 && tree.nodeType[tree.nodeParent[declNodeId]] == JsSyntaxTree.N_IMPORT) {
                    modPath = tree.nodeName[tree.nodeParent[declNodeId]];
                    expName = word;
                }

                if (modPath != null) {
                    LspLocation crossLoc = resolveImportedSymbolDefinition(uri, modPath, expName);
                    if (crossLoc != null) {
                        return crossLoc;
                    }
                }
            }

            int declType = tree.nodeType[declNodeId];
            int declNameOffset = -1;

            if (declType == JsSyntaxTree.N_PARAM) {
                declNameOffset = tree.nodeStart[declNodeId];
            } else {
                TokenStream tokens = JsLexer.tokenize(text);
                for (int t = 0; t < tokens.types.length; t++) {
                    if (tokens.tokenStart[t] < tree.nodeStart[declNodeId]) continue;
                    if (tokens.tokenStart[t] >= tree.nodeEnd[declNodeId]) break;

                    if (tokens.types[t] == TokenStream.TK_IDENTIFIER) {
                        int tStart = tokens.tokenStart[t];
                        int tEnd = tStart + word.length();
                        if (tEnd <= text.length() && text.substring(tStart, tEnd).equals(word)) {
                            declNameOffset = tStart;
                            break;
                        }
                    }
                }
            }

            if (declNameOffset != -1) {
                LspPosition start = SymbolExtractor.offsetToPosition(text, declNameOffset);
                LspPosition end = SymbolExtractor.offsetToPosition(text, declNameOffset + word.length());
                return new LspLocation(uri, new LspRange(start, end));
            }
        }

        if (text.contains(word)) {
            Pattern importPattern = Pattern.compile(
                    "(?m)^[ \\t]*import[ \\t]+(?:\\{[^}]*\\b" + Pattern.quote(word)
                            + "\\b[^}]*\\}|" + Pattern.quote(word) + ")[ \\t]+from[ \\t]+['\"]([^'\"]+)['\"]");
            Matcher m = importPattern.matcher(text);
            if (m.find()) {
                String mod = m.group(1);
                LspLocation loc = resolveImportedSymbolDefinition(uri, mod, word);
                if (loc != null) return loc;
            }
        }

        WorkspaceIndex pIndex = projectIndex != null ? projectIndex : WorkspaceIndex.getInstance();
        List<LspLocation> defs = pIndex != null ? pIndex.findDefinitions(word) : Collections.emptyList();
        return (defs != null && !defs.isEmpty()) ? defs.get(0) : null;
    }

    // -------------------------------------------------------------------------
    // References
    // -------------------------------------------------------------------------

    @Override
    public List<LspLocation> references(ReferenceParams params, CancellationToken token) {
        if (params == null || params.textDocument == null || params.position == null) return Collections.emptyList();
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null) return Collections.emptyList();
        if (token != null && token.isCancelled()) return Collections.emptyList();

        return references(doc, params.position);
    }

    @Override
    public List<LspLocation> references(TextSnapshot doc, LspPosition pos) {
        if (doc == null || pos == null) return Collections.emptyList();
        String text = doc.getText();
        String uri = doc.getUri();
        int offset = doc.toOffset(pos);
        String word = extractWord(text, offset >= 0 ? offset : 0);
        if (word.isEmpty()) return Collections.emptyList();

        List<LspLocation> localRefs = JsSymbolRenamer.rename(doc, pos);

        JsSyntaxTree tree = getOrComputeSyntaxTree(doc, null);
        boolean isLocalOnly = false;
        if (tree != null) {
            ScopeTree scopeTree = ScopeTree.build(tree);
            int scopeId = scopeTree.findScopeAt(offset, tree);
            int[] resolved = scopeTree.lookupSymbol(word, scopeId, offset, tree);
            if (resolved != null) {
                int declScopeId = resolved[0];
                int declKind = resolved[2];
                if (declScopeId > 0 || declKind == JsSyntaxTree.N_PARAM) {
                    isLocalOnly = true;
                } else if (declScopeId == 0) {
                    boolean isExported = isSymbolExported(tree, uri, word);
                    if (!isExported) {
                        isLocalOnly = true;
                    }
                }
            }
        }

        if (isLocalOnly) {
            return localRefs != null ? localRefs : Collections.emptyList();
        }

        List<LspLocation> projectRefs = findUsagesInProject(word);
        List<LspLocation> combined = new ArrayList<>();
        if (localRefs != null) {
            combined.addAll(localRefs);
        }
        if (projectRefs != null) {
            for (LspLocation loc : projectRefs) {
                if (loc != null && !uri.equals(loc.uri)) {
                    combined.add(loc);
                }
            }
        }
        return combined;
    }

    private List<LspLocation> findUsagesInProject(String word) {
        List<LspLocation> result = new ArrayList<>();
        if (word == null || word.trim().isEmpty()) return result;
        String trimmed = word.trim();
        WorkspaceIndex pIndex = projectIndex != null ? projectIndex : WorkspaceIndex.getInstance();
        List<LspLocation> defs = pIndex != null ? pIndex.findDefinitions(trimmed) : Collections.emptyList();

        final int MAX_REFS = 100;
        List<String> uris = pIndex != null ? pIndex.getAllUris() : Collections.emptyList();
        for (String uri : uris) {
            if (result.size() >= MAX_REFS) break;
            TextSnapshot d = getDocument(uri);
            if (d == null) continue;
            String dText = d.getText();

            if (uri.endsWith(".js") || uri.endsWith(".ts") || uri.endsWith(".jsx") || uri.endsWith(".tsx")) {
                TokenStream ts = JsLexer.tokenize(dText);
                int tLen = trimmed.length();
                int textLen = dText.length();

                for (int i = 0; i < ts.length && i < textLen && result.size() < MAX_REFS; ) {
                    if (ts.types[i] == TokenStream.TK_IDENTIFIER && ts.tokenStart[i] == i) {
                        int start = i;
                        int end = i;
                        while (end < ts.length && ts.types[end] == TokenStream.TK_IDENTIFIER && ts.tokenStart[end] == start) {
                            end++;
                        }
                        int idLen = end - start;
                        if (idLen == tLen && dText.regionMatches(start, trimmed, 0, tLen)) {
                            LspPosition posStart = SymbolExtractor.offsetToPosition(dText, start);
                            LspPosition posEnd = SymbolExtractor.offsetToPosition(dText, end);
                            LspRange range = new LspRange(posStart, posEnd);
                            LspLocation loc = new LspLocation(uri, range);

                            boolean isDef = false;
                            if (defs != null) {
                                for (LspLocation def : defs) {
                                    if (def != null && def.uri != null && def.uri.equals(uri)
                                            && def.range != null
                                            && def.range.start.line == range.start.line
                                            && def.range.start.character == range.start.character) {
                                        isDef = true;
                                        break;
                                    }
                                }
                            }
                            if (!isDef) {
                                result.add(loc);
                            }
                        }
                        i = Math.max(end, i + 1);
                    } else {
                        i++;
                    }
                }
            }
        }
        return result;
    }

    // -------------------------------------------------------------------------
    // Rename
    // -------------------------------------------------------------------------

    @Override
    public LspRange prepareRename(PrepareRenameParams params, CancellationToken token) {
        if (params == null || params.textDocument == null || params.position == null) return null;
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null) return null;

        String text = doc.getText();
        int offset = doc.toOffset(params.position);
        if (offset < 0 || offset >= text.length()) return null;

        TokenStream tokens = JsLexer.tokenize(text);
        if (offset < tokens.length && tokens.types[offset] == TokenStream.TK_IDENTIFIER) {
            int start = tokens.tokenStart[offset];
            int end = start;
            while (end < tokens.length && tokens.types[end] == TokenStream.TK_IDENTIFIER && tokens.tokenStart[end] == start) {
                end++;
            }
            return doc.toRange(start, end);
        }
        return null;
    }

    @Override
    public WorkspaceEdit rename(RenameParams params, CancellationToken token) {
        if (params == null || params.textDocument == null || params.position == null || params.newName == null) {
            return null;
        }
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null) return null;
        if (token != null && token.isCancelled()) return null;

        return JsSymbolRenamer.renameWorkspace(doc, params.position, params.newName);
    }

    @Override
    public List<LspLocation> rename(TextSnapshot doc, LspPosition pos) {
        return JsSymbolRenamer.renameWorkspaceLocations(doc, pos);
    }

    private JsSyntaxTree getOrComputeSyntaxTree(TextSnapshot doc, CancellationToken token) {
        if (doc == null) return null;
        String text = doc.getText();
        JsSyntaxTree tree = null;
        TextSnapshot snapshot = LanguageServiceFacade.getInstance().resolveSnapshot(doc.getUri());
        if (snapshot != null) {
            try (CstLease lease = LanguageServiceFacade.getInstance()
                    .acquireCstLease(doc.getUri(), snapshot, token)) {
                if (lease != null && !lease.isClosed()) {
                    tree = JsCstSupport.tree(lease);
                }
            }
        }
        if (tree == null) {
            TokenStream tokens = JsLexer.tokenize(text);
            tree = JsParser.parseFull(text, tokens);
            if (tree == null || tree.nodeCount <= 1) {
                tree = JsParser.parseTopLevel(text, tokens);
            }
        }
        if (tree != null) {
            tree.buildNodesByOffset();
        }
        return tree;
    }

    private boolean isSymbolExported(JsSyntaxTree tree, String uri, String symbolName) {
        if (tree == null || uri == null || symbolName == null || symbolName.isEmpty()) {
            return false;
        }
        JsExportTable exportTable = JsExportTable.build(tree, uri);
        if (exportTable != null && exportTable.exportName != null) {
            for (int i = 0; i < exportTable.count; i++) {
                if (symbolName.equals(exportTable.exportName[i])) {
                    return true;
                }
            }
        }
        return false;
    }

    // -------------------------------------------------------------------------
    // Signature Help
    // -------------------------------------------------------------------------

    @Override
    public SignatureHelp signatureHelp(SignatureHelpParams params, CancellationToken token) {
        if (params == null || params.textDocument == null || params.position == null) return null;
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null) return null;
        if (token != null && token.isCancelled()) return null;

        return signatureHelp(doc, params.position);
    }

    @Override
    public SignatureHelp signatureHelp(TextSnapshot doc, LspPosition pos) {
        return JsSignatureParser.parse(doc, pos);
    }

    // -------------------------------------------------------------------------
    // Hover
    // -------------------------------------------------------------------------

    @Override
    public Hover hover(HoverParams params, CancellationToken token) {
        if (params == null || params.textDocument == null || params.position == null) return null;
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null) return null;
        if (token != null && token.isCancelled()) return null;

        return hover(doc, params.position);
    }

    @Override
    public Hover hover(TextSnapshot doc, LspPosition pos) {
        return hover(doc, pos, null);
    }

    Hover hover(TextSnapshot doc, LspPosition pos, @Nullable String overrideLangId) {
        if (doc == null || pos == null) return null;
        String text = doc.getText();
        String uri = doc.getUri();
        String langId = (overrideLangId != null && !overrideLangId.isEmpty())
                ? overrideLangId
                : (!doc.getLanguageId().isEmpty() ? doc.getLanguageId() : "javascript");
        String defaultKeywordLabel = "typescript".equals(langId) ? "TypeScript Keyword" : "JavaScript Keyword";
        int offset = doc.toOffset(pos);
        if (offset < 0 || offset > text.length()) return null;

        TokenStream tokens = JsLexer.tokenize(text);
        if (offset < tokens.length) {
            byte type = tokens.types[offset];
            int s = tokens.tokenStart[offset];
            int e = s;
            while (e < tokens.length && tokens.tokenStart[e] == s && tokens.types[e] == type) {
                e++;
            }
            String word = text.substring(s, Math.min(e, text.length())).trim();

            if (type == TokenStream.TK_KEYWORD) {
                String kwDoc = JsDocumentationProvider.resolveIdentifierDoc(word, langId);
                if (kwDoc != null) {
                    return new Hover(MarkupContent.markdown(kwDoc), doc.toRange(s, e));
                }
                for (StaticCompletionItem item : StaticCompletionLoader.getJsKeywords()) {
                    if (word.equals(item.label)) {
                        String detail = item.detail != null ? item.detail : defaultKeywordLabel;
                        String md = "### `" + item.label + "`\n\n" + detail;
                        return new Hover(MarkupContent.markdown(md), doc.toRange(s, e));
                    }
                }
                return new Hover(MarkupContent.markdown("### `" + word + "`\n\n" + defaultKeywordLabel), doc.toRange(s, e));
            }

            // Fast-path: native Tree-sitter CST query for declaration node under caret
            if (TreeSitterNativePort.Global.get().isAvailable() && uri != null) {
                try (CstLease lease = LanguageServiceFacade.getInstance().acquireLatestCstLease(uri)) {
                    if (lease != null && !lease.isClosed() && lease.nativeTreePtr() != 0L) {
                        TreeSitterCursor cursor = TreeSitterCursor.fromLease(lease);
                        if (cursor.isValid()) {
                            String sig = cursor.getDeclarationSignature(offset);
                            if (sig != null && !sig.isEmpty()) {
                                String comment = cursor.getPrecedingComment(offset);
                                DocCommentParser.DocCommentInfo docInfo = DocCommentParser.parse(comment);
                                String md = (docInfo != null && !docInfo.isEmpty())
                                        ? docInfo.toMarkdown(sig, langId)
                                        : "```" + langId + "\n" + sig + "\n```";
                                return new Hover(MarkupContent.markdown(md), doc.toRange(s, e));
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }

            JsSyntaxTree tree = getOrComputeSyntaxTree(doc, null);
            if (tree == null || tree.nodeCount <= 1) {
                tree = JsParser.parseTopLevel(text, tokens);
                if (tree != null) {
                    tree.buildNodesByOffset();
                }
            }
            if (tree != null) {
                ParseResult localPr = new ParseResult(null, text, tokens, tree, null, ParseResult.MODE_FULL);

                for (int i = 1; i < tree.nodeCount; i++) {
                    if (word.equals(tree.nodeName[i])) {
                        boolean isImport = (tree.nodeParent[i] > 0 && tree.nodeType[tree.nodeParent[i]] == JsSyntaxTree.N_IMPORT)
                                || (tree.nodeTypeAnn != null && tree.nodeTypeAnn[i] != null &&
                                    (tree.nodeTypeAnn[i].startsWith("@IMPORT:") || tree.nodeTypeAnn[i].startsWith("@REQUIRE:") || tree.nodeTypeAnn[i].startsWith("@REQUIRE_PROP:")));

                        if (isImport) {
                            String modPath = null;
                            String expName = word;
                            String typeAnn = tree.nodeTypeAnn != null ? tree.nodeTypeAnn[i] : null;
                            if (typeAnn != null && typeAnn.startsWith("@IMPORT:")) {
                                int colon = typeAnn.indexOf(':', 8);
                                if (colon != -1) {
                                    modPath = typeAnn.substring(8, colon);
                                    expName = typeAnn.substring(colon + 1);
                                }
                            } else if (typeAnn != null && typeAnn.startsWith("@REQUIRE_PROP:")) {
                                int colon = typeAnn.indexOf(':', 14);
                                if (colon != -1) {
                                    modPath = typeAnn.substring(14, colon);
                                    expName = typeAnn.substring(colon + 1);
                                }
                            } else if (typeAnn != null && typeAnn.startsWith("@REQUIRE:")) {
                                modPath = typeAnn.substring(9);
                                expName = "default";
                            } else if (tree.nodeParent[i] > 0 && tree.nodeType[tree.nodeParent[i]] == JsSyntaxTree.N_IMPORT) {
                                modPath = tree.nodeName[tree.nodeParent[i]];
                                expName = word;
                            }
                            if (modPath != null) {
                                Hover cross = resolveCrossFileHover(doc, s, e, modPath, expName, word);
                                if (cross != null) return cross;
                            }
                        } else {
                            WorkspaceIndex pIndex = projectIndex != null ? projectIndex : WorkspaceIndex.getInstance();
                            File curFile = (uri != null && !uri.isEmpty()) ? new File(uri) : null;
                            OverloadResolver.ResolvedOverloadSet localOverloads = OverloadResolver.resolveCallOverloads(
                                    word, offset, curFile, uri != null ? uri : "", text, tree, null, pIndex);
                            if (localOverloads != null && localOverloads.getOverloads().size() > 1) {
                                return buildMultiOverloadHover(doc, s, e, localOverloads, langId);
                            }
                            Hover local = buildHoverInfoFromNode(doc, s, e, localPr, i, word);
                            if (local != null) return local;
                        }
                    }
                }
            }

            // Extract receiver if part of dot property access
            String receiver = null;
            if (s > 0) {
                int dotPos = s - 1;
                while (dotPos >= 0 && Character.isWhitespace(text.charAt(dotPos))) {
                    dotPos--;
                }
                if (dotPos >= 0 && text.charAt(dotPos) == '.') {
                    int recEnd = dotPos;
                    while (recEnd > 0 && Character.isWhitespace(text.charAt(recEnd - 1))) {
                        recEnd--;
                    }
                    int recStart = recEnd;
                    while (recStart > 0 && (Character.isJavaIdentifierPart(text.charAt(recStart - 1)) || text.charAt(recStart - 1) == '$')) {
                        recStart--;
                    }
                    if (recStart < recEnd) {
                        receiver = text.substring(recStart, recEnd);
                    }
                }
            }

            if (receiver != null && tree != null) {
                for (int r = 1; r < tree.nodeCount; r++) {
                    if (receiver.equals(tree.nodeName[r])) {
                        String rAnn = tree.nodeTypeAnn != null ? tree.nodeTypeAnn[r] : null;
                        String modPath = null;
                        if (rAnn != null && rAnn.startsWith("@IMPORT:")) {
                            int colon = rAnn.indexOf(':', 8);
                            if (colon != -1) modPath = rAnn.substring(8, colon);
                        } else if (rAnn != null && rAnn.startsWith("@REQUIRE:")) {
                            modPath = rAnn.substring(9);
                        } else if (tree.nodeParent[r] > 0 && tree.nodeType[tree.nodeParent[r]] == JsSyntaxTree.N_IMPORT) {
                            modPath = tree.nodeName[tree.nodeParent[r]];
                        }
                        if (modPath != null) {
                            Hover cross = resolveCrossFileHover(doc, s, e, modPath, word, word);
                            if (cross != null) return cross;
                        }
                    }
                }
            }

            String hoverReceiverType = null;
            boolean isUserReceiver = false;
            if (receiver != null && tree != null) {
                ScopeTree localScope = ScopeTree.build(tree);
                int scopeId = localScope.findScopeAt(s, tree);
                if ("this".equals(receiver) || "super".equals(receiver)) {
                    isUserReceiver = true;
                    int enclosingClass = JsSignatureParser.findEnclosingClassNode(tree, s);
                    if (enclosingClass > 0) {
                        JsSyntaxTree targetTree = tree;
                        String targetSource = text;
                        int startClass = enclosingClass;
                        if ("super".equals(receiver)) {
                            String superName = tree.nodeTypeAnn != null ? tree.nodeTypeAnn[enclosingClass] : null;
                            startClass = -1;
                            if (superName != null && !superName.isEmpty()) {
                                int[] sr = localScope.lookupSymbol(superName, scopeId);
                                if (sr != null && sr[1] > 0 && sr[1] < tree.nodeCount && tree.nodeType[sr[1]] == JsSyntaxTree.N_CLASS_DECL) {
                                    startClass = sr[1];
                                } else if (uri != null) {
                                    JsSignatureParser.ClassMethodHit imp = JsSignatureParser.resolveImportedClassNode(superName, tree, uri);
                                    if (imp != null) {
                                        targetTree = imp.tree;
                                        startClass = imp.methodNode;
                                        targetSource = imp.source;
                                    }
                                }
                            }
                        }
                        if (startClass > 0) {
                            JsSignatureParser.ClassMethodHit hit = JsSignatureParser.resolveMethodInClassChain(
                                    targetTree, startClass, word, localScope, scopeId, uri, targetSource);
                            if (hit != null && hit.tree != null && hit.methodNode > 0) {
                                ParseResult hitPr = new ParseResult(null, hit.source, tokens, hit.tree, null, ParseResult.MODE_FULL);
                                Hover memberHover = buildHoverInfoFromNode(doc, s, e, hitPr, hit.methodNode, word);
                                if (memberHover != null) return memberHover;
                            }
                        }
                    }
                } else {
                    WorkspaceIndex pIndex = projectIndex != null ? projectIndex : WorkspaceIndex.getInstance();
                    File curFile = (uri != null && !uri.isEmpty()) ? new File(uri) : null;
                    int[] recResolved = localScope.lookupSymbol(receiver, scopeId);
                    if (recResolved != null && recResolved[1] > 0 && recResolved[1] < tree.nodeCount) {
                        int rNode = recResolved[1];
                        if (tree.nodeType[rNode] == JsSyntaxTree.N_CLASS_DECL) {
                            JsSignatureParser.ClassMethodHit hit = JsSignatureParser.resolveMethodInClassChain(
                                    tree, rNode, word, localScope, scopeId, uri, text);
                            if (hit != null && hit.tree != null && hit.methodNode > 0) {
                                ParseResult hitPr = new ParseResult(null, hit.source, tokens, hit.tree, null, ParseResult.MODE_FULL);
                                Hover memberHover = buildHoverInfoFromNode(doc, s, e, hitPr, hit.methodNode, word);
                                if (memberHover != null) return memberHover;
                            }
                        } else if (uri != null) {
                            JsSignatureParser.ClassMethodHit imp = JsSignatureParser.resolveImportedClassNode(receiver, tree, uri);
                            if (imp != null) {
                                JsSignatureParser.ClassMethodHit hit = JsSignatureParser.resolveMethodInClassChain(
                                        imp.tree, imp.methodNode, word, null, 0, uri, imp.source);
                                if (hit != null && hit.tree != null && hit.methodNode > 0) {
                                    ParseResult hitPr = new ParseResult(null, hit.source, tokens, hit.tree, null, ParseResult.MODE_FULL);
                                    Hover memberHover = buildHoverInfoFromNode(doc, s, e, hitPr, hit.methodNode, word);
                                    if (memberHover != null) return memberHover;
                                }
                            }
                        }
                    }
                    JsSemanticLinter.ResolvedMethod rm = JsSemanticLinter.resolveInstanceMethod(
                            receiver, word, s, curFile, text, tree, localScope, pIndex);
                    if (rm != null && rm.tree != null && rm.methodNode > 0) {
                        String rmSource = text;
                        if (rm.isCrossFile && recResolved != null && recResolved[1] > 0 && recResolved[1] < tree.nodeCount) {
                            String rAnn = tree.nodeTypeAnn != null ? tree.nodeTypeAnn[recResolved[1]] : null;
                            if (rAnn != null && !rAnn.isEmpty() && !rAnn.startsWith("@") && uri != null) {
                                JsSignatureParser.ClassMethodHit imp = JsSignatureParser.resolveImportedClassNode(rAnn, tree, uri);
                                if (imp != null) rmSource = imp.source;
                            }
                        }
                        ParseResult rmPr = new ParseResult(null, rmSource, tokens, rm.tree, null, ParseResult.MODE_FULL);
                        Hover memberHover = buildHoverInfoFromNode(doc, s, e, rmPr, rm.methodNode, word);
                        if (memberHover != null) return memberHover;
                    }
                    if (recResolved != null && recResolved[1] > 0 && recResolved[1] < tree.nodeCount) {
                        int rNode = recResolved[1];
                        hoverReceiverType = tree.nodeTypeAnn != null ? tree.nodeTypeAnn[rNode] : null;
                        if (tree.nodeType[rNode] == JsSyntaxTree.N_CLASS_DECL
                                || tree.nodeType[rNode] == JsSyntaxTree.N_OBJECT_LITERAL
                                || (hoverReceiverType != null && !hoverReceiverType.isEmpty() && !hoverReceiverType.startsWith("@"))) {
                            isUserReceiver = true;
                        }
                    }
                }
            }

            if (isUserReceiver) {
                return null;
            }

            String richDoc = receiver != null
                    ? JsDocumentationProvider.resolveMemberDoc(receiver, word, langId)
                    : JsDocumentationProvider.resolveIdentifierDoc(word, langId);
            if (richDoc != null) {
                return new Hover(MarkupContent.markdown(richDoc), doc.toRange(s, e));
            }

            JsStandardLibrary.SignatureInfo builtin = null;
            if (receiver != null) {
                builtin = JsStandardLibrary.getBuiltinSignature(receiver + "." + word, hoverReceiverType);
            } else {
                builtin = JsStandardLibrary.getBuiltinSignature(word, null);
                if (builtin == null) {
                    for (Map<String, JsStandardLibrary.SignatureInfo> cMap : JsStandardLibrary.SIGNATURES_BY_CONTAINER.values()) {
                        if (cMap != null && cMap.containsKey(word)) {
                            builtin = cMap.get(word);
                            break;
                        }
                    }
                }
            }
            if (builtin != null) {
                String sig = "(method) " + word + "(" + String.join(", ", builtin.parameters) + ")";
                StringBuilder sb = new StringBuilder();
                sb.append("```javascript\n").append(sig).append("\n```\n\n");
                if (builtin.doc != null && !builtin.doc.isEmpty()) {
                    sb.append(builtin.doc).append("\n\n");
                }
                if (builtin.parameters != null && !builtin.parameters.isEmpty()) {
                    sb.append("**Parameters:** `").append(String.join("`, `", builtin.parameters)).append("`\n\n");
                }
                return new Hover(MarkupContent.markdown(sb.toString().trim()), doc.toRange(s, e));
            }

            // Cross-file symbol definition
            WorkspaceIndex pIndex = projectIndex != null ? projectIndex : WorkspaceIndex.getInstance();
            if (pIndex != null) {
                List<LspLocation> defs = pIndex.findDefinitions(word);
                if (defs != null && !defs.isEmpty()) {
                    for (LspLocation loc : defs) {
                        if (loc == null || loc.uri == null) continue;
                        if (uri != null && isSameUri(uri, loc.uri)) {
                            continue;
                        }
                        ParseResult targetPr = getTargetParseResult(pIndex, loc.uri);
                        if (targetPr != null && targetPr.tree != null) {
                            OverloadResolver.ResolvedOverloadSet crossSet = OverloadResolver.resolveCallOverloads(
                                    word, 0, new File(loc.uri), loc.uri, targetPr.source, targetPr.tree, targetPr.scopeTree, pIndex);
                            if (crossSet != null && crossSet.getOverloads().size() > 1) {
                                return buildMultiOverloadHover(doc, s, e, crossSet, langId);
                            }
                            int targetNode = findSymbolNodeInTarget(targetPr.tree, word);
                            if (targetNode > 0) {
                                Hover hInfo = buildHoverInfoFromNode(doc, s, e, targetPr, targetNode, word);
                                if (hInfo != null) return hInfo;
                            }
                        }
                    }
                }
            }
        }
        return null;
    }

    /**
     * Resolves the definition of an imported symbol inside its target module file.
     */
    public LspLocation resolveImportedSymbolDefinition(String docUri, String modPath, String expName) {
        if (docUri == null || modPath == null || expName == null) return null;
        LspLocation targetLoc = ModuleResolver.resolveModulePath(docUri, modPath);
        if (targetLoc == null || targetLoc.uri == null) return null;
        WorkspaceIndex pIndex = projectIndex != null ? projectIndex : WorkspaceIndex.getInstance();
        ParseResult targetPr = getTargetParseResult(pIndex, targetLoc.uri);
        if (targetPr == null || targetPr.tree == null || targetPr.source == null) {
            return null;
        }
        int targetNode = findSymbolNodeInTarget(targetPr.tree, expName);
        if (targetNode > 0) {
            int s = targetPr.tree.nodeStart[targetNode];
            int e = s + expName.length();
            LspPosition startPos = SymbolExtractor.offsetToPosition(targetPr.source, s);
            LspPosition endPos = SymbolExtractor.offsetToPosition(targetPr.source, e);
            return new LspLocation(targetLoc.uri, new LspRange(startPos, endPos));
        }
        return null;
    }

    private Hover buildMultiOverloadHover(
            TextSnapshot doc,
            int s,
            int e,
            OverloadResolver.ResolvedOverloadSet overloadSet,
            String langId) {
        List<MarkupContent> cards = new ArrayList<>();
        String fileSuffix = "";
        if (overloadSet.isCrossFile() && !overloadSet.getTargetUri().isEmpty()) {
            fileSuffix = "\n\n*Defined in `" + new File(overloadSet.getTargetUri()).getName() + "`*";
        }
        for (OverloadResolver.OverloadDecl ov : overloadSet.getOverloads()) {
            StringBuilder md = new StringBuilder();
            md.append("```").append(langId).append('\n')
                    .append(ov.getSignatureLabel())
                    .append("\n```");
            if (ov.getDocInfo() != null && ov.getDocInfo().description != null && !ov.getDocInfo().description.isEmpty()) {
                md.append("\n\n").append(ov.getDocInfo().description);
            }
            if (!fileSuffix.isEmpty()) {
                md.append(fileSuffix);
            }
            cards.add(MarkupContent.markdown(md.toString()));
        }
        return new Hover(cards.get(0), doc.toRange(s, e), cards);
    }

    private Hover resolveCrossFileHover(
            TextSnapshot doc, int s, int e, String modPath, String expName, String displayName) {
        if (doc == null || modPath == null || modPath.isEmpty()) return null;
        if ("*".equals(expName)) {
            String md = "```javascript\nnamespace " + displayName + "\n```\n\nModule `" + modPath + "`";
            return new Hover(MarkupContent.markdown(md), doc.toRange(s, e));
        }
        WorkspaceIndex pIndex = projectIndex != null ? projectIndex : WorkspaceIndex.getInstance();
        String langId = !doc.getLanguageId().isEmpty() ? doc.getLanguageId() : "javascript";
        OverloadResolver.ResolvedOverloadSet crossOverloads = OverloadResolver.resolveModuleExportOverloads(
                expName, doc.getUri(), modPath, null, pIndex, new java.util.HashSet<>(), 0);
        if (crossOverloads != null && crossOverloads.getOverloads().size() > 1) {
            return buildMultiOverloadHover(doc, s, e, crossOverloads, langId);
        }

        LspLocation targetLoc = ModuleResolver.resolveModulePath(doc.getUri(), modPath);
        if (targetLoc == null || targetLoc.uri == null) return null;

        ParseResult targetPr = getTargetParseResult(pIndex, targetLoc.uri);
        if (targetPr != null && targetPr.tree != null && targetPr.source != null) {
            int targetNode = findSymbolNodeInTarget(targetPr.tree, expName);
            if (targetNode > 0) {
                return buildHoverInfoFromNode(doc, s, e, targetPr, targetNode, displayName);
            }
        }

        if (pIndex != null) {
            String lookupPrefix = SymbolKey.PREFIX_JS_SYMBOL + expName.trim().toLowerCase(Locale.ROOT) + "#";
            List<IndexSymbolEntry> indexed = pIndex.queryPrefix(lookupPrefix, 10);
            if (indexed != null && !indexed.isEmpty()) {
                File targetFile = PlatformFileOps.fileFromUri(targetLoc.uri);
                String targetPath = (targetFile != null ? targetFile.getAbsolutePath() : targetLoc.uri).replace('\\', '/');
                for (IndexSymbolEntry entry : indexed) {
                    if (entry.getName().equals(expName) && entry.getDocSummary() != null && !entry.getDocSummary().isEmpty()) {
                        String key = entry.getKey();
                        int hashIdx = key.indexOf('#');
                        if (hashIdx >= 0) {
                            String rel = key.substring(hashIdx + 1);
                            if (targetPath.endsWith(rel) || (targetFile != null && targetFile.getName().equals(rel))) {
                                return new Hover(MarkupContent.markdown(entry.getDocSummary()), doc.toRange(s, e));
                            }
                        }
                    }
                }
            }
        }
        return null;
    }

    private int findSymbolNodeInTarget(JsSyntaxTree tree, String expName) {
        if (tree == null || expName == null || expName.isEmpty()) return 0;
        int expNode = JsExportTable.findExportNode(tree, expName);
        if (expNode <= 0) {
            expNode = JsExportTable.findTopLevelDecl(tree, expName);
        }
        if (expNode <= 0) {
            for (int k = 1; k < tree.nodeCount; k++) {
                if (expName.equals(tree.nodeName[k])) {
                    int kType = tree.nodeType[k];
                    if (kType == JsSyntaxTree.N_FUNC_DECL
                            || kType == JsSyntaxTree.N_METHOD
                            || kType == JsSyntaxTree.N_ARROW_FUNC
                            || kType == JsSyntaxTree.N_CLASS_DECL
                            || kType == JsSyntaxTree.N_VAR_DECL
                            || kType == JsSyntaxTree.N_INTERFACE
                            || kType == JsSyntaxTree.N_ENUM
                            || kType == JsSyntaxTree.N_TYPE_ALIAS) {
                        return k;
                    }
                }
            }
        }
        return Math.max(expNode, 0);
    }

    private ParseResult getTargetParseResult(WorkspaceIndex pIndex, String uri) {
        if (pIndex == null || uri == null) return null;
        File docFile = PlatformFileOps.fileFromUri(uri);
        String cleanUri = docFile != null ? docFile.getAbsolutePath() : (uri.startsWith("file://") ? uri.substring(7) : uri);
        File f = docFile != null ? docFile : new File(cleanUri);
        TextSnapshot targetDoc = openDocs.get(uri);
        if (targetDoc == null) {
            targetDoc = openDocs.get(cleanUri);
        }
        if (targetDoc == null) {
            targetDoc = DocumentStore.getInstance().getSnapshot(uri);
            if (targetDoc == null) {
                targetDoc = DocumentStore.getInstance().getSnapshot(cleanUri);
            }
            if (targetDoc == null && !f.exists()) {
                targetDoc = pIndex.getDocument(uri);
                if (targetDoc == null) {
                    targetDoc = pIndex.getDocument(cleanUri);
                }
            }
        }
        ParseResult pr = JsCstSupport.getParseResult(pIndex, uri);
        if (pr == null) {
            pr = JsCstSupport.getParseResult(pIndex, cleanUri);
        }
        if (pr != null && targetDoc != null && !targetDoc.getText().equals(pr.source)) {
            pr = null;
        }
        if (pr != null && targetDoc == null) {
            if (f.exists() && f.lastModified() > pr.fileLastModified) {
                pr = null;
            }
        }
        if (pr == null && targetDoc != null) {
            String targetText = targetDoc.getText();
            JsSyntaxTree tree = getOrComputeSyntaxTree(targetDoc, null);
            TokenStream tokens = JsLexer.tokenize(targetText);
            if (tree != null) {
                tree.buildNodesByOffset();
                ScopeTree scopeTree = ScopeTree.build(tree);
                pr = new ParseResult(f, targetText, tokens, tree, scopeTree, ParseResult.MODE_FULL);
                pIndex.updateParseResult(uri, pr);
                pIndex.updateParseResult(cleanUri, pr);
            }
        }
        if (pr == null) {
            if (f.exists()) {
                pr = JsCstSupport.getOrParseJsFile(pIndex, f);
            } else {
                targetDoc = pIndex.getDocument(uri);
                if (targetDoc == null) {
                    targetDoc = pIndex.getDocument(cleanUri);
                }
                if (targetDoc != null) {
                    String targetText = targetDoc.getText();
                    JsSyntaxTree tree = getOrComputeSyntaxTree(targetDoc, null);
                    TokenStream tokens = JsLexer.tokenize(targetText);
                    if (tree != null) {
                        tree.buildNodesByOffset();
                        ScopeTree scopeTree = ScopeTree.build(tree);
                        pr = new ParseResult(f, targetText, tokens, tree, scopeTree, ParseResult.MODE_FULL);
                        pIndex.updateParseResult(uri, pr);
                        pIndex.updateParseResult(cleanUri, pr);
                    }
                }
            }
        }
        return pr;
    }

    private Hover buildHoverInfoFromNode(
            TextSnapshot doc, int s, int e, ParseResult targetPr, int node, String displayName) {
        if (targetPr == null || targetPr.tree == null || targetPr.source == null || node <= 0 || node >= targetPr.tree.nodeCount) {
            return null;
        }
        JsSyntaxTree tree = targetPr.tree;
        String source = targetPr.source;
        int type = tree.nodeType[node];

        int fnOrClassNode = node;
        if (type == JsSyntaxTree.N_VAR_DECL) {
            int child = tree.nodeChild[node];
            if (child > 0 && child < tree.nodeCount) {
                int ct = tree.nodeType[child];
                if (ct == JsSyntaxTree.N_FUNC_DECL
                        || ct == JsSyntaxTree.N_ARROW_FUNC
                        || ct == JsSyntaxTree.N_CLASS_DECL) {
                    fnOrClassNode = child;
                    type = ct;
                }
            }
        }

        String sig = null;
        int ctorDocOffset = -1;
        if (type == JsSyntaxTree.N_FUNC_DECL
                || type == JsSyntaxTree.N_METHOD
                || type == JsSyntaxTree.N_ARROW_FUNC) {
            List<String> params = new ArrayList<>();
            int pChild = tree.nodeChild[fnOrClassNode];
            while (pChild > 0 && pChild < tree.nodeCount) {
                if (tree.nodeType[pChild] == JsSyntaxTree.N_PARAM) {
                    params.add(extractParamSignature(tree, pChild, source));
                }
                pChild = tree.nodeSibling[pChild];
            }
            String typeAnn = tree.nodeTypeAnn != null ? tree.nodeTypeAnn[fnOrClassNode] : null;
            sig = "function " + displayName + "(" + String.join(", ", params) + ")";
            if (typeAnn != null && !typeAnn.isEmpty() && !typeAnn.startsWith("@")) {
                sig += ": " + typeAnn;
            }
        } else if (type == JsSyntaxTree.N_CLASS_DECL) {
            List<String> ctorParams = new ArrayList<>();
            int cChild = tree.nodeChild[fnOrClassNode];
            while (cChild > 0 && cChild < tree.nodeCount) {
                if (tree.nodeType[cChild] == JsSyntaxTree.N_METHOD && "constructor".equals(tree.nodeName[cChild])) {
                    int pChild = tree.nodeChild[cChild];
                    while (pChild > 0 && pChild < tree.nodeCount) {
                        if (tree.nodeType[pChild] == JsSyntaxTree.N_PARAM) {
                            ctorParams.add(extractParamSignature(tree, pChild, source));
                        }
                        pChild = tree.nodeSibling[pChild];
                    }
                    ctorDocOffset = tree.nodeStart[cChild];
                    break;
                }
                cChild = tree.nodeSibling[cChild];
            }
            sig = "class " + displayName;
            if (!ctorParams.isEmpty()) {
                sig += "(" + String.join(", ", ctorParams) + ")";
            }
            String superName = tree.nodeTypeAnn != null ? tree.nodeTypeAnn[fnOrClassNode] : null;
            if (superName != null && !superName.isEmpty() && !superName.startsWith("@")) {
                sig += " extends " + superName;
            }
        } else if (type == JsSyntaxTree.N_VAR_DECL) {
            String typeAnn = tree.nodeTypeAnn != null ? tree.nodeTypeAnn[node] : null;
            sig = getVarKindPrefix(tree, node, source) + displayName;
            if (typeAnn != null && !typeAnn.isEmpty()) {
                String displayType = JsTypeInference.toDisplayType(typeAnn);
                if (displayType != null && !displayType.isEmpty()) {
                    sig += ": " + displayType;
                }
            }
        } else if (type == JsSyntaxTree.N_INTERFACE) {
            sig = "interface " + displayName;
        } else if (type == JsSyntaxTree.N_TYPE_ALIAS) {
            sig = "type " + displayName;
        } else if (type == JsSyntaxTree.N_ENUM) {
            sig = "enum " + displayName;
        }

        if (sig == null) return null;

        int docOffset = (tree.nodeParent[node] > 0 && tree.nodeType[tree.nodeParent[node]] == JsSyntaxTree.N_EXPORT)
                ? tree.nodeStart[tree.nodeParent[node]]
                : tree.nodeStart[node];
        DocCommentParser.DocCommentInfo docInfo = null;
        if (targetPr.file != null && TreeSitterNativePort.Global.get().isAvailable()) {
            try (CstLease lease = LanguageServiceFacade.getInstance()
                    .acquireLatestCstLease(targetPr.file.getAbsolutePath())) {
                if (lease != null && !lease.isClosed() && lease.nativeTreePtr() != 0L) {
                    TreeSitterCursor cursor = TreeSitterCursor.fromLease(lease);
                    if (cursor.isValid()) {
                        String commentText = cursor.getPrecedingComment(docOffset);
                        if (commentText != null && !commentText.isEmpty()) {
                            docInfo = DocCommentParser.parse(commentText);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (docInfo == null || docInfo.isEmpty()) {
            docInfo = DocCommentParser.extractDoc(source, docOffset);
        }
        if ((docInfo == null || docInfo.isEmpty()) && fnOrClassNode != node) {
            docInfo = DocCommentParser.extractDoc(source, tree.nodeStart[fnOrClassNode]);
        }
        if ((docInfo == null || docInfo.isEmpty()) && ctorDocOffset > 0) {
            docInfo = DocCommentParser.extractDoc(source, ctorDocOffset);
        }
        if ((docInfo == null || docInfo.isEmpty()) && tree.nodeParent[node] > 0) {
            docInfo = DocCommentParser.extractDoc(source, tree.nodeStart[tree.nodeParent[node]]);
        }

        String langId = !doc.getLanguageId().isEmpty() ? doc.getLanguageId() : "javascript";
        String md = (docInfo != null && !docInfo.isEmpty())
                ? docInfo.toMarkdown(sig, langId)
                : "```javascript\n" + sig + "\n```";

        return new Hover(MarkupContent.markdown(md), doc.toRange(s, e));
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static String extractWord(String text, int offset) {
        return LspServerSupport.extractWord(text, offset);
    }

    private static boolean isWordChar(char c) {
        return LspServerSupport.isWordChar(c);
    }

    private static boolean isSameUri(String u1, String u2) {
        return LspServerSupport.isSameUri(u1, u2);
    }

    private static String getVarKindPrefix(JsSyntaxTree tree, int nodeIndex, String source) {
        if (tree != null && tree.nodeExtra != null && nodeIndex >= 0 && nodeIndex < tree.nodeExtra.length) {
            int flag = tree.nodeExtra[nodeIndex] & 3;
            if (flag == JsSyntaxTree.FLAG_CONST) return "const ";
            if (flag == JsSyntaxTree.FLAG_VAR) return "var ";
            if (flag == JsSyntaxTree.FLAG_LET) return "let ";
        }
        if (source != null && tree != null && nodeIndex >= 0 && nodeIndex < tree.nodeCount) {
            int start = tree.nodeStart[nodeIndex];
            if (start >= 0 && start <= source.length()) {
                int lookback = Math.max(0, start - 30);
                String snippet = source.substring(lookback, Math.min(source.length(), start + 20));
                if (snippet.contains("const ")) return "const ";
                if (snippet.contains("var ")) return "var ";
            }
        }
        return "let ";
    }

    private static String extractParamSignature(JsSyntaxTree tree, int pChild, String source) {
        String pName = tree.nodeName[pChild] != null ? tree.nodeName[pChild] : "arg";
        if ((tree.nodeExtra[pChild] & JsSyntaxTree.FLAG_REST) != 0) {
            pName = "..." + pName;
        }
        int pStart = tree.nodeStart[pChild];
        int pEnd = tree.nodeEnd[pChild];
        if (pStart >= 0 && pEnd > pStart && pEnd <= source.length()) {
            String paramText = source.substring(pStart, pEnd).trim();
            if (paramText.startsWith(pName)) {
                pName = paramText;
            }
        }
        String pAnn = tree.nodeTypeAnn != null ? tree.nodeTypeAnn[pChild] : null;
        if (pAnn != null && !pAnn.isEmpty() && !pAnn.startsWith("@") && !pName.contains(":")) {
            pName += ": " + pAnn;
        }
        if ((tree.nodeExtra[pChild] & JsSyntaxTree.FLAG_DEFAULT) != 0 && pEnd < source.length()) {
            int eqPos = -1;
            int depth = 0;
            for (int k = pEnd; k < source.length(); k++) {
                char ch = source.charAt(k);
                if (ch == '(' || ch == '{' || ch == '[') depth++;
                else if (ch == ')' || ch == '}' || ch == ']') {
                    if (depth == 0) break;
                    depth--;
                } else if (ch == ',' && depth == 0) {
                    break;
                } else if (ch == '=' && depth == 0 && (k + 1 < source.length() && source.charAt(k + 1) != '=')) {
                    eqPos = k;
                    break;
                }
            }
            if (eqPos != -1) {
                int valStart = eqPos + 1;
                while (valStart < source.length() && Character.isWhitespace(source.charAt(valStart))) {
                    valStart++;
                }
                int valEnd = valStart;
                depth = 0;
                boolean inStr = false;
                char quoteChar = 0;
                for (int k = valStart; k < source.length(); k++) {
                    char ch = source.charAt(k);
                    if (inStr) {
                        if (ch == '\\') {
                            k++;
                        } else if (ch == quoteChar) {
                            inStr = false;
                        }
                    } else {
                        if (ch == '\'' || ch == '"' || ch == '`') {
                            inStr = true;
                            quoteChar = ch;
                        } else if (ch == '(' || ch == '{' || ch == '[') {
                            depth++;
                        } else if (ch == ')' || ch == '}' || ch == ']') {
                            if (depth == 0) {
                                valEnd = k;
                                break;
                            }
                            depth--;
                        } else if (ch == ',' && depth == 0) {
                            valEnd = k;
                            break;
                        }
                    }
                    valEnd = k + 1;
                }
                if (valEnd > valStart) {
                    String defVal = source.substring(valStart, valEnd).trim();
                    if (!defVal.isEmpty()) {
                        pName = pName + " = " + defVal;
                    }
                }
            }
        }
        return pName;
    }
}
