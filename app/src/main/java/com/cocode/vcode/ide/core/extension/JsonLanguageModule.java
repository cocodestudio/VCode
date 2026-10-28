package com.cocode.vcode.ide.core.extension;

import android.content.Context;

import androidx.annotation.NonNull;

import com.cocode.vcode.ide.core.hover.JsonHoverProvider;
import com.cocode.vcode.ide.core.language.JavaSyntaxParser;
import com.cocode.vcode.ide.core.language.SyntaxParser;
import com.cocode.vcode.ide.core.language.base.SyntaxHighlighter;
import com.cocode.vcode.ide.core.language.json.JsonSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.treesitter.NativeTreeSitterBridge;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterSyntaxParser;

import java.util.Arrays;

/**
 * Language module for JSON documents (.json, .jsonc).
 * Wraps {@link com.cocode.vcode.ide.core.lsp.servers.JsonLspServer} for schema-driven
 * property completion and strict syntax error linting.
 */
public final class JsonLanguageModule extends LegacyLspLanguageModule {

    public JsonLanguageModule() {
        super("json", Arrays.asList("json", "jsonc"));
    }

    @Override
    public void registerProviders(@NonNull LanguageServiceProviderRegistry registry) {
        super.registerProviders(registry);
        registry.registerHoverProvider("json", new JsonHoverProvider());
        registry.registerDocumentSymbolProvider("json", new com.cocode.vcode.ide.core.provider.JsonDocumentSymbolProvider());
        registry.registerFoldingRangeProvider("json", new com.cocode.vcode.ide.core.provider.JsonFoldingRangeProvider());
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
            return new TreeSitterSyntaxHighlighter(context, getLanguageId(), new JsonSyntaxHighlighter(context));
        }
        return new JsonSyntaxHighlighter(context);
    }
}
