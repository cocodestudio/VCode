package com.cocode.vcode.ide.core.platform.concurrency;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.platform.IdeLogger;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Pure-JVM tests for {@link IdeScheduler} daemon lane discipline and {@link DebouncedJob}
 * key coalescing / cancellation.
 */
public class IdeSchedulerAndDebouncedJobTest {

    private IdeScheduler scheduler;

    @Before
    public void setUp() {
        scheduler = new IdeScheduler(IdeLogger.NO_OP, IdeScheduler.createInlineMainDispatcher());
    }

    @After
    public void tearDown() {
        scheduler.shutdown();
    }

    @Test
    public void allBackgroundLanes_useNamedDaemonThreads() throws Exception {
        IdeScheduler.Lane[] backgroundLanes = {
                IdeScheduler.Lane.COMPUTE,
                IdeScheduler.Lane.IO,
                IdeScheduler.Lane.INDEX,
                IdeScheduler.Lane.NETWORK
        };

        Map<IdeScheduler.Lane, Boolean> daemonFlags = new EnumMap<>(IdeScheduler.Lane.class);
        Map<IdeScheduler.Lane, String> threadNames = new EnumMap<>(IdeScheduler.Lane.class);
        CountDownLatch latch = new CountDownLatch(backgroundLanes.length);

        for (IdeScheduler.Lane lane : backgroundLanes) {
            scheduler.execute(lane, () -> {
                Thread current = Thread.currentThread();
                synchronized (daemonFlags) {
                    daemonFlags.put(lane, current.isDaemon());
                    threadNames.put(lane, current.getName());
                }
                latch.countDown();
            });
        }

        assertTrue("All lane tasks must finish promptly", latch.await(3, TimeUnit.SECONDS));
        for (IdeScheduler.Lane lane : backgroundLanes) {
            assertEquals("Lane " + lane + " thread must be daemon", Boolean.TRUE, daemonFlags.get(lane));
            assertNotNull(threadNames.get(lane));
        }
    }

    @Test
    public void newDaemonThread_marksDaemonTrueAndLogsUncaughtExceptions() throws Exception {
        AtomicReference<String> capturedTag = new AtomicReference<>();
        AtomicReference<Throwable> capturedError = new AtomicReference<>();
        CountDownLatch logged = new CountDownLatch(1);

        IdeLogger probe = new IdeLogger() {
            @Override
            public void d(String tag, String message) {
            }

            @Override
            public void i(String tag, String message) {
            }

            @Override
            public void w(String tag, String message, Throwable throwable) {
            }

            @Override
            public void e(String tag, String message, Throwable throwable) {
                capturedTag.set(tag);
                capturedError.set(throwable);
                logged.countDown();
            }
        };

        Thread t = IdeScheduler.newDaemonThread("vcode-test-daemon", () -> {
            throw new IllegalStateException("boom");
        }, probe);

        assertTrue("Thread created by IdeScheduler.newDaemonThread must be daemon", t.isDaemon());
        t.start();
        assertTrue(logged.await(2, TimeUnit.SECONDS));
        assertNotNull(capturedTag.get());
        assertNotNull(capturedError.get());
    }

    @Test
    public void debouncedJob_supersedesPriorKeyAndCancelsPriorToken() throws Exception {
        DebouncedJob<String> job = new DebouncedJob<>(scheduler, IdeScheduler.Lane.COMPUTE);
        AtomicInteger executed = new AtomicInteger(0);
        AtomicReference<String> winningPayload = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);

        CancellationToken t1 = job.schedule("doc://a.js", 60L, token -> {
            executed.incrementAndGet();
            winningPayload.set("first");
        });
        CancellationToken t2 = job.schedule("doc://a.js", 40L, token -> {
            executed.incrementAndGet();
            winningPayload.set("second");
            done.countDown();
        });

        assertTrue("Prior token must cancel on supersede", t1.isCancelled());
        assertFalse("Latest token must remain active", t2.isCancelled());
        assertTrue("Winning debounced task must execute", done.await(2, TimeUnit.SECONDS));
        Thread.sleep(60L);
        assertEquals(1, executed.get());
        assertEquals("second", winningPayload.get());
    }

    @Test
    public void debouncedJob_cancelAllAbortsPendingKeys() throws Exception {
        DebouncedJob<String> job = new DebouncedJob<>(scheduler, IdeScheduler.Lane.IO);
        AtomicInteger runs = new AtomicInteger(0);

        CancellationToken t1 = job.schedule("k1", 80L, runs::incrementAndGet);
        CancellationToken t2 = job.schedule("k2", 80L, runs::incrementAndGet);
        job.cancelAll();

        assertTrue(t1.isCancelled());
        assertTrue(t2.isCancelled());
        assertFalse(job.hasPending("k1"));
        assertFalse(job.hasPending("k2"));
        Thread.sleep(120L);
        assertEquals(0, runs.get());
    }

    @Test
    public void indexLane_executesTasksStrictlySequentiallyOnSingleDaemonThread() throws Exception {
        final int taskCount = 12;
        AtomicInteger activeWorkers = new AtomicInteger(0);
        AtomicInteger maxConcurrent = new AtomicInteger(0);
        List<Integer> completionOrder = new ArrayList<>();
        Set<Thread> workerThreads = new HashSet<>();
        CountDownLatch allDone = new CountDownLatch(taskCount);

        for (int i = 0; i < taskCount; i++) {
            final int id = i;
            scheduler.execute(IdeScheduler.Lane.INDEX, () -> {
                int now = activeWorkers.incrementAndGet();
                maxConcurrent.accumulateAndGet(now, Math::max);
                Thread current = Thread.currentThread();
                synchronized (workerThreads) {
                    workerThreads.add(current);
                }
                assertTrue("Lane.INDEX worker must be daemon", current.isDaemon());
                assertEquals("vcode-index", current.getName());
                try {
                    Thread.sleep(5L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    synchronized (completionOrder) {
                        completionOrder.add(id);
                    }
                    activeWorkers.decrementAndGet();
                    allDone.countDown();
                }
            });
        }

        assertTrue("All INDEX lane tasks must complete", allDone.await(5, TimeUnit.SECONDS));
        assertEquals("Lane.INDEX must never run >1 writer concurrently", 1, maxConcurrent.get());
        assertEquals("Lane.INDEX must reuse one single daemon thread", 1, workerThreads.size());
        for (int i = 0; i < taskCount; i++) {
            assertEquals("Lane.INDEX must preserve FIFO order", Integer.valueOf(i), completionOrder.get(i));
        }
    }

    @Test
    public void debouncedJob_onDelayedMainDispatcher_cancelsAndRemovesHandlerCallbacks() {
        List<Runnable> postedQueue = new ArrayList<>();
        List<Runnable> removedRunnables = new ArrayList<>();

        IdeScheduler uiScheduler = new IdeScheduler(IdeLogger.NO_OP, new IdeScheduler.MainDispatcher() {
            @Override
            public boolean isMainThread() {
                return true;
            }

            @Override
            public void post(@NonNull Runnable task) {
                postedQueue.add(task);
            }

            @Override
            public boolean supportsDelayedDispatch() {
                return true;
            }

            @Override
            public void postDelayed(@NonNull Runnable task, long delayMillis) {
                postedQueue.add(task);
            }

            @Override
            public void removeCallbacks(@NonNull Runnable task) {
                postedQueue.remove(task);
                removedRunnables.add(task);
            }
        });

        try {
            DebouncedJob<String> uiJob = new DebouncedJob<>(uiScheduler, IdeScheduler.Lane.UI);
            AtomicInteger executions = new AtomicInteger(0);

            uiJob.schedule("key-a", 100L, executions::incrementAndGet);
            assertEquals(1, postedQueue.size());
            Runnable firstCallback = postedQueue.get(0);

            // Superseding key-a must invoke MainDispatcher.removeCallbacks(firstCallback)
            uiJob.schedule("key-a", 100L, executions::incrementAndGet);
            assertEquals(1, postedQueue.size());
            assertTrue("Superseded callback must be removed from UI queue", removedRunnables.contains(firstCallback));

            // cancelAll must clear any remaining pending UI callback
            Runnable secondCallback = postedQueue.get(0);
            uiJob.cancelAll();
            assertEquals(0, postedQueue.size());
            assertTrue("cancelAll must remove pending UI callback", removedRunnables.contains(secondCallback));
            assertEquals(0, executions.get());
        } finally {
            uiScheduler.shutdown();
        }
    }
}
