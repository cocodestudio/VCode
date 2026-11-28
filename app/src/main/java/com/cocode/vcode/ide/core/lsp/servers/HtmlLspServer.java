package com.cocode.vcode.ide.core.lsp.servers;

import android.content.Context;

import com.cocode.vcode.ide.core.diagnostic.DiagnosticEngine;
import com.cocode.vcode.ide.core.diagnostic.util.KnownElements;
import com.cocode.vcode.ide.core.language.ParseResult;
import com.cocode.vcode.ide.core.language.html.HtmlAutoCompleteEngine;
import com.cocode.vcode.ide.core.language.html.HtmlDocumentationProvider;
import com.cocode.vcode.ide.core.language.html.HtmlFormatter;
import com.cocode.vcode.ide.core.language.html.HtmlLexer;
import com.cocode.vcode.ide.core.language.html.HtmlLinter;
import com.cocode.vcode.ide.core.language.html.HtmlParser;
import com.cocode.vcode.ide.core.language.html.HtmlSyntaxTree;
import com.cocode.vcode.ide.core.language.html.HtmlTokenStream;
import com.cocode.vcode.ide.core.language.js.CompletionRequestContext;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.language.treesitter.EmbeddedSubTree;
import com.cocode.vcode.ide.core.language.treesitter.NativeTreeSitterBridge;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterDiagnosticProvider;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.LspServer;
import com.cocode.vcode.ide.core.lsp.ProjectIndex;
import com.cocode.vcode.ide.core.lsp.ServerCapabilities;
import com.cocode.vcode.ide.core.lsp.SymbolEntry;
import com.cocode.vcode.ide.core.lsp.SymbolExtractor;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService;
import com.cocode.vcode.ide.core.lsp.model.CodeAction;
import com.cocode.vcode.ide.core.lsp.model.CodeActionKind;
import com.cocode.vcode.ide.core.lsp.model.CodeActionParams;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.CompletionParams;
import com.cocode.vcode.ide.core.lsp.model.DefinitionParams;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DocumentDiagnosticParams;
import com.cocode.vcode.ide.core.lsp.model.DocumentFormattingParams;
import com.cocode.vcode.ide.core.lsp.model.DocumentSymbol;
import com.cocode.vcode.ide.core.lsp.model.DocumentSymbolParams;
import com.cocode.vcode.ide.core.lsp.model.Hover;
import com.cocode.vcode.ide.core.lsp.model.HoverParams;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.model.ReferenceParams;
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
import com.cocode.vcode.ide.utils.FileUtils;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-process Language Server for HTML files implementing full LSP 3.17 capabilities,
 * including virtual document projection for embedded {@code <style>} and {@code <script>} blocks.
 */
public final class HtmlLspServer implements LspServer {

    private static final ServerCapabilities CAPABILITIES = new ServerCapabilities.Builder()
            .setHoverProvider(true)
            .setCompletionProvider(true)
            .setDefinitionProvider(true)
            .setReferencesProvider(true)
            .setDocumentHighlightProvider(true)
            .setDocumentSymbolProvider(true)
            .setCodeActionProvider(true)
            .setFormattingProvider(true)
            .setRangeFormattingProvider(false)
            .setFoldingRangeProvider(false)
            .setSignatureHelpProvider(true)
            .setSemanticTokensProvider(false)
            .setColorProvider(false)
            .build();

    private final HtmlAutoCompleteEngine completeEngine;
    private final CssLspServer cssServer;
    private final JsLspServer jsServer;
    private final ConcurrentHashMap<String, TextSnapshot> openDocs = new ConcurrentHashMap<>();
    private volatile boolean ready = false;
    private ProjectIndex projectIndex;

    public HtmlLspServer(Context context) {
        this.completeEngine = new HtmlAutoCompleteEngine(context);
        this.cssServer = new CssLspServer(context);
        this.jsServer = new JsLspServer(context);
    }

    public HtmlLspServer() {
        this(null);
    }

    // -------------------------------------------------------------------------
    // Lifecycle & Capabilities
    // -------------------------------------------------------------------------

    @Override
    public void initialize(ProjectIndex index) {
        this.projectIndex = index;
        if (cssServer != null) cssServer.initialize(index);
        if (jsServer != null) jsServer.initialize(index);
        ready = true;
    }

    @Override
    public void shutdown() {
        openDocs.clear();
        if (cssServer != null) cssServer.shutdown();
        if (jsServer != null) jsServer.shutdown();
        ready = false;
    }

    @Override
    public boolean isReady() {
        return ready;
    }

    @Override
    public String getLanguageId() {
        return "html";
    }

    @Override
    public String getTriggerCharacters() {
        return "<'/\"!=:@-.*+^#&";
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
        String langId = document.languageId != null ? document.languageId : "html";
        TextSnapshot doc = new TextSnapshot(document.uri, document.version, langId, document.text);
        openDocs.put(document.uri, doc);
        WorkspaceIndexService wis = WorkspaceIndexService.getInstance();
        if (wis != null) {
            wis.updateDocument(doc);
        }
    }

    @Override
    public void didChange(VersionedTextDocumentIdentifier document, List<TextDocumentContentChangeEvent> contentChanges) {
        if (document == null || document.uri == null || contentChanges == null) return;
        TextSnapshot existing = DocumentStore.getInstance().getSnapshot(document.uri);
        if (existing != null) {
            openDocs.put(document.uri, existing);
            WorkspaceIndexService wis = WorkspaceIndexService.getInstance();
            if (wis != null) {
                wis.updateDocument(existing);
            }
            return;
        }

        TextSnapshot prev = openDocs.get(document.uri);
        String currentText = prev != null ? prev.getText() : "";

        for (TextDocumentContentChangeEvent change : contentChanges) {
            if (change.range == null) {
                currentText = change.text;
            } else if (prev != null) {
                int startOffset = prev.toOffset(change.range.start);
                int endOffset = prev.toOffset(change.range.end);
                if (startOffset >= 0 && endOffset >= startOffset && endOffset <= currentText.length()) {
                    currentText = currentText.substring(0, startOffset) + change.text + currentText.substring(endOffset);
                } else {
                    currentText = change.text;
                }
            } else {
                currentText = change.text;
            }
        }

        TextSnapshot updated = new TextSnapshot(document.uri, document.version, "html", currentText);
        openDocs.put(document.uri, updated);
        WorkspaceIndexService wis = WorkspaceIndexService.getInstance();
        if (wis != null) {
            wis.updateDocument(updated);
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
            File f = uriToFile(uri);
            if (f != null && f.exists() && f.isFile()) {
                String text = FileUtils.readFile(f);
                if (text != null) {
                    return new TextSnapshot(uri, 1, "html", text);
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // Completions (LSP 3.17)
    // -------------------------------------------------------------------------

    @Override
    public List<CompletionItem> completion(CompletionParams params, CancellationToken token) {
        if (params == null || params.textDocument == null) return Collections.emptyList();
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null) return Collections.emptyList();
        if (token != null && token.isCancelled()) return Collections.emptyList();

        int flatOffset = params.position != null ? doc.toOffset(params.position) : doc.length();
        if (flatOffset < 0) flatOffset = doc.length();
        LspPosition pos = params.position != null ? params.position : doc.toPosition(flatOffset);
        return completionInternal(doc, pos, flatOffset, token);
    }

    @Override
    public List<CompletionItem> completion(TextSnapshot doc, LspPosition pos) {
        if (doc == null || pos == null) return Collections.emptyList();
        int flatOffset = doc.toOffset(pos);
        if (flatOffset < 0) flatOffset = doc.length();
        return completionInternal(doc, pos, flatOffset, null);
    }

    private List<CompletionItem> completionInternal(TextSnapshot doc, LspPosition pos, int flatOffset, CancellationToken token) {
        String text = doc.getText();

        // 1. Delegate embedded completions if cursor is inside <style> or <script>
        List<HtmlEmbeddedProjector.EmbeddedRegion> regions = HtmlEmbeddedProjector.findEmbeddedRegions(text);
        HtmlEmbeddedProjector.EmbeddedRegion reg = HtmlEmbeddedProjector.getRegionAt(regions, flatOffset);
        if (reg != null) {
            if (reg.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_CSS && cssServer != null) {
                TextSnapshot vCss = HtmlEmbeddedProjector.createVirtualCssSnapshot(doc, regions);
                if (vCss != null) {
                    return cssServer.completion(vCss, pos);
                }
            } else if (reg.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS && jsServer != null) {
                File hostFile = uriToFile(doc.getUri());
                completeEngine.setCurrentFile(hostFile);
                TextSnapshot vJs = HtmlEmbeddedProjector.createVirtualJsSnapshot(doc, regions, reg);
                if (vJs != null) {
                    CompletionRequestContext jsCtx = completeEngine.buildEmbeddedJsContext(
                            text, !reg.isModule, doc.getUri(), doc.getVersion());
                    return jsServer.completion(vJs, pos, jsCtx);
                }
            }
        }

        // 2. HTML tag, attribute, and scoped class/id completions
        File file = uriToFile(doc.getUri());
        completeEngine.setCurrentFile(file);

        List<CompletionItem> engineItems = completeEngine.getSuggestions(text, flatOffset);
        if (engineItems == null || engineItems.isEmpty()) return Collections.emptyList();

        List<CompletionItem> uniqueItems = new ArrayList<>();
        Set<String> seenLabels = new HashSet<>();
        for (CompletionItem item : engineItems) {
            if (token != null && token.isCancelled()) return Collections.emptyList();
            if (item != null && seenLabels.add(item.getLabel())) {
                uniqueItems.add(item.withResolvedTextEdit(doc, flatOffset, CompletionItem.mapKind(item.getType()), null, null));
            }
        }

        return uniqueItems;
    }

    // -------------------------------------------------------------------------
    // Diagnostics (LSP 3.17)
    // -------------------------------------------------------------------------

    @Override
    public List<Diagnostic> diagnostics(DocumentDiagnosticParams params, CancellationToken token) {
        if (params == null || params.textDocument == null) return Collections.emptyList();
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null || doc.getText().trim().isEmpty()) {
            return Collections.emptyList();
        }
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
            File file = uriToFile(uri);
            List<Problem> problems = new ArrayList<>();

            // 1. Lint host HTML structure + cached embedded CST blocks from a single CstLease
            List<EmbeddedSubTree> cachedEmbeddedTrees = Collections.emptyList();
            if (NativeTreeSitterBridge.isAvailable()) {
                try (CstLease lease = LanguageServiceFacade.getInstance()
                        .acquireCstLease(uri, doc, null)) {
                    if (lease != null && !lease.isClosed()) {
                        List<Problem> cstProblems = TreeSitterDiagnosticProvider.getProblems(file, lease, text);
                        if (cstProblems != null && !cstProblems.isEmpty()) {
                            problems.addAll(cstProblems);
                        }
                        for (EmbeddedSubTree sub : lease.embeddedTrees()) {
                            if (sub != null && sub.getNativeTreePtr() != 0L) {
                                List<Problem> subProblems = TreeSitterDiagnosticProvider.getProblems(
                                        file, sub.getNativeTreePtr(), text);
                                if (subProblems != null && !subProblems.isEmpty()) {
                                    problems.addAll(subProblems);
                                }
                            }
                        }
                        cachedEmbeddedTrees = lease.embeddedTrees();
                    }
                } catch (Throwable ignored) {
                }
            }
            List<Problem> htmlProblems = HtmlLinter.analyze(file, text);
            if (htmlProblems != null) {
                problems.addAll(htmlProblems);
            }

            // 2. Lint embedded CSS blocks with 1:1 coordinate projection
            List<HtmlEmbeddedProjector.EmbeddedRegion> regions = HtmlEmbeddedProjector.findEmbeddedRegions(text);
            TextSnapshot virtualCssDoc = HtmlEmbeddedProjector.createVirtualCssSnapshot(doc, regions);
            if (virtualCssDoc != null && cssServer != null) {
                List<Diagnostic> cssDiags = cssServer.diagnostics(virtualCssDoc);
                if (cssDiags != null) {
                    for (Diagnostic d : cssDiags) {
                        if (d == null) continue;
                        Problem p = d.toProblem(file, doc.getOffsetIndexCache());
                        if (HtmlEmbeddedProjector.isInsideRegion(p, doc, regions, HtmlEmbeddedProjector.EmbeddedRegion.TYPE_CSS)) {
                            problems.add(p);
                        }
                    }
                }
            }

            // 3. Lint embedded JS blocks with 1:1 coordinate projection
            TextSnapshot virtualJsDoc = HtmlEmbeddedProjector.createVirtualJsSnapshot(doc, regions);
            if (virtualJsDoc != null && jsServer != null) {
                List<Diagnostic> jsDiags = jsServer.diagnostics(virtualJsDoc);
                if (jsDiags != null) {
                    for (Diagnostic d : jsDiags) {
                        if (d == null) continue;
                        Problem p = d.toProblem(file, doc.getOffsetIndexCache());
                        if (HtmlEmbeddedProjector.isInsideRegion(p, doc, regions, HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS)) {
                            problems.add(p);
                        }
                    }
                }
            }

            List<Problem> deduped = DiagnosticEngine.deduplicateAndSort(file, problems);
            if (deduped == null || deduped.isEmpty()) return Collections.emptyList();

            List<Diagnostic> diags = new ArrayList<>(deduped.size());
            for (Problem p : deduped) {
                Diagnostic d = Diagnostic.fromProblem(p, doc.getOffsetIndexCache());
                diags.add(new Diagnostic(d.range, d.severity, d.code, "html", d.message, d.tags, d.data, d.customQuickFixes));
            }
            return diags;
        } catch (Throwable t) {
            return Collections.emptyList();
        }
    }

    // -------------------------------------------------------------------------
    // Code Actions (LSP 3.17)
    // -------------------------------------------------------------------------

    @Override
    public List<CodeAction> codeAction(CodeActionParams params, CancellationToken token) {
        if (params == null || params.textDocument == null) return Collections.emptyList();
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null || doc.getText().isEmpty()) return Collections.emptyList();
        if (token != null && token.isCancelled()) return Collections.emptyList();

        List<CodeAction> actions = new ArrayList<>();

        // 1. Delegate code action queries inside embedded regions
        String text = doc.getText();
        int cursorOffset = doc.toOffset(params.range.start);
        List<HtmlEmbeddedProjector.EmbeddedRegion> regions = HtmlEmbeddedProjector.findEmbeddedRegions(text);
        HtmlEmbeddedProjector.EmbeddedRegion reg = HtmlEmbeddedProjector.getRegionAt(regions, cursorOffset);
        if (reg != null) {
            if (reg.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_CSS && cssServer != null) {
                TextSnapshot vCss = HtmlEmbeddedProjector.createVirtualCssSnapshot(doc, regions);
                if (vCss != null) {
                    List<CodeAction> cssActions = cssServer.codeAction(params, token);
                    if (cssActions != null) actions.addAll(cssActions);
                }
            } else if (reg.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS && jsServer != null) {
                TextSnapshot vJs = HtmlEmbeddedProjector.createVirtualJsSnapshot(doc, regions);
                if (vJs != null) {
                    List<CodeAction> jsActions = jsServer.codeAction(params, token);
                    if (jsActions != null) actions.addAll(jsActions);
                }
            }
        }

        // 2. Native HTML quick fixes derived from diagnostics
        if (params.context != null && params.context.diagnostics != null) {
            for (Diagnostic diag : params.context.diagnostics) {
                if (token != null && token.isCancelled()) break;
                addNativeHtmlFixes(doc, diag, actions);
            }
        }

        return actions;
    }

    private void addNativeHtmlFixes(TextSnapshot doc, Diagnostic diag, List<CodeAction> actions) {
        if (doc == null || diag == null) return;
        String text = doc.getText();
        String uri = doc.getUri();
        String code = diag.code != null ? diag.code : "";
        String msg = diag.message != null ? diag.message : "";

        // 1. Missing alt="" on <img>
        if ("HTML_MISSING_ALT".equals(code) || msg.contains("missing 'alt'")) {
            int offset = doc.toOffset(diag.range.start);
            int tagStart = text.lastIndexOf("<img", Math.max(0, offset));
            if (tagStart == -1) tagStart = offset;
            int gt = text.indexOf('>', tagStart);
            if (gt > tagStart) {
                int insertOffset = (gt > 0 && text.charAt(gt - 1) == '/') ? gt - 1 : gt;
                LspPosition pos = doc.toPosition(insertOffset);
                TextEdit edit = new TextEdit(new LspRange(pos, pos), " alt=\"\"");
                WorkspaceEdit wsEdit = new WorkspaceEdit(Collections.singletonMap(uri, Collections.singletonList(edit)));
                actions.add(new CodeAction("Add alt=\"\" attribute", CodeActionKind.QUICKFIX, Collections.singletonList(diag), true, wsEdit, null, null));
            }
        }

        // 2. Missing type="button" on <button>
        if ("HTML_BUTTON_MISSING_TYPE".equals(code) || (msg.contains("missing 'type'") && msg.contains("button"))) {
            int offset = doc.toOffset(diag.range.start);
            int tagStart = text.lastIndexOf("<button", Math.max(0, offset));
            if (tagStart == -1) tagStart = offset;
            int gt = text.indexOf('>', tagStart);
            if (gt > tagStart) {
                int insertOffset = (gt > 0 && text.charAt(gt - 1) == '/') ? gt - 1 : gt;
                LspPosition pos = doc.toPosition(insertOffset);
                TextEdit edit = new TextEdit(new LspRange(pos, pos), " type=\"button\"");
                WorkspaceEdit wsEdit = new WorkspaceEdit(Collections.singletonMap(uri, Collections.singletonList(edit)));
                actions.add(new CodeAction("Add type=\"button\" attribute", CodeActionKind.QUICKFIX, Collections.singletonList(diag), true, wsEdit, null, null));
            }
        }

        // 3. Missing <meta charset="UTF-8">
        if ("HTML_MISSING_CHARSET".equals(code) || msg.contains("charset")) {
            int headIdx = indexOfIgnoreCase(text, "<head>");
            int insertOffset;
            String insertText;
            if (headIdx >= 0) {
                insertOffset = headIdx + 6;
                insertText = "\n    <meta charset=\"UTF-8\">";
            } else {
                int htmlIdx = indexOfIgnoreCase(text, "<html>");
                if (htmlIdx >= 0) {
                    insertOffset = htmlIdx + 6;
                    insertText = "\n<head>\n    <meta charset=\"UTF-8\">\n</head>";
                } else {
                    insertOffset = 0;
                    insertText = "<meta charset=\"UTF-8\">\n";
                }
            }
            LspPosition pos = doc.toPosition(insertOffset);
            TextEdit edit = new TextEdit(new LspRange(pos, pos), insertText);
            WorkspaceEdit wsEdit = new WorkspaceEdit(Collections.singletonMap(uri, Collections.singletonList(edit)));
            actions.add(new CodeAction("Add <meta charset=\"UTF-8\">", CodeActionKind.QUICKFIX, Collections.singletonList(diag), true, wsEdit, null, null));
        }

        // 4. Close unclosed tag
        if ("HTML_UNCLOSED_TAG".equals(code) || msg.contains("Unclosed tag")) {
            String tagName = extractTagNameFromMsg(msg);
            if (!tagName.isEmpty()) {
                int offset = doc.toOffset(diag.range.end);
                if (offset < 0 || offset > text.length()) offset = doc.toOffset(diag.range.start);
                int lineEnd = text.indexOf('\n', Math.max(0, offset));
                if (lineEnd == -1) lineEnd = text.length();

                LspPosition pos = doc.toPosition(lineEnd);
                TextEdit edit = new TextEdit(new LspRange(pos, pos), "</" + tagName + ">");
                WorkspaceEdit wsEdit = new WorkspaceEdit(Collections.singletonMap(uri, Collections.singletonList(edit)));
                actions.add(new CodeAction("Close tag </" + tagName + ">", CodeActionKind.QUICKFIX, Collections.singletonList(diag), true, wsEdit, null, null));
            }
        }
    }

    private static String extractTagNameFromMsg(String msg) {
        if (msg == null) return "";
        int start = msg.indexOf('\'');
        if (start >= 0) {
            int end = msg.indexOf('\'', start + 1);
            if (end > start) {
                return msg.substring(start + 1, end).replace("<", "").replace(">", "").trim();
            }
        }
        return "";
    }

    private static int indexOfIgnoreCase(String text, String needle) {
        if (text == null || needle == null) return -1;
        return text.toLowerCase(Locale.ROOT).indexOf(needle.toLowerCase(Locale.ROOT));
    }

    // -------------------------------------------------------------------------
    // Document Symbols (LSP 3.17)
    // -------------------------------------------------------------------------

    @Override
    public List<DocumentSymbol> documentSymbol(DocumentSymbolParams params, CancellationToken token) {
        if (params == null || params.textDocument == null) return Collections.emptyList();
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null || doc.getText().isEmpty()) return Collections.emptyList();
        if (token != null && token.isCancelled()) return Collections.emptyList();

        String text = doc.getText();
        HtmlTokenStream stream = HtmlLexer.tokenize(text);
        com.cocode.vcode.ide.core.language.js.ParseResult result = HtmlParser.parse(text, stream);
        HtmlSyntaxTree tree = result != null ? result.htmlTree : null;
        if (tree == null) return Collections.emptyList();

        List<DocumentSymbol> roots = new ArrayList<>();
        int count = tree.nodeCount;
        for (int i = 1; i < count; i++) {
            if (token != null && token.isCancelled()) return Collections.emptyList();
            if (tree.nodeParent[i] == 0) {
                DocumentSymbol sym = buildDocumentSymbol(i, tree, doc);
                if (sym != null) roots.add(sym);
            }
        }
        return roots;
    }

    private DocumentSymbol buildDocumentSymbol(int nodeId, HtmlSyntaxTree tree, TextSnapshot doc) {
        if (nodeId <= 0 || nodeId >= tree.nodeCount) return null;
        int type = tree.nodeType[nodeId];

        if (type == HtmlSyntaxTree.N_DOCTYPE) {
            LspRange range = doc.toRange(tree.nodeStart[nodeId], tree.nodeEnd[nodeId]);
            return new DocumentSymbol("<!DOCTYPE html>", "", SymbolKind.PROPERTY, null, range, range, Collections.emptyList());
        }

        if (type == HtmlSyntaxTree.N_ELEMENT) {
            String tagName = tree.nodeName[nodeId];
            if (tagName == null || tagName.isEmpty()) return null;

            String idVal = null;
            String classVal = null;
            int child = tree.nodeChild[nodeId];
            while (child > 0 && child < tree.nodeCount) {
                if (tree.nodeType[child] == HtmlSyntaxTree.N_ATTRIBUTE) {
                    String aName = tree.nodeName[child];
                    if ("id".equalsIgnoreCase(aName)) {
                        idVal = stripQuotes(tree.nodeValue[child]);
                    } else if ("class".equalsIgnoreCase(aName)) {
                        classVal = stripQuotes(tree.nodeValue[child]);
                    }
                }
                child = tree.nodeSibling[child];
            }

            StringBuilder detail = new StringBuilder();
            if (idVal != null && !idVal.isEmpty()) {
                detail.append("#").append(idVal);
            }
            if (classVal != null && !classVal.isEmpty()) {
                String[] classes = classVal.trim().split("\\s+");
                for (String c : classes) {
                    if (!c.isEmpty()) {
                        detail.append(".").append(c);
                    }
                }
            }

            SymbolKind kind = resolveElementSymbolKind(tagName);
            int start = tree.nodeStart[nodeId];
            int end = Math.min(doc.length(), Math.max(start, tree.nodeEnd[nodeId]));
            LspRange range = doc.toRange(start, end);

            int tagEnd = Math.min(end, start + tagName.length() + 1);
            LspRange selRange = doc.toRange(start, tagEnd);

            List<DocumentSymbol> children = new ArrayList<>();
            child = tree.nodeChild[nodeId];
            while (child > 0 && child < tree.nodeCount) {
                if (tree.nodeType[child] == HtmlSyntaxTree.N_ELEMENT) {
                    DocumentSymbol cs = buildDocumentSymbol(child, tree, doc);
                    if (cs != null) children.add(cs);
                }
                child = tree.nodeSibling[child];
            }

            return new DocumentSymbol(tagName, detail.toString(), kind, null, range, selRange, children);
        }

        return null;
    }

    private static SymbolKind resolveElementSymbolKind(String tagName) {
        if (tagName == null) return SymbolKind.FIELD;
        String lower = tagName.toLowerCase(Locale.ROOT);
        switch (lower) {
            case "html":
            case "body":
            case "head":
            case "header":
            case "footer":
            case "main":
            case "nav":
            case "section":
            case "article":
            case "aside":
                return SymbolKind.CLASS;
            case "style":
                return SymbolKind.NAMESPACE;
            case "script":
                return SymbolKind.FUNCTION;
            case "h1":
            case "h2":
            case "h3":
            case "h4":
            case "h5":
            case "h6":
            case "title":
                return SymbolKind.STRING;
            case "a":
            case "button":
            case "input":
            case "form":
            case "select":
            case "textarea":
                return SymbolKind.EVENT;
            default:
                return SymbolKind.FIELD;
        }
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
        String formatted = new HtmlFormatter().format(text);
        if (formatted != null && !text.endsWith("\n") && formatted.endsWith("\n")) {
            formatted = formatted.substring(0, formatted.length() - 1);
        }
        if (formatted == null || formatted.equals(text)) {
            return Collections.emptyList();
        }

        return Collections.singletonList(new TextEdit(doc.toRange(0, text.length()), formatted));
    }

    // -------------------------------------------------------------------------
    // Go to Definition & References (LSP 3.17)
    // -------------------------------------------------------------------------

    @Override
    public List<LspLocation> definition(DefinitionParams params, CancellationToken token) {
        if (params == null || params.textDocument == null) return Collections.emptyList();
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null) return Collections.emptyList();
        if (token != null && token.isCancelled()) return Collections.emptyList();

        LspPosition pos = params.position != null ? params.position : new LspPosition(0, 0);
        LspLocation loc = definition(doc, pos);
        return loc != null ? Collections.singletonList(loc) : Collections.emptyList();
    }

    @Override
    public LspLocation definition(TextSnapshot doc, LspPosition pos) {
        if (doc == null || pos == null) return null;

        String text = doc.getText();
        int offset = doc.toOffset(pos);
        if (offset < 0 || offset > text.length()) return null;

        // Check if inside embedded region
        List<HtmlEmbeddedProjector.EmbeddedRegion> regions = HtmlEmbeddedProjector.findEmbeddedRegions(text);
        HtmlEmbeddedProjector.EmbeddedRegion reg = HtmlEmbeddedProjector.getRegionAt(regions, offset);
        if (reg != null) {
            if (reg.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_CSS && cssServer != null) {
                TextSnapshot vCss = HtmlEmbeddedProjector.createVirtualCssSnapshot(doc, regions);
                if (vCss != null) return cssServer.definition(vCss, pos);
            } else if (reg.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS && jsServer != null) {
                TextSnapshot vJs = HtmlEmbeddedProjector.createVirtualJsSnapshot(doc, regions);
                if (vJs != null) return jsServer.definition(vJs, pos);
            }
        }

        HtmlTokenStream stream = HtmlLexer.tokenize(text);
        com.cocode.vcode.ide.core.language.js.ParseResult result = HtmlParser.parse(text, stream);
        HtmlSyntaxTree tree = result != null ? result.htmlTree : null;
        if (tree == null) return null;

        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == HtmlSyntaxTree.N_ATTRIBUTE) {
                if (offset >= tree.nodeStart[i] && offset <= tree.nodeEnd[i]) {
                    String attrName = tree.nodeName[i];
                    String rawVal = tree.nodeValue[i];
                    if (attrName == null || rawVal == null) continue;
                    String val = stripQuotes(rawVal);

                    if ("src".equalsIgnoreCase(attrName) || "href".equalsIgnoreCase(attrName)) {
                        return resolveFileReference(val, doc);
                    }
                    if ("id".equalsIgnoreCase(attrName) && projectIndex != null) {
                        return findIdUsageInJs(val);
                    }
                    if ("class".equalsIgnoreCase(attrName) && projectIndex != null) {
                        String cls = findClassAtOffset(text, tree.nodeStart[i], tree.nodeEnd[i], rawVal, offset);
                        if (cls != null) {
                            return findCssRule(cls);
                        }
                    }
                }
            }
        }

        return null;
    }

    @Override
    public List<LspLocation> references(ReferenceParams params, CancellationToken token) {
        if (params == null || params.textDocument == null) return Collections.emptyList();
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null) return Collections.emptyList();
        if (token != null && token.isCancelled()) return Collections.emptyList();

        LspPosition pos = params.position != null ? params.position : new LspPosition(0, 0);
        return references(doc, pos);
    }

    @Override
    public List<LspLocation> references(TextSnapshot doc, LspPosition pos) {
        if (doc == null || pos == null) return Collections.emptyList();

        String text = doc.getText();
        int offset = doc.toOffset(pos);
        if (offset < 0 || offset > text.length()) return Collections.emptyList();

        // Check embedded region
        List<HtmlEmbeddedProjector.EmbeddedRegion> regions = HtmlEmbeddedProjector.findEmbeddedRegions(text);
        HtmlEmbeddedProjector.EmbeddedRegion reg = HtmlEmbeddedProjector.getRegionAt(regions, offset);
        if (reg != null) {
            if (reg.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_CSS && cssServer != null) {
                TextSnapshot vCss = HtmlEmbeddedProjector.createVirtualCssSnapshot(doc, regions);
                if (vCss != null) return cssServer.references(vCss, pos);
            } else if (reg.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS && jsServer != null) {
                TextSnapshot vJs = HtmlEmbeddedProjector.createVirtualJsSnapshot(doc, regions);
                if (vJs != null) return jsServer.references(vJs, pos);
            }
        }

        HtmlTokenStream stream = HtmlLexer.tokenize(text);
        com.cocode.vcode.ide.core.language.js.ParseResult result = HtmlParser.parse(text, stream);
        HtmlSyntaxTree tree = result != null ? result.htmlTree : null;
        if (tree == null) return Collections.emptyList();

        List<LspLocation> refs = new ArrayList<>();
        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == HtmlSyntaxTree.N_ATTRIBUTE) {
                if (offset >= tree.nodeStart[i] && offset <= tree.nodeEnd[i]) {
                    String attrName = tree.nodeName[i];
                    String rawVal = tree.nodeValue[i];
                    if (attrName == null || rawVal == null) continue;
                    String val = stripQuotes(rawVal);

                    if ("id".equalsIgnoreCase(attrName) && projectIndex != null) {
                        refs.addAll(findUsagesInProject(val, true));
                    } else if ("class".equalsIgnoreCase(attrName) && projectIndex != null) {
                        String cls = findClassAtOffset(text, tree.nodeStart[i], tree.nodeEnd[i], rawVal, offset);
                        if (cls != null) {
                            refs.addAll(findUsagesInProject(cls, false));
                        }
                    }
                }
            }
        }

        return refs;
    }

    // -------------------------------------------------------------------------
    // Hover & Signature Help (LSP 3.17)
    // -------------------------------------------------------------------------

    @Override
    public Hover hover(HoverParams params, CancellationToken token) {
        if (params == null || params.textDocument == null) return null;
        if (token != null && token.isCancelled()) return null;
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null) return null;

        LspPosition pos = params.position != null ? params.position : new LspPosition(0, 0);
        return hover(doc, pos);
    }

    @Override
    public Hover hover(TextSnapshot doc, LspPosition pos) {
        if (doc == null || pos == null) return null;
        String text = doc.getText();
        int offset = doc.toOffset(pos);
        if (offset < 0 || offset > text.length()) return null;

        // Check if inside embedded region
        List<HtmlEmbeddedProjector.EmbeddedRegion> regions = HtmlEmbeddedProjector.findEmbeddedRegions(text);
        HtmlEmbeddedProjector.EmbeddedRegion reg = HtmlEmbeddedProjector.getRegionAt(regions, offset);
        if (reg != null) {
            if (reg.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_CSS && cssServer != null) {
                TextSnapshot vCss = HtmlEmbeddedProjector.createVirtualCssSnapshot(doc, regions);
                if (vCss != null) return cssServer.hover(vCss, pos);
            } else if (reg.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS && jsServer != null) {
                TextSnapshot vJs = HtmlEmbeddedProjector.createVirtualJsSnapshot(doc, regions);
                if (vJs != null) return jsServer.hover(vJs, pos);
            }
        }

        HtmlTokenStream stream = HtmlLexer.tokenize(text);
        com.cocode.vcode.ide.core.language.js.ParseResult result = HtmlParser.parse(text, stream);
        HtmlSyntaxTree tree = result != null ? result.htmlTree : null;
        if (tree == null) return null;

        for (int i = 1; i < tree.nodeCount; i++) {
            if (offset >= tree.nodeStart[i] && offset <= tree.nodeEnd[i]) {
                if (tree.nodeType[i] == HtmlSyntaxTree.N_ELEMENT) {
                    String tagName = tree.nodeName[i];
                    if (tagName != null) {
                        int tagOpenStart = tree.nodeStart[i];
                        int tagOpenEnd = tagOpenStart + tagName.length() + 1;
                        boolean onOpeningTag = offset >= tagOpenStart && offset <= tagOpenEnd;

                        boolean onClosingTag = false;
                        int closeTagStart = -1;
                        if (tree.nodeEnd[i] > tagOpenEnd + tagName.length() + 2) {
                            int potentialClose = tree.nodeEnd[i] - tagName.length() - 3;
                            if (potentialClose >= 0 && potentialClose + 1 < text.length()
                                    && text.charAt(potentialClose) == '<'
                                    && text.charAt(potentialClose + 1) == '/') {
                                onClosingTag = offset >= potentialClose && offset <= tree.nodeEnd[i];
                                closeTagStart = potentialClose;
                            }
                        }

                        if (onOpeningTag || onClosingTag) {
                            String md = HtmlDocumentationProvider.getElementMarkdown(tagName);
                            if (md != null) {
                                LspRange range = doc.toRange(
                                        onOpeningTag ? tagOpenStart : closeTagStart,
                                        onOpeningTag ? tagOpenEnd : tree.nodeEnd[i]);
                                return new Hover(range, md);
                            }
                        }
                    }
                } else if (tree.nodeType[i] == HtmlSyntaxTree.N_ATTRIBUTE) {
                    String attrName = tree.nodeName[i];
                    if (attrName != null) {
                        String parentTag = null;
                        int parent = tree.nodeParent[i];
                        if (parent > 0 && tree.nodeType[parent] == HtmlSyntaxTree.N_ELEMENT) {
                            parentTag = tree.nodeName[parent];
                        }
                        int valStart = tree.nodeExtra[i];
                        String attrVal = tree.nodeValue[i];

                        if (attrVal != null && valStart > 0 && offset >= valStart) {
                            String valMd = HtmlDocumentationProvider.getAttributeValueMarkdown(parentTag, attrName, attrVal);
                            if (valMd != null) {
                                return new Hover(doc.toRange(valStart, tree.nodeEnd[i]), valMd);
                            }
                        }

                        String md = HtmlDocumentationProvider.getAttributeMarkdown(parentTag, attrName);
                        String deprecated = KnownElements.DEPRECATED_ATTRIBUTES.get(attrName.toLowerCase(Locale.ROOT));
                        if (deprecated != null) {
                            md += "\n\n⚠️ **Deprecated attribute:** " + deprecated;
                        }
                        return new Hover(doc.toRange(tree.nodeStart[i], tree.nodeStart[i] + attrName.length()), md);
                    }
                }
            }
        }
        return null;
    }

    @Override
    public SignatureHelp signatureHelp(SignatureHelpParams params, CancellationToken token) {
        if (params == null || params.textDocument == null) return null;
        if (token != null && token.isCancelled()) return null;
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null) return null;

        LspPosition pos = params.position != null ? params.position : new LspPosition(0, 0);
        return signatureHelp(doc, pos);
    }

    @Override
    public SignatureHelp signatureHelp(TextSnapshot doc, LspPosition pos) {
        if (doc == null || pos == null) return null;
        String text = doc.getText();
        int offset = doc.toOffset(pos);
        if (offset < 0 || offset > text.length()) return null;

        List<HtmlEmbeddedProjector.EmbeddedRegion> regions = HtmlEmbeddedProjector.findEmbeddedRegions(text);
        HtmlEmbeddedProjector.EmbeddedRegion reg = HtmlEmbeddedProjector.getRegionAt(regions, offset);
        if (reg != null) {
            if (reg.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS && jsServer != null) {
                TextSnapshot vJs = HtmlEmbeddedProjector.createVirtualJsSnapshot(doc, regions);
                if (vJs != null) return jsServer.signatureHelp(vJs, pos);
            } else if (reg.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_CSS && cssServer != null) {
                TextSnapshot vCss = HtmlEmbeddedProjector.createVirtualCssSnapshot(doc, regions);
                if (vCss != null) return cssServer.signatureHelp(vCss, pos);
            }
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // Private Helpers
    // -------------------------------------------------------------------------

    public static File uriToFile(String uri) {
        if (uri == null || uri.trim().isEmpty()) return null;
        String path = uri.trim();
        if (path.startsWith("file:///")) {
            path = path.substring(7);
            if (path.length() > 2 && path.charAt(0) == '/' && Character.isLetter(path.charAt(1)) && path.charAt(2) == ':') {
                path = path.substring(1);
            }
        } else if (path.startsWith("file://")) {
            path = path.substring(7);
        }
        return new File(path);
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

    private static String findClassAtOffset(String text, int attrStart, int attrEnd, String rawVal, int offset) {
        String val = stripQuotes(rawVal);
        int valStart = text.indexOf(val, attrStart);
        if (valStart == -1 || valStart > attrEnd) valStart = attrStart;

        int relOffset = offset - valStart;
        String[] parts = val.split("\\s+");
        int pos = 0;
        for (String p : parts) {
            if (p.isEmpty()) continue;
            int pStart = val.indexOf(p, pos);
            if (pStart == -1) pStart = pos;
            int pEnd = pStart + p.length();
            if (relOffset >= pStart && relOffset <= pEnd) {
                return p;
            }
            pos = pEnd;
        }
        for (String p : parts) {
            if (!p.trim().isEmpty()) return p.trim();
        }
        return null;
    }

    private LspLocation resolveFileReference(String path, TextSnapshot doc) {
        if (path == null || path.trim().isEmpty()) return null;
        String trimmed = path.trim();
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return null;

        File hostFile = uriToFile(doc.getUri());
        File base = hostFile != null ? hostFile.getParentFile() : null;
        if (base == null) return null;
        File target = new File(base, trimmed);
        if (target.exists() && target.isFile()) {
            return new LspLocation(target.getAbsolutePath(), new LspRange(0, 0, 0, 0));
        }
        return null;
    }

    private LspLocation findIdUsageInJs(String idValue) {
        if (projectIndex == null || idValue == null) return null;
        String trimmed = idValue.trim();
        if (trimmed.isEmpty()) return null;
        String pattern = "getElementById(\"" + trimmed + "\")";
        for (String uri : projectIndex.getAllUris()) {
            if (!uri.endsWith(".js") && !uri.endsWith(".ts")) continue;

            TextSnapshot doc = projectIndex.getDocument(uri);
            if (doc == null) continue;
            String text = doc.getText();
            int idx = text.indexOf(pattern);
            if (idx >= 0) {
                LspPosition pos = SymbolExtractor.offsetToPosition(text, idx);
                return new LspLocation(uri, new LspRange(pos, new LspPosition(pos.line, pos.character + pattern.length())));
            }
        }
        return null;
    }

    private LspLocation findCssRule(String className) {
        if (projectIndex == null || className == null) return null;
        String trimmed = className.trim();
        if (trimmed.isEmpty()) return null;
        String cssSelector = "." + trimmed;
        for (SymbolEntry sym : projectIndex.findSymbolsByPrefix(cssSelector)) {
            if (sym.kind == SymbolEntry.KIND_CSS_CLASS && sym.name.equals(cssSelector)) {
                return new LspLocation(sym.uri, sym.range);
            }
        }
        return null;
    }

    private List<LspLocation> findUsagesInProject(String name, boolean isId) {
        List<LspLocation> result = new ArrayList<>();
        if (projectIndex == null || name == null) return result;
        String trimmedName = name.trim();
        if (trimmedName.isEmpty()) return result;

        final int maxRefs = 100;
        for (String uri : projectIndex.getAllUris()) {
            if (result.size() >= maxRefs) break;
            TextSnapshot d = projectIndex.getDocument(uri);
            if (d == null) continue;
            String text = d.getText();

            if (uri.endsWith(".html") || uri.endsWith(".htm")) {
                String searchTerm = isId ? "id=\"" + trimmedName + "\"" : trimmedName;
                if (searchTerm.isEmpty()) continue;
                int step = Math.max(1, searchTerm.length());
                int idx = text.indexOf(searchTerm);
                while (idx >= 0 && result.size() < maxRefs) {
                    LspPosition refPos = SymbolExtractor.offsetToPosition(text, idx);
                    result.add(new LspLocation(uri, new LspRange(refPos, new LspPosition(refPos.line, refPos.character + searchTerm.length()))));
                    idx = text.indexOf(searchTerm, idx + step);
                }
            } else if (uri.endsWith(".js") || uri.endsWith(".ts")) {
                String searchTerm = isId ? trimmedName : "." + trimmedName;
                if (searchTerm.isEmpty()) continue;
                int step = Math.max(1, searchTerm.length());
                int idx = text.indexOf(searchTerm);
                while (idx >= 0 && result.size() < maxRefs) {
                    LspPosition refPos = SymbolExtractor.offsetToPosition(text, idx);
                    result.add(new LspLocation(uri, new LspRange(refPos, new LspPosition(refPos.line, refPos.character + searchTerm.length()))));
                    idx = text.indexOf(searchTerm, idx + step);
                }
            }
        }
        return result;
    }
}
