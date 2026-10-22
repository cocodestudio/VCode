package com.cocode.vcode.ide.core.vfs;

import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;

/**
 * Virtual File System interface decoupling file operations from direct physical disk reads.
 * Provides live dirty memory buffer overlays from {@link com.cocode.vcode.ide.core.service.DocumentStore},
 * transparent Android SAF content URI handling, and mtime-based invalidation.
 */
public interface IVirtualFileSystem {

    @Nullable
    VirtualFile findFile(@Nullable String path);

    @Nullable
    VirtualFile findFileByUri(@Nullable Uri uri);

    @Nullable
    VirtualFile findFileByUri(@Nullable String uriString);

    @NonNull
    List<VirtualFile> listFiles(@Nullable VirtualFile dir);

    @NonNull
    List<VirtualFile> listFiles(@Nullable VirtualFile dir, boolean includeHidden);

    @NonNull
    CharSequence readText(@NonNull VirtualFile file);

    @NonNull
    byte[] readBytes(@NonNull VirtualFile file);

    boolean exists(@Nullable VirtualFile file);

    long getModificationTime(@NonNull VirtualFile file);

    long getSize(@NonNull VirtualFile file);

    void invalidate(@Nullable VirtualFile file);

    void invalidateDirectory(@Nullable VirtualFile dir);

    void clearCache();
}
