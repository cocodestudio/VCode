package com.cocode.vcode.ide.core.extension;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.language.base.SyntaxHighlighter;

import java.util.List;

/**
 * Architectural contract for pluggable language intelligence modules.
 * Decouples language servers, parsers, and custom feature providers from the core editor.
 */
public interface LanguageModule {

    /**
     * Unique LSP language identifier for this module (e.g. "javascript", "html", "gitignore").
     */
    @NonNull
    String getLanguageId();

    /**
     * List of file extensions handled by this module (without leading dot, e.g. "js", "html").
     */
    @NonNull
    List<String> getFileExtensions();

    /**
     * Registers completion, diagnostic, hover, definition, code action, and synchronization
     * providers with the unified registry.
     *
     * @param registry target provider registry
     */
    void registerProviders(@NonNull LanguageServiceProviderRegistry registry);

    /**
     * Creates a syntax parser instance configured for this language module.
     *
     * @return configured syntax parser
     */
    @NonNull
    default com.cocode.vcode.ide.core.language.SyntaxParser createParser() {
        return new com.cocode.vcode.ide.core.language.JavaSyntaxParser(getLanguageId());
    }

    /**
     * Creates a syntax highlighter instance configured for this language module.
     *
     * @param context Android application context for resource resolution
     * @return configured syntax highlighter, or null if unsupported
     */
    @Nullable
    default SyntaxHighlighter createHighlighter(@NonNull Context context) {
        return null;
    }
}
