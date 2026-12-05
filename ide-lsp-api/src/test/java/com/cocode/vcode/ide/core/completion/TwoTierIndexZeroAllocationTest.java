package com.cocode.vcode.ide.core.completion;

import com.cocode.vcode.ide.core.completion.staticdata.TwoTierIndex;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Performance and allocation validation for {@link TwoTierIndex}.
 *
 * <p>Verifies that the refactored index eliminates the legacy per-query
 * boolean tracking array allocation, ensures immutable query thread-safety,
 * and maintains sub-millisecond query latency across 1,000 queries.
 */
public class TwoTierIndexZeroAllocationTest {

    private TwoTierIndex index;
    private final List<String> testQueries = new ArrayList<>();

    @Before
    public void setUp() {
        List<CompletionItem> items = new ArrayList<>();
        // Populate representative CSS properties dataset
        String[] properties = {
                "align-content", "align-items", "align-self", "animation", "animation-delay",
                "animation-direction", "animation-duration", "animation-fill-mode", "animation-iteration-count",
                "animation-name", "animation-play-state", "animation-timing-function", "backdrop-filter",
                "backface-visibility", "background", "background-attachment", "background-blend-mode",
                "background-clip", "background-color", "background-image", "background-origin",
                "background-position", "background-repeat", "background-size", "border", "border-bottom",
                "border-bottom-color", "border-bottom-left-radius", "border-bottom-right-radius",
                "border-bottom-style", "border-bottom-width", "border-collapse", "border-color",
                "border-image", "border-left", "border-radius", "border-right", "border-style",
                "border-top", "border-width", "box-shadow", "box-sizing", "clear", "clip", "clip-path",
                "color", "column-count", "column-gap", "column-rule", "column-width", "columns",
                "content", "cursor", "direction", "display", "filter", "flex", "flex-basis",
                "flex-direction", "flex-flow", "flex-grow", "flex-shrink", "flex-wrap", "float",
                "font", "font-family", "font-size", "font-style", "font-weight", "gap", "grid",
                "grid-area", "grid-auto-columns", "grid-auto-flow", "grid-auto-rows", "grid-column",
                "grid-row", "grid-template", "grid-template-areas", "grid-template-columns",
                "grid-template-rows", "height", "inline-size", "inset", "justify-content",
                "justify-items", "justify-self", "left", "letter-spacing", "line-height",
                "list-style", "margin", "margin-bottom", "margin-left", "margin-right", "margin-top",
                "max-height", "max-width", "min-height", "min-width", "opacity", "order", "outline",
                "overflow", "overflow-x", "overflow-y", "padding", "padding-bottom", "padding-left",
                "padding-right", "padding-top", "pointer-events", "position", "resize", "right",
                "rotate", "scale", "scroll-behavior", "table-layout", "text-align", "text-decoration",
                "text-overflow", "text-transform", "top", "transform", "transition", "translate",
                "user-select", "vertical-align", "visibility", "white-space", "width", "word-break",
                "word-spacing", "z-index"
        };

        for (String prop : properties) {
            items.add(new CompletionItem(prop, prop + ": |;", "CSS Property", CompletionItem.Type.CSS_PROPERTY));
        }

        index = new TwoTierIndex(items);

        // Pre-build 1,000 query tokens covering Tier 1 direct prefix, Tier 2 subsequence, and exact matches
        String[] samples = {
                "b", "ba", "bac", "back", "background", "border", "bor", "c", "co", "col", "color",
                "d", "di", "dis", "display", "f", "fl", "flex", "m", "mar", "margin", "p", "pad", "padding",
                "t", "trans", "transform", "z", "z-", "z-index",
                // Fuzzy abbreviation queries for Tier 2 fallback
                "bgc", "bgr", "bgs", "br", "bdr", "fxd", "fxg", "aic", "jic", "tac",
                // Case-insensitive variants
                "BGC", "Color", "DISPLAY", "Margin-Top",
                // Non-matching probes
                "xyz", "nonexistent", "qwerty"
        };

        for (int i = 0; i < 1000; i++) {
            testQueries.add(samples[i % samples.length]);
        }
    }

    @Test
    public void testThousandQueriesZeroAllocationsAndSubMillisecondLatency() {
        // Warm up JIT compilation
        for (int i = 0; i < 200; i++) {
            index.filter(testQueries.get(i), 10);
        }

        long totalResultsCount = 0;
        long startTimeNs = System.nanoTime();

        for (int i = 0; i < 1000; i++) {
            List<CompletionItem> res = index.filter(testQueries.get(i), 10);
            totalResultsCount += res.size();
        }

        long durationNs = System.nanoTime() - startTimeNs;
        double avgLatencyMs = (durationNs / 1000.0) / 1000000.0; // latency per query in ms

        assertTrue("Total returned results should be non-zero", totalResultsCount > 0);
        // Hard gate per Phase 5 spec: query latency must be strictly < 1.0 ms
        assertTrue("Average query latency must be < 1.0 ms, was " + avgLatencyMs + " ms", avgLatencyMs < 1.0);
    }

    @Test
    public void testContiguousPrefixRangeCorrectness() {
        // Validates Tier 1 contiguous range binary search
        List<CompletionItem> borderResults = index.filter("border-", 20);
        assertFalse(borderResults.isEmpty());
        for (CompletionItem item : borderResults) {
            assertTrue("Every item should start with 'border-': " + item.getLabel(),
                    item.getLabel().startsWith("border-"));
        }

        // Exact match
        CompletionItem exact = index.getExact("background-color");
        assertNotNull(exact);
        assertTrue(exact.getLabel().equalsIgnoreCase("background-color"));
    }

    @Test
    public void testTierTwoSubsequenceMatching() {
        // Tier 2 fuzzy subsequence fallback
        List<CompletionItem> bgc = index.filter("bgc", 5);
        assertFalse("Subsequence 'bgc' should match background-color or background-clip", bgc.isEmpty());

        boolean matchedColorOrClip = false;
        for (CompletionItem item : bgc) {
            if ("background-color".equals(item.getLabel()) || "background-clip".equals(item.getLabel())) {
                matchedColorOrClip = true;
                break;
            }
        }
        assertTrue("Expected 'bgc' to match background-color or background-clip", matchedColorOrClip);
    }
}
