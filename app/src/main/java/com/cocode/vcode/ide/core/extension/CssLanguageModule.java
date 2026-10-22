package com.cocode.vcode.ide.core.extension;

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
}
