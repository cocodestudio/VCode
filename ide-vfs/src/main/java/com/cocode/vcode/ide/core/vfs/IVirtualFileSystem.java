package com.cocode.vcode.ide.core.vfs;

import com.cocode.vcode.ide.core.platform.VfsUri;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.util.List;

/**
 * Virtual File System interface decoupling file operations from direct physical disk reads.
 * Provides live dirty memory buffer overlays from {@link com.cocode.vcode.ide.core.service.DocumentStore},
 * transparent Android SAF content URI handling, and cache invalidation.
 */
public interface IVirtualFileSystem {

    @Nullable
    VirtualFile findFile(@Nullable String path);

    @Nullable
    VirtualFile findFileByUri(@Nullable VfsUri uri);

    @Nullable
    VirtualFile findFileByUri(@Nullable String uriString);

    @NonNull
    List<VirtualFile> listFiles(@Nullable VirtualFile dir);

    @NonNull
    List<VirtualFile> listFiles(@Nullable VirtualFile dir, boolean includeHidden);

    @NonNull
    default List<VirtualFile> list(@Nullable VirtualFile dir) {
        return listFiles(dir);
    }

    @NonNull
    default List<VirtualFile> list(@Nullable VirtualFile dir, boolean includeHidden) {
        return listFiles(dir, includeHidden);
    }

    @NonNull
    default List<VirtualFile> list(@Nullable String dirPathOrUri) {
        return listFiles(findFile(dirPathOrUri));
    }

    @NonNull
    CharSequence readText(@NonNull VirtualFile file);

    @NonNull
    default CharSequence readText(@Nullable String pathOrUri) {
        VirtualFile vf = findFile(pathOrUri);
        return vf != null ? readText(vf) : "";
    }

    @NonNull
    byte[] readBytes(@NonNull VirtualFile file);

    default boolean writeText(@NonNull VirtualFile file, @Nullable String content) {
        return false;
    }

    default boolean writeText(@Nullable String pathOrUri, @Nullable String content) {
        VirtualFile vf = findFile(pathOrUri);
        return vf != null && writeText(vf, content);
    }

    boolean exists(@Nullable VirtualFile file);

    default boolean exists(@Nullable String pathOrUri) {
        return exists(findFile(pathOrUri));
    }

    default boolean delete(@Nullable VirtualFile file) {
        return false;
    }

    default boolean delete(@Nullable String pathOrUri) {
        return delete(findFile(pathOrUri));
    }

    default boolean deleteFile(@Nullable VirtualFile file) {
        return delete(file);
    }

    default boolean deleteFile(@Nullable String pathOrUri) {
        return delete(pathOrUri);
    }

    @Nullable
    default VirtualFile createFile(@Nullable VirtualFile parentDir, @NonNull String name) {
        return createFile(parentDir, name, null);
    }

    @Nullable
    default VirtualFile createFile(@Nullable VirtualFile parentDir,
                                     @NonNull String name,
                                     @Nullable String content) {
        return null;
    }

    @Nullable
    default VirtualFile createFile(@Nullable String pathOrUri) {
        return null;
    }

    default boolean mkdir(@Nullable VirtualFile dir) {
        return false;
    }

    default boolean mkdir(@Nullable String pathOrUri) {
        return false;
    }

    @Nullable
    default VirtualFile mkdir(@Nullable VirtualFile parentDir, @NonNull String name) {
        return null;
    }

    @Nullable
    default VirtualFile rename(@Nullable VirtualFile file, @NonNull String newNameOrPath) {
        return null;
    }

    @Nullable
    default VirtualFile rename(@Nullable VirtualFile src, @Nullable VirtualFile dst) {
        if (src == null || dst == null) {
            return null;
        }
        return rename(src, dst.getPath());
    }

    @Nullable
    default VirtualFile rename(@Nullable String pathOrUri, @NonNull String newNameOrPath) {
        VirtualFile vf = findFile(pathOrUri);
        return vf != null ? rename(vf, newNameOrPath) : null;
    }

    long getModificationTime(@NonNull VirtualFile file);

    long getSize(@NonNull VirtualFile file);

    void invalidate(@Nullable VirtualFile file);

    void invalidateDirectory(@Nullable VirtualFile dir);

    void clearCache();
}
