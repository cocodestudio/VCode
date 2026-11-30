package com.cocode.vcode.ide.core.provider;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterNativePort;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.language.treesitter.EmbeddedSubTree;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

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
                        int[] nativeRanges = TreeSitterNativePort.Global.get().getFoldingRanges(lease.nativeTreePtr());
                        if (nativeRanges != null && nativeRanges.length > 0) {
                            List<FoldingRange> ranges = new ArrayList<>(nativeRanges.length / 2);
                            Set<Long> seen = new HashSet<>();
                            for (int i = 0; i < nativeRanges.length; i += 2) {
                                int startLine = nativeRanges[i];
                                int endLine = nativeRanges[i + 1];
                                if (endLine > startLine) {
                                    long key = (((long) startLine) << 32) | (endLine & 0xFFFFFFFFL);
                                    if (seen.add(key)) {
                                        ranges.add(new FoldingRange(startLine, endLine));
                                    }
                                }
                            }

                            for (EmbeddedSubTree inj : lease.embeddedTrees()) {
                                if (inj == null || inj.getNativeTreePtr() == 0L) {
                                    continue;
                                }
                                int[] subRanges = TreeSitterNativePort.Global.get().getFoldingRanges(inj.getNativeTreePtr());
                                if (subRanges != null) {
                                    for (int s = 0; s < subRanges.length; s += 2) {
                                        int sLine = subRanges[s];
                                        int eLine = subRanges[s + 1];
                                        if (eLine > sLine) {
                                            long key = (((long) sLine) << 32) | (eLine & 0xFFFFFFFFL);
                                            if (seen.add(key)) {
                                                ranges.add(new FoldingRange(sLine, eLine));
                                            }
                                        }
                                    }
                                }
                            }

                            return ranges;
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
                        if (i > fenceStart) {
                            ranges.add(new FoldingRange(fenceStart, i));
                        }
                        fenceStart = -1;
                    }
                }
            }

            return ranges;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }
}
