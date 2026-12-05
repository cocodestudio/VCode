package com.cocode.vcode.ide.core.diagnostic;

import android.content.Context;

import com.cocode.vcode.ide.core.language.js.ParseResult;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.LspEditorBridge;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.service.Callback;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.Scheduler;
import com.cocode.vcode.ide.core.vfs.VirtualFile;
import com.cocode.vcode.ide.ui.editor.viewer.IEditorCallback;
import com.cocode.vcode.ide.views.CodeEditText;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.mockito.Mockito;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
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
 * Unit tests verifying fast (100 ms debounce) and slow (300 ms debounce) diagnostic lanes,
 * dual-slot caching in {@link DiagnosticCollector}/{@link DiagnosticEngine}, and flicker-free
 * merging in {@link LanguageServiceFacade} and {@link LspEditorBridge}.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class DiagnosticLanesTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private Scheduler scheduler;
    private LanguageServiceFacade facade;
    private DocumentStore documentStore;
    private LspEditorBridge bridge;
    private static final String TEST_URI = "file:///workspace/src/test_lanes.js";
    private static final String TEST_RAW_PATH = "/workspace/src/test_lanes.js";

    @Before
    public void setUp() {
        DiagnosticEngine.clearAllLaneCaches();
        scheduler = Scheduler.getInstance();
        scheduler.cancelAll();
        documentStore = DocumentStore.getInstance();
        documentStore.clear();
        facade = LanguageServiceFacade.getInstance();
    }

    @After
    public void tearDown() {
        if (bridge != null) {
            bridge.detach();
            bridge.reset();
            bridge = null;
        }
        if (scheduler != null) {
            scheduler.cancelAll();
        }
        if (documentStore != null) {
            documentStore.clear();
        }
        DiagnosticEngine.clearAllLaneCaches();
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
            com.cocode.vcode.ide.core.lsp.index.IndexedParseState parse =
                    DiagnosticRuleRegistry.getInstance().parseDocument(vFile, invalidJs, "javascript");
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

    @Test
    public void testCollectorAndEngineMergeFastAndSlowLanesWithoutClearing() {
        File targetFile = new File(TEST_RAW_PATH);
        Problem fastSyntaxError = new Problem(targetFile, 1, 1, 5, "Syntax error", Problem.Severity.ERROR, "SYNTAX_ERROR");

        Map<String, Object> autoImportData = new HashMap<>();
        autoImportData.put("missingSymbol", "helperFn");
        autoImportData.put("suggestedModule", "./helper.js");
        Diagnostic slowDiag = new Diagnostic(
                new LspRange(new LspPosition(2, 0), new LspPosition(2, 8)),
                DiagnosticSeverity.ERROR,
                "JS_UNDEFINED_VARIABLE",
                "javascript",
                "'helperFn' is not defined",
                null,
                autoImportData
        );

        // Fast lane finishes first and updates normalized URI slot
        List<Problem> afterFast = DiagnosticEngine.updateFastLane(TEST_URI, Collections.singletonList(fastSyntaxError));
        assertEquals(1, afterFast.size());
        assertEquals("SYNTAX_ERROR", afterFast.get(0).getCode());
        assertEquals(1, DiagnosticEngine.fastLaneCache.get(DiagnosticCollector.normalizeUriKey(TEST_URI)).size());

        // Slow lane finishes later using raw path URI variant -> must merge both and preserve metadata
        List<Problem> afterSlow = DiagnosticEngine.updateSlowLaneDiagnostics(
                TEST_RAW_PATH, targetFile, Collections.singletonList(slowDiag));
        assertEquals("Slow lane update must preserve fast-lane syntax error alongside slow diagnostic", 2, afterSlow.size());
        assertEquals(1, DiagnosticEngine.slowLaneCache.get(DiagnosticCollector.normalizeUriKey(TEST_URI)).size());
        Problem mergedSlow = afterSlow.stream()
                .filter(p -> "JS_UNDEFINED_VARIABLE".equals(p.getCode()))
                .findFirst()
                .orElse(null);
        assertNotNull(mergedSlow);
        assertNotNull("Problem.data must survive lane diagnostic conversion", mergedSlow.getData());

        // Subsequent slow lane completion with zero semantic issues must NOT wipe fast-lane syntax error
        List<Problem> afterEmptySlow = DiagnosticEngine.updateSlowLane(TEST_URI, Collections.emptyList());
        assertEquals("Empty slow pass must retain fast-lane error", 1, afterEmptySlow.size());
        assertEquals("SYNTAX_ERROR", afterEmptySlow.get(0).getCode());

        // Clearing by raw path cleans both fastLaneCache and slowLaneCache for canonical key
        DiagnosticEngine.clearLaneCache(TEST_RAW_PATH);
        assertTrue(DiagnosticEngine.getMergedProblems(TEST_URI).isEmpty());
    }

    @Test
    public void testFacadeRequestSlowThenFastPreservesBothLanes() throws InterruptedException {
        String code = "const = 1;\nmissingWorkspaceCall();";
        facade.didOpen(TEST_URI, "javascript", 1, code);

        CountDownLatch slowLatch = new CountDownLatch(1);
        AtomicReference<List<Problem>> afterSlowRef = new AtomicReference<>();
        facade.requestSlowProblems(TEST_URI, null, new Callback<List<Problem>>() {
            @Override
            public void onResult(List<Problem> result) {
                afterSlowRef.set(result);
                slowLatch.countDown();
            }
        });

        long slowDeadline = System.currentTimeMillis() + 3000;
        while (slowLatch.getCount() > 0 && System.currentTimeMillis() < slowDeadline) {
            Thread.sleep(20);
            ShadowLooper.idleMainLooper();
        }
        assertTrue("Slow lane callback must complete", slowLatch.await(100, TimeUnit.MILLISECONDS));
        List<Problem> slowOnly = afterSlowRef.get();
        assertNotNull(slowOnly);
        assertTrue("Slow lane should detect undefined call",
                slowOnly.stream().anyMatch(p -> p.getMessage().contains("missingWorkspaceCall")));

        CountDownLatch fastLatch = new CountDownLatch(1);
        AtomicReference<List<Problem>> mergedRef = new AtomicReference<>();
        facade.requestFastProblems(TEST_URI, null, new Callback<List<Problem>>() {
            @Override
            public void onResult(List<Problem> result) {
                mergedRef.set(result);
                fastLatch.countDown();
            }
        });

        long fastDeadline = System.currentTimeMillis() + 3000;
        while (fastLatch.getCount() > 0 && System.currentTimeMillis() < fastDeadline) {
            Thread.sleep(20);
            ShadowLooper.idleMainLooper();
        }
        assertTrue("Fast lane callback must complete", fastLatch.await(100, TimeUnit.MILLISECONDS));

        List<Problem> merged = mergedRef.get();
        assertNotNull(merged);
        assertTrue("Merged fast update must include syntax error",
                merged.stream().anyMatch(p -> "SYNTAX_ERROR".equals(p.getCode()) || p.getSeverity() == Problem.Severity.ERROR));
        assertTrue("Merged fast update must preserve prior slow-lane undefined variable problem",
                merged.stream().anyMatch(p -> p.getMessage().contains("missingWorkspaceCall")));
    }

    @Test
    public void testBridgeTypingMergesFastAndSlowLanesWithoutLoadingFlicker() throws IOException, InterruptedException {
        Context context = RuntimeEnvironment.getApplication();

        CodeEditText editor = new CodeEditText(context, true) {
            {
                setFileTypeForTest(FileType.JAVASCRIPT);
            }
        };

        File jsFile = tempFolder.newFile("bridge_lanes.js");
        File otherFile = tempFolder.newFile("other.js");

        IEditorCallback callback = Mockito.mock(IEditorCallback.class);
        List<List<Problem>> reportedBatches = new CopyOnWriteArrayList<>();
        Mockito.doAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            List<Problem> arg = (List<Problem>) invocation.getArgument(1);
            reportedBatches.add(arg != null ? arg : Collections.emptyList());
            return null;
        }).when(callback).reportProblems(Mockito.any(), Mockito.anyList());

        bridge = new LspEditorBridge();
        bridge.attach(editor);
        bridge.setEditorCallback(callback);
        bridge.setFile(jsFile);
        editor.setText("const x = 1;\n");

        // Wait for initial async setText() + initial dual diagnostic pass to settle
        long loadDeadline = System.currentTimeMillis() + 3000;
        while ((editor.isSettingText() || reportedBatches.size() < 2) && System.currentTimeMillis() < loadDeadline) {
            Thread.sleep(20);
            ShadowLooper.idleMainLooper();
        }
        assertFalse("Initial setText should finish within timeout", editor.isSettingText());

        // Reset mock history after initial open; typing edits must NOT re-trigger reportDiagnosticLoading()
        Mockito.clearInvocations(callback);
        reportedBatches.clear();

        // Simulate user typing code that introduces both a syntax error and an undeclared symbol
        editor.getContent().insert(0, 0, "const = 1;\nunknownBridgeSymbol();\n");

        // At 50 ms: neither 100 ms fast lane nor 300 ms slow lane has fired yet
        ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS);
        Thread.sleep(30);
        ShadowLooper.idleMainLooper();
        assertTrue("No diagnostic batch should fire before 100 ms debounce", reportedBatches.isEmpty());

        // Past 100 ms fast-lane window (before 300 ms slow lane): fast lane merges & emits syntax error
        ShadowLooper.idleMainLooper(70, TimeUnit.MILLISECONDS);
        long fastWait = System.currentTimeMillis() + 3000;
        while (reportedBatches.isEmpty() && System.currentTimeMillis() < fastWait) {
            Thread.sleep(20);
            ShadowLooper.idleMainLooper();
        }
        assertFalse("Fast lane must report problems shortly after 100 ms", reportedBatches.isEmpty());
        Mockito.verify(callback, Mockito.never()).reportDiagnosticLoading(Mockito.any());

        List<Problem> firstBatch = reportedBatches.get(reportedBatches.size() - 1);
        assertTrue("Fast lane batch must report syntax error",
                firstBatch.stream().anyMatch(p -> "SYNTAX_ERROR".equals(p.getCode()) || p.getSeverity() == Problem.Severity.ERROR));

        // Past 300 ms slow-lane window: slow lane runs, merges both slots, and never wipes fast syntax error
        int batchesBeforeSlow = reportedBatches.size();
        ShadowLooper.idleMainLooper(220, TimeUnit.MILLISECONDS);
        long slowWait = System.currentTimeMillis() + 3000;
        while (reportedBatches.size() <= batchesBeforeSlow && System.currentTimeMillis() < slowWait) {
            Thread.sleep(20);
            ShadowLooper.idleMainLooper();
        }
        assertTrue("Slow lane must emit a second merged batch past 300 ms", reportedBatches.size() > batchesBeforeSlow);

        List<Problem> finalBatch = reportedBatches.get(reportedBatches.size() - 1);
        assertTrue("Merged slow batch must keep fast-lane syntax error",
                finalBatch.stream().anyMatch(p -> "SYNTAX_ERROR".equals(p.getCode())));
        assertTrue("Merged slow batch must include slow-lane undefined variable problem",
                finalBatch.stream().anyMatch(p -> p.getMessage().contains("unknownBridgeSymbol")));

        // Switching files clears both caches for previous URI
        String prevNormalized = DiagnosticCollector.normalizeUriKey(jsFile.getAbsolutePath());
        assertFalse(DiagnosticEngine.fastLaneCache.get(prevNormalized).isEmpty());
        assertFalse(DiagnosticEngine.slowLaneCache.get(prevNormalized).isEmpty());

        bridge.setFile(otherFile);
        assertFalse("Previous file fast slot must be cleared on file switch",
                DiagnosticEngine.fastLaneCache.containsKey(prevNormalized));
        assertFalse("Previous file slow slot must be cleared on file switch",
                DiagnosticEngine.slowLaneCache.containsKey(prevNormalized));
    }
}
