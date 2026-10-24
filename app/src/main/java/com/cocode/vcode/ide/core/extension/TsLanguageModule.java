package com.cocode.vcode.ide.core.extension;

import androidx.annotation.NonNull;

import com.cocode.vcode.ide.core.language.JavaSyntaxParser;
import com.cocode.vcode.ide.core.language.SyntaxParser;
import com.cocode.vcode.ide.core.language.treesitter.NativeTreeSitterBridge;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterSyntaxParser;
import com.cocode.vcode.ide.core.lsp.FeatureFlags;

import java.util.Arrays;

/**
 * Language module for TypeScript documents (.ts, .mts, .cts).
 * Wraps {@link com.cocode.vcode.ide.core.lsp.servers.TsLspServer} for completions,
 * diagnostics, and symbol navigation.
 */
public final class TsLanguageModule extends LegacyLspLanguageModule {

    public TsLanguageModule() {
        super("typescript", Arrays.asList("ts", "mts", "cts"));
    }

    @Override
    public void registerProviders(@NonNull LanguageServiceProviderRegistry registry) {
        super.registerProviders(registry);
        registry.registerDocumentSymbolProvider("typescript", new com.cocode.vcode.ide.core.provider.JsDocumentSymbolProvider());
        registry.registerFoldingRangeProvider("typescript", new com.cocode.vcode.ide.core.provider.JsFoldingRangeProvider());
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
