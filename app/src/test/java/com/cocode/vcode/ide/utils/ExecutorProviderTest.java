package com.cocode.vcode.ide.utils;

import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying worker thread execution and exception handling discipline in {@link ExecutorProvider}.
 */
public class ExecutorProviderTest {

    @Test
    public void testWorkerPoolsExecuteTasks() throws InterruptedException {
        CountDownLatch latch = new CountDownLatch(5);
        AtomicBoolean cpuRun = new AtomicBoolean(false);
        AtomicBoolean ioRun = new AtomicBoolean(false);
        AtomicBoolean diagRun = new AtomicBoolean(false);
        AtomicBoolean pkgRun = new AtomicBoolean(false);
        AtomicBoolean extRun = new AtomicBoolean(false);

        ExecutorProvider provider = ExecutorProvider.getInstance();
        provider.runOnCpu(() -> {
            cpuRun.set(true);
            latch.countDown();
        });
        provider.runOnIo(() -> {
            ioRun.set(true);
            latch.countDown();
        });
        provider.runOnDiagnostic(() -> {
            diagRun.set(true);
            latch.countDown();
        });
        provider.runOnPackage(() -> {
            pkgRun.set(true);
            latch.countDown();
        });
        provider.runOnExtension(() -> {
            extRun.set(true);
            latch.countDown();
        });

        assertTrue("All worker threads should execute scheduled tasks", latch.await(3, TimeUnit.SECONDS));
        assertTrue(cpuRun.get());
        assertTrue(ioRun.get());
        assertTrue(diagRun.get());
        assertTrue(pkgRun.get());
        assertTrue(extRun.get());
    }

    @Test
    public void testUncaughtWorkerExceptionDoesNotTerminatePool() throws InterruptedException {
        ExecutorProvider provider = ExecutorProvider.getInstance();
        CountDownLatch exceptionLatch = new CountDownLatch(1);
        CountDownLatch nextTaskLatch = new CountDownLatch(1);
        AtomicBoolean nextTaskExecuted = new AtomicBoolean(false);

        // Submit a failing task
        provider.runOnCpu(() -> {
            exceptionLatch.countDown();
            throw new RuntimeException("Simulated worker task failure for audit test");
        });

        assertTrue("Failing task should run", exceptionLatch.await(2, TimeUnit.SECONDS));

        // Submit a subsequent task to verify pool remains healthy
        provider.runOnCpu(() -> {
            nextTaskExecuted.set(true);
            nextTaskLatch.countDown();
        });

        assertTrue("Pool must remain healthy and process subsequent tasks after exception",
                nextTaskLatch.await(2, TimeUnit.SECONDS));
        assertTrue(nextTaskExecuted.get());
    }
}
