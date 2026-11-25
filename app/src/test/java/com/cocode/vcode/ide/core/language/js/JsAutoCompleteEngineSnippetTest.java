package com.cocode.vcode.ide.core.language.js;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import java.util.List;
import org.junit.Before;
import org.junit.Test;

/**
 * Verifies that official TextMate snippets for JavaScript are wired into the
 * suggestion pipeline and properly surfaced for common developer abbreviations.
 */
public class JsAutoCompleteEngineSnippetTest {

    private JsAutoCompleteEngine engine;

    @Before
    public void setUp() {
        engine = new JsAutoCompleteEngine(null);
    }

    private boolean hasSnippetWithLabelOrFilter(List<CompletionItem> items, String expectedLabel, String expectedFilter) {
        if (items == null) return false;
        for (CompletionItem item : items) {
            boolean labelMatches = expectedLabel != null && expectedLabel.equals(item.getLabel());
            boolean filterMatches = expectedFilter != null && expectedFilter.equals(item.getFilterText());
            if ((labelMatches || filterMatches) && item.getType() == CompletionItem.Type.SNIPPET) {
                return true;
            }
        }
        return false;
    }

    @Test
    public void testConsoleLogSnippetTrigger() {
        String code = "clg";
        List<CompletionItem> items = engine.getSuggestions(code, code.length());
        assertNotNull(items);
        assertFalse("Completions for 'clg' should not be empty", items.isEmpty());
        assertTrue("Typing 'clg' should surface Console Log snippet",
                hasSnippetWithLabelOrFilter(items, "Console Log", "clg"));
    }

    @Test
    public void testArrowFunctionSnippetTrigger() {
        String code = "afn";
        List<CompletionItem> items = engine.getSuggestions(code, code.length());
        assertNotNull(items);
        assertFalse(items.isEmpty());
        assertTrue("Typing 'afn' should surface Arrow Function snippet",
                hasSnippetWithLabelOrFilter(items, "Arrow Function", "afn"));
    }

    @Test
    public void testForOfLoopSnippetTrigger() {
        String code = "forof";
        List<CompletionItem> items = engine.getSuggestions(code, code.length());
        assertNotNull(items);
        assertFalse(items.isEmpty());
        assertTrue("Typing 'forof' should surface For-of Loop snippet",
                hasSnippetWithLabelOrFilter(items, "For-of Loop", "forof"));
    }

    @Test
    public void testPromiseSnippetTrigger() {
        String code = "prom";
        List<CompletionItem> items = engine.getSuggestions(code, code.length());
        assertNotNull(items);
        assertFalse(items.isEmpty());
        assertTrue("Typing 'prom' should surface Promise Constructor snippet",
                hasSnippetWithLabelOrFilter(items, "Promise Constructor", "prom"));
    }

    @Test
    public void testImportSnippetTrigger() {
        String code = "im";
        List<CompletionItem> items = engine.getSuggestions(code, code.length());
        assertNotNull(items);
        assertFalse(items.isEmpty());
        assertTrue("Typing 'im' should surface Import Named snippet",
                hasSnippetWithLabelOrFilter(items, "Import Named", "im"));
    }
}

