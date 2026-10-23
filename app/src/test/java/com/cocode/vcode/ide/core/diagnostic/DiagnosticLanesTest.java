package com.cocode.vcode.ide.core.diagnostic;

import android.os.Looper;

import com.cocode.vcode.ide.core.language.js.ParseResult;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.Scheduler;
import com.cocode.vcode.ide.core.vfs.VirtualFile;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying fast (100 ms debounce) and slow (300 ms debounce) diagnostic lanes in {@link Scheduler}
 * and {@link LanguageServiceFacade}.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class DiagnosticLanesTest {

    private Scheduler scheduler;
    private LanguageServiceFacade facade;
    private DocumentStore documentStore;
    private static final String TEST_URI = "file:///workspace/src/test_lanes.js";

    @Before
    public void setUp() {
        scheduler = Scheduler.getInstance();
        scheduler.cancelAll();
        documentStore = DocumentStore.getInstance();
        documentStore.clear();
        facade = LanguageServiceFacade.getInstance();
    }

    @After
    public void tearDown() {
        if (scheduler != null) {
            scheduler.cancelAll();
        }
    }

    @Test
    public void testFastLaneReportsSyntaxErrorWithin120ms() throws InterruptedException {
        String invalidJs = "const = 123;";
        documentStore.openDocument(TEST_URI, "javascript", 1, invalidJs);

        AtomicBoolean fastLaneExecuted = new AtomicBoolean(false);
        AtomicReference<List<Diagnostic>> reportedDiagnostics = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);

        // Schedule fast diagnostics (100 ms debounce)
        CancellationToken token = scheduler.scheduleFastDiagnostics(() -> {
            fastLaneExecuted.set(true);
            VirtualFile vFile = VirtualFile.fromPath("/workspace/src/test_lanes.js");
            ParseResult parse = DiagnosticRuleRegistry.getInstance().parseDocument(vFile, invalidJs, "javascript");
            DiagnosticCollector collector = new DiagnosticCollector();
            DiagnosticRuleRegistry.getInstance().runRules("javascript", DiagnosticLane.FAST, vFile, parse, collector, null);
            reportedDiagnostics.set(collector.getDiagnostics());
            latch.countDown();
        });

        assertNotNull(token);
        assertFalse("Token must be active initially", token.isCancelled());

        // At 50 ms, the debounce window has not expired
        ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS);
        assertFalse("Fast lane must not execute before debounce expiration (50 ms)", fastLaneExecuted.get());

        // At 120 ms (past 100 ms debounce threshold), fast lane must have fired
        ShadowLooper.idleMainLooper(70, TimeUnit.MILLISECONDS);
        assertTrue("Fast lane must execute within 120 ms debounce window", latch.await(2, TimeUnit.SECONDS));
        assertTrue(fastLaneExecuted.get());

        List<Diagnostic> diags = reportedDiagnostics.get();
        assertNotNull(diags);
        assertFalse("Fast lane must report syntax error diagnostic immediately", diags.isEmpty());
        assertEquals("SYNTAX_ERROR", diags.get(0).code);
        assertEquals(DiagnosticSeverity.ERROR, diags.get(0).severity);
    }

    @Test
    public void testSlowLaneCancelsIfNewEditArrives() {
        AtomicInteger runCount = new AtomicInteger(0);

        // First edit arrives at t = 0
        CancellationToken token1 = scheduler.scheduleSlowDiagnostics(() -> runCount.incrementAndGet());
        assertNotNull(token1);
        assertFalse("First slow token must be uncancelled initially", token1.isCancelled());

        // Advance 150 ms (halfway through 300 ms debounce window)
        ShadowLooper.idleMainLooper(150, TimeUnit.MILLISECONDS);
        assertEquals("Task must not have executed yet at 150 ms", 0, runCount.get());

        // Second edit arrives at t = 150 ms, rescheduling slow lane
        CancellationToken token2 = scheduler.scheduleSlowDiagnostics(() -> runCount.incrementAndGet());
        assertNotNull(token2);

        // Prior token must be cancelled immediately to stop CPU churn
        assertTrue("Previous slow diagnostic token must be cancelled when new edit arrives", token1.isCancelled());
        assertFalse("New slow diagnostic token must be uncancelled", token2.isCancelled());

        // Advance another 200 ms (total 350 ms from start, but only 200 ms since edit 2)
        ShadowLooper.idleMainLooper(200, TimeUnit.MILLISECONDS);
        assertEquals("Task 2 must not have executed yet after only 200 ms", 0, runCount.get());

        // Advance past 300 ms for edit 2 (150 ms more)
        ShadowLooper.idleMainLooper(150, TimeUnit.MILLISECONDS);
        assertEquals("Only the second task should have executed once", 1, runCount.get());
    }

    @Test
    public void testFacadeRequestFastDiagnosticsRouting() throws InterruptedException {
        String invalidJs = "const = 123;";
        facade.didOpen(TEST_URI, "javascript", 1, invalidJs);

        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<List<Diagnostic>> received = new AtomicReference<>();

        facade.requestFastDiagnostics(TEST_URI, null, new com.cocode.vcode.ide.core.service.Callback<List<Diagnostic>>() {
            @Override
            public void onResult(List<Diagnostic> result) {
                received.set(result);
                latch.countDown();
            }
        });

        long deadline = System.currentTimeMillis() + 3000;
        while (latch.getCount() > 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
            ShadowLooper.idleMainLooper();
        }
        assertTrue("Fast diagnostic callback must be invoked", latch.await(100, TimeUnit.MILLISECONDS));

        List<Diagnostic> diags = received.get();
        assertNotNull(diags);
        assertFalse("Must find syntax error", diags.isEmpty());
        assertEquals("SYNTAX_ERROR", diags.get(0).code);
    }
}
