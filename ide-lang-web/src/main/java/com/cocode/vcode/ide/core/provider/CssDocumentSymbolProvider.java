package com.cocode.vcode.ide.core.provider;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterNativePort;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.language.css.CssLexer;
import com.cocode.vcode.ide.core.language.css.CssParser;
import com.cocode.vcode.ide.core.language.css.CssSyntaxTree;
import com.cocode.vcode.ide.core.language.css.CssTokenStream;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.model.DocumentSymbol;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.model.SymbolKind;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Hierarchical document symbol outline provider for CSS style sheets.
 * Outlines rules, selectors, at-rules (@media, @keyframes), and property declarations.
 */
public final class CssDocumentSymbolProvider implements DocumentSymbolProvider {

    @NonNull
    @Override
    public List<DocumentSymbol> provideDocumentSymbols(@NonNull TextSnapshot snapshot,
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
                        final List<DocumentSymbol> nativeSymbols = new ArrayList<>();
                        TreeSitterNativePort.Global.get().extractSymbols(
                                lease.nativeTreePtr(), (descriptors, names) -> {
                                    int count = Math.min(descriptors.length / 8, names.length);
                                    for (int i = 0; i < count; i++) {
                                        int base = i * 8;
                                        int kindVal = descriptors[base + 0];
                                        int startLine = descriptors[base + 1];
                                        int startCol = descriptors[base + 2];
                                        int endLine = descriptors[base + 3];
                                        int endCol = descriptors[base + 4];
                                        String name = names[i];
                                        if (name == null || name.isEmpty()) name = "Rule";
                                        SymbolKind kind = SymbolKind.fromValue(kindVal);
                                        LspRange range = new LspRange(new LspPosition(startLine, startCol), new LspPosition(endLine, endCol));
                                        LspRange selectionRange = DocumentSymbolSelectionHelper.findSubstringSelectionRange(snapshot, range, name);
                                        nativeSymbols.add(new DocumentSymbol(name, null, kind, null, range, selectionRange, new ArrayList<>()));
                                    }
                                });
                        if (!nativeSymbols.isEmpty()) {
                            return nativeSymbols;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }

            CssTokenStream stream = CssLexer.tokenize(text);
            CssSyntaxTree tree = CssParser.parse(stream, text);
            if (tree == null || tree.nodeCount <= 1) {
                return Collections.emptyList();
            }

            List<DocumentSymbol> symbols = new ArrayList<>();
            int child = tree.nodeChild[0];
            if (child != 0) {
                while (child != 0) {
                    if (token != null && token.isCancelled()) return Collections.emptyList();
                    extractSymbols(tree, child, snapshot, symbols, token);
                    child = tree.nodeSibling[child];
                }
            } else {
                for (int i = 1; i < tree.nodeCount; i++) {
                    if (token != null && token.isCancelled()) return Collections.emptyList();
                    if (tree.nodeParent[i] == 0) {
                        extractSymbols(tree, i, snapshot, symbols, token);
                    }
                }
            }
            return symbols;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    private void extractSymbols(CssSyntaxTree tree,
                                int nodeId,
                                TextSnapshot snapshot,
                                List<DocumentSymbol> output,
                                @Nullable CancellationToken token) {
        if (nodeId <= 0 || nodeId >= tree.nodeCount) return;
        if (token != null && token.isCancelled()) return;

        int type = tree.nodeType[nodeId];
        String name = tree.nodeName[nodeId];
        int start = tree.nodeStart[nodeId];
        int end = Math.max(start, tree.nodeEnd[nodeId]);

        switch (type) {
            case CssSyntaxTree.N_RULE: {
                String selector = (name != null && !name.isEmpty()) ? name : "rule";
                List<DocumentSymbol> children = collectDeclarations(tree, nodeId, snapshot, token);
                LspRange range = createRange(snapshot, start, end);
                LspRange selectionRange = DocumentSymbolSelectionHelper.findSubstringSelectionRange(snapshot, range, name);
                output.add(new DocumentSymbol(selector, null, SymbolKind.CLASS, null, range, selectionRange, children));
                break;
            }
            case CssSyntaxTree.N_AT_RULE: {
                String atRuleName = (name != null && !name.isEmpty()) ? name : "@rule";
                List<DocumentSymbol> children = new ArrayList<>();
                int child = tree.nodeChild[nodeId];
                while (child != 0) {
                    extractSymbols(tree, child, snapshot, children, token);
                    child = tree.nodeSibling[child];
                }
                LspRange range = createRange(snapshot, start, end);
                LspRange selectionRange = DocumentSymbolSelectionHelper.findSubstringSelectionRange(snapshot, range, name);
                output.add(new DocumentSymbol(atRuleName, null, SymbolKind.NAMESPACE, null, range, selectionRange, children));
                break;
            }
            case CssSyntaxTree.N_DECLARATION:
            case CssSyntaxTree.N_PROPERTY: {
                if (name != null && !name.isEmpty()) {
                    String value = tree.nodeValue[nodeId];
                    LspRange range = createRange(snapshot, start, end);
                    LspRange selectionRange = DocumentSymbolSelectionHelper.findSubstringSelectionRange(snapshot, range, name);
                    output.add(new DocumentSymbol(name, value, SymbolKind.PROPERTY, null, range, selectionRange, Collections.emptyList()));
                }
                break;
            }
            default:
                break;
        }
    }

    private List<DocumentSymbol> collectDeclarations(CssSyntaxTree tree,
                                                     int ruleId,
                                                     TextSnapshot snapshot,
                                                     @Nullable CancellationToken token) {
        List<DocumentSymbol> declarations = new ArrayList<>();
        int child = tree.nodeChild[ruleId];
        while (child != 0) {
            if (token != null && token.isCancelled()) break;
            int type = tree.nodeType[child];
            String name = tree.nodeName[child];
            int start = tree.nodeStart[child];
            int end = Math.max(start, tree.nodeEnd[child]);

            if (type == CssSyntaxTree.N_DECLARATION) {
                String propName = null;
                String propValue = null;
                int declChild = tree.nodeChild[child];
                while (declChild != 0) {
                    if (tree.nodeType[declChild] == CssSyntaxTree.N_PROPERTY) {
                        propName = tree.nodeName[declChild];
                    } else if (tree.nodeType[declChild] == CssSyntaxTree.N_VALUE) {
                        propValue = tree.nodeValue[declChild];
                    }
                    declChild = tree.nodeSibling[declChild];
                }
                if (propName != null && !propName.isEmpty()) {
                    LspRange range = createRange(snapshot, start, end);
                    LspRange selectionRange = DocumentSymbolSelectionHelper.findSubstringSelectionRange(snapshot, range, propName);
                    declarations.add(new DocumentSymbol(propName, propValue, SymbolKind.PROPERTY, null, range, selectionRange, Collections.emptyList()));
                }
            } else if (type == CssSyntaxTree.N_PROPERTY) {
                if (name != null && !name.isEmpty()) {
                    String value = tree.nodeValue[child];
                    LspRange range = createRange(snapshot, start, end);
                    LspRange selectionRange = DocumentSymbolSelectionHelper.findSubstringSelectionRange(snapshot, range, name);
                    declarations.add(new DocumentSymbol(name, value, SymbolKind.PROPERTY, null, range, selectionRange, Collections.emptyList()));
                }
            } else if (type == CssSyntaxTree.N_RULE || type == CssSyntaxTree.N_AT_RULE) {
                // Nested CSS rules (e.g. nested syntax)
                extractSymbols(tree, child, snapshot, declarations, token);
            }
            child = tree.nodeSibling[child];
        }
        return declarations;
    }

    private static LspRange createRange(TextSnapshot snapshot, int startOffset, int endOffset) {
        int safeStart = Math.max(0, Math.min(startOffset, snapshot.length()));
        int safeEnd = Math.max(safeStart, Math.min(endOffset, snapshot.length()));
        return snapshot.toRange(safeStart, safeEnd);
    }
}
