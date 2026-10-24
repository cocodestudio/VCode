package com.cocode.vcode.ide.core.service;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.lsp.LspDocument;
import com.cocode.vcode.ide.core.lsp.OffsetIndexCache;
import com.cocode.vcode.ide.core.lsp.LspRange;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;

import java.util.Objects;

/**
 * Immutable, thread-safe snapshot of a document buffer at a specific revision.
 * Provides microsecond coordinate-to-offset mapping and seamless backward-compatibility
 * with legacy {@link LspDocument} consumers.
 */
public final class TextSnapshot {

    private final String uri;
    private final int version;
    private final String languageId;
    private final String text;
    private final OffsetIndexCache offsetIndexCache;

    public TextSnapshot(@NonNull String uri,
                        int version,
                        @Nullable String languageId,
                        @Nullable String text) {
        this(uri, version, languageId, text, null);
    }

    public TextSnapshot(@NonNull String uri,
                        int version,
                        @Nullable String languageId,
                        @Nullable String text,
                        @Nullable OffsetIndexCache cache) {
        this.uri = Objects.requireNonNull(uri, "uri must not be null");
        this.version = version;
        this.languageId = (languageId != null && !languageId.isEmpty()) ? languageId : "plaintext";
        this.text = (text != null) ? text : "";
        this.offsetIndexCache = (cache != null) ? cache : new OffsetIndexCache(this.text);
    }

    @NonNull
    public String getUri() {
        return uri;
    }

    public int getVersion() {
        return version;
    }

    @NonNull
    public String getLanguageId() {
        return languageId;
    }

    @NonNull
    public String getText() {
        return text;
    }

    public int length() {
        return text.length();
    }

    @NonNull
    public OffsetIndexCache getOffsetIndexCache() {
        return offsetIndexCache;
    }

    public int getLineCount() {
        return offsetIndexCache.getLineCount();
    }

    @NonNull
    public String getLine(int lineIndex) {
        return offsetIndexCache.getLine(text, lineIndex);
    }

    public int toOffset(@Nullable LspPosition pos) {
        if (pos == null) return -1;
        return offsetIndexCache.toOffset(pos.line, pos.character);
    }

    public int toOffset(int line, int character) {
        return offsetIndexCache.toOffset(line, character);
    }

    @NonNull
    public com.cocode.vcode.ide.core.lsp.LspPosition toPosition(int offset) {
        return offsetIndexCache.toPosition(offset);
    }

    public int toLine(int offset) {
        return offsetIndexCache.toLine(offset);
    }

    @NonNull
    public LspRange toRange(int startOffset, int endOffset) {
        com.cocode.vcode.ide.core.lsp.LspPosition start = toPosition(startOffset);
        com.cocode.vcode.ide.core.lsp.LspPosition end = toPosition(endOffset);
        return new LspRange(start, end);
    }

    /**
     * Converts this snapshot into an immutable {@link LspDocument} representation for
     * legacy language server handlers.
     */
    @NonNull
    public LspDocument toLspDocument() {
        return new LspDocument(uri, text, languageId, version, offsetIndexCache);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof TextSnapshot)) return false;
        TextSnapshot that = (TextSnapshot) o;
        return version == that.version &&
                uri.equals(that.uri) &&
                languageId.equals(that.languageId) &&
                text.equals(that.text);
    }

    @Override
    public int hashCode() {
        return Objects.hash(uri, version, languageId, text);
    }

    @NonNull
    @Override
    public String toString() {
        return "TextSnapshot{" +
                "uri='" + uri + '\'' +
                ", version=" + version +
                ", languageId='" + languageId + '\'' +
                ", length=" + text.length() +
                '}';
    }
}
