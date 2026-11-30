package com.cocode.vcode.ide.core.service;

import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.platform.concurrency.DebouncedJob;
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread routing and task scheduling coordinator for language intelligence pipelines.
 * Delegates lane execution and keyed debounce scheduling to {@link IdeScheduler} and {@link DebouncedJob}.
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

    private final IdeScheduler ideScheduler;
    private final DebouncedJob<String> debouncedJob;
    private final ConcurrentHashMap<String, CancellationToken> activeTokens = new ConcurrentHashMap<>();

    private Scheduler() {
        this(IdeScheduler.getInstance());
    }

    public Scheduler(@NonNull IdeScheduler ideScheduler) {
        this.ideScheduler = ideScheduler;
        this.debouncedJob = new DebouncedJob<>(ideScheduler, IdeScheduler.Lane.UI);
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

    public static void installInstance(@NonNull Scheduler instance) {
        sInstance = instance;
    }

    public void runOnMain(@NonNull Runnable task) {
        ideScheduler.runOnUi(task);
    }

    public void runOnCpu(@NonNull Runnable task) {
        ideScheduler.runOnCompute(task);
    }

    public void runOnIo(@NonNull Runnable task) {
        ideScheduler.runOnIo(task);
    }

    public void runOnDiagnostic(@NonNull Runnable task) {
        ideScheduler.runOnIndex(task);
    }

    public void scheduleDebounced(@NonNull String key, @NonNull Runnable task, long delayMs) {
        debouncedJob.schedule(key, delayMs, task);
    }

    public void cancelDebounced(@NonNull String key) {
        debouncedJob.cancel(key);
        cancelToken(key);
    }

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

    @Nullable
    public CancellationToken getActiveToken(@NonNull String key) {
        return activeTokens.get(key);
    }

    public void cancelToken(@NonNull String key) {
        CancellationToken token = activeTokens.remove(key);
        if (token != null) {
            token.cancel();
        }
    }

    @NonNull
    public CancellationToken scheduleCompletion(@NonNull Runnable task) {
        CancellationToken token = createOrResetToken(KEY_COMPLETION);
        scheduleDebounced(KEY_COMPLETION, task, COMPLETION_DEBOUNCE_MS);
        return token;
    }

    public void cancelCompletion() {
        cancelDebounced(KEY_COMPLETION);
    }

    @NonNull
    public CancellationToken scheduleDiagnostics(@NonNull Runnable task) {
        CancellationToken token = createOrResetToken(KEY_DIAGNOSTICS);
        scheduleDebounced(KEY_DIAGNOSTICS, task, DIAGNOSTIC_DEBOUNCE_MS);
        return token;
    }

    public void cancelDiagnostics() {
        cancelDebounced(KEY_DIAGNOSTICS);
    }

    @NonNull
    public CancellationToken scheduleFastDiagnostics(@NonNull Runnable task) {
        CancellationToken token = createOrResetToken(KEY_DIAGNOSTICS_FAST);
        scheduleDebounced(KEY_DIAGNOSTICS_FAST, task, FAST_DIAGNOSTIC_DEBOUNCE_MS);
        return token;
    }

    public void cancelFastDiagnostics() {
        cancelDebounced(KEY_DIAGNOSTICS_FAST);
    }

    @NonNull
    public CancellationToken scheduleSlowDiagnostics(@NonNull Runnable task) {
        CancellationToken token = createOrResetToken(KEY_DIAGNOSTICS_SLOW);
        scheduleDebounced(KEY_DIAGNOSTICS_SLOW, task, SLOW_DIAGNOSTIC_DEBOUNCE_MS);
        return token;
    }

    public void cancelSlowDiagnostics() {
        cancelDebounced(KEY_DIAGNOSTICS_SLOW);
    }

    public void cancelAll() {
        debouncedJob.cancelAll();
        for (Map.Entry<String, CancellationToken> entry : activeTokens.entrySet()) {
            entry.getValue().cancel();
        }
        activeTokens.clear();
    }
}
