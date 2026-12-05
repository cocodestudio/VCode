package com.cocode.vcode.ide.core.diagnostic;

import com.cocode.vcode.ide.core.diagnostic.analyzers.SyntaxMessageFormatter;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.diagnostic.util.LinterUtils;
import com.cocode.vcode.ide.core.language.css.CssSyntaxTree;
import com.cocode.vcode.ide.core.language.html.HtmlSyntaxTree;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.ParseResult;
import com.cocode.vcode.ide.core.language.json.JsonSyntaxTree;
import com.cocode.vcode.ide.core.language.md.MdSyntaxTree;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.index.IndexedParseState;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.vfs.VirtualFile;

/**
 * Fast-lane diagnostic rule extracting syntax errors directly from AST error nodes.
 * Executes on a 100 ms debounce to emit immediate red squiggles for malformed syntax.
 */
public class SyntaxErrorRule implements DiagnosticRule {

    public static final String ID = "syntax-error";

    @NonNull
    @Override
    public String getId() {
        return ID;
    }

    @NonNull
    @Override
    public String[] getSupportedLanguages() {
        return new String[]{"javascript", "typescript", "html", "css", "json", "markdown"};
    }

    @NonNull
    @Override
    public DiagnosticLane getLane() {
        return DiagnosticLane.FAST;
    }

    @Override
    public void check(@NonNull VirtualFile file,
                      @NonNull IndexedParseState state,
                      @NonNull DiagnosticCollector out,
                      @Nullable CancellationToken token) {
        if (!(state instanceof ParseResult)) return;
        ParseResult parse = (ParseResult) state;
        String text = parse.source != null ? parse.source : "";

        // 1. JavaScript / TypeScript AST syntax errors
        if (parse.tree != null) {
            JsSyntaxTree tree = parse.tree;
            for (int i = 1; i < tree.nodeCount; i++) {
                if (token != null && token.isCancelled()) return;
                if (tree.nodeType[i] == JsSyntaxTree.N_ERROR) {
                    int start = Math.max(0, Math.min(tree.nodeStart[i], text.length()));
                    int end = Math.max(start + 1, Math.min(tree.nodeEnd[i], text.length()));
                    String msg = tree.nodeName[i];
                    if (msg == null || msg.isEmpty() || msg.startsWith("Syntax error")) {
                        msg = SyntaxMessageFormatter.formatFromOffsets("javascript", text, start, end);
                    }
                    out.report(new Diagnostic(toRange(text, start, end), DiagnosticSeverity.ERROR, "SYNTAX_ERROR", "javascript", msg));
                }
            }
        }

        // 2. HTML AST syntax errors
        if (parse.htmlTree != null) {
            HtmlSyntaxTree htmlTree = parse.htmlTree;
            for (int i = 1; i < htmlTree.nodeCount; i++) {
                if (token != null && token.isCancelled()) return;
                if (htmlTree.nodeType[i] == HtmlSyntaxTree.N_ERROR) {
                    // Skip Unclosed tag errors here as they are handled by HtmlTagBalanceRule
                    if ("Unclosed".equals(htmlTree.nodeValue[i])) continue;

                    int start = Math.max(0, Math.min(htmlTree.nodeStart[i], text.length()));
                    int end = Math.max(start + 1, Math.min(htmlTree.nodeEnd[i], text.length()));
                    String msg = htmlTree.nodeName[i];
                    if (msg == null || msg.isEmpty() || msg.startsWith("Syntax error")) {
                        msg = SyntaxMessageFormatter.formatFromOffsets("html", text, start, end);
                    }
                    out.report(new Diagnostic(toRange(text, start, end), DiagnosticSeverity.ERROR, "SYNTAX_ERROR", "html", msg));
                }
            }
        }

        // 3. CSS AST syntax errors
        if (parse.cssTree != null) {
            CssSyntaxTree cssTree = parse.cssTree;
            for (int i = 1; i < cssTree.nodeCount; i++) {
                if (token != null && token.isCancelled()) return;
                if (cssTree.nodeType[i] == CssSyntaxTree.N_ERROR) {
                    int start = Math.max(0, Math.min(cssTree.nodeStart[i], text.length()));
                    int end = Math.max(start + 1, Math.min(cssTree.nodeEnd[i], text.length()));
                    String msg = cssTree.nodeName[i];
                    if (msg == null || msg.isEmpty() || msg.startsWith("Syntax error")) {
                        msg = SyntaxMessageFormatter.formatFromOffsets("css", text, start, end);
                    }
                    out.report(new Diagnostic(toRange(text, start, end), DiagnosticSeverity.ERROR, "SYNTAX_ERROR", "css", msg));
                }
            }
        }

        // 4. JSON AST syntax errors
        if (parse.jsonTree != null) {
            JsonSyntaxTree jsonTree = parse.jsonTree;
            for (int i = 1; i < jsonTree.nodeCount; i++) {
                if (token != null && token.isCancelled()) return;
                if (jsonTree.nodeType[i] == JsonSyntaxTree.N_ERROR) {
                    int start = Math.max(0, Math.min(jsonTree.nodeStart[i], text.length()));
                    int end = Math.max(start + 1, Math.min(jsonTree.nodeEnd[i], text.length()));
                    String msg = jsonTree.nodeName[i];
                    if (msg == null || msg.isEmpty() || msg.startsWith("Syntax error")) {
                        msg = SyntaxMessageFormatter.formatFromOffsets("json", text, start, end);
                    }
                    out.report(new Diagnostic(toRange(text, start, end), DiagnosticSeverity.ERROR, "JSON_SYNTAX_ERROR", "json", msg));
                }
            }
        }

        // 5. Markdown AST syntax errors
        if (parse.mdTree != null) {
            MdSyntaxTree mdTree = parse.mdTree;
            for (int i = 1; i < mdTree.nodeCount; i++) {
                if (token != null && token.isCancelled()) return;
                if (mdTree.nodeType[i] == MdSyntaxTree.N_ERROR) {
                    int start = Math.max(0, Math.min(mdTree.nodeStart[i], text.length()));
                    int end = Math.max(start + 1, Math.min(mdTree.nodeEnd[i], text.length()));
                    String msg = mdTree.nodeName[i];
                    if (msg == null || msg.isEmpty() || msg.startsWith("Syntax error")) {
                        msg = SyntaxMessageFormatter.formatFromOffsets("markdown", text, start, end);
                    }
                    out.report(new Diagnostic(toRange(text, start, end), DiagnosticSeverity.ERROR, "SYNTAX_ERROR", "markdown", msg));
                }
            }
        }
    }

    public static LspRange toRange(@NonNull String text, int startOffset, int endOffset) {
        int safeStart = Math.max(0, Math.min(startOffset, text.length()));
        int safeEnd = Math.max(safeStart, Math.min(endOffset, text.length()));
        int startLine = Math.max(0, LinterUtils.getLine(text, safeStart) - 1);
        int startCol = Math.max(0, LinterUtils.getColumn(text, safeStart) - 1);
        int endLine = Math.max(0, LinterUtils.getLine(text, safeEnd) - 1);
        int endCol = Math.max(0, LinterUtils.getColumn(text, safeEnd) - 1);
        return new LspRange(new LspPosition(startLine, startCol), new LspPosition(endLine, endCol));
    }
}
