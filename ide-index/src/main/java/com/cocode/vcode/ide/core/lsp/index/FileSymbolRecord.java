package com.cocode.vcode.ide.core.lsp.index;

import com.cocode.vcode.ide.core.lsp.SymbolEntry;

import java.util.Collections;
import java.util.List;

/**
 * In-memory record holding file metadata (timestamp and length) and its extracted symbols.
 */
public final class FileSymbolRecord {
    public final long lastModified;
    public final long fileLength;
    public final List<SymbolEntry> symbols;
    public final int segmentId;
    public final long segmentOffset;

    public FileSymbolRecord(long lastModified, long fileLength, List<SymbolEntry> symbols, int segmentId, long segmentOffset) {
        this.lastModified = lastModified;
        this.fileLength = fileLength;
        this.symbols = symbols != null ? symbols : Collections.emptyList();
        this.segmentId = segmentId;
        this.segmentOffset = segmentOffset;
    }

    public FileSymbolRecord(long lastModified, long fileLength, List<SymbolEntry> symbols, int segmentId) {
        this(lastModified, fileLength, symbols, segmentId, 0L);
    }

    public FileSymbolRecord(long lastModified, long fileLength, List<SymbolEntry> symbols) {
        this(lastModified, fileLength, symbols, 0, 0L);
    }
}
