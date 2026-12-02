package com.cocode.vcode.ide.core.provider;

import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterNativePort;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
import com.cocode.vcode.ide.core.lsp.model.FoldingRangeKind;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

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
                        List<FoldingRange> nativeRanges = new ArrayList<>();
                        if (FoldingRangeProvider.collectNativeRanges(lease.nativeTreePtr(), nativeRanges)) {
                            if (text.contains("#region")) {
                                FoldingRangeProvider.extractRegionMarkers(text, nativeRanges, token);
                            }
                            return FoldingRangeProvider.normalizeOutermostRanges(nativeRanges);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }

            List<FoldingRange> ranges = computeFallbackFoldingRanges(text, token);
            if (text.contains("#region")) {
                FoldingRangeProvider.extractRegionMarkers(text, ranges, token);
            }
            return FoldingRangeProvider.normalizeOutermostRanges(ranges);
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    private static List<FoldingRange> computeFallbackFoldingRanges(String text,
                                                                   @Nullable CancellationToken token) {
        List<FoldingRange> ranges = new ArrayList<>();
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
                    int endLine = FoldingRangeProvider.hasTrailingCodeOnLine(text, i + 2)
                            ? currentLine - 1
                            : currentLine;
                    if (endLine > blockCommentStartLine) {
                        ranges.add(new FoldingRange(
                                blockCommentStartLine, 0, endLine, 0, FoldingRangeKind.COMMENT, "/* ... */"));
                    }
                    i++;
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
                    int endLine = currentLine - 1;
                    if (endLine > startLine) {
                        ranges.add(new FoldingRange(startLine, endLine));
                    }
                }
            } else if (c == '[') {
                bracketStack.add(currentLine);
            } else if (c == ']') {
                if (!bracketStack.isEmpty()) {
                    int startLine = bracketStack.remove(bracketStack.size() - 1);
                    int endLine = currentLine - 1;
                    if (endLine > startLine) {
                        ranges.add(new FoldingRange(startLine, endLine));
                    }
                }
            }
        }

        return ranges;
    }
}

