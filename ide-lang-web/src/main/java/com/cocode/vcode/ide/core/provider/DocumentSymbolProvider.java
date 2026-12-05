package com.cocode.vcode.ide.core.provider;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.language.api.LanguagePlugin;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.model.DocumentSymbol;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.util.List;

/**
 * Capability provider for extracting hierarchical document symbol outlines.
 * Walks AST representations to construct nested {@link DocumentSymbol} trees.
 */
@FunctionalInterface
public interface DocumentSymbolProvider extends LanguagePlugin.DocumentSymbolProvider {

    /**
     * Resolves the hierarchical outline symbols for the provided document snapshot.
     *
     * @param snapshot document buffer snapshot
     * @param token cancellation token for cooperative cancellation
     * @return hierarchical list of document symbols, or empty list
     */
    @NonNull
    List<DocumentSymbol> provideDocumentSymbols(@NonNull TextSnapshot snapshot,
                                                @Nullable CancellationToken token);
}
