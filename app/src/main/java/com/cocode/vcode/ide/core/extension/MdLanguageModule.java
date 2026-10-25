package com.cocode.vcode.ide.core.extension;

import java.util.Arrays;

/**
 * Language module for Markdown documents (.md, .markdown).
 * Wraps {@link com.cocode.vcode.ide.core.lsp.servers.MarkdownLspServer} for heading
 * structures, snippet completions, and document navigation.
 */
public final class MdLanguageModule extends LegacyLspLanguageModule {

    public MdLanguageModule() {
        super("markdown", Arrays.asList("md", "markdown"));
    }

    @Override
    public void registerProviders(@androidx.annotation.NonNull LanguageServiceProviderRegistry registry) {
        super.registerProviders(registry);
        registry.registerDocumentSymbolProvider("markdown", new com.cocode.vcode.ide.core.provider.MarkdownDocumentSymbolProvider());
        registry.registerFoldingRangeProvider("markdown", new com.cocode.vcode.ide.core.provider.MarkdownFoldingRangeProvider());
    }

    @androidx.annotation.NonNull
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
