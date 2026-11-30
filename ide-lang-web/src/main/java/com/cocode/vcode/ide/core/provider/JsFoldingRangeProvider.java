package com.cocode.vcode.ide.core.provider;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.language.js.JsCstSupport;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterNativePort;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.diagnostic.util.TokenStream;
import com.cocode.vcode.ide.core.language.js.JsLexer;
import com.cocode.vcode.ide.core.language.js.JsParser;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Computes code folding ranges for JavaScript and TypeScript documents.
 * Inspects block statements, class definitions, function bodies, object literals,
 * interfaces, enums, and multiline block comments using the shared AST.
 */
public final class JsFoldingRangeProvider implements FoldingRangeProvider {

    private static final ThreadLocal<FastLongSet> SEEN_RANGES_CACHE = ThreadLocal.withInitial(FastLongSet::new);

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
            JsSyntaxTree tree = null;
            try (CstLease lease = LanguageServiceFacade.getInstance()
                    .acquireCstLease(snapshot.getUri(), snapshot, token)) {
                if (lease != null && !lease.isClosed()) {
                    if (lease.nativeTreePtr() != 0L && TreeSitterNativePort.Global.get().isAvailable()) {
                        int[] nativeRanges = TreeSitterNativePort.Global.get().getFoldingRanges(lease.nativeTreePtr());
                        if (nativeRanges != null && nativeRanges.length > 0) {
                            List<FoldingRange> ranges = new ArrayList<>(nativeRanges.length / 2);
                            FastLongSet seenRanges = SEEN_RANGES_CACHE.get();
                            seenRanges.clear();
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
                            if (text.contains("/*")) {
                                extractBlockComments(text, snapshot, ranges, seenRanges, token);
                            }
                            return ranges;
                        }
                    }
                    tree = JsCstSupport.tree(lease);
                }
            } catch (Throwable ignored) {
            }
            if (tree == null) {
                TokenStream tokens = JsLexer.tokenize(text);
                tree = JsParser.parseFull(text, tokens);
            }

            List<FoldingRange> ranges = new ArrayList<>(Math.min(tree != null ? tree.nodeCount : 64, 256));
            FastLongSet seenRanges = SEEN_RANGES_CACHE.get();
            seenRanges.clear();

            if (tree != null && tree.nodeCount > 1) {
                for (int i = 1; i < tree.nodeCount; i++) {
                    if (token != null && token.isCancelled()) return Collections.emptyList();
                    int type = tree.nodeType[i];
                    if (isFoldableType(type)) {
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

            // Extract multiline block comments (/* ... */) if present
            if (text.contains("/*")) {
                extractBlockComments(text, snapshot, ranges, seenRanges, token);
            }

            return ranges;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    private static boolean isFoldableType(int type) {
        return type == JsSyntaxTree.N_BLOCK
                || type == JsSyntaxTree.N_CLASS_DECL
                || type == JsSyntaxTree.N_OBJECT_LITERAL
                || type == JsSyntaxTree.N_INTERFACE
                || type == JsSyntaxTree.N_ENUM;
    }

    private static void extractBlockComments(String text,
                                            TextSnapshot snapshot,
                                            List<FoldingRange> ranges,
                                            FastLongSet seenRanges,
                                            @Nullable CancellationToken token) {
        int idx = 0;
        int len = text.length();
        while (idx < len - 1) {
            if (token != null && token.isCancelled()) return;
            int commentStart = text.indexOf("/*", idx);
            if (commentStart == -1) break;
            int commentEnd = text.indexOf("*/", commentStart + 2);
            if (commentEnd == -1) {
                commentEnd = len;
            } else {
                commentEnd += 2;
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

    /**
     * Minimal open-addressing primitive long set to eliminate Long boxing overhead.
     */
    private static final class FastLongSet {
        private final long[] table = new long[2048];
        private final int mask = 2047;

        void clear() {
            java.util.Arrays.fill(table, 0L);
        }

        boolean add(long val) {
            if (val == 0L) return false;
            int idx = (int) ((val ^ (val >>> 16)) & mask);
            while (table[idx] != 0L) {
                if (table[idx] == val) return false;
                idx = (idx + 1) & mask;
            }
            table[idx] = val;
            return true;
        }
    }
}
