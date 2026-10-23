package com.cocode.vcode.ide.core.extension;

import androidx.annotation.NonNull;

import com.cocode.vcode.ide.core.hover.JsonHoverProvider;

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
    }
}
