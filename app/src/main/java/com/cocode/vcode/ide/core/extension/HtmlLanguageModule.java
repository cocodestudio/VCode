package com.cocode.vcode.ide.core.extension;

import androidx.annotation.NonNull;

import com.cocode.vcode.ide.core.hover.HtmlHoverProvider;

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
    public com.cocode.vcode.ide.core.language.SyntaxParser createParser() {
        if (com.cocode.vcode.ide.core.language.treesitter.NativeTreeSitterBridge.isAvailable()) {
            try {
                com.cocode.vcode.ide.core.language.treesitter.TreeSitterSyntaxParser parser =
                        new com.cocode.vcode.ide.core.language.treesitter.TreeSitterSyntaxParser(getLanguageId());
                if (parser.isNativeActive()) {
                    return parser;
                }
            } catch (Throwable ignored) {
            }
        }
        return new com.cocode.vcode.ide.core.language.JavaSyntaxParser(getLanguageId());
    }
}
