package com.cocode.vcode.ide.core.extension;

import android.content.Context;

import androidx.annotation.NonNull;

import com.cocode.vcode.ide.core.hover.HtmlHoverProvider;
import com.cocode.vcode.ide.core.language.JavaSyntaxParser;
import com.cocode.vcode.ide.core.language.SyntaxParser;
import com.cocode.vcode.ide.core.language.base.SyntaxHighlighter;
import com.cocode.vcode.ide.core.language.html.HtmlSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.treesitter.NativeTreeSitterBridge;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterSyntaxParser;

import java.util.Arrays;

/**
 * Language module for HTML documents (.html, .htm).
 * Wraps {@link com.cocode.vcode.ide.core.lsp.servers.HtmlLspServer} for tag and attribute
 * autocomplete, unclosed element diagnostics, and embedded script/style projection.
 */
public final class HtmlLanguageModule extends LegacyLspLanguageModule {

    public HtmlLanguageModule() {
        super("html", Arrays.asList("html", "htm"));
    }

    @Override
    public void registerProviders(@NonNull LanguageServiceProviderRegistry registry) {
        super.registerProviders(registry);
        registry.registerHoverProvider("html", new HtmlHoverProvider());
        registry.registerDocumentSymbolProvider("html", new com.cocode.vcode.ide.core.provider.HtmlDocumentSymbolProvider());
        registry.registerFoldingRangeProvider("html", new com.cocode.vcode.ide.core.provider.HtmlFoldingRangeProvider());
    }

    @NonNull
    @Override
    public SyntaxParser createParser() {
        if (NativeTreeSitterBridge.isAvailable()) {
            try {
                TreeSitterSyntaxParser parser = new TreeSitterSyntaxParser(getLanguageId());
                if (parser.isNativeActive()) {
                    return parser;
                }
            } catch (Throwable ignored) {
            }
        }
        return new JavaSyntaxParser(getLanguageId());
    }

    @NonNull
    @Override
    public SyntaxHighlighter createHighlighter(@NonNull Context context) {
        // HtmlSyntaxHighlighter maintains complete multi-line state machines that correctly
        // tokenize embedded <style> (CSS) and <script> (JavaScript) blocks as well as inline
        // event handlers, angle brackets, and attribute value pairs.
        return new HtmlSyntaxHighlighter(context);
    }
}
