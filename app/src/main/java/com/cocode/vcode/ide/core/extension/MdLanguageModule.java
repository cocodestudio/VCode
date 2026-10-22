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
}
