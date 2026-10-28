package com.cocode.vcode.ide.core.extension;

import android.content.Context;

import androidx.annotation.NonNull;

import com.cocode.vcode.ide.core.hover.CssHoverProvider;
import com.cocode.vcode.ide.core.language.JavaSyntaxParser;
import com.cocode.vcode.ide.core.language.SyntaxParser;
import com.cocode.vcode.ide.core.language.base.SyntaxHighlighter;
import com.cocode.vcode.ide.core.language.css.CssSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.treesitter.NativeTreeSitterBridge;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterSyntaxParser;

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
        if (NativeTreeSitterBridge.isAvailable()) {
            return new TreeSitterSyntaxHighlighter(context, getLanguageId(), new CssSyntaxHighlighter(context));
        }
        return new CssSyntaxHighlighter(context);
    }
}
