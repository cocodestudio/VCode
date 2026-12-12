package com.cocode.vcode.ide.data.repository;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.appcompat.app.AppCompatDelegate;

import com.cocode.vcode.ide.core.platform.StoragePaths;
import com.cocode.vcode.ide.core.platform.VfsUri;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.platform.annotations.VisibleForTesting;
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;
import com.cocode.vcode.ide.data.model.AppSettings;
import com.cocode.vcode.ide.data.settings.SettingsJsonSerializer;
import com.cocode.vcode.ide.data.settings.SettingsService;
import com.cocode.vcode.ide.di.IdeAppGraph;
import com.cocode.vcode.ide.git.core.GitCredentialStore;
import com.cocode.vcode.ide.platform.AndroidPreferenceStore;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Android-bound facade over {@link SettingsService}, preserving per-{@link Context}
 * {@link SharedPreferences} channels while delegating snapshots, 400ms debounced persistence,
 * and non-destructive project override isolation to the unified pure-Java settings service.
 */
public class SettingsRepository {

    public static final long DISK_WRITE_DEBOUNCE_MS = SettingsService.DISK_WRITE_DEBOUNCE_MS;
    private static final String PREFS_NAME = "vcode_settings";
    private static final Map<Context, String> CHANNEL_KEYS = new WeakHashMap<>();

    public interface OnSettingsChangedListener {
        void onSettingsChanged(@NonNull AppSettings settings);
    }

    private final SettingsService service;
    private final Map<OnSettingsChangedListener, SettingsService.OnSettingsChangedListener> listenerAdapters =
            new java.util.concurrent.ConcurrentHashMap<>();

    public SettingsRepository(Context context) {
        Context appContext = context.getApplicationContext();
        String channelKey;
        synchronized (CHANNEL_KEYS) {
            channelKey = CHANNEL_KEYS.get(appContext);
            if (channelKey == null) {
                channelKey = "android:" + System.identityHashCode(appContext);
                CHANNEL_KEYS.put(appContext, channelKey);
            }
        }
        SettingsService graphService = IdeAppGraph.getInstalledSettingsService(channelKey);
        if (graphService != null) {
            this.service = graphService;
            return;
        }
        SharedPreferences prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        GitCredentialStore credentialStore = new GitCredentialStore();
        SettingsService.AuthorProfileStore authorStore = new SettingsService.AuthorProfileStore() {
            @Override @Nullable public String getAuthorName() { return credentialStore.getLocalAuthorName(appContext); }
            @Override @Nullable public String getAuthorEmail() { return credentialStore.getLocalAuthorEmail(appContext); }
            @Override public void saveAuthor(@NonNull String name, @NonNull String email) {
                credentialStore.saveLocalAuthor(appContext, name, email);
            }
        };
        this.service = SettingsService.withLazyExternalFile(
                channelKey,
                new AndroidPreferenceStore(prefs),
                () -> SettingsJsonSerializer.getExternalSettingsFile(appContext.getExternalFilesDir(null)),
                authorStore,
                null);
    }

    public SettingsRepository(@NonNull StoragePaths storagePaths, @NonNull IdeScheduler scheduler) {
        this.service = new SettingsService(storagePaths, scheduler);
    }

    @NonNull
    public SettingsService getSettingsService() {
        return service;
    }

    public void addListener(@NonNull OnSettingsChangedListener listener) {
        SettingsService.OnSettingsChangedListener adapter = listener::onSettingsChanged;
        SettingsService.OnSettingsChangedListener prev = listenerAdapters.putIfAbsent(listener, adapter);
        if (prev == null) {
            service.addListener(adapter);
        }
    }

    public void removeListener(@NonNull OnSettingsChangedListener listener) {
        SettingsService.OnSettingsChangedListener adapter = listenerAdapters.remove(listener);
        if (adapter != null) {
            service.removeListener(adapter);
        }
    }

    @Nullable
    public AppSettings getCachedSettings() { return service.getCachedSettings(); }

    public int loadThemeModeFast() {
        return toNightMode(service.loadThemeFast());
    }

    public static int toNightMode(@Nullable AppSettings.Theme theme) {
        if (theme == AppSettings.Theme.DARK) {
            return AppCompatDelegate.MODE_NIGHT_YES;
        } else if (theme == AppSettings.Theme.LIGHT) {
            return AppCompatDelegate.MODE_NIGHT_NO;
        }
        return AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
    }

    public AppSettings loadSettings() { return service.loadSettings(); }
    public AppSettings refreshSettingsFromDisk() { return service.refreshSettingsFromDisk(); }
    public AppSettings loadMergedSettings(@Nullable File projectDir) { return service.loadMergedSettings(projectDir); }
    public void saveSettings(AppSettings s) { service.saveSettings(s); }
    public boolean hasPendingDiskWrite() { return service.hasPendingDiskWrite(); }
    public void flushPendingSaves() { service.flushPendingSaves(); }

    @VisibleForTesting
    public void flushPendingSavesSync() { service.flushPendingSavesSync(); }

    public File exportSettingsToProjects(AppSettings s) throws IOException, JSONException {
        return service.exportSettingsToProjects(s);
    }

    public SettingsJsonSerializer.ValidationResult importSettingsFromUri(@NonNull VfsUri uri) {
        return service.importSettingsFromUri(uri);
    }

    public void saveProjectSettings(@NonNull File projectDir, @NonNull JSONObject overrides) {
        service.saveProjectSettings(projectDir, overrides);
    }

    public void saveProjectSettings(@NonNull File projectDir, @NonNull Map<String, ?> overrides) {
        service.saveProjectSettings(projectDir, overrides);
    }

    public void saveProjectSettings(File projectDir, AppSettings s) {
        service.saveProjectSettings(projectDir, s);
    }

    public void saveLastProjectId(String projectId) { service.saveLastProjectId(projectId); }
    public String loadLastProjectId() { return service.loadLastProjectId(); }
}
