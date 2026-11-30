package com.cocode.vcode.ide.core.platform;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;

import java.io.File;

/**
 * Pure-Java port exposing the IDE's canonical writable directories without Android {@code Context}.
 */
public interface StoragePaths {

    @NonNull
    File filesDir();

    @NonNull
    File cacheDir();

    @NonNull
    File projectsDir();

    @NonNull
    File userlandPrefixDir();

    /**
     * Creates a standalone temporary-directory-backed {@link StoragePaths} instance for headless JVM usage.
     */
    @NonNull
    static StoragePaths forRootDir(@NonNull File rootDir) {
        File normalizedRoot = rootDir.getAbsoluteFile();
        return new StoragePaths() {
            @NonNull
            @Override
            public File filesDir() {
                return normalizedRoot;
            }

            @NonNull
            @Override
            public File cacheDir() {
                return new File(normalizedRoot, "cache");
            }

            @NonNull
            @Override
            public File projectsDir() {
                return new File(normalizedRoot, "VCodeProjects");
            }

            @NonNull
            @Override
            public File userlandPrefixDir() {
                return new File(normalizedRoot, "usr");
            }
        };
    }

    /**
     * Process-wide fallback storage paths used by static utility helpers that cannot accept constructor DI.
     */
    final class Global {
        private static volatile StoragePaths current =
                forRootDir(new File(System.getProperty("java.io.tmpdir", "."), "vcode-storage"));

        private Global() {
        }

        @NonNull
        public static StoragePaths get() {
            return current;
        }

        public static void set(@NonNull StoragePaths paths) {
            if (paths != null) {
                current = paths;
            }
        }
    }
}
