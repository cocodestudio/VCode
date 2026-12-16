package com.cocode.vcode.ide.core.provider;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterNativePort;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Hierarchical outline provider for JSON documents (.json, .jsonc).
 * Queries native Tree-sitter SCM declarations to project nested property pairs,
 * reconstructing an outline hierarchy based on lexical span containment.
 */
public final class JsonDocumentSymbolProvider implements DocumentSymbolProvider {

    private static final Pattern FALLBACK_KEY_PATTERN = Pattern.compile("\"([^\"]+)\"\\s*:");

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
                        final List<JsonOutlineNode> flatNodes = new ArrayList<>();
                        TreeSitterNativePort.Global.get().extractSymbols(lease.nativeTreePtr(), (descriptors, names) -> {
                            if (descriptors == null || names == null) return;
                            int count = Math.min(descriptors.length / 8, names.length);
                            for (int i = 0; i < count; i++) {
                                int base = i * 8;
                                int kindVal = descriptors[base + 0];
                                int startLine = descriptors[base + 1];
                                int startCol = descriptors[base + 2];
                                int endLine = descriptors[base + 3];
                                int endCol = descriptors[base + 4];
                                String rawName = names[i];

                                String cleanName = sanitizePropertyName(rawName);
                                SymbolKind kind = SymbolKind.fromValue(kindVal);
                                flatNodes.add(new JsonOutlineNode(cleanName, kind, startLine, startCol, endLine, endCol));
                            }
                        });

                        if (!flatNodes.isEmpty()) {
                            return buildHierarchy(flatNodes, snapshot);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }

            // Resilient fallback scanner for JSON key-value pairs
            return computeFallbackSymbols(text, token);
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    @NonNull
    private static List<DocumentSymbol> buildHierarchy(List<JsonOutlineNode> flatNodes, TextSnapshot snapshot) {
        List<JsonOutlineNode> rootNodes = new ArrayList<>();
        List<JsonOutlineNode> stack = new ArrayList<>();

        for (JsonOutlineNode node : flatNodes) {
            while (!stack.isEmpty() && !contains(stack.get(stack.size() - 1), node)) {
                stack.remove(stack.size() - 1);
            }

            if (stack.isEmpty()) {
                rootNodes.add(node);
            } else {
                stack.get(stack.size() - 1).children.add(node);
            }
            stack.add(node);
        }

        List<DocumentSymbol> results = new ArrayList<>(rootNodes.size());
        for (JsonOutlineNode root : rootNodes) {
            results.add(root.toDocumentSymbol(snapshot));
        }
        return results;
    }

    private static boolean contains(JsonOutlineNode parent, JsonOutlineNode child) {
        if (child.startLine < parent.startLine || child.endLine > parent.endLine) {
            return false;
        }
        if (child.startLine == parent.startLine && child.startCol < parent.startCol) {
            return false;
        }
        if (child.endLine == parent.endLine && child.endCol > parent.endCol) {
            return false;
        }
        return true;
    }

    private static String sanitizePropertyName(String raw) {
        if (raw == null) return "property";
        String trimmed = raw.trim();
        if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            return trimmed.substring(1, trimmed.length() - 1);
        }
        return trimmed.isEmpty() ? "property" : trimmed;
    }

    private static List<DocumentSymbol> computeFallbackSymbols(String text, CancellationToken token) {
        List<DocumentSymbol> symbols = new ArrayList<>();
        String[] lines = text.split("\n", -1);

        for (int i = 0; i < lines.length; i++) {
            if (token != null && token.isCancelled()) {
                return Collections.emptyList();
            }

            String line = lines[i];
            Matcher m = FALLBACK_KEY_PATTERN.matcher(line);
            while (m.find()) {
                String key = m.group(1);
                int startCol = m.start(1);
                int endCol = m.end(1);
                LspRange range = new LspRange(new LspPosition(i, startCol), new LspPosition(i, endCol));
                symbols.add(new DocumentSymbol(
                        key,
                        null,
                        SymbolKind.PROPERTY,
                        null,
                        range,
                        range,
                        new ArrayList<>()
                ));
            }
        }

        return symbols;
    }

    private static final class JsonOutlineNode {
        final String name;
        final SymbolKind kind;
        final int startLine;
        final int startCol;
        final int endLine;
        final int endCol;
        final List<JsonOutlineNode> children = new ArrayList<>();

        JsonOutlineNode(String name, SymbolKind kind, int startLine, int startCol, int endLine, int endCol) {
            this.name = name;
            this.kind = kind != null ? kind : SymbolKind.PROPERTY;
            this.startLine = startLine;
            this.startCol = startCol;
            this.endLine = endLine;
            this.endCol = endCol;
        }

        DocumentSymbol toDocumentSymbol(TextSnapshot snapshot) {
            LspRange range = new LspRange(new LspPosition(startLine, startCol), new LspPosition(endLine, endCol));
            LspRange selectionRange = DocumentSymbolSelectionHelper.findSubstringSelectionRange(snapshot, range, name);
            List<DocumentSymbol> childSymbols = new ArrayList<>(children.size());
            for (JsonOutlineNode child : children) {
                childSymbols.add(child.toDocumentSymbol(snapshot));
            }
            return new DocumentSymbol(name, null, kind, null, range, selectionRange, childSymbols);
        }
    }
}

