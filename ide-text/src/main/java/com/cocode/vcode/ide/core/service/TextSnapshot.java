package com.cocode.vcode.ide.core.service;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.lsp.OffsetIndexCache;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;

import java.util.Objects;

/**
 * Immutable, thread-safe snapshot of a document buffer at a specific revision.
 * Provides microsecond coordinate-to-offset mapping over an {@link OffsetIndexCache}.
 */
public final class TextSnapshot {

    private final String uri;
    @Nullable
    private final String hostUri;
    private final int version;
    private final String languageId;
    private volatile String text;
    private volatile java.util.function.Supplier<String> textSupplier;
    private volatile OffsetIndexCache offsetIndexCache;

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
        this(uri, null, version, languageId, text, cache);
    }

    public TextSnapshot(@NonNull String uri,
                        @Nullable String hostUri,
                        int version,
                        @Nullable String languageId,
                        @Nullable String text,
                        @Nullable OffsetIndexCache cache) {
        this.uri = Objects.requireNonNull(uri, "uri must not be null");
        this.hostUri = hostUri;
        this.version = version;
        this.languageId = (languageId != null && !languageId.isEmpty()) ? languageId : "plaintext";
        this.text = (text != null) ? text : "";
        this.textSupplier = null;
        this.offsetIndexCache = (cache != null) ? cache : new OffsetIndexCache(this.text);
    }

    public TextSnapshot(@NonNull String uri,
                        int version,
                        @Nullable String languageId,
                        @NonNull java.util.function.Supplier<String> textSupplier,
                        @Nullable OffsetIndexCache cache) {
        this.uri = Objects.requireNonNull(uri, "uri must not be null");
        this.hostUri = null;
        this.version = version;
        this.languageId = (languageId != null && !languageId.isEmpty()) ? languageId : "plaintext";
        this.text = null;
        this.textSupplier = Objects.requireNonNull(textSupplier, "textSupplier must not be null");
        // Keep lazy until getOffsetIndexCache() or getText() is actually demanded.
        this.offsetIndexCache = cache;
    }

    @NonNull
    public String getUri() {
        return uri;
    }

    @NonNull
    public String getHostUri() {
        return hostUri != null ? hostUri : uri;
    }

    public boolean isEmbeddedVirtual() {
        return hostUri != null;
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
        String result = this.text;
        if (result == null) {
            synchronized (this) {
                result = this.text;
                if (result == null && this.textSupplier != null) {
                    result = this.textSupplier.get();
                    if (result == null) result = "";
                    this.text = result;
                    this.textSupplier = null; // Release snapshot reference for GC
                }
            }
        }
        return result != null ? result : "";
    }

    public int length() {
        if (text != null) {
            return text.length();
        }
        return getOffsetIndexCache().getTextLength();
    }

    @NonNull
    public OffsetIndexCache getOffsetIndexCache() {
        OffsetIndexCache cache = offsetIndexCache;
        if (cache == null) {
            synchronized (this) {
                cache = offsetIndexCache;
                if (cache == null) {
                    cache = new OffsetIndexCache(getText());
                    offsetIndexCache = cache;
                }
            }
        }
        return cache;
    }

    public int getLineCount() {
        return getOffsetIndexCache().getLineCount();
    }

    public int lineCount() {
        return getLineCount();
    }

    @NonNull
    public String getLine(int lineIndex) {
        return getOffsetIndexCache().getLine(getText(), lineIndex);
    }

    public int toOffset(@Nullable LspPosition pos) {
        if (pos == null) return -1;
        return getOffsetIndexCache().toOffset(pos.line, pos.character);
    }

    public int toOffset(int line, int character) {
        return getOffsetIndexCache().toOffset(line, character);
    }

    @NonNull
    public LspPosition toPosition(int offset) {
        return getOffsetIndexCache().toPosition(offset);
    }

    public int toLine(int offset) {
        return getOffsetIndexCache().toLine(offset);
    }

    @NonNull
    public LspRange toRange(int startOffset, int endOffset) {
        LspPosition start = toPosition(startOffset);
        LspPosition end = toPosition(endOffset);
        return new LspRange(start, end);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof TextSnapshot)) return false;
        TextSnapshot that = (TextSnapshot) o;
        return version == that.version &&
                uri.equals(that.uri) &&
                languageId.equals(that.languageId) &&
                getText().equals(that.getText());
    }

    @Override
    public int hashCode() {
        return Objects.hash(uri, version, languageId, getText());
    }

    @NonNull
    @Override
    public String toString() {
        return "TextSnapshot{" +
                "uri='" + uri + '\'' +
                ", version=" + version +
                ", languageId='" + languageId + '\'' +
                ", length=" + length() +
                '}';
    }
}
