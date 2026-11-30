package com.cocode.vcode.ide.core.lsp.index;

import com.cocode.vcode.ide.core.autocomplete.SymbolScope;

import com.cocode.vcode.ide.core.lsp.model.CompletionItem;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.io.FileWriter;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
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
import static org.junit.Assert.assertNotNull;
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
        indexService = WorkspaceIndexService.getInstance();
        indexService.clear();
        executor = Executors.newFixedThreadPool(12);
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

    @Test
    public void testConcurrentPrefixQueriesDoNotBlockOnReadLock() throws InterruptedException {
        assertNotNull("WorkspaceIndexService must provide a ReentrantReadWriteLock", indexService.getIndexLock());

        final int readerThreads = 6;
        final int iterationsPerReader = 500;
        final CountDownLatch startLatch = new CountDownLatch(1);
        final CountDownLatch readersLatch = new CountDownLatch(readerThreads);
        final AtomicInteger completedQueries = new AtomicInteger(0);
        final List<Throwable> errors = new CopyOnWriteArrayList<>();

        // Register initial symbols
        List<CompletionItem> items = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            items.add(new CompletionItem("btn_" + i, "btn_" + i, "CSS Class", CompletionItem.Type.CSS_VALUE, 0));
        }
        indexService.registerDependencySymbols("ui-pkg", items, items);

        for (int r = 0; r < readerThreads; r++) {
            executor.submit(() -> {
                try {
                    startLatch.await();
                    for (int i = 0; i < iterationsPerReader; i++) {
                        List<IndexSymbolEntry> results = indexService.queryPrefix(SymbolKey.PREFIX_CSS_CLASS, 20);
                        assertNotNull(results);
                        completedQueries.incrementAndGet();
                    }
                } catch (Throwable t) {
                    errors.add(t);
                } finally {
                    readersLatch.countDown();
                }
            });
        }

        startLatch.countDown();
        boolean finished = readersLatch.await(10, TimeUnit.SECONDS);
        assertTrue("Concurrent readLock queries timed out", finished);
        assertTrue("Unexpected query errors: " + errors, errors.isEmpty());
        assertEquals(readerThreads * iterationsPerReader, completedQueries.get());
    }

    @Test
    public void testConcurrentQueriesWithLiveDocumentSwapsAndDeltaIndexing() throws Exception {
        final File tempRoot = Files.createTempDirectory("vcode-concurrency-test").toFile();
        tempRoot.deleteOnExit();

        final File jsFile = new File(tempRoot, "main.js");
        final File cssFile = new File(tempRoot, "style.css");
        try (FileWriter fw = new FileWriter(jsFile)) {
            fw.write("export function computeAlpha() { return 42; }\nexport function computeBeta() { return 100; }\n");
        }
        try (FileWriter fw = new FileWriter(cssFile)) {
            fw.write(".btn-primary { color: red; }\n#main-header { font-size: 16px; }\n");
        }

        indexService.indexFilesDelta(tempRoot, Arrays.asList(jsFile, cssFile), Collections.emptyList(), null);

        final int readerThreads = 8;
        final int iterationsPerReader = 200;
        final CountDownLatch startLatch = new CountDownLatch(1);
        final CountDownLatch readersLatch = new CountDownLatch(readerThreads);
        final CountDownLatch writersLatch = new CountDownLatch(2);
        final AtomicBoolean stopWriters = new AtomicBoolean(false);
        final AtomicInteger cmeCount = new AtomicInteger(0);
        final List<Throwable> thrownExceptions = new CopyOnWriteArrayList<>();

        // Writer 1: Rapid live document edits & swaps
        executor.submit(() -> {
            try {
                startLatch.await();
                int ver = 1;
                while (!stopWriters.get()) {
                    ver++;
                    String updated = "export function computeAlpha" + ver + "() {}\nexport function computeBeta() {}\n";
                    indexService.updateDocumentSnapshot(jsFile.getAbsolutePath(), updated, "javascript");
                    Thread.sleep(10);
                }
            } catch (ConcurrentModificationException e) {
                cmeCount.incrementAndGet();
                thrownExceptions.add(e);
            } catch (Throwable t) {
                if (!(t instanceof InterruptedException)) {
                    thrownExceptions.add(t);
                }
            } finally {
                writersLatch.countDown();
            }
        });

        // Writer 2: Rapid delta indexing
        executor.submit(() -> {
            try {
                startLatch.await();
                int ver = 1;
                while (!stopWriters.get()) {
                    ver++;
                    indexService.indexFilesDelta(tempRoot, Collections.singletonList(cssFile), Collections.emptyList(), null);
                    Thread.sleep(15);
                }
            } catch (ConcurrentModificationException e) {
                cmeCount.incrementAndGet();
                thrownExceptions.add(e);
            } catch (Throwable t) {
                if (!(t instanceof InterruptedException)) {
                    thrownExceptions.add(t);
                }
            } finally {
                writersLatch.countDown();
            }
        });

        // 8 Readers: Continuously querying prefix under indexLock.readLock
        for (int r = 0; r < readerThreads; r++) {
            final int readerId = r;
            executor.submit(() -> {
                try {
                    startLatch.await();
                    for (int i = 0; i < iterationsPerReader; i++) {
                        String prefix = (readerId % 2 == 0)
                                ? SymbolKey.PREFIX_JS_EXPORT
                                : SymbolKey.PREFIX_CSS_CLASS;
                        List<IndexSymbolEntry> results = indexService.queryPrefix(prefix, 50);
                        assertNotNull(results);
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

        startLatch.countDown();

        boolean readersDone = readersLatch.await(15, TimeUnit.SECONDS);
        assertTrue("Reader threads timed out under concurrent live swaps and delta indexing", readersDone);

        stopWriters.set(true);
        boolean writersDone = writersLatch.await(5, TimeUnit.SECONDS);
        assertTrue("Writer threads timed out", writersDone);

        assertEquals("Expected zero ConcurrentModificationExceptions", 0, cmeCount.get());
        assertTrue("Unexpected exceptions thrown: " + thrownExceptions, thrownExceptions.isEmpty());
    }
}
