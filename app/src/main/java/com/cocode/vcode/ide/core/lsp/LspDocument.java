package com.cocode.vcode.ide.core.lsp;

/**
 * Immutable snapshot of a document at a specific version.
 * <p>
 * Passed to {@link LspServer} on every request. Being immutable ensures the server
 * can process the document on a background thread without racing with further edits
 * on the UI thread.
 */
public final class LspDocument {

    /**
     * Absolute file path used as a stable identifier (e.g. {@code /storage/.../index.html}).
     */
    public final String uri;

    /**
     * Full text content of the document at this version. May be lazily materialized
     * via {@link #getText()} when wrapped around an immutable {@link com.cocode.vcode.ide.core.service.TextSnapshot}.
     */
    public volatile String text;

    /**
     * LSP language identifier (e.g. {@code "html"}, {@code "css"}, {@code "javascript"}).
     * Must match {@link LspServer#getLanguageId()}.
     */
    public final String languageId;

    /**
     * Monotonically increasing counter, incremented on every edit.
     * Allows servers to detect stale responses and discard them.
     */
    public final int version;

    /**
     * Precomputed line offset cache providing O(1) position ↔ flat offset lookups.
     */
    private final OffsetIndexCache indexCache;

    /**
     * Underlying immutable text snapshot if this document view was created lazily.
     */
    private final com.cocode.vcode.ide.core.service.TextSnapshot snapshot;

    public LspDocument(String uri, String text, String languageId, int version) {
        this(uri, text, languageId, version, null);
    }

    public LspDocument(String uri, String text, String languageId, int version, OffsetIndexCache cache) {
        this.snapshot = null;
        this.uri = uri;
        this.text = text != null ? text : "";
        this.languageId = languageId != null ? languageId : "plaintext";
        this.version = version;
        this.indexCache = (cache != null) ? cache : new OffsetIndexCache(this.text);
    }

    /**
     * Constructs a lightweight {@link LspDocument} view wrapping a {@link com.cocode.vcode.ide.core.service.TextSnapshot}
     * without eagerly materializing its text string.
     */
    public LspDocument(@androidx.annotation.NonNull com.cocode.vcode.ide.core.service.TextSnapshot snapshot) {
        this.snapshot = java.util.Objects.requireNonNull(snapshot, "snapshot must not be null");
        this.uri = snapshot.getUri();
        this.languageId = snapshot.getLanguageId();
        this.version = snapshot.getVersion();
        this.indexCache = snapshot.getOffsetIndexCache();
        this.text = null;
    }

    /**
     * Returns the full text content of this document, lazily materializing it from the
     * underlying {@link com.cocode.vcode.ide.core.service.TextSnapshot} if deferred.
     */
    @androidx.annotation.NonNull
    public String getText() {
        String t = text;
        if (t == null) {
            if (snapshot != null) {
                t = snapshot.getText();
                this.text = t;
            } else {
                t = "";
                this.text = t;
            }
        }
        return t;
    }

    /**
     * Returns the precomputed line offset cache for this document.
     */
    public OffsetIndexCache getOffsetIndexCache() {
        return indexCache;
    }

    /**
     * Returns the number of lines in the document in O(1).
     */
    public int lineCount() {
        return indexCache.getLineCount();
    }

    /**
     * Returns the text of a specific zero-based line, without the trailing newline in O(1).
     * Returns an empty string if the line index is out of bounds.
     */
    public String getLine(int lineIndex) {
        return indexCache.getLine(getText(), lineIndex);
    }

    /**
     * Converts a zero-based (line, character) position to a flat character offset in O(1).
     * Returns -1 if the position is out of range.
     */
    public int toOffset(LspPosition pos) {
        return indexCache.toOffset(pos);
    }

    /**
     * Converts an {@link com.cocode.vcode.ide.core.lsp.model.LspPosition} to a flat character offset in O(1).
     */
    public int toOffset(com.cocode.vcode.ide.core.lsp.model.LspPosition pos) {
        return indexCache.toOffset(pos);
    }

    /**
     * Converts a flat character offset to a zero-based (line, character) position.
     */
    public LspPosition toPosition(int offset) {
        return indexCache.toPosition(offset);
    }

    /**
     * Converts a flat character offset to a model LspPosition.
     */
    public com.cocode.vcode.ide.core.lsp.model.LspPosition toModelPosition(int offset) {
        LspPosition p = toPosition(offset);
        return new com.cocode.vcode.ide.core.lsp.model.LspPosition(p.line, p.character);
    }

    public com.cocode.vcode.ide.core.lsp.model.LspPosition toModelPosition(LspPosition pos) {
        if (pos == null) return new com.cocode.vcode.ide.core.lsp.model.LspPosition(0, 0);
        return new com.cocode.vcode.ide.core.lsp.model.LspPosition(pos.line, pos.character);
    }

    /**
     * Converts start and end flat offsets to a model LspRange.
     */
    public com.cocode.vcode.ide.core.lsp.model.LspRange toModelRange(int startOffset, int endOffset) {
        return new com.cocode.vcode.ide.core.lsp.model.LspRange(toModelPosition(startOffset), toModelPosition(endOffset));
    }
}
