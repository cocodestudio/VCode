package com.cocode.vcode.ide.core.provider;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.language.ParseResult;
import com.cocode.vcode.ide.core.language.treesitter.NativeTreeSitterBridge;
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
            ParseResult pr = null;
            try {
                pr = LanguageServiceFacade.getInstance()
                        .getOrComputeParseResult(snapshot.getUri(), snapshot, token);
            } catch (Throwable ignored) {
            }

            // Zero-copy direct native Tree-sitter query path
            if (pr != null && !pr.isClosed() && pr.getNativeTreeHandle() != 0L && NativeTreeSitterBridge.isAvailable()) {
                int[] nativeRanges = NativeTreeSitterBridge.nativeGetFoldingRanges(pr.getNativeTreeHandle());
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

                    // Extract embedded code block injections for sub-range folding
                    try {
                        com.cocode.vcode.ide.core.language.treesitter.EmbeddedTreeDescriptor[] injections =
                                NativeTreeSitterBridge.nativeExtractInjections(pr.getNativeTreeHandle());
                        if (injections != null && injections.length > 0) {
                            for (com.cocode.vcode.ide.core.language.treesitter.EmbeddedTreeDescriptor inj : injections) {
                                try {
                                    if (inj != null && inj.getNativeTreeHandle() != 0L) {
                                        int[] subRanges = NativeTreeSitterBridge.nativeGetFoldingRanges(inj.getNativeTreeHandle());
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
                                } finally {
                                    if (inj != null) {
                                        inj.close();
                                    }
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }

                    return ranges;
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
