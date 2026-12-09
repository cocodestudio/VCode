package com.cocode.vcode.ide.platform;

import android.content.Context;

import com.cocode.vcode.ide.core.platform.StoragePaths;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.utils.FileUtils;

import java.io.File;
import java.util.Objects;

/**
 * Android implementation of {@link StoragePaths}: app-private storage for internal state and
 * {@link FileUtils#getProjectsDirectory()} for user-visible {@code VCodeProjects} exports/projects.
 */
public final class AndroidStoragePaths implements StoragePaths {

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
        return FileUtils.getProjectsDirectory();
    }

    @NonNull
    @Override
    public File userlandPrefixDir() {
        return new File(filesDir(), USERLAND_PREFIX_NAME);
    }
}
