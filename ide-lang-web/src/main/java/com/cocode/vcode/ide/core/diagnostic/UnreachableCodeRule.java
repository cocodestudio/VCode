package com.cocode.vcode.ide.core.diagnostic;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.ParseResult;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.index.IndexedParseState;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity;
import com.cocode.vcode.ide.core.vfs.VirtualFile;

import java.util.HashMap;
import java.util.Map;

/**
 * Diagnostic rule detecting unreachable statements following unconditional control transfer
 * (return, throw, break, continue) within blocks.
 */
public class UnreachableCodeRule implements DiagnosticRule {

    public static final String ID = "js-unreachable-code";

    @NonNull
    @Override
    public String getId() {
        return ID;
    }

    @NonNull
    @Override
    public String[] getSupportedLanguages() {
        return new String[]{"javascript", "typescript"};
    }

    @NonNull
    @Override
    public DiagnosticLane getLane() {
        return DiagnosticLane.SLOW;
    }

    @Override
    public void check(@NonNull VirtualFile file,
                      @NonNull IndexedParseState state,
                      @NonNull DiagnosticCollector out,
                      @Nullable CancellationToken token) {
        if (!(state instanceof ParseResult)) return;
        ParseResult parse = (ParseResult) state;
        String text = parse.source;
        if (text == null || text.trim().isEmpty() || parse.tree == null) return;

        JsSyntaxTree tree = parse.tree;
        for (int i = 1; i < tree.nodeCount; i++) {
            if (token != null && token.isCancelled()) return;

            if (tree.nodeType[i] == JsSyntaxTree.N_BLOCK) {
                boolean terminated = false;
                String terminatingKeyword = "terminating statement";
                int child = tree.nodeChild[i];
                int guard = 0;
                while (child > 0 && child < tree.nodeCount && ++guard <= tree.nodeCount) {
                    if (token != null && token.isCancelled()) return;

                    // Functions in JS are hoisted; do not flag function declarations as unreachable
                    int childType = tree.nodeType[child];
                    if (childType == JsSyntaxTree.N_FUNC_DECL) {
                        child = tree.nodeSibling[child];
                        continue;
                    }

                    if (terminated) {
                        int start = tree.nodeStart[child];
                        int end = tree.nodeEnd[child] > start ? tree.nodeEnd[child] : start + 1;
                        Map<String, Object> data = new HashMap<>();
                        data.put("unreachable", true);

                        out.report(new Diagnostic(
                                SyntaxErrorRule.toRange(text, start, end),
                                DiagnosticSeverity.WARNING,
                                "JS_UNREACHABLE_CODE",
                                "javascript",
                                "Unreachable code after '" + terminatingKeyword + "'",
                                null,
                                data
                        ));
                    } else if (isTerminatingStatement(text, tree, child)) {
                        terminated = true;
                        int s = Math.max(0, Math.min(tree.nodeStart[child], text.length()));
                        int e = Math.max(s, Math.min(tree.nodeEnd[child], text.length()));
                        String stmt = text.substring(s, e).trim();
                        if (stmt.startsWith("return")) terminatingKeyword = "return";
                        else if (stmt.startsWith("throw")) terminatingKeyword = "throw";
                        else if (stmt.startsWith("break")) terminatingKeyword = "break";
                        else if (stmt.startsWith("continue")) terminatingKeyword = "continue";
                        else terminatingKeyword = "terminating statement";
                    }

                    child = tree.nodeSibling[child];
                }
            }
        }
    }

    private static boolean isTerminatingStatement(String text, JsSyntaxTree tree, int nodeId) {
        if (text == null || nodeId <= 0 || nodeId >= tree.nodeCount) return false;
        int start = tree.nodeStart[nodeId];
        int end = tree.nodeEnd[nodeId] > start ? tree.nodeEnd[nodeId] : text.length();

        while (start < end && Character.isWhitespace(text.charAt(start))) {
            start++;
        }

        if (startsWithKeyword(text, start, "return")
                || startsWithKeyword(text, start, "throw")
                || startsWithKeyword(text, start, "break")
                || startsWithKeyword(text, start, "continue")) {
            return true;
        }

        return false;
    }

    private static boolean startsWithKeyword(String text, int offset, String keyword) {
        int kwLen = keyword.length();
        if (offset + kwLen > text.length()) return false;
        if (!text.startsWith(keyword, offset)) return false;

        if (offset + kwLen < text.length()) {
            char next = text.charAt(offset + kwLen);
            return !Character.isLetterOrDigit(next) && next != '_' && next != '$';
        }
        return true;
    }
}
