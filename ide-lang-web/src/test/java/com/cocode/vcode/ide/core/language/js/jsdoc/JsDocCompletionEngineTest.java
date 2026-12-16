package com.cocode.vcode.ide.core.language.js.jsdoc;

import com.cocode.vcode.ide.core.completion.staticdata.JsDocSpec;
import com.cocode.vcode.ide.core.completion.staticdata.StaticAssetReader;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.language.html.HtmlAutoCompleteEngine;
import com.cocode.vcode.ide.core.language.js.JsAutoCompleteEngine;
import com.cocode.vcode.ide.core.language.md.MarkdownAutoCompleteEngine;
import com.cocode.vcode.ide.core.language.ts.TsAutoCompleteEngine;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.InsertTextFormat;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Pure-JVM tests for {@code data/jsdoc.json} integrity, {@link JsDocContextDetector},
 * {@link JsDocCompletionProvider}, {@link JsDocStubGenerator}, and embedded HTML/Markdown parity.
 */
public class JsDocCompletionEngineTest {

    private static File resolveJsDocAssetFile() {
        File direct = new File("app/src/main/assets/data/jsdoc.json");
        if (direct.exists()) return direct;
        File parent = new File("../app/src/main/assets/data/jsdoc.json");
        if (parent.exists()) return parent;
        throw new IllegalStateException("Could not locate app/src/main/assets/data/jsdoc.json");
    }

    @Before
    public void setUp() throws Exception {
        StaticCompletionLoader.resetForTest();
        StaticAssetReader.resetForTest();
        String json = new String(Files.readAllBytes(resolveJsDocAssetFile().toPath()), StandardCharsets.UTF_8);
        StaticAssetReader.setAssetOverride(StaticCompletionLoader.JSDOC_DATA_ASSET, json);
    }

    @After
    public void tearDown() {
        StaticCompletionLoader.resetForTest();
        StaticAssetReader.resetForTest();
    }

    @NullableItem
    private static CompletionItem findByLabel(List<CompletionItem> items, String label) {
        for (CompletionItem item : items) {
            if (label.equals(item.getLabel())) {
                return item;
            }
        }
        return null;
    }

    private @interface NullableItem {}

    @Test
    public void testJsDocJsonAssetIntegrityAndSchema() {
        JsDocSpec spec = StaticCompletionLoader.getJsDocSpecification();
        assertNotNull(spec);
        assertFalse("blockTags must not be empty", spec.blockTags.isEmpty());
        assertFalse("inlineTags must not be empty", spec.inlineTags.isEmpty());
        assertTrue("tagValues must contain @access", spec.tagValues.containsKey("@access"));
        assertTrue("tagValues must contain @kind", spec.tagValues.containsKey("@kind"));
        assertFalse("types must not be empty", spec.types.isEmpty());

        Set<String> seenBlock = new HashSet<>();
        for (JsDocSpec.TagSpec t : spec.blockTags) {
            assertTrue("Block tag must start with @: " + t.name, t.name.startsWith("@"));
            assertTrue("Duplicate block tag: " + t.name, seenBlock.add(t.name));
            assertFalse("Blank doc on " + t.name, t.doc.trim().isEmpty());
            assertFalse("Blank jsSnippet on " + t.name, t.jsSnippet.trim().isEmpty());
            assertFalse("Blank tsSnippet on " + t.name, t.tsSnippet.trim().isEmpty());
        }

        Set<String> seenInline = new HashSet<>();
        for (JsDocSpec.InlineTagSpec it : spec.inlineTags) {
            assertTrue("Inline tag must start with {@: " + it.name, it.name.startsWith("{@"));
            assertTrue("Duplicate inline tag: " + it.name, seenInline.add(it.name));
        }
    }

    @Test
    public void testBlockTagCompletionsJsVsTs() {
        String doc = "/**\n * @par\n */\nfunction test() {}";
        int cursor = doc.indexOf("@par") + 4;

        JsAutoCompleteEngine jsEngine = new JsAutoCompleteEngine();
        List<CompletionItem> jsItems = jsEngine.getSuggestions(doc, cursor);
        CompletionItem jsParam = findByLabel(jsItems, "@param");
        assertNotNull("Expected @param in JS", jsParam);
        assertEquals(4, jsParam.getReplaceLength());
        assertTrue("JS @param snippet must include {type}", jsParam.getEffectiveInsertText().contains("{${1:type}}"));

        TsAutoCompleteEngine tsEngine = new TsAutoCompleteEngine();
        List<CompletionItem> tsItems = tsEngine.getSuggestions(doc, cursor);
        CompletionItem tsParam = findByLabel(tsItems, "@param");
        assertNotNull("Expected @param in TS", tsParam);
        assertFalse("TS @param snippet must omit {type}", tsParam.getEffectiveInsertText().contains("{${1:type}}"));
    }

    @Test
    public void testInlineTagCompletions() {
        String doc = "/**\n * See {@li\n */\nfunction foo() {}";
        int cursor = doc.indexOf("{@li") + 4;

        JsAutoCompleteEngine engine = new JsAutoCompleteEngine();
        List<CompletionItem> items = engine.getSuggestions(doc, cursor);
        CompletionItem link = findByLabel(items, "{@link}");
        assertNotNull("Expected {@link} suggestion", link);
        assertEquals(4, link.getReplaceLength());
        assertEquals(InsertTextFormat.SNIPPET, link.getInsertTextFormat());
        assertNotNull(findByLabel(items, "{@linkcode}"));
        assertNotNull(findByLabel(items, "{@linkplain}"));
    }

    @Test
    public void testTypeCompletionsIncludingLocalTypedefAndTsTypes() {
        String doc = ""
                + "/** @typedef {{ id: string }} UserRecord */\n"
                + "class Repo {}\n"
                + "/**\n"
                + " * @param {Us\n"
                + " */\n"
                + "function save(u) {}\n";
        int cursor = doc.indexOf("{Us") + 3;

        JsAutoCompleteEngine engine = new JsAutoCompleteEngine();
        List<CompletionItem> items = engine.getSuggestions(doc, cursor);
        CompletionItem typedefItem = findByLabel(items, "UserRecord");
        assertNotNull("Expected @typedef UserRecord in type completions", typedefItem);
        assertEquals(2, typedefItem.getReplaceLength());

        String doc2 = "/**\n * @returns {Pro\n */\nfunction load() {}";
        int cursor2 = doc2.indexOf("{Pro") + 4;
        List<CompletionItem> items2 = engine.getSuggestions(doc2, cursor2);
        assertNotNull("Expected Promise in type completions", findByLabel(items2, "Promise"));

        String doc3 = "/**\n * @param {{\n *   id: str\n * }} opts\n */";
        int cursor3 = doc3.indexOf("str") + 3;
        List<CompletionItem> items3 = engine.getSuggestions(doc3, cursor3);
        assertNotNull("Expected string inside multi-line object type", findByLabel(items3, "string"));
    }

    @Test
    public void testLiveParameterAndTemplateExtraction() {
        String jsDoc = ""
                + "/**\n"
                + " * @param {string} firstName\n"
                + " * @param {string} \n"
                + " */\n"
                + "function greet(firstName, lastName = \"Doe\", ...tags) {}\n";
        int cursor = jsDoc.indexOf("* @param {string} \n") + "* @param {string} ".length();

        JsAutoCompleteEngine jsEngine = new JsAutoCompleteEngine();
        List<CompletionItem> items = jsEngine.getSuggestions(jsDoc, cursor);
        assertNull("Already documented firstName must be excluded", findByLabel(items, "firstName"));
        assertNotNull("Expected undocumented lastName", findByLabel(items, "lastName"));
        assertNotNull("Expected undocumented tags", findByLabel(items, "tags"));

        String destructured = ""
                + "/**\n"
                + " * @param {Object} options.\n"
                + " */\n"
                + "const run = async ({ id, count }) => {};\n";
        int dCursor = destructured.indexOf("options.") + "options.".length();
        List<CompletionItem> dItems = jsEngine.getSuggestions(destructured, dCursor);
        assertNotNull("Expected destructured prop id", findByLabel(dItems, "id"));
        assertNotNull("Expected destructured prop count", findByLabel(dItems, "count"));

        String tsDoc = ""
                + "/**\n"
                + " * @template \n"
                + " */\n"
                + "function mapValues<T, U>(val: T): U { return val; }\n";
        int tCursor = tsDoc.indexOf("@template ") + "@template ".length();
        TsAutoCompleteEngine tsEngine = new TsAutoCompleteEngine();
        List<CompletionItem> tItems = tsEngine.getSuggestions(tsDoc, tCursor);
        assertNotNull(findByLabel(tItems, "T"));
        assertNotNull(findByLabel(tItems, "U"));
    }

    @Test
    public void testSymbolLinksAndTagKeywordValues() {
        String doc = ""
                + "class Service {}\n"
                + "function helper() {}\n"
                + "/**\n"
                + " * See {@link Ser\n"
                + " * @access pri\n"
                + " */\n";
        JsAutoCompleteEngine engine = new JsAutoCompleteEngine();

        int linkCursor = doc.indexOf("{@link Ser") + "{@link Ser".length();
        List<CompletionItem> linkItems = engine.getSuggestions(doc, linkCursor);
        assertNotNull("Expected Service in {@link}", findByLabel(linkItems, "Service"));

        int accessCursor = doc.indexOf("@access pri") + "@access pri".length();
        List<CompletionItem> accessItems = engine.getSuggestions(doc, accessCursor);
        assertNotNull("Expected private from jsdoc.json @access tagValues", findByLabel(accessItems, "private"));
    }

    @Test
    public void testSmartDocStubGenerationJsAndTs() {
        String jsDoc = "/**\nasync function loadUser(id, options = {}) { return fetch(id); }";
        JsAutoCompleteEngine jsEngine = new JsAutoCompleteEngine();
        List<CompletionItem> jsStubs = jsEngine.getSuggestions(jsDoc, 3);
        assertEquals(1, jsStubs.size());
        CompletionItem stub = jsStubs.get(0);
        assertEquals(3, stub.getReplaceLength());
        assertEquals(0, stub.getReplaceAfterLength());
        String text = stub.getEffectiveInsertText();
        assertTrue(text.contains("@param {${2:any}} id"));
        assertTrue(text.contains("@param {${3:Object}} [options={}]"));
        assertTrue(text.contains("@returns {${4:Promise<any>}}"));

        String tsDoc = "/***/\nfunction parse<T>(raw: string): T { return null; }";
        TsAutoCompleteEngine tsEngine = new TsAutoCompleteEngine();
        List<CompletionItem> tsStubs = tsEngine.getSuggestions(tsDoc, 3);
        assertEquals(1, tsStubs.size());
        assertEquals(3, tsStubs.get(0).getReplaceLength());
        assertEquals(2, tsStubs.get(0).getReplaceAfterLength());
        String tsText = tsStubs.get(0).getEffectiveInsertText();
        assertTrue(tsText.contains("@template T"));
        assertTrue(tsText.contains("@param raw"));
        assertTrue(tsText.contains("@returns"));
        assertFalse(tsText.contains("@param {"));

        // Void / constructor should omit @returns
        String ctorDoc = "/**\nconstructor(repo) {}";
        List<CompletionItem> ctorStubs = jsEngine.getSuggestions(ctorDoc, 3);
        assertFalse(ctorStubs.get(0).getEffectiveInsertText().contains("@returns"));
    }

    @Test
    public void testCommentSuppressionIsolation() {
        JsAutoCompleteEngine engine = new JsAutoCompleteEngine();

        String lineComment = "// @par\nfunction foo() {}";
        assertTrue(engine.getSuggestions(lineComment, 7).isEmpty());

        String plainBlock = "/* @par */\nfunction foo() {}";
        assertTrue(engine.getSuggestions(plainBlock, 7).isEmpty());

        String prose = "const fooBar = 1;\n/**\n * This is plain prose fo\n */";
        int cursor = prose.indexOf("prose fo") + "prose fo".length();
        assertTrue("Normal JS identifiers must not leak into JSDoc prose",
                engine.getSuggestions(prose, cursor).isEmpty());
    }

    @Test
    public void testEmbeddedHtmlAndMarkdownJsDocParity() {
        HtmlAutoCompleteEngine htmlEngine = new HtmlAutoCompleteEngine();
        String htmlTs = "<script lang=\"ts\">\n/**\n * @par\n */\nfunction init(root: HTMLElement) {}\n</script>";
        int htmlCursor = htmlTs.indexOf("@par") + 4;
        List<CompletionItem> htmlItems = htmlEngine.getSuggestions(htmlTs, htmlCursor);
        CompletionItem htmlParam = findByLabel(htmlItems, "@param");
        assertNotNull("Expected @param inside HTML <script lang=\"ts\">", htmlParam);
        assertFalse("Expected TS snippet inside <script lang=\"ts\">",
                htmlParam.getEffectiveInsertText().contains("{${1:type}}"));

        MarkdownAutoCompleteEngine mdEngine = new MarkdownAutoCompleteEngine();
        String mdJs = "```js\n/**\n * @param {str\n */\nfunction demo(name) {}\n```";
        int mdCursor = mdJs.indexOf("{str") + 4;
        List<CompletionItem> mdItems = mdEngine.getSuggestions(mdJs, mdCursor);
        assertNotNull("Expected string inside Markdown ```js JSDoc", findByLabel(mdItems, "string"));
    }
}
