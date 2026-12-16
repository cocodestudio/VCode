package com.cocode.vcode.ide.core.provider;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.language.js.JsCstSupport;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterNativePort;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.diagnostic.util.TokenStream;
import com.cocode.vcode.ide.core.language.js.JsLexer;
import com.cocode.vcode.ide.core.language.js.JsParser;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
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
 * Hierarchical document symbol outline provider for JavaScript and TypeScript.
 * Traverses syntax tree nodes from the unified AST cache to construct nested symbol outlines:
 * classes contain methods and properties, interfaces contain members, and functions
 * contain nested declarations.
 */
public final class JsDocumentSymbolProvider implements DocumentSymbolProvider {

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
            JsSyntaxTree tree = null;
            try (CstLease lease = LanguageServiceFacade.getInstance()
                    .acquireCstLease(snapshot.getUri(), snapshot, token)) {
                if (lease != null && !lease.isClosed()) {
                    if (lease.nativeTreePtr() != 0L && TreeSitterNativePort.Global.get().isAvailable()) {
                        final List<DocumentSymbol> nativeSymbols = new ArrayList<>();
                        TreeSitterNativePort.Global.get().extractSymbols(
                                lease.nativeTreePtr(), (descriptors, names) -> {
                                    reconstructHierarchicalSymbols(descriptors, names, snapshot, nativeSymbols);
                                });
                        if (!nativeSymbols.isEmpty()) {
                            return nativeSymbols;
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
                // Fallback: collect top-level nodes where nodeParent == 0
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

    private void extractSymbols(JsSyntaxTree tree,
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
            case JsSyntaxTree.N_CLASS_DECL: {
                String className = (name != null && !name.isEmpty()) ? name : "AnonymousClass";
                List<DocumentSymbol> children = collectChildren(tree, nodeId, snapshot, token);
                LspRange range = createRange(snapshot, start, end);
                LspRange selectionRange = DocumentSymbolSelectionHelper.findIdentifierSelectionRange(snapshot, range, name);
                output.add(new DocumentSymbol(className, null, SymbolKind.CLASS, null, range, selectionRange, children));
                break;
            }
            case JsSyntaxTree.N_FUNC_DECL: {
                String funcName = (name != null && !name.isEmpty()) ? name : "anonymous";
                List<DocumentSymbol> children = collectChildren(tree, nodeId, snapshot, token);
                LspRange range = createRange(snapshot, start, end);
                LspRange selectionRange = DocumentSymbolSelectionHelper.findIdentifierSelectionRange(snapshot, range, name);
                output.add(new DocumentSymbol(funcName, null, SymbolKind.FUNCTION, null, range, selectionRange, children));
                break;
            }
            case JsSyntaxTree.N_INTERFACE: {
                String ifaceName = (name != null && !name.isEmpty()) ? name : "AnonymousInterface";
                List<DocumentSymbol> children = collectChildren(tree, nodeId, snapshot, token);
                LspRange range = createRange(snapshot, start, end);
                LspRange selectionRange = DocumentSymbolSelectionHelper.findIdentifierSelectionRange(snapshot, range, name);
                output.add(new DocumentSymbol(ifaceName, null, SymbolKind.INTERFACE, null, range, selectionRange, children));
                break;
            }
            case JsSyntaxTree.N_ENUM: {
                String enumName = (name != null && !name.isEmpty()) ? name : "AnonymousEnum";
                List<DocumentSymbol> children = collectChildren(tree, nodeId, snapshot, token);
                LspRange range = createRange(snapshot, start, end);
                LspRange selectionRange = DocumentSymbolSelectionHelper.findIdentifierSelectionRange(snapshot, range, name);
                output.add(new DocumentSymbol(enumName, null, SymbolKind.ENUM, null, range, selectionRange, children));
                break;
            }
            case JsSyntaxTree.N_TYPE_ALIAS: {
                String typeName = (name != null && !name.isEmpty()) ? name : "Type";
                LspRange range = createRange(snapshot, start, end);
                LspRange selectionRange = DocumentSymbolSelectionHelper.findIdentifierSelectionRange(snapshot, range, name);
                output.add(new DocumentSymbol(typeName, null, SymbolKind.STRUCT, null, range, selectionRange, Collections.emptyList()));
                break;
            }
            case JsSyntaxTree.N_VAR_DECL: {
                if (name != null && !name.isEmpty()) {
                    boolean isConst = (tree.nodeExtra[nodeId] == JsSyntaxTree.FLAG_CONST);
                    SymbolKind kind = isConst ? SymbolKind.CONSTANT : SymbolKind.VARIABLE;
                    LspRange range = createRange(snapshot, start, end);
                    LspRange selectionRange = DocumentSymbolSelectionHelper.findIdentifierSelectionRange(snapshot, range, name);
                    output.add(new DocumentSymbol(name, null, kind, null, range, selectionRange, Collections.emptyList()));
                }
                break;
            }
            case JsSyntaxTree.N_EXPORT:
            case JsSyntaxTree.N_STATEMENT:
            case JsSyntaxTree.N_BLOCK: {
                // Transparent containers: unwrap children into the current symbol level
                int child = tree.nodeChild[nodeId];
                while (child != 0) {
                    extractSymbols(tree, child, snapshot, output, token);
                    child = tree.nodeSibling[child];
                }
                break;
            }
            default:
                break;
        }
    }

    private List<DocumentSymbol> collectChildren(JsSyntaxTree tree,
                                                 int parentId,
                                                 TextSnapshot snapshot,
                                                 @Nullable CancellationToken token) {
        List<DocumentSymbol> children = new ArrayList<>();
        int child = tree.nodeChild[parentId];
        while (child != 0) {
            if (token != null && token.isCancelled()) break;
            int type = tree.nodeType[child];
            String name = tree.nodeName[child];
            int start = tree.nodeStart[child];
            int end = Math.max(start, tree.nodeEnd[child]);

            switch (type) {
                case JsSyntaxTree.N_METHOD: {
                    String methodName = (name != null && !name.isEmpty()) ? name : "method";
                    List<DocumentSymbol> nested = collectChildren(tree, child, snapshot, token);
                    LspRange range = createRange(snapshot, start, end);
                    LspRange selectionRange = DocumentSymbolSelectionHelper.findIdentifierSelectionRange(snapshot, range, name);
                    children.add(new DocumentSymbol(methodName, null, SymbolKind.METHOD, null, range, selectionRange, nested));
                    break;
                }
                case JsSyntaxTree.N_GETTER:
                case JsSyntaxTree.N_SETTER: {
                    String propName = (name != null && !name.isEmpty()) ? name : "property";
                    LspRange range = createRange(snapshot, start, end);
                    LspRange selectionRange = DocumentSymbolSelectionHelper.findIdentifierSelectionRange(snapshot, range, name);
                    children.add(new DocumentSymbol(propName, null, SymbolKind.PROPERTY, null, range, selectionRange, Collections.emptyList()));
                    break;
                }
                case JsSyntaxTree.N_PROPERTY:
                case JsSyntaxTree.N_VAR_DECL: {
                    if (name != null && !name.isEmpty()) {
                        LspRange range = createRange(snapshot, start, end);
                        LspRange selectionRange = DocumentSymbolSelectionHelper.findIdentifierSelectionRange(snapshot, range, name);
                        children.add(new DocumentSymbol(name, null, SymbolKind.FIELD, null, range, selectionRange, Collections.emptyList()));
                    }
                    break;
                }
                case JsSyntaxTree.N_FUNC_DECL:
                case JsSyntaxTree.N_CLASS_DECL:
                case JsSyntaxTree.N_INTERFACE:
                case JsSyntaxTree.N_ENUM: {
                    extractSymbols(tree, child, snapshot, children, token);
                    break;
                }
                case JsSyntaxTree.N_BLOCK: {
                    int blockChild = tree.nodeChild[child];
                    while (blockChild != 0) {
                        extractSymbols(tree, blockChild, snapshot, children, token);
                        blockChild = tree.nodeSibling[blockChild];
                    }
                    break;
                }
                default:
                    break;
            }
            child = tree.nodeSibling[child];
        }
        return children;
    }

    private static LspRange createRange(TextSnapshot snapshot, int startOffset, int endOffset) {
        int safeStart = Math.max(0, Math.min(startOffset, snapshot.length()));
        int safeEnd = Math.max(safeStart, Math.min(endOffset, snapshot.length()));
        return snapshot.toRange(safeStart, safeEnd);
    }

    private static void reconstructHierarchicalSymbols(int[] descriptors,
                                                     String[] names,
                                                     TextSnapshot snapshot,
                                                     List<DocumentSymbol> rootOutput) {
        if (descriptors == null || names == null) return;
        int count = Math.min(descriptors.length / 8, names.length);
        if (count == 0) return;

        class SymbolFrame {
            final String name;
            final SymbolKind kind;
            final LspRange range;
            final LspRange selectionRange;
            final int startLine;
            final int startCol;
            final int endLine;
            final int endCol;
            final List<SymbolFrame> children = new ArrayList<>();

            SymbolFrame(String name, SymbolKind kind, LspRange range, LspRange selectionRange,
                        int startLine, int startCol, int endLine, int endCol) {
                this.name = name;
                this.kind = kind;
                this.range = range;
                this.selectionRange = selectionRange;
                this.startLine = startLine;
                this.startCol = startCol;
                this.endLine = endLine;
                this.endCol = endCol;
            }

            boolean contains(int sLine, int sCol, int eLine, int eCol) {
                if (sLine < startLine || (sLine == startLine && sCol < startCol)) return false;
                if (eLine > endLine || (eLine == endLine && eCol > endCol)) return false;
                return true;
            }

            DocumentSymbol toDocumentSymbol() {
                List<DocumentSymbol> childSymbols = new ArrayList<>(children.size());
                for (SymbolFrame c : children) {
                    childSymbols.add(c.toDocumentSymbol());
                }
                return new DocumentSymbol(name, null, kind, null, range, selectionRange, childSymbols);
            }
        }

        List<SymbolFrame> rootFrames = new ArrayList<>();
        List<SymbolFrame> stack = new ArrayList<>();

        for (int i = 0; i < count; i++) {
            int base = i * 8;
            int kindValue = descriptors[base + 0];
            int startLine = descriptors[base + 1];
            int startCol = descriptors[base + 2];
            int endLine = descriptors[base + 3];
            int endCol = descriptors[base + 4];
            String name = names[i];
            if (name == null || name.isEmpty()) {
                name = "symbol";
            }

            SymbolKind kind = SymbolKind.fromValue(kindValue);
            LspRange range = new LspRange(new LspPosition(startLine, startCol), new LspPosition(endLine, endCol));
            LspRange selectionRange = DocumentSymbolSelectionHelper.findIdentifierSelectionRange(snapshot, range, name);
            SymbolFrame frame = new SymbolFrame(name, kind, range, selectionRange, startLine, startCol, endLine, endCol);

            while (!stack.isEmpty() && !stack.get(stack.size() - 1).contains(startLine, startCol, endLine, endCol)) {
                stack.remove(stack.size() - 1);
            }

            if (stack.isEmpty()) {
                rootFrames.add(frame);
            } else {
                stack.get(stack.size() - 1).children.add(frame);
            }

            stack.add(frame);
        }

        for (SymbolFrame root : rootFrames) {
            rootOutput.add(root.toDocumentSymbol());
        }
    }
}
