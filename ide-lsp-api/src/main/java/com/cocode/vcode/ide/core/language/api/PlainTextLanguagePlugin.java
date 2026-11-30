package com.cocode.vcode.ide.core.language.api;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;

import com.cocode.vcode.ide.core.model.FileType;

/**
 * Fallback {@link LanguagePlugin} for plain text and log documents.
 */
public final class PlainTextLanguagePlugin implements LanguagePlugin {

    private static final LanguageDescriptor DESCRIPTOR = LanguageDescriptor.builder("plaintext")
            .displayName("Plain Text")
            .addAlias("text")
            .addAlias("txt")
            .extensions("txt", "log", "bak")
            .addMimeType("text/plain")
            .triggerCharacters("")
            .fileType(FileType.TEXT)
            .build();

    @NonNull
    @Override
    public LanguageDescriptor getDescriptor() {
        return DESCRIPTOR;
    }
}
