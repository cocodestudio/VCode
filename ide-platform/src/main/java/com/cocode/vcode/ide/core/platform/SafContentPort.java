package com.cocode.vcode.ide.core.platform;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;

/**
 * Pure-Java port abstracting Android Storage Access Framework ({@code content://}) operations
 * so VFS, atomic file writers, and preview servers can run without {@code android.content.Context}.
 */
public interface SafContentPort {

    String MIME_TYPE_DIR = "vnd.android.document/directory";

    final class ContentMetadata {
        @Nullable
        public final String displayName;
        public final long size;
        public final boolean isDirectory;

        public ContentMetadata(@Nullable String displayName, long size, boolean isDirectory) {
            this.displayName = displayName;
            this.size = size;
            this.isDirectory = isDirectory;
        }
    }

    final class Global {
        private static volatile SafContentPort current;

        private Global() {
        }

        @Nullable
        public static SafContentPort get() {
            return current;
        }

        public static void set(@Nullable SafContentPort port) {
            current = port;
        }
    }

    @Nullable
    ContentMetadata queryMetadata(@NonNull VfsUri uri);

    @Nullable
    InputStream openInputStream(@NonNull VfsUri uri) throws IOException;

    boolean exists(@NonNull VfsUri uri);

    void writeUtf8(@NonNull VfsUri uri, @NonNull String content) throws IOException;

    boolean delete(@NonNull VfsUri uri);

    @Nullable
    VfsUri createDocument(@NonNull VfsUri parentUri, @NonNull String mimeType, @NonNull String name);

    @Nullable
    VfsUri renameDocument(@NonNull VfsUri uri, @NonNull String newName);

    @Nullable
    String getMimeType(@NonNull VfsUri uri);
}
