package com.cocode.vcode.ide.core.platform.concurrency;

import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe generic key-scoped debouncer backed by {@link IdeScheduler}.
 * Superseding an existing key cancels both its pending delay timer and its {@link CancellationToken}
 * so stale background work aborts immediately.
 */
public final class DebouncedJob<K> {

    @FunctionalInterface
    public interface CancellableTask {
        void run(@NonNull CancellationToken token);
    }

    private static final class PendingEntry {
        final long generation;
        final CancellationToken token;
        final IdeScheduler.ScheduledHandle handle;

        PendingEntry(long generation, CancellationToken token, IdeScheduler.ScheduledHandle handle) {
            this.generation = generation;
            this.token = token;
            this.handle = handle;
        }
    }

    @Nullable
    private final IdeScheduler customScheduler;
    private final IdeScheduler.Lane targetLane;
    private final ConcurrentHashMap<K, PendingEntry> pendingByKey = new ConcurrentHashMap<>();
    private final AtomicLong generationSeq = new AtomicLong(0L);

    public DebouncedJob(@NonNull IdeScheduler.Lane targetLane) {
        this.customScheduler = null;
        this.targetLane = Objects.requireNonNull(targetLane, "targetLane");
    }

    public DebouncedJob(@NonNull IdeScheduler scheduler, @NonNull IdeScheduler.Lane targetLane) {
        this.customScheduler = Objects.requireNonNull(scheduler, "scheduler");
        this.targetLane = Objects.requireNonNull(targetLane, "targetLane");
    }

    @NonNull
    private IdeScheduler activeScheduler() {
        return customScheduler != null ? customScheduler : IdeScheduler.getInstance();
    }

    @NonNull
    public CancellationToken schedule(@NonNull K key, long delayMs, @NonNull Runnable task) {
        Objects.requireNonNull(task, "task");
        return schedule(key, delayMs, token -> {
            if (!token.isCancelled()) {
                task.run();
            }
        });
    }

    @NonNull
    public CancellationToken schedule(@NonNull K key, long delayMs, @NonNull CancellableTask task) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(task, "task");

        CancellationToken token = new CancellationToken();
        long gen = generationSeq.incrementAndGet();
        AtomicBoolean executed = new AtomicBoolean(false);

        // Reserve generation before scheduling so 0ms/immediate execution sees the active entry cleanly.
        PendingEntry placeholder = new PendingEntry(gen, token, () -> {});
        PendingEntry previous = pendingByKey.put(key, placeholder);
        if (previous != null) {
            previous.token.cancel();
            previous.handle.cancel();
        }

        IdeScheduler.ScheduledHandle handle = activeScheduler().scheduleDelayed(targetLane, delayMs, () -> {
            PendingEntry current = pendingByKey.get(key);
            if (current == null || current.generation != gen || token.isCancelled()) {
                return;
            }
            pendingByKey.remove(key, current);
            executed.set(true);
            task.run(token);
        });

        PendingEntry armed = new PendingEntry(gen, token, handle);
        if (!executed.get() && !pendingByKey.replace(key, placeholder, armed)) {
            // Another call superseded or cancelled this generation while handle was being armed.
            token.cancel();
            handle.cancel();
        }
        return token;
    }

    public void cancel(@NonNull K key) {
        if (key == null) {
            return;
        }
        PendingEntry removed = pendingByKey.remove(key);
        if (removed != null) {
            removed.token.cancel();
            removed.handle.cancel();
        }
    }

    public void cancelAll() {
        for (K key : pendingByKey.keySet()) {
            cancel(key);
        }
    }

    public void cancelMatching(@NonNull java.util.function.Predicate<K> predicate) {
        Objects.requireNonNull(predicate, "predicate");
        for (K key : pendingByKey.keySet()) {
            if (predicate.test(key)) {
                cancel(key);
            }
        }
    }

    public boolean hasPending(@NonNull K key) {
        return key != null && pendingByKey.containsKey(key);
    }
}
