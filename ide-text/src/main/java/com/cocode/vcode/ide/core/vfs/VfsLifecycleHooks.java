package com.cocode.vcode.ide.core.vfs;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.File;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Lightweight lifecycle hook dispatcher letting VFS and DocumentStore notify higher layers
 * (diagnostic caches, workspace symbol index) without importing them directly.
 */
public final class VfsLifecycleHooks {

    public interface Listener {
        default void onClearDiagnosticCache(@NonNull String uriOrKey) {
        }

        default void onDirectoryDeleted(@NonNull File dir) {
        }

        default void onFileDeleted(@NonNull File file) {
        }

        default void onPathRenamed(@NonNull String oldPath, @NonNull String newPath) {
        }
    }

    private static final List<Listener> LISTENERS = new CopyOnWriteArrayList<>();

    private VfsLifecycleHooks() {
    }

    public static void register(@Nullable Listener listener) {
        if (listener != null && !LISTENERS.contains(listener)) {
            LISTENERS.add(listener);
        }
    }

    public static void unregister(@Nullable Listener listener) {
        if (listener != null) {
            LISTENERS.remove(listener);
        }
    }

    public static void clearAllForTest() {
        LISTENERS.clear();
    }

    public static void notifyClearDiagnosticCache(@Nullable String uriOrKey) {
        if (uriOrKey == null || uriOrKey.isEmpty()) {
            return;
        }
        for (Listener listener : LISTENERS) {
            try {
                listener.onClearDiagnosticCache(uriOrKey);
            } catch (Throwable ignored) {
            }
        }
    }

    public static void notifyDirectoryDeleted(@Nullable File dir) {
        if (dir == null) {
            return;
        }
        for (Listener listener : LISTENERS) {
            try {
                listener.onDirectoryDeleted(dir);
            } catch (Throwable ignored) {
            }
        }
    }

    public static void notifyFileDeleted(@Nullable File file) {
        if (file == null) {
            return;
        }
        for (Listener listener : LISTENERS) {
            try {
                listener.onFileDeleted(file);
            } catch (Throwable ignored) {
            }
        }
    }

    public static void notifyPathRenamed(@Nullable String oldPath, @Nullable String newPath) {
        if (oldPath == null || newPath == null) {
            return;
        }
        for (Listener listener : LISTENERS) {
            try {
                listener.onPathRenamed(oldPath, newPath);
            } catch (Throwable ignored) {
            }
        }
    }
}
