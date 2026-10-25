package com.cocode.vcode.ide.core.provider;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.language.ParseResult;
import com.cocode.vcode.ide.core.language.treesitter.NativeTreeSitterBridge;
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
            ParseResult pr = null;
            try {
                pr = LanguageServiceFacade.getInstance()
                        .getOrComputeParseResult(snapshot.getUri(), snapshot, token);
            } catch (Throwable ignored) {
            }

            // Zero-copy direct native Tree-sitter query path
            if (pr != null && !pr.isClosed() && pr.getNativeTreeHandle() != 0L && NativeTreeSitterBridge.isAvailable()) {
                final List<DocumentSymbol> nativeSymbols = new ArrayList<>();
                NativeTreeSitterBridge.nativeExtractSymbols(pr.getNativeTreeHandle(), (descriptors, names) -> {
                    reconstructMarkdownSymbols(descriptors, names, nativeSymbols);
                });
                if (!nativeSymbols.isEmpty()) {
                    return nativeSymbols;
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
                    symbols.add(new DocumentSymbol(title, "H" + hashCount, SymbolKind.STRING, null, range, range, new ArrayList<>()));
                }
            }

            return symbols;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    private static void reconstructMarkdownSymbols(int[] descriptors, String[] names, List<DocumentSymbol> output) {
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
            output.add(new DocumentSymbol(name, null, kind, null, range, range, new ArrayList<>()));
        }
    }
}
