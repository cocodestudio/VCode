package com.cocode.vcode.ide.utils;

import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Thread execution provider managing background thread pools and main thread dispatchers for the IDE.
 * Segregates sequential disk I/O operations from parallel CPU-intensive tasks.
 */
public class ExecutorProvider {

    private static volatile ExecutorProvider instance;

    private final ExecutorService ioExecutor;
    private final ExecutorService cpuExecutor;
    private final ExecutorService diagnosticExecutor;
    private final ExecutorService packageExecutor;
    private final ExecutorService extensionExecutor;
    private final Handler mainHandler;

    private static final String TAG = "ExecutorProvider";

    private static Runnable wrapWorkerRunnable(Runnable r) {
        return () -> {
            try {
                if (r != null) r.run();
            } catch (Throwable t) {
                android.util.Log.e(TAG, "Uncaught worker exception during execution", t);
            }
        };
    }

    private ExecutorProvider() {
        // Single-threaded executor guarantees sequential, deterministic file operations
        ioExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(wrapWorkerRunnable(r), "vcode-io-worker");
            t.setDaemon(true);
            t.setUncaughtExceptionHandler((th, ex) -> android.util.Log.e(TAG, "Uncaught exception in " + th.getName(), ex));
            return t;
        });
        cpuExecutor = Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(wrapWorkerRunnable(r), "vcode-cpu-worker");
            t.setDaemon(true);
            t.setUncaughtExceptionHandler((th, ex) -> android.util.Log.e(TAG, "Uncaught exception in " + th.getName(), ex));
            return t;
        });
        // Dedicated bounded worker pool for CPU-bound diagnostic/linting work.
        // Isolated from ioExecutor so diagnostics are never queued behind auto-saves.
        // Threads run with lower priority so UI typing is never starved on low-end devices.
        int diagThreads = Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors()));
        diagnosticExecutor = Executors.newFixedThreadPool(diagThreads, r -> {
            Thread t = new Thread(wrapWorkerRunnable(r), "vcode-diagnostic-worker");
            t.setPriority(Thread.NORM_PRIORITY - 1);
            t.setDaemon(true);
            t.setUncaughtExceptionHandler((th, ex) -> android.util.Log.e(TAG, "Uncaught exception in " + th.getName(), ex));
            return t;
        });
        // Dedicated worker for package management (npm download/extraction/metadata)
        packageExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(wrapWorkerRunnable(r), "vcode-package-worker");
            t.setPriority(Thread.NORM_PRIORITY - 1);
            t.setDaemon(true);
            t.setUncaughtExceptionHandler((th, ex) -> android.util.Log.e(TAG, "Uncaught exception in " + th.getName(), ex));
            return t;
        });
        // Dedicated thread pool for third-party extensions and plugins
        extensionExecutor = Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(wrapWorkerRunnable(r), "vcode-extension-worker");
            t.setPriority(Thread.NORM_PRIORITY - 1);
            t.setDaemon(true);
            t.setUncaughtExceptionHandler((th, ex) -> android.util.Log.e(TAG, "Uncaught exception in " + th.getName(), ex));
            return t;
        });
        Handler handler = null;
        try {
            Looper mainLooper = Looper.getMainLooper();
            if (mainLooper != null) {
                handler = new Handler(mainLooper);
            }
        } catch (Throwable ignored) {
        }
        mainHandler = handler;
    }

    /**
     * Returns the singleton instance of ExecutorProvider.
     */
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

    /**
     * Executes a task on the dedicated package management worker.
     */
    public void runOnPackage(Runnable r) {
        if (r != null) packageExecutor.execute(r);
    }

    /**
     * Executes a task on the isolated extension worker pool.
     */
    public void runOnExtension(Runnable r) {
        if (r != null) extensionExecutor.execute(r);
    }

    /**
     * Executes a task on the single-threaded I/O executor.
     */
    public void runOnIo(Runnable r) {
        if (r != null) ioExecutor.execute(r);
    }

    /**
     * Executes a task on the dedicated single-threaded diagnostic executor.
     * Use this for CPU-bound linting/diagnostic work to keep it isolated from
     * disk I/O operations on {@link #ioExecutor}.
     */
    public void runOnDiagnostic(Runnable r) {
        if (r != null) diagnosticExecutor.execute(r);
    }

    /**
     * Executes a computational task on the multi-threaded CPU executor pool.
     */
    public void runOnCpu(Runnable r) {
        if (r != null) cpuExecutor.execute(r);
    }

    /**
     * Dispatches a runnable to the Android main (UI) thread.
     */
    public void runOnMain(Runnable r) {
        if (r != null) {
            if (mainHandler != null) {
                mainHandler.post(r);
            } else {
                r.run();
            }
        }
    }

    public Handler getMainHandler() {
        return mainHandler;
    }

    /**
     * Shuts down all background thread executors.
     */
    public void shutdown() {
        ioExecutor.shutdown();
        cpuExecutor.shutdown();
        diagnosticExecutor.shutdown();
        packageExecutor.shutdown();
        extensionExecutor.shutdown();
    }
}