package com.cocode.vcode.ide.utils;

import android.os.Handler;
import android.os.Looper;

import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;

/**
 * Legacy execution facade forwarding to the unified daemon {@link IdeScheduler}.
 * New code should inject or call {@link IdeScheduler} directly.
 *
 * @deprecated Use {@link IdeScheduler} with explicit {@link IdeScheduler.Lane} routing.
 */
@Deprecated
public class ExecutorProvider {

    private static volatile ExecutorProvider instance;
    private volatile Handler mainHandler;

    private ExecutorProvider() {
    }

    public static ExecutorProvider getInstance() {
        if (instance == null) {
            synchronized (ExecutorProvider.class) {
                if (instance == null) {
                    instance = new ExecutorProvider();
                }
            }
        }
        return instance;
    }

    public void runOnPackage(Runnable r) {
        if (r != null) IdeScheduler.getInstance().runOnIo(r);
    }

    public void runOnExtension(Runnable r) {
        if (r != null) IdeScheduler.getInstance().runOnCompute(r);
    }

    public void runOnIo(Runnable r) {
        if (r != null) IdeScheduler.getInstance().runOnIo(r);
    }

    public void runOnDiagnostic(Runnable r) {
        if (r != null) IdeScheduler.getInstance().runOnIndex(r);
    }

    public void runOnCpu(Runnable r) {
        if (r != null) IdeScheduler.getInstance().runOnCompute(r);
    }

    public void runOnMain(Runnable r) {
        if (r != null) IdeScheduler.getInstance().runOnUi(r);
    }

    public Handler getMainHandler() {
        Handler existing = mainHandler;
        if (existing == null) {
            try {
                Looper mainLooper = Looper.getMainLooper();
                if (mainLooper != null) {
                    existing = new Handler(mainLooper);
                    mainHandler = existing;
                }
            } catch (Throwable ignored) {
            }
        }
        return existing;
    }

    public void shutdown() {
        IdeScheduler.getInstance().shutdown();
    }
}