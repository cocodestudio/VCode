package com.cocode.vcode.ide.core.language.json;

import com.cocode.vcode.ide.core.language.api.ExtractedFileSymbols;
import com.cocode.vcode.ide.core.language.api.SymbolIndexExtractor;
import com.cocode.vcode.ide.core.language.api.SymbolSyntaxUtils;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.lsp.index.IndexSymbolEntry;
import com.cocode.vcode.ide.core.lsp.index.SymbolKey;
import com.cocode.vcode.ide.core.platform.VfsUri;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.util.ArrayList;
import java.util.List;

/**
 * Extracts top-level and nested 2nd-level object property keys from JSON documents.
 */
public final class JsonSymbolIndexExtractor implements SymbolIndexExtractor {

    private static final int MAX_JSON_CHARS = 500 * 1024;

    @NonNull
    @Override
    public ExtractedFileSymbols extract(@NonNull VfsUri uri,
                                        @NonNull String relPath,
                                        @NonNull TextSnapshot snapshot,
                                        @Nullable CstLease cst) {
        String text = snapshot.getText();
        if (text.isEmpty() || text.length() > MAX_JSON_CHARS) {
            return ExtractedFileSymbols.EMPTY;
        }
        String cleanRel = relPath.replace('\\', '/');
        List<IndexSymbolEntry> entries = new ArrayList<>();

        try {
            JsonTokenStream stream = JsonLexer.tokenize(text);
            JsonSyntaxTree tree = JsonParser.parse(stream, text, true);
            if (tree == null || tree.nodeCount <= 1) {
                return ExtractedFileSymbols.EMPTY;
            }

            int rootNode = 1;
            while (rootNode < tree.nodeCount && tree.nodeParent[rootNode] != 0) {
                rootNode++;
            }
            if (rootNode >= tree.nodeCount || tree.nodeType[rootNode] != JsonSyntaxTree.N_OBJECT) {
                return ExtractedFileSymbols.EMPTY;
            }

            int child = tree.nodeChild[rootNode];
            while (child > 0 && child < tree.nodeCount) {
                if (tree.nodeType[child] == JsonSyntaxTree.N_KEY) {
                    String topKey = SymbolSyntaxUtils.stripQuotes(tree.nodeName[child]).trim();
                    if (!topKey.isEmpty()) {
                        int valNode = tree.nodeChild[child];
                        int line = SymbolSyntaxUtils.computeLineNumber(text, tree.nodeStart[child]);
                        entries.add(new IndexSymbolEntry(
                                SymbolKey.jsonKey(cleanRel, topKey),
                                topKey,
                                IndexSymbolEntry.KIND_JSON_KEY,
                                IndexSymbolEntry.FLAG_NONE,
                                0,
                                line,
                                getJsonValueTypeHint(tree, valNode)));

                        if (valNode > 0 && valNode < tree.nodeCount && tree.nodeType[valNode] == JsonSyntaxTree.N_OBJECT) {
                            int grandChild = tree.nodeChild[valNode];
                            while (grandChild > 0 && grandChild < tree.nodeCount) {
                                if (tree.nodeType[grandChild] == JsonSyntaxTree.N_KEY) {
                                    String subKey = SymbolSyntaxUtils.stripQuotes(tree.nodeName[grandChild]).trim();
                                    if (!subKey.isEmpty()) {
                                        int subValNode = tree.nodeChild[grandChild];
                                        int subLine = SymbolSyntaxUtils.computeLineNumber(text, tree.nodeStart[grandChild]);
                                        String fullPath = topKey + "." + subKey;
                                        entries.add(new IndexSymbolEntry(
                                                SymbolKey.jsonKey(cleanRel, fullPath),
                                                fullPath,
                                                IndexSymbolEntry.KIND_JSON_KEY,
                                                IndexSymbolEntry.FLAG_NONE,
                                                0,
                                                subLine,
                                                getJsonValueTypeHint(tree, subValNode)));
                                    }
                                }
                                grandChild = tree.nodeSibling[grandChild];
                            }
                        }
                    }
                }
                child = tree.nodeSibling[child];
            }
        } catch (Exception ignored) {
        }

        if (entries.isEmpty()) {
            return ExtractedFileSymbols.EMPTY;
        }
        return new ExtractedFileSymbols.Builder().entries(entries).build();
    }

    private static String getJsonValueTypeHint(@Nullable JsonSyntaxTree tree, int valNode) {
        if (tree == null || valNode <= 0 || valNode >= tree.nodeCount) return "unknown";
        switch (tree.nodeType[valNode]) {
            case JsonSyntaxTree.N_OBJECT: return "object";
            case JsonSyntaxTree.N_ARRAY: return "array";
            case JsonSyntaxTree.N_VALUE_STRING: return "string";
            case JsonSyntaxTree.N_VALUE_NUMBER: return "number";
            case JsonSyntaxTree.N_VALUE_BOOL: return "boolean";
            case JsonSyntaxTree.N_VALUE_NULL: return "null";
            default: return "value";
        }
    }
}
