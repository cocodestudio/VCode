package com.cocode.vcode.ide.core.platform;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.nio.file.attribute.PosixFilePermissions;

/**
 * Pure-Java contract for POSIX unlink, symlink, and chmod operations so userland extraction
 * can use {@code android.system.Os} on Android while falling back to NIO on desktop JVMs.
 */
public interface PosixFilePort {

    boolean remove(@NonNull File file);

    boolean symlink(@NonNull String target, @NonNull File linkFile);

    boolean chmodExecutable(@NonNull File file);

    PosixFilePort DEFAULT = new PosixFilePort() {
        @Override
        public boolean remove(@NonNull File file) {
            try {
                if (Files.deleteIfExists(file.toPath())) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
            return file.delete();
        }

        @Override
        public boolean symlink(@NonNull String target, @NonNull File linkFile) {
            try {
                Files.createSymbolicLink(linkFile.toPath(), Paths.get(target));
                return linkFile.exists() || Files.isSymbolicLink(linkFile.toPath());
            } catch (Throwable ignored) {
                return false;
            }
        }

        @Override
        public boolean chmodExecutable(@NonNull File file) {
            try {
                Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rwxr-xr-x"));
                return true;
            } catch (Throwable ignored) {
            }
            try {
                boolean exec = file.setExecutable(true, false);
                file.setReadable(true, false);
                return exec;
            } catch (Throwable ignored) {
                return false;
            }
        }
    };

    final class Global {
        private static volatile PosixFilePort current = DEFAULT;

        private Global() {
        }

        public static void set(@Nullable PosixFilePort port) {
            current = port != null ? port : DEFAULT;
        }

        @NonNull
        public static PosixFilePort get() {
            return current;
        }
    }
}
