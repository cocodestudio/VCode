package com.cocode.vcode.ide.platform;

import android.content.Context;
import android.content.SharedPreferences;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.data.settings.PreferenceStore;

import java.util.Collections;
import java.util.Map;

/**
 * Android {@link SharedPreferences}-backed implementation of {@link PreferenceStore}.
 */
public final class AndroidPreferenceStore implements PreferenceStore {

    private final SharedPreferences prefs;

    public AndroidPreferenceStore(@NonNull Context context, @NonNull String prefsName) {
        this.prefs = context.getApplicationContext().getSharedPreferences(prefsName, Context.MODE_PRIVATE);
    }

    public AndroidPreferenceStore(@NonNull SharedPreferences prefs) {
        this.prefs = prefs;
    }

    @NonNull
    public SharedPreferences getSharedPreferences() {
        return prefs;
    }

    @Override
    public boolean contains(@NonNull String key) {
        return prefs.contains(key);
    }

    @Override
    @Nullable
    public String getString(@NonNull String key, @Nullable String fallback) {
        return prefs.getString(key, fallback);
    }

    @Override
    public boolean getBoolean(@NonNull String key, boolean fallback) {
        return prefs.getBoolean(key, fallback);
    }

    @Override
    public int getInt(@NonNull String key, int fallback) {
        return prefs.getInt(key, fallback);
    }

    @Override
    public long getLong(@NonNull String key, long fallback) {
        return prefs.getLong(key, fallback);
    }

    @Override
    public float getFloat(@NonNull String key, float fallback) {
        return prefs.getFloat(key, fallback);
    }

    @Override
    @NonNull
    public Map<String, ?> getAll() {
        Map<String, ?> all = prefs.getAll();
        return all != null ? all : Collections.emptyMap();
    }

    @Override
    @NonNull
    public Editor edit() {
        SharedPreferences.Editor ed = prefs.edit();
        return new Editor() {
            @Override @NonNull public Editor putString(@NonNull String key, @Nullable String value) { ed.putString(key, value); return this; }
            @Override @NonNull public Editor putBoolean(@NonNull String key, boolean value) { ed.putBoolean(key, value); return this; }
            @Override @NonNull public Editor putInt(@NonNull String key, int value) { ed.putInt(key, value); return this; }
            @Override @NonNull public Editor putLong(@NonNull String key, long value) { ed.putLong(key, value); return this; }
            @Override @NonNull public Editor putFloat(@NonNull String key, float value) { ed.putFloat(key, value); return this; }
            @Override @NonNull public Editor remove(@NonNull String key) { ed.remove(key); return this; }
            @Override public void apply() { ed.apply(); }
        };
    }
}
