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
     * Reads packed folding ranges from a native Tree-sitter handle into {@code out},
     * preferring kind-tagged triples when available.
     *
     * @return true if the native query produced at least one range
     */
    static boolean collectNativeRanges(long nativeTreePtr, @NonNull List<FoldingRange> out) {
        if (nativeTreePtr == 0L) {
            return false;
        }
        TreeSitterNativePort port = TreeSitterNativePort.Global.get();
        int[] tagged = port.getFoldingRangesTagged(nativeTreePtr);
        if (tagged != null && tagged.length >= 3) {
            for (int i = 0; i + 2 < tagged.length; i += 3) {
                int startLine = tagged[i];
                int endLine = tagged[i + 1];
                int kindCode = tagged[i + 2];
                if (startLine >= 0 && endLine > startLine) {
                    String kind = mapNativeKind(kindCode);
                    String collapsedText = FoldingRangeKind.COMMENT.equals(kind) ? "/* ... */" : null;
                    out.add(new FoldingRange(startLine, 0, endLine, 0, kind, collapsedText));
                }
            }
            return true;
        }

        int[] nativeRanges = port.getFoldingRanges(nativeTreePtr);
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

    @Nullable
    static String mapNativeKind(int kindCode) {
        switch (kindCode) {
            case TreeSitterNativePort.FOLD_KIND_COMMENT:
                return FoldingRangeKind.COMMENT;
            case TreeSitterNativePort.FOLD_KIND_IMPORTS:
                return FoldingRangeKind.IMPORTS;
            case TreeSitterNativePort.FOLD_KIND_REGION:
                return FoldingRangeKind.REGION;
            default:
                return null;
        }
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
        String hint = "<!--".equals(openToken) ? "<!-- ... -->" : "/* ... */";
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
                out.add(new FoldingRange(startLine, 0, endLine, 0, FoldingRangeKind.COMMENT, hint));
            }
            idx = commentEnd;
        }
    }

    /**
     * Groups 2+ consecutive single-line {@code //} comments sharing the same indentation into a
     * single {@link FoldingRangeKind#COMMENT} range, ignoring {@code #region}/{@code #endregion}.
     */
    static void extractContiguousLineComments(@NonNull String text,
                                            @NonNull List<FoldingRange> out,
                                            @Nullable CancellationToken token) {
        int len = text.length();
        int lineIdx = 0;
        int lineStart = 0;
        int groupStart = -1;
        int groupEnd = -1;
        int groupIndentLen = -1;
        String groupIndentRef = null;

        while (lineStart <= len) {
            if ((lineIdx & 0x3F) == 0 && token != null && token.isCancelled()) {
                return;
            }
            int nl = text.indexOf('\n', lineStart);
            int lineEnd = (nl == -1) ? len : nl;

            int indentEnd = lineStart;
            while (indentEnd < lineEnd) {
                char c = text.charAt(indentEnd);
                if (c != ' ' && c != '\t') break;
                indentEnd++;
            }
            int indentLen = indentEnd - lineStart;
            boolean isLineComment = (indentEnd + 1 < lineEnd)
                    && text.charAt(indentEnd) == '/'
                    && text.charAt(indentEnd + 1) == '/'
                    && !isRegionDirectiveLine(text, indentEnd + 2, lineEnd);

            if (isLineComment) {
                boolean sameIndent = (groupStart >= 0)
                        && indentLen == groupIndentLen
                        && text.regionMatches(lineStart, groupIndentRef, 0, indentLen);
                if (sameIndent) {
                    groupEnd = lineIdx;
                } else {
                    if (groupStart >= 0 && groupEnd > groupStart) {
                        out.add(new FoldingRange(groupStart, 0, groupEnd, 0, FoldingRangeKind.COMMENT, "// ..."));
                    }
                    groupStart = lineIdx;
                    groupEnd = lineIdx;
                    groupIndentLen = indentLen;
                    groupIndentRef = text.substring(lineStart, indentEnd);
                }
            } else {
                if (groupStart >= 0 && groupEnd > groupStart) {
                    out.add(new FoldingRange(groupStart, 0, groupEnd, 0, FoldingRangeKind.COMMENT, "// ..."));
                }
                groupStart = -1;
                groupEnd = -1;
                groupIndentLen = -1;
                groupIndentRef = null;
            }

            if (nl == -1) break;
            lineStart = nl + 1;
            lineIdx++;
        }

        if (groupStart >= 0 && groupEnd > groupStart) {
            out.add(new FoldingRange(groupStart, 0, groupEnd, 0, FoldingRangeKind.COMMENT, "// ..."));
        }
    }

    /**
     * Groups 2+ consecutive JS/TS {@code import} statements into a single
     * {@link FoldingRangeKind#IMPORTS} range with an {@code "N imports"} summary label.
     */
    static void extractContiguousImports(@NonNull String text,
                                         @NonNull List<FoldingRange> out,
                                         @Nullable CancellationToken token) {
        int len = text.length();
        int lineIdx = 0;
        int lineStart = 0;
        int firstImportLine = -1;
        int lastImportLine = -1;
        int importCount = 0;
        boolean inMultiLineImport = false;

        while (lineStart <= len) {
            if ((lineIdx & 0x3F) == 0 && token != null && token.isCancelled()) {
                return;
            }
            int nl = text.indexOf('\n', lineStart);
            int lineEnd = (nl == -1) ? len : nl;
            String trimmed = text.substring(lineStart, lineEnd).trim();

            if (inMultiLineImport) {
                lastImportLine = lineIdx;
                if (trimmed.endsWith(";") || trimmed.contains(" from ") || trimmed.contains("from'") || trimmed.contains("from\"")) {
                    inMultiLineImport = false;
                }
            } else if (isStaticImportLine(trimmed)) {
                if (firstImportLine < 0) {
                    firstImportLine = lineIdx;
                }
                lastImportLine = lineIdx;
                importCount++;
                if (!trimmed.endsWith(";") && trimmed.contains("{") && !trimmed.contains("}")) {
                    inMultiLineImport = true;
                }
            } else {
                if (importCount >= 2 && lastImportLine > firstImportLine) {
                    out.add(new FoldingRange(
                            firstImportLine, 0, lastImportLine, 0,
                            FoldingRangeKind.IMPORTS, importCount + " imports"));
                }
                firstImportLine = -1;
                lastImportLine = -1;
                importCount = 0;
            }

            if (nl == -1) break;
            lineStart = nl + 1;
            lineIdx++;
        }

        if (importCount >= 2 && lastImportLine > firstImportLine) {
            out.add(new FoldingRange(
                    firstImportLine, 0, lastImportLine, 0,
                    FoldingRangeKind.IMPORTS, importCount + " imports"));
        }
    }

    private static boolean isStaticImportLine(@NonNull String trimmed) {
        if (!trimmed.startsWith("import")) {
            return false;
        }
        if (trimmed.length() == 6) {
            return false;
        }
        char next = trimmed.charAt(6);
        return next == ' ' || next == '\t' || next == '{' || next == '*' || next == '\'' || next == '"';
    }

    /**
     * Extracts {@code #region [label]} / {@code #endregion} marker pairs across {@code //},
     * {@code /* ... * /}, and {@code <!-- ... -->} comment styles as {@link FoldingRangeKind#REGION}.
     */
    static void extractRegionMarkers(@NonNull String text,
                                     @NonNull List<FoldingRange> out,
                                     @Nullable CancellationToken token) {
        List<Integer> startStack = new ArrayList<>();
        List<String> labelStack = new ArrayList<>();
        int len = text.length();
        int lineIdx = 0;
        int lineStart = 0;

        while (lineStart <= len) {
            if ((lineIdx & 0x3F) == 0 && token != null && token.isCancelled()) {
                return;
            }
            int nl = text.indexOf('\n', lineStart);
            int lineEnd = (nl == -1) ? len : nl;
            String trimmed = text.substring(lineStart, lineEnd).trim();
            String body = unwrapCommentPrefix(trimmed);
            if (body != null) {
                if (startsWithDirective(body, "#region")) {
                    String label = extractRegionLabel(body.substring(7));
                    startStack.add(lineIdx);
                    labelStack.add(label);
                } else if (startsWithDirective(body, "#endregion") && !startStack.isEmpty()) {
                    int startLine = startStack.remove(startStack.size() - 1);
                    String label = labelStack.remove(labelStack.size() - 1);
                    if (lineIdx > startLine) {
                        out.add(new FoldingRange(startLine, 0, lineIdx, 0, FoldingRangeKind.REGION, label));
                    }
                }
            }

            if (nl == -1) break;
            lineStart = nl + 1;
            lineIdx++;
        }
    }

    @Nullable
    private static String unwrapCommentPrefix(@NonNull String trimmed) {
        if (trimmed.startsWith("//")) {
            return trimmed.substring(2).trim();
        }
        if (trimmed.startsWith("/*")) {
            return trimmed.substring(2).trim();
        }
        if (trimmed.startsWith("<!--")) {
            return trimmed.substring(4).trim();
        }
        return null;
    }

    private static boolean isRegionDirectiveLine(@NonNull String text, int afterSlashSlash, int lineEnd) {
        int p = afterSlashSlash;
        while (p < lineEnd && (text.charAt(p) == ' ' || text.charAt(p) == '\t')) {
            p++;
        }
        if (p >= lineEnd || text.charAt(p) != '#') {
            return false;
        }
        String rest = text.substring(p, lineEnd).trim();
        return startsWithDirective(rest, "#region") || startsWithDirective(rest, "#endregion");
    }

    private static boolean startsWithDirective(@NonNull String body, @NonNull String directive) {
        if (!body.startsWith(directive)) {
            return false;
        }
        if (body.length() == directive.length()) {
            return true;
        }
        char next = body.charAt(directive.length());
        return Character.isWhitespace(next) || next == '*' || next == '-';
    }

    @Nullable
    private static String extractRegionLabel(@NonNull String rawAfterRegion) {
        String label = rawAfterRegion.trim();
        if (label.endsWith("*/")) {
            label = label.substring(0, label.length() - 2).trim();
        } else if (label.endsWith("-->")) {
            label = label.substring(0, label.length() - 3).trim();
        }
        return label.isEmpty() ? null : label;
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
            // Prefer typed ranges (e.g. "comment", "imports", "region") over untyped ranges.
            int aTyped = a.kind != null ? 0 : 1;
            int bTyped = b.kind != null ? 0 : 1;
            if (aTyped != bTyped) {
                return Integer.compare(aTyped, bTyped);
            }
            int aLabel = a.collapsedText != null ? 0 : 1;
            int bLabel = b.collapsedText != null ? 0 : 1;
            return Integer.compare(aLabel, bLabel);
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
