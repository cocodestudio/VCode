package com.cocode.vcode.ide.core.provider;

import com.cocode.vcode.ide.core.language.css.CssLexer;
import com.cocode.vcode.ide.core.language.css.CssParser;
import com.cocode.vcode.ide.core.language.css.CssSyntaxTree;
import com.cocode.vcode.ide.core.language.css.CssTokenStream;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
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
 * Computes code folding ranges for CSS stylesheets.
 * Inspects ruleset declaration blocks ({ ... }), at-rules (@media, @keyframes), and block comments.
 */
public final class CssFoldingRangeProvider implements FoldingRangeProvider {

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
                            appendSupplementalRanges(text, snapshot, nativeRanges, token);
                            return FoldingRangeProvider.normalizeOutermostRanges(nativeRanges);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }

            CssTokenStream stream = CssLexer.tokenize(text);
            CssSyntaxTree tree = CssParser.parse(stream, text);
            List<FoldingRange> ranges = new ArrayList<>();

            if (tree != null && tree.nodeCount > 1) {
                for (int i = 1; i < tree.nodeCount; i++) {
                    if (token != null && token.isCancelled()) return Collections.emptyList();
                    int type = tree.nodeType[i];
                    if (type == CssSyntaxTree.N_RULE || type == CssSyntaxTree.N_AT_RULE) {
                        int start = tree.nodeStart[i];
                        int end = tree.nodeEnd[i];
                        if (start >= 0 && end > start && end <= text.length()) {
                            int startLine = snapshot.toLine(start);
                            int closingLine = snapshot.toLine(end - 1);
                            int endLine = closingLine - 1;
                            if (endLine > startLine) {
                                ranges.add(new FoldingRange(startLine, endLine));
                            }
                        }
                    }
                }
            }

            appendSupplementalRanges(text, snapshot, ranges, token);

            return FoldingRangeProvider.normalizeOutermostRanges(ranges);
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    private static void appendSupplementalRanges(@NonNull String text,
                                                 @NonNull TextSnapshot snapshot,
                                                 @NonNull List<FoldingRange> ranges,
                                                 @Nullable CancellationToken token) {
        if (text.contains("/*")) {
            FoldingRangeProvider.extractDelimitedBlockComments(text, snapshot, "/*", "*/", ranges, token);
        }
        if (text.contains("#region")) {
            FoldingRangeProvider.extractRegionMarkers(text, ranges, token);
        }
    }
}
