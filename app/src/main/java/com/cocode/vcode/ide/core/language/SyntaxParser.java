package com.cocode.vcode.ide.core.language;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.lsp.model.TextEdit;

/**
 * Zero-copy parser abstraction unifying pure-Java and native syntax engines.
 * Coordinates full and incremental AST construction across language modules.
 */
public interface SyntaxParser extends AutoCloseable {

    /**
     * Returns the LSP language identifier serviced by this parser (e.g. "javascript", "typescript").
     */
    @NonNull
    String getLanguageId();

    /**
     * Parses the full document source from scratch or reusing prior state if feasible.
     *
     * @param source zero-copy text source
     * @param oldResult prior parse result, if available
     * @return non-null parse result wrapping AST and native handles
     */
    @NonNull
    ParseResult parse(@NonNull TextSource source, @Nullable ParseResult oldResult);

    /**
     * Performs an incremental re-parse following a single text modification.
     *
     * @param source updated document source
     * @param edit text modification description
     * @param oldResult prior parse result holding AST and tree handle
     * @return updated parse result
     */
    @NonNull
    ParseResult parseIncremental(@NonNull TextSource source, @NonNull TextEdit edit, @NonNull ParseResult oldResult);

    @Override
    void close();
}
