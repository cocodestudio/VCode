package com.cocode.vcode.ide.core.provider;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterNativePort;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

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
 * Hierarchical outline provider for Markdown documents (.md, .markdown).
 * Extracts ATX headings (# through ######) and code blocks using native
 * Tree-sitter queries with a pure-Java regex/line scanning fallback.
 */
public final class MarkdownDocumentSymbolProvider implements DocumentSymbolProvider {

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
                        TreeSitterNativePort.Global.get().extractSymbols(lease.nativeTreePtr(), (descriptors, names) -> {
                            reconstructMarkdownSymbols(descriptors, names, snapshot, nativeSymbols);
                        });

                        // Reuse cached embedded sub-trees from fenced code blocks
                        for (EmbeddedSubTree inj : lease.embeddedTrees()) {
                            if (inj == null || inj.getNativeTreePtr() == 0L) {
                                continue;
                            }
                            TreeSitterNativePort.Global.get().extractSymbols(inj.getNativeTreePtr(), (subDesc, subNames) -> {
                                if (subDesc == null || subNames == null) return;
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
                                    LspRange r = new LspRange(new LspPosition(sRow, sCol), new LspPosition(eRow, eCol));
                                    LspRange selRange = DocumentSymbolSelectionHelper.findIdentifierSelectionRange(snapshot, r, sName);
                                    DocumentSymbol childSymbol = new DocumentSymbol(
                                            sName + " [" + inj.getLanguageId() + "]",
                                            "[" + inj.getLanguageId() + "]",
                                            kind,
                                            null,
                                            r,
                                            selRange,
                                            new ArrayList<>()
                                    );
                                    DocumentSymbol targetParent = findDeepestContainingSymbol(nativeSymbols, sRow, sCol, eRow, eCol);
                                    if (targetParent != null && targetParent.children != null) {
                                        targetParent.children.add(childSymbol);
                                    } else {
                                        nativeSymbols.add(childSymbol);
                                    }
                                }
                            });
                        }

                        if (!nativeSymbols.isEmpty()) {
                            return nativeSymbols;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }

            // Fallback scanner for ATX headings
            List<DocumentSymbol> symbols = new ArrayList<>();
            String[] lines = text.split("\n", -1);

            for (int i = 0; i < lines.length; i++) {
                if (token != null && token.isCancelled()) return Collections.emptyList();
                String line = lines[i];
                int hashCount = 0;
                while (hashCount < line.length() && line.charAt(hashCount) == '#') {
                    hashCount++;
                }

                if (hashCount >= 1 && hashCount <= 6 && hashCount < line.length() && line.charAt(hashCount) == ' ') {
                    String title = line.substring(hashCount + 1).trim();
                    LspPosition startPos = new LspPosition(i, 0);
                    LspPosition endPos = new LspPosition(i, line.length());
                    LspRange range = new LspRange(startPos, endPos);
                    int titleStart = title.isEmpty() ? hashCount + 1 : line.indexOf(title, hashCount + 1);
                    if (titleStart < 0) titleStart = hashCount + 1;
                    LspRange selectionRange = new LspRange(
                            new LspPosition(i, titleStart),
                            new LspPosition(i, titleStart + title.length())
                    );
                    symbols.add(new DocumentSymbol(title, "H" + hashCount, SymbolKind.STRING, null, range, selectionRange, new ArrayList<>()));
                }
            }

            return symbols;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    private static void reconstructMarkdownSymbols(int[] descriptors,
                                                   String[] names,
                                                   TextSnapshot snapshot,
                                                   List<DocumentSymbol> output) {
        if (descriptors == null || names == null) return;
        int count = Math.min(descriptors.length / 8, names.length);

        for (int i = 0; i < count; i++) {
            int base = i * 8;
            int kindVal = descriptors[base + 0];
            int startLine = descriptors[base + 1];
            int startCol = descriptors[base + 2];
            int endLine = descriptors[base + 3];
            int endCol = descriptors[base + 4];
            String name = names[i];
            if (name == null || name.isEmpty()) {
                name = "Section";
            }

            SymbolKind kind = SymbolKind.fromValue(kindVal);
            LspRange range = new LspRange(new LspPosition(startLine, startCol), new LspPosition(endLine, endCol));
            LspRange selectionRange = DocumentSymbolSelectionHelper.findSubstringSelectionRange(snapshot, range, name);
            output.add(new DocumentSymbol(name, null, kind, null, range, selectionRange, new ArrayList<>()));
        }
    }

    @Nullable
    private static DocumentSymbol findDeepestContainingSymbol(List<DocumentSymbol> symbols,
                                                              int startRow, int startCol,
                                                              int endRow, int endCol) {
        if (symbols == null) return null;
        for (DocumentSymbol sym : symbols) {
            if (sym.range != null) {
                int pStartRow = sym.range.start.line;
                int pStartCol = sym.range.start.character;
                int pEndRow = sym.range.end.line;
                int pEndCol = sym.range.end.character;

                boolean contains = (startRow > pStartRow || (startRow == pStartRow && startCol >= pStartCol))
                        && (endRow < pEndRow || (endRow == pEndRow && endCol <= pEndCol));
                if (contains) {
                    if (sym.children != null && !sym.children.isEmpty()) {
                        DocumentSymbol deeper = findDeepestContainingSymbol(sym.children, startRow, startCol, endRow, endCol);
                        if (deeper != null) return deeper;
                    }
                    return sym;
                }
            }
        }
        return null;
    }
}
