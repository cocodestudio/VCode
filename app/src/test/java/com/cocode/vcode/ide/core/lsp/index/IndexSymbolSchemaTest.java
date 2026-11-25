package com.cocode.vcode.ide.core.lsp.index;

import com.cocode.vcode.ide.core.lsp.model.CompletionItem;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Tests for the expanded binary symbol entry schema, key builders, and optimized segment reader.
 */
public class IndexSymbolSchemaTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private File segmentFile;
    private BoundedBlockCache blockCache;

    @Before
    public void setUp() throws IOException {
        File dir = tempFolder.newFolder("segments");
        segmentFile = new File(dir, "seg_0001.bin");
        blockCache = new BoundedBlockCache();
    }

    @Test
    public void testDetailFormattingAndExtraction() {
        String formatted = IndexSymbolEntry.formatDetail("(id: string, options: any)", "@SHAPE:src/api.js#fetchUser.__return");
        assertEquals("(id: string, options: any)||@SHAPE:src/api.js#fetchUser.__return", formatted);

        assertEquals("(id: string, options: any)", IndexSymbolEntry.extractSignature(formatted));
        assertEquals("@SHAPE:src/api.js#fetchUser.__return", IndexSymbolEntry.extractReturnShape(formatted));

        // When no shape is specified
        String simple = IndexSymbolEntry.formatDetail("const api: any", "");
        assertEquals("const api: any", simple);
        assertEquals("const api: any", IndexSymbolEntry.extractSignature(simple));
        assertEquals("", IndexSymbolEntry.extractReturnShape(simple));
    }

    @Test
    public void testSymbolKeyBuildersAndNameExtraction() {
        assertEquals("css:var:--theme-accent", SymbolKey.cssVar("--theme-accent"));
        assertEquals("--theme-accent", SymbolKey.extractName("css:var:--theme-accent"));

        assertEquals("js:glb:src/app.js#initApp", SymbolKey.jsGlobal("src/app.js", "initApp"));
        assertEquals("initApp", SymbolKey.extractName("js:glb:src/app.js#initApp"));

        assertEquals("ts:typ:types/models.ts#UserProfile", SymbolKey.tsType("types/models.ts", "UserProfile"));
        assertEquals("UserProfile", SymbolKey.extractName("ts:typ:types/models.ts#UserProfile"));

        assertEquals("js:mem:src/api.js#authClient.login", SymbolKey.jsMember("src/api.js", "authClient", "login"));
        assertEquals("login", SymbolKey.extractName("js:mem:src/api.js#authClient.login"));

        assertEquals("js:mem:src/api.js#authClient.", SymbolKey.jsMemberPrefix("src/api.js", "authClient"));

        assertEquals("js:sym:calculatetotal#src/utils/math.js", SymbolKey.jsSymbolGlobalLookup("CalculateTotal", "src/utils/math.js"));
        assertEquals("calculatetotal", SymbolKey.extractName("js:sym:calculatetotal#src/utils/math.js"));

        assertEquals("json:key:package.json#dependencies.react", SymbolKey.jsonKey("package.json", "dependencies.react"));
        assertEquals("dependencies.react", SymbolKey.extractName("json:key:package.json#dependencies.react"));
    }

    @Test
    public void testToCompletionItemMapping() {
        IndexSymbolEntry cssVar = new IndexSymbolEntry(
                SymbolKey.cssVar("--primary-color"), "--primary-color",
                IndexSymbolEntry.KIND_CSS_VARIABLE, IndexSymbolEntry.FLAG_NONE, 1, 10, "#3b82f6");
        CompletionItem cssItem = cssVar.toCompletionItem("style.css");
        assertEquals(CompletionItem.Type.CSS_VALUE, cssItem.getType());
        assertEquals("--primary-color", cssItem.getLabel());

        IndexSymbolEntry jsFunc = new IndexSymbolEntry(
                SymbolKey.jsGlobal("app.js", "bootstrap"), "bootstrap",
                IndexSymbolEntry.KIND_JS_GLOBAL, IndexSymbolEntry.FLAG_NONE, 1, 1, "(opts: any) => void");
        CompletionItem funcItem = jsFunc.toCompletionItem("app.js");
        assertEquals(CompletionItem.Type.FUNCTION, funcItem.getType());

        IndexSymbolEntry tsType = new IndexSymbolEntry(
                SymbolKey.tsType("user.ts", "UserRecord"), "UserRecord",
                IndexSymbolEntry.KIND_TS_TYPE, IndexSymbolEntry.FLAG_NONE, 1, 5, "interface");
        CompletionItem typeItem = tsType.toCompletionItem("user.ts");
        assertEquals(CompletionItem.Type.KEYWORD, typeItem.getType());

        IndexSymbolEntry jsonKey = new IndexSymbolEntry(
                SymbolKey.jsonKey("data.json", "version"), "version",
                IndexSymbolEntry.KIND_JSON_KEY, IndexSymbolEntry.FLAG_NONE, 1, 2, "string");
        CompletionItem jsonItem = jsonKey.toCompletionItem("data.json");
        assertEquals(CompletionItem.Type.JSON_KEY, jsonItem.getType());
    }

    @Test
    public void testSegmentSerializationAndPrefixQuery() throws IOException {
        List<IndexSymbolEntry> entries = new ArrayList<>();
        entries.add(new IndexSymbolEntry(SymbolKey.cssVar("--accent"), "--accent", IndexSymbolEntry.KIND_CSS_VARIABLE, IndexSymbolEntry.FLAG_NONE, 1, 1, "#ff0000"));
        entries.add(new IndexSymbolEntry(SymbolKey.cssVar("--bg-color"), "--bg-color", IndexSymbolEntry.KIND_CSS_VARIABLE, IndexSymbolEntry.FLAG_NONE, 1, 2, "#ffffff"));
        entries.add(new IndexSymbolEntry(SymbolKey.jsGlobal("main.js", "setup"), "setup", IndexSymbolEntry.KIND_JS_GLOBAL, IndexSymbolEntry.FLAG_NONE, 2, 5, "() => void"));
        entries.add(new IndexSymbolEntry(SymbolKey.jsMember("api.js", "Client", "get"), "get", IndexSymbolEntry.KIND_JS_MEMBER, IndexSymbolEntry.FLAG_NONE, 3, 10, "(url: string) => Promise"));
        entries.add(new IndexSymbolEntry(SymbolKey.jsSymbolGlobalLookup("formatCurrency", "utils.js"), "formatCurrency", IndexSymbolEntry.KIND_JS_EXPORT, IndexSymbolEntry.FLAG_EXPORTED, 4, 1, "(amount: number) => string"));
        entries.add(new IndexSymbolEntry(SymbolKey.jsonKey("package.json", "scripts.build"), "scripts.build", IndexSymbolEntry.KIND_JSON_KEY, IndexSymbolEntry.FLAG_NONE, 5, 4, "string"));
        entries.add(new IndexSymbolEntry(SymbolKey.tsType("types.ts", "ApiResponse"), "ApiResponse", IndexSymbolEntry.KIND_TS_TYPE, IndexSymbolEntry.FLAG_NONE, 6, 12, "type"));

        SegmentWriter.writeSegment(segmentFile, 1, entries);
        assertTrue(segmentFile.exists());
        assertTrue(segmentFile.length() > 0);

        try (SegmentReader reader = new SegmentReader(segmentFile, blockCache)) {
            assertEquals(1, reader.getSegmentId());
            assertEquals(7, reader.getTotalEntryCount());

            List<IndexSymbolEntry> cssVars = reader.queryPrefix(SymbolKey.PREFIX_CSS_VARIABLE, 10);
            assertEquals(2, cssVars.size());
            assertEquals("--accent", cssVars.get(0).getName());
            assertEquals("--bg-color", cssVars.get(1).getName());

            List<IndexSymbolEntry> jsGlobals = reader.queryPrefix(SymbolKey.PREFIX_JS_GLOBAL, 10);
            assertEquals(1, jsGlobals.size());
            assertEquals("setup", jsGlobals.get(0).getName());

            List<IndexSymbolEntry> jsMembers = reader.queryPrefix(SymbolKey.PREFIX_JS_MEMBER, 10);
            assertEquals(1, jsMembers.size());
            assertEquals("get", jsMembers.get(0).getName());

            List<IndexSymbolEntry> jsSyms = reader.queryPrefix(SymbolKey.PREFIX_JS_SYMBOL + "format", 10);
            assertEquals(1, jsSyms.size());
            assertEquals("formatCurrency", jsSyms.get(0).getName());

            List<IndexSymbolEntry> jsonKeys = reader.queryPrefix(SymbolKey.PREFIX_JSON_KEY, 10);
            assertEquals(1, jsonKeys.size());
            assertEquals("scripts.build", jsonKeys.get(0).getName());

            // Early exit check on prefix outside range
            List<IndexSymbolEntry> emptyBefore = reader.queryPrefix("aaa:outofrange:", 10);
            assertEquals(0, emptyBefore.size());

            List<IndexSymbolEntry> emptyAfter = reader.queryPrefix("zzz:outofrange:", 10);
            assertEquals(0, emptyAfter.size());
        }
    }

    @Test
    public void testDocSummaryAttachmentAndPersistence() throws IOException {
        String doc = "### calculateTotal\n\nCalculates order total.";
        String packedDetail = IndexSymbolEntry.formatDetail("(price, tax): number", null, doc);
        IndexSymbolEntry entry = new IndexSymbolEntry(
                SymbolKey.jsExport("calc.js", "calculateTotal"), "calculateTotal",
                IndexSymbolEntry.KIND_JS_EXPORT, IndexSymbolEntry.FLAG_EXPORTED, 1, 10, packedDetail, doc);

        assertEquals(doc, entry.getDocSummary());
        assertEquals("(price, tax): number", IndexSymbolEntry.extractSignature(entry.getDetail()));
        assertEquals(doc, IndexSymbolEntry.extractDocSummary(entry.getDetail()));

        CompletionItem item = entry.toCompletionItem("calc.js");
        assertEquals(doc, item.getDoc());

        // Test serialization to segment and deserialization
        File tempDir = File.createTempFile("vseg_test_doc", "");
        tempDir.delete();
        tempDir.mkdirs();
        File segFile = new File(tempDir, "seg_0.bin");

        SegmentWriter.writeSegment(segFile, 0, java.util.Collections.singletonList(entry));
        try (SegmentReader reader = new SegmentReader(segFile, blockCache)) {
            List<IndexSymbolEntry> results = reader.queryPrefix(SymbolKey.PREFIX_JS_EXPORT, 5);
            assertEquals(1, results.size());
            IndexSymbolEntry readEntry = results.get(0);
            assertEquals("calculateTotal", readEntry.getName());
            assertEquals(doc, readEntry.getDocSummary());
        }
    }

    @Test
    public void testCatalogVersionBump() {
        assertEquals(5, IndexCatalog.VERSION);
    }
}

