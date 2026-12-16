package com.cocode.vcode.ide.core.language.html;

import com.cocode.vcode.ide.core.autocomplete.AutoCompleteEngine;
import com.cocode.vcode.ide.core.hover.HtmlHoverProvider;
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
import com.cocode.vcode.ide.core.lsp.servers.HtmlLspServer;
import com.cocode.vcode.ide.core.lsp.servers.JsSignatureParser;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.provider.HtmlDocumentSymbolProvider;
import com.cocode.vcode.ide.core.provider.HtmlFoldingRangeProvider;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.io.File;
import java.util.List;

/**
 * Language plugin for HTML documents (.html, .htm).
 */
public final class HtmlLanguagePlugin implements LanguagePlugin {

    private static final ServerCapabilities CAPABILITIES = new ServerCapabilities.Builder()
            .setCompletionProvider(true)
            .setDefinitionProvider(true)
            .setReferencesProvider(true)
            .setFormattingProvider(true)
            .setHoverProvider(true)
            .setDocumentSymbolProvider(true)
            .setFoldingRangeProvider(true)
            .build();

    private static final LanguageDescriptor DESCRIPTOR = LanguageDescriptor.builder("html")
            .displayName("HTML")
            .addAlias("htm")
            .extensions("html", "htm")
            .addMimeType("text/html")
            .blockComment("<!--", "-->")
            .triggerCharacters("<'/\"!=:@-.*+^#&${")
            .identifierPartRegex("[a-zA-Z0-9_:-]")
            .defaultBracketPairs()
            .autoClosePair('<', '>')
            .embeddedHost(true)
            .supportsFormatting(true)
            .supportsDiagnostics(true)
            .hasTreeSitterGrammar(true)
            .previewKind(LanguageDescriptor.PreviewKind.HTML)
            .fileType(FileType.HTML)
            .build();

    @NonNull
    @Override
    public LanguageDescriptor getDescriptor() {
        return DESCRIPTOR;
    }

    @NonNull
    @Override
    public LspServer createLspServer() {
        return new HtmlLspServer();
    }

    @NonNull
    @Override
    public ServerCapabilities getServerCapabilities() {
        return CAPABILITIES;
    }

    @NonNull
    @Override
    public SyntaxHighlighter createHighlighter(@Nullable SyntaxColorPalette palette) {
        return new HtmlSyntaxHighlighter(palette);
    }

    @NonNull
    @Override
    public BaseFormatter createFormatter() {
        return new HtmlFormatter();
    }

    @NonNull
    @Override
    public AutoCompleteEngine createAutoCompleteEngine() {
        return new HtmlAutoCompleteEngine();
    }

    @Override
    public DomNode parseToDom(CharSequence text) {
        ParseResult res = HtmlParser.parse(text != null ? text.toString() : "");
        return res != null && res.htmlTree != null ? res.htmlTree.toDomFile() : null;
    }

    @Override
    public IndexedParseState parseForDiagnostics(@Nullable File file,
                                                   @NonNull String text,
                                                   @Nullable Object existingTree) {
        HtmlTokenStream stream = HtmlLexer.tokenize(text);
        return HtmlParser.parse(text, stream);
    }

    private final HtmlTagParser autoCloseTagParser = new HtmlTagParser();

    @Override
    public boolean shouldDisplaySignatureHelp(@Nullable String text,
                                               int openParen,
                                               int cursorOffset,
                                               boolean isTextChange,
                                               boolean isAlreadyVisible) {
        return text != null && JsSignatureParser.shouldTriggerSignatureHelp(
                text, openParen, cursorOffset, isTextChange, isAlreadyVisible);
    }

    @Nullable
    @Override
    public String resolveAutoCloseTagName(@NonNull String fullText, int cursorBeforeGt) {
        String tagName = autoCloseTagParser.getCurrentOpenTagName(fullText, cursorBeforeGt);
        if (tagName == null || tagName.isEmpty() || HtmlTagParser.isVoidElement(tagName)) {
            return null;
        }
        return tagName;
    }

    @NonNull
    @Override
    public List<SymbolEntry> extractSymbols(@NonNull TextSnapshot snapshot) {
        return HtmlSymbolIndexExtractor.extractSymbols(snapshot);
    }

    @NonNull
    @Override
    public SymbolIndexExtractor indexExtractor() {
        return new HtmlSymbolIndexExtractor();
    }

    @NonNull
    @Override
    public HoverProvider createHoverProvider() {
        return new HtmlHoverProvider();
    }

    @NonNull
    @Override
    public DocumentSymbolProvider createDocumentSymbolProvider() {
        return new HtmlDocumentSymbolProvider();
    }

    @NonNull
    @Override
    public FoldingRangeProvider createFoldingRangeProvider() {
        return new HtmlFoldingRangeProvider();
    }
}
