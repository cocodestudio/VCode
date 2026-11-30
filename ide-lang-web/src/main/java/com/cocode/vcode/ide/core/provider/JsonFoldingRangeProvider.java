package com.cocode.vcode.ide.core.provider;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterNativePort;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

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
 * Computes code folding ranges for JSON and JSONC documents.
 * Employs native Tree-sitter SCM queries for multi-line objects, arrays, and comments,
 * with a resilient pure-Java bracket scanner fallback.
 */
public final class JsonFoldingRangeProvider implements FoldingRangeProvider {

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
                            return ranges;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }

            // Pure-Java bracket and brace scanner fallback (supporting JSON & JSONC comments)
            return computeFallbackFoldingRanges(text, snapshot, token);
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    private static List<FoldingRange> computeFallbackFoldingRanges(String text,
                                                                   TextSnapshot snapshot,
                                                                   CancellationToken token) {
        List<FoldingRange> ranges = new ArrayList<>();
        Set<Long> seenRanges = new HashSet<>();
        List<Integer> braceStack = new ArrayList<>();
        List<Integer> bracketStack = new ArrayList<>();

        boolean inString = false;
        boolean inEscape = false;
        boolean inLineComment = false;
        boolean inBlockComment = false;
        int blockCommentStartLine = -1;
        int currentLine = 0;

        int len = text.length();
        for (int i = 0; i < len; i++) {
            if ((i & 0x7F) == 0 && token != null && token.isCancelled()) {
                return Collections.emptyList();
            }

            char c = text.charAt(i);

            if (c == '\n') {
                if (inLineComment) {
                    inLineComment = false;
                }
                currentLine++;
                continue;
            }

            if (inLineComment) {
                continue;
            }

            if (inBlockComment) {
                if (c == '*' && i + 1 < len && text.charAt(i + 1) == '/') {
                    inBlockComment = false;
                    i++;
                    if (currentLine > blockCommentStartLine) {
                        addRange(ranges, seenRanges, blockCommentStartLine, currentLine);
                    }
                }
                continue;
            }

            if (inString) {
                if (inEscape) {
                    inEscape = false;
                } else if (c == '\\') {
                    inEscape = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }

            // Comments handling for JSONC
            if (c == '/' && i + 1 < len) {
                char next = text.charAt(i + 1);
                if (next == '/') {
                    inLineComment = true;
                    i++;
                    continue;
                } else if (next == '*') {
                    inBlockComment = true;
                    blockCommentStartLine = currentLine;
                    i++;
                    continue;
                }
            }

            if (c == '"') {
                inString = true;
                inEscape = false;
            } else if (c == '{') {
                braceStack.add(currentLine);
            } else if (c == '}') {
                if (!braceStack.isEmpty()) {
                    int startLine = braceStack.remove(braceStack.size() - 1);
                    if (currentLine > startLine) {
                        addRange(ranges, seenRanges, startLine, currentLine);
                    }
                }
            } else if (c == '[') {
                bracketStack.add(currentLine);
            } else if (c == ']') {
                if (!bracketStack.isEmpty()) {
                    int startLine = bracketStack.remove(bracketStack.size() - 1);
                    if (currentLine > startLine) {
                        addRange(ranges, seenRanges, startLine, currentLine);
                    }
                }
            }
        }

        return ranges;
    }

    private static void addRange(List<FoldingRange> ranges, Set<Long> seenRanges, int startLine, int endLine) {
        long key = (((long) startLine) << 32) | (endLine & 0xFFFFFFFFL);
        if (seenRanges.add(key)) {
            ranges.add(new FoldingRange(startLine, endLine));
        }
    }
}

