package com.cocode.vcode.ide.core.language.js.completion;

import com.cocode.vcode.ide.core.language.js.JsDocumentAnalysis;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Directly verifies entry-count, byte-budget, and oversized-source skip invariants on
 * {@link JsSemanticModelBuilder}'s LRU cache.
 */
public class JsSemanticModelCacheBudgetTest {

    @Before
    public void setUp() {
        JsSemanticModelBuilder.clearAnalysisCacheForTest();
    }

    @After
    public void tearDown() {
        JsSemanticModelBuilder.clearAnalysisCacheForTest();
    }

    private static JsDocumentAnalysis makeAnalysis(int sourceChars) {
        StringBuilder sb = new StringBuilder(sourceChars);
        for (int i = 0; i < sourceChars; i++) {
            sb.append('x');
        }
        String text = sb.toString();
        return new JsDocumentAnalysis(
                null,
                Collections.emptyMap(),
                Collections.emptyMap(),
                false,
                Collections.emptyList(),
                Collections.emptyList(),
                Collections.emptyList(),
                null,
                null,
                Collections.emptyMap(),
                Collections.emptyList(),
                text.hashCode(),
                text.length(),
                null,
                0,
                text
        ).freeze();
    }

    @Test
    public void entryCapClampsAtSixteenEntries() {
        for (int i = 0; i < 25; i++) {
            JsSemanticModelBuilder.putAnalysisForTest("k" + i, makeAnalysis(100));
        }
        assertEquals(JsSemanticModelBuilder.MAX_ANALYSIS_CACHE_ENTRIES,
                JsSemanticModelBuilder.getAnalysisCacheSizeForTest());
        assertTrue(JsSemanticModelBuilder.getAnalysisCacheBytesForTest()
                <= JsSemanticModelBuilder.MAX_ANALYSIS_CACHE_BYTES);
    }

    @Test
    public void byteBudgetEvictsEldestEntriesBeforeExceeding16Mb() {
        // Each 500K-char entry weighs ~1 MB (500K * 2 + 4 KB). Inserting 20 must evict to <= 16 MB.
        JsDocumentAnalysis halfMbChars = makeAnalysis(500 * 1024);
        for (int i = 0; i < 20; i++) {
            JsSemanticModelBuilder.putAnalysisForTest("big" + i, halfMbChars);
        }
        assertTrue("Cache bytes must stay <= 16 MB, got " + JsSemanticModelBuilder.getAnalysisCacheBytesForTest(),
                JsSemanticModelBuilder.getAnalysisCacheBytesForTest()
                        <= JsSemanticModelBuilder.MAX_ANALYSIS_CACHE_BYTES);
        assertTrue("Cache size must stay <= 16, got " + JsSemanticModelBuilder.getAnalysisCacheSizeForTest(),
                JsSemanticModelBuilder.getAnalysisCacheSizeForTest()
                        <= JsSemanticModelBuilder.MAX_ANALYSIS_CACHE_ENTRIES);
    }

    @Test
    public void oversizedFileIsNotCachedAndDoesNotEvictExistingEntries() {
        JsSemanticModelBuilder.putAnalysisForTest("small1", makeAnalysis(200));
        int sizeBefore = JsSemanticModelBuilder.getAnalysisCacheSizeForTest();
        long bytesBefore = JsSemanticModelBuilder.getAnalysisCacheBytesForTest();

        JsSemanticModelBuilder.putAnalysisForTest("huge",
                makeAnalysis(JsSemanticModelBuilder.MAX_CACHEABLE_SOURCE_CHARS + 1024));

        assertEquals(sizeBefore, JsSemanticModelBuilder.getAnalysisCacheSizeForTest());
        assertEquals(bytesBefore, JsSemanticModelBuilder.getAnalysisCacheBytesForTest());
    }
}
