package com.cocode.vcode.ide.core.lsp.index;

import com.cocode.vcode.ide.core.autocomplete.SymbolScope;
import com.cocode.vcode.ide.core.lsp.FeatureFlags;
import com.cocode.vcode.ide.core.model.CompletionItem;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Concurrency test verifying thread safety across symbol and autocomplete caches
 * in {@link WorkspaceIndexService} under heavy background mutation and UI query loads.
 */
public class WorkspaceIndexConcurrencyTest {

    private WorkspaceIndexService indexService;
    private ExecutorService executor;

    @Before
    public void setUp() {
        FeatureFlags.P0_SAFETY_FIXES_ENABLED = true;
        indexService = WorkspaceIndexService.getInstance();
        indexService.clear();
        executor = Executors.newFixedThreadPool(8);
    }

    @After
    public void tearDown() {
        if (executor != null) {
            executor.shutdownNow();
        }
        if (indexService != null) {
            indexService.clear();
        }
    }

    @Test
    public void testConcurrentUpdatesAndReadsProduceZeroModificationExceptions() throws InterruptedException {
        final int iterationsPerWorker = 2500;
        final int totalWorkerIterations = iterationsPerWorker * 4; // 10,000 total iterations
        final AtomicInteger cmeCount = new AtomicInteger(0);
        final List<Throwable> thrownExceptions = new CopyOnWriteArrayList<>();
        final AtomicBoolean workersDone = new AtomicBoolean(false);
        final CountDownLatch startLatch = new CountDownLatch(1);
        final CountDownLatch workersLatch = new CountDownLatch(4);
        final CountDownLatch readersLatch = new CountDownLatch(4);

        // Pre-populate initial state
        List<CompletionItem> initialItems = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            initialItems.add(new CompletionItem("initialClass" + i, "initialClass" + i, "CSS Class", CompletionItem.Type.CSS_VALUE, 0));
        }
        indexService.registerDependencySymbols("initialPkg", initialItems, initialItems);

        // 4 Background Workers mutating symbols and member maps
        for (int w = 0; w < 4; w++) {
            final int workerId = w;
            executor.submit(() -> {
                try {
                    startLatch.await();
                    for (int i = 0; i < iterationsPerWorker; i++) {
                        String pkgName = "workerPkg_" + workerId + "_" + (i % 25);
                        List<CompletionItem> items = new ArrayList<>(10);
                        for (int k = 0; k < 10; k++) {
                            items.add(new CompletionItem("method" + k, "method" + k, "Function", CompletionItem.Type.FUNCTION, 0));
                        }

                        indexService.registerDependencySymbols(pkgName, items, items);
                        indexService.putScopedSymbols(SymbolScope.PROJECT, pkgName, items);

                        if (i % 100 == 0) {
                            indexService.unregisterDependencySymbols(pkgName);
                        }
                    }
                } catch (ConcurrentModificationException e) {
                    cmeCount.incrementAndGet();
                    thrownExceptions.add(e);
                } catch (Throwable t) {
                    thrownExceptions.add(t);
                } finally {
                    workersLatch.countDown();
                }
            });
        }

        // 4 UI Reader Threads continuously querying collections and iterating over them
        for (int r = 0; r < 4; r++) {
            final int readerId = r;
            executor.submit(() -> {
                try {
                    startLatch.await();
                    int readIterations = 0;
                    while (!workersDone.get() || readIterations < 500) {
                        readIterations++;

                        List<CompletionItem> cssClasses = indexService.getCssClassItems();
                        for (CompletionItem item : cssClasses) {
                            if (item.getLabel() == null) break;
                        }

                        List<CompletionItem> cssIds = indexService.getCssIdItems();
                        for (CompletionItem item : cssIds) {
                            if (item.getLabel() == null) break;
                        }

                        List<CompletionItem> htmlIds = indexService.getHtmlIdItems();
                        for (CompletionItem item : htmlIds) {
                            if (item.getLabel() == null) break;
                        }

                        String targetClass = "workerPkg_" + (readerId % 4) + "_" + (readIterations % 25);
                        List<CompletionItem> members = indexService.getClassMembers(targetClass);
                        for (CompletionItem item : members) {
                            if (item.getLabel() == null) break;
                        }

                        Set<String> classNames = indexService.getAllClassNames();
                        for (String name : classNames) {
                            if (name == null) break;
                        }
                    }
                } catch (ConcurrentModificationException e) {
                    cmeCount.incrementAndGet();
                    thrownExceptions.add(e);
                } catch (Throwable t) {
                    thrownExceptions.add(t);
                } finally {
                    readersLatch.countDown();
                }
            });
        }

        // Release all threads simultaneously
        startLatch.countDown();

        // Wait for workers to finish all 10,000 mutations
        boolean workersFinished = workersLatch.await(20, TimeUnit.SECONDS);
        assertTrue("Background workers timed out", workersFinished);

        // Signal reader threads to exit and wait for them
        workersDone.set(true);
        boolean readersFinished = readersLatch.await(10, TimeUnit.SECONDS);
        assertTrue("Reader threads timed out", readersFinished);

        assertEquals("Expected 0 ConcurrentModificationException occurrences across " + totalWorkerIterations + " iterations",
                0, cmeCount.get());
        assertTrue("Unexpected exceptions: " + thrownExceptions, thrownExceptions.isEmpty());
    }
}
