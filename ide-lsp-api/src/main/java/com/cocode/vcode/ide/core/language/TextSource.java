package com.cocode.vcode.ide.core.language;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.lsp.OffsetIndexCache;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.nio.charset.StandardCharsets;

/**
 * Zero-copy text abstraction for parser input. Allows syntax parsers to inspect characters
 * or pull chunks of UTF-8 bytes for native engines without allocating duplicate full-text strings.
 */
public final class TextSource implements CharSequence {

    private final CharSequence charSequence;
    private final OffsetIndexCache offsetIndexCache;
    private byte[] cachedUtf8Bytes;

    public TextSource(@NonNull CharSequence charSequence) {
        this(charSequence, null);
    }

    public TextSource(@NonNull CharSequence charSequence, @Nullable OffsetIndexCache offsetIndexCache) {
        this.charSequence = charSequence != null ? charSequence : "";
        this.offsetIndexCache = offsetIndexCache;
    }

    @NonNull
    public static TextSource from(@Nullable CharSequence cs) {
        return new TextSource(cs != null ? cs : "");
    }

    @NonNull
    public static TextSource from(@Nullable TextSnapshot snapshot) {
        if (snapshot == null) {
            return new TextSource("");
        }
        return new TextSource(snapshot.getText(), snapshot.getOffsetIndexCache());
    }

    @Nullable
    public OffsetIndexCache getOffsetIndexCache() {
        return offsetIndexCache;
    }

    @Override
    public int length() {
        return charSequence.length();
    }

    @Override
    public char charAt(int index) {
        return charSequence.charAt(index);
    }

    @NonNull
    @Override
    public CharSequence subSequence(int start, int end) {
        return charSequence.subSequence(start, end);
    }

    @NonNull
    public String getText() {
        return charSequence.toString();
    }

    /**
     * Returns the full buffer converted to UTF-8 bytes for native C parser consumers.
     * Caches the converted byte array across queries.
     */
    @NonNull
    public synchronized byte[] getUtf8Bytes() {
        if (cachedUtf8Bytes == null) {
            cachedUtf8Bytes = charSequence.toString().getBytes(StandardCharsets.UTF_8);
        }
        return cachedUtf8Bytes;
    }

    /**
     * Copies a range of characters into the destination char array.
     */
    public void getChars(int srcBegin, int srcEnd, char[] dst, int dstBegin) {
        if (charSequence instanceof String) {
            ((String) charSequence).getChars(srcBegin, srcEnd, dst, dstBegin);
        } else if (charSequence instanceof StringBuilder) {
            ((StringBuilder) charSequence).getChars(srcBegin, srcEnd, dst, dstBegin);
        } else {
            for (int i = srcBegin; i < srcEnd; i++) {
                dst[dstBegin + (i - srcBegin)] = charSequence.charAt(i);
            }
        }
    }

    @NonNull
    @Override
    public String toString() {
        return charSequence.toString();
    }
}
