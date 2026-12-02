package com.cocode.vcode.ide.core.language.css;

import com.cocode.vcode.ide.core.autocomplete.AutoCompleteEngine;
import com.cocode.vcode.ide.core.hover.CssHoverProvider;
import com.cocode.vcode.ide.core.language.api.LanguageDescriptor;
import com.cocode.vcode.ide.core.language.api.LanguagePlugin;
import com.cocode.vcode.ide.core.language.api.SymbolIndexExtractor;
import com.cocode.vcode.ide.core.language.base.BaseFormatter;
import com.cocode.vcode.ide.core.language.base.DomNode;
import com.cocode.vcode.ide.core.language.base.SyntaxColorPalette;
import com.cocode.vcode.ide.core.language.base.SyntaxHighlighter;
import com.cocode.vcode.ide.core.language.js.ParseResult;
import com.cocode.vcode.ide.core.lsp.LspServer;
import com.cocode.vcode.ide.core.lsp.ServerCapabilities;
import com.cocode.vcode.ide.core.lsp.SymbolEntry;
import com.cocode.vcode.ide.core.lsp.index.IndexedParseState;
import com.cocode.vcode.ide.core.lsp.servers.CssLspServer;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.provider.CssDocumentSymbolProvider;
import com.cocode.vcode.ide.core.provider.CssFoldingRangeProvider;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.io.File;
import java.util.List;

/**
 * Language plugin for CSS, SCSS, and Less stylesheets (.css, .scss, .less).
 */
public final class CssLanguagePlugin implements LanguagePlugin {

    private static final ServerCapabilities CAPABILITIES = new ServerCapabilities.Builder()
            .setCompletionProvider(true)
            .setDefinitionProvider(true)
            .setReferencesProvider(true)
            .setFormattingProvider(true)
            .setRangeFormattingProvider(true)
            .setHoverProvider(true)
            .setDocumentSymbolProvider(true)
            .setFoldingRangeProvider(true)
            .build();

    private static final LanguageDescriptor DESCRIPTOR = LanguageDescriptor.builder("css")
            .displayName("CSS")
            .addAlias("scss")
            .addAlias("less")
            .extensions("css", "scss", "less")
            .addMimeType("text/css")
            .blockComment("/*", "*/")
            .triggerCharacters(".#:@-(!&/\"'$")
            .identifierPartRegex("[a-zA-Z0-9_-]")
            .defaultBracketPairs()
            .supportsFormatting(true)
            .supportsDiagnostics(true)
            .hasTreeSitterGrammar(true)
            .fileType(FileType.CSS)
            .addAdditionalFileType(FileType.SCSS)
            .build();

    @NonNull
    @Override
    public LanguageDescriptor getDescriptor() {
        return DESCRIPTOR;
    }

    @NonNull
    @Override
    public LspServer createLspServer() {
        return new CssLspServer();
    }

    @NonNull
    @Override
    public ServerCapabilities getServerCapabilities() {
        return CAPABILITIES;
    }

    @NonNull
    @Override
    public SyntaxHighlighter createHighlighter(@Nullable SyntaxColorPalette palette) {
        return wrapWithTreeSitter(palette, new CssSyntaxHighlighter(palette));
    }

    @NonNull
    @Override
    public BaseFormatter createFormatter() {
        return new CssFormatter();
    }

    @NonNull
    @Override
    public AutoCompleteEngine createAutoCompleteEngine() {
        return new CssAutoCompleteEngine();
    }

    @Override
    public DomNode parseToDom(CharSequence text) {
        String src = text != null ? text.toString() : "";
        CssTokenStream stream = CssLexer.tokenize(src);
        CssSyntaxTree tree = CssParser.parse(stream, src);
        return tree != null ? tree.toDomFile() : null;
    }

    @Override
    public IndexedParseState parseForDiagnostics(@Nullable File file,
                                                   @NonNull String text,
                                                   @Nullable Object existingTree) {
        CssTokenStream stream = CssLexer.tokenize(text);
        CssSyntaxTree tree = CssParser.parse(stream, text);
        return new ParseResult(file, text, stream, tree);
    }

    @NonNull
    @Override
    public List<SymbolEntry> extractSymbols(@NonNull TextSnapshot snapshot) {
        return CssSymbolIndexExtractor.extractSymbols(snapshot);
    }

    @NonNull
    @Override
    public SymbolIndexExtractor indexExtractor() {
        return new CssSymbolIndexExtractor();
    }

    @NonNull
    @Override
    public HoverProvider createHoverProvider() {
        return new CssHoverProvider();
    }

    @NonNull
    @Override
    public DocumentSymbolProvider createDocumentSymbolProvider() {
        return new CssDocumentSymbolProvider();
    }

    @NonNull
    @Override
    public FoldingRangeProvider createFoldingRangeProvider() {
        return new CssFoldingRangeProvider();
    }
}
