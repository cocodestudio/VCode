package com.cocode.vcode.ide.core.lsp;

import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.File;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

/**
 * Normalizes file URIs, SAF content URIs, and filesystem paths into a single canonical key
 * so VFS caches, document stores, language servers, and editor bridges agree on document identity.
 */
public final class UriNormalizer {

    private UriNormalizer() {
    }

    /**
     * Returns true when the input uses the Android SAF {@code content://} scheme.
     */
    public static boolean isContentUri(@Nullable String pathOrUri) {
        return pathOrUri != null
                && pathOrUri.length() >= 10
                && pathOrUri.regionMatches(true, 0, "content://", 0, 10);
    }

    /**
     * Normalizes a document URI or filesystem path into a canonical key:
     * <ul>
     *   <li>{@code content://} URIs are returned verbatim so provider tokens like {@code %3A} stay intact.</li>
     *   <li>{@code file:} URIs have their scheme stripped, segments decoded, and path canonicalized.</li>
     *   <li>Raw filesystem paths are resolved through {@link File#getCanonicalPath()}.</li>
     * </ul>
     *
     * @param pathOrUri document URI or filesystem path
     * @return normalized canonical key, raw {@code content://} URI, or {@code null} if input is {@code null}
     */
    @Nullable
    public static String normalize(@Nullable String pathOrUri) {
        if (pathOrUri == null || pathOrUri.isEmpty()) {
            return pathOrUri;
        }

        // Preserve SAF content URIs verbatim; passing them through File or URLDecoder corrupts provider IDs.
        if (isContentUri(pathOrUri)) {
            return pathOrUri;
        }

        String clean = stripFileScheme(pathOrUri);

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
            return new File(clean).getCanonicalPath();
        } catch (Exception e) {
            try {
                return new File(clean).getAbsolutePath();
            } catch (Exception ignored) {
                return clean;
            }
        }
    }

    private static String stripFileScheme(String raw) {
        if (raw.regionMatches(true, 0, "file://localhost/", 0, 17)) {
            return raw.substring(16);
        }
        if (raw.regionMatches(true, 0, "file:///", 0, 8)) {
            return raw.substring(7);
        }
        if (raw.regionMatches(true, 0, "file://", 0, 7)) {
            return raw.substring(7);
        }
        if (raw.regionMatches(true, 0, "file:/", 0, 6)) {
            return raw.substring(5);
        }
        if (raw.regionMatches(true, 0, "file:", 0, 5)) {
            return raw.substring(5);
        }
        return raw;
    }
}
