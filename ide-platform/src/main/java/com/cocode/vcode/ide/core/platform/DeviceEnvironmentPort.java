package com.cocode.vcode.ide.core.platform;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.File;

/**
 * Pure-Java contract exposing runtime ABI, API level, native library directory,
 * device memory, and free storage metrics without Android SDK imports.
 */
public interface DeviceEnvironmentPort {

    int getSdkInt();

    @NonNull
    String[] getSupportedAbis();

    @Nullable
    String getNativeLibraryDir();

    long getTotalRamMb();

    long getAvailableStorageMb(@Nullable File path);

    default boolean isDarkTheme() {
        return true;
    }

    @NonNull
    static String[] defaultAbisFromJvm() {
        String arch = System.getProperty("os.arch", "");
        String lower = arch.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("aarch64") || lower.contains("arm64")) {
            return new String[]{"arm64-v8a", "armeabi-v7a"};
        }
        if (lower.contains("x86_64") || lower.contains("amd64")) {
            return new String[]{"x86_64", "x86"};
        }
        if (lower.contains("x86") || lower.contains("i686")) {
            return new String[]{"x86"};
        }
        return new String[]{"arm64-v8a", "armeabi-v7a", "x86_64", "x86"};
    }

    DeviceEnvironmentPort DEFAULT = new DeviceEnvironmentPort() {
        @Override
        public int getSdkInt() {
            return 0;
        }

        @NonNull
        @Override
        public String[] getSupportedAbis() {
            return defaultAbisFromJvm();
        }

        @Nullable
        @Override
        public String getNativeLibraryDir() {
            return null;
        }

        @Override
        public long getTotalRamMb() {
            return 2048L;
        }

        @Override
        public long getAvailableStorageMb(@Nullable File path) {
            if (path != null) {
                long usable = path.getUsableSpace();
                if (usable > 0L) {
                    return usable / (1024L * 1024L);
                }
            }
            return 1024L;
        }
    };

    final class Global {
        private static volatile DeviceEnvironmentPort current = DEFAULT;

        private Global() {
        }

        public static void set(@Nullable DeviceEnvironmentPort port) {
            current = port != null ? port : DEFAULT;
        }

        @NonNull
        public static DeviceEnvironmentPort get() {
            return current;
        }
    }
}
