package com.cocode.vcode.ide.core.lsp.servers;

import android.content.Context;

import com.cocode.vcode.ide.core.autocomplete.ProjectSymbolIndex;
import com.cocode.vcode.ide.core.autocomplete.types.TypeDefinitionIndexer;
import com.cocode.vcode.ide.core.diagnostic.DiagnosticEngine;
import com.cocode.vcode.ide.core.diagnostic.ProblemCode;
import com.cocode.vcode.ide.core.diagnostic.util.TokenStream;
import com.cocode.vcode.ide.core.editor.indent.BracketMatcher;
import com.cocode.vcode.ide.core.language.js.CompletionRequestContext;
import com.cocode.vcode.ide.core.language.js.JsExportTable;
import com.cocode.vcode.ide.core.language.js.JsLexer;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.JsTypeInference;
import com.cocode.vcode.ide.core.language.js.ScopeTree;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.language.treesitter.NativeTreeSitterBridge;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterDiagnosticProvider;
import com.cocode.vcode.ide.core.language.ts.TsAutoCompleteEngine;
import com.cocode.vcode.ide.core.language.ts.TsFormatter;
import com.cocode.vcode.ide.core.language.ts.TsLinter;
import com.cocode.vcode.ide.core.language.ts.TsParser;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.LspServer;
import com.cocode.vcode.ide.core.lsp.ModuleResolver;
import com.cocode.vcode.ide.core.lsp.ProjectIndex;
import com.cocode.vcode.ide.core.lsp.ServerCapabilities;
import com.cocode.vcode.ide.core.lsp.SymbolExtractor;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService;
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
import com.cocode.vcode.ide.core.lsp.model.DocumentHighlight;
import com.cocode.vcode.ide.core.lsp.model.DocumentHighlightParams;
import com.cocode.vcode.ide.core.lsp.model.DocumentSymbol;
import com.cocode.vcode.ide.core.lsp.model.DocumentSymbolParams;
import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
import com.cocode.vcode.ide.core.lsp.model.FoldingRangeParams;
import com.cocode.vcode.ide.core.lsp.model.Hover;
import com.cocode.vcode.ide.core.lsp.model.HoverParams;
import com.cocode.vcode.ide.core.lsp.model.InitializeParams;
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
import com.cocode.vcode.ide.core.lsp.model.TypeDefinitionParams;
import com.cocode.vcode.ide.core.lsp.model.VersionedTextDocumentIdentifier;
import com.cocode.vcode.ide.core.lsp.model.WorkspaceEdit;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.utils.FileUtils;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * In-process Language Server for TypeScript and TSX files implementing LSP 3.17 capabilities.
 */
public final class TsLspServer implements LspServer {

    private static final ServerCapabilities CAPABILITIES = new ServerCapabilities.Builder()
            .setHoverProvider(true)
            .setCompletionProvider(true)
            .setDefinitionProvider(true)
            .setTypeDefinitionProvider(true)
            .setReferencesProvider(true)
            .setDocumentHighlightProvider(true)
            .setDocumentSymbolProvider(true)
            .setCodeActionProvider(true)
            .setFormattingProvider(true)
            .setRangeFormattingProvider(false)
            .setFoldingRangeProvider(true)
            .setSignatureHelpProvider(true)
            .setSemanticTokensProvider(true)
            .setRenameProvider(true)
            .build();

    private final TsAutoCompleteEngine autoCompleteEngine;
    private final ConcurrentHashMap<String, TextSnapshot> openDocs = new ConcurrentHashMap<>();
    private final JsLspServer jsLspServer;
    private volatile boolean ready = false;
    private ProjectIndex projectIndex;

    public TsLspServer(Context context) {
        this.autoCompleteEngine = new TsAutoCompleteEngine(context);
        this.jsLspServer = new JsLspServer(context);
    }

    public TsLspServer() {
        this(null);
    }

    // -------------------------------------------------------------------------
    // Lifecycle & Capabilities
    // -------------------------------------------------------------------------

    @Override
    public void initialize(ProjectIndex index) {
        this.projectIndex = index;
        jsLspServer.initialize(index);
        ready = true;
    }

    @Override
    public void initialize(InitializeParams params) {
        ready = true;
        jsLspServer.initialize(params);
    }

    @Override
    public void shutdown() {
        openDocs.clear();
        jsLspServer.shutdown();
        ready = false;
    }

    @Override
    public boolean isReady() {
        return ready;
    }

    @Override
    public String getLanguageId() {
        return "typescript";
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
        if (document == null || document.uri == null) return;
        TextSnapshot doc = new TextSnapshot(document.uri, document.version, "typescript", document.text);
        openDocs.put(document.uri, doc);
        WorkspaceIndexService wis = WorkspaceIndexService.getInstance();
        if (wis != null) {
            wis.updateDocument(doc);
        }
    }

    @Override
    public void didChange(VersionedTextDocumentIdentifier document, List<TextDocumentContentChangeEvent> changes) {
        if (document == null || document.uri == null || changes == null) return;
        TextSnapshot existing = getDocument(document.uri);
        String currentText = existing != null ? existing.getText() : "";

        for (TextDocumentContentChangeEvent change : changes) {
            if (change.range != null && existing != null) {
                int startOff = existing.toOffset(change.range.start);
                int endOff = existing.toOffset(change.range.end);
                if (startOff >= 0 && endOff >= startOff && endOff <= currentText.length()) {
                    currentText = currentText.substring(0, startOff)
                            + (change.text != null ? change.text : "")
                            + currentText.substring(endOff);
                } else {
                    currentText = change.text != null ? change.text : "";
                }
            } else {
                currentText = change.text != null ? change.text : "";
            }
        }

        TextSnapshot updated = new TextSnapshot(document.uri, document.version, "typescript", currentText);
        openDocs.put(document.uri, updated);
        WorkspaceIndexService wis = WorkspaceIndexService.getInstance();
        if (wis != null) {
            wis.updateDocumentSnapshot(document.uri, updated.getText(), "typescript");
        }
    }

    @Override
    public void didSave(TextDocumentIdentifier document) {
        if (document == null || document.uri == null) return;
        TextSnapshot doc = getDocument(document.uri);
        if (doc != null) {
            WorkspaceIndexService wis = WorkspaceIndexService.getInstance();
            if (wis != null) {
                wis.updateDocument(doc);
            }
        }
    }

    @Override
    public void didClose(TextDocumentIdentifier document) {
        if (document == null || document.uri == null) return;
        openDocs.remove(document.uri);
    }

    private TextSnapshot getDocument(String uri) {
        if (uri == null) return null;
        TextSnapshot doc = DocumentStore.getInstance().getSnapshot(uri);
        if (doc != null) return doc;
        doc = openDocs.get(uri);
        if (doc != null) return doc;
        if (projectIndex != null) {
            doc = projectIndex.getDocument(uri);
            if (doc != null) return doc;
        }
        WorkspaceIndexService wis = WorkspaceIndexService.getInstance();
        if (wis != null) {
            doc = wis.getDocument(uri);
            if (doc != null) return doc;
        }
        try {
            File f = new File(uri.startsWith("file://") ? uri.substring(7) : uri);
            if (f.exists() && f.isFile()) {
                String text = FileUtils.readFile(f);
                if (text != null) {
                    return new TextSnapshot(uri, 1, "typescript", text);
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // Completions
    // -------------------------------------------------------------------------

    @Override
    public List<CompletionItem> completion(CompletionParams params, CancellationToken token) {
        if (params == null || params.textDocument == null || params.position == null) return Collections.emptyList();
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null) return Collections.emptyList();
        return completionInternal(doc, params.position, token);
    }

    @Override
    public List<CompletionItem> completion(TextSnapshot doc, LspPosition pos) {
        if (doc == null) return Collections.emptyList();
        return completionInternal(doc, pos, null);
    }

    private List<CompletionItem> completionInternal(TextSnapshot doc, LspPosition pos, CancellationToken token) {
        String text = doc.getText();
        if (token != null && token.isCancelled()) return Collections.emptyList();

        int offset = pos != null ? doc.toOffset(pos) : text.length();
        if (offset < 0) offset = text.length();

        autoCompleteEngine.setCurrentFile(new File(doc.getUri()));
        CompletionRequestContext reqCtx = new CompletionRequestContext.Builder()
                .normalizedUri(doc.getUri())
                .docVersion(doc.getVersion())
                .currentFile(new File(doc.getUri()))
                .build();
        List<CompletionItem> rawItems = autoCompleteEngine.getSuggestions(text, offset, reqCtx);
        if (rawItems == null || rawItems.isEmpty()) return Collections.emptyList();

        List<CompletionItem> result = new ArrayList<>(rawItems.size());
        for (CompletionItem item : rawItems) {
            if (token != null && token.isCancelled()) break;
            if (item == null) continue;
            result.add(item.withResolvedTextEdit(doc, offset, CompletionItem.mapKind(item.getType()), null, null));
        }
        return result;
    }

    // -------------------------------------------------------------------------
    // Diagnostics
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
        if (doc == null) return Collections.emptyList();
        String text = doc.getText();
        if (text.trim().isEmpty()) return Collections.emptyList();
        try {
            File file = new File(doc.getUri());
            List<Problem> problems = new ArrayList<>();
            if (NativeTreeSitterBridge.isAvailable()) {
                try (CstLease lease = LanguageServiceFacade.getInstance()
                        .acquireCstLease(doc.getUri(), doc, null)) {
                    List<Problem> cstProblems = TreeSitterDiagnosticProvider.getProblems(file, lease, text);
                    if (cstProblems != null && !cstProblems.isEmpty()) {
                        problems.addAll(cstProblems);
                    }
                } catch (Throwable ignored) {
                }
            }
            if (problems.isEmpty()) {
                problems.addAll(BracketMatcher.findMismatches(file, text));
            }
            List<Problem> tsProblems = TsLinter.analyze(file, text, ProjectIndex.getInstance());
            if (tsProblems != null) problems.addAll(tsProblems);
            List<Problem> raw = DiagnosticEngine.deduplicateAndSort(file, problems);
            if (raw == null || raw.isEmpty()) return Collections.emptyList();

            List<Diagnostic> result = new ArrayList<>(raw.size());
            for (Problem p : raw) {
                int line = Math.max(0, p.getLine() - 1);
                int col = Math.max(0, p.getColumn() - 1);
                int len = Math.max(1, p.getLength());
                LspRange range = new LspRange(new LspPosition(line, col), new LspPosition(line, col + len));
                DiagnosticSeverity sev = mapSeverity(p.getSeverity());
                String diagCode = p.getCode() != null ? p.getCode() : "";
                result.add(new Diagnostic(range, sev, diagCode, "ts", p.getMessage()));
            }
            return result;
        } catch (Throwable t) {
            return Collections.emptyList();
        }
    }

    // -------------------------------------------------------------------------
    // Navigation: Definition (Values) vs TypeDefinition (Interfaces & Types)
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

        if (tree != null) {
            for (int i = 1; i < tree.nodeCount; i++) {
                if (tree.nodeType[i] == JsSyntaxTree.N_IMPORT) {
                    if (offset >= tree.nodeStart[i] && offset <= tree.nodeEnd[i]) {
                        LspLocation jsDef = jsLspServer.definition(doc, pos);
                        if (jsDef != null) return jsDef;
                        String importPath = tree.nodeName[i];
                        if (importPath != null && !importPath.isEmpty()) {
                            LspLocation resolved = ModuleResolver.resolveModulePath(uri, importPath);
                            if (resolved != null) return resolved;
                        }
                    }
                }
            }
        }

        String word = extractWord(text, offset);
        if (word.isEmpty()) return null;

        if (tree != null) {
            for (int i = 1; i < tree.nodeCount; i++) {
                int t = tree.nodeType[i];
                if ((t == JsSyntaxTree.N_CLASS_DECL || t == JsSyntaxTree.N_FUNC_DECL || t == JsSyntaxTree.N_VAR_DECL)
                        && word.equals(tree.nodeName[i])) {
                    if (tree.nodeParent[i] > 0 && tree.nodeType[tree.nodeParent[i]] == JsSyntaxTree.N_IMPORT) {
                        String modPath = tree.nodeName[tree.nodeParent[i]];
                        String expName = word;
                        String typeAnn = tree.nodeTypeAnn != null ? tree.nodeTypeAnn[i] : null;
                        if (typeAnn != null && typeAnn.startsWith("@IMPORT:")) {
                            int colon = typeAnn.indexOf(':', 8);
                            if (colon != -1) {
                                modPath = typeAnn.substring(8, colon);
                                expName = typeAnn.substring(colon + 1);
                            }
                        }
                        LspLocation crossLoc = jsLspServer.resolveImportedSymbolDefinition(uri, modPath, expName);
                        if (crossLoc != null) return crossLoc;
                    }
                    LspPosition p = doc.toPosition(tree.nodeStart[i]);
                    return new LspLocation(uri, new LspRange(p, new LspPosition(p.line, p.character + word.length())));
                }
            }
        }

        List<LspLocation> defs = ProjectIndex.getInstance().findDefinitions(word);
        return !defs.isEmpty() ? defs.get(0) : null;
    }

    @Override
    public List<LspLocation> typeDefinition(TypeDefinitionParams params, CancellationToken token) {
        if (params == null || params.textDocument == null || params.position == null) return Collections.emptyList();
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null) return Collections.emptyList();
        if (token != null && token.isCancelled()) return Collections.emptyList();

        String text = doc.getText();
        String uri = doc.getUri();
        int offset = doc.toOffset(params.position);
        if (offset < 0 || offset > text.length()) return Collections.emptyList();

        JsSyntaxTree tree = getOrComputeSyntaxTree(doc, token);
        String targetType = null;

        if (tree != null) {
            for (int i = 1; i < tree.nodeCount; i++) {
                if (offset >= tree.nodeStart[i] && offset <= tree.nodeEnd[i]) {
                    int t = tree.nodeType[i];
                    if (t == JsSyntaxTree.N_VAR_DECL || t == JsSyntaxTree.N_PARAM || t == JsSyntaxTree.N_PROPERTY) {
                        String ann = tree.nodeTypeAnn[i];
                        if (ann != null && !ann.isEmpty()) {
                            targetType = extractBaseTypeName(ann);
                            break;
                        }
                    }
                }
            }
        }

        if (targetType == null || targetType.isEmpty()) {
            targetType = extractWord(text, offset);
        }

        if (targetType == null || targetType.isEmpty()) return Collections.emptyList();

        if (tree != null) {
            int node = TsParser.findInterfaceOrType(tree, targetType);
            if (node > 0) {
                LspPosition p = doc.toPosition(tree.nodeStart[node]);
                return Collections.singletonList(new LspLocation(
                        uri, new LspRange(p, new LspPosition(p.line, p.character + targetType.length()))));
            }
        }

        List<LspLocation> defs = ProjectIndex.getInstance().findDefinitions(targetType);
        if (!defs.isEmpty()) {
            for (LspLocation loc : defs) {
                if (loc.uri != null && (loc.uri.endsWith(".d.ts") || loc.uri.endsWith(".ts") || loc.uri.endsWith(".tsx"))) {
                    return Collections.singletonList(loc);
                }
            }
            return Collections.singletonList(defs.get(0));
        }

        String rootPath = ProjectIndex.getInstance().getProjectRoot();
        File projectRoot = rootPath != null ? new File(rootPath) : null;
        if (projectRoot != null) {
            File dts = TypeDefinitionIndexer.resolveTypeDefinitionFile(projectRoot, targetType);
            if (dts != null && dts.exists()) {
                return Collections.singletonList(new LspLocation(
                        "file://" + dts.getAbsolutePath(),
                        new LspRange(new LspPosition(0, 0), new LspPosition(0, 0))));
            }
        }

        return Collections.emptyList();
    }

    private static String extractBaseTypeName(String rawAnn) {
        if (rawAnn == null) return "";
        String s = rawAnn.trim();
        int angle = s.indexOf('<');
        if (angle >= 0) s = s.substring(0, angle).trim();
        int arr = s.indexOf('[');
        if (arr >= 0) s = s.substring(0, arr).trim();
        return s;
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

        List<CodeAction> actions = new ArrayList<>();
        JsSyntaxTree tree = getOrComputeSyntaxTree(doc, token);

        if (params.context != null && params.context.diagnostics != null) {
            for (Diagnostic diag : params.context.diagnostics) {
                if (token != null && token.isCancelled()) break;
                String code = diag.code != null ? diag.code : "";
                String msg = diag.message != null ? diag.message : "";

                if (ProblemCode.TS_INTERFACE_NOT_IMPLEMENTED.name().equals(code) || msg.contains("incorrectly implements interface")) {
                    CodeAction ca = createImplementInterfaceAction(doc, tree, diag);
                    if (ca != null) actions.add(ca);
                }

                if (ProblemCode.TS_MISSING_PROPERTIES.name().equals(code) || msg.contains("missing required property")) {
                    CodeAction ca = createAddMissingPropertiesAction(doc, diag);
                    if (ca != null) actions.add(ca);
                }

                if (ProblemCode.TS_EXPLICIT_ANY.name().equals(code) && msg.contains("'as any'")) {
                    TextEdit edit = new TextEdit(diag.range, "as unknown");
                    WorkspaceEdit wsEdit = new WorkspaceEdit(Collections.singletonMap(doc.getUri(), Collections.singletonList(edit)));
                    actions.add(new CodeAction(
                            "Replace 'as any' with 'as unknown'",
                            CodeActionKind.QUICKFIX,
                            Collections.singletonList(diag),
                            true,
                            wsEdit,
                            null,
                            null
                    ));
                }
            }
        }

        return actions;
    }

    private CodeAction createImplementInterfaceAction(TextSnapshot doc, JsSyntaxTree tree, Diagnostic diag) {
        if (doc == null || tree == null || diag == null) return null;
        String msg = diag.message != null ? diag.message : "";

        Pattern p = Pattern.compile("Class '([^']+)' incorrectly implements interface '([^']+)'. Missing method: '([^']+)'");
        Matcher m = p.matcher(msg);
        if (!m.find()) return null;

        String className = m.group(1);
        String ifaceName = m.group(2);
        String missingMethod = m.group(3);
        if (className == null || missingMethod == null) return null;

        int classNode = -1;
        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == JsSyntaxTree.N_CLASS_DECL && className.equals(tree.nodeName[i])) {
                classNode = i;
                break;
            }
        }
        if (classNode <= 0) return null;

        String text = doc.getText();
        int classEnd = tree.nodeEnd[classNode];
        int closeBraceIdx = -1;
        for (int idx = classEnd - 1; idx >= tree.nodeStart[classNode]; idx--) {
            if (text.charAt(idx) == '}') {
                closeBraceIdx = idx;
                break;
            }
        }
        if (closeBraceIdx == -1) return null;

        String stub = "\n    " + missingMethod + "(): void {\n        throw new Error(\"Method not implemented.\");\n    }\n";
        LspPosition insertPos = doc.toPosition(closeBraceIdx);
        TextEdit edit = new TextEdit(new LspRange(insertPos, insertPos), stub);
        WorkspaceEdit wsEdit = new WorkspaceEdit(Collections.singletonMap(doc.getUri(), Collections.singletonList(edit)));

        return new CodeAction(
                "Implement missing method '" + missingMethod + "()' of interface '" + ifaceName + "'",
                CodeActionKind.QUICKFIX,
                Collections.singletonList(diag),
                true,
                wsEdit,
                null,
                null
        );
    }

    private CodeAction createAddMissingPropertiesAction(TextSnapshot doc, Diagnostic diag) {
        if (doc == null || diag == null) return null;
        String msg = diag.message != null ? diag.message : "";

        Pattern p = Pattern.compile("missing required property '([^']+)'");
        Matcher m = p.matcher(msg);
        if (!m.find()) return null;
        String propName = m.group(1);

        String text = doc.getText();
        int offset = doc.toOffset(diag.range.start);
        int braceIdx = text.indexOf('{', offset);
        if (braceIdx == -1) return null;

        String stub = "\n    " + propName + ": \"\",";
        LspPosition insertPos = doc.toPosition(braceIdx + 1);
        TextEdit edit = new TextEdit(new LspRange(insertPos, insertPos), stub);
        WorkspaceEdit wsEdit = new WorkspaceEdit(Collections.singletonMap(doc.getUri(), Collections.singletonList(edit)));

        return new CodeAction(
                "Add missing required property '" + propName + "'",
                CodeActionKind.QUICKFIX,
                Collections.singletonList(diag),
                true,
                wsEdit,
                null,
                null
        );
    }

    // -------------------------------------------------------------------------
    // Document Symbols & Outline
    // -------------------------------------------------------------------------

    @Override
    public List<DocumentSymbol> documentSymbol(DocumentSymbolParams params, CancellationToken token) {
        if (params == null || params.textDocument == null) return Collections.emptyList();
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null || doc.getText().isEmpty()) return Collections.emptyList();
        if (token != null && token.isCancelled()) return Collections.emptyList();

        JsSyntaxTree tree = getOrComputeSyntaxTree(doc, token);
        if (tree == null) return Collections.emptyList();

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
            case JsSyntaxTree.N_INTERFACE:
                kind = SymbolKind.INTERFACE;
                detail = tree.nodeTypeAnn != null ? tree.nodeTypeAnn[node] : null;
                break;
            case JsSyntaxTree.N_TYPE_ALIAS:
                kind = SymbolKind.TYPE_PARAMETER;
                detail = tree.nodeTypeAnn != null ? tree.nodeTypeAnn[node] : null;
                break;
            case JsSyntaxTree.N_ENUM:
                kind = SymbolKind.ENUM;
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
                detail = tree.nodeTypeAnn != null ? tree.nodeTypeAnn[node] : null;
                break;
            case JsSyntaxTree.N_VAR_DECL:
                kind = SymbolKind.VARIABLE;
                detail = tree.nodeTypeAnn != null ? tree.nodeTypeAnn[node] : null;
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
            int end = start;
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
            } else if (t == TokenStream.TK_OPERATOR) {
                typeIdx = 20; // operator
            } else if (t == TokenStream.TK_IDENTIFIER) {
                typeIdx = 7; // variable
                if (tree != null) {
                    for (int k = 1; k < tree.nodeCount; k++) {
                        if (tree.nodeStart[k] == start) {
                            int nType = tree.nodeType[k];
                            if (nType == JsSyntaxTree.N_CLASS_DECL) {
                                typeIdx = 1; // class
                                modMask = 1;
                            } else if (nType == JsSyntaxTree.N_INTERFACE) {
                                typeIdx = 3; // interface
                                modMask = 1;
                            } else if (nType == JsSyntaxTree.N_TYPE_ALIAS) {
                                typeIdx = 0; // type
                                modMask = 1;
                            } else if (nType == JsSyntaxTree.N_ENUM) {
                                typeIdx = 2; // enum
                                modMask = 1;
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
                            } else if (nType == JsSyntaxTree.N_TYPE_REF) {
                                typeIdx = 0; // type reference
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
        if (doc == null || doc.getText().isEmpty()) return Collections.emptyList();
        if (token != null && token.isCancelled()) return Collections.emptyList();

        String text = doc.getText();
        String formatted = new TsFormatter().format(text);
        if (formatted != null && !text.endsWith("\n") && formatted.endsWith("\n")) {
            formatted = formatted.substring(0, formatted.length() - 1);
        }
        if (formatted == null || formatted.equals(text)) return Collections.emptyList();

        return Collections.singletonList(new TextEdit(doc.toRange(0, text.length()), formatted));
    }

    // -------------------------------------------------------------------------
    // Rich Type Hover Documentation & Signature Help
    // -------------------------------------------------------------------------

    @Override
    public Hover hover(HoverParams params, CancellationToken token) {
        if (params == null || params.textDocument == null || params.position == null) return null;
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null) return null;
        if (token != null && token.isCancelled()) return null;

        return hoverInternal(doc, params.position, token);
    }

    @Override
    public Hover hover(TextSnapshot doc, LspPosition pos) {
        return hoverInternal(doc, pos, null);
    }

    private Hover hoverInternal(TextSnapshot doc, LspPosition pos, CancellationToken token) {
        if (doc == null || pos == null) return null;
        String text = doc.getText();
        int offset = doc.toOffset(pos);
        if (offset < 0 || offset > text.length()) return null;

        JsSyntaxTree tree = getOrComputeSyntaxTree(doc, token);
        if (tree != null) {
            for (int i = 1; i < tree.nodeCount; i++) {
                if (offset >= tree.nodeStart[i] && offset <= tree.nodeEnd[i]) {
                    int t = tree.nodeType[i];
                    String name = tree.nodeName[i];
                    if (t == JsSyntaxTree.N_INTERFACE || t == JsSyntaxTree.N_TYPE_ALIAS || t == JsSyntaxTree.N_ENUM) {
                        String snippet = TsParser.extractTypeSnippet(text, tree, i);
                        if (snippet != null) {
                            return new Hover(
                                    MarkupContent.markdown("```typescript\n" + snippet + "\n```"),
                                    toModelRange(doc, tree.nodeStart[i], tree.nodeEnd[i]));
                        }
                    } else if (t == JsSyntaxTree.N_VAR_DECL || t == JsSyntaxTree.N_PARAM) {
                        String ann = tree.nodeTypeAnn[i];
                        if (ann != null && !ann.isEmpty() && name != null) {
                            String displayType = JsTypeInference.toDisplayType(ann);
                            return new Hover(
                                    MarkupContent.markdown("```typescript\n(variable) " + name + ": " + displayType + "\n```"),
                                    toModelRange(doc, tree.nodeStart[i], tree.nodeEnd[i]));
                        }
                    }
                }
            }
        }

        String word = extractWord(text, offset);
        if (!word.isEmpty()) {
            ProjectSymbolIndex psi = ProjectIndex.getInstance() != null ? ProjectSymbolIndex.getInstance() : null;
            if (psi != null) {
                Map<String, List<CompletionItem>> depExports = psi.getDependencyExports();
                for (Map.Entry<String, List<CompletionItem>> entry : depExports.entrySet()) {
                    for (CompletionItem ci : entry.getValue()) {
                        if (word.equals(ci.getLabel())) {
                            String sig = ci.getDetail() != null ? ci.getDetail() : word;
                            String md = "```typescript\n(" + entry.getKey() + " declaration) " + word + ": " + sig + "\n```";
                            return new Hover(MarkupContent.markdown(md), null);
                        }
                    }
                }
            }
        }

        return jsLspServer.hover(doc, pos);
    }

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
    // References & Rename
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
        String word = extractWord(text, Math.max(offset, 0));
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
        ProjectIndex pIndex = projectIndex != null ? projectIndex : ProjectIndex.getInstance();
        List<LspLocation> defs = pIndex.findDefinitions(trimmed);

        final int MAX_REFS = 100;
        for (String uri : pIndex.getAllUris()) {
            if (result.size() >= MAX_REFS) break;
            TextSnapshot d = pIndex.getDocument(uri);
            if (d == null) continue;
            String dText = d.getText();

            if (uri.endsWith(".js") || uri.endsWith(".ts") || uri.endsWith(".jsx") || uri.endsWith(".tsx")) {
                TokenStream ts = JsLexer.tokenize(dText);
                int tLen = trimmed.length();
                for (int i = 0; i < ts.length && result.size() < MAX_REFS; ) {
                    if (ts.types[i] == TokenStream.TK_IDENTIFIER) {
                        int start = ts.tokenStart[i];
                        int end = start;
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
                            for (LspLocation def : defs) {
                                if (def.uri.equals(uri) && def.range.start.line == range.start.line && def.range.start.character == range.start.character) {
                                    isDef = true;
                                    break;
                                }
                            }
                            if (!isDef) {
                                result.add(loc);
                            }
                        }
                        i = end;
                    } else {
                        i++;
                    }
                }
            }
        }
        return result;
    }

    @Override
    public WorkspaceEdit rename(RenameParams params, CancellationToken token) {
        if (params == null || params.textDocument == null || params.position == null || params.newName == null) return null;
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null) return null;
        if (token != null && token.isCancelled()) return null;

        return JsSymbolRenamer.renameWorkspace(doc, params.position, params.newName);
    }

    @Override
    public List<LspLocation> rename(TextSnapshot doc, LspPosition pos) {
        return JsSymbolRenamer.rename(doc, pos);
    }

    private JsSyntaxTree getOrComputeSyntaxTree(TextSnapshot doc, CancellationToken token) {
        if (doc == null) return null;
        JsSyntaxTree tree = null;
        TextSnapshot snapshot = LanguageServiceFacade.getInstance().resolveSnapshot(doc.getUri());
        if (snapshot != null) {
            try (CstLease lease = LanguageServiceFacade.getInstance().acquireCstLease(doc.getUri(), snapshot, token)) {
                if (lease != null && !lease.isClosed()) {
                    tree = lease.getJsSyntaxTree();
                }
            }
        }
        if (tree == null) {
            tree = TsParser.parseFull(doc.getText());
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

    @Override
    public LspRange prepareRename(PrepareRenameParams params, CancellationToken token) {
        if (params == null || params.textDocument == null || params.position == null) return null;
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null) return null;

        String text = doc.getText();
        int offset = doc.toOffset(params.position);
        String word = extractWord(text, offset);
        if (word.isEmpty()) return null;

        int wordStart = offset;
        while (wordStart > 0 && isWordChar(text.charAt(wordStart - 1))) wordStart--;
        return doc.toRange(wordStart, wordStart + word.length());
    }

    @Override
    public List<DocumentHighlight> documentHighlight(DocumentHighlightParams params, CancellationToken token) {
        if (params == null || params.textDocument == null || params.position == null) return Collections.emptyList();
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null) return Collections.emptyList();
        String text = doc.getText();
        int offset = doc.toOffset(params.position);
        String word = extractWord(text, offset);
        if (word.isEmpty()) return Collections.emptyList();

        List<DocumentHighlight> highlights = new ArrayList<>();
        int idx = text.indexOf(word);
        while (idx >= 0) {
            boolean leftOk = (idx == 0) || !isWordChar(text.charAt(idx - 1));
            boolean rightOk = (idx + word.length() >= text.length()) || !isWordChar(text.charAt(idx + word.length()));
            if (leftOk && rightOk) {
                highlights.add(new DocumentHighlight(doc.toRange(idx, idx + word.length())));
            }
            idx = text.indexOf(word, idx + 1);
        }
        return highlights;
    }

    @Override
    public List<FoldingRange> foldingRange(FoldingRangeParams params, CancellationToken token) {
        return jsLspServer.foldingRange(params, token);
    }

    // -------------------------------------------------------------------------
    // Utilities
    // -------------------------------------------------------------------------

    private static LspRange toModelRange(TextSnapshot doc, int startOffset, int endOffset) {
        int len = doc.getText().length();
        int s = Math.max(0, Math.min(startOffset, len));
        int e = Math.max(s, Math.min(endOffset, len));
        return doc.toRange(s, e);
    }

    private static String extractWord(String text, int offset) {
        if (text == null || offset < 0 || offset > text.length()) return "";
        int start = Math.min(offset, text.length() - 1);
        while (start > 0 && isWordChar(text.charAt(start - 1))) start--;
        int end = offset;
        while (end < text.length() && isWordChar(text.charAt(end))) end++;
        return start < end ? text.substring(start, end) : "";
    }

    private static boolean isWordChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    private static DiagnosticSeverity mapSeverity(Problem.Severity severity) {
        if (severity == null) return DiagnosticSeverity.INFORMATION;
        switch (severity) {
            case ERROR: return DiagnosticSeverity.ERROR;
            case WARNING: return DiagnosticSeverity.WARNING;
            case INFO:
            default:
                return DiagnosticSeverity.INFORMATION;
        }
    }
}
