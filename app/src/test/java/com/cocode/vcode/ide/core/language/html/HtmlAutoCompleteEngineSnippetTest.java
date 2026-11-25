package com.cocode.vcode.ide.core.language.html;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import java.util.List;
import org.junit.Before;
import org.junit.Test;

/**
 * Validates that TextMate HTML snippets are accessible at both document root
 * and opening tag positions when abbreviations like html5, linkCss, or scriptSrc are typed.
 */
public class HtmlAutoCompleteEngineSnippetTest {

    private HtmlAutoCompleteEngine engine;

    @Before
    public void setUp() {
        engine = new HtmlAutoCompleteEngine(null);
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
    public void testHtml5BoilerplateAtRootDocument() {
        String code = "html5";
        List<CompletionItem> items = engine.getSuggestions(code, code.length());
        assertNotNull(items);
        assertFalse("Completions for 'html5' should not be empty", items.isEmpty());
        assertTrue("Typing 'html5' at root document level should suggest HTML5 boilerplate snippet",
                hasSnippetWithLabelOrFilter(items, "HTML5 Boilerplate", "html5"));
    }

    @Test
    public void testHtml5BoilerplateWithAngleBracket() {
        String code = "<html5";
        List<CompletionItem> items = engine.getSuggestions(code, code.length());
        assertNotNull(items);
        assertFalse(items.isEmpty());
        assertTrue("Typing '<html5' should suggest HTML5 boilerplate snippet",
                hasSnippetWithLabelOrFilter(items, "HTML5 Boilerplate", "html5"));
    }

    @Test
    public void testLinkCssSnippetTrigger() {
        String code = "linkCss";
        List<CompletionItem> items = engine.getSuggestions(code, code.length());
        assertNotNull(items);
        assertFalse(items.isEmpty());
        assertTrue("Typing 'linkCss' should suggest Link CSS snippet",
                hasSnippetWithLabelOrFilter(items, "Link CSS", "linkCss"));
    }

    @Test
    public void testScriptSrcSnippetTrigger() {
        String code = "scriptSrc";
        List<CompletionItem> items = engine.getSuggestions(code, code.length());
        assertNotNull(items);
        assertFalse(items.isEmpty());
        assertTrue("Typing 'scriptSrc' should suggest External Script snippet",
                hasSnippetWithLabelOrFilter(items, "External Script", "scriptSrc"));
    }

    @Test
    public void testViewportMetaSnippetTrigger() {
        String code = "viewport";
        List<CompletionItem> items = engine.getSuggestions(code, code.length());
        assertNotNull(items);
        assertFalse(items.isEmpty());
        assertTrue("Typing 'viewport' should suggest Meta Viewport snippet",
                hasSnippetWithLabelOrFilter(items, "Meta Viewport", "viewport"));
    }

    @Test
    public void testDoctypeSnippetTrigger() {
        String code = "doctype";
        List<CompletionItem> items = engine.getSuggestions(code, code.length());
        assertNotNull(items);
        assertFalse(items.isEmpty());
        assertTrue("Typing 'doctype' should suggest HTML5 boilerplate snippet",
                hasSnippetWithLabelOrFilter(items, "HTML5 Boilerplate", "doctype"));
    }
}

