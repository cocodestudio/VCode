package com.cocode.vcode.ide.core.platform;

import com.cocode.vcode.ide.core.lsp.UriNormalizer;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.File;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Immutable, pure-Java URI value object replacing {@code android.net.Uri} across core, data, and utils layers.
 * Preserves SAF {@code content://} strings verbatim (including percent-encoded {@code %3A} provider tokens)
 * while matching Android {@code Uri} segment parsing semantics.
 */
public final class VfsUri {

    @NonNull
    private final String raw;
    @Nullable
    private final String scheme;
    @Nullable
    private final String authority;
    @Nullable
    private final String path;
    @Nullable
    private final String query;
    @Nullable
    private final String lastPathSegment;

    private VfsUri(@NonNull String raw,
                   @Nullable String scheme,
                   @Nullable String authority,
                   @Nullable String path,
                   @Nullable String query,
                   @Nullable String lastPathSegment) {
        this.raw = raw;
        this.scheme = scheme;
        this.authority = authority;
        this.path = path;
        this.query = query;
        this.lastPathSegment = lastPathSegment;
    }

    @NonNull
    public static VfsUri parse(@NonNull String rawUri) {
        if (rawUri == null) {
            throw new IllegalArgumentException("rawUri must not be null");
        }
        if (rawUri.isEmpty()) {
            return new VfsUri("", null, null, "", null, null);
        }

        // Preserve SAF content:// raw strings verbatim so provider tokens like %3A never mutate.
        if (UriNormalizer.isContentUri(rawUri)) {
            return parseOpaqueLikeUri(rawUri, "content");
        }

        int colonIdx = rawUri.indexOf(':');
        // Distinguish URI scheme from Windows drive letter (e.g., C:\foo or C:/foo).
        boolean hasScheme = colonIdx > 0
                && !(colonIdx == 1 && Character.isLetter(rawUri.charAt(0)))
                && isValidScheme(rawUri.substring(0, colonIdx));

        if (!hasScheme) {
            String normalizedPath = rawUri;
            String lastSeg = extractLastSegment(decodePercent(rawUri.replace('\\', '/')));
            return new VfsUri(rawUri, null, null, normalizedPath, null, lastSeg);
        }

        String scheme = rawUri.substring(0, colonIdx);
        return parseOpaqueLikeUri(rawUri, scheme);
    }

    @NonNull
    public static VfsUri fromFile(@NonNull File file) {
        String absPath = file.getAbsolutePath().replace('\\', '/');
        String uriString;
        if (absPath.startsWith("/")) {
            uriString = "file://" + absPath;
        } else {
            uriString = "file:///" + absPath;
        }
        return new VfsUri(uriString, "file", "", absPath, null, file.getName());
    }

    @NonNull
    public static VfsUri fromPath(@NonNull String path) {
        if (path == null) {
            throw new IllegalArgumentException("path must not be null");
        }
        if (UriNormalizer.isContentUri(path) || path.contains("://")) {
            return parse(path);
        }
        return fromFile(new File(path));
    }

    private static VfsUri parseOpaqueLikeUri(@NonNull String rawUri, @NonNull String scheme) {
        String ssp = stripFragment(rawUri.substring(scheme.length() + 1));
        String query = null;
        int qIdx = ssp.indexOf('?');
        if (qIdx >= 0) {
            query = ssp.substring(qIdx + 1);
            ssp = ssp.substring(0, qIdx);
        }

        String authority = null;
        String encodedPath = ssp;
        if (ssp.startsWith("//")) {
            String withoutSlashes = ssp.substring(2);
            int slashIdx = withoutSlashes.indexOf('/');
            if (slashIdx >= 0) {
                authority = withoutSlashes.substring(0, slashIdx);
                encodedPath = withoutSlashes.substring(slashIdx);
            } else {
                authority = withoutSlashes;
                encodedPath = "";
            }
        }

        String decodedPath = encodedPath.isEmpty() ? null : decodePercent(encodedPath);
        if (decodedPath != null
                && "file".equalsIgnoreCase(scheme)
                && decodedPath.length() >= 3
                && decodedPath.charAt(0) == '/'
                && Character.isLetter(decodedPath.charAt(1))
                && decodedPath.charAt(2) == ':') {
            decodedPath = decodedPath.substring(1);
        }

        String lastSeg = extractLastEncodedSegment(encodedPath);
        if (lastSeg == null && !encodedPath.isEmpty()) {
            // Fallback match when URI.create/parsing encounters characters Android Uri still splits by '/'
            try {
                URI parsed = URI.create(rawUri);
                lastSeg = extractLastEncodedSegment(parsed.getRawPath());
            } catch (Exception ignored) {
            }
        }
        return new VfsUri(rawUri, scheme, authority, decodedPath, query, lastSeg);
    }

    private static boolean isValidScheme(@NonNull String s) {
        if (s.isEmpty() || !Character.isLetter(s.charAt(0))) {
            return false;
        }
        for (int i = 1; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!(Character.isLetterOrDigit(c) || c == '+' || c == '-' || c == '.')) {
                return false;
            }
        }
        return true;
    }

    @NonNull
    private static String stripFragment(@NonNull String value) {
        int hashIdx = value.indexOf('#');
        return hashIdx >= 0 ? value.substring(0, hashIdx) : value;
    }

    @NonNull
    private static String decodePercent(@NonNull String value) {
        if (value.indexOf('%') < 0) {
            return value;
        }
        try {
            return URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8.name());
        } catch (Exception e) {
            return value;
        }
    }

    @Nullable
    private static String extractLastEncodedSegment(@Nullable String encodedPath) {
        if (encodedPath == null || encodedPath.isEmpty()) {
            return null;
        }
        int end = encodedPath.length();
        while (end > 0 && encodedPath.charAt(end - 1) == '/') {
            end--;
        }
        if (end <= 0) {
            return null;
        }
        String trimmed = encodedPath.substring(0, end);
        int slash = trimmed.lastIndexOf('/');
        String rawSegment = slash >= 0 ? trimmed.substring(slash + 1) : trimmed;
        return decodePercent(rawSegment);
    }

    @Nullable
    private static String extractLastSegment(@Nullable String decodedPath) {
        return extractLastEncodedSegment(decodedPath);
    }

    @NonNull
    public String getRaw() {
        return raw;
    }

    @Nullable
    public String getScheme() {
        return scheme;
    }

    @Nullable
    public String getAuthority() {
        return authority;
    }

    @Nullable
    public String getPath() {
        return path;
    }

    @Nullable
    public String getQuery() {
        return query;
    }

    @Nullable
    public String getLastPathSegment() {
        return lastPathSegment;
    }

    public boolean isContentUri() {
        return "content".equalsIgnoreCase(scheme) || UriNormalizer.isContentUri(raw);
    }

    public boolean isFileUri() {
        return "file".equalsIgnoreCase(scheme);
    }

    @Nullable
    public File toFile() {
        if (isContentUri()) {
            return null;
        }
        if (scheme != null && !"file".equalsIgnoreCase(scheme)) {
            return null;
        }
        String normalized = UriNormalizer.normalize(raw);
        if (normalized != null && !normalized.isEmpty()) {
            return new File(normalized);
        }
        return path != null && !path.isEmpty() ? new File(path) : null;
    }

    @NonNull
    @Override
    public String toString() {
        return raw;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof VfsUri)) return false;
        VfsUri vfsUri = (VfsUri) o;
        return Objects.equals(raw, vfsUri.raw);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(raw);
    }
}
