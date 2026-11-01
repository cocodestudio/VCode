package com.cocode.vcode.ide.core.snippet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.core.model.CompletionItem;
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
            assertTrue("Prefix must start with 'for': " + item.getLabel(),
                    item.getLabel().toLowerCase().startsWith("for"));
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
}

