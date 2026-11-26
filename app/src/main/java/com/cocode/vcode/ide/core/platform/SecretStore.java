package com.cocode.vcode.ide.core.platform;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pure-Java port for storing small secrets (tokens, credentials) backed by secure storage on Android
 * or an in-memory map in standalone JVM tests.
 */
public interface SecretStore {

    void put(@NonNull String key, @NonNull String value);

    @Nullable
    String get(@NonNull String key);

    void remove(@NonNull String key);

    @NonNull
    static SecretStore inMemory() {
        Map<String, String> backing = new ConcurrentHashMap<>();
        return new SecretStore() {
            @Override
            public void put(@NonNull String key, @NonNull String value) {
                if (key != null && value != null) {
                    backing.put(key, value);
                }
            }

            @Nullable
            @Override
            public String get(@NonNull String key) {
                return key != null ? backing.get(key) : null;
            }

            @Override
            public void remove(@NonNull String key) {
                if (key != null) {
                    backing.remove(key);
                }
            }
        };
    }
}
