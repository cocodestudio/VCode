package com.cocode.vcode.ide.core.language.md;

import com.cocode.vcode.ide.core.autocomplete.AutoCompleteEngine;
import com.cocode.vcode.ide.core.language.api.LanguageDescriptor;
import com.cocode.vcode.ide.core.language.api.LanguagePlugin;
import com.cocode.vcode.ide.core.language.base.BaseFormatter;
import com.cocode.vcode.ide.core.language.base.DomNode;
import com.cocode.vcode.ide.core.language.base.SyntaxColorPalette;
import com.cocode.vcode.ide.core.language.base.SyntaxHighlighter;
import com.cocode.vcode.ide.core.language.js.ParseResult;
import com.cocode.vcode.ide.core.lsp.LspServer;
import com.cocode.vcode.ide.core.lsp.ServerCapabilities;
import com.cocode.vcode.ide.core.lsp.index.IndexedParseState;
import com.cocode.vcode.ide.core.lsp.servers.MarkdownLspServer;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.provider.MarkdownDocumentSymbolProvider;
import com.cocode.vcode.ide.core.provider.MarkdownFoldingRangeProvider;

import java.io.File;

/**
 * Language plugin for Markdown documents (.md, .markdown).
 */
public final class MarkdownLanguagePlugin implements LanguagePlugin {

    private static final ServerCapabilities CAPABILITIES = new ServerCapabilities.Builder()
            .setHoverProvider(true)
            .setCompletionProvider(true)
            .setDefinitionProvider(true)
            .setReferencesProvider(true)
            .setDocumentSymbolProvider(true)
            .setCodeActionProvider(true)
            .setFormattingProvider(true)
            .setFoldingRangeProvider(true)
            .build();

    private static final LanguageDescriptor DESCRIPTOR = LanguageDescriptor.builder("markdown")
            .displayName("Markdown")
            .addAlias("md")
            .extensions("md", "markdown")
            .addMimeType("text/markdown")
            .blockComment("<!--", "-->")
            .triggerCharacters("[(#*`!|-/.\"<")
            .identifierPartRegex("[a-zA-Z0-9_-]")
            .defaultBracketPairs()
            .supportsFormatting(true)
            .supportsDiagnostics(true)
            .previewKind(LanguageDescriptor.PreviewKind.MARKDOWN)
            .hasTreeSitterGrammar(true)
            .fileType(FileType.MARKDOWN)
            .build();

    @NonNull
    @Override
    public LanguageDescriptor getDescriptor() {
        return DESCRIPTOR;
    }

    @NonNull
    @Override
    public LspServer createLspServer() {
        return new MarkdownLspServer();
    }

    @NonNull
    @Override
    public ServerCapabilities getServerCapabilities() {
        return CAPABILITIES;
    }

    @NonNull
    @Override
    public SyntaxHighlighter createHighlighter(@Nullable SyntaxColorPalette palette) {
        return wrapWithTreeSitter(palette, new MarkdownSyntaxHighlighter(palette));
    }

    @NonNull
    @Override
    public BaseFormatter createFormatter() {
        return new MarkdownFormatter();
    }

    @NonNull
    @Override
    public AutoCompleteEngine createAutoCompleteEngine() {
        return new MarkdownAutoCompleteEngine();
    }

    @Override
    public DomNode parseToDom(CharSequence text) {
        String src = text != null ? text.toString() : "";
        MdLineStream stream = MdLexer.lex(src);
        MdSyntaxTree tree = MdParser.parseBlocks(stream, src);
        return tree != null ? tree.toDomFile() : null;
    }

    @Override
    public IndexedParseState parseForDiagnostics(@Nullable File file,
                                                   @NonNull String text,
                                                   @Nullable Object existingTree) {
        MdLineStream stream = MdLexer.lex(text);
        MdSyntaxTree tree = MdParser.parseBlocks(stream, text);
        return new ParseResult(file, text, stream, tree);
    }

    @NonNull
    @Override
    public DocumentSymbolProvider createDocumentSymbolProvider() {
        return new MarkdownDocumentSymbolProvider();
    }

    @NonNull
    @Override
    public FoldingRangeProvider createFoldingRangeProvider() {
        return new MarkdownFoldingRangeProvider();
    }
}
