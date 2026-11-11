package com.cocode.vcode.ide.core.vfs;

import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.lsp.UriNormalizer;

import java.io.File;
import java.util.Objects;

/**
 * Immutable abstraction representing a file or directory in the Virtual File System.
 * Bridges local physical filesystem paths with Android Storage Access Framework (SAF) content URIs.
 */
public class VirtualFile {

    private final String path;
    private final String name;
    private final boolean isDirectory;
    private final boolean exists;
    private final long length;
    private final long lastModified;
    private final Uri uri;
    private final File javaFile;

    public VirtualFile(@NonNull String path,
                       @NonNull String name,
                       boolean isDirectory,
                       boolean exists,
                       long length,
                       long lastModified,
                       @Nullable Uri uri,
                       @Nullable File javaFile) {
        this.path = path;
        this.name = name;
        this.isDirectory = isDirectory;
        this.exists = exists;
        this.length = length;
        this.lastModified = lastModified;
        this.uri = uri;
        this.javaFile = javaFile;
    }

    @NonNull
    public static VirtualFile fromFile(@NonNull File file) {
        String absPath = file.getAbsolutePath();
        String name = file.getName();
        boolean isDir = file.isDirectory();
        boolean exists = file.exists();
        long len = exists && !isDir ? file.length() : 0L;
        long mod = exists ? file.lastModified() : 0L;
        Uri u = null;
        try {
            u = Uri.fromFile(file);
        } catch (Throwable ignored) {
            // Fallback in pure JVM test environments where android.net.Uri is not shadowed
        }
        return new VirtualFile(absPath, name, isDir, exists, len, mod, u, file);
    }

    @NonNull
    public static VirtualFile fromUri(@NonNull Uri uri,
                                      @Nullable String displayName,
                                      boolean isDirectory,
                                      long length,
                                      long lastModified) {
        String rawUri = uri.toString();
        String scheme = null;
        try {
            scheme = uri.getScheme();
        } catch (Throwable ignored) {
        }

        boolean isContent = "content".equalsIgnoreCase(scheme) || UriNormalizer.isContentUri(rawUri);
        String resolvedPath = isContent ? rawUri : UriNormalizer.normalize(rawUri);
        if (resolvedPath == null || resolvedPath.isEmpty()) {
            resolvedPath = rawUri;
        }

        String name = displayName != null && !displayName.isEmpty() ? displayName : null;
        if (name == null) {
            try {
                name = uri.getLastPathSegment();
            } catch (Throwable ignored) {
            }
        }
        File f = null;
        if (!isContent) {
            f = new File(resolvedPath);
            if (name == null || name.isEmpty()) {
                name = f.getName();
            }
        }
        if (name == null || name.isEmpty()) {
            name = resolvedPath;
        }
        return new VirtualFile(resolvedPath, name, isDirectory, true, length, lastModified, uri, f);
    }

    @NonNull
    public static VirtualFile fromUriString(@NonNull String uriString,
                                            @Nullable String displayName,
                                            boolean isDirectory,
                                            long length,
                                            long lastModified) {
        Uri uri = null;
        try {
            uri = Uri.parse(uriString);
        } catch (Throwable ignored) {
        }

        boolean isContent = UriNormalizer.isContentUri(uriString);
        String resolvedPath = isContent ? uriString : UriNormalizer.normalize(uriString);
        if (resolvedPath == null || resolvedPath.isEmpty()) {
            resolvedPath = uriString;
        }

        File f = isContent ? null : new File(resolvedPath);
        String name = displayName != null && !displayName.isEmpty() ? displayName : null;
        if (name == null && f != null) {
            name = f.getName();
        }
        if ((name == null || name.isEmpty()) && uri != null) {
            try {
                name = uri.getLastPathSegment();
            } catch (Throwable ignored) {
            }
        }
        if (name == null || name.isEmpty()) {
            int slash = Math.max(uriString.lastIndexOf('/'), uriString.lastIndexOf('\\'));
            name = slash >= 0 ? uriString.substring(slash + 1) : uriString;
        }
        return new VirtualFile(resolvedPath, name, isDirectory, true, length, lastModified, uri, f);
    }

    @NonNull
    public static VirtualFile fromPath(@NonNull String path) {
        String normalized = UriNormalizer.normalize(path);
        String effective = normalized != null ? normalized : path;
        if (UriNormalizer.isContentUri(effective)) {
            return fromUriString(effective, null, false, 0L, 0L);
        }
        return fromFile(new File(effective));
    }

    @NonNull
    public String getPath() {
        return path;
    }

    @NonNull
    public String getName() {
        return name;
    }

    public boolean isDirectory() {
        return isDirectory;
    }

    public boolean exists() {
        return exists;
    }

    public long length() {
        return length;
    }

    public long lastModified() {
        return lastModified;
    }

    @Nullable
    public Uri getUri() {
        return uri;
    }

    @Nullable
    public File toJavaFile() {
        return javaFile;
    }

    @NonNull
    public String getExtension() {
        int dot = name.lastIndexOf('.');
        return dot > 0 && dot < name.length() - 1 ? name.substring(dot + 1).toLowerCase() : "";
    }

    @Nullable
    public VirtualFile getParent() {
        if (javaFile != null) {
            File parent = javaFile.getParentFile();
            return parent != null ? fromFile(parent) : null;
        }
        if (UriNormalizer.isContentUri(path)) {
            return null;
        }
        int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        if (slash > 0) {
            return fromPath(path.substring(0, slash));
        }
        return null;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof VirtualFile)) return false;
        VirtualFile that = (VirtualFile) o;
        return Objects.equals(path, that.path);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(path);
    }

    @NonNull
    @Override
    public String toString() {
        return "VirtualFile{" + path + (isDirectory ? "/" : "") + "}";
    }
}
