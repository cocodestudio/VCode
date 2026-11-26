package com.cocode.vcode.ide.core.lsp.servers;

import android.content.Context;

import com.cocode.vcode.ide.core.diagnostic.DiagnosticEngine;
import com.cocode.vcode.ide.core.language.json.JsonAutoCompleteEngine;
import com.cocode.vcode.ide.core.language.json.JsonDocumentationProvider;
import com.cocode.vcode.ide.core.language.json.JsonFormatter;
import com.cocode.vcode.ide.core.language.json.JsonLexer;
import com.cocode.vcode.ide.core.language.json.JsonLinter;
import com.cocode.vcode.ide.core.language.json.JsonParser;
import com.cocode.vcode.ide.core.language.json.JsonSchemaManager;
import com.cocode.vcode.ide.core.language.json.JsonSyntaxTree;
import com.cocode.vcode.ide.core.language.json.JsonTokenStream;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.language.treesitter.NativeTreeSitterBridge;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterDiagnosticProvider;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.LspServer;
import com.cocode.vcode.ide.core.lsp.ProjectIndex;
import com.cocode.vcode.ide.core.lsp.ServerCapabilities;
import com.cocode.vcode.ide.core.lsp.model.CodeAction;
import com.cocode.vcode.ide.core.lsp.model.CodeActionKind;
import com.cocode.vcode.ide.core.lsp.model.CodeActionParams;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.CompletionItemKind;
import com.cocode.vcode.ide.core.lsp.model.CompletionParams;
import com.cocode.vcode.ide.core.lsp.model.DefinitionParams;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DocumentDiagnosticParams;
import com.cocode.vcode.ide.core.lsp.model.DocumentFormattingParams;
import com.cocode.vcode.ide.core.lsp.model.DocumentSymbol;
import com.cocode.vcode.ide.core.lsp.model.DocumentSymbolParams;
import com.cocode.vcode.ide.core.lsp.model.Hover;
import com.cocode.vcode.ide.core.lsp.model.HoverParams;
import com.cocode.vcode.ide.core.lsp.model.InitializeParams;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.model.MarkupContent;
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
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-process Language Server for JSON and JSONC files implementing full LSP 3.17 capabilities.
 */
public final class JsonLspServer implements LspServer {

    private static final ServerCapabilities CAPABILITIES = new ServerCapabilities.Builder()
            .setHoverProvider(true)
            .setCompletionProvider(true)
            .setDefinitionProvider(true)
            .setReferencesProvider(false)
            .setDocumentHighlightProvider(false)
            .setDocumentSymbolProvider(true)
            .setCodeActionProvider(true)
            .setFormattingProvider(true)
            .setRangeFormattingProvider(false)
            .setFoldingRangeProvider(true)
            .setSignatureHelpProvider(false)
            .setSemanticTokensProvider(false)
            .build();

    private final JsonAutoCompleteEngine completeEngine;
    private final ConcurrentHashMap<String, TextSnapshot> openDocs = new ConcurrentHashMap<>();
    private volatile boolean ready = false;
    private ProjectIndex projectIndex;

    public JsonLspServer(Context context) {
        this.completeEngine = new JsonAutoCompleteEngine(context);
    }

    public JsonLspServer() {
        this(null);
    }

    // -------------------------------------------------------------------------
    // Lifecycle & Capabilities
    // -------------------------------------------------------------------------

    @Override
    public void initialize(ProjectIndex index) {
        this.projectIndex = index;
        ready = true;
    }

    @Override
    public void initialize(InitializeParams params) {
        ready = true;
    }

    @Override
    public void shutdown() {
        ready = false;
        openDocs.clear();
    }

    @Override
    public boolean isReady() {
        return ready;
    }

    @Override
    public String getLanguageId() {
        return "json";
    }

    @Override
    public String getTriggerCharacters() {
        return "\"':{[/\\.";
    }

    @Override
    public ServerCapabilities getCapabilities() {
        return CAPABILITIES;
    }

    // -------------------------------------------------------------------------
    // Document Synchronization (LSP 3.17)
    // -------------------------------------------------------------------------

    @Override
    public void didOpen(TextDocumentItem document) {
        if (document == null || document.uri == null) return;
        String langId = document.languageId != null ? document.languageId : "json";
        openDocs.put(document.uri, new TextSnapshot(document.uri, document.version, langId, document.text));
    }

    @Override
    public void didChange(VersionedTextDocumentIdentifier document, List<TextDocumentContentChangeEvent> changes) {
        if (document == null || document.uri == null || changes == null) return;
        TextSnapshot existing = getDocument(document.uri);
        String currentText = existing != null ? existing.getText() : "";

        for (TextDocumentContentChangeEvent change : changes) {
            if (change.range != null && existing != null) {
                int startOffset = existing.toOffset(change.range.start);
                int endOffset = existing.toOffset(change.range.end);
                if (startOffset >= 0 && endOffset >= startOffset && endOffset <= currentText.length()) {
                    currentText = currentText.substring(0, startOffset)
                            + (change.text != null ? change.text : "")
                            + currentText.substring(endOffset);
                }
            } else if (change.text != null) {
                currentText = change.text;
            }
        }

        openDocs.put(document.uri, new TextSnapshot(document.uri, document.version, "json", currentText));
    }

    @Override
    public void didSave(TextDocumentIdentifier document) {
        if (document == null || document.uri == null) return;
        TextSnapshot doc = getDocument(document.uri);
        if (doc != null) {
            openDocs.put(document.uri, doc);
        }
    }

    @Override
    public void didClose(TextDocumentIdentifier document) {
        if (document == null || document.uri == null) return;
        openDocs.remove(document.uri);
    }

    public TextSnapshot getDocument(String uri) {
        if (uri == null) return null;
        TextSnapshot doc = openDocs.get(uri);
        if (doc != null) return doc;
        return DocumentStore.getInstance().getSnapshot(uri);
    }

    // -------------------------------------------------------------------------
    // Completions (LSP 3.17)
    // -------------------------------------------------------------------------

    @Override
    public List<CompletionItem> completion(CompletionParams params, CancellationToken token) {
        if (params == null || params.textDocument == null || params.position == null) {
            return Collections.emptyList();
        }
        return completionInternal(getDocument(params.textDocument.uri), params.position, token);
    }

    @Override
    public List<CompletionItem> completion(TextSnapshot doc, LspPosition pos) {
        return completionInternal(doc, pos, null);
    }

    private List<CompletionItem> completionInternal(TextSnapshot doc,
                                                    LspPosition position,
                                                    CancellationToken token) {
        if (doc == null || position == null) return Collections.emptyList();
        if (token != null && token.isCancelled()) return Collections.emptyList();

        String text = doc.getText();
        int flatOffset = doc.toOffset(position);
        if (flatOffset < 0) flatOffset = text.length();

        completeEngine.setCurrentFile(new File(doc.getUri()));

        List<CompletionItem> suggestions = completeEngine.getSuggestions(text, flatOffset);
        if (suggestions == null || suggestions.isEmpty()) {
            return Collections.emptyList();
        }

        List<CompletionItem> result = new ArrayList<>(suggestions.size());
        for (CompletionItem ci : suggestions) {
            if (token != null && token.isCancelled()) return Collections.emptyList();
            if (ci == null) continue;
            result.add(ci.withResolvedTextEdit(doc, flatOffset, mapModelKind(ci.getType()), null, null));
        }
        return result;
    }

    private CompletionItemKind mapModelKind(CompletionItem.Type type) {
        if (type == null) return CompletionItemKind.TEXT;
        switch (type) {
            case JSON_KEY:
                return CompletionItemKind.PROPERTY;
            case VALUE:
                return CompletionItemKind.VALUE;
            case SNIPPET:
                return CompletionItemKind.SNIPPET;
            case KEYWORD:
                return CompletionItemKind.KEYWORD;
            default:
                return CompletionItemKind.TEXT;
        }
    }

    // -------------------------------------------------------------------------
    // Diagnostics (LSP 3.17)
    // -------------------------------------------------------------------------

    @Override
    public List<Diagnostic> diagnostics(DocumentDiagnosticParams params, CancellationToken token) {
        if (params == null || params.textDocument == null) return Collections.emptyList();
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null || doc.getText().trim().isEmpty()) return Collections.emptyList();
        if (token != null && token.isCancelled()) return Collections.emptyList();
        return diagnostics(doc);
    }

    @Override
    public List<Diagnostic> diagnostics(TextSnapshot doc) {
        if (doc == null || doc.getText().trim().isEmpty()) {
            return Collections.emptyList();
        }

        try {
            String uri = doc.getUri();
            String text = doc.getText();
            File docFile = new File(uri);
            List<Problem> problems = new ArrayList<>();
            if (NativeTreeSitterBridge.isAvailable()) {
                try {
                    String langId = uri.endsWith(".jsonc") ? "jsonc" : "json";
                    TextSnapshot parseSnapshot = langId.equals(doc.getLanguageId())
                            ? doc
                            : new TextSnapshot(uri, doc.getVersion(), langId, text);
                    try (CstLease lease = LanguageServiceFacade.getInstance()
                            .acquireCstLease(uri, parseSnapshot, null)) {
                        List<Problem> cstProblems = TreeSitterDiagnosticProvider.getProblems(docFile, lease, text);
                        if (cstProblems != null && !cstProblems.isEmpty()) {
                            problems.addAll(cstProblems);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            List<Problem> jsonProblems = JsonLinter.analyze(docFile, text);
            if (jsonProblems != null) {
                problems.addAll(jsonProblems);
            }
            List<Problem> deduped = DiagnosticEngine.deduplicateAndSort(docFile, problems);
            if (deduped == null || deduped.isEmpty()) return Collections.emptyList();

            List<Diagnostic> result = new ArrayList<>(deduped.size());
            for (Problem p : deduped) {
                Diagnostic d = Diagnostic.fromProblem(p, doc.getOffsetIndexCache());
                result.add(new Diagnostic(d.range, d.severity, d.code, "json", d.message, d.tags, d.data, d.customQuickFixes));
            }
            return result;
        } catch (Throwable t) {
            return Collections.emptyList();
        }
    }

    // -------------------------------------------------------------------------
    // Code Actions & Quick Fixes (LSP 3.17)
    // -------------------------------------------------------------------------

    @Override
    public List<CodeAction> codeAction(CodeActionParams params, CancellationToken token) {
        if (params == null || params.textDocument == null) return Collections.emptyList();
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null) return Collections.emptyList();
        if (token != null && token.isCancelled()) return Collections.emptyList();

        String uri = doc.getUri();
        String text = doc.getText();
        List<CodeAction> actions = new ArrayList<>();
        if (params.context != null && params.context.diagnostics != null) {
            for (Diagnostic diag : params.context.diagnostics) {
                if (token != null && token.isCancelled()) break;
                String msg = diag.message != null ? diag.message : "";

                // 1. Missing required schema properties in package.json
                if (msg.contains("Missing required property") || msg.contains("missing required property")) {
                    String propName = extractQuotedName(msg);
                    int braceIdx = text.indexOf('{');
                    if (braceIdx >= 0) {
                        String insertText;
                        if ("name".equals(propName)) {
                            insertText = "\n  \"name\": \"my-package\",";
                        } else if ("version".equals(propName)) {
                            insertText = "\n  \"version\": \"1.0.0\",";
                        } else {
                            insertText = "\n  \"" + propName + "\": \"\",";
                        }
                        LspPosition insPos = doc.toPosition(braceIdx + 1);
                        TextEdit edit = new TextEdit(new LspRange(insPos, insPos), insertText);
                        WorkspaceEdit wsEdit = new WorkspaceEdit(Collections.singletonMap(uri, Collections.singletonList(edit)));
                        actions.add(new CodeAction("Add missing required property '" + propName + "'",
                                CodeActionKind.QUICKFIX, Collections.singletonList(diag), true, wsEdit, null, null));
                    }
                }

                // 2. Remove illegal trailing comma
                if (msg.toLowerCase().contains("trailing comma")) {
                    int startOffset = doc.toOffset(diag.range.start);
                    int endOffset = doc.toOffset(diag.range.end);
                    if (startOffset >= 0 && startOffset < text.length()) {
                        int commaIdx = -1;
                        for (int k = startOffset; k <= Math.min(text.length() - 1, endOffset); k++) {
                            if (text.charAt(k) == ',') {
                                commaIdx = k;
                                break;
                            }
                        }
                        if (commaIdx == -1) {
                            for (int k = Math.max(0, startOffset - 2); k <= Math.min(text.length() - 1, startOffset + 2); k++) {
                                if (text.charAt(k) == ',') {
                                    commaIdx = k;
                                    break;
                                }
                            }
                        }
                        if (commaIdx >= 0) {
                            int delEnd = commaIdx + 1;
                            while (delEnd < text.length() && (text.charAt(delEnd) == ' ' || text.charAt(delEnd) == '\t')) {
                                delEnd++;
                            }
                            TextEdit edit = new TextEdit(doc.toRange(commaIdx, delEnd), "");
                            WorkspaceEdit wsEdit = new WorkspaceEdit(Collections.singletonMap(uri, Collections.singletonList(edit)));
                            actions.add(new CodeAction("Remove trailing comma",
                                    CodeActionKind.QUICKFIX, Collections.singletonList(diag), true, wsEdit, null, null));
                        }
                    }
                }

                // 3. Convert single quotes or unquoted keys to valid double quotes
                if (msg.contains("double quotes") || msg.contains("Strings must use double quotes")) {
                    int startOffset = doc.toOffset(diag.range.start);
                    int endOffset = doc.toOffset(diag.range.end);
                    if (startOffset >= 0 && endOffset > startOffset && endOffset <= text.length()) {
                        String target = text.substring(startOffset, endOffset);
                        if (target.startsWith("'") && target.endsWith("'") && target.length() >= 2) {
                            String inner = target.substring(1, target.length() - 1);
                            String converted = "\"" + inner.replace("\"", "\\\"") + "\"";
                            TextEdit edit = new TextEdit(diag.range, converted);
                            WorkspaceEdit wsEdit = new WorkspaceEdit(Collections.singletonMap(uri, Collections.singletonList(edit)));
                            actions.add(new CodeAction("Convert single quotes to valid double quotes",
                                    CodeActionKind.QUICKFIX, Collections.singletonList(diag), true, wsEdit, null, null));
                        } else if (!target.startsWith("\"")) {
                            String converted = "\"" + target + "\"";
                            TextEdit edit = new TextEdit(diag.range, converted);
                            WorkspaceEdit wsEdit = new WorkspaceEdit(Collections.singletonMap(uri, Collections.singletonList(edit)));
                            actions.add(new CodeAction("Enclose key in double quotes",
                                    CodeActionKind.QUICKFIX, Collections.singletonList(diag), true, wsEdit, null, null));
                        }
                    }
                }

                // 4. Remove duplicate key
                if (msg.contains("Duplicate object key")) {
                    int startOffset = doc.toOffset(diag.range.start);
                    int lineStart = text.lastIndexOf('\n', startOffset);
                    lineStart = (lineStart == -1) ? 0 : lineStart + 1;
                    int lineEnd = text.indexOf('\n', startOffset);
                    lineEnd = (lineEnd == -1) ? text.length() : lineEnd + 1;

                    TextEdit edit = new TextEdit(doc.toRange(lineStart, lineEnd), "");
                    WorkspaceEdit wsEdit = new WorkspaceEdit(Collections.singletonMap(uri, Collections.singletonList(edit)));
                    String keyName = extractQuotedName(msg);
                    actions.add(new CodeAction("Remove duplicate key" + (!keyName.isEmpty() ? " '" + keyName + "'" : ""),
                            CodeActionKind.QUICKFIX, Collections.singletonList(diag), true, wsEdit, null, null));
                }
            }
        }
        return actions;
    }

    private static String extractQuotedName(String msg) {
        if (msg == null) return "";
        int q1 = msg.indexOf('\'');
        if (q1 >= 0) {
            int q2 = msg.indexOf('\'', q1 + 1);
            if (q2 > q1) return msg.substring(q1 + 1, q2);
        }
        int dq1 = msg.indexOf('"');
        if (dq1 >= 0) {
            int dq2 = msg.indexOf('"', dq1 + 1);
            if (dq2 > dq1) return msg.substring(dq1 + 1, dq2);
        }
        return "";
    }

    // -------------------------------------------------------------------------
    // Hover Documentation (LSP 3.17)
    // -------------------------------------------------------------------------

    @Override
    public Hover hover(HoverParams params, CancellationToken token) {
        if (params == null || params.textDocument == null || params.position == null) return null;
        if (token != null && token.isCancelled()) return null;
        TextSnapshot doc = getDocument(params.textDocument.uri);
        return doc != null ? hover(doc, params.position) : null;
    }

    @Override
    public Hover hover(TextSnapshot doc, LspPosition pos) {
        if (doc == null || pos == null) return null;
        String text = doc.getText();
        String uri = doc.getUri();
        int offset = doc.toOffset(pos);
        if (offset < 0 || offset > text.length()) return null;

        int start = offset;
        while (start > 0 && text.charAt(start - 1) != '"' && text.charAt(start - 1) != '\'' && text.charAt(start - 1) != '\n') {
            start--;
        }
        if (start <= 0 || (text.charAt(start - 1) != '"' && text.charAt(start - 1) != '\'')) return null;

        char openQuote = text.charAt(start - 1);
        int end = offset;
        while (end < text.length() && text.charAt(end) != openQuote && text.charAt(end) != '\n') {
            end++;
        }
        if (end >= text.length() || text.charAt(end) != openQuote) return null;

        String key = text.substring(start, end);
        File docFile = new File(uri);

        String md = JsonSchemaManager.getHoverDocumentation(docFile, uri, key, null);
        if (md == null) {
            md = JsonDocumentationProvider.getPropertyDoc(uri, key);
        }

        if (md != null) {
            LspRange range = doc.toRange(start - 1, end + 1);
            return new Hover(MarkupContent.markdown(md), range);
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // Document Symbols & Outline (LSP 3.17)
    // -------------------------------------------------------------------------

    @Override
    public List<DocumentSymbol> documentSymbol(DocumentSymbolParams params, CancellationToken token) {
        if (params == null || params.textDocument == null) return Collections.emptyList();
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null || doc.getText().trim().isEmpty()) return Collections.emptyList();
        if (token != null && token.isCancelled()) return Collections.emptyList();

        String text = doc.getText();
        File docFile = new File(doc.getUri());
        boolean isJsonc = JsonLinter.isJsoncMode(docFile);
        JsonTokenStream stream = JsonLexer.tokenize(text);
        JsonSyntaxTree tree = JsonParser.parse(stream, text, isJsonc);
        if (tree == null) return Collections.emptyList();

        List<DocumentSymbol> symbols = new ArrayList<>();
        for (int i = 1; i < tree.nodeCount; i++) {
            if (token != null && token.isCancelled()) break;
            if (tree.nodeParent[i] == 0) {
                if (tree.nodeType[i] == JsonSyntaxTree.N_OBJECT) {
                    int ch = tree.nodeChild[i];
                    while (ch > 0 && ch < tree.nodeCount) {
                        DocumentSymbol sym = buildDocumentSymbol(tree, ch, doc);
                        if (sym != null) {
                            symbols.add(sym);
                        }
                        ch = tree.nodeSibling[ch];
                    }
                } else {
                    DocumentSymbol sym = buildDocumentSymbol(tree, i, doc);
                    if (sym != null) {
                        symbols.add(sym);
                    }
                }
            }
        }
        return symbols;
    }

    private DocumentSymbol buildDocumentSymbol(JsonSyntaxTree tree, int node, TextSnapshot doc) {
        if (node <= 0 || node >= tree.nodeCount) return null;
        byte type = tree.nodeType[node];
        String rawName = tree.nodeName[node];
        String name = JsonSchemaManager.cleanKey(rawName);
        SymbolKind kind = SymbolKind.PROPERTY;
        String detail = null;

        switch (type) {
            case JsonSyntaxTree.N_OBJECT:
                name = name.isEmpty() ? "{}" : name;
                kind = SymbolKind.OBJECT;
                break;
            case JsonSyntaxTree.N_ARRAY:
                name = name.isEmpty() ? "[]" : name;
                kind = SymbolKind.ARRAY;
                break;
            case JsonSyntaxTree.N_KEY:
                kind = SymbolKind.PROPERTY;
                int valNode = tree.nodeChild[node];
                if (valNode > 0 && valNode < tree.nodeCount) {
                    byte valType = tree.nodeType[valNode];
                    if (valType == JsonSyntaxTree.N_OBJECT) {
                        kind = SymbolKind.OBJECT;
                    } else if (valType == JsonSyntaxTree.N_ARRAY) {
                        kind = SymbolKind.ARRAY;
                    } else {
                        detail = tree.nodeName[valNode];
                        if (valType == JsonSyntaxTree.N_VALUE_STRING) kind = SymbolKind.STRING;
                        else if (valType == JsonSyntaxTree.N_VALUE_NUMBER) kind = SymbolKind.NUMBER;
                        else if (valType == JsonSyntaxTree.N_VALUE_BOOL) kind = SymbolKind.BOOLEAN;
                        else if (valType == JsonSyntaxTree.N_VALUE_NULL) kind = SymbolKind.NULL;
                    }
                }
                break;
            case JsonSyntaxTree.N_VALUE_STRING:
                kind = SymbolKind.STRING;
                detail = name;
                break;
            case JsonSyntaxTree.N_VALUE_NUMBER:
                kind = SymbolKind.NUMBER;
                detail = name;
                break;
            case JsonSyntaxTree.N_VALUE_BOOL:
                kind = SymbolKind.BOOLEAN;
                detail = name;
                break;
            case JsonSyntaxTree.N_VALUE_NULL:
                kind = SymbolKind.NULL;
                detail = "null";
                break;
            default:
                return null;
        }

        if (name == null || name.isEmpty()) {
            name = "element";
        }

        int len = doc.length();
        int start = Math.max(0, Math.min(tree.nodeStart[node], len));
        int end = Math.max(start, Math.min(tree.nodeEnd[node], len));
        LspRange range = doc.toRange(start, end);
        LspRange selRange = doc.toRange(start, Math.min(start + name.length(), end));

        List<DocumentSymbol> children = new ArrayList<>();
        if (type == JsonSyntaxTree.N_KEY) {
            int valNode = tree.nodeChild[node];
            if (valNode > 0 && valNode < tree.nodeCount) {
                int ch = tree.nodeChild[valNode];
                while (ch > 0 && ch < tree.nodeCount) {
                    DocumentSymbol childSym = buildDocumentSymbol(tree, ch, doc);
                    if (childSym != null) {
                        children.add(childSym);
                    }
                    ch = tree.nodeSibling[ch];
                }
            }
        } else {
            int ch = tree.nodeChild[node];
            while (ch > 0 && ch < tree.nodeCount) {
                DocumentSymbol childSym = buildDocumentSymbol(tree, ch, doc);
                if (childSym != null) {
                    children.add(childSym);
                }
                ch = tree.nodeSibling[ch];
            }
        }

        return new DocumentSymbol(name, detail, kind, null, range, selRange, children);
    }

    // -------------------------------------------------------------------------
    // Formatting (LSP 3.17)
    // -------------------------------------------------------------------------

    @Override
    public List<TextEdit> formatting(DocumentFormattingParams params, CancellationToken token) {
        if (params == null || params.textDocument == null) return Collections.emptyList();
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null || doc.getText().isEmpty()) return Collections.emptyList();
        if (token != null && token.isCancelled()) return Collections.emptyList();

        String text = doc.getText();
        String formatted = new JsonFormatter().format(text);
        if (formatted != null && !text.endsWith("\n") && formatted.endsWith("\n")) {
            formatted = formatted.substring(0, formatted.length() - 1);
        }
        if (formatted == null || formatted.equals(text)) return Collections.emptyList();

        return Collections.singletonList(new TextEdit(doc.toRange(0, text.length()), formatted));
    }

    // -------------------------------------------------------------------------
    // Go to Definition (LSP 3.17)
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

        String value = extractStringValueAtCursor(doc.getText(), doc.toOffset(pos));
        if (value == null || value.isEmpty()) return null;

        if (!value.startsWith("./") && !value.startsWith("../") && !value.startsWith("/")) {
            return null;
        }

        File base = new File(doc.getUri()).getParentFile();
        if (base == null) return null;
        File target = new File(base, value);

        if (target.exists() && target.isFile()) {
            return new LspLocation(target.getAbsolutePath(), new LspRange(0, 0, 0, 0));
        }
        for (String ext : new String[]{".js", ".ts", ".json", ".html", ".css", ".d.ts"}) {
            File withExt = new File(target.getAbsolutePath() + ext);
            if (withExt.exists()) {
                return new LspLocation(withExt.getAbsolutePath(), new LspRange(0, 0, 0, 0));
            }
        }
        return null;
    }

    private static String extractStringValueAtCursor(String text, int offset) {
        if (text == null || offset < 0 || offset >= text.length()) return null;
        int start = offset - 1;
        while (start >= 0 && text.charAt(start) != '"' && text.charAt(start) != '\'' && text.charAt(start) != '\n') {
            start--;
        }
        if (start < 0 || (text.charAt(start) != '"' && text.charAt(start) != '\'')) return null;

        char quote = text.charAt(start);
        int end = offset;
        while (end < text.length() && text.charAt(end) != quote && text.charAt(end) != '\n') {
            end++;
        }
        if (end >= text.length() || text.charAt(end) != quote) return null;
        return text.substring(start + 1, end);
    }
}
