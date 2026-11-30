package com.cocode.vcode.ide.platform;

import android.app.ActivityManager;
import android.content.Context;
import android.content.res.Configuration;
import android.os.Build;
import android.os.StatFs;

import com.cocode.vcode.ide.core.platform.DeviceEnvironmentPort;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.File;

/**
 * Android implementation of {@link DeviceEnvironmentPort} querying ABI, SDK level,
 * native library path, device memory, and {@link StatFs} storage headroom.
 */
public final class AndroidDeviceEnvironmentPort implements DeviceEnvironmentPort {

    private final Context appContext;

    public AndroidDeviceEnvironmentPort(@NonNull Context context) {
        Context app = context.getApplicationContext();
        this.appContext = app != null ? app : context;
    }

    @Override
    public int getSdkInt() {
        return Build.VERSION.SDK_INT;
    }

    @NonNull
    @Override
    public String[] getSupportedAbis() {
        String[] abis = Build.SUPPORTED_ABIS;
        return abis != null && abis.length > 0 ? abis : DeviceEnvironmentPort.defaultAbisFromJvm();
    }

    @Nullable
    @Override
    public String getNativeLibraryDir() {
        return appContext.getApplicationInfo() != null
                ? appContext.getApplicationInfo().nativeLibraryDir
                : null;
    }

    @Override
    public long getTotalRamMb() {
        try {
            ActivityManager am = (ActivityManager) appContext.getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            if (am != null) {
                am.getMemoryInfo(mi);
            }
            if (mi.totalMem > 0L) {
                return mi.totalMem / (1024L * 1024L);
            }
        } catch (Throwable ignored) {
        }
        return 2048L;
    }

    @Override
    public long getAvailableStorageMb(@Nullable File path) {
        try {
            File target = path != null ? path : appContext.getFilesDir();
            if (target != null) {
                StatFs stat = new StatFs(target.getPath());
                return stat.getAvailableBytes() / (1024L * 1024L);
            }
        } catch (Throwable ignored) {
        }
        return 1024L;
    }

    @Override
    public boolean isDarkTheme() {
        try {
            return (appContext.getResources().getConfiguration().uiMode
                    & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        } catch (Throwable ignored) {
            return true;
        }
    }
}
