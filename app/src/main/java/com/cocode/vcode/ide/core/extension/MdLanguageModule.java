package com.cocode.vcode.ide.core.extension;

import android.content.Context;

import androidx.annotation.NonNull;

import com.cocode.vcode.ide.core.language.JavaSyntaxParser;
import com.cocode.vcode.ide.core.language.SyntaxParser;
import com.cocode.vcode.ide.core.language.base.SyntaxHighlighter;
import com.cocode.vcode.ide.core.language.md.MarkdownSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.treesitter.NativeTreeSitterBridge;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterSyntaxParser;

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
    public void registerProviders(@NonNull LanguageServiceProviderRegistry registry) {
        super.registerProviders(registry);
        registry.registerDocumentSymbolProvider("markdown", new com.cocode.vcode.ide.core.provider.MarkdownDocumentSymbolProvider());
        registry.registerFoldingRangeProvider("markdown", new com.cocode.vcode.ide.core.provider.MarkdownFoldingRangeProvider());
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
            return new TreeSitterSyntaxHighlighter(context, getLanguageId(), new MarkdownSyntaxHighlighter(context));
        }
        return new MarkdownSyntaxHighlighter(context);
    }
}
