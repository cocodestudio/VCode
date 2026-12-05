package com.cocode.vcode.ide.core.language.treesitter;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Native syntax sub-tree handle embedded inside a host {@link CstHandle} (for example,
 * {@code <script>} or {@code <style>} regions in HTML or fenced code blocks in Markdown).
 * Lifecycle is tied strictly to its owning {@link CstHandle}; {@link #dispose()} deletes the
 * underlying native tree only once the parent handle's reference count drops to zero.
 */
public final class EmbeddedSubTree {

    private final String languageId;
    private final long nativeTreePtr;
    private final int startOffset;
    private final int endOffset;
    private final int startByte;
    private final int endByte;
    private final int startRow;
    private final int startCol;
    private final int endRow;
    private final int endCol;
    private final boolean module;
    private final AtomicBoolean disposed = new AtomicBoolean(false);

    public EmbeddedSubTree(@NonNull String languageId,
                           long nativeTreePtr,
                           int startOffset,
                           int endOffset,
                           int startByte,
                           int endByte,
                           int startRow,
                           int startCol,
                           int endRow,
                           int endCol,
                           boolean module) {
        this.languageId = Objects.requireNonNull(languageId, "languageId must not be null");
        this.nativeTreePtr = nativeTreePtr;
        this.startOffset = startOffset;
        this.endOffset = endOffset;
        this.startByte = startByte;
        this.endByte = endByte;
        this.startRow = startRow;
        this.startCol = startCol;
        this.endRow = endRow;
        this.endCol = endCol;
        this.module = module;
    }

    @NonNull
    public String getLanguageId() {
        return languageId;
    }

    public long getNativeTreePtr() {
        return disposed.get() ? 0L : nativeTreePtr;
    }

    public int getStartOffset() {
        return startOffset;
    }

    public int getEndOffset() {
        return endOffset;
    }

    public int getStartByte() {
        return startByte;
    }

    public int getEndByte() {
        return endByte;
    }

    public int getStartRow() {
        return startRow;
    }

    public int getStartCol() {
        return startCol;
    }

    public int getEndRow() {
        return endRow;
    }

    public int getEndCol() {
        return endCol;
    }

    public boolean isModule() {
        return module;
    }

    public boolean containsOffset(int offset) {
        return offset >= startOffset && offset <= endOffset;
    }

    public boolean isDisposed() {
        return disposed.get();
    }

    public void dispose() {
        TreeSitterNativePort port = TreeSitterNativePort.Global.get();
        if (disposed.compareAndSet(false, true) && nativeTreePtr != 0L && port.isAvailable()) {
            try {
                port.deleteTree(nativeTreePtr);
            } catch (Throwable ignored) {
            }
        }
    }
}
