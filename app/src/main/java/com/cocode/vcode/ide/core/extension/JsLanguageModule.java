package com.cocode.vcode.ide.core.extension;

import androidx.annotation.NonNull;

import com.cocode.vcode.ide.core.language.JavaSyntaxParser;
import com.cocode.vcode.ide.core.language.SyntaxParser;
import com.cocode.vcode.ide.core.language.treesitter.NativeTreeSitterBridge;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterSyntaxParser;
import com.cocode.vcode.ide.core.lsp.FeatureFlags;

import java.util.Arrays;

/**
 * Language module for JavaScript documents (.js, .mjs, .cjs).
 * Wraps {@link com.cocode.vcode.ide.core.lsp.servers.JsLspServer} for completions,
 * scope-aware lint diagnostics, definition jumps, and refactorings.
 */
public final class JsLanguageModule extends LegacyLspLanguageModule {

    public JsLanguageModule() {
        super("javascript", Arrays.asList("js", "mjs", "cjs"));
    }

    @Override
    public void registerProviders(@NonNull LanguageServiceProviderRegistry registry) {
        super.registerProviders(registry);
        registry.registerDocumentSymbolProvider("javascript", new com.cocode.vcode.ide.core.provider.JsDocumentSymbolProvider());
        registry.registerFoldingRangeProvider("javascript", new com.cocode.vcode.ide.core.provider.JsFoldingRangeProvider());
    }

    @NonNull
    @Override
    public SyntaxParser createParser() {
        if (FeatureFlags.TREE_SITTER_PARSER_ENABLED && NativeTreeSitterBridge.isAvailable()) {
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
}
