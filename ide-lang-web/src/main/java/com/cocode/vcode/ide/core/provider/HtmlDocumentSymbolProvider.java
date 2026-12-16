package com.cocode.vcode.ide.core.provider;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterNativePort;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.language.html.HtmlLexer;
import com.cocode.vcode.ide.core.language.html.HtmlParser;
import com.cocode.vcode.ide.core.language.html.HtmlSyntaxTree;
import com.cocode.vcode.ide.core.language.html.HtmlTokenStream;
import com.cocode.vcode.ide.core.language.js.ParseResult;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.language.treesitter.EmbeddedSubTree;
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
 * Hierarchical document symbol outline provider for HTML documents.
 * Traverses element hierarchy to build nested document symbols representing
 * tags and their nested children with id/class details.
 */
public final class HtmlDocumentSymbolProvider implements DocumentSymbolProvider {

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
                        final List<HtmlOutlineNode> rootNodes = new ArrayList<>();
                        final List<HtmlOutlineNode> stack = new ArrayList<>();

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
                                        if (name == null || name.isEmpty()) name = "tag";
                                        SymbolKind kind = SymbolKind.fromValue(kindVal);
                                        HtmlOutlineNode node = new HtmlOutlineNode(
                                                "<" + name + ">", null, kind, startLine, startCol, endLine, endCol);

                                        while (!stack.isEmpty() && !stack.get(stack.size() - 1).contains(startLine, startCol, endLine, endCol)) {
                                            stack.remove(stack.size() - 1);
                                        }

                                        if (stack.isEmpty()) {
                                            rootNodes.add(node);
                                        } else {
                                            stack.get(stack.size() - 1).children.add(node);
                                        }
                                        stack.add(node);
                                    }
                                });

                        // Reuse cached embedded sub-trees (<script>, <style>) owned by the CstLease
                        for (EmbeddedSubTree inj : lease.embeddedTrees()) {
                            if (inj == null || inj.getNativeTreePtr() == 0L) {
                                continue;
                            }
                            TreeSitterNativePort.Global.get().extractSymbols(
                                    inj.getNativeTreePtr(), (subDesc, subNames) -> {
                                        int subCount = Math.min(subDesc.length / 8, subNames.length);
                                        for (int s = 0; s < subCount; s++) {
                                            int base = s * 8;
                                            int sKind = subDesc[base + 0];
                                            int sRow = subDesc[base + 1];
                                            int sCol = subDesc[base + 2];
                                            int eRow = subDesc[base + 3];
                                            int eCol = subDesc[base + 4];
                                            String sName = subNames[s];
                                            if (sName == null || sName.isEmpty()) sName = "embedded";
                                            SymbolKind kind = SymbolKind.fromValue(sKind);
                                            String formattedChildName = (kind == SymbolKind.FUNCTION ? "function " : "")
                                                    + sName + " [" + inj.getLanguageId() + "]";
                                            HtmlOutlineNode injNode = new HtmlOutlineNode(
                                                    formattedChildName, "[" + inj.getLanguageId() + "]", kind,
                                                    sRow, sCol, eRow, eCol);

                                            HtmlOutlineNode targetParent = findDeepestContainingNode(rootNodes, sRow, sCol, eRow, eCol);
                                            if (targetParent != null) {
                                                targetParent.children.add(injNode);
                                            } else {
                                                rootNodes.add(injNode);
                                            }
                                        }
                                    });
                        }

                        if (!rootNodes.isEmpty()) {
                            List<DocumentSymbol> nativeSymbols = new ArrayList<>();
                            for (HtmlOutlineNode root : rootNodes) {
                                nativeSymbols.add(root.toDocumentSymbol(snapshot));
                            }
                            return nativeSymbols;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }

            HtmlTokenStream stream = HtmlLexer.tokenize(text);
            ParseResult result = HtmlParser.parse(text, stream);
            if (result == null || result.htmlTree == null || result.htmlTree.nodeCount <= 1) {
                return Collections.emptyList();
            }

            HtmlSyntaxTree tree = result.htmlTree;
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

    private void extractSymbols(HtmlSyntaxTree tree,
                                int nodeId,
                                TextSnapshot snapshot,
                                List<DocumentSymbol> output,
                                @Nullable CancellationToken token) {
        if (nodeId <= 0 || nodeId >= tree.nodeCount) return;
        if (token != null && token.isCancelled()) return;

        int type = tree.nodeType[nodeId];
        if (type == HtmlSyntaxTree.N_ELEMENT) {
            String tagName = tree.nodeName[nodeId];
            if (tagName == null || tagName.isEmpty()) {
                tagName = "element";
            }
            int start = tree.nodeStart[nodeId];
            int end = Math.max(start, tree.nodeEnd[nodeId]);
            String detail = extractElementDetail(tree, nodeId);

            List<DocumentSymbol> children = new ArrayList<>();
            int child = tree.nodeChild[nodeId];
            while (child != 0) {
                if (token != null && token.isCancelled()) break;
                extractSymbols(tree, child, snapshot, children, token);
                child = tree.nodeSibling[child];
            }

            LspRange range = createRange(snapshot, start, end);
            LspRange selectionRange = DocumentSymbolSelectionHelper.findTagSelectionRange(snapshot, range, tagName);
            output.add(new DocumentSymbol(tagName, detail, SymbolKind.FIELD, null, range, selectionRange, children));
        }
    }

    private String extractElementDetail(HtmlSyntaxTree tree, int elementId) {
        String idValue = null;
        String classValue = null;
        int child = tree.nodeChild[elementId];
        while (child != 0) {
            if (tree.nodeType[child] == HtmlSyntaxTree.N_ATTRIBUTE) {
                String attrName = tree.nodeName[child];
                if ("id".equalsIgnoreCase(attrName)) {
                    idValue = stripQuotes(tree.nodeValue[child]);
                } else if ("class".equalsIgnoreCase(attrName)) {
                    classValue = stripQuotes(tree.nodeValue[child]);
                }
            }
            child = tree.nodeSibling[child];
        }

        if (idValue != null && !idValue.isEmpty()) {
            return "#" + idValue;
        }
        if (classValue != null && !classValue.isEmpty()) {
            return "." + classValue.trim().split("\\s+")[0];
        }
        return null;
    }

    private static String stripQuotes(String s) {
        if (s == null) return "";
        s = s.trim();
        if ((s.startsWith("\"") && s.endsWith("\"")) || (s.startsWith("'") && s.endsWith("'"))) {
            if (s.length() >= 2) {
                return s.substring(1, s.length() - 1);
            }
        }
        return s;
    }

    private static LspRange createRange(TextSnapshot snapshot, int startOffset, int endOffset) {
        int safeStart = Math.max(0, Math.min(startOffset, snapshot.length()));
        int safeEnd = Math.max(safeStart, Math.min(endOffset, snapshot.length()));
        return snapshot.toRange(safeStart, safeEnd);
    }

    private static HtmlOutlineNode findDeepestContainingNode(List<HtmlOutlineNode> nodes,
                                                            int sLine, int sCol,
                                                            int eLine, int eCol) {
        for (HtmlOutlineNode node : nodes) {
            if (node.contains(sLine, sCol, eLine, eCol)) {
                HtmlOutlineNode deeper = findDeepestContainingNode(node.children, sLine, sCol, eLine, eCol);
                return deeper != null ? deeper : node;
            }
        }
        return null;
    }

    private static final class HtmlOutlineNode {
        final String name;
        final String detail;
        final SymbolKind kind;
        final int startLine;
        final int startCol;
        final int endLine;
        final int endCol;
        final List<HtmlOutlineNode> children = new ArrayList<>();

        HtmlOutlineNode(String name, String detail, SymbolKind kind,
                        int startLine, int startCol, int endLine, int endCol) {
            this.name = name;
            this.detail = detail;
            this.kind = kind;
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

        DocumentSymbol toDocumentSymbol(TextSnapshot snapshot) {
            List<DocumentSymbol> childSymbols = new ArrayList<>();
            for (HtmlOutlineNode c : children) {
                childSymbols.add(c.toDocumentSymbol(snapshot));
            }
            LspRange range = new LspRange(new LspPosition(startLine, startCol), new LspPosition(endLine, endCol));
            LspRange selectionRange;
            if (name.startsWith("<") && name.endsWith(">")) {
                selectionRange = DocumentSymbolSelectionHelper.findTagSelectionRange(snapshot, range, name);
            } else {
                String raw = name;
                if (raw.startsWith("function ")) {
                    raw = raw.substring("function ".length());
                }
                int bracketIdx = raw.lastIndexOf(" [");
                if (bracketIdx > 0) {
                    raw = raw.substring(0, bracketIdx);
                }
                selectionRange = DocumentSymbolSelectionHelper.findIdentifierSelectionRange(snapshot, range, raw);
            }
            return new DocumentSymbol(name, detail, kind, null, range, selectionRange, childSymbols);
        }
    }
}
