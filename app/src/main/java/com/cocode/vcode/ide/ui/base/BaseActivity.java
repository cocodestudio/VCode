package com.cocode.vcode.ide.ui.base;

import android.os.Bundle;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AppCompatDelegate;

import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;
import com.cocode.vcode.ide.data.model.AppSettings;
import com.cocode.vcode.ide.data.repository.SettingsRepository;
import com.cocode.vcode.ide.di.IdeAppGraph;

/**
 * BaseActivity serves as the foundational activity for all screens in the VCode IDE.
 * It handles global configuration such as theme application and settings synchronization
 * to ensure a consistent user experience across the entire application.
 */
public abstract class BaseActivity extends AppCompatActivity {

    /**
     * Repository for accessing and persisting user settings.
     */
    protected SettingsRepository settingsRepo;

    /**
     * The current settings applied to this activity instance.
     */
    protected AppSettings currentSettings;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        SettingsRepository sharedRepo = IdeAppGraph.getInstalledSettingsRepository();
        settingsRepo = sharedRepo != null ? sharedRepo : new SettingsRepository(this);

        // Apply theme from in-memory cache or fast theme-only pref read before layout inflation.
        applyFastThemeAndCachedSettings();

        super.onCreate(savedInstanceState);
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyFastThemeAndCachedSettings();
        refreshSettingsInBackground();
    }

    private void applyFastThemeAndCachedSettings() {
        AppSettings cached = settingsRepo.getCachedSettings();
        int mode = cached != null
                ? SettingsRepository.toNightMode(cached.getTheme())
                : settingsRepo.loadThemeModeFast();

        if (AppCompatDelegate.getDefaultNightMode() != mode) {
            AppCompatDelegate.setDefaultNightMode(mode);
        }

        if (cached != null) {
            currentSettings = cached;
            onSettingsApplied();
        } else {
            IdeScheduler scheduler = IdeScheduler.getInstance();
            scheduler.runOnIo(() -> {
                AppSettings loaded = settingsRepo.loadSettings();
                scheduler.runOnUi(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    int loadedMode = SettingsRepository.toNightMode(loaded.getTheme());
                    if (AppCompatDelegate.getDefaultNightMode() != loadedMode) {
                        AppCompatDelegate.setDefaultNightMode(loadedMode);
                    }
                    currentSettings = loaded;
                    onSettingsApplied();
                });
            });
        }
    }

    private void refreshSettingsInBackground() {
        IdeScheduler scheduler = IdeScheduler.getInstance();
        scheduler.runOnIo(() -> {
            AppSettings fresh = settingsRepo.refreshSettingsFromDisk();
            scheduler.runOnUi(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                AppSettings prev = currentSettings;
                boolean themeChanged = prev == null || prev.getTheme() != fresh.getTheme();
                if (themeChanged) {
                    int mode = SettingsRepository.toNightMode(fresh.getTheme());
                    if (AppCompatDelegate.getDefaultNightMode() != mode) {
                        AppCompatDelegate.setDefaultNightMode(mode);
                    }
                }
                if (prev == null || themeChanged || prev.fontSize != fresh.fontSize
                        || prev.tabSize != fresh.tabSize || prev.wordWrap != fresh.wordWrap) {
                    currentSettings = fresh;
                    onSettingsApplied();
                } else {
                    currentSettings = fresh;
                }
            });
        });
    }

    /**
     * Hook method called after global settings (like theme) have been applied.
     * Child activities can override this to perform specific UI updates,
     * such as updating font sizes or line wrapping in an editor.
     */
    protected void onSettingsApplied() {
        // Default implementation is empty; intended for overrides.
    }
}