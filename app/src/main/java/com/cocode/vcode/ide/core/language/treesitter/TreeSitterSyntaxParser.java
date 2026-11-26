package com.cocode.vcode.ide.core.language.treesitter;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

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

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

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
        final AtomicBoolean flagActive = new AtomicBoolean(true);
        Runnable cancelListener = null;
        if (token != null && NativeTreeSitterBridge.isAvailable()) {
            try {
                cancelFlag = NativeTreeSitterBridge.nativeCreateCancellationFlag();
                final long flagRef = cancelFlag;
                cancelListener = () -> {
                    if (flagActive.get()) {
                        try {
                            NativeTreeSitterBridge.nativeSetCancellationFlag(flagRef, true);
                        } catch (Throwable ignored) {
                        }
                    }
                };
                token.onCancelled(cancelListener);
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
            flagActive.set(false);
            if (token != null && cancelListener != null) {
                token.removeListener(cancelListener);
            }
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
        final AtomicBoolean flagActive = new AtomicBoolean(true);
        Runnable cancelListener = null;
        if (token != null && NativeTreeSitterBridge.isAvailable()) {
            try {
                cancelFlag = NativeTreeSitterBridge.nativeCreateCancellationFlag();
                final long flagRef = cancelFlag;
                cancelListener = () -> {
                    if (flagActive.get()) {
                        try {
                            NativeTreeSitterBridge.nativeSetCancellationFlag(flagRef, true);
                        } catch (Throwable ignored) {
                        }
                    }
                };
                token.onCancelled(cancelListener);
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

            int startColByte = getUtf8ByteColumn(text, startRow, startCol);
            int oldEndColByte = (oldEndRow == startRow)
                    ? startColByte + Math.max(0, oldEndByte - startByte)
                    : getUtf8ByteColumn(text, oldEndRow, oldEndCol);

            long packedRowCol = computeRowColBytesAfterEdit(startRow, startColByte, edit.newText);
            int newEndRow = (int) (packedRowCol >>> 32);
            int newEndColByte = (int) (packedRowCol & 0xFFFFFFFFL);

            byte[] newBytes = edit.newText != null ? edit.newText.getBytes(StandardCharsets.UTF_8) : null;
            NativeTreeSitterBridge.nativeEditTree(oldTree, startByte, oldEndByte, newEndByte,
                    startRow, startColByte, oldEndRow, oldEndColByte, newEndRow, newEndColByte, newBytes);

            long newTree = NativeTreeSitterBridge.nativeParse(parserPtr, source, null, oldTree, cancelFlag);
            if (newTree == 0L) {
                return parse(source, oldResult, token);
            }

            return new ParseResult(null, newTree, true, () -> {
                NativeTreeSitterBridge.nativeDeleteTree(newTree);
            });
        } catch (Throwable t) {
            return parse(source, oldResult, token);
        } finally {
            flagActive.set(false);
            if (token != null && cancelListener != null) {
                token.removeListener(cancelListener);
            }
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
        final AtomicBoolean flagActive = new AtomicBoolean(true);
        Runnable cancelListener = null;
        if (token != null && NativeTreeSitterBridge.isAvailable()) {
            try {
                cancelFlag = NativeTreeSitterBridge.nativeCreateCancellationFlag();
                final long flagRef = cancelFlag;
                cancelListener = () -> {
                    if (flagActive.get()) {
                        try {
                            NativeTreeSitterBridge.nativeSetCancellationFlag(flagRef, true);
                        } catch (Throwable ignored) {
                        }
                    }
                };
                token.onCancelled(cancelListener);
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
            int startColByte = getUtf8ByteColumn(text, startRow, startCol);

            // Compute oldEndByte and oldEndColByte accurately from deleted text
            int oldDeletedByteLen = (editDiff.deletedText != null) ? countUtf8Bytes(editDiff.deletedText) : 0;
            int oldEndByte = startByte + oldDeletedByteLen;
            int oldEndColByte = computeOldEndColByte(startColByte, editDiff.deletedText, oldEndCol);

            // Compute newEndByte accurately from startByte + inserted UTF-8 byte length
            int newTextByteLen = editDiff.text != null ? countUtf8Bytes(editDiff.text) : 0;
            int newEndByte = startByte + newTextByteLen;

            long packedRowCol = computeRowColBytesAfterEdit(startRow, startColByte, editDiff.text);
            int newEndRow = (int) (packedRowCol >>> 32);
            int newEndColByte = (int) (packedRowCol & 0xFFFFFFFFL);

            byte[] newBytes = editDiff.text != null ? editDiff.text.getBytes(StandardCharsets.UTF_8) : null;
            NativeTreeSitterBridge.nativeEditTree(oldTree, startByte, oldEndByte, newEndByte,
                    startRow, startColByte, oldEndRow, oldEndColByte, newEndRow, newEndColByte, newBytes);

            long newTree = NativeTreeSitterBridge.nativeParse(parserPtr, source, null, oldTree, cancelFlag);
            if (newTree == 0L) {
                return parse(source, oldResult, token);
            }

            return new ParseResult(null, newTree, true, () -> {
                NativeTreeSitterBridge.nativeDeleteTree(newTree);
            });
        } catch (Throwable t) {
            return parse(source, oldResult, token);
        } finally {
            flagActive.set(false);
            if (token != null && cancelListener != null) {
                token.removeListener(cancelListener);
            }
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

    private static int getUtf8ByteColumn(@Nullable CharSequence text, int row, int utf16Col) {
        if (text == null || utf16Col <= 0) return 0;
        int len = text.length();
        int lineStart = 0;
        int currentRow = 0;
        while (lineStart < len && currentRow < row) {
            if (text.charAt(lineStart) == '\n') {
                currentRow++;
            }
            lineStart++;
        }
        int limit = Math.min(len, lineStart + utf16Col);
        int byteCol = 0;
        for (int i = lineStart; i < limit; i++) {
            char c = text.charAt(i);
            if (c <= 0x7F) {
                byteCol++;
            } else if (c <= 0x7FF) {
                byteCol += 2;
            } else if (Character.isHighSurrogate(c)) {
                byteCol += 4;
                if (i + 1 < limit && Character.isLowSurrogate(text.charAt(i + 1))) {
                    i++;
                }
            } else {
                byteCol += 3;
            }
        }
        return byteCol;
    }

    private static int computeOldEndColByte(int startColByte, @Nullable CharSequence deletedText, int fallbackCol) {
        if (deletedText == null || deletedText.length() == 0) {
            return startColByte;
        }
        int lastNewline = -1;
        int len = deletedText.length();
        for (int i = len - 1; i >= 0; i--) {
            if (deletedText.charAt(i) == '\n') {
                lastNewline = i;
                break;
            }
        }
        int tailBytes = 0;
        int start = lastNewline + 1;
        for (int i = start; i < len; i++) {
            char c = deletedText.charAt(i);
            if (c <= 0x7F) {
                tailBytes++;
            } else if (c <= 0x7FF) {
                tailBytes += 2;
            } else if (Character.isHighSurrogate(c)) {
                tailBytes += 4;
                if (i + 1 < len && Character.isLowSurrogate(deletedText.charAt(i + 1))) {
                    i++;
                }
            } else {
                tailBytes += 3;
            }
        }
        return (lastNewline < 0) ? (startColByte + tailBytes) : tailBytes;
    }

    private static long computeRowColBytesAfterEdit(int startRow, int startColByte, @Nullable CharSequence newText) {
        if (newText == null || newText.length() == 0) {
            return (((long) startRow) << 32) | (startColByte & 0xFFFFFFFFL);
        }
        int row = startRow;
        int colByte = startColByte;
        int len = newText.length();
        for (int i = 0; i < len; i++) {
            char c = newText.charAt(i);
            if (c == '\n') {
                row++;
                colByte = 0;
            } else if (c <= 0x7F) {
                colByte++;
            } else if (c <= 0x7FF) {
                colByte += 2;
            } else if (Character.isHighSurrogate(c)) {
                colByte += 4;
                if (i + 1 < len && Character.isLowSurrogate(newText.charAt(i + 1))) {
                    i++;
                }
            } else {
                colByte += 3;
            }
        }
        return (((long) row) << 32) | (colByte & 0xFFFFFFFFL);
    }

    /**
     * Immutable UTF-8 byte edit descriptor used to drive incremental Tree-sitter updates
     * across one or more queued editor mutations.
     */
    public static final class Utf8EditRecord {
        public final long fromVersion;
        public final long toVersion;
        public final int startByte;
        public final int oldEndByte;
        public final int newEndByte;
        public final int startRow;
        public final int startColByte;
        public final int oldEndRow;
        public final int oldEndColByte;
        public final int newEndRow;
        public final int newEndColByte;

        public Utf8EditRecord(long fromVersion, long toVersion,
                              int startByte, int oldEndByte, int newEndByte,
                              int startRow, int startColByte,
                              int oldEndRow, int oldEndColByte,
                              int newEndRow, int newEndColByte) {
            this.fromVersion = fromVersion;
            this.toVersion = toVersion;
            this.startByte = startByte;
            this.oldEndByte = oldEndByte;
            this.newEndByte = newEndByte;
            this.startRow = startRow;
            this.startColByte = startColByte;
            this.oldEndRow = oldEndRow;
            this.oldEndColByte = oldEndColByte;
            this.newEndRow = newEndRow;
            this.newEndColByte = newEndColByte;
        }
    }

    /**
     * Applies a chronologically ordered sequence of UTF-8 edits to {@code oldResult}'s
     * native tree before incrementally re-parsing {@code source}.
     */
    @NonNull
    public synchronized ParseResult parseIncrementalEdits(@NonNull TextSource source,
                                                          @NonNull java.util.List<Utf8EditRecord> edits,
                                                          @NonNull ParseResult oldResult,
                                                          @Nullable CancellationToken token) {
        if (token != null && token.isCancelled()) {
            return parse(source, oldResult, token);
        }
        if (parserPtr == 0L || closed || oldResult == null || oldResult.getNativeTreeHandle() == 0L || edits.isEmpty()) {
            return parse(source, oldResult, token);
        }

        long oldTree = oldResult.getNativeTreeHandle();
        long cancelFlag = 0L;
        final AtomicBoolean flagActive = new AtomicBoolean(true);
        Runnable cancelListener = null;
        if (token != null && NativeTreeSitterBridge.isAvailable()) {
            try {
                cancelFlag = NativeTreeSitterBridge.nativeCreateCancellationFlag();
                final long flagRef = cancelFlag;
                cancelListener = () -> {
                    if (flagActive.get()) {
                        try {
                            NativeTreeSitterBridge.nativeSetCancellationFlag(flagRef, true);
                        } catch (Throwable ignored) {
                        }
                    }
                };
                token.onCancelled(cancelListener);
                if (token.isCancelled()) {
                    NativeTreeSitterBridge.nativeSetCancellationFlag(flagRef, true);
                }
            } catch (Throwable ignored) {
                cancelFlag = 0L;
            }
        }

        try {
            byte[] singleEditBytes = null;
            if (edits.size() == 1) {
                Utf8EditRecord e = edits.get(0);
                if (e.startRow == e.newEndRow) {
                    singleEditBytes = extractSliceUtf8Bytes(source, e.startRow, e.startColByte,
                            e.newEndRow, e.newEndColByte, e.newEndByte - e.startByte);
                }
            }

            for (int i = 0; i < edits.size(); i++) {
                Utf8EditRecord e = edits.get(i);
                byte[] bytesForEdit = (edits.size() == 1) ? singleEditBytes : null;
                NativeTreeSitterBridge.nativeEditTree(
                        oldTree,
                        e.startByte, e.oldEndByte, e.newEndByte,
                        e.startRow, e.startColByte,
                        e.oldEndRow, e.oldEndColByte,
                        e.newEndRow, e.newEndColByte,
                        bytesForEdit);
            }

            byte[] fullBytes = (edits.size() == 1 && singleEditBytes != null) ? null : source.getUtf8Bytes();
            long newTree = NativeTreeSitterBridge.nativeParse(
                    parserPtr, source, fullBytes, oldTree, cancelFlag);
            if (newTree == 0L) {
                return parse(source, oldResult, token);
            }

            return new ParseResult(null, newTree, true, () -> {
                NativeTreeSitterBridge.nativeDeleteTree(newTree);
            });
        } catch (Throwable t) {
            return parse(source, oldResult, token);
        } finally {
            flagActive.set(false);
            if (token != null && cancelListener != null) {
                token.removeListener(cancelListener);
            }
            if (cancelFlag != 0L) {
                try {
                    NativeTreeSitterBridge.nativeDeleteCancellationFlag(cancelFlag);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    @Nullable
    private static byte[] extractSliceUtf8Bytes(@NonNull TextSource source,
                                               int startRow, int startColByte,
                                               int endRow, int endColByte,
                                               int expectedByteLen) {
        if (expectedByteLen <= 0) {
            return new byte[0];
        }
        if (expectedByteLen > 8192) {
            return null;
        }
        OffsetIndexCache cache = source.getOffsetIndexCache();
        int lineStartOffset = (cache != null)
                ? cache.toOffset(startRow, 0)
                : getCharOffset(source, startRow, 0);

        int textLen = source.length();
        int curOffset = lineStartOffset;
        int curByteCol = 0;
        int startChar = -1;
        int endChar = -1;

        while (curOffset < textLen) {
            if (curByteCol == startColByte && startChar == -1) {
                startChar = curOffset;
            }
            if (curByteCol == endColByte && startChar != -1) {
                endChar = curOffset;
                break;
            }
            if (curByteCol > endColByte) {
                break;
            }
            char c = source.charAt(curOffset);
            if (c == '\n') {
                break;
            }
            if (c <= 0x7F) {
                curByteCol++;
            } else if (c <= 0x7FF) {
                curByteCol += 2;
            } else if (Character.isHighSurrogate(c)) {
                curByteCol += 4;
                if (curOffset + 1 < textLen && Character.isLowSurrogate(source.charAt(curOffset + 1))) {
                    curOffset++;
                }
            } else {
                curByteCol += 3;
            }
            curOffset++;
        }

        if (startChar != -1 && endChar == -1 && curByteCol == endColByte) {
            endChar = curOffset;
        }

        if (startChar != -1 && endChar != -1 && endChar >= startChar) {
            CharSequence sub = source.subSequence(startChar, endChar);
            byte[] bytes = sub.toString().getBytes(StandardCharsets.UTF_8);
            if (bytes.length == expectedByteLen) {
                return bytes;
            }
        }
        return null;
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
