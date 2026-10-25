package com.cocode.vcode.ide.core.extension;

import androidx.annotation.NonNull;

import com.cocode.vcode.ide.core.hover.CssHoverProvider;

import java.util.Arrays;

/**
 * Language module for CSS documents (.css, .scss).
 * Wraps {@link com.cocode.vcode.ide.core.lsp.servers.CssLspServer} for CSS properties,
 * values, color picker hints, and selector completions.
 */
public final class CssLanguageModule extends LegacyLspLanguageModule {

    public CssLanguageModule() {
        super("css", Arrays.asList("css", "scss"));
    }

    @Override
    public void registerProviders(@NonNull LanguageServiceProviderRegistry registry) {
        super.registerProviders(registry);
        registry.registerHoverProvider("css", new CssHoverProvider());
        registry.registerDocumentSymbolProvider("css", new com.cocode.vcode.ide.core.provider.CssDocumentSymbolProvider());
        registry.registerFoldingRangeProvider("css", new com.cocode.vcode.ide.core.provider.CssFoldingRangeProvider());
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
