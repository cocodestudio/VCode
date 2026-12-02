package com.cocode.vcode.ide.core.provider;

import com.cocode.vcode.ide.core.diagnostic.util.TokenStream;
import com.cocode.vcode.ide.core.language.js.JsCstSupport;
import com.cocode.vcode.ide.core.language.js.JsLexer;
import com.cocode.vcode.ide.core.language.js.JsParser;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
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
 * Computes code folding ranges for JavaScript and TypeScript documents.
 * Inspects block statements, class definitions, function bodies, object literals,
 * interfaces, enums, and multiline block comments using the shared AST.
 */
public final class JsFoldingRangeProvider implements FoldingRangeProvider {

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
                        List<FoldingRange> nativeRanges = new ArrayList<>();
                        if (FoldingRangeProvider.collectNativeRanges(lease.nativeTreePtr(), nativeRanges)) {
                            appendSupplementalRanges(text, snapshot, nativeRanges, token);
                            return FoldingRangeProvider.normalizeOutermostRanges(nativeRanges);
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

            if (tree != null && tree.nodeCount > 1) {
                for (int i = 1; i < tree.nodeCount; i++) {
                    if (token != null && token.isCancelled()) return Collections.emptyList();
                    int type = tree.nodeType[i];
                    if (isFoldableType(type)) {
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

            if (text.indexOf('`') >= 0) {
                extractTemplateStringFolds(text, snapshot, ranges, token);
            }
            appendSupplementalRanges(text, snapshot, ranges, token);

            return FoldingRangeProvider.normalizeOutermostRanges(ranges);
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    static boolean isFoldableType(int type) {
        return type == JsSyntaxTree.N_BLOCK
                || type == JsSyntaxTree.N_CLASS_DECL
                || type == JsSyntaxTree.N_OBJECT_LITERAL
                || type == JsSyntaxTree.N_INTERFACE
                || type == JsSyntaxTree.N_ENUM
                || type == JsSyntaxTree.N_SWITCH_STMT;
    }

    private static void appendSupplementalRanges(@NonNull String text,
                                                 @NonNull TextSnapshot snapshot,
                                                 @NonNull List<FoldingRange> ranges,
                                                 @Nullable CancellationToken token) {
        if (text.contains("import")) {
            FoldingRangeProvider.extractContiguousImports(text, ranges, token);
        }
        if (text.contains("//")) {
            FoldingRangeProvider.extractContiguousLineComments(text, ranges, token);
        }
        if (text.contains("/*")) {
            FoldingRangeProvider.extractDelimitedBlockComments(text, snapshot, "/*", "*/", ranges, token);
        }
        if (text.contains("#region")) {
            FoldingRangeProvider.extractRegionMarkers(text, ranges, token);
        }
    }

    private static void extractTemplateStringFolds(@NonNull String text,
                                                   @NonNull TextSnapshot snapshot,
                                                   @NonNull List<FoldingRange> ranges,
                                                   @Nullable CancellationToken token) {
        int len = text.length();
        boolean inSingle = false;
        boolean inDouble = false;
        boolean inLineComment = false;
        boolean inBlockComment = false;
        int templateStart = -1;

        for (int i = 0; i < len; i++) {
            if ((i & 0x7F) == 0 && token != null && token.isCancelled()) {
                return;
            }
            char c = text.charAt(i);
            if (inLineComment) {
                if (c == '\n') inLineComment = false;
                continue;
            }
            if (inBlockComment) {
                if (c == '*' && i + 1 < len && text.charAt(i + 1) == '/') {
                    inBlockComment = false;
                    i++;
                }
                continue;
            }
            if (templateStart >= 0) {
                if (c == '\\') {
                    i++;
                } else if (c == '`') {
                    int startLine = snapshot.toLine(templateStart);
                    int closingLine = snapshot.toLine(i);
                    int endLine = closingLine - 1;
                    if (endLine > startLine) {
                        ranges.add(new FoldingRange(startLine, endLine));
                    }
                    templateStart = -1;
                }
                continue;
            }
            if (inSingle) {
                if (c == '\\') i++;
                else if (c == '\'') inSingle = false;
                continue;
            }
            if (inDouble) {
                if (c == '\\') i++;
                else if (c == '"') inDouble = false;
                continue;
            }

            if (c == '/' && i + 1 < len) {
                char next = text.charAt(i + 1);
                if (next == '/') {
                    inLineComment = true;
                    i++;
                    continue;
                }
                if (next == '*') {
                    inBlockComment = true;
                    i++;
                    continue;
                }
            }
            if (c == '\'') inSingle = true;
            else if (c == '"') inDouble = true;
            else if (c == '`') templateStart = i;
        }
    }
}
