package com.cocode.vcode.ide.platform;

import android.os.Handler;
import android.os.Looper;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;

/**
 * Android {@link IdeScheduler.MainDispatcher} backed by {@link Looper#getMainLooper()}.
 * Preserves {@code postDelayed} / {@code removeCallbacks} semantics so UI updates and Robolectric
 * {@code ShadowLooper} test clocks execute deterministically.
 */
public final class AndroidMainDispatcher implements IdeScheduler.MainDispatcher {

    private final Looper mainLooper;
    private final Handler mainHandler;

    public AndroidMainDispatcher() {
        this.mainLooper = Looper.getMainLooper();
        this.mainHandler = this.mainLooper != null ? new Handler(this.mainLooper) : null;
    }

    @Override
    public boolean isMainThread() {
        return mainLooper != null && Looper.myLooper() == mainLooper;
    }

    @Override
    public void post(@NonNull Runnable task) {
        if (mainHandler != null) {
            mainHandler.post(task);
        } else {
            task.run();
        }
    }

    @Override
    public boolean supportsDelayedDispatch() {
        return mainHandler != null;
    }

    @Override
    public void postDelayed(@NonNull Runnable task, long delayMillis) {
        if (mainHandler != null) {
            mainHandler.postDelayed(task, delayMillis);
        } else {
            task.run();
        }
    }

    @Override
    public void removeCallbacks(@NonNull Runnable task) {
        if (mainHandler != null) {
            mainHandler.removeCallbacks(task);
        }
    }
}
