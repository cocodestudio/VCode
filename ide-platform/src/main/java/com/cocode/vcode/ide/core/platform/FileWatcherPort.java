package com.cocode.vcode.ide.core.platform;

import com.cocode.vcode.ide.core.events.Disposable;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.File;

/**
 * Pure-Java abstraction for filesystem watcher suppression and single-file observation,
 * allowing pure JVM modules to coordinate with Android's {@code ProjectFileWatcher} without
 * depending on {@code android.os.FileObserver}.
 */
public interface FileWatcherPort {

    default void pauseWatching() {
    }

    default void resumeWatching() {
    }

    void pauseWatchingForRoot(@Nullable File projectRoot);

    void resumeWatchingForRoot(@Nullable File projectRoot, boolean suppressDeltaFlush);

    @NonNull
    Disposable watchFile(@NonNull File targetFile, @NonNull Runnable onChanged);

    FileWatcherPort NO_OP = new FileWatcherPort() {
        @Override
        public void pauseWatchingForRoot(@Nullable File projectRoot) {
        }

        @Override
        public void resumeWatchingForRoot(@Nullable File projectRoot, boolean suppressDeltaFlush) {
        }

        @NonNull
        @Override
        public Disposable watchFile(@NonNull File targetFile, @NonNull Runnable onChanged) {
            return () -> {};
        }
    };

    final class Global {
        private static volatile FileWatcherPort current = NO_OP;

        private Global() {
        }

        public static void set(@Nullable FileWatcherPort port) {
            current = port != null ? port : NO_OP;
        }

        @NonNull
        public static FileWatcherPort get() {
            return current;
        }
    }
}
