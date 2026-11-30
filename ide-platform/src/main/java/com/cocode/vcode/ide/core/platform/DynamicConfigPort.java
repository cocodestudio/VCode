package com.cocode.vcode.ide.core.platform;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

/**
 * Pure-Java bridge exposing dynamic configuration reads and writes without coupling
 * settings models directly to Android {@code SharedPreferences}-backed registries.
 */
public interface DynamicConfigPort {

    @Nullable
    Object get(@NonNull String key);

    void set(@NonNull String key, @Nullable Object value);

    DynamicConfigPort NO_OP = new DynamicConfigPort() {
        @Nullable
        @Override
        public Object get(@NonNull String key) {
            return null;
        }

        @Override
        public void set(@NonNull String key, @Nullable Object value) {
        }
    };

    final class Global {
        private static volatile DynamicConfigPort current = NO_OP;

        private Global() {
        }

        public static void set(@Nullable DynamicConfigPort port) {
            current = port != null ? port : NO_OP;
        }

        @NonNull
        public static DynamicConfigPort get() {
            return current;
        }
    }
}
