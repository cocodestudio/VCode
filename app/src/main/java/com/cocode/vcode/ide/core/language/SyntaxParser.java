package com.cocode.vcode.ide.core.language;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.OffsetIndexCache;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;
import com.cocode.vcode.ide.core.service.DocumentStore;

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
     * Parses document source with cooperative cancellation support.
     */
    @NonNull
    default ParseResult parse(@NonNull TextSource source,
                              @Nullable ParseResult oldResult,
                              @Nullable CancellationToken token) {
        return parse(source, oldResult);
    }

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

    /**
     * Performs an incremental re-parse with cooperative cancellation support.
     */
    @NonNull
    default ParseResult parseIncremental(@NonNull TextSource source,
                                         @NonNull TextEdit edit,
                                         @NonNull ParseResult oldResult,
                                         @Nullable CancellationToken token) {
        return parseIncremental(source, edit, oldResult);
    }

    /**
     * Performs an incremental re-parse directly from a document store edit diff.
     */
    @NonNull
    default ParseResult parseIncremental(@NonNull TextSource source,
                                         @NonNull DocumentStore.EditDiff editDiff,
                                         @NonNull ParseResult oldResult,
                                         @Nullable CancellationToken token) {
        OffsetIndexCache cache = source.getOffsetIndexCache();
        LspPosition startPos = (cache != null) ? cache.toPosition(editDiff.startOffset) : new LspPosition(0, 0);
        LspPosition endPos = (cache != null) ? cache.toPosition(editDiff.startOffset + editDiff.oldLength) : startPos;
        TextEdit edit = new TextEdit(new LspRange(startPos, endPos), editDiff.text);
        return parseIncremental(source, edit, oldResult, token);
    }

    @Override
    void close();
}
