package com.cocode.vcode.ide;

import android.app.Application;
import android.content.Intent;

import androidx.appcompat.app.AppCompatDelegate;

import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.data.model.AppSettings;
import com.cocode.vcode.ide.data.repository.SettingsRepository;
import com.cocode.vcode.ide.di.IdeAppGraph;
import com.cocode.vcode.ide.ui.debug.DebugActivity;

import java.io.PrintWriter;
import java.io.StringWriter;

/**
 * Application entry point for VCode IDE. Boots the {@link IdeAppGraph} composition root,
 * pre-warms static completion indexes, installs crash handling, and applies startup theme.
 */
public class VCodeApplication extends Application {
    private static VCodeApplication instance;

    public static VCodeApplication getInstance() {
        return instance;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;

        IdeAppGraph appGraph = IdeAppGraph.createAndroid(this);
        IdeAppGraph.install(appGraph);

        // Pre-parse static completion datasets and custom keybindings off the Main Thread on startup
        appGraph.getScheduler().runOnCompute(StaticCompletionLoader::warmUp);
        appGraph.getScheduler().runOnIo(() -> appGraph.getKeybindingManager().ensureLoaded());

        // Setup custom crash handler
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            appGraph.getLogger().e("VCodeApplication", "Uncaught exception", throwable);
            handleUncaughtException(throwable);
        });

        // Force the theme to load the exact millisecond the app launches
        SettingsRepository repo = appGraph.getSettingsRepository();
        AppSettings settings = repo.loadSettings();

        int mode = AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
        if (settings.getTheme() == AppSettings.Theme.DARK) mode = AppCompatDelegate.MODE_NIGHT_YES;
        else if (settings.getTheme() == AppSettings.Theme.LIGHT)
            mode = AppCompatDelegate.MODE_NIGHT_NO;

        AppCompatDelegate.setDefaultNightMode(mode);
    }

    private void handleUncaughtException(Throwable throwable) {
        StringWriter sw = new StringWriter();
        PrintWriter pw = new PrintWriter(sw);
        throwable.printStackTrace(pw);
        String stackTrace = sw.toString();

        Intent intent = new Intent(this, DebugActivity.class);
        intent.putExtra(DebugActivity.EXTRA_CRASH_LOG, stackTrace);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(intent);

        // Kill the current process
        android.os.Process.killProcess(android.os.Process.myPid());
        System.exit(1);
    }
}