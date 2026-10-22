package com.cocode.vcode.ide.core.extension;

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
}
