package com.cocode.vcode.ide.core.lsp;

import androidx.annotation.Nullable;

import java.io.File;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

/**
 * Normalizes file URIs and filesystem paths into a single canonical absolute path form
 * so document stores, language servers, and editor bridges never drift on key lookups.
 */
public final class UriNormalizer {

    private UriNormalizer() {
    }

    /**
     * Converts any {@code file:} URI (including {@code file:///}, {@code file://}, {@code file:/},
     * percent-encoded segments, and Windows drive-letter prefixes) or raw file path into a
     * canonical absolute path.
     *
     * @param uriOrPath document URI or filesystem path
     * @return normalized absolute path, or {@code null} if {@code uriOrPath} is {@code null}
     */
    @Nullable
    public static String normalize(@Nullable String uriOrPath) {
        if (uriOrPath == null) {
            return null;
        }
        if (uriOrPath.isEmpty()) {
            return uriOrPath;
        }

        String clean = uriOrPath;
        if (clean.startsWith("file:///")) {
            clean = clean.substring(7);
        } else if (clean.startsWith("file://localhost/")) {
            clean = clean.substring(16);
        } else if (clean.startsWith("file://")) {
            clean = clean.substring(7);
        } else if (clean.startsWith("file:/")) {
            clean = clean.substring(5);
        } else if (clean.startsWith("file:")) {
            clean = clean.substring(5);
        }

        if (clean.indexOf('%') >= 0) {
            try {
                // Preserve literal '+' characters when decoding percent-encoded URI paths.
                clean = URLDecoder.decode(clean.replace("+", "%2B"), StandardCharsets.UTF_8.name());
            } catch (Exception ignored) {
            }
        }

        // Strip leading slash before Windows drive letters (e.g. "/C:/project/app.js" -> "C:/project/app.js").
        if (clean.length() >= 3
                && clean.charAt(0) == '/'
                && Character.isLetter(clean.charAt(1))
                && clean.charAt(2) == ':') {
            clean = clean.substring(1);
        }

        try {
            return new File(clean).getAbsolutePath();
        } catch (Exception e) {
            return clean;
        }
    }
}
