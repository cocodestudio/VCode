package com.cocode.vcode.ide.core.service;

import com.cocode.vcode.ide.core.language.api.LanguageDescriptor;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.language.js.CompletionRequestContext;
import com.cocode.vcode.ide.core.language.js.JsDocumentAnalysis;
import com.cocode.vcode.ide.core.language.js.completion.JsSemanticModelBuilder;
import com.cocode.vcode.ide.core.language.treesitter.SyntaxTreeManager;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.CompletionItemKind;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.platform.IdeLogger;
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Verifies post-publication immutability of {@link JsDocumentAnalysis} snapshots
 * and stale-version result suppression in {@link CompletionCoordinator}.
 */
public class CompletionCoordinatorAndAnalysisImmutabilityTest {

    private IdeScheduler schedulerBackend;
    private LanguageHub hub;

    @Before
    public void setUp() {
        JsSemanticModelBuilder.clearAnalysisCache();
        hub = LanguageHub.getInstance();
        hub.reset();
        schedulerBackend = new IdeScheduler(IdeLogger.NO_OP, new IdeScheduler.MainDispatcher() {
            @Override
            public boolean isMainThread() {
                return true;
            }

            @Override
            public void post(Runnable task) {
                task.run();
            }
        });
    }

    @After
    public void tearDown() {
        if (hub != null) {
            hub.reset();
        }
        if (schedulerBackend != null) {
            schedulerBackend.shutdown();
        }
        JsSemanticModelBuilder.clearAnalysisCache();
    }

    @Test
    public void jsDocumentAnalysisIsImmutableAfterPublication() {
        String source = "const greeting = 'hello';\nconst cfg = { port: 8080, host: 'localhost' };\n";
        CompletionRequestContext ctx = new CompletionRequestContext.Builder()
                .normalizedUri("file:///workspace/app.js")
                .docVersion(1)
                .currentFile(new File("/workspace/app.js"))
                .build();

        JsSemanticModelBuilder builder = new JsSemanticModelBuilder();
        JsDocumentAnalysis analysis = builder.ensureDocumentIndexed(
                source,
                ctx,
                ctx.getCurrentFile(),
                false,
                Collections.singletonList(new CompletionItem("btn", "btn", "DOM", CompletionItem.Type.VALUE, 0)),
                Collections.singletonList(new CompletionItem("appRoot", "appRoot", "ID", CompletionItem.Type.VALUE, 0)),
                Collections.singletonList(new CompletionItem("card", "card", "Class", CompletionItem.Type.VALUE, 0)),
                Collections.emptyList(),
                ignored -> null
        );

        assertTrue("Published analysis must be marked frozen", analysis.isFrozen());
        JsDocumentAnalysis cached = builder.ensureDocumentIndexed(
                source, ctx, ctx.getCurrentFile(), false,
                Collections.emptyList(), Collections.emptyList(), Collections.emptyList(),
                Collections.emptyList(), ignored -> null);
        assertSame("Cache hit must return same frozen snapshot", analysis, cached);

        assertUnsupported(() -> analysis.getVarTypeMap().put("hacked", "@STRING"));
        assertUnsupported(() -> analysis.getBufferObjectShapes().put("hacked", Collections.singletonList("x")));
        List<String> cfgShape = analysis.getBufferObjectShape("cfg");
        assertNotNull(cfgShape);
        assertUnsupported(() -> cfgShape.add("extra"));
        assertUnsupported(() -> analysis.getBufferDeclarations().put("extra",
                new CompletionItem("extra", "extra", "Variable", CompletionItem.Type.VALUE, 0)));
        assertUnsupported(() -> analysis.getScopedHtmlSymbols().clear());
        assertUnsupported(() -> analysis.getScopedHtmlIds().clear());
        assertUnsupported(() -> analysis.getScopedHtmlClasses().clear());
        assertUnsupported(() -> analysis.getGenericSymbols().add(
                new CompletionItem("x", "x", "Word", CompletionItem.Type.VALUE, 0)));
    }

    @Test
    public void completionCoordinatorSuppressesStaleVersionDelivery() throws InterruptedException {
        String uri = "file:///workspace/coordinator_test.js";
        DocumentStore store = new DocumentStore();
        Scheduler scheduler = new Scheduler(schedulerBackend);
        DocumentSyncCoordinator docSync = new DocumentSyncCoordinator(
                store, scheduler, hub, SyntaxTreeManager.getInstance());
        CompletionCoordinator coordinator = new CompletionCoordinator(scheduler, hub, docSync);

        hub.registerDescriptor(LanguageDescriptor.builder("customlang").addExtension("cl").build());
        CountDownLatch providerFinished = new CountDownLatch(1);
        hub.registerCompletionProvider("customlang", (snapshot, position, token) -> {
            if (snapshot.getVersion() == 1) {
                // Advance document version while v1 completion is still computing.
                store.openDocument(uri, "customlang", 2, "const v = 2;");
            }
            providerFinished.countDown();
            return Collections.singletonList(
                    new CompletionItem("res_v" + snapshot.getVersion(), "res_v" + snapshot.getVersion(),
                            CompletionItemKind.VARIABLE, "test"));
        });

        store.openDocument(uri, "customlang", 1, "const v = 1;");
        AtomicInteger staleCallbacks = new AtomicInteger(0);
        coordinator.requestCompletion(uri, new LspPosition(0, 1), null, new Callback<List<CompletionItem>>() {
            @Override
            public void onResult(List<CompletionItem> result) {
                staleCallbacks.incrementAndGet();
            }
        });

        assertTrue("Provider should finish within timeout", providerFinished.await(3, TimeUnit.SECONDS));
        Thread.sleep(80);
        assertEquals("Stale version 1 completion result must be suppressed", 0, staleCallbacks.get());

        // Request on current version 2 should deliver normally.
        CountDownLatch v2Done = new CountDownLatch(1);
        AtomicReference<List<CompletionItem>> v2Items = new AtomicReference<>();
        coordinator.requestCompletion(uri, new LspPosition(0, 1), null, new Callback<List<CompletionItem>>() {
            @Override
            public void onResult(List<CompletionItem> result) {
                v2Items.set(result);
                v2Done.countDown();
            }
        });

        assertTrue("Version 2 callback should fire", v2Done.await(3, TimeUnit.SECONDS));
        assertNotNull(v2Items.get());
        assertEquals(1, v2Items.get().size());
        assertEquals("res_v2", v2Items.get().get(0).label);
    }

    private static void assertUnsupported(Runnable mutator) {
        try {
            mutator.run();
            fail("Expected UnsupportedOperationException when mutating sealed analysis");
        } catch (UnsupportedOperationException expected) {
            // Expected for immutable snapshot collections.
        }
    }
}
