package com.cocode.vcode.ide.core.snippet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import java.io.File;
import java.util.List;
import org.junit.Before;
import org.junit.Test;

/**
 * Unit test suite verifying on-demand loading, prefix indexing, and binary caching
 * for official TextMate snippet packs across JavaScript, TypeScript, HTML, CSS, JSON, and Markdown.
 */
public class TextMateSnippetRegistryTest {

    private TextMateSnippetRegistry registry;

    @Before
    public void setUp() {
        registry = TextMateSnippetRegistry.getInstance();
        registry.clearCache();
    }

    @Test
    public void testLoadJavaScriptSnippets() {
        List<TextMateSnippet> snippets = registry.getSnippets("javascript");
        assertNotNull(snippets);
        assertFalse("JavaScript snippets must not be empty", snippets.isEmpty());

        boolean foundFor = false;
        boolean foundFunction = false;
        for (TextMateSnippet s : snippets) {
            if ("for".equals(s.getPrefix())) foundFor = true;
            if ("function".equals(s.getPrefix())) foundFunction = true;
        }
        assertTrue("for snippet must be present", foundFor);
        assertTrue("function snippet must be present", foundFunction);
    }

    @Test
    public void testLoadTypeScriptSnippets() {
        List<TextMateSnippet> snippets = registry.getSnippets("ts");
        assertNotNull(snippets);
        assertFalse(snippets.isEmpty());

        boolean foundInterface = false;
        for (TextMateSnippet s : snippets) {
            if ("interface".equals(s.getPrefix())) foundInterface = true;
        }
        assertTrue("interface snippet must be present in TypeScript", foundInterface);
    }

    @Test
    public void testLoadHtmlSnippets() {
        List<TextMateSnippet> snippets = registry.getSnippets("html");
        assertNotNull(snippets);
        assertFalse(snippets.isEmpty());

        boolean foundHtml5 = false;
        for (TextMateSnippet s : snippets) {
            if ("html5".equals(s.getPrefix()) || "!".equals(s.getPrefix())) {
                foundHtml5 = true;
                assertTrue(s.getBody().contains("<!DOCTYPE html>"));
            }
        }
        assertTrue("html5 boilerplate snippet must be present", foundHtml5);
    }

    @Test
    public void testLoadCssSnippets() {
        List<TextMateSnippet> snippets = registry.getSnippets("css");
        assertNotNull(snippets);
        assertFalse(snippets.isEmpty());

        boolean foundMq = false;
        for (TextMateSnippet s : snippets) {
            if ("mq".equals(s.getPrefix())) foundMq = true;
        }
        assertTrue("mq media query snippet must be present in CSS", foundMq);
    }

    @Test
    public void testLoadJsonSnippets() {
        List<TextMateSnippet> snippets = registry.getSnippets("json");
        assertNotNull(snippets);
        assertFalse(snippets.isEmpty());

        boolean foundPackageJson = false;
        for (TextMateSnippet s : snippets) {
            if ("package.json".equals(s.getPrefix())) foundPackageJson = true;
        }
        assertTrue("package.json snippet must be present in JSON", foundPackageJson);
    }

    @Test
    public void testLoadMarkdownSnippets() {
        List<TextMateSnippet> snippets = registry.getSnippets("markdown");
        assertNotNull(snippets);
        assertFalse(snippets.isEmpty());

        boolean foundTable = false;
        for (TextMateSnippet s : snippets) {
            if ("table".equals(s.getPrefix())) {
                foundTable = true;
                assertTrue(s.getBody().contains("|"));
            }
        }
        assertTrue("table snippet must be present in Markdown", foundTable);
    }

    @Test
    public void testMatchingSnippetsPrefixFiltering() {
        List<CompletionItem> matches = registry.getMatchingSnippets("javascript", "for");
        assertNotNull(matches);
        assertFalse(matches.isEmpty());

        for (CompletionItem item : matches) {
            boolean startsWithFor = item.getLabel().toLowerCase().startsWith("for")
                    || (item.getFilterText() != null && item.getFilterText().toLowerCase().startsWith("for"));
            assertTrue("Prefix must start with 'for': " + (item.getFilterText() != null ? item.getFilterText() : item.getLabel()),
                    startsWithFor);
            assertEquals(CompletionItem.Type.SNIPPET, item.getType());
        }
    }

    @Test
    public void testLanguageIdNormalization() {
        assertEquals("javascript", TextMateSnippetRegistry.normalizeLanguageId("js"));
        assertEquals("javascript", TextMateSnippetRegistry.normalizeLanguageId("JavaScript"));
        assertEquals("typescript", TextMateSnippetRegistry.normalizeLanguageId("ts"));
        assertEquals("html", TextMateSnippetRegistry.normalizeLanguageId("htm"));
        assertEquals("css", TextMateSnippetRegistry.normalizeLanguageId("scss"));
        assertEquals("markdown", TextMateSnippetRegistry.normalizeLanguageId("md"));
    }

    @Test
    public void testBinaryCachePersistenceAndFastReload() throws Exception {
        // Initial load creates in-memory cache and schedules binary cache file
        List<TextMateSnippet> initial = registry.getSnippets("javascript");
        assertNotNull(initial);

        // Allow async I/O to flush binary cache
        Thread.sleep(250);

        assertTrue("Binary cache file must be written for JavaScript", registry.hasBinaryCache("javascript"));

        // Clear memory cache to force reloading from binary cache
        registry.clearCache();

        long start = System.nanoTime();
        List<TextMateSnippet> reloaded = registry.getSnippets("javascript");
        long durationMs = (System.nanoTime() - start) / 1_000_000L;

        assertNotNull(reloaded);
        assertEquals(initial.size(), reloaded.size());

        for (int i = 0; i < initial.size(); i++) {
            assertEquals(initial.get(i).getPrefix(), reloaded.get(i).getPrefix());
            assertEquals(initial.get(i).getBody(), reloaded.get(i).getBody());
        }

        assertTrue("Reloading from binary cache should be fast, took " + durationMs + "ms", durationMs < 500);
    }

    @Test
    public void testMatchingSnippetsWithFilterText() {
        // Query snippets via their trigger prefix
        List<CompletionItem> jsMatches = registry.getMatchingSnippets("javascript", "clg");
        assertNotNull(jsMatches);
        assertFalse("clg prefix must match Console Log snippet", jsMatches.isEmpty());
        assertEquals("clg", jsMatches.get(0).getFilterText());

        List<CompletionItem> htmlMatches = registry.getMatchingSnippets("html", "html5");
        assertNotNull(htmlMatches);
        assertFalse("html5 prefix must match HTML5 snippet", htmlMatches.isEmpty());

        List<CompletionItem> cssMatches = registry.getMatchingSnippets("css", "@media");
        assertNotNull(cssMatches);
        assertFalse("@media prefix must match Media Query snippet", cssMatches.isEmpty());
    }

    @Test
    public void testNewSnippetAliasesLoaded() {
        List<TextMateSnippet> jsSnippets = registry.getSnippets("javascript");
        boolean foundClg = false;
        boolean foundProm = false;
        boolean foundIm = false;
        for (TextMateSnippet s : jsSnippets) {
            if ("clg".equals(s.getPrefix())) foundClg = true;
            if ("prom".equals(s.getPrefix())) foundProm = true;
            if ("im".equals(s.getPrefix())) foundIm = true;
        }
        assertTrue("clg must be present in JS", foundClg);
        assertTrue("prom must be present in JS", foundProm);
        assertTrue("im must be present in JS", foundIm);

        List<TextMateSnippet> htmlSnippets = registry.getSnippets("html");
        boolean foundDoctype = false;
        boolean foundViewport = false;
        for (TextMateSnippet s : htmlSnippets) {
            if ("doctype".equals(s.getPrefix())) foundDoctype = true;
            if ("viewport".equals(s.getPrefix())) foundViewport = true;
        }
        assertTrue("doctype must be present in HTML", foundDoctype);
        assertTrue("viewport must be present in HTML", foundViewport);

        List<TextMateSnippet> cssSnippets = registry.getSnippets("css");
        boolean foundMedia = false;
        boolean foundFlexCenter = false;
        boolean foundClearfix = false;
        for (TextMateSnippet s : cssSnippets) {
            if ("@media".equals(s.getPrefix())) foundMedia = true;
            if ("flex-center".equals(s.getPrefix())) foundFlexCenter = true;
            if ("clearfix".equals(s.getPrefix())) foundClearfix = true;
        }
        assertTrue("@media must be present in CSS", foundMedia);
        assertTrue("flex-center must be present in CSS", foundFlexCenter);
        assertTrue("clearfix must be present in CSS", foundClearfix);
    }
}

