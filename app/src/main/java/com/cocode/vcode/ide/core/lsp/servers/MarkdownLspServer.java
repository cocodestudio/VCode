package com.cocode.vcode.ide.core.lsp.servers;

import android.content.Context;

import com.cocode.vcode.ide.core.diagnostic.DiagnosticEngine;
import com.cocode.vcode.ide.core.diagnostic.util.LinterUtils;
import com.cocode.vcode.ide.core.language.ParseResult;
import com.cocode.vcode.ide.core.language.md.MarkdownAutoCompleteEngine;
import com.cocode.vcode.ide.core.language.md.MarkdownDocumentationProvider;
import com.cocode.vcode.ide.core.language.md.MarkdownFormatter;
import com.cocode.vcode.ide.core.language.md.MarkdownLinter;
import com.cocode.vcode.ide.core.language.md.MdLexer;
import com.cocode.vcode.ide.core.language.md.MdLineStream;
import com.cocode.vcode.ide.core.language.md.MdParser;
import com.cocode.vcode.ide.core.language.md.MdSyntaxTree;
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
 * In-process Language Server for Markdown files implementing full LSP 3.17 capabilities.
 */
public final class MarkdownLspServer implements LspServer {

    private static final Pattern LINK_PATTERN = Pattern.compile("(?<!!)\\[([^\\]]+)\\]\\(([^)]*)\\)");

    private static final ServerCapabilities CAPABILITIES = new ServerCapabilities.Builder()
            .setHoverProvider(true)
            .setCompletionProvider(true)
            .setDefinitionProvider(true)
            .setReferencesProvider(true)
            .setDocumentHighlightProvider(false)
            .setDocumentSymbolProvider(true)
            .setCodeActionProvider(true)
            .setFormattingProvider(true)
            .setRangeFormattingProvider(false)
            .setFoldingRangeProvider(true)
            .setSignatureHelpProvider(false)
            .setSemanticTokensProvider(false)
            .build();

    public static final String[][] CODE_BLOCK_LANGUAGES = MarkdownAutoCompleteEngine.CODE_BLOCK_LANGUAGES;

    private final MarkdownAutoCompleteEngine markdownEngine;
    private final ConcurrentHashMap<String, TextSnapshot> openDocs = new ConcurrentHashMap<>();
    private volatile boolean ready = false;
    private ProjectIndex projectIndex;

    public MarkdownLspServer(Context context) {
        this.markdownEngine = new MarkdownAutoCompleteEngine(context);
    }

    public MarkdownLspServer() {
        this(null);
    }

    // -------------------------------------------------------------------------
    // Lifecycle & Capabilities
    // -------------------------------------------------------------------------

    @Override
    public void initialize(ProjectIndex index) {
        this.projectIndex = index;
        this.ready = true;
    }

    @Override
    public void initialize(InitializeParams params) {
        this.ready = true;
        if (params != null && params.rootUri != null) {
            File root = uriToFile(params.rootUri);
            if (root != null) {
                markdownEngine.setWorkspaceRoot(root);
            }
        }
    }

    @Override
    public void shutdown() {
        this.ready = false;
        openDocs.clear();
    }

    @Override
    public boolean isReady() {
        return ready;
    }

    @Override
    public String getLanguageId() {
        return "markdown";
    }

    @Override
    public String getTriggerCharacters() {
        return "[(#*`!|-/.\"<";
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
        String langId = document.languageId != null ? document.languageId : "markdown";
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

        openDocs.put(document.uri, new TextSnapshot(document.uri, document.version, "markdown", currentText));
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

        File file = uriToFile(doc.getUri());
        if (file != null) {
            markdownEngine.setCurrentFile(file);
            File root = FileUtils.resolveProjectRoot(file);
            if (root != null) {
                markdownEngine.setWorkspaceRoot(root);
            }
        }

        List<CompletionItem> items = markdownEngine.getSuggestions(text, flatOffset);
        if (items == null || items.isEmpty()) return Collections.emptyList();

        List<CompletionItem> results = new ArrayList<>(items.size());
        for (CompletionItem ci : items) {
            if (token != null && token.isCancelled()) return Collections.emptyList();
            if (ci == null) continue;
            String label = ci.getLabel();
            String insertText = ci.getEffectiveInsertText();
            // Strip leading '#' for filter matching and edit replacement when typing right after '#'.
            String filterText = !insertText.isEmpty()
                    ? insertText.replaceFirst("^#", "")
                    : label.replaceFirst("^#", "");
            String editInsertText = insertText;
            if (ci.getReplaceLength() >= 0) {
                int startOff = Math.max(0, flatOffset - ci.getReplaceLength());
                if (editInsertText.startsWith("#") && startOff > 0 && text.charAt(startOff - 1) == '#') {
                    editInsertText = editInsertText.substring(1);
                }
            }
            results.add(ci.withResolvedTextEdit(doc, flatOffset, mapModelKind(ci.getType()), filterText, editInsertText));
        }
        return results;
    }

    private CompletionItemKind mapModelKind(CompletionItem.Type type) {
        if (type == null) return CompletionItemKind.TEXT;
        switch (type) {
            case KEYWORD:
                return CompletionItemKind.KEYWORD;
            case VALUE:
            case CSS_VALUE:
                return CompletionItemKind.REFERENCE;
            case SNIPPET:
                return CompletionItemKind.SNIPPET;
            case ATTRIBUTE:
            case CSS_PROPERTY:
            case JSON_KEY:
                return CompletionItemKind.PROPERTY;
            case FUNCTION:
            case BUILTIN:
                return CompletionItemKind.FUNCTION;
            case TAG:
                return CompletionItemKind.CLASS;
            case FILE:
                return CompletionItemKind.FILE;
            case FOLDER:
                return CompletionItemKind.FOLDER;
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
                    ParseResult pr = LanguageServiceFacade.getInstance()
                            .getOrComputeParseResult(uri, doc, null);
                    List<Problem> cstProblems = TreeSitterDiagnosticProvider.getProblems(docFile, pr, text);
                    if (cstProblems != null && !cstProblems.isEmpty()) {
                        problems.addAll(cstProblems);
                    }
                } catch (Throwable ignored) {
                }
            }
            List<Problem> mdProblems = MarkdownLinter.analyze(docFile, text);
            if (mdProblems != null) {
                problems.addAll(mdProblems);
            }
            List<Problem> deduped = DiagnosticEngine.deduplicateAndSort(docFile, problems);
            if (deduped == null || deduped.isEmpty()) return Collections.emptyList();

            List<Diagnostic> result = new ArrayList<>(deduped.size());
            for (Problem p : deduped) {
                Diagnostic d = Diagnostic.fromProblem(p, doc.getOffsetIndexCache());
                result.add(new Diagnostic(d.range, d.severity, d.code, "markdown", d.message, d.tags, d.data, d.customQuickFixes));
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
            Set<String> headingSlugs = new HashSet<>();
            MdLineStream stream = MdLexer.lex(text);
            MdSyntaxTree tree = MdParser.parseBlocks(stream, text);
            List<MdParser.HeadingSlug> slugs = MdParser.extractHeadingSlugs(tree, text);
            for (MdParser.HeadingSlug hs : slugs) {
                headingSlugs.add(hs.slug);
            }

            for (Diagnostic diag : params.context.diagnostics) {
                if (token != null && token.isCancelled()) break;
                String msg = diag.message != null ? diag.message : "";

                // 1. Create missing relative file
                if (msg.contains("Broken link: target file '") || msg.contains("Broken image link: target file '")) {
                    String missingPath = extractQuotedPath(msg);
                    if (!missingPath.isEmpty()) {
                        File docFile = uriToFile(uri);
                        File parent = docFile != null ? docFile.getParentFile() : null;
                        if (parent != null) {
                            File targetFile = new File(parent, missingPath);
                            String targetUri = targetFile.toURI().toString();
                            TextEdit initEdit = new TextEdit(new LspRange(0, 0, 0, 0),
                                    "# " + targetFile.getName() + "\n\n");
                            WorkspaceEdit wsEdit = new WorkspaceEdit(Collections.singletonMap(targetUri, Collections.singletonList(initEdit)));
                            actions.add(new CodeAction("Create missing file '" + missingPath + "'",
                                    CodeActionKind.QUICKFIX, Collections.singletonList(diag), true, wsEdit, null, null));
                        }
                    }
                }

                // 2. Fix broken anchor slug
                if (msg.contains("Broken anchor: '")) {
                    String brokenSlug = extractQuotedPath(msg);
                    if (brokenSlug.startsWith("#")) brokenSlug = brokenSlug.substring(1);
                    String bestSlug = findBestMatchingSlug(brokenSlug, headingSlugs);
                    if (bestSlug != null) {
                        int startOffset = doc.toOffset(diag.range.start);
                        int endOffset = doc.toOffset(diag.range.end);
                        if (startOffset >= 0 && endOffset > startOffset && endOffset <= text.length()) {
                            String linkSlice = text.substring(startOffset, endOffset);
                            int hashIdx = linkSlice.indexOf('#');
                            if (hashIdx >= 0) {
                                int anchorStart = startOffset + hashIdx;
                                int parenEnd = linkSlice.indexOf(')', hashIdx);
                                int anchorEnd = (parenEnd >= 0) ? startOffset + parenEnd : endOffset;

                                TextEdit edit = new TextEdit(doc.toRange(anchorStart, anchorEnd), "#" + bestSlug);
                                WorkspaceEdit wsEdit = new WorkspaceEdit(Collections.singletonMap(uri, Collections.singletonList(edit)));
                                actions.add(new CodeAction("Fix anchor to '#" + bestSlug + "'",
                                        CodeActionKind.QUICKFIX, Collections.singletonList(diag), true, wsEdit, null, null));
                            }
                        }
                    }
                }

                // 3. Close unclosed code block
                if (msg.contains("Unclosed code block")) {
                    LspPosition eof = doc.toPosition(text.length());
                    TextEdit edit = new TextEdit(new LspRange(eof, eof), "\n```\n");
                    WorkspaceEdit wsEdit = new WorkspaceEdit(Collections.singletonMap(uri, Collections.singletonList(edit)));
                    actions.add(new CodeAction("Close code block",
                            CodeActionKind.QUICKFIX, Collections.singletonList(diag), true, wsEdit, null, null));
                }
            }
        }
        return actions;
    }

    private static String extractQuotedPath(String msg) {
        if (msg == null) return "";
        int q1 = msg.indexOf('\'');
        if (q1 >= 0) {
            int q2 = msg.indexOf('\'', q1 + 1);
            if (q2 > q1) return msg.substring(q1 + 1, q2);
        }
        return "";
    }

    private static String findBestMatchingSlug(String targetSlug, Set<String> candidates) {
        if (candidates == null || candidates.isEmpty()) return null;
        String best = null;
        int bestDist = Integer.MAX_VALUE;
        for (String c : candidates) {
            if (c.contains(targetSlug) || targetSlug.contains(c)) {
                return c;
            }
            int dist = levenshtein(targetSlug, c);
            if (dist < bestDist && dist <= 4) {
                bestDist = dist;
                best = c;
            }
        }
        return best;
    }

    private static int levenshtein(String a, String b) {
        int[] costs = new int[b.length() + 1];
        for (int j = 0; j < costs.length; j++) costs[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            costs[0] = i;
            int nw = i - 1;
            for (int j = 1; j <= b.length(); j++) {
                int cj = Math.min(1 + Math.min(costs[j], costs[j - 1]),
                        a.charAt(i - 1) == b.charAt(j - 1) ? nw : nw + 1);
                nw = costs[j];
                costs[j] = cj;
            }
        }
        return costs[b.length()];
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

        Matcher lm = LINK_PATTERN.matcher(text);
        while (lm.find()) {
            if (offset >= lm.start() && offset <= lm.end()) {
                String label = lm.group(1);
                String target = lm.group(2).trim();

                StringBuilder sb = new StringBuilder();
                if (target.startsWith("#")) {
                    String slug = target.substring(1).trim().toLowerCase(Locale.ROOT);
                    sb.append("### Heading Anchor\n\n");
                    sb.append("**Target:** `").append(target).append("`\n\n");

                    MdLineStream stream = MdLexer.lex(text);
                    MdSyntaxTree tree = MdParser.parseBlocks(stream, text);
                    List<MdParser.HeadingSlug> slugs = MdParser.extractHeadingSlugs(tree, text);
                    for (MdParser.HeadingSlug hs : slugs) {
                        if (slug.equals(hs.slug)) {
                            sb.append("**Section:** ").append(hs.title).append(" (H").append(hs.level).append(")\n\n");
                            int nextLine = text.indexOf('\n', hs.startOffset);
                            if (nextLine != -1 && nextLine < text.length()) {
                                int lineEnd = text.indexOf('\n', nextLine + 1);
                                if (lineEnd == -1) lineEnd = text.length();
                                String preview = text.substring(nextLine + 1, lineEnd).trim();
                                if (!preview.isEmpty()) {
                                    sb.append("> ").append(preview).append("\n\n");
                                }
                            }
                            break;
                        }
                    }
                } else if (!target.startsWith("http://") && !target.startsWith("https://")) {
                    sb.append("### Relative File Link\n\n");
                    sb.append("**Path:** `").append(target).append("`\n\n");
                    File parent = new File(uri).getParentFile();
                    if (parent != null) {
                        File targetFile = new File(parent, target.split("\\s+")[0]);
                        if (targetFile.exists()) {
                            sb.append("**Status:** Exists on disk (").append(targetFile.length()).append(" bytes)\n\n");
                        } else {
                            sb.append("**Status:** Missing on disk\n\n");
                        }
                    }
                } else {
                    sb.append("### Markdown Link\n\n");
                    sb.append("**Target:** `").append(target).append("`\n\n");
                }

                sb.append("**Label:** ").append(label);
                return new Hover(MarkupContent.markdown(sb.toString()), doc.toRange(lm.start(), lm.end()));
            }
        }

        String md = MarkdownDocumentationProvider.getMarkdownDoc(text, offset);
        if (md != null) {
            return new Hover(MarkupContent.markdown(md), new LspRange(pos, pos));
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
        MdLineStream stream = MdLexer.lex(text);
        MdSyntaxTree tree = MdParser.parseBlocks(stream, text);
        if (tree == null) return Collections.emptyList();

        List<HeadingEntry> headings = new ArrayList<>();
        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == MdSyntaxTree.N_HEADER) {
                String title = tree.nodeName[i];
                if (title == null || title.isEmpty()) {
                    title = "Heading";
                }
                int level = Math.max(1, Math.min(6, tree.nodeExtra[i]));
                headings.add(new HeadingEntry(title, level, tree.nodeStart[i], tree.nodeEnd[i]));
            }
        }

        if (headings.isEmpty()) return Collections.emptyList();

        for (int i = 0; i < headings.size(); i++) {
            HeadingEntry curr = headings.get(i);
            int sectionEnd = text.length();
            for (int j = i + 1; j < headings.size(); j++) {
                HeadingEntry next = headings.get(j);
                if (next.level <= curr.level) {
                    sectionEnd = next.startOffset;
                    break;
                }
            }
            curr.sectionEnd = sectionEnd;
        }

        List<HeadingNode> roots = new ArrayList<>();
        List<HeadingNode> stack = new ArrayList<>();

        for (HeadingEntry h : headings) {
            if (token != null && token.isCancelled()) break;

            HeadingNode node = new HeadingNode(h);
            while (!stack.isEmpty() && stack.get(stack.size() - 1).entry.level >= h.level) {
                stack.remove(stack.size() - 1);
            }

            if (stack.isEmpty()) {
                roots.add(node);
            } else {
                stack.get(stack.size() - 1).children.add(node);
            }
            stack.add(node);
        }

        List<DocumentSymbol> rootSymbols = new ArrayList<>(roots.size());
        for (HeadingNode root : roots) {
            rootSymbols.add(toDocumentSymbol(doc, root));
        }

        return rootSymbols;
    }

    private static DocumentSymbol toDocumentSymbol(TextSnapshot doc, HeadingNode node) {
        List<DocumentSymbol> childSymbols = new ArrayList<>(node.children.size());
        for (HeadingNode child : node.children) {
            childSymbols.add(toDocumentSymbol(doc, child));
        }

        LspRange selRange = doc.toRange(node.entry.startOffset, node.entry.endOffset);
        LspRange fullRange = doc.toRange(node.entry.startOffset, node.entry.sectionEnd);

        return new DocumentSymbol(
                node.entry.title,
                "H" + node.entry.level,
                SymbolKind.STRING,
                null,
                fullRange,
                selRange,
                childSymbols
        );
    }

    private static class HeadingEntry {
        final String title;
        final int level;
        final int startOffset;
        final int endOffset;
        int sectionEnd;

        HeadingEntry(String title, int level, int startOffset, int endOffset) {
            this.title = title;
            this.level = level;
            this.startOffset = startOffset;
            this.endOffset = endOffset;
        }
    }

    private static class HeadingNode {
        final HeadingEntry entry;
        final List<HeadingNode> children = new ArrayList<>();

        HeadingNode(HeadingEntry entry) {
            this.entry = entry;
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
        String formatted = new MarkdownFormatter().format(text);
        if (formatted != null && !text.endsWith("\n") && formatted.endsWith("\n")) {
            formatted = formatted.substring(0, formatted.length() - 1);
        }
        if (formatted == null || formatted.equals(text)) return Collections.emptyList();

        return Collections.singletonList(new TextEdit(doc.toRange(0, text.length()), formatted));
    }

    // -------------------------------------------------------------------------
    // Go to Definition & References (LSP 3.17)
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
        if (doc == null || pos == null) {
            return null;
        }

        String text = doc.getText();
        String uri = doc.getUri();
        int offset = doc.toOffset(pos);
        if (offset < 0) {
            return null;
        }

        File docFile = uriToFile(uri);
        File parent = docFile != null ? docFile.getParentFile() : null;

        Matcher matcher = LINK_PATTERN.matcher(text);
        while (matcher.find()) {
            if (offset >= matcher.start() && offset <= matcher.end()) {
                String linkTarget = matcher.group(2).trim();

                // 1. Heading anchor jump
                if (linkTarget.startsWith("#")) {
                    String slug = linkTarget.substring(1).trim().toLowerCase(Locale.ROOT);
                    MdLineStream stream = MdLexer.lex(text);
                    MdSyntaxTree tree = MdParser.parseBlocks(stream, text);
                    List<MdParser.HeadingSlug> slugs = MdParser.extractHeadingSlugs(tree, text);
                    for (MdParser.HeadingSlug hs : slugs) {
                        if (slug.equals(hs.slug)) {
                            int hLine = LinterUtils.getLine(text, hs.startOffset) - 1;
                            return new LspLocation(uri, new LspRange(hLine, 0, hLine, 0));
                        }
                    }
                    return null;
                }

                if (linkTarget.startsWith("http://") || linkTarget.startsWith("https://")) {
                    return null;
                }

                // 2. Relative file jump
                if (parent == null) return null;
                String filePath = linkTarget.split("\\s+")[0];
                int anchorIndex = filePath.indexOf('#');
                if (anchorIndex != -1) {
                    filePath = filePath.substring(0, anchorIndex);
                }

                if (filePath.isEmpty()) {
                    return null;
                }

                File targetFile = new File(parent, filePath);
                if (targetFile.exists()) {
                    return new LspLocation(targetFile.getAbsolutePath(), new LspRange(0, 0, 0, 0));
                }
                return null;
            }
        }

        return null;
    }

    @Override
    public List<LspLocation> references(ReferenceParams params, CancellationToken token) {
        if (params == null || params.textDocument == null || params.position == null) return Collections.emptyList();
        if (token != null && token.isCancelled()) return Collections.emptyList();
        TextSnapshot doc = getDocument(params.textDocument.uri);
        return doc != null ? references(doc, params.position) : Collections.emptyList();
    }

    @Override
    public List<LspLocation> references(TextSnapshot doc, LspPosition pos) {
        if (doc == null || pos == null) {
            return Collections.emptyList();
        }

        String text = doc.getText();
        String uri = doc.getUri();
        int offset = doc.toOffset(pos);
        if (offset < 0) return Collections.emptyList();

        MdLineStream stream = MdLexer.lex(text);
        MdSyntaxTree tree = MdParser.parseBlocks(stream, text);
        List<MdParser.HeadingSlug> slugs = MdParser.extractHeadingSlugs(tree, text);
        String targetSlug = null;
        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == MdSyntaxTree.N_HEADER && offset >= tree.nodeStart[i] && offset <= tree.nodeEnd[i]) {
                for (MdParser.HeadingSlug hs : slugs) {
                    if (hs.startOffset == tree.nodeStart[i]) {
                        targetSlug = hs.slug;
                        break;
                    }
                }
                break;
            }
        }

        if (targetSlug == null) {
            Matcher matcher = LINK_PATTERN.matcher(text);
            while (matcher.find()) {
                if (offset >= matcher.start() && offset <= matcher.end()) {
                    String target = matcher.group(2).trim();
                    if (target.startsWith("#")) {
                        targetSlug = target.substring(1).trim().toLowerCase(Locale.ROOT);
                    }
                    break;
                }
            }
        }

        if (targetSlug == null || targetSlug.isEmpty()) {
            return Collections.emptyList();
        }

        List<LspLocation> locations = new ArrayList<>();
        Matcher matcher = LINK_PATTERN.matcher(text);
        while (matcher.find()) {
            String target = matcher.group(2).trim();
            if (target.startsWith("#")) {
                String slug = target.substring(1).trim().toLowerCase(Locale.ROOT);
                if (targetSlug.equals(slug)) {
                    int line = LinterUtils.getLine(text, matcher.start()) - 1;
                    int col = LinterUtils.getColumn(text, matcher.start()) - 1;
                    int len = matcher.end() - matcher.start();
                    locations.add(new LspLocation(uri, new LspRange(line, col, line, col + len)));
                }
            }
        }
        return locations;
    }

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
}
