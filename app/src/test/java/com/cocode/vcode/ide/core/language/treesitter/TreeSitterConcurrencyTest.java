package com.cocode.vcode.ide.core.language.treesitter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.core.language.ParseResult;
import com.cocode.vcode.ide.core.language.TextSource;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
import com.cocode.vcode.ide.core.provider.JsFoldingRangeProvider;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Validates thread safety, reference-counted lease tracking, and race condition immunity
 * across concurrent Tree-sitter native queries, Java parse results, and AST retirement cycles.
 */
public class TreeSitterConcurrencyTest {

    @Test
    public void testParseResultLifecycleConcurrency() throws InterruptedException {
        int threadCount = 8;
        int iterations = 1000;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);

        for (int round = 0; round < 10; round++) {
            AtomicInteger closeCallCount = new AtomicInteger(0);
            long mockHandle = 0x12345678L;
            JsSyntaxTree initialTree = new JsSyntaxTree(64);

            ParseResult parseResult = new ParseResult(initialTree, mockHandle, false, closeCallCount::incrementAndGet);

            CountDownLatch startLatch = new CountDownLatch(1);
            CountDownLatch doneLatch = new CountDownLatch(threadCount);
            AtomicBoolean errorDetected = new AtomicBoolean(false);

            // Half the threads query the result; the other half attempt to close it
            for (int t = 0; t < threadCount; t++) {
                final int threadId = t;
                executor.execute(() -> {
                    try {
                        startLatch.await();
                        for (int i = 0; i < iterations; i++) {
                            if (threadId % 2 == 0) {
                                synchronized (parseResult) {
                                    if (parseResult.isClosed()) {
                                        assertEquals("Closed ParseResult must return 0L handle", 0L, parseResult.getNativeTreeHandle());
                                    } else {
                                        assertEquals("Active ParseResult must return valid handle", mockHandle, parseResult.getNativeTreeHandle());
                                    }
                                }
                                parseResult.getSyntaxTree(Object.class);
                            } else {
                                if (i == iterations / 2) {
                                    parseResult.close();
                                }
                            }
                        }
                    } catch (Throwable t1) {
                        errorDetected.set(true);
                    } finally {
                        doneLatch.countDown();
                    }
                });
            }

            startLatch.countDown();
            assertTrue("Workers must finish in time", doneLatch.await(5, TimeUnit.SECONDS));
            assertFalse("No thread should throw during concurrent access", errorDetected.get());

            // Ensure finally closed
            parseResult.close();
            assertTrue(parseResult.isClosed());
            assertEquals("0L handle expected on closed ParseResult", 0L, parseResult.getNativeTreeHandle());
            assertEquals("Close hook must execute exactly once regardless of thread races", 1, closeCallCount.get());
        }

        executor.shutdown();
        assertTrue(executor.awaitTermination(3, TimeUnit.SECONDS));
    }

    @Test
    public void testConcurrentReparseAndFoldingProviderQueries() throws InterruptedException {
        LanguageServiceFacade facade = LanguageServiceFacade.getInstance();
        String uri = "file:///workspace/src/concurrency_target.js";
        String codeV1 = "function calculate(a, b) {\n    return a + b;\n}\nclass MathEngine {\n    compute() {\n        return 42;\n    }\n}\n";
        String codeV2 = "function calculate(a, b) {\n    return a * b;\n}\nclass MathEngine {\n    compute() {\n        return 99;\n    }\n    extra() {}\n}\n";

        int workerThreads = 6;
        ExecutorService executor = Executors.newFixedThreadPool(workerThreads);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(workerThreads);
        AtomicBoolean errorDetected = new AtomicBoolean(false);

        JsFoldingRangeProvider provider = new JsFoldingRangeProvider();

        for (int i = 0; i < workerThreads; i++) {
            final int index = i;
            executor.execute(() -> {
                try {
                    startLatch.await();
                    for (int k = 0; k < 200; k++) {
                        String currentCode = (k % 2 == 0) ? codeV1 : codeV2;
                        int version = k + 1;
                        TextSnapshot snapshot = new TextSnapshot(uri, version, "javascript", currentCode);

                        if (index % 2 == 0) {
                            // Writer thread updating parse result
                            ParseResult pr = facade.getOrComputeParseResult(uri, snapshot, null);
                            assertNotNull("ParseResult must not be null", pr);
                        } else {
                            // Reader thread requesting folding ranges concurrently
                            List<FoldingRange> ranges = provider.provideFoldingRanges(snapshot, null);
                            assertNotNull("Folding ranges must return non-null list", ranges);
                        }
                    }
                } catch (Throwable t) {
                    errorDetected.set(true);
                } finally {
                    doneLatch.countDown();
                }
            });
        }

        startLatch.countDown();
        assertTrue("Concurrent reparse and folding workers must complete within timeout",
                doneLatch.await(10, TimeUnit.SECONDS));
        assertFalse("Concurrent reparse and folding queries must not throw or crash", errorDetected.get());

        facade.didClose(uri);
        executor.shutdown();
        assertTrue(executor.awaitTermination(3, TimeUnit.SECONDS));
    }

    @Test
    public void testNativeTreeConcurrencyWhenAvailable() throws InterruptedException {
        if (!NativeTreeSitterBridge.isAvailable()) {
            return;
        }

        long parserPtr = NativeTreeSitterBridge.nativeNewParser(NativeTreeSitterBridge.LANG_JAVASCRIPT);
        assertTrue("Parser handle must be valid", parserPtr != 0L);

        int rounds = 5;
        for (int r = 0; r < rounds; r++) {
            String jsCode = "function sum(x, y) {\n    return x + y;\n}\nclass Calculator {\n    operate(val) {\n        return val * 2;\n    }\n}\n";
            TextSource source = TextSource.from(jsCode);
            long treePtr = NativeTreeSitterBridge.nativeParse(parserPtr, source, 0L);
            assertTrue("Tree handle must be valid", treePtr != 0L);
            assertTrue("Active tree count must reflect allocation", NativeTreeSitterBridge.nativeGetActiveTreeCount() > 0);

            int threadCount = 6;
            ExecutorService executor = Executors.newFixedThreadPool(threadCount);
            CountDownLatch startLatch = new CountDownLatch(1);
            CountDownLatch doneLatch = new CountDownLatch(threadCount);
            AtomicBoolean errorDetected = new AtomicBoolean(false);

            for (int t = 0; t < threadCount; t++) {
                final int threadId = t;
                executor.execute(() -> {
                    try {
                        startLatch.await();
                        for (int i = 0; i < 300; i++) {
                            if (threadId == 0 && i == 150) {
                                // Concurrent deleter thread
                                NativeTreeSitterBridge.nativeDeleteTree(treePtr);
                            } else {
                                // Concurrent reader threads
                                int[] ranges = NativeTreeSitterBridge.nativeGetFoldingRanges(treePtr);
                                assertNotNull(ranges);
                                NativeTreeSitterBridge.nativeGetNodeAtOffset(treePtr, 10);
                                NativeTreeSitterBridge.nativeGetNodeText(treePtr, 0, 8);
                            }
                        }
                    } catch (Throwable th) {
                        errorDetected.set(true);
                    } finally {
                        doneLatch.countDown();
                    }
                });
            }

            startLatch.countDown();
            assertTrue(doneLatch.await(5, TimeUnit.SECONDS));
            assertFalse("Native operations must not fail or throw across concurrent delete", errorDetected.get());

            // Final delete in case thread 0 didn't reach it
            NativeTreeSitterBridge.nativeDeleteTree(treePtr);
            executor.shutdown();
            assertTrue(executor.awaitTermination(3, TimeUnit.SECONDS));
        }

        NativeTreeSitterBridge.nativeDeleteParser(parserPtr);
    }
}
