package com.cocode.vcode.ide.core.provider;

import com.cocode.vcode.ide.core.language.api.LanguagePlugin;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterNativePort;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
import com.cocode.vcode.ide.core.lsp.model.FoldingRangeKind;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.util.ArrayList;
import java.util.Collections;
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

    /**
     * Reads packed {@code (startLine, endLine)} pairs from a native Tree-sitter handle into {@code out}.
     *
     * @return true if the native query produced at least one pair
     */
    static boolean collectNativeRanges(long nativeTreePtr, @NonNull List<FoldingRange> out) {
        if (nativeTreePtr == 0L) {
            return false;
        }
        int[] nativeRanges = TreeSitterNativePort.Global.get().getFoldingRanges(nativeTreePtr);
        if (nativeRanges == null || nativeRanges.length < 2) {
            return false;
        }
        for (int i = 0; i + 1 < nativeRanges.length; i += 2) {
            int startLine = nativeRanges[i];
            int endLine = nativeRanges[i + 1];
            if (startLine >= 0 && endLine > startLine) {
                out.add(new FoldingRange(startLine, endLine));
            }
        }
        return true;
    }

    /**
     * Extracts delimited multiline block comments (such as {@code /* ... * /} or {@code <!-- ... -->}).
     * Keeps the closing line visible when non-whitespace code trails the closing token.
     */
    static void extractDelimitedBlockComments(@NonNull String text,
                                            @NonNull TextSnapshot snapshot,
                                            @NonNull String openToken,
                                            @NonNull String closeToken,
                                            @NonNull List<FoldingRange> out,
                                            @Nullable CancellationToken token) {
        int idx = 0;
        int len = text.length();
        int openLen = openToken.length();
        int closeLen = closeToken.length();
        while (idx <= len - openLen) {
            if (token != null && token.isCancelled()) {
                return;
            }
            int commentStart = text.indexOf(openToken, idx);
            if (commentStart == -1) {
                break;
            }
            int closeIdx = text.indexOf(closeToken, commentStart + openLen);
            boolean hasClose = closeIdx != -1;
            int commentEnd = hasClose ? (closeIdx + closeLen) : len;

            int startLine = snapshot.toLine(commentStart);
            int closingLine = snapshot.toLine(Math.max(commentStart, commentEnd - 1));
            int endLine = (hasClose && hasTrailingCodeOnLine(text, commentEnd))
                    ? closingLine - 1
                    : closingLine;
            if (endLine > startLine) {
                out.add(new FoldingRange(startLine, endLine, FoldingRangeKind.COMMENT));
            }
            idx = commentEnd;
        }
    }

    /**
     * Returns true when non-whitespace code follows {@code offsetAfterClose} before the next newline.
     */
    static boolean hasTrailingCodeOnLine(@NonNull String text, int offsetAfterClose) {
        int len = text.length();
        for (int i = Math.max(0, offsetAfterClose); i < len; i++) {
            char c = text.charAt(i);
            if (c == '\n') {
                return false;
            }
            if (c != ' ' && c != '\t' && c != '\r') {
                return true;
            }
        }
        return false;
    }

    /**
     * Sorts ranges by {@code startLine ASC, endLine DESC} and keeps only the outermost range per
     * {@code startLine} so gutter indicators and collapsed sets never collide.
     */
    @NonNull
    static List<FoldingRange> normalizeOutermostRanges(@Nullable List<FoldingRange> ranges) {
        if (ranges == null || ranges.isEmpty()) {
            return Collections.emptyList();
        }
        List<FoldingRange> valid = new ArrayList<>(ranges.size());
        for (int i = 0; i < ranges.size(); i++) {
            FoldingRange fr = ranges.get(i);
            if (fr != null && fr.startLine >= 0 && fr.endLine > fr.startLine) {
                valid.add(fr);
            }
        }
        if (valid.isEmpty()) {
            return Collections.emptyList();
        }
        valid.sort((a, b) -> {
            int startCmp = Integer.compare(a.startLine, b.startLine);
            if (startCmp != 0) {
                return startCmp;
            }
            int endCmp = Integer.compare(b.endLine, a.endLine);
            if (endCmp != 0) {
                return endCmp;
            }
            // Prefer typed ranges (e.g. "comment") over untyped native ranges on identical bounds.
            int aTyped = a.kind != null ? 0 : 1;
            int bTyped = b.kind != null ? 0 : 1;
            return Integer.compare(aTyped, bTyped);
        });

        List<FoldingRange> deduped = new ArrayList<>(valid.size());
        int lastStartLine = -1;
        for (int i = 0; i < valid.size(); i++) {
            FoldingRange fr = valid.get(i);
            if (fr.startLine != lastStartLine) {
                deduped.add(fr);
                lastStartLine = fr.startLine;
            }
        }
        return deduped;
    }
}
