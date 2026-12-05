package com.cocode.vcode.ide.platform;

import android.util.Log;

import com.cocode.vcode.ide.core.platform.IdeLogger;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

/**
 * Android {@link IdeLogger} forwarding log events to {@link android.util.Log}.
 */
public final class AndroidIdeLogger implements IdeLogger {

    @Override
    public void d(@NonNull String tag, @NonNull String message) {
        Log.d(tag, message);
    }

    @Override
    public void i(@NonNull String tag, @NonNull String message) {
        Log.i(tag, message);
    }

    @Override
    public void w(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
        if (throwable != null) {
            Log.w(tag, message, throwable);
        } else {
            Log.w(tag, message);
        }
    }

    @Override
    public void e(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
        if (throwable != null) {
            Log.e(tag, message, throwable);
        } else {
            Log.e(tag, message);
        }
    }
}
