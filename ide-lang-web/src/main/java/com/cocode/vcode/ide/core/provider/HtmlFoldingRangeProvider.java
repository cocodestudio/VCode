package com.cocode.vcode.ide.core.provider;

import com.cocode.vcode.ide.core.language.html.HtmlLexer;
import com.cocode.vcode.ide.core.language.html.HtmlParser;
import com.cocode.vcode.ide.core.language.html.HtmlSyntaxTree;
import com.cocode.vcode.ide.core.language.html.HtmlTokenStream;
import com.cocode.vcode.ide.core.language.js.ParseResult;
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
                            if (text.contains("<!--")) {
                                FoldingRangeProvider.extractDelimitedBlockComments(
                                        text, snapshot, "<!--", "-->", nativeRanges, token);
                            }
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

            if (text.contains("<!--")) {
                FoldingRangeProvider.extractDelimitedBlockComments(text, snapshot, "<!--", "-->", ranges, token);
            }

            return FoldingRangeProvider.normalizeOutermostRanges(ranges);
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }
}
