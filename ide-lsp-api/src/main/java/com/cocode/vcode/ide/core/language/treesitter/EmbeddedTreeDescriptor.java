package com.cocode.vcode.ide.core.language.treesitter;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;

import java.util.Objects;

/**
 * Metadata descriptor for an embedded sub-tree projected inside an outer document
 * (e.g. JavaScript inside an HTML &lt;script&gt; tag or CSS inside a &lt;style&gt; tag).
 */
public final class EmbeddedTreeDescriptor implements AutoCloseable {

    private final String languageId;
    private long nativeTreeHandle;
    private final int startByte;
    private final int endByte;
    private final int startRow;
    private final int startCol;
    private final int endRow;
    private final int endCol;

    public EmbeddedTreeDescriptor(@NonNull String languageId,
                                  long nativeTreeHandle,
                                  int startByte,
                                  int endByte,
                                  int startRow,
                                  int startCol,
                                  int endRow,
                                  int endCol) {
        this.languageId = Objects.requireNonNull(languageId, "languageId must not be null");
        this.nativeTreeHandle = nativeTreeHandle;
        this.startByte = startByte;
        this.endByte = endByte;
        this.startRow = startRow;
        this.startCol = startCol;
        this.endRow = endRow;
        this.endCol = endCol;
    }

    @NonNull
    public String getLanguageId() {
        return languageId;
    }

    public long getNativeTreeHandle() {
        return nativeTreeHandle;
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

    @Override
    public synchronized void close() {
        if (nativeTreeHandle != 0L) {
            if (TreeSitterNativePort.Global.get().isAvailable()) {
                TreeSitterNativePort.Global.get().deleteTree(nativeTreeHandle);
            }
            nativeTreeHandle = 0L;
        }
    }

    @NonNull
    @Override
    public String toString() {
        return "EmbeddedTreeDescriptor{" +
                "languageId='" + languageId + '\'' +
                ", nativeTreeHandle=" + nativeTreeHandle +
                ", range=[" + startRow + ":" + startCol + " - " + endRow + ":" + endCol + "]" +
                '}';
    }
}
