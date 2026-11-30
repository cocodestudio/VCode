package com.cocode.vcode.ide.core.diagnostic;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.ParseResult;
import com.cocode.vcode.ide.core.language.json.JsonSyntaxTree;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.index.IndexedParseState;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity;
import com.cocode.vcode.ide.core.vfs.VirtualFile;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Diagnostic rule detecting duplicate property keys within the same object literal.
 * Attaches the duplicate key name to {@link Diagnostic#data} to support targeted removal quick fixes.
 */
public class DuplicateObjectKeyRule implements DiagnosticRule {

    public static final String ID = "js-duplicate-object-key";

    @NonNull
    @Override
    public String getId() {
        return ID;
    }

    @NonNull
    @Override
    public String[] getSupportedLanguages() {
        return new String[]{"javascript", "typescript", "json"};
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
        if (text == null || text.trim().isEmpty()) return;

        // 1. JavaScript / TypeScript Object Literals
        if (parse.tree != null) {
            JsSyntaxTree tree = parse.tree;
            for (int i = 1; i < tree.nodeCount; i++) {
                if (token != null && token.isCancelled()) return;
                if (tree.nodeType[i] == JsSyntaxTree.N_OBJECT_LITERAL) {
                    Set<String> seenKeys = new HashSet<>();
                    int child = tree.nodeChild[i];
                    int guard = 0;
                    while (child > 0 && child < tree.nodeCount && ++guard <= tree.nodeCount) {
                        if (token != null && token.isCancelled()) return;
                        String keyName = tree.nodeName[child];
                        if (keyName != null && !keyName.isEmpty()) {
                            if (seenKeys.contains(keyName)) {
                                int start = tree.nodeStart[child];
                                int end = tree.nodeEnd[child] > start ? tree.nodeEnd[child] : start + keyName.length();
                                Map<String, Object> data = new HashMap<>();
                                data.put("key", keyName);

                                out.report(new Diagnostic(
                                        SyntaxErrorRule.toRange(text, start, end),
                                        DiagnosticSeverity.WARNING,
                                        "JS_DUPLICATE_KEY",
                                        "javascript",
                                        "Duplicate object key '" + keyName + "'",
                                        null,
                                        data
                                ));
                            } else {
                                seenKeys.add(keyName);
                            }
                        }
                        child = tree.nodeSibling[child];
                    }
                }
            }
        }

        // 2. JSON Object Literals
        if (parse.jsonTree != null) {
            JsonSyntaxTree jsonTree = parse.jsonTree;
            for (int i = 1; i < jsonTree.nodeCount; i++) {
                if (token != null && token.isCancelled()) return;
                if (jsonTree.nodeType[i] == JsonSyntaxTree.N_OBJECT) {
                    Set<String> seenKeys = new HashSet<>();
                    int child = jsonTree.nodeChild[i];
                    int guard = 0;
                    while (child > 0 && child < jsonTree.nodeCount && ++guard <= jsonTree.nodeCount) {
                        if (token != null && token.isCancelled()) return;
                        if (jsonTree.nodeType[child] == JsonSyntaxTree.N_KEY) {
                            String keyName = jsonTree.nodeName[child];
                            if (keyName != null && !keyName.isEmpty()) {
                                if (seenKeys.contains(keyName)) {
                                    int start = jsonTree.nodeStart[child];
                                    int end = jsonTree.nodeEnd[child] > start ? jsonTree.nodeEnd[child] : start + keyName.length();
                                    Map<String, Object> data = new HashMap<>();
                                    data.put("key", keyName);

                                    out.report(new Diagnostic(
                                            SyntaxErrorRule.toRange(text, start, end),
                                            DiagnosticSeverity.WARNING,
                                            "JSON_DUPLICATE_KEY",
                                            "json",
                                            "Duplicate object key '" + keyName + "'",
                                            null,
                                            data
                                    ));
                                } else {
                                    seenKeys.add(keyName);
                                }
                            }
                        }
                        child = jsonTree.nodeSibling[child];
                    }
                }
            }
        }
    }
}
