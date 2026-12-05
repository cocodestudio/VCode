package com.cocode.vcode.ide.data.settings;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.util.Collections;
import java.util.Map;

/**
 * Pure-Java key-value preference store port implemented by Android {@code SharedPreferences}
 * in {@code :app} and in-memory maps in headless unit tests.
 */
public interface PreferenceStore {

    interface Editor {
        @NonNull Editor putString(@NonNull String key, @Nullable String value);
        @NonNull Editor putBoolean(@NonNull String key, boolean value);
        @NonNull Editor putInt(@NonNull String key, int value);
        @NonNull Editor putLong(@NonNull String key, long value);
        @NonNull Editor putFloat(@NonNull String key, float value);
        @NonNull Editor remove(@NonNull String key);
        void apply();
    }

    boolean contains(@NonNull String key);
    @Nullable String getString(@NonNull String key, @Nullable String fallback);
    boolean getBoolean(@NonNull String key, boolean fallback);
    int getInt(@NonNull String key, int fallback);
    long getLong(@NonNull String key, long fallback);
    float getFloat(@NonNull String key, float fallback);
    @NonNull Map<String, ?> getAll();
    @NonNull Editor edit();

    /**
     * In-memory preference store implementation for pure-JVM tests.
     */
    final class InMemory implements PreferenceStore {
        private final java.util.concurrent.ConcurrentHashMap<String, Object> data =
                new java.util.concurrent.ConcurrentHashMap<>();

        @Override public boolean contains(@NonNull String key) { return data.containsKey(key); }

        @Override @Nullable
        public String getString(@NonNull String key, @Nullable String fallback) {
            Object v = data.get(key);
            return v != null ? String.valueOf(v) : fallback;
        }

        @Override
        public boolean getBoolean(@NonNull String key, boolean fallback) {
            Object v = data.get(key);
            return v instanceof Boolean ? (Boolean) v : fallback;
        }

        @Override
        public int getInt(@NonNull String key, int fallback) {
            Object v = data.get(key);
            return v instanceof Number ? ((Number) v).intValue() : fallback;
        }

        @Override
        public long getLong(@NonNull String key, long fallback) {
            Object v = data.get(key);
            return v instanceof Number ? ((Number) v).longValue() : fallback;
        }

        @Override
        public float getFloat(@NonNull String key, float fallback) {
            Object v = data.get(key);
            return v instanceof Number ? ((Number) v).floatValue() : fallback;
        }

        @Override @NonNull
        public Map<String, ?> getAll() { return Collections.unmodifiableMap(data); }

        @Override @NonNull
        public Editor edit() {
            return new Editor() {
                private final Map<String, Object> updates = new java.util.HashMap<>();
                private final java.util.Set<String> removals = new java.util.HashSet<>();

                @Override @NonNull public Editor putString(@NonNull String key, @Nullable String value) {
                    if (value == null) removals.add(key); else updates.put(key, value);
                    return this;
                }
                @Override @NonNull public Editor putBoolean(@NonNull String key, boolean value) { updates.put(key, value); return this; }
                @Override @NonNull public Editor putInt(@NonNull String key, int value) { updates.put(key, value); return this; }
                @Override @NonNull public Editor putLong(@NonNull String key, long value) { updates.put(key, value); return this; }
                @Override @NonNull public Editor putFloat(@NonNull String key, float value) { updates.put(key, value); return this; }
                @Override @NonNull public Editor remove(@NonNull String key) { removals.add(key); updates.remove(key); return this; }
                @Override public void apply() {
                    for (String k : removals) data.remove(k);
                    data.putAll(updates);
                }
            };
        }
    }
}
