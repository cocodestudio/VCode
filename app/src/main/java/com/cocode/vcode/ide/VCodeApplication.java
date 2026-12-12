package com.cocode.vcode.ide;

import android.app.Application;
import android.content.Intent;

import androidx.appcompat.app.AppCompatDelegate;

import com.cocode.vcode.ide.data.repository.SettingsRepository;
import com.cocode.vcode.ide.di.IdeAppGraph;
import com.cocode.vcode.ide.ui.debug.DebugActivity;

import java.io.PrintWriter;
import java.io.StringWriter;

/**
 * Application entry point for VCode IDE. Boots the {@link IdeAppGraph} composition root,
 * schedules background warm-ups off the main thread, installs crash handling, and applies
 * the startup Night Mode without blocking on full settings or JSON I/O.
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

        // Apply Night Mode immediately from the theme-only pref key so the first frame never flashes.
        SettingsRepository repo = appGraph.getSettingsRepository();
        AppCompatDelegate.setDefaultNightMode(repo.loadThemeModeFast());

        // Only load user settings asynchronously during Application.onCreate(); language/completion
        // warm-up and keybindings are deferred past the first Activity frame via schedulePostFirstFrameWarmUp().
        appGraph.getScheduler().runOnIo(repo::loadSettings);

        // Setup custom crash handler
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            appGraph.getLogger().e("VCodeApplication", "Uncaught exception", throwable);
            handleUncaughtException(throwable);
        });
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