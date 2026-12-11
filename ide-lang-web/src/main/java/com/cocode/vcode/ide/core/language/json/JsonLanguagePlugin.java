package com.cocode.vcode.ide.core.language.json;

import com.cocode.vcode.ide.core.autocomplete.AutoCompleteEngine;
import com.cocode.vcode.ide.core.hover.JsonHoverProvider;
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
import com.cocode.vcode.ide.core.lsp.index.IndexedParseState;
import com.cocode.vcode.ide.core.lsp.servers.JsonLspServer;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.provider.JsonDocumentSymbolProvider;
import com.cocode.vcode.ide.core.provider.JsonFoldingRangeProvider;

import java.io.File;

/**
 * Language plugin for JSON and JSONC documents (.json, .jsonc, .webmanifest).
 */
public final class JsonLanguagePlugin implements LanguagePlugin {

    private static final ServerCapabilities CAPABILITIES = new ServerCapabilities.Builder()
            .setCompletionProvider(true)
            .setHoverProvider(true)
            .setDefinitionProvider(true)
            .setDocumentSymbolProvider(true)
            .setCodeActionProvider(true)
            .setFormattingProvider(true)
            .setRangeFormattingProvider(true)
            .setFoldingRangeProvider(true)
            .build();

    private static final LanguageDescriptor DESCRIPTOR = LanguageDescriptor.builder("json")
            .displayName("JSON")
            .addAlias("jsonc")
            .extensions("json", "jsonc", "webmanifest", "prettierrc", "eslintrc", "babelrc", "stylelintrc", "jshintrc", "swcrc")
            .addExactFileName(".prettierrc")
            .addExactFileName(".eslintrc")
            .addExactFileName(".babelrc")
            .addExactFileName(".stylelintrc")
            .addExactFileName(".jshintrc")
            .addExactFileName(".swcrc")
            .addMimeType("application/json")
            .triggerCharacters("\"':{[/\\.")
            .identifierPartRegex("[a-zA-Z0-9_$-]")
            .defaultBracketPairs()
            .supportsFormatting(true)
            .supportsDiagnostics(true)
            .hasTreeSitterGrammar(true)
            .fileType(FileType.JSON)
            .build();

    @NonNull
    @Override
    public LanguageDescriptor getDescriptor() {
        return DESCRIPTOR;
    }

    @NonNull
    @Override
    public LspServer createLspServer() {
        return new JsonLspServer();
    }

    @NonNull
    @Override
    public ServerCapabilities getServerCapabilities() {
        return CAPABILITIES;
    }

    @NonNull
    @Override
    public SyntaxHighlighter createHighlighter(@Nullable SyntaxColorPalette palette) {
        return wrapWithTreeSitter(palette, new JsonSyntaxHighlighter(palette));
    }

    @NonNull
    @Override
    public BaseFormatter createFormatter() {
        return new JsonFormatter();
    }

    @NonNull
    @Override
    public AutoCompleteEngine createAutoCompleteEngine() {
        return new JsonAutoCompleteEngine();
    }

    @Override
    public DomNode parseToDom(CharSequence text) {
        String src = text != null ? text.toString() : "";
        JsonTokenStream stream = JsonLexer.tokenize(src);
        JsonSyntaxTree tree = JsonParser.parse(stream, src);
        return tree != null ? tree.toDomFile() : null;
    }

    @Override
    public IndexedParseState parseForDiagnostics(@Nullable File file,
                                                   @NonNull String text,
                                                   @Nullable Object existingTree) {
        JsonTokenStream stream = JsonLexer.tokenize(text);
        JsonSyntaxTree tree = JsonParser.parse(stream, text);
        return new ParseResult(file, text, stream, tree);
    }

    @Override
    public SymbolIndexExtractor indexExtractor() {
        return new JsonSymbolIndexExtractor();
    }

    @NonNull
    @Override
    public HoverProvider createHoverProvider() {
        return new JsonHoverProvider();
    }

    @NonNull
    @Override
    public DocumentSymbolProvider createDocumentSymbolProvider() {
        return new JsonDocumentSymbolProvider();
    }

    @NonNull
    @Override
    public FoldingRangeProvider createFoldingRangeProvider() {
        return new JsonFoldingRangeProvider();
    }
}
