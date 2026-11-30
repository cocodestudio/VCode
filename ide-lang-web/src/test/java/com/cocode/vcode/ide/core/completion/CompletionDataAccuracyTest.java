package com.cocode.vcode.ide.core.completion;

import com.cocode.vcode.ide.core.completion.staticdata.StaticAssetReader;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionItem;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.completion.staticdata.StreamingCompletionReader;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.io.InputStream;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Accuracy audit and schema validation test for restructured completion datasets.
 *
 * <p>Validates adherence to W3C/WHATWG HTML Living Standard, W3C CSS Specifications (Level 4),
 * and ECMAScript 2024 standard library definitions. Verifies streaming deserialization and
 * lazy documentation resolve indices.
 */
public class CompletionDataAccuracyTest {

    @Before
    public void setUp() {
        StaticCompletionLoader.resetForTest();
        StaticAssetReader.resetForTest();
    }

    @After
    public void tearDown() {
        StaticCompletionLoader.resetForTest();
        StaticAssetReader.resetForTest();
    }

    @Test
    public void testHtmlTagsAccuracyAndSchema() {
        StaticCompletionItem[] tags = StaticCompletionLoader.getHtmlTags();
        assertNotNull("HTML tags array must not be null", tags);
        assertTrue("HTML tags dataset must contain standard elements, found: " + tags.length, tags.length >= 80);

        Set<String> tagNames = new HashSet<>();
        for (StaticCompletionItem item : tags) {
            assertNotNull("Tag label cannot be null", item.label);
            assertFalse("Tag label cannot be empty", item.label.trim().isEmpty());
            tagNames.add(item.label.toLowerCase());
        }

        // Essential HTML5 elements
        String[] essentialTags = {
                "html", "head", "body", "title", "meta", "link", "script", "style",
                "div", "span", "p", "a", "button", "input", "form", "textarea", "select",
                "table", "tr", "td", "th", "thead", "tbody", "ul", "ol", "li",
                "header", "footer", "nav", "main", "section", "article", "aside",
                "img", "video", "audio", "source", "canvas", "svg", "dialog", "template"
        };

        for (String expected : essentialTags) {
            assertTrue("Expected HTML element '" + expected + "' must be present in html_tags.json",
                    tagNames.contains(expected));
        }

        // Global attributes
        String[] globalAttrs = StaticCompletionLoader.getHtmlGlobalAttributes();
        assertNotNull(globalAttrs);
        assertTrue(globalAttrs.length > 0);
        Set<String> globalSet = new HashSet<>();
        for (String g : globalAttrs) globalSet.add(g.toLowerCase());
        assertTrue("Global attributes must include 'id'", globalSet.contains("id"));
        assertTrue("Global attributes must include 'class'", globalSet.contains("class"));
        assertTrue("Global attributes must include 'style'", globalSet.contains("style"));
    }

    @Test
    public void testHtmlAttributesAccuracyAndSchema() {
        List<StreamingCompletionReader.HtmlAttributeEntry> attrs = StaticCompletionLoader.getHtmlAttributes();
        assertNotNull("HTML attributes list must not be null", attrs);
        assertFalse("HTML attributes dataset must not be empty", attrs.isEmpty());

        Set<String> attrNames = new HashSet<>();
        for (StreamingCompletionReader.HtmlAttributeEntry attr : attrs) {
            assertNotNull(attr.attribute);
            attrNames.add(attr.attribute.toLowerCase());
        }

        String[] essentialAttrs = {
                "id", "class", "style", "title", "role", "href", "src", "alt", "type",
                "rel", "target", "loading", "width", "height", "placeholder", "value",
                "aria-hidden", "aria-label", "tabindex"
        };

        for (String expected : essentialAttrs) {
            assertTrue("Expected HTML attribute '" + expected + "' must be present in html_attributes.json",
                    attrNames.contains(expected));
        }
    }

    @Test
    public void testCssPropertiesAccuracyAndSchema() {
        StaticCompletionItem[] props = StaticCompletionLoader.getCssProperties();
        assertNotNull("CSS properties array must not be null", props);
        assertTrue("CSS properties dataset must contain standard properties, found: " + props.length, props.length >= 100);

        Set<String> propNames = new HashSet<>();
        for (StaticCompletionItem item : props) {
            assertNotNull("Property label cannot be null", item.label);
            propNames.add(item.label.toLowerCase());
        }

        String[] essentialProps = {
                "align-items", "background", "background-color", "border", "border-radius",
                "box-shadow", "box-sizing", "color", "cursor", "display", "flex",
                "flex-direction", "font-family", "font-size", "font-weight", "gap",
                "grid-template-columns", "height", "justify-content", "margin", "opacity",
                "overflow", "padding", "position", "text-align", "transform", "transition",
                "width", "z-index"
        };

        for (String expected : essentialProps) {
            assertTrue("Expected CSS property '" + expected + "' must be present in css_properties.json",
                    propNames.contains(expected));
        }

        // acceptsColor audit
        StaticCompletionItem colorItem = StaticCompletionLoader.getCssProperty("color");
        assertNotNull("Property 'color' must exist", colorItem);
        assertTrue("Property 'color' must accept color values", colorItem.acceptsColor);

        StaticCompletionItem bgColorItem = StaticCompletionLoader.getCssProperty("background-color");
        assertNotNull("Property 'background-color' must exist", bgColorItem);
        assertTrue("Property 'background-color' must accept color values", bgColorItem.acceptsColor);
    }

    @Test
    public void testCssValuesAccuracyAndSchema() {
        StreamingCompletionReader.CssValuesData valuesData = StaticCompletionLoader.getCssValuesData();
        assertNotNull("CSS values data must not be null", valuesData);

        // Named colors
        assertTrue("CSS values must contain Level 4 named colors", valuesData.colors.length >= 50);
        Set<String> colors = new HashSet<>();
        for (String c : valuesData.colors) colors.add(c.toLowerCase());
        assertTrue(colors.contains("red"));
        assertTrue(colors.contains("blue"));
        assertTrue(colors.contains("transparent"));
        assertTrue(colors.contains("currentcolor"));
        assertTrue(colors.contains("rebeccapurple"));

        // Color functions
        assertTrue("CSS values must contain modern color functions", valuesData.colorFunctions.length > 0);
        Set<String> funcs = new HashSet<>();
        for (String f : valuesData.colorFunctions) {
            int p = f.indexOf('(');
            funcs.add((p > 0 ? f.substring(0, p) + "()" : f).toLowerCase().replace("|", ""));
        }
        assertTrue(funcs.contains("rgb()") || funcs.contains("rgba()"));
        assertTrue(funcs.contains("hsl()") || funcs.contains("hsla()"));

        // Global functions
        Set<String> globals = new HashSet<>();
        for (String g : valuesData.globalFunctions) {
            int p = g.indexOf('(');
            globals.add((p > 0 ? g.substring(0, p) + "()" : g).toLowerCase().replace("|", ""));
        }
        assertTrue(globals.contains("calc()"));
        assertTrue(globals.contains("var()"));
    }

    @Test
    public void testJsBuiltinsAccuracyAndSchema() {
        List<StreamingCompletionReader.JsBuiltinEntry> builtins = StaticCompletionLoader.getJsBuiltins();
        assertNotNull("JS builtins list must not be null", builtins);
        assertTrue("JS builtins dataset must contain standard ECMAScript libraries", builtins.size() >= 20);

        Set<String> builtinNames = new HashSet<>();
        for (StreamingCompletionReader.JsBuiltinEntry entry : builtins) {
            assertNotNull(entry.name);
            builtinNames.add(entry.name);
        }

        String[] standardLibraries = {
                "Object", "Array", "String", "Number", "Boolean", "Math", "Date",
                "RegExp", "JSON", "Promise", "Map", "Set", "WeakMap", "WeakSet",
                "Error", "Intl", "Reflect", "Proxy"
        };

        for (String expected : standardLibraries) {
            assertTrue("Expected ECMAScript builtin '" + expected + "' must be present in js_builtins.json",
                    builtinNames.contains(expected));
        }

        // Lazy documentation resolve validation
        String arrayDoc = StreamingCompletionReader.getLazyDocumentation("js_builtin", "Array");
        assertNotNull("Array documentation must be indexed for lazy resolve", arrayDoc);
        assertTrue(arrayDoc.toLowerCase().contains("array"));
    }
}
