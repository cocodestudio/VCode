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
                            if (text.contains("/*")) {
                                FoldingRangeProvider.extractDelimitedBlockComments(
                                        text, snapshot, "/*", "*/", nativeRanges, token);
                            }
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

            if (text.contains("/*")) {
                FoldingRangeProvider.extractDelimitedBlockComments(text, snapshot, "/*", "*/", ranges, token);
            }

            return FoldingRangeProvider.normalizeOutermostRanges(ranges);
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
}
