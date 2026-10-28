package com.cocode.vcode.ide.core.language.treesitter;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.language.JavaSyntaxParser;
import com.cocode.vcode.ide.core.language.ParseResult;
import com.cocode.vcode.ide.core.language.SyntaxParser;
import com.cocode.vcode.ide.core.language.TextSource;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.OffsetIndexCache;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;
import com.cocode.vcode.ide.core.service.DocumentStore;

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
            int langId;
            if ("typescript".equalsIgnoreCase(languageId) || "ts".equalsIgnoreCase(languageId)) {
                langId = NativeTreeSitterBridge.LANG_TYPESCRIPT;
            } else if ("html".equalsIgnoreCase(languageId) || "htm".equalsIgnoreCase(languageId)) {
                langId = NativeTreeSitterBridge.LANG_HTML;
            } else if ("css".equalsIgnoreCase(languageId) || "scss".equalsIgnoreCase(languageId)) {
                langId = NativeTreeSitterBridge.LANG_CSS;
            } else if ("markdown".equalsIgnoreCase(languageId) || "md".equalsIgnoreCase(languageId)) {
                langId = NativeTreeSitterBridge.LANG_MARKDOWN;
            } else if ("json".equalsIgnoreCase(languageId) || "jsonc".equalsIgnoreCase(languageId)) {
                langId = NativeTreeSitterBridge.LANG_JSON;
            } else {
                langId = NativeTreeSitterBridge.LANG_JAVASCRIPT;
            }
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
        return parse(source, oldResult, null);
    }

    @NonNull
    @Override
    public synchronized ParseResult parse(@NonNull TextSource source,
                                          @Nullable ParseResult oldResult,
                                          @Nullable CancellationToken token) {
        if (token != null && token.isCancelled()) {
            return fallbackParser.parse(source, oldResult, token);
        }
        if (parserPtr == 0L || closed) {
            return fallbackParser.parse(source, oldResult, token);
        }

        long cancelFlag = 0L;
        if (token != null && NativeTreeSitterBridge.isAvailable()) {
            try {
                cancelFlag = NativeTreeSitterBridge.nativeCreateCancellationFlag();
                final long flagRef = cancelFlag;
                token.onCancelled(() -> {
                    try {
                        NativeTreeSitterBridge.nativeSetCancellationFlag(flagRef, true);
                    } catch (Throwable ignored) {
                    }
                });
                if (token.isCancelled()) {
                    NativeTreeSitterBridge.nativeSetCancellationFlag(flagRef, true);
                }
            } catch (Throwable ignored) {
                cancelFlag = 0L;
            }
        }

        try {
            long newTree = NativeTreeSitterBridge.nativeParse(parserPtr, source, 0L, cancelFlag);
            if (newTree == 0L) {
                return fallbackParser.parse(source, oldResult, token);
            }

            return new ParseResult(null, newTree, false, () -> {
                NativeTreeSitterBridge.nativeDeleteTree(newTree);
            });
        } catch (Throwable t) {
            return fallbackParser.parse(source, oldResult, token);
        } finally {
            if (cancelFlag != 0L) {
                try {
                    NativeTreeSitterBridge.nativeDeleteCancellationFlag(cancelFlag);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    @NonNull
    @Override
    public synchronized ParseResult parseIncremental(@NonNull TextSource source,
                                                     @NonNull TextEdit edit,
                                                     @NonNull ParseResult oldResult) {
        return parseIncremental(source, edit, oldResult, null);
    }

    @NonNull
    @Override
    public synchronized ParseResult parseIncremental(@NonNull TextSource source,
                                                     @NonNull TextEdit edit,
                                                     @NonNull ParseResult oldResult,
                                                     @Nullable CancellationToken token) {
        if (token != null && token.isCancelled()) {
            return parse(source, oldResult, token);
        }
        if (parserPtr == 0L || closed || oldResult == null || oldResult.getNativeTreeHandle() == 0L) {
            return parse(source, oldResult, token);
        }

        long oldTree = oldResult.getNativeTreeHandle();
        long cancelFlag = 0L;
        if (token != null && NativeTreeSitterBridge.isAvailable()) {
            try {
                cancelFlag = NativeTreeSitterBridge.nativeCreateCancellationFlag();
                final long flagRef = cancelFlag;
                token.onCancelled(() -> {
                    try {
                        NativeTreeSitterBridge.nativeSetCancellationFlag(flagRef, true);
                    } catch (Throwable ignored) {
                    }
                });
                if (token.isCancelled()) {
                    NativeTreeSitterBridge.nativeSetCancellationFlag(flagRef, true);
                }
            } catch (Throwable ignored) {
                cancelFlag = 0L;
            }
        }

        try {
            String text = source.getText();
            int startRow = edit.range.start.line;
            int startCol = edit.range.start.character;
            int oldEndRow = edit.range.end.line;
            int oldEndCol = edit.range.end.character;

            OffsetIndexCache cache = source.getOffsetIndexCache();
            int startCharOffset = (cache != null)
                    ? cache.toOffset(startRow, startCol)
                    : getCharOffset(text, startRow, startCol);
            int oldEndCharOffset = (cache != null)
                    ? cache.toOffset(oldEndRow, oldEndCol)
                    : getCharOffset(text, oldEndRow, oldEndCol);

            int startByte = getUtf8ByteOffset(text, startCharOffset);
            int oldEndByte = getUtf8ByteOffset(text, oldEndCharOffset);
            int newTextByteLen = edit.newText != null ? countUtf8Bytes(edit.newText) : 0;
            int newEndByte = startByte + newTextByteLen;

            long packedRowCol = computeRowColAfterEdit(startRow, startCol, edit.newText);
            int newEndRow = (int) (packedRowCol >>> 32);
            int newEndCol = (int) (packedRowCol & 0xFFFFFFFFL);

            NativeTreeSitterBridge.nativeEditTree(oldTree, startByte, oldEndByte, newEndByte,
                    startRow, startCol, oldEndRow, oldEndCol, newEndRow, newEndCol);

            long newTree = NativeTreeSitterBridge.nativeParse(parserPtr, source, oldTree, cancelFlag);
            if (newTree == 0L) {
                return parse(source, oldResult, token);
            }

            return new ParseResult(null, newTree, true, () -> {
                NativeTreeSitterBridge.nativeDeleteTree(newTree);
            });
        } catch (Throwable t) {
            return parse(source, oldResult, token);
        } finally {
            if (cancelFlag != 0L) {
                try {
                    NativeTreeSitterBridge.nativeDeleteCancellationFlag(cancelFlag);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    @NonNull
    @Override
    public synchronized ParseResult parseIncremental(@NonNull TextSource source,
                                                     @NonNull DocumentStore.EditDiff editDiff,
                                                     @NonNull ParseResult oldResult,
                                                     @Nullable CancellationToken token) {
        if (token != null && token.isCancelled()) {
            return parse(source, oldResult, token);
        }
        if (parserPtr == 0L || closed || oldResult == null || oldResult.getNativeTreeHandle() == 0L) {
            return parse(source, oldResult, token);
        }

        long oldTree = oldResult.getNativeTreeHandle();
        long cancelFlag = 0L;
        if (token != null && NativeTreeSitterBridge.isAvailable()) {
            try {
                cancelFlag = NativeTreeSitterBridge.nativeCreateCancellationFlag();
                final long flagRef = cancelFlag;
                token.onCancelled(() -> {
                    try {
                        NativeTreeSitterBridge.nativeSetCancellationFlag(flagRef, true);
                    } catch (Throwable ignored) {
                    }
                });
                if (token.isCancelled()) {
                    NativeTreeSitterBridge.nativeSetCancellationFlag(flagRef, true);
                }
            } catch (Throwable ignored) {
                cancelFlag = 0L;
            }
        }

        try {
            String text = source.getText();
            int startCharOffset = editDiff.startOffset;

            int startRow = editDiff.startLine;
            int startCol = editDiff.startCol;
            int oldEndRow = editDiff.oldEndLine;
            int oldEndCol = editDiff.oldEndCol;

            // Fallback to cache lookup only if line/col info was not supplied
            if (startRow == 0 && startCol == 0 && oldEndRow == 0 && oldEndCol == 0 && editDiff.oldLength > 0) {
                OffsetIndexCache cache = source.getOffsetIndexCache();
                if (cache != null) {
                    LspPosition startPos = cache.toPosition(startCharOffset);
                    LspPosition oldEndPos = cache.toPosition(startCharOffset + editDiff.oldLength);
                    startRow = startPos.line;
                    startCol = startPos.character;
                    oldEndRow = oldEndPos.line;
                    oldEndCol = oldEndPos.character;
                }
            }

            // Start byte in both old and new documents is identical because startCharOffset is before the edit
            int startByte = getUtf8ByteOffset(text, startCharOffset);

            // Compute oldEndByte accurately from startByte + deleted UTF-8 byte length
            int oldDeletedByteLen = (editDiff.deletedText != null) ? countUtf8Bytes(editDiff.deletedText) : 0;
            int oldEndByte = startByte + oldDeletedByteLen;

            // Compute newEndByte accurately from startByte + inserted UTF-8 byte length
            int newTextByteLen = editDiff.text != null ? countUtf8Bytes(editDiff.text) : 0;
            int newEndByte = startByte + newTextByteLen;

            long packedRowCol = computeRowColAfterEdit(startRow, startCol, editDiff.text);
            int newEndRow = (int) (packedRowCol >>> 32);
            int newEndCol = (int) (packedRowCol & 0xFFFFFFFFL);

            NativeTreeSitterBridge.nativeEditTree(oldTree, startByte, oldEndByte, newEndByte,
                    startRow, startCol, oldEndRow, oldEndCol, newEndRow, newEndCol);

            long newTree = NativeTreeSitterBridge.nativeParse(parserPtr, source, source.getUtf8Bytes(), oldTree, cancelFlag);
            if (newTree == 0L) {
                return parse(source, oldResult, token);
            }

            return new ParseResult(null, newTree, true, () -> {
                NativeTreeSitterBridge.nativeDeleteTree(newTree);
            });
        } catch (Throwable t) {
            return parse(source, oldResult, token);
        } finally {
            if (cancelFlag != 0L) {
                try {
                    NativeTreeSitterBridge.nativeDeleteCancellationFlag(cancelFlag);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * Walks the given character sequence up to charOffset calculating UTF-8 byte length
     * using zero-allocation bitwise checks.
     */
    public static int getUtf8ByteOffset(@Nullable CharSequence cs, int charOffset) {
        if (cs == null || charOffset <= 0) return 0;
        int limit = Math.min(cs.length(), charOffset);
        int byteCount = 0;
        for (int i = 0; i < limit; i++) {
            char c = cs.charAt(i);
            if (c <= 0x7F) {
                byteCount++;
            } else if (c <= 0x7FF) {
                byteCount += 2;
            } else if (Character.isHighSurrogate(c)) {
                byteCount += 4;
                i++; // Skip low surrogate
            } else {
                byteCount += 3;
            }
        }
        return byteCount;
    }

    /**
     * Counts the exact UTF-8 byte length of a character sequence without array or String allocations.
     */
    public static int countUtf8Bytes(@Nullable CharSequence cs) {
        if (cs == null) return 0;
        int len = cs.length();
        int byteCount = 0;
        for (int i = 0; i < len; i++) {
            char c = cs.charAt(i);
            if (c <= 0x7F) {
                byteCount++;
            } else if (c <= 0x7FF) {
                byteCount += 2;
            } else if (Character.isHighSurrogate(c)) {
                byteCount += 4;
                i++; // Skip low surrogate
            } else {
                byteCount += 3;
            }
        }
        return byteCount;
    }

    private static int getCharOffset(CharSequence text, int row, int col) {
        if (text == null || text.length() == 0) return 0;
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

    private static long computeRowColAfterEdit(int startRow, int startCol, @Nullable CharSequence newText) {
        if (newText == null || newText.length() == 0) {
            return (((long) startRow) << 32) | (startCol & 0xFFFFFFFFL);
        }
        int row = startRow;
        int col = startCol;
        int len = newText.length();
        for (int i = 0; i < len; i++) {
            char c = newText.charAt(i);
            if (c == '\n') {
                row++;
                col = 0;
            } else {
                col++;
            }
        }
        return (((long) row) << 32) | (col & 0xFFFFFFFFL);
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
