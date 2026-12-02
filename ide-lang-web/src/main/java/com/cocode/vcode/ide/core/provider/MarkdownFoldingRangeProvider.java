package com.cocode.vcode.ide.core.provider;

import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.language.treesitter.EmbeddedSubTree;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterNativePort;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Computes code folding ranges for Markdown documents (.md, .markdown).
 * Detects fenced code blocks, multi-line list blocks, and heading sections
 * using native Tree-sitter queries with a pure-Java scanning fallback.
 */
public final class MarkdownFoldingRangeProvider implements FoldingRangeProvider {

    @NonNull
    @Override
    public List<FoldingRange> provideFoldingRanges(@NonNull TextSnapshot snapshot,
                                                   @Nullable CancellationToken token) {
        if (token != null && token.isCancelled()) {
            return Collections.emptyList();
        }
        String text = snapshot.getText();
        if (text.isEmpty()) {
            return Collections.emptyList();
        }

        try {
            if (TreeSitterNativePort.Global.get().isAvailable()) {
                try (CstLease lease = LanguageServiceFacade.getInstance()
                        .acquireCstLease(snapshot.getUri(), snapshot, token)) {
                    if (lease != null && !lease.isClosed() && lease.nativeTreePtr() != 0L) {
                        List<FoldingRange> nativeRanges = new ArrayList<>();
                        if (FoldingRangeProvider.collectNativeRanges(lease.nativeTreePtr(), nativeRanges)) {
                            for (EmbeddedSubTree inj : lease.embeddedTrees()) {
                                if (inj != null && inj.getNativeTreePtr() != 0L) {
                                    FoldingRangeProvider.collectNativeRanges(inj.getNativeTreePtr(), nativeRanges);
                                }
                            }
                            return FoldingRangeProvider.normalizeOutermostRanges(nativeRanges);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }

            // Fallback scanner: extract fenced code blocks (``` ... ```)
            List<FoldingRange> ranges = new ArrayList<>();
            String[] lines = text.split("\n", -1);
            int fenceStart = -1;

            for (int i = 0; i < lines.length; i++) {
                if (token != null && token.isCancelled()) return Collections.emptyList();
                String trimmed = lines[i].trim();
                if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                    if (fenceStart < 0) {
                        fenceStart = i;
                    } else {
                        int endLine = i - 1;
                        if (endLine > fenceStart) {
                            ranges.add(new FoldingRange(fenceStart, endLine));
                        }
                        fenceStart = -1;
                    }
                }
            }

            return FoldingRangeProvider.normalizeOutermostRanges(ranges);
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }
}
