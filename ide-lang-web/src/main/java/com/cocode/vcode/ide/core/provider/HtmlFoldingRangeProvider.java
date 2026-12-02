package com.cocode.vcode.ide.core.provider;

import com.cocode.vcode.ide.core.language.css.CssSyntaxTree;
import com.cocode.vcode.ide.core.language.html.HtmlLexer;
import com.cocode.vcode.ide.core.language.html.HtmlParser;
import com.cocode.vcode.ide.core.language.html.HtmlSyntaxTree;
import com.cocode.vcode.ide.core.language.html.HtmlTokenStream;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.ParseResult;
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
 * Computes code folding ranges for HTML documents.
 * Inspects multiline HTML elements, tags, embedded blocks, and comment blocks.
 */
public final class HtmlFoldingRangeProvider implements FoldingRangeProvider {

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
                            appendSupplementalRanges(text, snapshot, nativeRanges, token);
                            return FoldingRangeProvider.normalizeOutermostRanges(nativeRanges);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }

            HtmlTokenStream stream = HtmlLexer.tokenize(text);
            ParseResult result = HtmlParser.parse(text, stream);
            List<FoldingRange> ranges = new ArrayList<>();

            if (result != null && result.htmlTree != null && result.htmlTree.nodeCount > 1) {
                HtmlSyntaxTree tree = result.htmlTree;
                for (int i = 1; i < tree.nodeCount; i++) {
                    if (token != null && token.isCancelled()) return Collections.emptyList();
                    int type = tree.nodeType[i];
                    if (type == HtmlSyntaxTree.N_ELEMENT) {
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

            if (result != null && !result.embeddedResults.isEmpty()) {
                for (ParseResult.EmbeddedResult emb : result.embeddedResults) {
                    if (token != null && token.isCancelled()) return Collections.emptyList();
                    collectEmbeddedFallbackRanges(emb, text.length(), snapshot, ranges);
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
        if (text.contains("<!--")) {
            FoldingRangeProvider.extractDelimitedBlockComments(text, snapshot, "<!--", "-->", ranges, token);
        }
        if (text.contains("#region")) {
            FoldingRangeProvider.extractRegionMarkers(text, ranges, token);
        }
    }

    private static void collectEmbeddedFallbackRanges(@Nullable ParseResult.EmbeddedResult emb,
                                                      int textLen,
                                                      @NonNull TextSnapshot snapshot,
                                                      @NonNull List<FoldingRange> ranges) {
        if (emb == null || emb.result == null) {
            return;
        }
        // tokenizeRegion() produces document-absolute offsets, so nodeStart/nodeEnd are already global.
        ParseResult sub = emb.result;
        if (sub.tree != null && sub.tree.nodeCount > 1) {
            JsSyntaxTree jsTree = sub.tree;
            for (int i = 1; i < jsTree.nodeCount; i++) {
                if (JsFoldingRangeProvider.isFoldableType(jsTree.nodeType[i])) {
                    addEmbeddedRange(jsTree.nodeStart[i], jsTree.nodeEnd[i], textLen, snapshot, ranges);
                }
            }
        }
        if (sub.cssTree != null && sub.cssTree.nodeCount > 1) {
            CssSyntaxTree cssTree = sub.cssTree;
            for (int i = 1; i < cssTree.nodeCount; i++) {
                int t = cssTree.nodeType[i];
                if (t == CssSyntaxTree.N_RULE || t == CssSyntaxTree.N_AT_RULE) {
                    addEmbeddedRange(cssTree.nodeStart[i], cssTree.nodeEnd[i], textLen, snapshot, ranges);
                }
            }
        }
    }

    private static void addEmbeddedRange(int start,
                                         int end,
                                         int textLen,
                                         @NonNull TextSnapshot snapshot,
                                         @NonNull List<FoldingRange> ranges) {
        if (start < 0 || end <= start || end > textLen) {
            return;
        }
        int startLine = snapshot.toLine(start);
        int closingLine = snapshot.toLine(end - 1);
        int endLine = closingLine - 1;
        if (endLine > startLine) {
            ranges.add(new FoldingRange(startLine, endLine));
        }
    }
}
