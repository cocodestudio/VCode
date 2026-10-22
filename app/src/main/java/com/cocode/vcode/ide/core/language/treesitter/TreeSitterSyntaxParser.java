package com.cocode.vcode.ide.core.language.treesitter;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.language.JavaSyntaxParser;
import com.cocode.vcode.ide.core.language.ParseResult;
import com.cocode.vcode.ide.core.language.SyntaxParser;
import com.cocode.vcode.ide.core.language.TextSource;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;

import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * High-performance syntax parser powered by the native Tree-sitter C99 engine.
 * Supports incremental tree edits and zero-copy in-memory flattening to {@link JsSyntaxTree}.
 * Gracefully falls back to pure-Java {@link JavaSyntaxParser} if the native bridge is unavailable.
 */
public class TreeSitterSyntaxParser implements SyntaxParser {

    private final String languageId;
    private final JavaSyntaxParser fallbackParser;
    private long parserPtr = 0L;
    private boolean closed = false;

    public TreeSitterSyntaxParser(@NonNull String languageId) {
        this.languageId = Objects.requireNonNull(languageId, "languageId must not be null");
        this.fallbackParser = new JavaSyntaxParser(languageId);

        if (NativeTreeSitterBridge.isAvailable()) {
            int langId = "typescript".equalsIgnoreCase(languageId)
                    ? NativeTreeSitterBridge.LANG_TYPESCRIPT
                    : NativeTreeSitterBridge.LANG_JAVASCRIPT;
            try {
                this.parserPtr = NativeTreeSitterBridge.nativeNewParser(langId);
            } catch (Throwable ignored) {
                this.parserPtr = 0L;
            }
        }
    }

    public TreeSitterSyntaxParser() {
        this("javascript");
    }

    @NonNull
    @Override
    public String getLanguageId() {
        return languageId;
    }

    public boolean isNativeActive() {
        return parserPtr != 0L;
    }

    @NonNull
    @Override
    public synchronized ParseResult parse(@NonNull TextSource source, @Nullable ParseResult oldResult) {
        if (parserPtr == 0L || closed) {
            return fallbackParser.parse(source, oldResult);
        }

        try {
            long newTree = NativeTreeSitterBridge.nativeParse(parserPtr, source, 0L);
            if (newTree == 0L) {
                return fallbackParser.parse(source, oldResult);
            }

            JsSyntaxTree syntaxTree = new JsSyntaxTree(1024);
            NativeTreeSitterBridge.nativeFlattenToSyntaxTree(newTree, syntaxTree);
            if (syntaxTree.nodesByOffset == null) {
                syntaxTree.buildNodesByOffset();
            }

            return new ParseResult(syntaxTree, newTree, false, () -> {
                NativeTreeSitterBridge.nativeDeleteTree(newTree);
            });
        } catch (Throwable t) {
            return fallbackParser.parse(source, oldResult);
        }
    }

    @NonNull
    @Override
    public synchronized ParseResult parseIncremental(@NonNull TextSource source, @NonNull TextEdit edit, @NonNull ParseResult oldResult) {
        if (parserPtr == 0L || closed || oldResult == null || oldResult.getNativeTreeHandle() == 0L) {
            return parse(source, oldResult);
        }

        long oldTree = oldResult.getNativeTreeHandle();
        try {
            // Compute byte and line/column metrics for native tree edit
            String text = source.getText();
            byte[] utf8 = source.getUtf8Bytes();

            int startRow = edit.range.start.line;
            int startCol = edit.range.start.character;
            int oldEndRow = edit.range.end.line;
            int oldEndCol = edit.range.end.character;

            int startCharOffset = getCharOffset(text, startRow, startCol);
            int oldEndCharOffset = getCharOffset(text, oldEndRow, oldEndCol);

            int startByte = getByteOffset(text, startCharOffset);
            int oldEndByte = getByteOffset(text, oldEndCharOffset);
            int newTextByteLen = edit.newText != null ? edit.newText.getBytes(StandardCharsets.UTF_8).length : 0;
            int newEndByte = startByte + newTextByteLen;

            int[] newEndRowCol = computeRowColAfterEdit(startRow, startCol, edit.newText);
            int newEndRow = newEndRowCol[0];
            int newEndCol = newEndRowCol[1];

            NativeTreeSitterBridge.nativeEditTree(oldTree, startByte, oldEndByte, newEndByte,
                    startRow, startCol, oldEndRow, oldEndCol, newEndRow, newEndCol);

            long newTree = NativeTreeSitterBridge.nativeParse(parserPtr, source, oldTree);
            if (newTree == 0L) {
                return parse(source, oldResult);
            }

            JsSyntaxTree syntaxTree = new JsSyntaxTree(1024);
            NativeTreeSitterBridge.nativeFlattenToSyntaxTree(newTree, syntaxTree);
            if (syntaxTree.nodesByOffset == null) {
                syntaxTree.buildNodesByOffset();
            }

            return new ParseResult(syntaxTree, newTree, true, () -> {
                NativeTreeSitterBridge.nativeDeleteTree(newTree);
            });
        } catch (Throwable t) {
            return parse(source, oldResult);
        }
    }

    private static int getCharOffset(String text, int row, int col) {
        if (text == null || text.isEmpty()) return 0;
        int currentLine = 0;
        int index = 0;
        int len = text.length();

        while (index < len && currentLine < row) {
            if (text.charAt(index) == '\n') {
                currentLine++;
            }
            index++;
        }
        return Math.min(len, index + col);
    }

    private static int getByteOffset(String text, int charOffset) {
        if (text == null || charOffset <= 0) return 0;
        int len = Math.min(text.length(), charOffset);
        return text.substring(0, len).getBytes(StandardCharsets.UTF_8).length;
    }

    private static int[] computeRowColAfterEdit(int startRow, int startCol, String newText) {
        if (newText == null || newText.isEmpty()) {
            return new int[]{startRow, startCol};
        }
        int row = startRow;
        int col = startCol;
        for (int i = 0; i < newText.length(); i++) {
            char c = newText.charAt(i);
            if (c == '\n') {
                row++;
                col = 0;
            } else {
                col++;
            }
        }
        return new int[]{row, col};
    }

    @Override
    public synchronized void close() {
        if (!closed) {
            closed = true;
            if (parserPtr != 0L) {
                try {
                    NativeTreeSitterBridge.nativeDeleteParser(parserPtr);
                } catch (Throwable ignored) {
                }
                parserPtr = 0L;
            }
        }
    }
}
