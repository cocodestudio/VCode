package com.cocode.vcode.ide.core.language.js;

import com.cocode.vcode.ide.core.autocomplete.AutoCompleteEngine;
import com.cocode.vcode.ide.core.diagnostic.util.TokenStream;
import com.cocode.vcode.ide.core.language.api.LanguageDescriptor;
import com.cocode.vcode.ide.core.language.api.LanguagePlugin;
import com.cocode.vcode.ide.core.language.api.SymbolIndexExtractor;
import com.cocode.vcode.ide.core.language.base.BaseFormatter;
import com.cocode.vcode.ide.core.language.base.DomNode;
import com.cocode.vcode.ide.core.language.base.SyntaxColorPalette;
import com.cocode.vcode.ide.core.language.base.SyntaxHighlighter;
import com.cocode.vcode.ide.core.lsp.LspServer;
import com.cocode.vcode.ide.core.lsp.ServerCapabilities;
import com.cocode.vcode.ide.core.lsp.SymbolEntry;
import com.cocode.vcode.ide.core.lsp.index.IndexedParseState;
import com.cocode.vcode.ide.core.lsp.servers.JsLspServer;
import com.cocode.vcode.ide.core.lsp.servers.JsSignatureParser;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.provider.JsDocumentSymbolProvider;
import com.cocode.vcode.ide.core.provider.JsFoldingRangeProvider;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.io.File;
import java.util.List;

/**
 * Language plugin for JavaScript documents (.js, .mjs, .cjs, .jsx).
 */
public final class JsLanguagePlugin implements LanguagePlugin {

    private static final LanguageDescriptor DESCRIPTOR = LanguageDescriptor.builder("javascript")
            .displayName("JavaScript")
            .addAlias("js")
            .addAlias("jsx")
            .extensions("js", "mjs", "cjs", "jsx")
            .addMimeType("text/javascript")
            .lineComment("//")
            .blockComment("/*", "*/")
            .triggerCharacters(".'\"`/@({*:<$")
            .identifierPartRegex("[a-zA-Z0-9_$]")
            .defaultBracketPairs()
            .autoClosePair('`', '`')
            .supportsFormatting(true)
            .supportsDiagnostics(true)
            .hasTreeSitterGrammar(true)
            .fileType(FileType.JAVASCRIPT)
            .build();

    @NonNull
    @Override
    public LanguageDescriptor getDescriptor() {
        return DESCRIPTOR;
    }

    @NonNull
    @Override
    public LspServer createLspServer() {
        return new JsLspServer();
    }

    @NonNull
    @Override
    public ServerCapabilities getServerCapabilities() {
        return ServerCapabilities.DEFAULT_WEB;
    }

    @NonNull
    @Override
    public SyntaxHighlighter createHighlighter(@Nullable SyntaxColorPalette palette) {
        return wrapWithTreeSitter(palette, new JsSyntaxHighlighter(palette));
    }

    @NonNull
    @Override
    public BaseFormatter createFormatter() {
        return new JsFormatter();
    }

    @NonNull
    @Override
    public AutoCompleteEngine createAutoCompleteEngine() {
        return new JsAutoCompleteEngine();
    }

    @Override
    public DomNode parseToDom(CharSequence text) {
        String src = text != null ? text.toString() : "";
        TokenStream stream = JsLexer.tokenize(src);
        JsSyntaxTree tree = JsParser.parseFull(src, stream);
        return tree != null ? tree.toDomFile() : null;
    }

    @Override
    public IndexedParseState parseForDiagnostics(@Nullable File file,
                                                   @NonNull String text,
                                                   @Nullable Object existingTree) {
        TokenStream tokens = JsLexer.tokenize(text);
        JsSyntaxTree tree = existingTree instanceof JsSyntaxTree
                ? (JsSyntaxTree) existingTree
                : JsParser.parseFull(text, tokens);
        if (tree != null && tree.nodesByOffset == null) {
            tree.buildNodesByOffset();
        }
        ScopeTree scopeTree = ScopeTree.build(tree);
        return new ParseResult(file, text, tokens, tree, scopeTree, ParseResult.MODE_FULL);
    }

    @Override
    public boolean shouldDisplaySignatureHelp(@Nullable String text,
                                               int openParen,
                                               int cursorOffset,
                                               boolean isTextChange,
                                               boolean isAlreadyVisible) {
        return text != null && JsSignatureParser.shouldTriggerSignatureHelp(
                text, openParen, cursorOffset, isTextChange, isAlreadyVisible);
    }

    @NonNull
    @Override
    public List<SymbolEntry> extractSymbols(@NonNull TextSnapshot snapshot) {
        return JsSymbolIndexExtractor.extractSymbols(snapshot);
    }

    @NonNull
    @Override
    public SymbolIndexExtractor indexExtractor() {
        return new JsSymbolIndexExtractor();
    }

    @NonNull
    @Override
    public DocumentSymbolProvider createDocumentSymbolProvider() {
        return new JsDocumentSymbolProvider();
    }

    @NonNull
    @Override
    public FoldingRangeProvider createFoldingRangeProvider() {
        return new JsFoldingRangeProvider();
    }
}
