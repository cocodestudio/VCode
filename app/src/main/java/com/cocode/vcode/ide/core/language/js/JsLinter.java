package com.cocode.vcode.ide.core.language.js;

import com.cocode.vcode.ide.core.diagnostic.util.TokenStream;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.language.treesitter.NativeTreeSitterBridge;
import com.cocode.vcode.ide.core.lsp.SymbolEntry;
import com.cocode.vcode.ide.core.lsp.SymbolExtractor;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Real-time linter for JavaScript, checking syntax errors, undefined variables, missing semicolons, and code quality.
 */
public class JsLinter {

    // Patterns compiled once
    // Entry point
    public static List<Problem> analyze(File file, String text) {
        return analyze(file, text, null);
    }

    public static List<Problem> analyze(File file, String text, WorkspaceIndex index) {
        return analyze(file, text, null, index);
    }

    public static AnalysisContext prepareContext(File file, String text, TokenStream mask, WorkspaceIndex index) {
        return prepareContext(file, text, mask, index, null);
    }

    /**
     * Prepares the lexical and AST analysis context for JavaScript and TypeScript files.
     * Reuses an existing pre-parsed JsSyntaxTree when supplied to avoid redundant parsing.
     */
    public static AnalysisContext prepareContext(File file, String text, TokenStream mask, WorkspaceIndex index, JsSyntaxTree existingTree) {
        if (mask == null) {
            mask = JsLexer.tokenize(text);
        }
        JsSyntaxTree tree;
        ScopeTree scopeTree;
        String filePath = file != null ? file.getAbsolutePath() : "";

        if (existingTree != null) {
            tree = existingTree;
            if (tree.nodesByOffset == null) {
                tree.buildNodesByOffset();
            }
            scopeTree = ScopeTree.build(tree);
            if (index != null && !filePath.isEmpty()) {
                ParseResult freshPr = new ParseResult(file, text, mask, tree, scopeTree, ParseResult.MODE_FULL);
                index.updateParseResult(filePath, freshPr);
                String langId = (filePath.endsWith(".ts") || filePath.endsWith(".tsx")) ? "typescript" : "javascript";
                index.updateDocumentSnapshot(filePath, text, langId);
                java.util.List<com.cocode.vcode.ide.core.lsp.SymbolEntry> syms =
                        com.cocode.vcode.ide.core.lsp.SymbolExtractor.extractJsSymbolsFromTree(filePath, text, tree);
                index.updateFileSymbols(filePath, syms);
            }
        } else if (index != null) {
            com.cocode.vcode.ide.core.language.js.ParseResult cached = !filePath.isEmpty() ? index.getParseResult(filePath) : null;
            if (cached != null && cached.tree != null && text.equals(cached.source)) {
                tree = cached.tree;
                if (tree.nodesByOffset == null) {
                    tree.buildNodesByOffset();
                }
                scopeTree = (cached.scopeTree != null) ? cached.scopeTree : ScopeTree.build(tree);
            } else {
                tree = resolveSyntaxTree(filePath, text, mask);
                if (tree != null) {
                    tree.buildNodesByOffset();
                }
                scopeTree = ScopeTree.build(tree);
                if (!filePath.isEmpty()) {
                    ParseResult freshPr = new ParseResult(file, text, mask, tree, scopeTree, ParseResult.MODE_FULL);
                    index.updateParseResult(filePath, freshPr);
                    String langId = (filePath.endsWith(".ts") || filePath.endsWith(".tsx")) ? "typescript" : "javascript";
                    index.updateDocumentSnapshot(filePath, text, langId);
                    java.util.List<com.cocode.vcode.ide.core.lsp.SymbolEntry> syms =
                            com.cocode.vcode.ide.core.lsp.SymbolExtractor.extractJsSymbolsFromTree(filePath, text, tree);
                    index.updateFileSymbols(filePath, syms);
                }
            }
        } else {
            tree = resolveSyntaxTree(filePath, text, mask);
            if (tree != null) {
                tree.buildNodesByOffset();
            }
            scopeTree = ScopeTree.build(tree);
        }
        return new AnalysisContext(tree, scopeTree, mask);
    }

    public static List<Problem> analyze(File file, String text, TokenStream mask, WorkspaceIndex index) {
        return analyze(file, text, mask, index, null);
    }

    public static List<Problem> analyze(File file, String text, TokenStream mask, WorkspaceIndex index, JsSyntaxTree existingTree) {
        if (text == null || text.trim().isEmpty()) return java.util.Collections.emptyList();

        List<Problem> problems = new ArrayList<>();
        AnalysisContext ctx = prepareContext(file, text, mask, index, existingTree);
        JsSemanticLinter.analyze(file, text, ctx.stream, ctx.tree, ctx.scopeTree, index, problems);

        return problems;
    }

    private static JsSyntaxTree resolveSyntaxTree(String filePath, String text, TokenStream mask) {
        if (NativeTreeSitterBridge.isAvailable() && filePath != null && !filePath.isEmpty()) {
            try (CstLease lease = LanguageServiceFacade.getInstance().acquireLatestCstLease(filePath)) {
                if (lease != null && !lease.isClosed()) {
                    JsSyntaxTree tsTree = lease.getJsSyntaxTree();
                    if (tsTree != null) {
                        return tsTree;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return JsParser.parseFull(text, mask);
    }

    public static class AnalysisContext {
        public final JsSyntaxTree tree;
        public final ScopeTree scopeTree;
        public final TokenStream stream;

        public AnalysisContext(JsSyntaxTree tree, ScopeTree scopeTree, TokenStream stream) {
            this.tree = tree;
            this.scopeTree = scopeTree;
            this.stream = stream;
        }
    }
}
