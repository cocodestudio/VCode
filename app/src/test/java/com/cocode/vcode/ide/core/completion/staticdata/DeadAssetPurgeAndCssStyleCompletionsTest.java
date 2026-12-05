package com.cocode.vcode.ide.core.completion.staticdata;

import android.content.Context;

import com.cocode.vcode.ide.core.diagnostic.util.KnownElements;
import com.cocode.vcode.ide.core.language.css.CssDefinitions;
import com.cocode.vcode.ide.core.language.html.HtmlDefinitions;
import com.cocode.vcode.ide.core.language.js.JsAutoCompleteEngine;
import com.cocode.vcode.ide.core.language.js.JsStandardLibrary;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.utils.ColorParser;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Validates the retirement of dead asset fallback branches and confirms that
 * JavaScript element.style completions reliably surface the complete CSS specification.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30)
public class DeadAssetPurgeAndCssStyleCompletionsTest {

    private Context context;

    @Before
    public void setUp() {
        StaticCompletionLoader.resetForTest();
        StaticAssetReader.resetForTest();
        JsAutoCompleteEngine.resetForTest();
        KnownElements.resetForTest();
        context = RuntimeEnvironment.getApplication();
        StaticAssetReader.setAssetProvider(new com.cocode.vcode.ide.platform.AndroidAssetProvider(context));
    }

    @After
    public void tearDown() {
        StaticCompletionLoader.resetForTest();
        StaticAssetReader.resetForTest();
        JsAutoCompleteEngine.resetForTest();
        KnownElements.resetForTest();
    }

    @Test
    public void testCssStyleItemsContainCompleteSpecification() {
        List<CompletionItem> items = JsAutoCompleteEngine.getCssStyleItems();
        assertNotNull("CSS style items must not be null", items);
        // Unified CSS spec contains 888 properties (606 non-vendor-prefixed + 282 vendor-prefixed) plus methods and core properties
        assertTrue("Expected full CSS property set (found: " + items.size() + ")", items.size() >= 600);

        Set<String> labels = new HashSet<>();
        CompletionItem bgItem = null;
        for (CompletionItem item : items) {
            labels.add(item.getLabel());
            if ("backgroundColor".equals(item.getLabel())) {
                bgItem = item;
            }
        }

        // Methods on CSSStyleDeclaration
        assertTrue("Must include setProperty method", labels.contains("setProperty"));
        assertTrue("Must include getPropertyValue method", labels.contains("getPropertyValue"));
        assertTrue("Must include removeProperty method", labels.contains("removeProperty"));
        assertTrue("Must include item method", labels.contains("item"));

        // Properties on CSSStyleDeclaration
        assertTrue("Must include cssText property", labels.contains("cssText"));
        assertTrue("Must include length property", labels.contains("length"));

        // Common camelCase CSS properties
        assertTrue("Must include backgroundColor", labels.contains("backgroundColor"));
        assertTrue("Must include borderRadius", labels.contains("borderRadius"));
        assertTrue("Must include backdropFilter", labels.contains("backdropFilter"));
        assertTrue("Must include accentColor", labels.contains("accentColor"));
        assertTrue("Must include display", labels.contains("display"));
        assertTrue("Must include opacity", labels.contains("opacity"));
        assertTrue("Must include transform", labels.contains("transform"));

        // Vendor prefixes should be filtered out
        for (String label : labels) {
            assertFalse("Vendor prefixed property should be omitted: " + label, label.startsWith("-"));
        }

        // Check documentation attachment
        assertNotNull("backgroundColor item should exist", bgItem);
        assertTrue("backgroundColor should carry documentation",
                bgItem.getDocumentation() != null && !bgItem.getDocumentation().isEmpty());
    }

    @Test
    public void testJavaScriptElementStyleCompletionSuggestions() {
        JsAutoCompleteEngine engine = new JsAutoCompleteEngine(null);
        String code = "const el = document.createElement('div'); el.style.";
        int offset = code.length();

        List<CompletionItem> suggestions = engine.getSuggestions(code, offset);
        assertNotNull(suggestions);
        assertFalse(suggestions.isEmpty());

        Set<String> labels = new HashSet<>();
        for (CompletionItem item : suggestions) {
            labels.add(item.getLabel());
        }

        assertTrue("Suggestions must include backgroundColor", labels.contains("backgroundColor"));
        assertTrue("Suggestions must include borderRadius", labels.contains("borderRadius"));
        assertTrue("Suggestions must include color", labels.contains("color"));
    }

    @Test
    public void testKnownElementsLoadsFromUnifiedSpecification() {
        KnownElements.ensureLoaded();

        assertFalse("KnownElements JS_GLOBALS must not be empty", KnownElements.JS_GLOBALS.isEmpty());
        assertTrue("JS_GLOBALS must contain standard objects", KnownElements.JS_GLOBALS.contains("Math"));
        assertTrue("JS_GLOBALS must contain JSON", KnownElements.JS_GLOBALS.contains("JSON"));
        assertTrue("JS_GLOBALS must contain Promise", KnownElements.JS_GLOBALS.contains("Promise"));
        assertTrue("JS_GLOBALS must contain Array", KnownElements.JS_GLOBALS.contains("Array"));

        assertFalse("KnownElements ASYNC_APIS must not be empty", KnownElements.ASYNC_APIS.isEmpty());
        assertTrue("ASYNC_APIS must contain fetch", KnownElements.ASYNC_APIS.contains("fetch"));
        assertTrue("ASYNC_APIS must contain setTimeout", KnownElements.ASYNC_APIS.contains("setTimeout"));
    }

    @Test
    public void testCssDefinitionsLoadsFromUnifiedSpecification() {
        CssDefinitions.loadCssDefinitions();

        assertFalse("CssDefinitions PSEUDO_ITEMS must not be empty", CssDefinitions.PSEUDO_ITEMS.isEmpty());
        assertFalse("CssDefinitions AT_RULE_ITEMS must not be empty", CssDefinitions.AT_RULE_ITEMS.isEmpty());
        assertFalse("CssDefinitions MEDIA_KEYWORDS must not be empty", CssDefinitions.MEDIA_KEYWORDS.isEmpty());
        assertFalse("CssDefinitions MEDIA_FEATURES must not be empty", CssDefinitions.MEDIA_FEATURES.isEmpty());

        Set<String> pseudos = new HashSet<>();
        for (CompletionItem item : CssDefinitions.PSEUDO_ITEMS) {
            pseudos.add(item.getLabel());
        }
        assertTrue("Pseudos must contain :hover", pseudos.contains(":hover"));
        assertTrue("Pseudos must contain :focus", pseudos.contains(":focus"));

        Set<String> mediaFeats = new HashSet<>();
        for (CssDefinitions.MediaFeatureEntry mf : CssDefinitions.MEDIA_FEATURES) {
            mediaFeats.add(mf.label);
        }
        assertTrue("Media features must contain max-width", mediaFeats.contains("max-width"));
        assertTrue("Media features must contain min-width", mediaFeats.contains("min-width"));
    }

    @Test
    public void testHtmlDefinitionsLoadsFromUnifiedSpecification() {
        HtmlDefinitions.loadHtmlDefinitions();

        assertFalse("HtmlDefinitions GLOBAL_ATTRS must not be empty", HtmlDefinitions.GLOBAL_ATTRS.isEmpty());
        assertFalse("HtmlDefinitions EVENT_ATTRS must not be empty", HtmlDefinitions.EVENT_ATTRS.isEmpty());
        assertFalse("HtmlDefinitions DOCTYPE_ITEMS must not be empty", HtmlDefinitions.DOCTYPE_ITEMS.isEmpty());
        assertFalse("HtmlDefinitions ENTITY_ITEMS must not be empty", HtmlDefinitions.ENTITY_ITEMS.isEmpty());
        assertFalse("HtmlDefinitions ATTR_VALUES must not be empty", HtmlDefinitions.ATTR_VALUES.isEmpty());

        Set<String> attrs = new HashSet<>();
        for (CompletionItem item : HtmlDefinitions.GLOBAL_ATTRS) {
            attrs.add(item.getLabel());
        }
        assertTrue("Global attributes must contain class", attrs.contains("class"));
        assertTrue("Global attributes must contain id", attrs.contains("id"));
        assertTrue("Global attributes must contain style", attrs.contains("style"));
    }

    @Test
    public void testColorParserLoadsFromUnifiedSpecification() {
        Integer red = ColorParser.parse("red");
        assertNotNull("Named color 'red' must resolve", red);
        assertEquals(0xFFFF0000, red.intValue());

        Integer blue = ColorParser.parse("blue");
        assertNotNull("Named color 'blue' must resolve", blue);
        assertEquals(0xFF0000FF, blue.intValue());

        Integer transparent = ColorParser.parse("transparent");
        assertNotNull("Named color 'transparent' must resolve", transparent);
        assertEquals(0, transparent.intValue());
    }

    @Test
    public void testJsStandardLibraryLoadsFromUnifiedSpecification() {
        JsStandardLibrary.reloadForTest();

        String[] arrayMethods = JsStandardLibrary.PROTOTYPE_METHODS.get("array");
        assertNotNull("Array prototype methods must not be null", arrayMethods);
        assertTrue("Array prototype methods must not be empty", arrayMethods.length > 0);

        Set<String> methods = new HashSet<>();
        for (String m : arrayMethods) methods.add(m);
        assertTrue("Array methods must contain map", methods.contains("map"));
        assertTrue("Array methods must contain filter", methods.contains("filter"));
        assertTrue("Array methods must contain reduce", methods.contains("reduce"));
    }

    @Test
    public void testBuiltinTypeTableLoadsFromUnifiedSpecification() {
        JsAutoCompleteEngine.loadBuiltinTypeTable();
        String returnType = JsAutoCompleteEngine.getBuiltinType("@STRING", "split");
        assertEquals("@ARRAY_OF_STRING", returnType);
    }
}

