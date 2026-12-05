package com.cocode.vcode.ide.core.language.html;

import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.views.AutoCompletePopup;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying HTML tag and attribute digit continuations (e.g. &lt;h -&gt; &lt;h2).
 * Guards against premature popup dismissal and ensures accurate replacement ranges across edits.
 */
public class HtmlTagContinuationTest {

    @Test
    public void testExtractHtmlTagNamePrefixWithDigitsAndHyphens() {
        String code1 = "<div><h2";
        assertEquals("h2", HtmlAutoCompleteEngine.extractHtmlTagNamePrefix(code1, code1.length()));

        String code2 = "<div><h1";
        assertEquals("h1", HtmlAutoCompleteEngine.extractHtmlTagNamePrefix(code2, code2.length()));

        String code3 = "<custom-el2";
        assertEquals("custom-el2", HtmlAutoCompleteEngine.extractHtmlTagNamePrefix(code3, code3.length()));

        String code4 = "<div><h";
        assertEquals("h", HtmlAutoCompleteEngine.extractHtmlTagNamePrefix(code4, code4.length()));
    }

    @Test
    public void testExtractHtmlAttributePrefixWithDigitsAndHyphens() {
        String code1 = "<div data-v2";
        assertEquals("data-v2", HtmlAutoCompleteEngine.extractHtmlAttributePrefix(code1, code1.length()));

        String code2 = "<div aria-col2";
        assertEquals("aria-col2", HtmlAutoCompleteEngine.extractHtmlAttributePrefix(code2, code2.length()));

        String code3 = "<svg xml:lang";
        assertEquals("xml:lang", HtmlAutoCompleteEngine.extractHtmlAttributePrefix(code3, code3.length()));
    }

    @Test
    public void testHtmlTagSuggestionsOnDigitContinuation() {
        HtmlAutoCompleteEngine engine = new HtmlAutoCompleteEngine(null);
        String code = "<div>\n  <h2";
        int cursor = code.length();

        List<CompletionItem> items = engine.getSuggestions(code, cursor);
        assertNotNull("Tag completions should not be null", items);
        assertFalse("Tag completions should not be empty for <h2", items.isEmpty());

        CompletionItem h2Item = null;
        for (CompletionItem item : items) {
            if ("h2".equals(item.getLabel())) {
                h2Item = item;
                break;
            }
        }
        assertNotNull("Tag 'h2' must be present in suggestion list", h2Item);
        // Replace length must cover '<h2' (3 characters) when insertText includes the opening bracket
        if (h2Item.getInsertText() != null && h2Item.getInsertText().startsWith("<")) {
            assertEquals(3, h2Item.getReplaceLength());
        } else {
            assertEquals(2, h2Item.getReplaceLength());
        }
    }

    @Test
    public void testPopupFilterAndRankPreservesTagMatchAcrossDigitTyping() {
        // Simulate initial popup shown for "<h"
        List<CompletionItem> sourceItems = new ArrayList<>();
        CompletionItem h1 = new CompletionItem("h1", "<h1>$0</h1>", "HTML Tag", CompletionItem.Type.TAG, 0);
        h1.setReplaceLength(2); // replaces '<h'
        CompletionItem h2 = new CompletionItem("h2", "<h2>$0</h2>", "HTML Tag", CompletionItem.Type.TAG, 0);
        h2.setReplaceLength(2); // replaces '<h'
        CompletionItem head = new CompletionItem("head", "<head>$0</head>", "HTML Tag", CompletionItem.Type.TAG, 0);
        head.setReplaceLength(2);

        sourceItems.add(h1);
        sourceItems.add(h2);
        sourceItems.add(head);

        // Typing '2' transitions prefix from "h" to "h2"
        List<CompletionItem> filtered = AutoCompletePopup.filterAndRankItems(
                sourceItems, "h2", "h", 10, 9);

        assertFalse("Filtered list must not be empty when exact match exists", filtered.isEmpty());
        CompletionItem top = filtered.get(0);
        assertEquals("Top matched item must be 'h2'", "h2", top.getLabel());
        assertEquals("Replace length must be updated to 3 to replace '<h2'", 3, top.getReplaceLength());

        // Backspacing back to "h" restores replaceLength to 2
        List<CompletionItem> backspaced = AutoCompletePopup.filterAndRankItems(
                sourceItems, "h", "h", 9, 9);
        assertFalse("Filtered list on backspace must remain populated", backspaced.isEmpty());
        for (CompletionItem item : backspaced) {
            if ("h2".equals(item.getLabel())) {
                assertEquals("Replace length on backspace must restore to 2", 2, item.getReplaceLength());
            }
        }
    }

    @Test
    public void testHtmlTagSuggestionsOnHeAndHead() {
        HtmlAutoCompleteEngine engine = new HtmlAutoCompleteEngine(null);
        String fullDoc = "<!DOCTYPE html>\n<html>\n<head>\n  <link rel=\"stylesheet\" href=\"styles.css\">\n</head>\n<body>\n  <div id=\"root\">\n    ";
        String docHe = fullDoc + "<he\n  </div>\n</body>\n</html>\n";
        int cursorHe = fullDoc.length() + 3; // cursor right after '<he'
        List<CompletionItem> itemsHe = engine.getSuggestions(docHe, cursorHe);
        System.out.println("DEBUG itemsHe count: " + (itemsHe != null ? itemsHe.size() : "null"));
        if (itemsHe != null) {
            for (CompletionItem ci : itemsHe) {
                System.out.println("  DEBUG itemHe: " + ci.getLabel());
            }
        }
        assertNotNull("Tag completions for <he should not be null", itemsHe);
        assertFalse("Tag completions for <he should not be empty", itemsHe.isEmpty());

        String docHead = fullDoc + "<head\n  </div>\n</body>\n</html>\n";
        int cursorHead = fullDoc.length() + 5; // cursor right after '<head'
        List<CompletionItem> itemsHead = engine.getSuggestions(docHead, cursorHead);
        System.out.println("DEBUG itemsHead count: " + (itemsHead != null ? itemsHead.size() : "null"));
        assertNotNull("Tag completions for <head should not be null", itemsHead);
        assertFalse("Tag completions for <head should not be empty", itemsHead.isEmpty());
    }
}
