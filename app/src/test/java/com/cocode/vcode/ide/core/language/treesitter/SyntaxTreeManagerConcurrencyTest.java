package com.cocode.vcode.ide.core.language.treesitter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.core.language.js.JsCstSupport;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.lsp.model.DocumentSymbol;
import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
import com.cocode.vcode.ide.core.lsp.servers.HtmlEmbeddedProjector;
import com.cocode.vcode.ide.core.provider.HtmlDocumentSymbolProvider;
import com.cocode.vcode.ide.core.provider.HtmlFoldingRangeProvider;
import com.cocode.vcode.ide.core.provider.JsDocumentSymbolProvider;
import com.cocode.vcode.ide.core.provider.JsFoldingRangeProvider;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.di.IdeAppGraph;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Validates {@link SyntaxTreeManager} reference-counted {@link CstHandle}/{@link CstLease}
 * lifecycle, single-parse coordination across downstream providers, multi-threaded edit/read
 * race safety, {@link IdeAppGraph} DI wiring, and {@link HtmlEmbeddedProjector} 1:1 semantics.
 */
public class SyntaxTreeManagerConcurrencyTest {

    @Before
    public void setUp() {
        IdeAppGraph.resetForTest();
        SyntaxTreeManager.getInstance().resetMetricsForTest();
    }

    @After
    public void tearDown() {
        IdeAppGraph.resetForTest();
        assertEquals("No CstHandle leaks allowed after teardown", 0, CstHandle.getActiveHandleCount());
    }

    @Test
    public void testRefCountedCstHandleLeaseLifecycleAndCleanup() {
        SyntaxTreeManager manager = SyntaxTreeManager.getInstance();
        String uri = "file:///workspace/lease_lifecycle.js";
        TextSnapshot snapV1 = new TextSnapshot(uri, 1, "javascript", "const alpha = 1;\n");

        CstLease openLease = manager.onDocumentOpened(uri, snapV1);
        assertNotNull(openLease);
        assertEquals(1, CstHandle.getActiveHandleCount());
        assertEquals(2, ((HandleCstLease) openLease).getHandle().refCount());

        // Overlapping reader leases keep the snapshot alive even after close/edit
        CstLease readerLease = manager.acquireLatest(uri);
        assertNotNull(readerLease);
        assertEquals(3, ((HandleCstLease) openLease).getHandle().refCount());

        openLease.close();
        assertTrue(openLease.isClosed());
        assertEquals(2, ((HandleCstLease) readerLease).getHandle().refCount());

        // Closing the document releases the slot reference, but readerLease keeps refCount == 1
        manager.onDocumentClosed(uri);
        assertFalse(manager.hasDocument(uri));
        assertFalse(((HandleCstLease) readerLease).getHandle().isDisposed());
        assertEquals(1, ((HandleCstLease) readerLease).getHandle().refCount());
        assertEquals(1, CstHandle.getActiveHandleCount());

        // Closing the final reader drops refCount to 0 and disposes native/JVM resources
        readerLease.close();
        assertTrue(readerLease.isClosed());
        assertTrue(((HandleCstLease) readerLease).getHandle().isDisposed());
        assertEquals(0, ((HandleCstLease) readerLease).getHandle().refCount());
        assertEquals(0, CstHandle.getActiveHandleCount());
    }

    @Test
    public void testSingleParsePerEditAcrossDownstreamConsumers() {
        SyntaxTreeManager manager = SyntaxTreeManager.getInstance();
        LanguageServiceFacade facade = LanguageServiceFacade.getInstance();
        manager.resetMetricsForTest();

        String jsUri = "file:///workspace/single_parse.js";
        String jsSource = "class Account {\n"
                + "  deposit(amount) {\n"
                + "    return amount;\n"
                + "  }\n"
                + "}\n"
                + "function ping() {\n"
                + "  return 1;\n"
                + "}\n";
        TextSnapshot jsSnap = new TextSnapshot(jsUri, 1, "javascript", jsSource);

        try (CstLease first = facade.acquireCstLease(jsUri, jsSnap, null)) {
            assertNotNull(first);
            long parsesAfterFirst = manager.getTotalParseCount();
            assertEquals("First acquisition triggers exactly one parse", 1L, parsesAfterFirst);

            // Repeated leases, symbol extraction, folding, diagnostics reuse the same CstHandle
            try (CstLease second = facade.acquireCstLease(jsUri, jsSnap, null)) {
                assertNotNull(second);
                assertEquals(first.handleId(), second.handleId());
                assertSame(JsCstSupport.tree(first), JsCstSupport.tree(second));
            }

            List<DocumentSymbol> symbols = new JsDocumentSymbolProvider().provideDocumentSymbols(jsSnap, null);
            assertNotNull(symbols);
            assertFalse(symbols.isEmpty());

            List<FoldingRange> folds = new JsFoldingRangeProvider().provideFoldingRanges(jsSnap, null);
            assertNotNull(folds);
            assertFalse(folds.isEmpty());

            TreeSitterDiagnosticProvider.getDiagnostics(first, jsSource);
            assertEquals("All JS consumers on version 1 must share the single parse",
                    parsesAfterFirst, manager.getTotalParseCount());
        }

        // Edit version 2 triggers exactly 1 new parse shared across consumers
        String jsSourceV2 = jsSource + "function pong() { return 2; }\n";
        TextSnapshot jsSnapV2 = new TextSnapshot(jsUri, 2, "javascript", jsSourceV2);
        try (CstLease v2Lease = facade.acquireCstLease(jsUri, jsSnapV2, null)) {
            assertNotNull(v2Lease);
            assertEquals(2L, manager.getTotalParseCount());
            new JsDocumentSymbolProvider().provideDocumentSymbols(jsSnapV2, null);
            new JsFoldingRangeProvider().provideFoldingRanges(jsSnapV2, null);
            assertEquals(2L, manager.getTotalParseCount());
        }

        // Same version with mismatched DocStore vs Content version numbers shares identical text CST
        TextSnapshot contentVersionSnap = new TextSnapshot(jsUri, 99, "javascript", jsSourceV2);
        try (CstLease sharedLease = facade.acquireCstLease(jsUri, contentVersionSnap, null)) {
            assertNotNull(sharedLease);
            assertEquals("Identical text must reuse existing CST even across separate version counters",
                    2L, manager.getTotalParseCount());
        }

        // HTML host + embedded consumers share one parse per HTML edit
        String htmlUri = "file:///workspace/single_parse.html";
        String htmlSource = "<html>\n<style>.btn { color: red; }</style>\n<body>\n<div>hi</div>\n</body>\n<script>function init(){}</script>\n</html>\n";
        TextSnapshot htmlSnap = new TextSnapshot(htmlUri, 1, "html", htmlSource);
        try (CstLease htmlLease = facade.acquireCstLease(htmlUri, htmlSnap, null)) {
            assertNotNull(htmlLease);
            assertEquals(3L, manager.getTotalParseCount());
            List<DocumentSymbol> htmlSyms = new HtmlDocumentSymbolProvider().provideDocumentSymbols(htmlSnap, null);
            List<FoldingRange> htmlFolds = new HtmlFoldingRangeProvider().provideFoldingRanges(htmlSnap, null);
            assertNotNull(htmlSyms);
            assertNotNull(htmlFolds);
            assertEquals("HTML outline + folding must not trigger extra parses", 3L, manager.getTotalParseCount());
        }

        facade.didClose(jsUri);
        facade.didClose(htmlUri);
        assertEquals(0, CstHandle.getActiveHandleCount());
    }

    @Test
    public void testMultiThreadConcurrentEditsReadersAndCloseStressTest() throws InterruptedException {
        final SyntaxTreeManager manager = SyntaxTreeManager.getInstance();
        final String uri = "file:///workspace/stress_race.js";
        final int threads = 8;
        final int iterations = 200;

        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch startGate = new CountDownLatch(1);
        CountDownLatch finishGate = new CountDownLatch(threads);
        AtomicBoolean failed = new AtomicBoolean(false);

        manager.onDocumentOpened(uri, new TextSnapshot(uri, 1, "javascript", "const base = 0;\n")).close();

        for (int t = 0; t < threads; t++) {
            final int workerId = t;
            pool.execute(() -> {
                try {
                    startGate.await();
                    for (int i = 0; i < iterations; i++) {
                        int ver = i + 2;
                        if (workerId == 0) {
                            String code = "const base = " + i + ";\nfunction fn" + (i % 5) + "() { return " + i + "; }\n";
                            try (CstLease l = manager.onDocumentChanged(
                                    uri, new TextSnapshot(uri, ver, "javascript", code),
                                    (DocumentStore.EditDiff) null)) {
                                if (l != null) {
                                    l.nativeTreePtr();
                                }
                            }
                        } else if (workerId == 1 && i % 40 == 39) {
                            manager.onDocumentClosed(uri);
                        } else {
                            try (CstLease read = manager.acquireLatest(uri)) {
                                if (read != null && !read.isClosed()) {
                                    JsSyntaxTree tree = JsCstSupport.tree(read);
                                    if (tree != null) {
                                        assertTrue(tree.nodeCount >= 1);
                                    }
                                    read.embeddedTrees();
                                }
                            }
                        }
                    }
                } catch (Throwable err) {
                    failed.set(true);
                } finally {
                    finishGate.countDown();
                }
            });
        }

        startGate.countDown();
        assertTrue("Concurrent stress workers timed out", finishGate.await(15, TimeUnit.SECONDS));
        pool.shutdownNow();
        assertFalse("Concurrent edits/reads/closes must not fail or throw", failed.get());

        manager.onDocumentClosed(uri);
        assertEquals("Active CstHandle count must return to 0 after closing", 0, CstHandle.getActiveHandleCount());
    }

    @Test
    public void testHtmlEmbeddedProjectorMultiScriptBoundaryAndOneToOneCoordinates() {
        String html = "<script>let a=1</script><script>let b=a</script>";
        List<HtmlEmbeddedProjector.EmbeddedRegion> regions = HtmlEmbeddedProjector.findEmbeddedRegions(html);
        assertEquals(2, regions.size());
        assertFalse(regions.get(0).isModule);
        assertFalse(regions.get(1).isModule);

        String projected = HtmlEmbeddedProjector.projectVirtualText(html, regions, HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS);
        assertNotNull(projected);
        assertEquals("1:1 length invariant must hold", html.length(), projected.length());

        // ';' must be placed right at first region's endOffset (pointing to '<' of </script>)
        int firstEnd = regions.get(0).endOffset;
        assertEquals(';', projected.charAt(firstEnd));
        assertEquals("let a=1", projected.substring(regions.get(0).startOffset, regions.get(0).endOffset));
        assertEquals("let b=a", projected.substring(regions.get(1).startOffset, regions.get(1).endOffset));
        assertTrue(projected.contains("let a=1;"));

        // Module scripts preserve module isolation
        String moduleHtml = "<script type=\"module\">export const x = 1;</script><script>let y = 2;</script>";
        List<HtmlEmbeddedProjector.EmbeddedRegion> modRegions = HtmlEmbeddedProjector.findEmbeddedRegions(moduleHtml);
        assertEquals(2, modRegions.size());
        assertTrue(modRegions.get(0).isModule);
        assertFalse(modRegions.get(1).isModule);
    }

    @Test
    public void testIdeAppGraphWiresSyntaxTreeManager() {
        File tempDir = new File(System.getProperty("java.io.tmpdir", "."), "vcode-phase3-graph-test");
        IdeAppGraph graph = IdeAppGraph.createForTest(tempDir);
        IdeAppGraph.install(graph);

        assertNotNull(graph.getSyntaxTreeManager());
        assertSame(graph.getSyntaxTreeManager(), SyntaxTreeManager.getInstance());
        assertNotNull(graph.getLanguageServiceFacade());

        String uri = "file:///workspace/graph_wired.js";
        TextSnapshot snap = new TextSnapshot(uri, 1, "javascript", "const wired = true;\n");
        try (CstLease lease = graph.getLanguageServiceFacade().acquireCstLease(uri, snap, null)) {
            assertNotNull(lease);
            assertEquals(1L, graph.getSyntaxTreeManager().getTotalParseCount());
        }
        graph.getLanguageServiceFacade().didClose(uri);
    }

    @Test
    public void testHtmlEmbeddedSubTreeAndParserCleanupOnShutdown() {
        SyntaxTreeManager manager = new SyntaxTreeManager();
        String htmlUri = "file:///workspace/embedded_teardown.html";
        String html = "<html><head><style>.btn{color:red}</style></head><body><script>const n = 1;</script></body></html>";
        TextSnapshot htmlSnap = new TextSnapshot(htmlUri, 1, "html", html);

        List<EmbeddedSubTree> capturedEmbedded;
        CstHandle handle;
        try (CstLease lease = manager.onDocumentOpened(htmlUri, htmlSnap)) {
            assertNotNull(lease);
            handle = ((HandleCstLease) lease).getHandle();
            capturedEmbedded = lease.embeddedTrees();
            assertEquals(1, CstHandle.getActiveHandleCount());
            for (EmbeddedSubTree sub : capturedEmbedded) {
                assertFalse(sub.isDisposed());
            }
        }

        // Handle remains alive in slot until closed; closing/shutting down disposes handle & embedded sub-trees
        assertFalse(handle.isDisposed());
        manager.onDocumentClosed(htmlUri);
        assertTrue(handle.isDisposed());
        for (EmbeddedSubTree sub : capturedEmbedded) {
            assertTrue("EmbeddedSubTree must dispose when host CstHandle reaches refCount 0", sub.isDisposed());
        }
        manager.shutdown();
        assertEquals(0, manager.getTrackedParserCountForTest());
        assertEquals(0, CstHandle.getActiveHandleCount());
        if (NativeTreeSitterBridge.isAvailable()) {
            assertEquals(0, NativeTreeSitterBridge.nativeGetActiveTreeCount());
        }
    }
}
