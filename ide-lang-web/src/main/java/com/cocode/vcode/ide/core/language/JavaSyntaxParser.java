package com.cocode.vcode.ide.core.language;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.diagnostic.util.TokenStream;
import com.cocode.vcode.ide.core.language.js.JsLexer;
import com.cocode.vcode.ide.core.language.js.JsParser;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.ts.TsParser;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;

import java.util.Objects;

/**
 * Pure-Java fallback implementation of {@link SyntaxParser}.
 * Wraps existing {@link JsParser} and {@link TsParser} pipelines,
 * delegating incremental re-parses to full tokenization and AST construction.
 */
public class JavaSyntaxParser implements SyntaxParser {

    private final String languageId;

    public JavaSyntaxParser(@NonNull String languageId) {
        this.languageId = Objects.requireNonNull(languageId, "languageId must not be null");
    }

    public JavaSyntaxParser() {
        this("javascript");
    }

    @NonNull
    @Override
    public String getLanguageId() {
        return languageId;
    }

    @NonNull
    @Override
    public ParseResult parse(@NonNull TextSource source, @Nullable ParseResult oldResult) {
        String text = source.getText();
        JsSyntaxTree tree;
        if ("typescript".equalsIgnoreCase(languageId)) {
            tree = TsParser.parseFull(text);
        } else {
            TokenStream stream = JsLexer.tokenize(text);
            tree = JsParser.parseFull(text, stream);
        }

        if (tree == null) {
            tree = new JsSyntaxTree(64);
        }
        if (tree.nodesByOffset == null) {
            tree.buildNodesByOffset();
        }
        return new ParseResult(tree, 0L, false, null);
    }

    @NonNull
    @Override
    public ParseResult parse(@NonNull TextSource source,
                             @Nullable ParseResult oldResult,
                             @Nullable com.cocode.vcode.ide.core.lsp.CancellationToken token) {
        if (token != null && token.isCancelled()) {
            return (oldResult != null) ? oldResult : parse(source, oldResult);
        }
        return parse(source, oldResult);
    }

    @NonNull
    @Override
    public ParseResult parseIncremental(@NonNull TextSource source, @NonNull TextEdit edit, @NonNull ParseResult oldResult) {
        // Pure-Java parser performs a clean full parse on edit to prevent array corruption
        return parse(source, oldResult);
    }

    @NonNull
    @Override
    public ParseResult parseIncremental(@NonNull TextSource source,
                                        @NonNull TextEdit edit,
                                        @NonNull ParseResult oldResult,
                                        @Nullable com.cocode.vcode.ide.core.lsp.CancellationToken token) {
        if (token != null && token.isCancelled()) {
            return oldResult;
        }
        return parse(source, oldResult, token);
    }

    @Override
    public void close() {
        // Pure-Java parser retains no native resources
    }
}
