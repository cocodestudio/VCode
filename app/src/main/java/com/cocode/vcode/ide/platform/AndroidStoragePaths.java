package com.cocode.vcode.ide.platform;

import android.content.Context;

import com.cocode.vcode.ide.core.platform.StoragePaths;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;

import java.io.File;
import java.util.Objects;

/**
 * Android implementation of {@link StoragePaths} anchored to the application's sandbox directories.
 */
public final class AndroidStoragePaths implements StoragePaths {

    private static final String PROJECTS_DIR_NAME = "VCodeProjects";
    private static final String USERLAND_PREFIX_NAME = "usr";

    private final Context appContext;

    public AndroidStoragePaths(@NonNull Context context) {
        Objects.requireNonNull(context, "context");
        Context app = context.getApplicationContext();
        this.appContext = app != null ? app : context;
    }

    @NonNull
    @Override
    public File filesDir() {
        File dir = appContext.getFilesDir();
        return dir != null ? dir : new File(System.getProperty("java.io.tmpdir", "."));
    }

    @NonNull
    @Override
    public File cacheDir() {
        File dir = appContext.getCacheDir();
        return dir != null ? dir : new File(filesDir(), "cache");
    }

    @NonNull
    @Override
    public File projectsDir() {
        File external = appContext.getExternalFilesDir(null);
        return external != null
                ? new File(external, PROJECTS_DIR_NAME)
                : new File(filesDir(), PROJECTS_DIR_NAME);
    }

    @NonNull
    @Override
    public File userlandPrefixDir() {
        return new File(filesDir(), USERLAND_PREFIX_NAME);
    }
}
