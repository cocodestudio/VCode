package com.cocode.vcode.ide.core.language.css;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import java.util.List;
import org.junit.Before;
import org.junit.Test;

/**
 * Validates that TextMate CSS snippets for at-rules, layout macros, and utility snippets
 * appear cleanly inside property declarations as well as top-level rule contexts.
 */
public class CssAutoCompleteEngineSnippetTest {

    private CssAutoCompleteEngine engine;

    @Before
    public void setUp() {
        engine = new CssAutoCompleteEngine(null);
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
    public void testAtMediaSnippet() {
        String code = "@media";
        List<CompletionItem> items = engine.getSuggestions(code, code.length());
        assertNotNull(items);
        assertFalse("Completions for '@media' should not be empty", items.isEmpty());
        assertTrue("Typing '@media' should suggest Media Query snippet",
                hasSnippetWithLabelOrFilter(items, "Media Query", "@media"));
    }

    @Test
    public void testAtKeyframesSnippet() {
        String code = "@keyframes";
        List<CompletionItem> items = engine.getSuggestions(code, code.length());
        assertNotNull(items);
        assertFalse(items.isEmpty());
        assertTrue("Typing '@keyframes' should suggest Keyframes Animation snippet",
                hasSnippetWithLabelOrFilter(items, "Keyframes Animation", "@keyframes"));
    }

    @Test
    public void testFlexCenterSnippetInsideRule() {
        String code = ".container {\n    flex-center";
        List<CompletionItem> items = engine.getSuggestions(code, code.length());
        assertNotNull(items);
        assertFalse(items.isEmpty());
        assertTrue("Typing 'flex-center' inside a declaration block should suggest Flex Center snippet",
                hasSnippetWithLabelOrFilter(items, "Flex Center", "flex-center"));
    }

    @Test
    public void testGridLayoutSnippetInsideRule() {
        String code = ".container {\n    grid-layout";
        List<CompletionItem> items = engine.getSuggestions(code, code.length());
        assertNotNull(items);
        assertFalse(items.isEmpty());
        assertTrue("Typing 'grid-layout' inside a declaration block should suggest Grid Center snippet",
                hasSnippetWithLabelOrFilter(items, "Grid Center", "grid-layout"));
    }

    @Test
    public void testClearfixSnippet() {
        String code = ".row {\n    clearfix";
        List<CompletionItem> items = engine.getSuggestions(code, code.length());
        assertNotNull(items);
        assertFalse(items.isEmpty());
        assertTrue("Typing 'clearfix' should suggest Clearfix snippet",
                hasSnippetWithLabelOrFilter(items, "Clearfix", "clearfix"));
    }
}

