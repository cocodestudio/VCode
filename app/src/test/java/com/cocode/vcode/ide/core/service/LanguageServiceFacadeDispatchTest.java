package com.cocode.vcode.ide.core.service;

import android.os.Looper;

import com.cocode.vcode.ide.core.extension.LanguageExtensionRegistry;
import com.cocode.vcode.ide.core.extension.LanguageModule;
import com.cocode.vcode.ide.core.extension.LanguageServiceProviderRegistry;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.CompletionItemKind;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying asynchronous thread routing, cooperative cancellation token enforcement,
 * and dispatch latencies in {@link LanguageServiceFacade} and {@link Scheduler}.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30)
public class LanguageServiceFacadeDispatchTest {

    private LanguageServiceFacade facade;
    private DocumentStore documentStore;
    private static final String TEST_URI = "file:///workspace/src/test_dispatch.js";

    @Before
    public void setUp() {
        documentStore = DocumentStore.getInstance();
        documentStore.clear();
        facade = LanguageServiceFacade.getInstance();

        // Register a mock module for custom test assertions
        LanguageExtensionRegistry.getInstance().registerModule(new LanguageModule() {
            @Override
            public String getLanguageId() {
                return "testlang";
            }

            @Override
            public List<String> getFileExtensions() {
                return Collections.singletonList("testlang");
            }

            @Override
            public void registerProviders(LanguageServiceProviderRegistry registry) {
                registry.registerCompletionProvider("testlang", (snapshot, position, token) -> {
                    if (token != null && token.isCancelled()) return Collections.emptyList();
                    List<CompletionItem> items = new ArrayList<>();
                    items.add(new CompletionItem("testSymbol", "testSymbol()", CompletionItemKind.FUNCTION, "test symbol"));
                    return items;
                });

                registry.registerDiagnosticProvider("testlang", (snapshot, token) -> {
                    if (token != null && token.isCancelled()) return Collections.emptyList();
                    List<Diagnostic> diags = new ArrayList<>();
                    diags.add(new Diagnostic(
                            new LspRange(new LspPosition(0, 0), new LspPosition(0, 4)),
                            DiagnosticSeverity.WARNING,
                            "TEST_WARN",
                            "testlang",
                            "Sample warning"
                    ));
                    return diags;
                });
            }
        });
    }

    @After
    public void tearDown() {
        if (facade != null) {
            facade.shutdown();
        }
    }

    @Test
    public void testCompletionDeliveredOnMainThread() throws InterruptedException {
        facade.didOpen(TEST_URI, "testlang", 1, "test content");

        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<List<CompletionItem>> received = new AtomicReference<>();
        AtomicBoolean deliveredOnMain = new AtomicBoolean(false);

        facade.requestCompletion(TEST_URI, new LspPosition(0, 4), null, new Callback<List<CompletionItem>>() {
            @Override
            public void onResult(List<CompletionItem> result) {
                deliveredOnMain.set(Looper.myLooper() == Looper.getMainLooper());
                received.set(result);
                latch.countDown();
            }
        });

        // Drain background threads and idle Robolectric main looper
        long deadline = System.currentTimeMillis() + 5000;
        while (latch.getCount() > 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
            ShadowLooper.idleMainLooper();
        }
        assertTrue("Callback must be invoked within 5 seconds", latch.getCount() == 0);

        assertTrue("Callback must be delivered on Android Main (UI) thread", deliveredOnMain.get());
        assertNotNull(received.get());
        assertEquals(1, received.get().size());
        assertEquals("testSymbol", received.get().get(0).label);
    }

    @Test
    public void testDiagnosticsDeliveredOnMainThread() throws InterruptedException {
        facade.didOpen(TEST_URI, "testlang", 1, "test content");

        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<List<Diagnostic>> received = new AtomicReference<>();
        AtomicBoolean deliveredOnMain = new AtomicBoolean(false);

        facade.requestDiagnostics(TEST_URI, null, new Callback<List<Diagnostic>>() {
            @Override
            public void onResult(List<Diagnostic> result) {
                deliveredOnMain.set(Looper.myLooper() == Looper.getMainLooper());
                received.set(result);
                latch.countDown();
            }
        });

        long deadlineDiag = System.currentTimeMillis() + 5000;
        while (latch.getCount() > 0 && System.currentTimeMillis() < deadlineDiag) {
            Thread.sleep(20);
            ShadowLooper.idleMainLooper();
        }
        assertTrue("Diagnostic callback must be invoked within 5 seconds", latch.getCount() == 0);

        assertTrue("Diagnostics must be delivered on Android Main thread", deliveredOnMain.get());
        assertNotNull(received.get());
        assertEquals(1, received.get().size());
        assertEquals("Sample warning", received.get().get(0).message);
    }

    @Test
    public void testCancellationTokenAbortsCallback() throws InterruptedException {
        facade.didOpen(TEST_URI, "testlang", 1, "test content");

        CancellationToken token = new CancellationToken();
        // Immediately cancel the token
        token.cancel();

        AtomicBoolean callbackCalled = new AtomicBoolean(false);

        facade.requestCompletion(TEST_URI, new LspPosition(0, 4), token, new Callback<List<CompletionItem>>() {
            @Override
            public void onResult(List<CompletionItem> result) {
                callbackCalled.set(true);
            }
        });

        ShadowLooper.idleMainLooper();
        Thread.sleep(100);

        assertFalse("Cancelled token must immediately abort callback invocation", callbackCalled.get());
    }

    @Test
    public void testSchedulerDebounceSupersedesPriorTasks() {
        Scheduler scheduler = Scheduler.getInstance();
        AtomicBoolean firstExecuted = new AtomicBoolean(false);
        AtomicBoolean secondExecuted = new AtomicBoolean(false);

        scheduler.scheduleDebounced("testKey", () -> firstExecuted.set(true), 100);
        // Immediately schedule a second task with the same key
        scheduler.scheduleDebounced("testKey", () -> secondExecuted.set(true), 100);

        // Advance shadow looper by 150 ms
        ShadowLooper.idleMainLooper(150, TimeUnit.MILLISECONDS);

        assertFalse("Superseded task must not execute", firstExecuted.get());
        assertTrue("Newest debounced task must execute", secondExecuted.get());
    }
}
