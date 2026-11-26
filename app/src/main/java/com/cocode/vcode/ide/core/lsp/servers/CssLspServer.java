package com.cocode.vcode.ide.core.lsp.servers;

import android.content.Context;

import com.cocode.vcode.ide.core.autocomplete.AutoCompleteEngine;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionItem;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.diagnostic.DiagnosticEngine;
import com.cocode.vcode.ide.core.language.ParseResult;
import com.cocode.vcode.ide.core.language.css.CssAutoCompleteEngine;
import com.cocode.vcode.ide.core.language.css.CssContextScanner;
import com.cocode.vcode.ide.core.language.css.CssDocumentationProvider;
import com.cocode.vcode.ide.core.language.css.CssFormatter;
import com.cocode.vcode.ide.core.language.css.CssLexer;
import com.cocode.vcode.ide.core.language.css.CssLinter;
import com.cocode.vcode.ide.core.language.css.CssParser;
import com.cocode.vcode.ide.core.language.css.CssSyntaxTree;
import com.cocode.vcode.ide.core.language.css.CssTokenStream;
import com.cocode.vcode.ide.core.language.html.HtmlDocumentationProvider;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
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
import com.cocode.vcode.ide.core.lsp.model.Color;
import com.cocode.vcode.ide.core.lsp.model.ColorInformation;
import com.cocode.vcode.ide.core.lsp.model.ColorPresentation;
import com.cocode.vcode.ide.core.lsp.model.ColorPresentationParams;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.CompletionItemKind;
import com.cocode.vcode.ide.core.lsp.model.CompletionParams;
import com.cocode.vcode.ide.core.lsp.model.DefinitionParams;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DocumentColorParams;
import com.cocode.vcode.ide.core.lsp.model.DocumentDiagnosticParams;
import com.cocode.vcode.ide.core.lsp.model.DocumentFormattingParams;
import com.cocode.vcode.ide.core.lsp.model.DocumentSymbol;
import com.cocode.vcode.ide.core.lsp.model.DocumentSymbolParams;
import com.cocode.vcode.ide.core.lsp.model.Hover;
import com.cocode.vcode.ide.core.lsp.model.HoverParams;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.model.MarkupContent;
import com.cocode.vcode.ide.core.lsp.model.ReferenceParams;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * In-process Language Server for CSS and SCSS files implementing full LSP 3.17 capabilities.
 */
public final class CssLspServer implements LspServer {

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
            .setFoldingRangeProvider(true)
            .setSignatureHelpProvider(false)
            .setSemanticTokensProvider(false)
            .setColorProvider(true)
            .build();

    private static final Pattern HEX_COLOR_PAT = Pattern.compile("#(?:[0-9a-fA-F]{8}|[0-9a-fA-F]{6}|[0-9a-fA-F]{4}|[0-9a-fA-F]{3})\\b");
    private static final Pattern RGB_COLOR_PAT = Pattern.compile("\\brgba?\\s*\\(\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)(?:\\s*,\\s*([\\d\\.]+))?\\s*\\)");
    private static final Pattern HSL_COLOR_PAT = Pattern.compile("\\bhsla?\\s*\\(\\s*(\\d+)\\s*,\\s*(\\d+)%\\s*,\\s*(\\d+)%(?:\\s*,\\s*([\\d\\.]+))?\\s*\\)");

    private final CssAutoCompleteEngine completeEngine;
    private final ConcurrentHashMap<String, TextSnapshot> openDocs = new ConcurrentHashMap<>();
    private volatile boolean ready = false;
    private ProjectIndex projectIndex;

    public CssLspServer(Context context) {
        this.completeEngine = new CssAutoCompleteEngine(context);
    }

    public CssLspServer() {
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
        return "css";
    }

    @Override
    public String getTriggerCharacters() {
        return ".#:@-(!&/\"'$";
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
        String langId = document.languageId != null ? document.languageId : "css";
        TextSnapshot doc = new TextSnapshot(document.uri, document.version, langId, document.text);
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

        String langId = existing != null ? existing.getLanguageId() : "css";
        TextSnapshot updated = new TextSnapshot(document.uri, document.version, langId, currentText);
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

    // -------------------------------------------------------------------------
    // Completions (LSP 3.17)
    // -------------------------------------------------------------------------

    @Override
    public List<CompletionItem> completion(CompletionParams params, CancellationToken token) {
        if (params == null || params.textDocument == null || params.position == null) {
            return Collections.emptyList();
        }
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null) return Collections.emptyList();
        return completionInternal(doc, params.position, token);
    }

    @Override
    public List<CompletionItem> completion(TextSnapshot doc, LspPosition pos) {
        if (doc == null || pos == null) return Collections.emptyList();
        return completionInternal(doc, pos, null);
    }

    private List<CompletionItem> completionInternal(TextSnapshot doc, LspPosition pos, CancellationToken token) {
        String text = doc.getText();
        String uri = doc.getUri();
        int flatOffset = doc.toOffset(pos);
        if (flatOffset < 0) flatOffset = text.length();

        List<CompletionItem> items = new ArrayList<>();
        Set<String> seenLabels = new HashSet<>();

        // 1. CSS Variable Completion (var(--custom-prop) across :root)
        boolean insideVarFirstArg = CssContextScanner.isInsideVarFirstArg(text, flatOffset);
        boolean isVarPrefix = isTypingCssVariablePrefix(text, flatOffset);

        if (insideVarFirstArg || isVarPrefix) {
            String word = getWordBeforeCursor(text, flatOffset);
            int replaceLen = word.length();
            List<SymbolEntry> allVars = collectAllWorkspaceCssVariables(doc);
            List<SymbolEntry> filteredVars = filterAndRankVariables(allVars, word);

            for (SymbolEntry sym : filteredVars) {
                if (token != null && token.isCancelled()) return Collections.emptyList();
                if (seenLabels.add(sym.name)) {
                    String detail = sym.detail != null && !sym.detail.isEmpty() ? sym.detail : "CSS Variable";
                    MarkupContent docContent = MarkupContent.markdown(
                            "Custom property: `" + sym.name + ": " + (sym.detail != null ? sym.detail : "") + "`");
                    CompletionItem.Builder vb = CompletionItem.builder(sym.name)
                            .setInsertText(sym.name)
                            .setKind(CompletionItemKind.VARIABLE)
                            .setDetail(detail)
                            .setDocumentation(docContent)
                            .setReplaceLength(replaceLen)
                            .setProximityBoost(100);
                    if (replaceLen > 0) {
                        int startOff = Math.max(0, flatOffset - replaceLen);
                        vb.setTextEdit(new TextEdit(doc.toRange(startOff, flatOffset), sym.name));
                    }
                    items.add(vb.build());
                }
            }

            // Inside var() first argument, only custom properties are valid.
            if (insideVarFirstArg) {
                return items;
            }
        }

        // 2. Standard CSS suggestions from engine
        completeEngine.setCurrentFile(new File(uri));
        List<CompletionItem> engineItems = completeEngine.getSuggestions(text, flatOffset);
        if (engineItems != null) {
            for (CompletionItem leg : engineItems) {
                if (token != null && token.isCancelled()) return Collections.emptyList();
                if (leg != null && seenLabels.add(leg.getLabel())) {
                    items.add(leg.withResolvedTextEdit(doc, flatOffset, CompletionItem.mapKind(leg.getType()), null, null));
                }
            }
        }

        return items;
    }

    private static String getWordBeforeCursor(String text, int offset) {
        if (text == null || offset <= 0) return "";
        int start = offset;
        while (start > 0 && isCssVarChar(text.charAt(start - 1))) {
            start--;
        }
        return text.substring(start, offset);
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
            File file = new File(uri);
            List<Problem> problems = new ArrayList<>();
            if (NativeTreeSitterBridge.isAvailable()) {
                try (CstLease lease = LanguageServiceFacade.getInstance()
                        .acquireCstLease(uri, doc, null)) {
                    List<Problem> cstProblems = TreeSitterDiagnosticProvider.getProblems(file, lease, text);
                    if (cstProblems != null && !cstProblems.isEmpty()) {
                        problems.addAll(cstProblems);
                    }
                } catch (Throwable ignored) {
                }
            }
            List<Problem> lintProblems = CssLinter.analyze(file, text);
            if (lintProblems != null) {
                problems.addAll(lintProblems);
            }

            List<Problem> filtered = new ArrayList<>();
            for (Problem p : problems) {
                if (p != null && p.getLine() > 0) {
                    filtered.add(p);
                }
            }
            List<Problem> deduped = DiagnosticEngine.deduplicateAndSort(file, filtered);
            if (deduped == null || deduped.isEmpty()) return Collections.emptyList();

            List<Diagnostic> diags = new ArrayList<>(deduped.size());
            for (Problem p : deduped) {
                Diagnostic d = Diagnostic.fromProblem(p, doc.getOffsetIndexCache());
                diags.add(new Diagnostic(d.range, d.severity, d.code, "css", d.message, d.tags, d.data, d.customQuickFixes));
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

        List<CodeAction> actions = new ArrayList<>();
        addMarginAutoShorthandActions(doc, params, actions);
        addMediaQueryUnitConversionActions(doc, params, actions);
        addEmptyRuleDeleteActions(doc, params, actions);
        return actions;
    }

    private void addMarginAutoShorthandActions(TextSnapshot doc, CodeActionParams params, List<CodeAction> actions) {
        String text = doc.getText();
        String uri = doc.getUri();
        int cursorOffset = doc.toOffset(params.range.start);
        if (cursorOffset < 0 || cursorOffset > text.length()) return;

        int blockStart = text.lastIndexOf('{', cursorOffset);
        if (blockStart == -1) blockStart = text.indexOf('{', cursorOffset);
        if (blockStart == -1) return;
        int blockEnd = text.indexOf('}', blockStart);
        if (blockEnd == -1) return;

        String blockContent = text.substring(blockStart, blockEnd);
        Pattern mlPat = Pattern.compile("(?i)(margin-left\\s*:\\s*auto\\s*;?)");
        Pattern mrPat = Pattern.compile("(?i)(margin-right\\s*:\\s*auto\\s*;?)");
        Matcher mlMatcher = mlPat.matcher(blockContent);
        Matcher mrMatcher = mrPat.matcher(blockContent);

        if (mlMatcher.find() && mrMatcher.find()) {
            int mlStart = blockStart + mlMatcher.start();
            int mlEnd = blockStart + mlMatcher.end();
            int mrStart = blockStart + mrMatcher.start();
            int mrEnd = blockStart + mrMatcher.end();

            int firstStart = Math.min(mlStart, mrStart);
            int firstEnd = (firstStart == mlStart) ? mlEnd : mrEnd;
            int secondStart = Math.max(mlStart, mrStart);
            int secondEnd = (secondStart == mlStart) ? mlEnd : mrEnd;

            int deleteStart = secondStart;
            int deleteEnd = secondEnd;

            int lineStart = secondStart;
            while (lineStart > 0 && text.charAt(lineStart - 1) != '\n') {
                lineStart--;
            }
            int lineEnd = secondEnd;
            while (lineEnd < text.length() && text.charAt(lineEnd) != '\n') {
                lineEnd++;
            }
            int lineEndWithNewline = (lineEnd < text.length() && text.charAt(lineEnd) == '\n') ? lineEnd + 1 : lineEnd;

            String beforeOnLine = text.substring(lineStart, secondStart);
            String afterOnLine = text.substring(secondEnd, lineEnd);
            if (beforeOnLine.trim().isEmpty() && afterOnLine.trim().isEmpty()) {
                deleteStart = lineStart;
                deleteEnd = lineEndWithNewline;
            } else {
                while (deleteEnd < text.length() && Character.isWhitespace(text.charAt(deleteEnd)) && text.charAt(deleteEnd) != '\n') {
                    deleteEnd++;
                }
            }

            WorkspaceEdit edit = new WorkspaceEdit();
            edit.addEdit(uri, new TextEdit(doc.toRange(firstStart, firstEnd), "margin: 0 auto;"));
            edit.addEdit(uri, new TextEdit(doc.toRange(deleteStart, deleteEnd), ""));

            actions.add(new CodeAction("Replace with 'margin: 0 auto;' shorthand", CodeActionKind.QUICKFIX, edit));
        }
    }

    private void addMediaQueryUnitConversionActions(TextSnapshot doc, CodeActionParams params, List<CodeAction> actions) {
        String text = doc.getText();
        String uri = doc.getUri();
        int cursorOffset = doc.toOffset(params.range.start);
        if (cursorOffset < 0 || cursorOffset > text.length()) return;

        int lineStart = text.lastIndexOf('\n', cursorOffset);
        if (lineStart == -1) lineStart = 0; else lineStart++;
        int lineEnd = text.indexOf('\n', cursorOffset);
        if (lineEnd == -1) lineEnd = text.length();

        String line = text.substring(lineStart, lineEnd);
        if (!line.contains("@media") && !line.contains("px")) return;

        Pattern pxPat = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*px\\b");
        Matcher m = pxPat.matcher(line);
        while (m.find()) {
            int matchStart = lineStart + m.start();
            int matchEnd = lineStart + m.end();
            double pxVal = Double.parseDouble(m.group(1));
            double remVal = pxVal / 16.0;

            String remStr = formatMediaVal(remVal) + "rem";
            String emStr = formatMediaVal(remVal) + "em";

            LspRange range = doc.toRange(matchStart, matchEnd);

            WorkspaceEdit editRem = new WorkspaceEdit();
            editRem.addEdit(uri, new TextEdit(range, remStr));
            actions.add(new CodeAction("Convert breakpoint to '" + remStr + "'", CodeActionKind.QUICKFIX, editRem));

            WorkspaceEdit editEm = new WorkspaceEdit();
            editEm.addEdit(uri, new TextEdit(range, emStr));
            actions.add(new CodeAction("Convert breakpoint to '" + emStr + "'", CodeActionKind.QUICKFIX, editEm));
        }
    }

    private static String formatMediaVal(double val) {
        if (val == Math.floor(val)) {
            return String.valueOf((int) val);
        }
        return String.format(Locale.US, "%.3f", val).replaceAll("0+$", "").replaceAll("\\.$", "");
    }

    private void addEmptyRuleDeleteActions(TextSnapshot doc, CodeActionParams params, List<CodeAction> actions) {
        String text = doc.getText();
        String uri = doc.getUri();
        int cursorOffset = doc.toOffset(params.range.start);
        if (cursorOffset < 0 || cursorOffset > text.length()) return;

        CssTokenStream stream = CssLexer.tokenize(text);
        CssSyntaxTree tree = CssParser.parse(stream, text);

        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == CssSyntaxTree.N_RULE) {
                int start = tree.nodeStart[i];
                int end = tree.nodeEnd[i];
                if (cursorOffset >= start && cursorOffset <= end) {
                    boolean hasDeclarations = false;
                    int child = tree.nodeChild[i];
                    while (child != 0) {
                        if (tree.nodeType[child] == CssSyntaxTree.N_DECLARATION) {
                            hasDeclarations = true;
                            break;
                        }
                        child = tree.nodeSibling[child];
                    }
                    if (!hasDeclarations) {
                        int deleteEnd = end;
                        if (deleteEnd < text.length() && text.charAt(deleteEnd) == '\n') {
                            deleteEnd++;
                        }
                        WorkspaceEdit edit = new WorkspaceEdit();
                        edit.addEdit(uri, new TextEdit(doc.toRange(start, deleteEnd), ""));
                        actions.add(new CodeAction("Remove empty rule block", CodeActionKind.QUICKFIX, edit));
                        break;
                    }
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Go to Definition (LSP 3.17)
    // -------------------------------------------------------------------------

    @Override
    public List<LspLocation> definition(DefinitionParams params, CancellationToken token) {
        if (params == null || params.textDocument == null || params.position == null) {
            return Collections.emptyList();
        }
        if (token != null && token.isCancelled()) return Collections.emptyList();
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null) return Collections.emptyList();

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

        // 1. CSS Variable definition: var(--custom-prop) or --custom-prop across :root
        String varName = extractCssVariableAtOffset(text, offset);
        if (varName != null) {
            LspLocation localDef = findCssVariableDeclarationInDoc(doc, varName);
            if (localDef != null) return localDef;

            if (projectIndex != null) {
                List<LspLocation> defs = projectIndex.findDefinitions(varName);
                if (!defs.isEmpty()) return defs.get(0);
            }
            WorkspaceIndexService wis = WorkspaceIndexService.getInstance();
            if (wis != null) {
                List<LspLocation> defs = wis.findDefinitions(varName);
                if (!defs.isEmpty()) return defs.get(0);
            }
            for (String otherUri : getAllIndexedCssUris()) {
                if (otherUri.equals(uri)) continue;
                TextSnapshot otherDoc = getDocument(otherUri);
                if (otherDoc != null && otherDoc.getText().contains(varName)) {
                    LspLocation crossDef = findCssVariableDeclarationInDoc(otherDoc, varName);
                    if (crossDef != null) return crossDef;
                }
            }
        }

        // 2. Check for @import via AST
        CssTokenStream stream = CssLexer.tokenize(text);
        CssSyntaxTree tree = CssParser.parse(stream, text);

        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == CssSyntaxTree.N_AT_RULE) {
                if (offset >= tree.nodeStart[i] && offset <= tree.nodeEnd[i]) {
                    int child = tree.nodeChild[i];
                    while (child != 0) {
                        if (tree.nodeType[child] == CssSyntaxTree.N_SELECTOR) {
                            String selText = tree.nodeName[child];
                            if (selText != null && selText.startsWith("@import")) {
                                String importPath = extractQuotedString(selText);
                                if (importPath != null) {
                                    File base = new File(uri).getParentFile();
                                    File target = new File(base, importPath);
                                    if (target.exists()) {
                                        return new LspLocation(target.getAbsolutePath(), new LspRange(0, 0, 0, 0));
                                    }
                                }
                            }
                        }
                        child = tree.nodeSibling[child];
                    }
                }
            }
        }

        // 3. Look up class or ID selector definition in HTML documents
        String selector = extractSelectorAtOffset(text, offset);
        if (selector != null) {
            if (projectIndex != null) {
                List<LspLocation> defs = projectIndex.findDefinitions(selector);
                if (!defs.isEmpty()) return defs.get(0);
            }
            WorkspaceIndexService wis = WorkspaceIndexService.getInstance();
            if (wis != null) {
                List<LspLocation> defs = wis.findDefinitions(selector);
                if (!defs.isEmpty()) return defs.get(0);
            }
        }

        return null;
    }

    // -------------------------------------------------------------------------
    // Find References (LSP 3.17)
    // -------------------------------------------------------------------------

    @Override
    public List<LspLocation> references(ReferenceParams params, CancellationToken token) {
        if (params == null || params.textDocument == null || params.position == null) {
            return Collections.emptyList();
        }
        if (token != null && token.isCancelled()) return Collections.emptyList();
        TextSnapshot doc = getDocument(params.textDocument.uri);
        return doc != null ? references(doc, params.position) : Collections.emptyList();
    }

    @Override
    public List<LspLocation> references(TextSnapshot doc, LspPosition pos) {
        if (doc == null || pos == null) return Collections.emptyList();

        String text = doc.getText();
        int offset = doc.toOffset(pos);
        if (offset < 0 || offset > text.length()) return Collections.emptyList();

        // 1. CSS Variable references: --custom-prop
        String varName = extractCssVariableAtOffset(text, offset);
        if (varName != null) {
            return findCssVariableReferences(varName);
        }

        // 2. Class / ID selector references in HTML/JS/TS
        String selector = extractSelectorAtOffset(text, offset);
        if (selector == null) return Collections.emptyList();

        String plainName = (selector.startsWith(".") || selector.startsWith("#"))
                ? selector.substring(1).trim()
                : selector.trim();
        if (plainName.isEmpty()) return Collections.emptyList();
        boolean isId = selector.startsWith("#");

        final int maxRefs = 100;
        List<LspLocation> result = new ArrayList<>();
        Set<String> allUris = getAllIndexedCssAndHtmlUris();

        for (String uri : allUris) {
            if (result.size() >= maxRefs) break;
            TextSnapshot otherDoc = getDocument(uri);
            if (otherDoc == null) continue;
            String otherText = otherDoc.getText();

            if (uri.endsWith(".html") || uri.endsWith(".htm")) {
                String searchTerm = isId ? "id=\"" + plainName + "\"" : plainName;
                if (searchTerm.isEmpty()) continue;
                int step = Math.max(1, searchTerm.length());
                int idx = otherText.indexOf(searchTerm);
                while (idx >= 0 && result.size() < maxRefs) {
                    LspPosition refPos = SymbolExtractor.offsetToPosition(otherText, idx);
                    result.add(new LspLocation(uri, new LspRange(refPos, new LspPosition(refPos.line, refPos.character + searchTerm.length()))));
                    idx = otherText.indexOf(searchTerm, idx + step);
                }
            } else if (uri.endsWith(".js") || uri.endsWith(".ts")) {
                String searchTerm = isId ? plainName : "." + plainName;
                if (searchTerm.isEmpty()) continue;
                int step = Math.max(1, searchTerm.length());
                int idx = otherText.indexOf(searchTerm);
                while (idx >= 0 && result.size() < maxRefs) {
                    LspPosition refPos = SymbolExtractor.offsetToPosition(otherText, idx);
                    result.add(new LspLocation(uri, new LspRange(refPos, new LspPosition(refPos.line, refPos.character + searchTerm.length()))));
                    idx = otherText.indexOf(searchTerm, idx + step);
                }
            }
        }
        return result;
    }

    private List<LspLocation> findCssVariableReferences(String varName) {
        List<LspLocation> results = new ArrayList<>();
        final int maxRefs = 150;
        Set<String> allUris = getAllIndexedCssAndHtmlUris();

        for (String uri : allUris) {
            if (results.size() >= maxRefs) break;
            TextSnapshot d = getDocument(uri);
            if (d == null) continue;
            String text = d.getText();
            if (!text.contains(varName)) continue;

            int step = Math.max(1, varName.length());
            int idx = text.indexOf(varName);
            while (idx >= 0 && results.size() < maxRefs) {
                boolean validStart = (idx == 0) || !isCssVarChar(text.charAt(idx - 1));
                boolean validEnd = (idx + varName.length() >= text.length()) || !isCssVarChar(text.charAt(idx + varName.length()));
                if (validStart && validEnd) {
                    results.add(new LspLocation(uri, d.toRange(idx, idx + varName.length())));
                }
                idx = text.indexOf(varName, idx + step);
            }
        }
        return results;
    }

    // -------------------------------------------------------------------------
    // Hover (LSP 3.17)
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
        int len = text.length();
        int offset = doc.toOffset(pos);
        if (offset < 0 || offset > len) return null;

        if (offset >= len && offset > 0) offset = len - 1;
        if (len == 0) return null;

        // Check CSS Variable hover
        String varName = extractCssVariableAtOffset(text, offset);
        if (varName != null) {
            String val = resolveCssVariableValue(varName, doc);
            String md;
            if (val != null && !val.isEmpty()) {
                md = "```css\n:root {\n  " + varName + ": " + val + ";\n}\n```\n\nCSS Custom Property";
            } else {
                md = "```css\n" + varName + "\n```\n\nCSS Custom Property";
            }
            int varStart = text.lastIndexOf(varName, offset);
            if (varStart == -1) varStart = offset;
            return new Hover(doc.toRange(varStart, varStart + varName.length()), md);
        }

        // Standard symbol boundary extraction
        int s = offset;
        while (s > 0 && isCssNameChar(text.charAt(s - 1))) {
            s--;
        }
        int e = offset;
        while (e < len && isCssNameChar(text.charAt(e))) {
            e++;
        }

        if (s >= 2 && text.charAt(s - 1) == ':' && text.charAt(s - 2) == ':') {
            s -= 2;
        } else if (s >= 1 && text.charAt(s - 1) == ':') {
            s -= 1;
        } else if (s >= 1 && text.charAt(s - 1) == '@') {
            s -= 1;
        } else if (s >= 1 && text.charAt(s - 1) == '.') {
            s -= 1;
        } else if (s >= 1 && text.charAt(s - 1) == '#') {
            s -= 1;
        }

        if (s >= e) return null;
        String word = text.substring(s, e).trim();
        if (word.isEmpty()) return null;

        String md = null;

        if (word.startsWith("@")) {
            md = CssDocumentationProvider.getAtRuleMarkdown(word);
        } else if (word.startsWith("::")) {
            md = CssDocumentationProvider.getPseudoElementMarkdown(word);
        } else if (word.startsWith(":")) {
            md = CssDocumentationProvider.getPseudoClassMarkdown(word);
        } else {
            boolean isFunction = false;
            int next = e;
            while (next < len && Character.isWhitespace(text.charAt(next))) next++;
            if (next < len && text.charAt(next) == '(') {
                isFunction = true;
            }

            if (isFunction) {
                md = CssDocumentationProvider.getFunctionMarkdown(word);
            }
            if (md == null) {
                md = CssDocumentationProvider.getDocForToken(word);
            }
            if (md == null) {
                md = HtmlDocumentationProvider.getElementMarkdown(word);
            }
            if (md == null) {
                StaticCompletionItem item = StaticCompletionLoader.getCssProperty(word);
                if (item != null) {
                    String detail = item.detail != null ? item.detail : "CSS Property";
                    StringBuilder sb = new StringBuilder("### `").append(item.label).append("`\n\n").append(detail);
                    if (item.values != null && item.values.length > 0) {
                        sb.append("\n\n**Common Values:** `").append(String.join("`, `", item.values)).append("`");
                    }
                    md = sb.toString();
                }
            }
        }

        if (md != null) {
            return new Hover(doc.toRange(s, e), md);
        }

        return null;
    }

    private String resolveCssVariableValue(String varName, TextSnapshot currentDoc) {
        if (currentDoc != null) {
            String text = currentDoc.getText();
            CssTokenStream stream = CssLexer.tokenize(text);
            CssSyntaxTree tree = CssParser.parse(stream, text);
            for (int i = 1; i < tree.nodeCount; i++) {
                if (tree.nodeType[i] == CssSyntaxTree.N_PROPERTY && varName.equals(tree.nodeName[i])) {
                    int sib = tree.nodeSibling[i];
                    if (sib > 0 && sib < tree.nodeCount && tree.nodeType[sib] == CssSyntaxTree.N_VALUE) {
                        return tree.nodeValue[sib];
                    }
                }
            }
        }

        WorkspaceIndexService wis = WorkspaceIndexService.getInstance();
        if (wis != null) {
            List<SymbolEntry> entries = wis.findSymbolsByPrefix(varName);
            for (SymbolEntry s : entries) {
                if (varName.equals(s.name) && s.detail != null && !s.detail.isEmpty()) {
                    return s.detail;
                }
            }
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
        if (doc == null || doc.getText().isEmpty()) return Collections.emptyList();

        String text = doc.getText();
        CssTokenStream stream = CssLexer.tokenize(text);
        CssSyntaxTree tree = CssParser.parse(stream, text);
        List<DocumentSymbol> result = new ArrayList<>();

        for (int i = 1; i < tree.nodeCount; i++) {
            if (token != null && token.isCancelled()) return Collections.emptyList();
            if (tree.nodeParent[i] != 0) continue;

            if (tree.nodeType[i] == CssSyntaxTree.N_AT_RULE) {
                String atName = getAtRuleHeader(tree, i, text);
                LspRange range = doc.toRange(tree.nodeStart[i], tree.nodeEnd[i]);
                List<DocumentSymbol> children = extractAtRuleChildren(tree, i, doc);
                result.add(new DocumentSymbol(atName, "", SymbolKind.NAMESPACE, null, range, range, children));
            } else if (tree.nodeType[i] == CssSyntaxTree.N_RULE) {
                String selector = getRuleSelector(tree, i, text);
                LspRange range = doc.toRange(tree.nodeStart[i], tree.nodeEnd[i]);
                List<DocumentSymbol> children = extractRuleDeclarations(tree, i, doc);
                result.add(new DocumentSymbol(selector, "", SymbolKind.CLASS, null, range, range, children));
            }
        }
        return result;
    }

    private static String getAtRuleHeader(CssSyntaxTree tree, int node, String text) {
        int child = tree.nodeChild[node];
        while (child != 0) {
            if (tree.nodeType[child] == CssSyntaxTree.N_SELECTOR) {
                String name = tree.nodeName[child];
                if (name != null && !name.isEmpty()) return name;
            }
            child = tree.nodeSibling[child];
        }
        int start = tree.nodeStart[node];
        int end = Math.min(tree.nodeEnd[node], text.length());
        int brace = text.indexOf('{', start);
        if (brace != -1 && brace < end) {
            return text.substring(start, brace).trim();
        }
        return "@rule";
    }

    private static String getRuleSelector(CssSyntaxTree tree, int node, String text) {
        int child = tree.nodeChild[node];
        while (child != 0) {
            if (tree.nodeType[child] == CssSyntaxTree.N_SELECTOR) {
                String name = tree.nodeName[child];
                if (name != null && !name.isEmpty()) return name;
            }
            child = tree.nodeSibling[child];
        }
        int start = tree.nodeStart[node];
        int end = Math.min(tree.nodeEnd[node], text.length());
        int brace = text.indexOf('{', start);
        if (brace != -1 && brace < end) {
            return text.substring(start, brace).trim();
        }
        return "rule";
    }

    private static List<DocumentSymbol> extractAtRuleChildren(CssSyntaxTree tree, int atNode, TextSnapshot doc) {
        String text = doc.getText();
        List<DocumentSymbol> children = new ArrayList<>();
        int child = tree.nodeChild[atNode];
        while (child != 0) {
            if (tree.nodeType[child] == CssSyntaxTree.N_RULE) {
                String selector = getRuleSelector(tree, child, text);
                LspRange range = doc.toRange(tree.nodeStart[child], tree.nodeEnd[child]);
                List<DocumentSymbol> decls = extractRuleDeclarations(tree, child, doc);
                children.add(new DocumentSymbol(selector, "", SymbolKind.CLASS, null, range, range, decls));
            }
            child = tree.nodeSibling[child];
        }
        return children;
    }

    private static List<DocumentSymbol> extractRuleDeclarations(CssSyntaxTree tree, int ruleNode, TextSnapshot doc) {
        List<DocumentSymbol> decls = new ArrayList<>();
        int child = tree.nodeChild[ruleNode];
        while (child != 0) {
            if (tree.nodeType[child] == CssSyntaxTree.N_DECLARATION) {
                int propNode = tree.nodeChild[child];
                String propName = null;
                String propVal = null;
                while (propNode != 0) {
                    if (tree.nodeType[propNode] == CssSyntaxTree.N_PROPERTY) {
                        propName = tree.nodeName[propNode];
                    } else if (tree.nodeType[propNode] == CssSyntaxTree.N_VALUE) {
                        propVal = tree.nodeValue[propNode];
                    }
                    propNode = tree.nodeSibling[propNode];
                }
                if (propName != null) {
                    LspRange range = doc.toRange(tree.nodeStart[child], tree.nodeEnd[child]);
                    decls.add(new DocumentSymbol(propName, propVal != null ? propVal : "", SymbolKind.PROPERTY, null, range, range, Collections.emptyList()));
                }
            }
            child = tree.nodeSibling[child];
        }
        return decls;
    }

    // -------------------------------------------------------------------------
    // Document Color & Color Presentation (LSP 3.17)
    // -------------------------------------------------------------------------

    @Override
    public List<ColorInformation> documentColor(DocumentColorParams params, CancellationToken token) {
        if (params == null || params.textDocument == null) return Collections.emptyList();
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null || doc.getText().isEmpty()) return Collections.emptyList();

        String text = doc.getText();
        List<ColorInformation> result = new ArrayList<>();
        CssTokenStream stream = CssLexer.tokenize(text);
        CssSyntaxTree tree = CssParser.parse(stream, text);

        for (int i = 1; i < tree.nodeCount; i++) {
            if (token != null && token.isCancelled()) return Collections.emptyList();
            if (tree.nodeType[i] == CssSyntaxTree.N_VALUE) {
                String val = tree.nodeValue[i];
                if (val == null || val.isEmpty()) continue;
                int valStart = tree.nodeStart[i];

                Matcher hexMatcher = HEX_COLOR_PAT.matcher(val);
                while (hexMatcher.find()) {
                    String hex = hexMatcher.group();
                    if (CssLinter.isValidHexColor(hex)) {
                        Color c = parseHexColor(hex);
                        if (c != null) {
                            result.add(new ColorInformation(doc.toRange(valStart + hexMatcher.start(), valStart + hexMatcher.end()), c));
                        }
                    }
                }

                Matcher rgbMatcher = RGB_COLOR_PAT.matcher(val);
                while (rgbMatcher.find()) {
                    try {
                        float r = clamp01(Integer.parseInt(rgbMatcher.group(1)) / 255.0f);
                        float g = clamp01(Integer.parseInt(rgbMatcher.group(2)) / 255.0f);
                        float b = clamp01(Integer.parseInt(rgbMatcher.group(3)) / 255.0f);
                        float a = rgbMatcher.group(4) != null ? clamp01(Float.parseFloat(rgbMatcher.group(4))) : 1.0f;
                        result.add(new ColorInformation(doc.toRange(valStart + rgbMatcher.start(), valStart + rgbMatcher.end()), new Color(r, g, b, a)));
                    } catch (Throwable ignored) {
                    }
                }

                Matcher hslMatcher = HSL_COLOR_PAT.matcher(val);
                while (hslMatcher.find()) {
                    try {
                        float h = Float.parseFloat(hslMatcher.group(1));
                        float s = clamp01(Float.parseFloat(hslMatcher.group(2)) / 100.0f);
                        float l = clamp01(Float.parseFloat(hslMatcher.group(3)) / 100.0f);
                        float a = hslMatcher.group(4) != null ? clamp01(Float.parseFloat(hslMatcher.group(4))) : 1.0f;
                        float[] rgb = hslToRgb(h, s, l);
                        result.add(new ColorInformation(doc.toRange(valStart + hslMatcher.start(), valStart + hslMatcher.end()), new Color(rgb[0], rgb[1], rgb[2], a)));
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return result;
    }

    private static Color parseHexColor(String hex) {
        try {
            int len = hex.length();
            if (len == 4) {
                float r = Integer.parseInt("" + hex.charAt(1) + hex.charAt(1), 16) / 255.0f;
                float g = Integer.parseInt("" + hex.charAt(2) + hex.charAt(2), 16) / 255.0f;
                float b = Integer.parseInt("" + hex.charAt(3) + hex.charAt(3), 16) / 255.0f;
                return new Color(r, g, b, 1.0f);
            } else if (len == 5) {
                float r = Integer.parseInt("" + hex.charAt(1) + hex.charAt(1), 16) / 255.0f;
                float g = Integer.parseInt("" + hex.charAt(2) + hex.charAt(2), 16) / 255.0f;
                float b = Integer.parseInt("" + hex.charAt(3) + hex.charAt(3), 16) / 255.0f;
                float a = Integer.parseInt("" + hex.charAt(4) + hex.charAt(4), 16) / 255.0f;
                return new Color(r, g, b, a);
            } else if (len == 7) {
                float r = Integer.parseInt(hex.substring(1, 3), 16) / 255.0f;
                float g = Integer.parseInt(hex.substring(3, 5), 16) / 255.0f;
                float b = Integer.parseInt(hex.substring(5, 7), 16) / 255.0f;
                return new Color(r, g, b, 1.0f);
            } else if (len == 9) {
                float r = Integer.parseInt(hex.substring(1, 3), 16) / 255.0f;
                float g = Integer.parseInt(hex.substring(3, 5), 16) / 255.0f;
                float b = Integer.parseInt(hex.substring(5, 7), 16) / 255.0f;
                float a = Integer.parseInt(hex.substring(7, 9), 16) / 255.0f;
                return new Color(r, g, b, a);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    @Override
    public List<ColorPresentation> colorPresentation(ColorPresentationParams params, CancellationToken token) {
        if (params == null || params.color == null || params.range == null) return Collections.emptyList();
        Color c = params.color;
        LspRange range = params.range;

        List<ColorPresentation> presentations = new ArrayList<>(3);

        int r = Math.round(clamp01(c.red) * 255.0f);
        int g = Math.round(clamp01(c.green) * 255.0f);
        int b = Math.round(clamp01(c.blue) * 255.0f);
        int a = Math.round(clamp01(c.alpha) * 255.0f);

        String hex = (a == 255)
                ? String.format(Locale.US, "#%02x%02x%02x", r, g, b)
                : String.format(Locale.US, "#%02x%02x%02x%02x", r, g, b, a);
        presentations.add(new ColorPresentation(hex, new TextEdit(range, hex)));

        String rgb = (c.alpha >= 0.999f)
                ? String.format(Locale.US, "rgb(%d, %d, %d)", r, g, b)
                : String.format(Locale.US, "rgba(%d, %d, %d, %.2f)", r, g, b, c.alpha);
        presentations.add(new ColorPresentation(rgb, new TextEdit(range, rgb)));

        float[] hsl = rgbToHsl(c.red, c.green, c.blue);
        int h = Math.round(hsl[0]);
        int s = Math.round(hsl[1] * 100.0f);
        int l = Math.round(hsl[2] * 100.0f);
        String hslStr = (c.alpha >= 0.999f)
                ? String.format(Locale.US, "hsl(%d, %d%%, %d%%)", h, s, l)
                : String.format(Locale.US, "hsla(%d, %d%%, %d%%, %.2f)", h, s, l, c.alpha);
        presentations.add(new ColorPresentation(hslStr, new TextEdit(range, hslStr)));

        return presentations;
    }

    private static float clamp01(float v) {
        return Math.max(0.0f, Math.min(1.0f, v));
    }

    private static float[] rgbToHsl(float r, float g, float b) {
        float max = Math.max(r, Math.max(g, b));
        float min = Math.min(r, Math.min(g, b));
        float h, s, l = (max + min) / 2.0f;
        if (max == min) {
            h = 0.0f;
            s = 0.0f;
        } else {
            float d = max - min;
            s = l > 0.5f ? d / (2.0f - max - min) : d / (max + min);
            if (max == r) {
                h = ((g - b) / d + (g < b ? 6.0f : 0.0f));
            } else if (max == g) {
                h = ((b - r) / d + 2.0f);
            } else {
                h = ((r - g) / d + 4.0f);
            }
            h *= 60.0f;
        }
        return new float[]{h, s, l};
    }

    private static float[] hslToRgb(float h, float s, float l) {
        float r, g, b;
        if (s == 0.0f) {
            r = g = b = l;
        } else {
            float q = l < 0.5f ? l * (1.0f + s) : l + s - l * s;
            float p = 2.0f * l - q;
            r = hueToRgb(p, q, h / 360.0f + 1.0f / 3.0f);
            g = hueToRgb(p, q, h / 360.0f);
            b = hueToRgb(p, q, h / 360.0f - 1.0f / 3.0f);
        }
        return new float[]{clamp01(r), clamp01(g), clamp01(b)};
    }

    private static float hueToRgb(float p, float q, float t) {
        if (t < 0.0f) t += 1.0f;
        if (t > 1.0f) t -= 1.0f;
        if (t < 1.0f / 6.0f) return p + (q - p) * 6.0f * t;
        if (t < 1.0f / 2.0f) return q;
        if (t < 2.0f / 3.0f) return p + (q - p) * (2.0f / 3.0f - t) * 6.0f;
        return p;
    }

    // -------------------------------------------------------------------------
    // Formatting (LSP 3.17)
    // -------------------------------------------------------------------------

    @Override
    public List<TextEdit> formatting(DocumentFormattingParams params, CancellationToken token) {
        if (params == null || params.textDocument == null) return Collections.emptyList();
        TextSnapshot doc = getDocument(params.textDocument.uri);
        if (doc == null || doc.getText().isEmpty()) return Collections.emptyList();

        String text = doc.getText();
        String formatted = new CssFormatter().format(text);
        if (formatted != null && !text.endsWith("\n") && formatted.endsWith("\n")) {
            formatted = formatted.substring(0, formatted.length() - 1);
        }
        if (formatted == null || formatted.equals(text)) {
            return Collections.emptyList();
        }

        return Collections.singletonList(new TextEdit(doc.toRange(0, text.length()), formatted));
    }

    // -------------------------------------------------------------------------
    // Document / Index Helpers
    // -------------------------------------------------------------------------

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
            File f = new File(uri);
            if (f.exists() && f.isFile()) {
                String text = FileUtils.readFile(f);
                return new TextSnapshot(uri, 1, "css", text);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String extractCssVariableAtOffset(String text, int offset) {
        if (text == null || offset < 0 || offset > text.length()) return null;
        int len = text.length();
        if (offset >= len && offset > 0) offset = len - 1;

        int start = offset;
        while (start > 0 && isCssVarChar(text.charAt(start - 1))) {
            start--;
        }
        int end = offset;
        while (end < len && isCssVarChar(text.charAt(end))) {
            end++;
        }

        if (start < end) {
            String word = text.substring(start, end);
            if (word.startsWith("--")) {
                return word;
            }
        }
        return null;
    }

    private static boolean isCssVarChar(char c) {
        return Character.isLetterOrDigit(c) || c == '-' || c == '_';
    }

    private static boolean isCssNameChar(char c) {
        return Character.isLetterOrDigit(c) || c == '-' || c == '_';
    }

    private static final class ScoredVarSymbol {
        final SymbolEntry entry;
        final int score;

        ScoredVarSymbol(SymbolEntry entry, int score) {
            this.entry = entry;
            this.score = score;
        }
    }

    private List<SymbolEntry> filterAndRankVariables(List<SymbolEntry> allSymbols, String word) {
        if (allSymbols == null || allSymbols.isEmpty()) return Collections.emptyList();
        String query = word != null ? word.trim().toLowerCase(Locale.ROOT) : "";

        if (query.isEmpty() || query.equals("-") || query.equals("--")) {
            return allSymbols;
        }

        List<ScoredVarSymbol> scored = new ArrayList<>();
        for (SymbolEntry sym : allSymbols) {
            if (sym == null || sym.name == null) continue;
            int score = AutoCompleteEngine.computeFuzzyScore(sym.name, query);
            if (score > 0) {
                scored.add(new ScoredVarSymbol(sym, score));
            }
        }

        scored.sort((a, b) -> Integer.compare(b.score, a.score));

        List<SymbolEntry> results = new ArrayList<>(scored.size());
        for (ScoredVarSymbol s : scored) {
            results.add(s.entry);
        }
        return results;
    }

    private static boolean isTypingCssVariablePrefix(String text, int offset) {
        if (text == null || offset < 2) return false;
        int s = offset;
        while (s > 0 && isCssVarChar(text.charAt(s - 1))) {
            s--;
        }
        return text.substring(s, offset).startsWith("--");
    }

    private List<SymbolEntry> collectAllWorkspaceCssVariables(TextSnapshot currentDoc) {
        List<SymbolEntry> results = new ArrayList<>();
        Set<String> seenNames = new HashSet<>();

        if (currentDoc != null) {
            String text = currentDoc.getText();
            String uri = currentDoc.getUri();
            CssTokenStream stream = CssLexer.tokenize(text);
            CssSyntaxTree tree = CssParser.parse(stream, text);
            for (int i = 1; i < tree.nodeCount; i++) {
                if (tree.nodeType[i] == CssSyntaxTree.N_PROPERTY) {
                    String name = tree.nodeName[i];
                    if (name != null && name.startsWith("--") && seenNames.add(name)) {
                        String val = null;
                        int sib = tree.nodeSibling[i];
                        if (sib > 0 && sib < tree.nodeCount && tree.nodeType[sib] == CssSyntaxTree.N_VALUE) {
                            val = tree.nodeValue[sib];
                        }
                        LspRange range = currentDoc.toRange(tree.nodeStart[i], tree.nodeEnd[i]);
                        results.add(new SymbolEntry(name, uri, range, SymbolEntry.KIND_CSS_VARIABLE, val));
                    }
                }
            }
        }

        WorkspaceIndexService wis = WorkspaceIndexService.getInstance();
        if (wis != null) {
            List<SymbolEntry> entries = wis.findSymbolsByPrefix("--");
            for (SymbolEntry s : entries) {
                if (s.name != null && s.name.startsWith("--") && seenNames.add(s.name)) {
                    results.add(s);
                }
            }
        }

        if (projectIndex != null) {
            for (String uri : projectIndex.getAllUris()) {
                if (uri.endsWith(".css") || uri.endsWith(".scss") || uri.endsWith(".less")) {
                    List<SymbolEntry> syms = projectIndex.getFileSymbols(uri);
                    if (syms != null) {
                        for (SymbolEntry s : syms) {
                            if (s.name != null && s.name.startsWith("--") && seenNames.add(s.name)) {
                                results.add(s);
                            }
                        }
                    }
                }
            }
        }

        return results;
    }

    private static LspLocation findCssVariableDeclarationInDoc(TextSnapshot doc, String varName) {
        if (doc == null) return null;
        String text = doc.getText();
        CssTokenStream stream = CssLexer.tokenize(text);
        CssSyntaxTree tree = CssParser.parse(stream, text);
        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == CssSyntaxTree.N_PROPERTY) {
                String pName = tree.nodeName[i];
                if (varName.equals(pName)) {
                    int start = tree.nodeStart[i];
                    return new LspLocation(doc.getUri(), doc.toRange(start, start + varName.length()));
                }
            }
        }
        return null;
    }

    private Set<String> getAllIndexedCssUris() {
        Set<String> set = new HashSet<>(openDocs.keySet());
        if (projectIndex != null) {
            for (String uri : projectIndex.getAllUris()) {
                if (uri.endsWith(".css") || uri.endsWith(".scss") || uri.endsWith(".less")) {
                    set.add(uri);
                }
            }
        }
        WorkspaceIndexService wis = WorkspaceIndexService.getInstance();
        if (wis != null) {
            for (String uri : wis.getAllUris()) {
                if (uri.endsWith(".css") || uri.endsWith(".scss") || uri.endsWith(".less")) {
                    set.add(uri);
                }
            }
        }
        return set;
    }

    private Set<String> getAllIndexedCssAndHtmlUris() {
        Set<String> set = getAllIndexedCssUris();
        if (projectIndex != null) {
            for (String uri : projectIndex.getAllUris()) {
                if (uri.endsWith(".html") || uri.endsWith(".htm") || uri.endsWith(".js") || uri.endsWith(".ts")) {
                    set.add(uri);
                }
            }
        }
        WorkspaceIndexService wis = WorkspaceIndexService.getInstance();
        if (wis != null) {
            for (String uri : wis.getAllUris()) {
                if (uri.endsWith(".html") || uri.endsWith(".htm") || uri.endsWith(".js") || uri.endsWith(".ts")) {
                    set.add(uri);
                }
            }
        }
        return set;
    }

    private static String extractSelectorAtOffset(String text, int offset) {
        if (text == null || offset < 0 || offset > text.length()) return null;
        int start = offset;
        while (start > 0) {
            char c = text.charAt(start - 1);
            if (c == '.' || c == '#') {
                start--;
                break;
            } else if (c == '-' || c == '_' || Character.isLetterOrDigit(c)) {
                start--;
            } else {
                break;
            }
        }
        if (start >= text.length() || (text.charAt(start) != '.' && text.charAt(start) != '#')) {
            return null;
        }
        int end = start + 1;
        while (end < text.length()) {
            char c = text.charAt(end);
            if (c == '-' || c == '_' || Character.isLetterOrDigit(c)) {
                end++;
            } else {
                break;
            }
        }
        if (end > start + 1) {
            return text.substring(start, end);
        }
        return null;
    }

    private static String extractQuotedString(String str) {
        if (str == null) return null;
        int firstQuote = -1;
        char quoteChar = 0;
        for (int i = 0; i < str.length(); i++) {
            char c = str.charAt(i);
            if (c == '"' || c == '\'') {
                firstQuote = i;
                quoteChar = c;
                break;
            }
        }
        if (firstQuote != -1) {
            int secondQuote = str.indexOf(quoteChar, firstQuote + 1);
            if (secondQuote != -1) {
                return str.substring(firstQuote + 1, secondQuote);
            }
        }
        return null;
    }
}
