package com.cocode.vcode.ide.core.vfs;

import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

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
        String path = uri.toString();
        String name = displayName != null && !displayName.isEmpty() ? displayName : null;
        if (name == null) {
            try {
                name = uri.getLastPathSegment();
            } catch (Throwable ignored) {
            }
        }
        if (name == null || name.isEmpty()) {
            name = path;
        }
        File f = null;
        try {
            if ("file".equalsIgnoreCase(uri.getScheme()) && uri.getPath() != null) {
                f = new File(uri.getPath());
            }
        } catch (Throwable ignored) {
        }
        return new VirtualFile(path, name, isDirectory, true, length, lastModified, uri, f);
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
        String name = displayName != null && !displayName.isEmpty() ? displayName : null;
        if (name == null && uri != null) {
            try {
                name = uri.getLastPathSegment();
            } catch (Throwable ignored) {
            }
        }
        if (name == null || name.isEmpty()) {
            int slash = uriString.lastIndexOf('/');
            name = slash >= 0 ? uriString.substring(slash + 1) : uriString;
        }
        File f = null;
        if (uriString.startsWith("file://")) {
            f = new File(uriString.substring(7));
        }
        return new VirtualFile(uriString, name, isDirectory, true, length, lastModified, uri, f);
    }

    @NonNull
    public static VirtualFile fromPath(@NonNull String path) {
        File file = new File(path);
        return fromFile(file);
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
        int slash = path.lastIndexOf('/');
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
