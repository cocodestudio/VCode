package com.cocode.vcode.ide.core.extension;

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
}
