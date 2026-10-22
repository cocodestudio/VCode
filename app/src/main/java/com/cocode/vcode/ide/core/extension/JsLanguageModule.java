package com.cocode.vcode.ide.core.extension;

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
}
