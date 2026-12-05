package com.cocode.vcode.ide.core.language.js;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.core.autocomplete.AutoCompleteEngine;
import com.cocode.vcode.ide.core.lsp.LspEditorBridge;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.views.AutoCompletePopup;
import com.cocode.vcode.ide.views.CodeEditText;

import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Unit test suite verifying thread isolation across concurrent completion workers
 * and keystroke filtering responsiveness.
 */
public class JsConcurrencyAndResponsivenessTest {

    private JsAutoCompleteEngine engine;

    @Before
    public void setUp() {
        JsAutoCompleteEngine.resetForTest();
        engine = new JsAutoCompleteEngine(null);
    }

    /**
     * Verifies that concurrent completion workers executing on a shared engine instance
     * maintain strict request isolation without corrupting per-request state or throwing
     * concurrent modification exceptions.
     */
    @Test
    public void testConcurrentWorkerIsolation() throws Exception {
        int threadCount = 10;
        int iterationsPerThread = 25;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch startLatch = new CountDownLatch(1);
        List<Callable<Boolean>> tasks = new ArrayList<>();
        AtomicInteger failures = new AtomicInteger(0);

        String classicJsCode = "const myUser = { name: 'Alice', age: 30 };\nmyUser.";
        String moduleJsCode = "const myConfig = { host: 'localhost', port: 8080 };\nmyConfig.";

        CompletionItem scopedHtmlItem = new CompletionItem("customHtmlElem", "customHtmlElem", "HTML Element", CompletionItem.Type.VALUE, 0);

        for (int i = 0; i < threadCount; i++) {
            final int workerId = i;
            tasks.add(() -> {
                startLatch.await();
                boolean isClassicWorker = (workerId % 2 == 0);
                String code = isClassicWorker ? classicJsCode : moduleJsCode;
                int dotPos = code.length();

                CompletionRequestContext context;
                if (isClassicWorker) {
                    context = new CompletionRequestContext.Builder()
                            .normalizedUri("file:///test/classic_" + workerId + ".html")
                            .docVersion(1)
                            .classicScriptMode(true)
                            .scopedHtmlSymbols(Collections.singletonList(scopedHtmlItem))
                            .build();
                } else {
                    context = new CompletionRequestContext.Builder()
                            .normalizedUri("file:///test/module_" + workerId + ".js")
                            .docVersion(1)
                            .classicScriptMode(false)
                            .build();
                }

                for (int iter = 0; iter < iterationsPerThread; iter++) {
                    List<CompletionItem> items = engine.getSuggestions(code, dotPos, context);
                    if (items == null || items.isEmpty()) {
                        failures.incrementAndGet();
                        return false;
                    }

                    boolean hasName = false;
                    boolean hasAge = false;
                    boolean hasHost = false;
                    boolean hasPort = false;

                    for (CompletionItem item : items) {
                        String label = item.getLabel();
                        if ("name".equals(label)) hasName = true;
                        if ("age".equals(label)) hasAge = true;
                        if ("host".equals(label)) hasHost = true;
                        if ("port".equals(label)) hasPort = true;
                    }

                    if (isClassicWorker) {
                        if (!hasName || !hasAge || hasHost || hasPort) {
                            failures.incrementAndGet();
                            return false;
                        }
                    } else {
                        if (!hasHost || !hasPort || hasName || hasAge) {
                            failures.incrementAndGet();
                            return false;
                        }
                    }
                }
                return true;
            });
        }

        startLatch.countDown();
        List<Future<Boolean>> futures = executor.invokeAll(tasks);
        executor.shutdown();
        assertTrue("Executor did not terminate in time", executor.awaitTermination(15, TimeUnit.SECONDS));

        for (Future<Boolean> future : futures) {
            assertTrue("Worker task encountered state corruption", future.get());
        }
        assertEquals("Expected zero thread-safety failures", 0, failures.get());
    }

    /**
     * Verifies that document analysis caching properly recognizes document identity
     * and version stamps, returning cached analyses without re-parsing.
     */
    @Test
    public void testDocumentAnalysisCachingByUriAndVersion() {
        String uri = "file:///app/src/utils.js";
        String codeV1 = "const service = { connect: function() {}, timeout: 5000 };\nservice.";

        CompletionRequestContext reqV1 = new CompletionRequestContext.Builder()
                .normalizedUri(uri)
                .docVersion(1)
                .currentFile(new File("/app/src/utils.js"))
                .classicScriptMode(false)
                .build();

        JsDocumentAnalysis analysis1 = engine.ensureDocumentIndexed(codeV1, reqV1);
        assertNotNull(analysis1);
        assertEquals(codeV1.length(), analysis1.getTextLength());

        // Subsequent query with same URI and docVersion should return identical cached instance
        JsDocumentAnalysis analysis1Cached = engine.ensureDocumentIndexed(codeV1, reqV1);
        assertSame("Subsequent request for identical document version must hit cache", analysis1, analysis1Cached);

        // Version increment with modified text must produce a new analysis instance
        String codeV2 = "const service = { connect: function() {}, timeout: 5000, retry: 3 };\nservice.";
        CompletionRequestContext reqV2 = new CompletionRequestContext.Builder()
                .normalizedUri(uri)
                .docVersion(2)
                .currentFile(new File("/app/src/utils.js"))
                .classicScriptMode(false)
                .build();

        JsDocumentAnalysis analysis2 = engine.ensureDocumentIndexed(codeV2, reqV2);
        assertNotNull(analysis2);
        assertNotSame("Modified document version must produce refreshed analysis", analysis1, analysis2);
        assertEquals(codeV2.length(), analysis2.getTextLength());
    }

    /**
     * Verifies in-memory fuzzy score ranking performance and accuracy for <1ms keystroke filtering.
     */
    @Test
    public void testFuzzyScoreRankingPerformanceAndAccuracy() {
        List<CompletionItem> candidates = new ArrayList<>();
        candidates.add(new CompletionItem("addEventListener", "addEventListener(|)", "Method", CompletionItem.Type.FUNCTION, 0));
        candidates.add(new CompletionItem("appendChild", "appendChild(|)", "Method", CompletionItem.Type.FUNCTION, 0));
        candidates.add(new CompletionItem("alert", "alert(|)", "Function", CompletionItem.Type.FUNCTION, 0));
        candidates.add(new CompletionItem("animate", "animate(|)", "Method", CompletionItem.Type.FUNCTION, 0));
        candidates.add(new CompletionItem("blur", "blur(|)", "Method", CompletionItem.Type.FUNCTION, 0));
        candidates.add(new CompletionItem("body", "body", "Property", CompletionItem.Type.VALUE, 0));

        long startNs = System.nanoTime();

        String query = "add";
        List<CompletionItem> filtered = new ArrayList<>();
        for (CompletionItem item : candidates) {
            int score = AutoCompleteEngine.computeFuzzyScore(item.getLabel(), query);
            if (score > 0) {
                item.setSortScore(score + item.getProximityBoost());
                filtered.add(item);
            }
        }

        Collections.sort(filtered, (a, b) -> Integer.compare(b.getSortScore(), a.getSortScore()));

        long durationNs = System.nanoTime() - startNs;
        long durationMs = durationNs / 1_000_000L;

        assertTrue("In-memory fuzzy ranking must complete in under 5ms", durationMs <= 5);
        assertTrue("Filtered items must contain matches", filtered.size() >= 1);
        assertEquals("addEventListener must be ranked #1 as exact prefix match", "addEventListener", filtered.get(0).getLabel());
        assertTrue("Prefix match score must heavily outrank distant subsequence", filtered.get(0).getSortScore() >= 700);

        // CamelCase acronym test: 'aEL' -> addEventListener
        int camelScore = AutoCompleteEngine.computeFuzzyScore("addEventListener", "ael");
        assertTrue("CamelCase acronym query 'ael' must score positively", camelScore > 0);
    }

    /**
     * Verifies trigger character detection for 0ms completion debounce dispatch.
     */
    @Test
    public void testTriggerCharacterDetection() {
        assertTrue("Dot '.' must be an immediate completion trigger", LspEditorBridge.isTriggerChar('.'));
        assertTrue("Colon ':' must be an immediate completion trigger", LspEditorBridge.isTriggerChar(':'));
        assertTrue("Angle bracket '<' must be an immediate completion trigger", LspEditorBridge.isTriggerChar('<'));
        assertTrue("Slash '/' must be an immediate completion trigger", LspEditorBridge.isTriggerChar('/'));
        assertTrue("At sign '@' must be an immediate completion trigger", LspEditorBridge.isTriggerChar('@'));

        assertFalse("Letter 'a' must not be a trigger character", LspEditorBridge.isTriggerChar('a'));
        assertFalse("Digit '1' must not be a trigger character", LspEditorBridge.isTriggerChar('1'));
        assertFalse("Underscore '_' must not be a trigger character", LspEditorBridge.isTriggerChar('_'));

        // Sequence trigger '${'
        assertTrue("Sequence '${' must trigger immediate dispatch", LspEditorBridge.isTriggerSequence('{', '$'));
        assertFalse("Regular '{' must not trigger without leading '$'", LspEditorBridge.isTriggerSequence('{', ' '));
    }

    /**
     * Verifies identifier character detection used for in-memory popup re-filtering.
     */
    @Test
    public void testIdentifierCharacterClassification() {
        assertTrue(CodeEditText.isIdentifierChar('a'));
        assertTrue(CodeEditText.isIdentifierChar('Z'));
        assertTrue(CodeEditText.isIdentifierChar('0'));
        assertTrue(CodeEditText.isIdentifierChar('_'));
        assertTrue(CodeEditText.isIdentifierChar('$'));

        assertFalse(CodeEditText.isIdentifierChar('.'));
        assertFalse(CodeEditText.isIdentifierChar(' '));
        assertFalse(CodeEditText.isIdentifierChar(';'));
        assertFalse(CodeEditText.isIdentifierChar('('));
        assertFalse(CodeEditText.isIdentifierChar('{'));
    }

    /**
     * Verifies that typing trigger '.' then identifier characters 'l', 'o', 'g'
     * with in-memory re-filtering dynamically updates replaceLength, preventing
     * duplicate prefix corruption (producing 'obj.log' instead of 'obj.loglog').
     */
    @Test
    public void testDynamicReplaceLengthPreventsDuplicatePrefixCorruption() {
        // Initial completion triggered at 'obj.' (cursor offset 4, replaceLength 0)
        int initialOffset = 4;
        CompletionItem logItem = new CompletionItem("log", "log", "Method", CompletionItem.Type.FUNCTION, 0);
        logItem.setReplaceLength(0);
        List<CompletionItem> baseItems = Collections.singletonList(logItem);

        // User types 'l' -> prefix "l", cursor offset 5
        List<CompletionItem> filteredL = AutoCompletePopup.filterAndRankItems(baseItems, "l", 5, initialOffset);
        assertFalse(filteredL.isEmpty());
        assertEquals("log", filteredL.get(0).getLabel());
        assertEquals("replaceLength must dynamically update to prefix length 1", 1, filteredL.get(0).getReplaceLength());

        // User types 'o' -> prefix "lo", cursor offset 6
        List<CompletionItem> filteredLo = AutoCompletePopup.filterAndRankItems(baseItems, "lo", 6, initialOffset);
        assertFalse(filteredLo.isEmpty());
        assertEquals("replaceLength must dynamically update to prefix length 2", 2, filteredLo.get(0).getReplaceLength());

        // User types 'g' -> prefix "log", cursor offset 7
        List<CompletionItem> filteredLog = AutoCompletePopup.filterAndRankItems(baseItems, "log", 7, initialOffset);
        assertFalse(filteredLog.isEmpty());
        assertEquals("replaceLength must dynamically update to prefix length 3", 3, filteredLog.get(0).getReplaceLength());

        // Simulate applying the completion on buffer "obj.log" with cursor at 7:
        // With replaceLength = 3, replacing the 3 chars before cursor replaces "log" with "log",
        // yielding "obj.log" rather than "obj.loglog".
        String buffer = "obj.log";
        int cursor = 7;
        int wordStart = cursor - filteredLog.get(0).getReplaceLength();
        String result = buffer.substring(0, wordStart) + filteredLog.get(0).getEffectiveInsertText();
        assertEquals("obj.log", result);
    }

    /**
     * Verifies that in-memory re-filtering strictly preserves proximity tier boosts
     * so that Tier 1 local variables (+140) rank above Tier 4 global keywords (+70).
     */
    @Test
    public void testFilterAndRankPreservesProximityTierBoostOrdering() {
        CompletionItem localItem = new CompletionItem("length", "length", "Local variable", CompletionItem.Type.BUILTIN, 0);
        localItem.setProximityBoost(140); // Tier 1

        CompletionItem keywordItem = new CompletionItem("let", "let", "Keyword", CompletionItem.Type.KEYWORD, 0);
        keywordItem.setProximityBoost(70); // Tier 4

        List<CompletionItem> pool = new ArrayList<>();
        pool.add(keywordItem);
        pool.add(localItem);

        // Filter against prefix "le"
        List<CompletionItem> ranked = AutoCompletePopup.filterAndRankItems(pool, "le", 2, 0);
        assertEquals(2, ranked.size());
        assertEquals("Tier 1 local variable (+140 boost) must rank above Tier 4 keyword (+70 boost)",
                "length", ranked.get(0).getLabel());
        assertEquals("Tier 4 keyword must rank second", "let", ranked.get(1).getLabel());
        assertTrue(ranked.get(0).getSortScore() > ranked.get(1).getSortScore());
    }

    /**
     * Verifies that two different source texts sharing the same (normalizedUri, docVersion)
     * (e.g. separate <script> regions in the same HTML file or synthetic test URIs)
     * produce distinct analysis cache keys and do not collide in ANALYSIS_CACHE.
     */
    @Test
    public void testAnalysisCacheDoesNotCollideOnDifferentSourceTexts() {
        String uri = "file:///app/index.html";
        int docVersion = 1;

        String scriptA = "const user = { name: 'Alice' }; user.";
        String scriptB = "const server = { port: 8080, host: 'localhost' }; server.";

        CompletionRequestContext reqA = new CompletionRequestContext.Builder()
                .normalizedUri(uri)
                .docVersion(docVersion)
                .classicScriptMode(true)
                .build();

        CompletionRequestContext reqB = new CompletionRequestContext.Builder()
                .normalizedUri(uri)
                .docVersion(docVersion)
                .classicScriptMode(true)
                .build();

        JsDocumentAnalysis analysisA = engine.ensureDocumentIndexed(scriptA, reqA);
        JsDocumentAnalysis analysisB = engine.ensureDocumentIndexed(scriptB, reqB);

        assertNotNull(analysisA);
        assertNotNull(analysisB);
        assertNotSame("Different source texts at same (uri, version) must produce distinct analysis instances",
                analysisA, analysisB);

        // Querying scriptA again must still hit analysisA without eviction or collision
        JsDocumentAnalysis analysisACached = engine.ensureDocumentIndexed(scriptA, reqA);
        assertSame("Re-querying scriptA must hit its cached analysis reference", analysisA, analysisACached);

        // Querying scriptB again must hit analysisB
        JsDocumentAnalysis analysisBCached = engine.ensureDocumentIndexed(scriptB, reqB);
        assertSame("Re-querying scriptB must hit its cached analysis reference", analysisB, analysisBCached);
    }

    /**
     * Verifies language-aware identifier recognition (CSS/SCSS/HTML hyphens) and quote triggers.
     */
    @Test
    public void testLanguageAwareIdentifierAndQuoteTriggerExtensions() {
        // Hyphen allowed in CSS/SCSS/HTML
        assertTrue(LspEditorBridge.isIdentifierChar('-', "css"));
        assertTrue(LspEditorBridge.isIdentifierChar('-', "scss"));
        assertTrue(LspEditorBridge.isIdentifierChar('-', "html"));
        assertFalse(LspEditorBridge.isIdentifierChar('-', "javascript"));
        assertFalse(LspEditorBridge.isIdentifierChar('-', null));

        // Quotes and dollar are immediate completion triggers
        assertTrue(LspEditorBridge.isTriggerChar('"'));
        assertTrue(LspEditorBridge.isTriggerChar('\''));
        assertTrue(LspEditorBridge.isTriggerSequence('$', ' '));
    }

    /**
     * Verifies that typing additional characters and backspacing dynamically updates
     * {@code replaceLength} with bidirectional delta, correctly scaling down to 1 and 0
     * even for items containing {@code additionalTextEdits} (e.g. auto-imports) or full-range edits.
     */
    @Test
    public void testBackspaceReplaceLengthWithAdditionalTextEdits() {
        CompletionItem importItem = new CompletionItem("useState", "useState", "react", CompletionItem.Type.FUNCTION, 2);
        importItem.setInitialReplaceLength(2); // Initial prefix was "us" (len 2)
        importItem.setReplaceLength(2);
        importItem.setProximityBoost(140);
        // Attach additionalTextEdits representing an auto-import
        importItem.setAdditionalTextEdits(Collections.singletonList(
                new com.cocode.vcode.ide.core.lsp.model.TextEdit(
                        new com.cocode.vcode.ide.core.lsp.model.LspRange(
                                new com.cocode.vcode.ide.core.lsp.model.LspPosition(0, 0),
                                new com.cocode.vcode.ide.core.lsp.model.LspPosition(0, 0)),
                        "import { useState } from 'react';\n"
                )
        ));

        List<CompletionItem> pool = new ArrayList<>();
        pool.add(importItem);

        // 1. User types "e" -> currentPrefix = "use" (delta = +1 from initial "us")
        List<CompletionItem> forward = AutoCompletePopup.filterAndRankItems(pool, "use", "us", 3, 2);
        assertEquals(1, forward.size());
        assertEquals("Typing 'e' must increase replaceLength to 3", 3, forward.get(0).getReplaceLength());

        // 2. User backspaces "e" back to "us" (delta = 0)
        List<CompletionItem> backToUs = AutoCompletePopup.filterAndRankItems(pool, "us", "us", 2, 2);
        assertEquals(1, backToUs.size());
        assertEquals("Backspacing 'e' back to 'us' must restore replaceLength to 2", 2, backToUs.get(0).getReplaceLength());

        // 3. User backspaces "s" down to "u" (delta = -1)
        List<CompletionItem> backToU = AutoCompletePopup.filterAndRankItems(pool, "u", "us", 1, 2);
        assertEquals(1, backToU.size());
        assertEquals("Backspacing to 'u' (delta = -1) must reduce replaceLength to 1", 1, backToU.get(0).getReplaceLength());

        // 4. User backspaces "u" down to "" (delta = -2)
        List<CompletionItem> backToEmpty = AutoCompletePopup.filterAndRankItems(pool, "", "us", 0, 2);
        assertEquals(1, backToEmpty.size());
        assertEquals("Backspacing to '' (delta = -2) must clamp replaceLength to 0", 0, backToEmpty.get(0).getReplaceLength());
    }

    /**
     * Verifies that opening member completions on {@code obj.} with an empty prefix (""),
     * typing an identifier character (e.g. 'l'), and then backspacing back to the empty prefix
     * retains the complete member list with {@code replaceLength = 0} and restored base sort scores,
     * rather than filtering everything out.
     */
    @Test
    public void testBackspaceToEmptyPrefixRestoresFullMemberList() {
        CompletionItem logItem = new CompletionItem("log", "log", "Console", CompletionItem.Type.FUNCTION, 0);
        logItem.setSortScore(100);
        logItem.setProximityBoost(140);

        CompletionItem lengthItem = new CompletionItem("length", "length", "Array", CompletionItem.Type.BUILTIN, 0);
        lengthItem.setSortScore(90);
        lengthItem.setProximityBoost(140);

        CompletionItem someItem = new CompletionItem("some", "some", "Array", CompletionItem.Type.FUNCTION, 0);
        someItem.setSortScore(80);
        someItem.setProximityBoost(140);

        List<CompletionItem> pool = new ArrayList<>();
        pool.add(logItem);
        pool.add(lengthItem);
        pool.add(someItem);

        // Initial popup show on "obj." (prefix = "", cursor offset = 4)
        List<CompletionItem> initial = AutoCompletePopup.filterAndRankItems(pool, "", "", 4, 4);
        assertEquals(3, initial.size());
        for (CompletionItem item : initial) {
            assertEquals("Initial member items on empty prefix must have replaceLength 0", 0, item.getReplaceLength());
        }

        // User types 'l' -> prefix = "l" (cursor offset = 5, initialPrefix = "")
        List<CompletionItem> filteredL = AutoCompletePopup.filterAndRankItems(pool, "l", "", 5, 4);
        assertEquals(2, filteredL.size()); // "log" and "length" match, "some" filtered out
        for (CompletionItem item : filteredL) {
            assertEquals("Standard member items filtered by prefix 'l' must have replaceLength 1", 1, item.getReplaceLength());
        }

        // User backspaces 'l' back to empty prefix "" (cursor offset = 4, initialPrefix = "")
        List<CompletionItem> restored = AutoCompletePopup.filterAndRankItems(pool, "", "", 4, 4);
        assertEquals("Backspacing back to empty prefix must restore all 3 candidate members", 3, restored.size());
        for (CompletionItem item : restored) {
            assertEquals("Restored member items on empty prefix must have replaceLength 0", 0, item.getReplaceLength());
            assertTrue("Base score + proximity boost must be restored on backspacing to empty prefix",
                    item.getSortScore() >= 140);
        }

        // Verify order is preserved based on initial scores + boost
        assertEquals("log", restored.get(0).getLabel());
        assertEquals("length", restored.get(1).getLabel());
        assertEquals("some", restored.get(2).getLabel());
    }
}

