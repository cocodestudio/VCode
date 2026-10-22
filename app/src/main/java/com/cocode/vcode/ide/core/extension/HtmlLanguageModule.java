package com.cocode.vcode.ide.core.extension;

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
}
