package com.cocode.vcode.ide.core.provider;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterNativePort;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.language.html.HtmlLexer;
import com.cocode.vcode.ide.core.language.html.HtmlParser;
import com.cocode.vcode.ide.core.language.html.HtmlSyntaxTree;
import com.cocode.vcode.ide.core.language.html.HtmlTokenStream;
import com.cocode.vcode.ide.core.language.js.ParseResult;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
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
                        int[] nativeRanges = TreeSitterNativePort.Global.get().getFoldingRanges(lease.nativeTreePtr());
                        if (nativeRanges != null && nativeRanges.length > 0) {
                            List<FoldingRange> ranges = new ArrayList<>(nativeRanges.length / 2);
                            Set<Long> seenRanges = new HashSet<>();
                            for (int i = 0; i < nativeRanges.length; i += 2) {
                                int startLine = nativeRanges[i];
                                int endLine = nativeRanges[i + 1];
                                if (endLine > startLine) {
                                    long key = (((long) startLine) << 32) | (endLine & 0xFFFFFFFFL);
                                    if (seenRanges.add(key)) {
                                        ranges.add(new FoldingRange(startLine, endLine));
                                    }
                                }
                            }
                            if (text.contains("<!--")) {
                                extractHtmlComments(text, snapshot, ranges, seenRanges, token);
                            }
                            return ranges;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }

            HtmlTokenStream stream = HtmlLexer.tokenize(text);
            ParseResult result = HtmlParser.parse(text, stream);
            List<FoldingRange> ranges = new ArrayList<>();
            Set<Long> seenRanges = new HashSet<>();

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
                            int endLine = snapshot.toLine(end);
                            if (endLine > startLine) {
                                long key = (((long) startLine) << 32) | (endLine & 0xFFFFFFFFL);
                                if (seenRanges.add(key)) {
                                    ranges.add(new FoldingRange(startLine, endLine));
                                }
                            }
                        }
                    }
                }
            }

            // Extract multiline HTML comments (<!-- ... -->) if present
            if (text.contains("<!--")) {
                extractHtmlComments(text, snapshot, ranges, seenRanges, token);
            }

            return ranges;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    private static void extractHtmlComments(String text,
                                            TextSnapshot snapshot,
                                            List<FoldingRange> ranges,
                                            Set<Long> seenRanges,
                                            @Nullable CancellationToken token) {
        int idx = 0;
        int len = text.length();
        while (idx < len - 3) {
            if (token != null && token.isCancelled()) return;
            int commentStart = text.indexOf("<!--", idx);
            if (commentStart == -1) break;
            int commentEnd = text.indexOf("-->", commentStart + 4);
            if (commentEnd == -1) {
                commentEnd = len;
            } else {
                commentEnd += 3;
            }

            int startLine = snapshot.toLine(commentStart);
            int endLine = snapshot.toLine(commentEnd);
            if (endLine > startLine) {
                long key = (((long) startLine) << 32) | (endLine & 0xFFFFFFFFL);
                if (seenRanges.add(key)) {
                    ranges.add(new FoldingRange(startLine, endLine, "comment"));
                }
            }
            idx = commentEnd;
        }
    }
}
