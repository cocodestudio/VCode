package com.cocode.vcode.ide.core.provider;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.language.api.LanguagePlugin;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.util.List;

/**
 * Capability provider for computing code folding ranges in a document.
 * Identifies block, class, element, and comment spans for folding and unfolding.
 */
@FunctionalInterface
public interface FoldingRangeProvider extends LanguagePlugin.FoldingRangeProvider {

    /**
     * Resolves folding ranges for the provided document snapshot.
     *
     * @param snapshot document buffer snapshot
     * @param token cancellation token for cooperative cancellation
     * @return list of folding ranges matching LSP specification
     */
    @NonNull
    List<FoldingRange> provideFoldingRanges(@NonNull TextSnapshot snapshot,
                                            @Nullable CancellationToken token);
}
