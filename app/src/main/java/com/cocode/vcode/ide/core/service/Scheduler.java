package com.cocode.vcode.ide.core.service;

import android.os.Handler;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.utils.ExecutorProvider;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread routing and task scheduling coordinator for language intelligence pipelines.
 * Segregates background CPU/IO workloads from the main UI thread, enforces debounce
 * windows for typing events, and tracks cooperative cancellation tokens.
 */
public final class Scheduler {

    public static final String KEY_COMPLETION = "completion";
    public static final String KEY_DIAGNOSTICS = "diagnostics";
    public static final String KEY_DIAGNOSTICS_FAST = "diagnostics_fast";
    public static final String KEY_DIAGNOSTICS_SLOW = "diagnostics_slow";

    public static final long COMPLETION_DEBOUNCE_MS = 50L;
    public static final long DIAGNOSTIC_DEBOUNCE_MS = 250L;
    public static final long FAST_DIAGNOSTIC_DEBOUNCE_MS = 100L;
    public static final long SLOW_DIAGNOSTIC_DEBOUNCE_MS = 300L;

    private static volatile Scheduler sInstance;

    private final ExecutorProvider executorProvider;
    private final ConcurrentHashMap<String, Runnable> debouncedTasks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CancellationToken> activeTokens = new ConcurrentHashMap<>();

    private Scheduler() {
        this(ExecutorProvider.getInstance());
    }

    Scheduler(@NonNull ExecutorProvider executorProvider) {
        this.executorProvider = executorProvider;
    }

    @NonNull
    public static Scheduler getInstance() {
        if (sInstance == null) {
            synchronized (Scheduler.class) {
                if (sInstance == null) {
                    sInstance = new Scheduler();
                }
            }
        }
        return sInstance;
    }

    /**
     * Executes the given task on the Android Main (UI) thread.
     */
    public void runOnMain(@NonNull Runnable task) {
        executorProvider.runOnMain(task);
    }

    /**
     * Executes a computational task on the multi-threaded CPU executor pool.
     */
    public void runOnCpu(@NonNull Runnable task) {
        executorProvider.runOnCpu(task);
    }

    /**
     * Executes an I/O task on the sequential background I/O executor.
     */
    public void runOnIo(@NonNull Runnable task) {
        executorProvider.runOnIo(task);
    }

    /**
     * Executes a task on the dedicated background diagnostic executor.
     */
    public void runOnDiagnostic(@NonNull Runnable task) {
        executorProvider.runOnDiagnostic(task);
    }

    /**
     * Schedules a task to run after the specified delay, automatically canceling and replacing
     * any pending task registered under the same key.
     *
     * @param key     unique key identifying the task category (e.g. "completion", "diagnostics")
     * @param task    runnable to execute
     * @param delayMs debounce duration in milliseconds
     */
    public void scheduleDebounced(@NonNull String key, @NonNull Runnable task, long delayMs) {
        Handler handler = executorProvider.getMainHandler();
        synchronized (debouncedTasks) {
            Runnable previous = debouncedTasks.remove(key);
            if (previous != null) {
                handler.removeCallbacks(previous);
            }

            Runnable wrapper = new Runnable() {
                @Override
                public void run() {
                    synchronized (debouncedTasks) {
                        debouncedTasks.remove(key);
                    }
                    task.run();
                }
            };

            debouncedTasks.put(key, wrapper);
            handler.postDelayed(wrapper, Math.max(0, delayMs));
        }
    }

    /**
     * Cancels any pending debounced runnable and cooperative cancellation token for the given key.
     */
    public void cancelDebounced(@NonNull String key) {
        Handler handler = executorProvider.getMainHandler();
        synchronized (debouncedTasks) {
            Runnable previous = debouncedTasks.remove(key);
            if (previous != null) {
                handler.removeCallbacks(previous);
            }
        }
        cancelToken(key);
    }

    /**
     * Cancels any active token under the given key and instantiates a fresh, uncancelled token.
     */
    @NonNull
    public CancellationToken createOrResetToken(@NonNull String key) {
        CancellationToken old = activeTokens.get(key);
        if (old != null) {
            old.cancel();
        }
        CancellationToken fresh = new CancellationToken();
        activeTokens.put(key, fresh);
        return fresh;
    }

    /**
     * Returns the active cancellation token for the specified key, or null if none registered.
     */
    @Nullable
    public CancellationToken getActiveToken(@NonNull String key) {
        return activeTokens.get(key);
    }

    /**
     * Cancels the active token associated with the key.
     */
    public void cancelToken(@NonNull String key) {
        CancellationToken token = activeTokens.remove(key);
        if (token != null) {
            token.cancel();
        }
    }

    /**
     * Convenience helper to schedule an autocomplete pass with 50 ms debounce and cancellation tracking.
     *
     * @param task runnable to execute on debounce expiration
     * @return newly activated cooperative cancellation token
     */
    @NonNull
    public CancellationToken scheduleCompletion(@NonNull Runnable task) {
        CancellationToken token = createOrResetToken(KEY_COMPLETION);
        scheduleDebounced(KEY_COMPLETION, task, COMPLETION_DEBOUNCE_MS);
        return token;
    }

    /**
     * Cancels any active autocomplete debounce timer and token.
     */
    public void cancelCompletion() {
        cancelDebounced(KEY_COMPLETION);
    }

    /**
     * Convenience helper to schedule a diagnostic pass with 250 ms debounce and cancellation tracking.
     *
     * @param task runnable to execute on debounce expiration
     * @return newly activated cooperative cancellation token
     */
    @NonNull
    public CancellationToken scheduleDiagnostics(@NonNull Runnable task) {
        CancellationToken token = createOrResetToken(KEY_DIAGNOSTICS);
        scheduleDebounced(KEY_DIAGNOSTICS, task, DIAGNOSTIC_DEBOUNCE_MS);
        return token;
    }

    /**
     * Cancels any active diagnostic debounce timer and token.
     */
    public void cancelDiagnostics() {
        cancelDebounced(KEY_DIAGNOSTICS);
    }

    /**
     * Schedules a fast-lane diagnostic pass (syntax errors) with 100 ms debounce and cancellation tracking.
     *
     * @param task runnable to execute on debounce expiration
     * @return newly activated cooperative cancellation token
     */
    @NonNull
    public CancellationToken scheduleFastDiagnostics(@NonNull Runnable task) {
        CancellationToken token = createOrResetToken(KEY_DIAGNOSTICS_FAST);
        scheduleDebounced(KEY_DIAGNOSTICS_FAST, task, FAST_DIAGNOSTIC_DEBOUNCE_MS);
        return token;
    }

    /**
     * Cancels any active fast-lane diagnostic debounce timer and token.
     */
    public void cancelFastDiagnostics() {
        cancelDebounced(KEY_DIAGNOSTICS_FAST);
    }

    /**
     * Schedules a slow-lane diagnostic pass (semantic validation) with 300 ms debounce and cancellation tracking.
     *
     * @param task runnable to execute on debounce expiration
     * @return newly activated cooperative cancellation token
     */
    @NonNull
    public CancellationToken scheduleSlowDiagnostics(@NonNull Runnable task) {
        CancellationToken token = createOrResetToken(KEY_DIAGNOSTICS_SLOW);
        scheduleDebounced(KEY_DIAGNOSTICS_SLOW, task, SLOW_DIAGNOSTIC_DEBOUNCE_MS);
        return token;
    }

    /**
     * Cancels any active slow-lane diagnostic debounce timer and token.
     */
    public void cancelSlowDiagnostics() {
        cancelDebounced(KEY_DIAGNOSTICS_SLOW);
    }

    /**
     * Cancels all scheduled debounced tasks and aborts all active cancellation tokens.
     */
    public void cancelAll() {
        Handler handler = executorProvider.getMainHandler();
        synchronized (debouncedTasks) {
            for (Runnable r : debouncedTasks.values()) {
                handler.removeCallbacks(r);
            }
            debouncedTasks.clear();
        }
        for (Map.Entry<String, CancellationToken> entry : activeTokens.entrySet()) {
            entry.getValue().cancel();
        }
        activeTokens.clear();
    }
}
