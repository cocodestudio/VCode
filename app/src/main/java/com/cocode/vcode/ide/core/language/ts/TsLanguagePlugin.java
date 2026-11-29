package com.cocode.vcode.ide.core.language.ts;

import android.content.Context;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.autocomplete.AutoCompleteEngine;
import com.cocode.vcode.ide.core.diagnostic.util.TokenStream;
import com.cocode.vcode.ide.core.language.api.LanguageDescriptor;
import com.cocode.vcode.ide.core.language.api.LanguagePlugin;
import com.cocode.vcode.ide.core.language.api.SymbolIndexExtractor;
import com.cocode.vcode.ide.core.language.base.BaseFormatter;
import com.cocode.vcode.ide.core.language.base.DomNode;
import com.cocode.vcode.ide.core.language.base.SyntaxHighlighter;
import com.cocode.vcode.ide.core.language.base.SyntaxTreeDomAdapter;
import com.cocode.vcode.ide.core.language.js.JsLexer;
import com.cocode.vcode.ide.core.language.js.JsParser;
import com.cocode.vcode.ide.core.language.js.JsSymbolIndexExtractor;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.ParseResult;
import com.cocode.vcode.ide.core.language.js.ScopeTree;
import com.cocode.vcode.ide.core.lsp.LspServer;
import com.cocode.vcode.ide.core.lsp.ServerCapabilities;
import com.cocode.vcode.ide.core.lsp.SymbolEntry;
import com.cocode.vcode.ide.core.lsp.SymbolExtractor;
import com.cocode.vcode.ide.core.lsp.servers.TsLspServer;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.provider.JsDocumentSymbolProvider;
import com.cocode.vcode.ide.core.provider.JsFoldingRangeProvider;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.io.File;
import java.util.List;

/**
 * Language plugin for TypeScript and TSX documents (.ts, .tsx, .mts, .cts).
 */
public final class TsLanguagePlugin implements LanguagePlugin {

    private static final LanguageDescriptor DESCRIPTOR = LanguageDescriptor.builder("typescript")
            .displayName("TypeScript")
            .addAlias("ts")
            .addAlias("tsx")
            .extensions("ts", "tsx", "mts", "cts")
            .addMimeType("application/typescript")
            .lineComment("//")
            .blockComment("/*", "*/")
            .triggerCharacters(".'\"`/@({*:<$")
            .identifierPartRegex("[a-zA-Z0-9_$]")
            .defaultBracketPairs()
            .autoClosePair('`', '`')
            .supportsFormatting(true)
            .supportsDiagnostics(true)
            .hasTreeSitterGrammar(true)
            .fileType(FileType.TYPESCRIPT)
            .build();

    @NonNull
    @Override
    public LanguageDescriptor getDescriptor() {
        return DESCRIPTOR;
    }

    @NonNull
    @Override
    public LspServer createLspServer(@NonNull Context context) {
        return new TsLspServer(context);
    }

    @NonNull
    @Override
    public ServerCapabilities getServerCapabilities() {
        return ServerCapabilities.DEFAULT_WEB;
    }

    @NonNull
    @Override
    public SyntaxHighlighter createHighlighter(@NonNull Context context) {
        return wrapWithTreeSitter(context, new TsSyntaxHighlighter(context));
    }

    @NonNull
    @Override
    public BaseFormatter createFormatter() {
        return new TsFormatter();
    }

    @NonNull
    @Override
    public AutoCompleteEngine createAutoCompleteEngine(@NonNull Context context) {
        return new TsAutoCompleteEngine(context);
    }

    @Override
    public DomNode parseToDom(CharSequence text) {
        String src = text != null ? text.toString() : "";
        TokenStream stream = JsLexer.tokenize(src);
        JsSyntaxTree tree = JsParser.parseFull(src, stream);
        return SyntaxTreeDomAdapter.fromJs(tree, FileType.TYPESCRIPT);
    }

    @Override
    public ParseResult parseForDiagnostics(@Nullable File file,
                                           @NonNull String text,
                                           @Nullable JsSyntaxTree existingTree) {
        TokenStream tokens = JsLexer.tokenize(text);
        JsSyntaxTree tree = (existingTree != null) ? existingTree : JsParser.parseFull(text, tokens);
        if (tree != null && tree.nodesByOffset == null) {
            tree.buildNodesByOffset();
        }
        ScopeTree scopeTree = ScopeTree.build(tree);
        return new ParseResult(file, text, tokens, tree, scopeTree, ParseResult.MODE_FULL);
    }

    @NonNull
    @Override
    public List<SymbolEntry> extractSymbols(@NonNull TextSnapshot snapshot) {
        return SymbolExtractor.extractJsSymbols(snapshot);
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
