package com.cocode.vcode.ide.data.preferences;

import android.content.Context;
import android.content.SharedPreferences;

import com.cocode.vcode.ide.core.platform.DynamicConfigPort;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.platform.annotations.VisibleForTesting;
import com.cocode.vcode.ide.data.settings.PreferenceStore;
import com.cocode.vcode.ide.data.settings.SettingsService;
import com.cocode.vcode.ide.platform.AndroidPreferenceStore;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Legacy singleton facade over {@link SettingsService}'s dynamic configuration partition,
 * forwarding to the graph-owned {@link SettingsService} when {@code IdeAppGraph} is installed
 * (with an isolated standalone fallback for headless unit tests).
 */
public class ConfigurationRegistry {

    private static final String DEFAULT_PREFS_NAME = "vcode_settings";
    private static final ConfigurationRegistry INSTANCE = new ConfigurationRegistry();

    @Nullable
    private static volatile SettingsService installedService;

    public interface OnConfigurationChangeListener {
        void onConfigurationChanged(@NonNull String key, @Nullable Object newValue);
    }

    private final SettingsService fallbackService = new SettingsService(
            "dynamic-config", null, null, null, null);
    private final Map<OnConfigurationChangeListener, SettingsService.OnConfigurationChangeListener> listenerMap =
            new ConcurrentHashMap<>();
    private PreferenceStore boundStore;

    private final DynamicConfigPort dynamicConfigPort = new DynamicConfigPort() {
        @Nullable
        @Override
        public Object get(@NonNull String key) {
            return ConfigurationRegistry.this.get(key);
        }

        @Override
        public void set(@NonNull String key, @Nullable Object value) {
            ConfigurationRegistry.this.set(key, value);
        }
    };

    public static ConfigurationRegistry getInstance() {
        DynamicConfigPort.Global.set(INSTANCE.dynamicConfigPort);
        return INSTANCE;
    }

    /**
     * Binds this facade to the active {@link SettingsService} managed by {@code IdeAppGraph}
     * so dynamic extension configuration and user settings share one backing instance.
     */
    public static void installSettingsService(@Nullable SettingsService service) {
        installedService = service;
        DynamicConfigPort.Global.set(INSTANCE.dynamicConfigPort);
    }

    @VisibleForTesting
    public static void resetForTest() {
        installedService = null;
        INSTANCE.listenerMap.clear();
        INSTANCE.boundStore = null;
        INSTANCE.fallbackService.clearDynamicKeys();
    }

    private ConfigurationRegistry() {
        DynamicConfigPort.Global.set(dynamicConfigPort);
    }

    @NonNull
    public SettingsService getSettingsService() {
        SettingsService active = installedService;
        return active != null ? active : fallbackService;
    }

    public synchronized void init(@NonNull Context context) {
        if (installedService != null) {
            return;
        }
        if (boundStore == null) {
            boundStore = new AndroidPreferenceStore(context.getApplicationContext(), DEFAULT_PREFS_NAME);
            fallbackService.setDynamicPreferenceStore(boundStore);
        }
    }

    public synchronized void setPreferences(@Nullable SharedPreferences preferences) {
        boundStore = preferences != null ? new AndroidPreferenceStore(preferences) : null;
        getSettingsService().setDynamicPreferenceStore(boundStore);
    }

    public <T> void registerKey(@NonNull String key,
                                @NonNull Class<T> type,
                                @Nullable T defaultValue,
                                @NonNull String title,
                                @NonNull String description,
                                @NonNull String category) {
        DynamicConfigPort.Global.set(dynamicConfigPort);
        getSettingsService().registerKey(key, type, defaultValue, title, description, category);
    }

    public <T> void registerKey(@NonNull String key,
                                @NonNull Class<T> type,
                                @Nullable T defaultValue,
                                @NonNull String title,
                                @NonNull String description) {
        DynamicConfigPort.Global.set(dynamicConfigPort);
        getSettingsService().registerKey(key, type, defaultValue, title, description);
    }

    public synchronized void unregisterKey(@NonNull String key) { getSettingsService().unregisterKey(key); }
    public boolean hasKey(@NonNull String key) { return getSettingsService().hasKey(key); }
    @Nullable public ConfigurationItem getItem(@NonNull String key) { return getSettingsService().getItem(key); }
    @NonNull public Collection<ConfigurationItem> getRegisteredItems() { return getSettingsService().getRegisteredItems(); }
    @NonNull public List<ConfigurationItem> getAllItems() { return getSettingsService().getAllItems(); }
    @NonNull public List<ConfigurationItem> getItemsByCategory(@NonNull String category) { return getSettingsService().getItemsByCategory(category); }
    @Nullable public String getString(@NonNull String key, @Nullable String fallback) { return getSettingsService().getString(key, fallback); }
    public boolean getBoolean(@NonNull String key, boolean fallback) { return getSettingsService().getBoolean(key, fallback); }
    public int getInt(@NonNull String key, int fallback) { return getSettingsService().getInt(key, fallback); }
    @Nullable public Object get(@NonNull String key) { return getSettingsService().get(key); }
    public synchronized void set(@NonNull String key, @Nullable Object value) { getSettingsService().set(key, value); }

    public void addChangeListener(@NonNull String key, @NonNull OnConfigurationChangeListener listener) {
        SettingsService.OnConfigurationChangeListener adapter = listener::onConfigurationChanged;
        listenerMap.put(listener, adapter);
        getSettingsService().addChangeListener(key, adapter);
    }

    public void removeChangeListener(@NonNull String key, @NonNull OnConfigurationChangeListener listener) {
        SettingsService.OnConfigurationChangeListener adapter = listenerMap.remove(listener);
        if (adapter != null) {
            getSettingsService().removeChangeListener(key, adapter);
        }
    }

    public synchronized void clear() {
        listenerMap.clear();
        getSettingsService().clearDynamicKeys();
    }
}
