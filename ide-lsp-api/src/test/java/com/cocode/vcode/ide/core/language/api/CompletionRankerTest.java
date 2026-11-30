package com.cocode.vcode.ide.core.language.api;

import com.cocode.vcode.ide.core.lsp.model.CompletionItem;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Pure-JVM regression tests for {@link CompletionRanker}.
 */
public class CompletionRankerTest {

    @Test
    public void exactOutranksPrefixWhichOutranksFuzzyAndWordEchoesAreFiltered() {
        CompletionItem fuzzy = new CompletionItem("userFetchValue", "userFetchValue", "Function", CompletionItem.Type.FUNCTION, 0);
        CompletionItem prefix = new CompletionItem("fetchUser", "fetchUser", "Function", CompletionItem.Type.FUNCTION, 0);
        CompletionItem exact = new CompletionItem("fetch", "fetch", "Function", CompletionItem.Type.FUNCTION, 0);
        CompletionItem wordEcho = new CompletionItem("fetch", "fetch", "Word", CompletionItem.Type.VALUE, 0);

        List<CompletionItem> ranked = CompletionRanker.filterAndRank(
                Arrays.asList(fuzzy, prefix, wordEcho, exact), "fetch");

        assertEquals(3, ranked.size());
        assertEquals("fetch", ranked.get(0).getLabel());
        assertEquals("Function", ranked.get(0).getDetail());
        assertEquals("fetchUser", ranked.get(1).getLabel());
        assertEquals("userFetchValue", ranked.get(2).getLabel());
    }

    @Test
    public void localityProximityBoostAndTypePriorityBreakTiesCleanly() {
        CompletionItem lowBoostFunc = new CompletionItem("alphaTwo", "alphaTwo", "Function", CompletionItem.Type.FUNCTION, 0);
        lowBoostFunc.setProximityBoost(10);
        CompletionItem highBoostVar = new CompletionItem("alphaOne", "alphaOne", "Variable", CompletionItem.Type.VALUE, 0);
        highBoostVar.setProximityBoost(120);
        CompletionItem equalBoostProp = new CompletionItem("alphaProp", "alphaProp", "Property", CompletionItem.Type.BUILTIN, 0);
        equalBoostProp.setProximityBoost(10);

        List<CompletionItem> ranked = CompletionRanker.filterAndRank(
                Arrays.asList(lowBoostFunc, highBoostVar, equalBoostProp), "alpha");

        assertEquals("alphaOne", ranked.get(0).getLabel());
        assertTrue(ranked.get(0).getSortScore() > ranked.get(1).getSortScore());
    }

    @Test
    public void caseInsensitiveMatchingSupportsMixedCaseAndCamelBoundaries() {
        CompletionItem upper = new CompletionItem("getElementById", "getElementById", "Function", CompletionItem.Type.FUNCTION, 0);
        CompletionItem lower = new CompletionItem("getelem", "getelem", "Variable", CompletionItem.Type.VALUE, 0);

        List<CompletionItem> ranked = CompletionRanker.filterAndRank(
                Arrays.asList(lower, upper), "GETELEM");

        assertEquals(2, ranked.size());
        assertEquals("getelem", ranked.get(0).getLabel());
        assertEquals("getElementById", ranked.get(1).getLabel());
    }

    @Test
    public void capsResultsAtDefaultMax35ForFilteredAndEmptyQueries() {
        List<CompletionItem> many = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            CompletionItem item = new CompletionItem("item_" + i, "item_" + i, "Variable", CompletionItem.Type.VALUE, 0);
            item.setProximityBoost(200 + i);
            many.add(item);
        }

        List<CompletionItem> filtered = CompletionRanker.filterAndRank(many, "item");
        assertEquals(CompletionRanker.DEFAULT_MAX_SUGGESTIONS, filtered.size());
        assertEquals(35, filtered.size());

        List<CompletionItem> emptyQuery = CompletionRanker.filterAndRank(many, "");
        assertEquals(CompletionRanker.DEFAULT_MAX_SUGGESTIONS, emptyQuery.size());
        assertEquals("item_59", emptyQuery.get(0).getLabel());
    }
}
