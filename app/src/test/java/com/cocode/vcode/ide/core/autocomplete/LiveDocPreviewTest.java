package com.cocode.vcode.ide.core.autocomplete;

import android.content.Context;
import android.text.Spanned;

import com.cocode.vcode.ide.core.completion.staticdata.CssStaticCompletionDispatcher;
import com.cocode.vcode.ide.core.completion.staticdata.HtmlStaticCompletionDispatcher;
import com.cocode.vcode.ide.core.completion.staticdata.JsStaticCompletionDispatcher;
import com.cocode.vcode.ide.core.completion.staticdata.StaticAssetReader;
import com.cocode.vcode.ide.core.language.js.JsAutoCompleteEngine;
import com.cocode.vcode.ide.core.language.js.JsStandardLibrary;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.ui.util.UiUtils;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Validates the live documentation model on {@link CompletionItem}, documentation
 * population across HTML/CSS/JS dispatchers, user JSDoc extraction, and markdown rendering.
 */
@RunWith(RobolectricTestRunner.class)
public class LiveDocPreviewTest {

    private Context context;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        StaticAssetReader.setAssetProvider(new com.cocode.vcode.ide.platform.AndroidAssetProvider(context));
        JsStandardLibrary.reloadForTest();
        HtmlStaticCompletionDispatcher.clearCachesForTest();
        CssStaticCompletionDispatcher.clearCachesForTest();
        JsStaticCompletionDispatcher.clearCachesForTest();
    }

    @Test
    public void testCompletionItemDocumentationChainingAndDocInteroperability() {
        CompletionItem item = new CompletionItem("test", "test()", "Method", CompletionItem.Type.FUNCTION, 0);

        // Fluent chaining
        CompletionItem chained = item.setDocumentation("Sample rich documentation");
        assertEquals(item, chained);
        assertEquals("Sample rich documentation", item.getDocumentation());
        assertEquals("Sample rich documentation", item.getDoc());

        // Backward compatibility via setDoc
        item.setDoc("Legacy doc string");
        assertEquals("Legacy doc string", item.getDoc());
        assertEquals("Legacy doc string", item.getDocumentation());

        // Copy constructor preservation
        CompletionItem copy = new CompletionItem(item);
        assertEquals("Legacy doc string", copy.getDocumentation());
        assertEquals("Legacy doc string", copy.getDoc());
    }

    @Test
    public void testHtmlStaticCompletionDocumentation() {
        List<CompletionItem> tagItems = HtmlStaticCompletionDispatcher.buildCompletions(
                HtmlStaticCompletionDispatcher.Position.TAG_NAME, "<", 1);
        assertNotNull(tagItems);
        assertFalse(tagItems.isEmpty());

        CompletionItem anchorTag = null;
        for (CompletionItem ci : tagItems) {
            if ("a".equalsIgnoreCase(ci.getLabel())) {
                anchorTag = ci;
                break;
            }
        }
        assertNotNull("Tag 'a' should be suggested", anchorTag);
        assertNotNull("Tag 'a' should have documentation attached", anchorTag.getDocumentation());
        assertTrue("Documentation should contain MDN link", anchorTag.getDocumentation().contains("MDN Reference"));

        // Attribute completions for '<a '
        String html = "<a ";
        List<CompletionItem> attrItems = HtmlStaticCompletionDispatcher.buildCompletions(
                HtmlStaticCompletionDispatcher.Position.ATTRIBUTE_NAME, html, html.length());
        assertNotNull(attrItems);
        assertFalse(attrItems.isEmpty());

        CompletionItem hrefAttr = null;
        for (CompletionItem ci : attrItems) {
            if ("href".equalsIgnoreCase(ci.getLabel())) {
                hrefAttr = ci;
                break;
            }
        }
        assertNotNull("Attribute 'href' should be suggested", hrefAttr);
        assertNotNull("Attribute 'href' should have documentation attached", hrefAttr.getDocumentation());
    }

    @Test
    public void testCssStaticCompletionDocumentation() {
        List<CompletionItem> propItems = CssStaticCompletionDispatcher.buildCompletions(
                CssStaticCompletionDispatcher.Position.PROPERTY_NAME, "body { ", 7);
        assertNotNull(propItems);
        assertFalse(propItems.isEmpty());

        CompletionItem colorProp = null;
        for (CompletionItem ci : propItems) {
            if ("color".equalsIgnoreCase(ci.getLabel())) {
                colorProp = ci;
                break;
            }
        }
        assertNotNull("CSS property 'color' should be suggested", colorProp);
        assertNotNull("CSS property 'color' should have documentation attached", colorProp.getDocumentation());
        assertTrue(colorProp.getDocumentation().contains("color"));
    }

    @Test
    public void testJsStaticCompletionDocumentation() {
        List<CompletionItem> kwItems = JsStaticCompletionDispatcher.buildCompletions();
        assertNotNull(kwItems);
        assertFalse(kwItems.isEmpty());

        CompletionItem returnKw = null;
        for (CompletionItem ci : kwItems) {
            if ("return".equalsIgnoreCase(ci.getLabel())) {
                returnKw = ci;
                break;
            }
        }
        assertNotNull("JS keyword 'return' should be suggested", returnKw);
        assertNotNull("JS keyword 'return' should have documentation attached", returnKw.getDocumentation());
        assertTrue(returnKw.getDocumentation().contains("return"));
    }

    @Test
    public void testJsPrototypeMemberDocumentation() {
        JsAutoCompleteEngine engine = new JsAutoCompleteEngine(context);
        String code = "const arr = [1, 2, 3];\narr.ma";
        List<CompletionItem> items = engine.getSuggestions(code, code.length());
        assertNotNull(items);

        CompletionItem mapItem = null;
        for (CompletionItem ci : items) {
            if ("map".equalsIgnoreCase(ci.getLabel())) {
                mapItem = ci;
                break;
            }
        }
        assertNotNull("Array method 'map' should be suggested", mapItem);
        assertNotNull("Array method 'map' should have documentation attached", mapItem.getDocumentation());
        assertTrue("Documentation should contain method information or description",
                mapItem.getDocumentation().toLowerCase().contains("map") || mapItem.getDocumentation().toLowerCase().contains("callback"));
    }

    @Test
    public void testUserCodeJsDocCompletionDocumentation() {
        JsAutoCompleteEngine engine = new JsAutoCompleteEngine(context);
        String code = "/**\n"
                + " * Calculates discount for order.\n"
                + " * @param {number} total Order total\n"
                + " * @returns {number} Final discounted amount\n"
                + " */\n"
                + "function calculateDiscount(total) {\n"
                + "    return total * 0.9;\n"
                + "}\n"
                + "calc";
        int cursor = code.length();

        List<CompletionItem> items = engine.getSuggestions(code, cursor);
        assertNotNull(items);

        CompletionItem calcItem = null;
        for (CompletionItem ci : items) {
            if ("calculateDiscount".equalsIgnoreCase(ci.getLabel())) {
                calcItem = ci;
                break;
            }
        }
        assertNotNull("User function 'calculateDiscount' should be suggested", calcItem);
        assertNotNull("User function should have live documentation attached", calcItem.getDocumentation());
        assertTrue("Documentation should contain description",
                calcItem.getDocumentation().contains("Calculates discount for order."));
        assertTrue("Documentation should contain parameter info",
                calcItem.getDocumentation().contains("@param"));
    }

    @Test
    public void testUiUtilsMarkdownParsing() {
        String markdown = "### `addEventListener`\n\n"
                + "Sets up a function that will be called whenever the specified event is delivered to the target.\n\n"
                + "**Parameters:** `type`, `listener`\n\n"
                + "[MDN Reference](https://developer.mozilla.org/docs/Web/API/EventTarget/addEventListener)";

        Spanned spanned = UiUtils.parseMarkdownToSpanned(context, markdown);
        assertNotNull(spanned);
        String renderedText = spanned.toString();
        assertTrue(renderedText.contains("addEventListener"));
        assertTrue(renderedText.contains("Sets up a function"));
        assertTrue(renderedText.contains("Parameters:"));
        assertTrue(renderedText.contains("MDN Reference"));
    }
}
