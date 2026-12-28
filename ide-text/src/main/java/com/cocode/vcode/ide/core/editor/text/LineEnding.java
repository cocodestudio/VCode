package com.cocode.vcode.ide.core.editor.text;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

/**
 * Represents the line-ending convention of a text document.
 *
 * <p>Internally {@link Content} always stores lines normalized to LF ({@code '\n'}) so cursor
 * offsets and line indexing stay uniform, while keeping the original ending here for lossless
 * write-back on save.
 */
public enum LineEnding {
    LF("\n"),
    CRLF("\r\n");

    private final String sequence;

    LineEnding(@NonNull String sequence) {
        this.sequence = sequence;
    }

    @NonNull
    public String getSequence() {
        return sequence;
    }

    /**
     * Detects whether {@code text} uses CRLF or LF line endings.
     *
     * <p>Returns {@link #CRLF} when at least one {@code "\r\n"} pair is present and CRLF endings
     * are at least as common as bare LF endings (or when the file has only CRLF endings).
     * Defaults to {@link #LF} for empty or single-line input.
     */
    @NonNull
    public static LineEnding detect(@Nullable CharSequence text) {
        if (text == null) {
            return LF;
        }
        int crlfCount = 0;
        int lfCount = 0;
        int len = text.length();
        for (int i = 0; i < len; i++) {
            char c = text.charAt(i);
            if (c == '\r') {
                if (i + 1 < len && text.charAt(i + 1) == '\n') {
                    crlfCount++;
                    i++;
                }
            } else if (c == '\n') {
                lfCount++;
            }
        }
        return (crlfCount > 0 && crlfCount >= lfCount) ? CRLF : LF;
    }

    /**
     * Normalizes {@code "\r\n"} and stray bare {@code '\r'} characters to {@code '\n'}.
     *
     * <p>Returns the original {@link CharSequence} without allocating when no {@code '\r'} is
     * present.
     */
    @NonNull
    public static CharSequence normalizeToLf(@Nullable CharSequence text) {
        if (text == null || text.length() == 0) {
            return "";
        }
        int len = text.length();
        int firstCr = -1;
        for (int i = 0; i < len; i++) {
            if (text.charAt(i) == '\r') {
                firstCr = i;
                break;
            }
        }
        if (firstCr < 0) {
            return text;
        }
        StringBuilder sb = new StringBuilder(len);
        sb.append(text, 0, firstCr);
        for (int i = firstCr; i < len; i++) {
            char c = text.charAt(i);
            if (c == '\r') {
                sb.append('\n');
                if (i + 1 < len && text.charAt(i + 1) == '\n') {
                    i++;
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * String overload of {@link #normalizeToLf(CharSequence)} avoiding an extra {@code toString()}
     * when the caller already holds a {@link String}.
     */
    @NonNull
    public static String normalizeToLf(@Nullable String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        CharSequence normalized = normalizeToLf((CharSequence) text);
        return normalized instanceof String ? (String) normalized : normalized.toString();
    }
}
