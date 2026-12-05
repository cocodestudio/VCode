package com.cocode.vcode.ide.core.completion.staticdata;

import org.junit.After;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Acceptance tests for M.1: shared StaticCompletionItem + one-time
 * loader.
 */
public class StaticCompletionLoaderTest {

    @org.junit.Before
    public void setUp() {
        StaticCompletionLoader.resetForTest();
        StaticAssetReader.resetForTest();
    }

    @After
    public void cleanup() {
        StaticCompletionLoader.resetForTest();
        StaticAssetReader.resetForTest();
    }

    @Test
    public void loadsJsKeywordsFromJson() {
        String json = "[\n" +
                "  {\"label\": \"var\", \"insertText\": \"var \", \"detail\": \"Keyword\", \"type\": \"KEYWORD\"},\n" +
                "  {\"label\": \"fetch\", \"insertText\": \"fetch('|')\", \"detail\": \"B\", \"type\": \"BUILTIN\"}\n" +
                "]";
        StaticAssetReader.setAssetOverride(StaticCompletionLoader.JS_KEYWORDS_ASSET, json);
        StaticCompletionItem[] items = StaticCompletionLoader.getJsKeywords();
        assertEquals(2, items.length);
        assertEquals("var", items[0].label);
        assertEquals("var ", items[0].insertText);
        assertEquals("KEYWORD", items[0].type);
        assertEquals("fetch", items[1].label);
        assertEquals("fetch('|')", items[1].insertText);
    }

    @Test
    public void loadsHtmlTagsWithAttributes() {
        String json = "[\n" +
                "  {\"tag\": \"div\", \"selfClosing\": false, \"snippet\": \"<div>|</div>\", \"detail\": \"Container\", \"attributes\": [\"id\", \"class\"]},\n" +
                "  {\"tag\": \"img\", \"selfClosing\": true, \"snippet\": \"<img src=\\\"|\\\" alt=\\\"\\\"/>\", \"detail\": \"Image\", \"attributes\": [\"src\", \"alt\"]}\n" +
                "]";
        StaticAssetReader.setAssetOverride(StaticCompletionLoader.HTML_TAGS_ASSET, json);
        StaticCompletionItem[] items = StaticCompletionLoader.getHtmlTags();
        assertEquals(2, items.length);
        assertEquals("div", items[0].label);
        assertEquals("<div>|</div>", items[0].insertText);
        assertFalse("div is not self-closing", items[0].selfClosing);
        assertNotNull(items[0].attributes);
        assertEquals(2, items[0].attributes.length);
        assertEquals("id", items[0].attributes[0]);
        assertTrue("img is self-closing", items[1].selfClosing);
    }

    @Test
    public void loadsCssPropertiesWithValues() {
        String json = "[\n" +
                "  {\"property\": \"color\", \"detail\": \"Typography\", \"values\": [\"red\", \"blue\"], \"acceptsColor\": true},\n" +
                "  {\"property\": \"display\", \"detail\": \"Box\", \"values\": [\"block\", \"flex\"]}\n" +
                "]";
        StaticAssetReader.setAssetOverride(StaticCompletionLoader.CSS_PROPERTIES_ASSET, json);
        StaticCompletionItem[] items = StaticCompletionLoader.getCssProperties();
        assertEquals(2, items.length);
        assertEquals("color", items[0].label);
        assertTrue("color accepts color values", items[0].acceptsColor);
        assertNotNull(items[0].values);
        assertEquals(2, items[0].values.length);
        assertFalse("display does not accept color", items[1].acceptsColor);
    }

    @Test
    public void cssPropertyLookupIsCaseInsensitive() {
        String json = "[{\"property\": \"Color\", \"values\": [\"red\"], \"acceptsColor\": true}]";
        StaticAssetReader.setAssetOverride(StaticCompletionLoader.CSS_PROPERTIES_ASSET, json);
        assertNotNull(StaticCompletionLoader.getCssProperty("color"));
        assertNotNull(StaticCompletionLoader.getCssProperty("COLOR"));
        assertNotNull(StaticCompletionLoader.getCssProperty("Color"));
        assertNull(StaticCompletionLoader.getCssProperty("unknown"));
    }

    @Test
    public void loadsCssColorsWithGlobalFunctions() {
        String json = "{\n" +
                "  \"colors\": [\"red\", \"blue\"],\n" +
                "  \"color_functions\": [\"rgb(|)\"],\n" +
                "  \"global_functions\": [\"var(--|)\", \"calc(|)\"]\n" +
                "}";
        StaticAssetReader.setAssetOverride(StaticCompletionLoader.CSS_COLORS_ASSET, json);
        StaticCompletionLoader.CssColorSets sets = StaticCompletionLoader.parseCssColors(json);
        assertEquals(2, sets.colors.length);
        assertEquals("red", sets.colors[0]);
        assertEquals(1, sets.colorFunctions.length);
        assertEquals(2, sets.globalFunctions.length);
        assertEquals("var(--|)", sets.globalFunctions[0]);
    }

    @Test
    public void loadsJsonSnippetsWithSnippetField() {
        StaticCompletionItem[] items = StaticCompletionLoader.getJsonSnippets();
        assertTrue("JSON snippets must be loaded from registry", items.length > 0);
        boolean foundEmptyObject = false;
        for (StaticCompletionItem item : items) {
            if ("{}".equals(item.label)) {
                foundEmptyObject = true;
                break;
            }
        }
        assertTrue("Empty object snippet must be present in JSON snippets", foundEmptyObject);
    }

    @Test
    public void loaderCachesResults() {
        // Set the override to one value, then call getJsKeywords,
        // then change the override and call again. The second call
        // must return the cached array, not re-parse the new
        // override. (This is the M.1 acceptance check: zero JSON
        // re-parsing per request.)
        String firstJson = "[{\"label\": \"a\", \"insertText\": \"a\", \"type\": \"KEYWORD\"}]";
        String secondJson = "[{\"label\": \"b\", \"insertText\": \"b\", \"type\": \"KEYWORD\"}]";
        StaticAssetReader.setAssetOverride(StaticCompletionLoader.JS_KEYWORDS_ASSET, firstJson);
        StaticCompletionItem[] first = StaticCompletionLoader.getJsKeywords();
        assertEquals(1, first.length);
        assertEquals("a", first[0].label);

        // Change the override behind the loader's back.
        StaticAssetReader.setAssetOverride(StaticCompletionLoader.JS_KEYWORDS_ASSET, secondJson);
        StaticCompletionItem[] second = StaticCompletionLoader.getJsKeywords();
        assertTrue("second call must return the SAME cached array reference",
                first == second);
        assertEquals("a", second[0].label);
    }

    @Test
    public void loading5000CompletionsAfterStartupDoesZeroReparsing() {
        // Build a JSON of 5000 keywords, set as the asset, then call
        // the loader 5000 times. The first call populates the cache;
        // every subsequent call returns the same cached array. We
        // detect "re-parsing" by mutating the override after the
        // first call — if the loader re-parses, the later calls
        // would see the mutated override.
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < 5000; i++) {
            if (i > 0) sb.append(",");
            sb.append("{\"label\": \"k").append(i)
              .append("\", \"insertText\": \"k\", \"type\": \"KEYWORD\"}");
        }
        sb.append("]");
        StaticAssetReader.setAssetOverride(StaticCompletionLoader.JS_KEYWORDS_ASSET, sb.toString());

        StaticCompletionItem[] first = StaticCompletionLoader.getJsKeywords();
        assertEquals(5000, first.length);

        // Mutate the override — if the loader re-parses, the cache
        // would now contain the new "ZZZ" entry.
        StaticAssetReader.setAssetOverride(
                StaticCompletionLoader.JS_KEYWORDS_ASSET,
                "[{\"label\": \"ZZZ\", \"insertText\": \"Z\", \"type\": \"KEYWORD\"}]");
        for (int i = 0; i < 5000; i++) {
            StaticCompletionItem[] again = StaticCompletionLoader.getJsKeywords();
            assertTrue("iteration " + i + " must return cached array (reference equal)",
                    first == again);
            assertEquals(5000, again.length);
        }
    }

    @Test
    public void malformedJsonReturnsEmpty() {
        StaticAssetReader.setAssetOverride(StaticCompletionLoader.JS_KEYWORDS_ASSET, "{ not valid json");
        StaticCompletionItem[] items = StaticCompletionLoader.getJsKeywords();
        assertNotNull(items);
        assertEquals(0, items.length);
    }

    @Test
    public void testHtmlSpecificationParsing() {
        String json = StaticAssetReader.readAsset(StaticCompletionLoader.HTML_DATA_ASSET);
        assertNotNull("HTML data asset must exist", json);
        assertFalse("HTML data asset must not be empty", json.isEmpty());

        HtmlSpecification spec = StaticCompletionLoader.parseHtmlSpecification(json);
        assertNotNull("HtmlSpecification must not be null", spec);
        assertTrue("Expected >= 100 HTML tags (found: " + spec.tags.length + ")", spec.tags.length >= 100);

        boolean foundA = false;
        boolean foundDiv = false;
        boolean foundImgVoid = false;
        boolean foundDoc = false;

        for (StaticCompletionItem tag : spec.tags) {
            if ("a".equals(tag.label)) {
                foundA = true;
                assertFalse("a should not be self-closing", tag.selfClosing);
                assertNotNull("a must have attributes", tag.attributes);
                assertTrue("a must have attributes", tag.attributes.length > 0);
            } else if ("div".equals(tag.label)) {
                foundDiv = true;
                assertFalse("div should not be self-closing", tag.selfClosing);
            } else if ("img".equals(tag.label)) {
                foundImgVoid = true;
                assertTrue("img must be self-closing void element", tag.selfClosing);
            }
            if (tag.detail != null && !tag.detail.isEmpty()) {
                foundDoc = true;
            }
        }

        assertTrue("a tag must be present", foundA);
        assertTrue("div tag must be present", foundDiv);
        assertTrue("img void element must be present", foundImgVoid);
        assertTrue("HTML tags must contain documentation/detail", foundDoc);
        assertTrue("Global attributes must not be empty", spec.globalAttributes.length > 0);
    }

    @Test
    public void testCssSpecificationParsing() {
        String json = StaticAssetReader.readAsset(StaticCompletionLoader.CSS_DATA_ASSET);
        assertNotNull("CSS data asset must exist", json);
        assertFalse("CSS data asset must not be empty", json.isEmpty());

        CssSpecification spec = StaticCompletionLoader.parseCssSpecification(json);
        assertNotNull("CssSpecification must not be null", spec);
        assertTrue("Expected >= 500 CSS properties (found: " + spec.properties.length + ")", spec.properties.length >= 500);

        assertTrue("Property map must contain 'color'", spec.propertyMap.containsKey("color"));
        assertTrue("Property map must contain 'display'", spec.propertyMap.containsKey("display"));

        StaticCompletionItem displayProp = spec.propertyMap.get("display");
        assertNotNull(displayProp);
        assertNotNull("display must have values", displayProp.values);
        assertTrue("display must have multiple values", displayProp.values.length > 0);

        assertTrue("Expected at-rules in specification", spec.atRules.length > 0);
        assertTrue("Expected pseudo-elements in specification", spec.pseudoElements.length > 0);
        assertTrue("Expected colors in specification", spec.colors.length > 0);
    }

    @Test
    public void testJsSpecificationParsing() {
        String json = StaticAssetReader.readAsset(StaticCompletionLoader.JS_DATA_ASSET);
        assertNotNull("JS data asset must exist", json);
        assertFalse("JS data asset must not be empty", json.isEmpty());

        JsSpecification spec = StaticCompletionLoader.parseJsSpecification(json);
        assertNotNull("JsSpecification must not be null", spec);
        assertTrue("Expected >= 50 keywords (found: " + spec.keywords.length + ")", spec.keywords.length >= 50);

        assertTrue("Keyword set must contain 'function'", spec.keywordSet.contains("function"));
        assertTrue("Keyword set must contain 'const'", spec.keywordSet.contains("const"));
        assertTrue("Globals must contain 'window' or 'document' or 'console'",
                spec.globals.contains("window") || spec.globals.contains("document") || spec.globals.contains("console"));

        assertTrue("Expected prototype methods in specification", !spec.prototypeMethods.isEmpty());
        assertTrue("Prototype methods must contain array or string",
                spec.prototypeMethods.containsKey("array") || spec.prototypeMethods.containsKey("string"));

        boolean hasSnippet = false;
        for (StaticCompletionItem item : spec.keywords) {
            if ("SNIPPET".equals(item.type)) {
                hasSnippet = true;
                break;
            }
        }
        assertTrue("Expected at least one SNIPPET item among JS keywords", hasSnippet);
    }

    @Test
    public void testUnifiedBinaryCacheRoundtrip() throws Exception {
        String htmlJson = StaticAssetReader.readAsset(StaticCompletionLoader.HTML_DATA_ASSET);
        String cssJson = StaticAssetReader.readAsset(StaticCompletionLoader.CSS_DATA_ASSET);
        String jsJson = StaticAssetReader.readAsset(StaticCompletionLoader.JS_DATA_ASSET);

        HtmlSpecification origHtml = StaticCompletionLoader.parseHtmlSpecification(htmlJson);
        CssSpecification origCss = StaticCompletionLoader.parseCssSpecification(cssJson);
        JsSpecification origJs = StaticCompletionLoader.parseJsSpecification(jsJson);

        java.io.File tempDir = java.io.File.createTempFile("vcode_test_cache", "dir");
        tempDir.delete();
        tempDir.mkdirs();

        try {
            java.io.File htmlBin = new java.io.File(tempDir, "v2_html.bin");
            java.io.File cssBin = new java.io.File(tempDir, "v2_css.bin");
            java.io.File jsBin = new java.io.File(tempDir, "v2_js.bin");

            // 1. HTML roundtrip
            StaticCompletionLoader.saveHtmlSpecificationToBinaryCache(htmlBin, origHtml);
            assertTrue("HTML binary cache file must exist", htmlBin.exists());
            HtmlSpecification loadedHtml = StaticCompletionLoader.loadHtmlSpecificationFromBinaryCache(htmlBin);
            assertNotNull("Loaded HtmlSpecification must not be null", loadedHtml);
            assertEquals(origHtml.tags.length, loadedHtml.tags.length);
            assertEquals(origHtml.globalAttributes.length, loadedHtml.globalAttributes.length);

            // 2. CSS roundtrip
            StaticCompletionLoader.saveCssSpecificationToBinaryCache(cssBin, origCss);
            assertTrue("CSS binary cache file must exist", cssBin.exists());
            CssSpecification loadedCss = StaticCompletionLoader.loadCssSpecificationFromBinaryCache(cssBin);
            assertNotNull("Loaded CssSpecification must not be null", loadedCss);
            assertEquals(origCss.properties.length, loadedCss.properties.length);
            assertEquals(origCss.colors.length, loadedCss.colors.length);

            // 3. JS roundtrip
            StaticCompletionLoader.saveJsSpecificationToBinaryCache(jsBin, origJs);
            assertTrue("JS binary cache file must exist", jsBin.exists());
            JsSpecification loadedJs = StaticCompletionLoader.loadJsSpecificationFromBinaryCache(jsBin);
            assertNotNull("Loaded JsSpecification must not be null", loadedJs);
            assertEquals(origJs.keywords.length, loadedJs.keywords.length);
            assertEquals(origJs.keywordSet.size(), loadedJs.keywordSet.size());
            String jsonMethods = null;
            for (String[] pair : loadedJs.dotMethods) {
                if ("JSON".equals(pair[0])) {
                    jsonMethods = pair[1];
                    break;
                }
            }
            assertNotNull("JSON dotMethods entry must survive binary roundtrip", jsonMethods);
            assertTrue(jsonMethods.contains("parse"));
            assertTrue(jsonMethods.contains("stringify"));
            assertTrue(jsonMethods.contains("rawJSON"));
            assertTrue(jsonMethods.contains("isRawJSON"));
        } finally {
            com.cocode.vcode.ide.utils.FileUtils.deleteRecursive(tempDir);
        }
    }
}
