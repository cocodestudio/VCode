package com.cocode.vcode.ide.core.platform.concurrency;

import com.cocode.vcode.ide.core.platform.IdeLogger;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.platform.annotations.VisibleForTesting;

import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Unified daemon-only scheduler consolidating all background lanes and UI dispatch across the IDE.
 * All worker threads are marked daemon with structured exception logging so shutdown and JVM tests
 * exit promptly without leaked non-daemon executors.
 */
public final class IdeScheduler {

    private static final String TAG = "IdeScheduler";

    /**
     * Logical execution lanes isolating I/O, CPU parsing, workspace indexing, network transfers, and UI.
     */
    public enum Lane {
        UI,
        COMPUTE,
        IO,
        INDEX,
        NETWORK,
        DELAY
    }

    /**
     * Optional platform hook invoked on each worker thread immediately before executing tasks.
     */
    public interface ThreadPriorityInitializer {
        void onWorkerThreadStart(@NonNull Lane lane);
    }

    /**
     * Port for posting work back onto the UI thread without importing {@code android.os.Handler}.
     */
    public interface MainDispatcher {
        boolean isMainThread();

        void post(@NonNull Runnable task);

        default boolean supportsDelayedDispatch() {
            return false;
        }

        default void postDelayed(@NonNull Runnable task, long delayMillis) {
            post(task);
        }

        default void removeCallbacks(@NonNull Runnable task) {
        }
    }

    /**
     * Handle for cancelling a scheduled delayed task regardless of whether it used a daemon timer or UI looper.
     */
    public interface ScheduledHandle {
        void cancel();
    }

    private static volatile IdeScheduler activeInstance;
    private static volatile java.util.function.Supplier<MainDispatcher> defaultMainDispatcherFactory =
            IdeScheduler::createInlineMainDispatcher;

    private final IdeLogger logger;
    private volatile MainDispatcher mainDispatcher;
    private final ExecutorService computeExecutor;
    private final ExecutorService ioExecutor;
    private final ExecutorService indexExecutor;
    private final ExecutorService networkExecutor;
    private final ScheduledExecutorService delayExecutor;
    private volatile boolean shutDown = false;

    public IdeScheduler(@NonNull IdeLogger logger, @NonNull MainDispatcher mainDispatcher) {
        this(logger, mainDispatcher, null);
    }

    public IdeScheduler(@NonNull IdeLogger logger,
                        @NonNull MainDispatcher mainDispatcher,
                        @Nullable ThreadPriorityInitializer priorityInitializer) {
        this.logger = Objects.requireNonNull(logger, "logger");
        this.mainDispatcher = Objects.requireNonNull(mainDispatcher, "mainDispatcher");

        // Bounded I/O pool prevents long-running Git or background scans from stalling active-tab reads and saves.
        this.ioExecutor = Executors.newFixedThreadPool(3, newDaemonFactory("vcode-io", Lane.IO, logger, priorityInitializer));
        this.computeExecutor = Executors.newFixedThreadPool(2, newDaemonFactory("vcode-compute", Lane.COMPUTE, logger, priorityInitializer));
        this.indexExecutor = Executors.newSingleThreadExecutor(r ->
                newLaneThread("vcode-index", Lane.INDEX, r, logger, priorityInitializer));
        this.networkExecutor = new ThreadPoolExecutor(
                0,
                8,
                60L,
                TimeUnit.SECONDS,
                new SynchronousQueue<>(),
                newDaemonFactory("vcode-net", Lane.NETWORK, logger, priorityInitializer)
        );
        ScheduledThreadPoolExecutor scheduledPool = (ScheduledThreadPoolExecutor)
                Executors.newScheduledThreadPool(2, newDaemonFactory("vcode-debounce", Lane.DELAY, logger, priorityInitializer));
        scheduledPool.setRemoveOnCancelPolicy(true);
        this.delayExecutor = scheduledPool;
    }

    /**
     * Creates a named daemon thread with an {@link IdeLogger}-backed {@code UncaughtExceptionHandler}.
     */
    @NonNull
    public static Thread newDaemonThread(@NonNull String name, @NonNull Runnable target) {
        return newDaemonThread(name, target, IdeLogger.Global.get());
    }

    @NonNull
    public static Thread newDaemonThread(@NonNull String name,
                                         @NonNull Runnable target,
                                         @NonNull IdeLogger logger) {
        Thread thread = new Thread(() -> {
            try {
                target.run();
            } catch (Throwable t) {
                logger.e(TAG, "Uncaught worker exception in " + name, t);
            }
        }, name);
        thread.setDaemon(true);
        thread.setUncaughtExceptionHandler((th, ex) ->
                logger.e(TAG, "Uncaught exception in " + th.getName(), ex));
        return thread;
    }

    @NonNull
    private static Thread newLaneThread(@NonNull String name,
                                        @NonNull Lane lane,
                                        @NonNull Runnable target,
                                        @NonNull IdeLogger logger,
                                        @Nullable ThreadPriorityInitializer priorityInitializer) {
        final AtomicBoolean priorityApplied = new AtomicBoolean(false);
        Thread thread = newDaemonThread(name, () -> {
            if (priorityInitializer != null && priorityApplied.compareAndSet(false, true)) {
                try {
                    priorityInitializer.onWorkerThreadStart(lane);
                } catch (Throwable ignored) {
                }
            }
            target.run();
        }, logger);
        thread.setPriority(javaPriorityForLane(lane));
        return thread;
    }

    private static int javaPriorityForLane(@NonNull Lane lane) {
        switch (lane) {
            case INDEX:
                return Thread.MIN_PRIORITY + 1;
            case IO:
            case COMPUTE:
            case NETWORK:
            case DELAY:
                return Thread.NORM_PRIORITY - 1;
            default:
                return Thread.NORM_PRIORITY;
        }
    }

    private static ThreadFactory newDaemonFactory(@NonNull String baseName,
                                                  @NonNull Lane lane,
                                                  @NonNull IdeLogger logger,
                                                  @Nullable ThreadPriorityInitializer priorityInitializer) {
        AtomicInteger counter = new AtomicInteger(1);
        return r -> {
            int idx = counter.getAndIncrement();
            String threadName = baseName + "-" + idx;
            return newLaneThread(threadName, lane, r, logger, priorityInitializer);
        };
    }

    /**
     * Fallback inline main dispatcher used only in headless JVM environments when no UI dispatcher is wired.
     */
    @NonNull
    public static MainDispatcher createInlineMainDispatcher() {
        return new MainDispatcher() {
            @Override
            public boolean isMainThread() {
                return true;
            }

            @Override
            public void post(@NonNull Runnable task) {
                task.run();
            }
        };
    }

    public static void setDefaultMainDispatcherFactory(
            @Nullable java.util.function.Supplier<MainDispatcher> factory) {
        defaultMainDispatcherFactory = factory != null ? factory : IdeScheduler::createInlineMainDispatcher;
    }

    @NonNull
    public static IdeScheduler getInstance() {
        IdeScheduler current = activeInstance;
        if (current == null || current.isShutDown()) {
            synchronized (IdeScheduler.class) {
                current = activeInstance;
                if (current == null || current.isShutDown()) {
                    MainDispatcher dispatcher = defaultMainDispatcherFactory.get();
                    if (dispatcher == null) {
                        dispatcher = createInlineMainDispatcher();
                    }
                    current = new IdeScheduler(IdeLogger.Global.get(), dispatcher);
                    activeInstance = current;
                }
            }
        }
        return current;
    }

    public static void install(@Nullable IdeScheduler scheduler) {
        synchronized (IdeScheduler.class) {
            if (activeInstance != null && activeInstance != scheduler) {
                activeInstance.shutdown();
            }
            activeInstance = scheduler;
        }
    }

    @VisibleForTesting
    public static void resetForTest() {
        synchronized (IdeScheduler.class) {
            if (activeInstance != null) {
                activeInstance.shutdown();
                activeInstance = null;
            }
        }
    }

    public void setMainDispatcher(@NonNull MainDispatcher mainDispatcher) {
        this.mainDispatcher = Objects.requireNonNull(mainDispatcher, "mainDispatcher");
    }

    @NonNull
    public MainDispatcher getMainDispatcher() {
        return mainDispatcher;
    }

    public boolean isMainThread() {
        return mainDispatcher.isMainThread();
    }

    public boolean isShutDown() {
        return shutDown;
    }

    @Nullable
    public Future<?> submit(@NonNull Lane lane, @NonNull Runnable task) {
        if (shutDown) {
            return null;
        }
        if (lane == Lane.UI) {
            mainDispatcher.post(wrapSafe(task));
            return null;
        }
        return executorFor(lane).submit(wrapSafe(task));
    }

    public void execute(@NonNull Lane lane, @NonNull Runnable task) {
        if (shutDown) {
            return;
        }
        if (lane == Lane.UI) {
            mainDispatcher.post(wrapSafe(task));
            return;
        }
        executorFor(lane).execute(wrapSafe(task));
    }

    public void runOnUi(@NonNull Runnable task) {
        execute(Lane.UI, task);
    }

    public void runOnIo(@NonNull Runnable task) {
        execute(Lane.IO, task);
    }

    public void runOnCompute(@NonNull Runnable task) {
        execute(Lane.COMPUTE, task);
    }

    public void runOnIndex(@NonNull Runnable task) {
        execute(Lane.INDEX, task);
    }

    public void runOnNetwork(@NonNull Runnable task) {
        execute(Lane.NETWORK, task);
    }

    /**
     * Schedules {@code task} onto {@code lane} after {@code delayMs} milliseconds.
     * When {@code lane == Lane.UI} and the active {@link MainDispatcher} supports delayed dispatch,
     * Android Looper scheduling is used so Robolectric tests remain deterministic under {@code idleMainLooper}.
     */
    @NonNull
    public ScheduledHandle scheduleDelayed(@NonNull Lane lane, long delayMs, @NonNull Runnable task) {
        if (shutDown) {
            return () -> {};
        }
        long clampedDelay = Math.max(0L, delayMs);
        Runnable safeTask = wrapSafe(task);

        MainDispatcher dispatcher = this.mainDispatcher;
        if (lane == Lane.UI && dispatcher.supportsDelayedDispatch()) {
            if (clampedDelay == 0L) {
                dispatcher.post(safeTask);
            } else {
                dispatcher.postDelayed(safeTask, clampedDelay);
            }
            return () -> dispatcher.removeCallbacks(safeTask);
        }

        if (clampedDelay == 0L) {
            Future<?> immediate = submit(lane, safeTask);
            return () -> {
                if (immediate != null) {
                    immediate.cancel(false);
                }
            };
        }

        ScheduledFuture<?> future = delayExecutor.schedule(() -> execute(lane, safeTask), clampedDelay, TimeUnit.MILLISECONDS);
        return () -> future.cancel(false);
    }

    @NonNull
    public ExecutorService executorFor(@NonNull Lane lane) {
        switch (lane) {
            case COMPUTE:
                return computeExecutor;
            case IO:
                return ioExecutor;
            case INDEX:
                return indexExecutor;
            case NETWORK:
                return networkExecutor;
            case UI:
            default:
                throw new IllegalArgumentException("Lane.UI does not expose a pooled ExecutorService");
        }
    }

    public void shutdown() {
        shutDown = true;
        delayExecutor.shutdownNow();
        ioExecutor.shutdownNow();
        computeExecutor.shutdownNow();
        indexExecutor.shutdownNow();
        networkExecutor.shutdownNow();
    }

    @NonNull
    private Runnable wrapSafe(@NonNull Runnable task) {
        return () -> {
            try {
                task.run();
            } catch (Throwable t) {
                logger.e(TAG, "Uncaught exception on lane task", t);
            }
        };
    }
}
