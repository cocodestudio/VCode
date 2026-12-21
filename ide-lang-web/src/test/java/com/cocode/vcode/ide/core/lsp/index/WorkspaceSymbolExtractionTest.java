package com.cocode.vcode.ide.core.lsp.index;

import com.cocode.vcode.ide.core.platform.WorkspaceStoragePaths;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.*;

/**
 * Unit tests verifying rich workspace symbol extraction into binary segments (.bin):
 * - JSON top-level and 2nd-level property keys (KIND_JSON_KEY)
 * - CSS variables (--*) from CSS files and embedded HTML <style> tags (KIND_CSS_VARIABLE)
 * - Dual-key JS/TS exports (js:exp: and js:sym: with KIND_JS_EXPORT)
 * - Top-level non-exported JS script globals (KIND_JS_GLOBAL)
 * - Function-local variable exclusion (never persisted in index segments)
 * - Object literal shapes and function return shapes (KIND_JS_MEMBER and @SHAPE:)
 * - TypeScript interfaces and type definitions (KIND_TS_TYPE and KIND_JS_MEMBER)
 */
public class WorkspaceSymbolExtractionTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private File projectRoot;
    private WorkspaceIndexService indexService;
    private SegmentedSymbolStore store;

    @Before
    public void setUp() throws IOException {
        projectRoot = tempFolder.newFolder("vcode_workspace");
        File cacheDir = WorkspaceStoragePaths.symbolStoreDir(projectRoot);
        cacheDir.mkdirs();

        store = new SegmentedSymbolStore(projectRoot);
        indexService = new WorkspaceIndexService();
    }

    private void writeFile(String relativePath, String content) throws IOException {
        File file = new File(projectRoot, relativePath);
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        try (FileWriter writer = new FileWriter(file)) {
            writer.write(content);
        }
    }

    private List<IndexSymbolEntry> indexFile(String relativePath) throws IOException {
        File file = new File(projectRoot, relativePath);
        Set<String> classNames = new HashSet<>();
        Set<String> cssIds = new HashSet<>();
        Set<String> htmlIds = new HashSet<>();

        List<IndexSymbolEntry> entries = new ArrayList<>();
        store.indexFiles(projectRoot, Collections.singletonList(file), (f, rel, id) -> {
            List<IndexSymbolEntry> fileEntries = indexService.extractSegmentSymbolsForFile(f, rel, id, classNames, cssIds, htmlIds);
            entries.addAll(fileEntries);
            return fileEntries;
        });
        return entries;
    }

    @Test
    public void testExtractJsonKeySymbols() throws IOException {
        String json = "{\n" +
                "  \"name\": \"vcode-demo\",\n" +
                "  \"version\": \"1.0.0\",\n" +
                "  \"private\": true,\n" +
                "  \"scripts\": {\n" +
                "    \"start\": \"node index.js\",\n" +
                "    \"build\": \"webpack\"\n" +
                "  }\n" +
                "}";
        writeFile("package.json", json);

        List<IndexSymbolEntry> entries = indexFile("package.json");
        assertNotNull(entries);
        assertFalse(entries.isEmpty());

        IndexSymbolEntry nameEntry = findEntryByKey(entries, SymbolKey.jsonKey("package.json", "name"));
        assertNotNull("Top-level key 'name' must be indexed", nameEntry);
        assertEquals("name", nameEntry.getName());
        assertEquals(IndexSymbolEntry.KIND_JSON_KEY, nameEntry.getKind());
        assertEquals("string", nameEntry.getDetail());

        IndexSymbolEntry scriptsStartEntry = findEntryByKey(entries, SymbolKey.jsonKey("package.json", "scripts.start"));
        assertNotNull("2nd-level key 'scripts.start' must be indexed", scriptsStartEntry);
        assertEquals("scripts.start", scriptsStartEntry.getName());
        assertEquals(IndexSymbolEntry.KIND_JSON_KEY, scriptsStartEntry.getKind());
        assertEquals("string", scriptsStartEntry.getDetail());

        IndexSymbolEntry scriptsBuildEntry = findEntryByKey(entries, SymbolKey.jsonKey("package.json", "scripts.build"));
        assertNotNull("2nd-level key 'scripts.build' must be indexed", scriptsBuildEntry);
    }

    @Test
    public void testExtractCssVariablesFromCssAndHtml() throws IOException {
        String css = ":root {\n" +
                "  --primary-color: #3b82f6;\n" +
                "  --spacing-lg: 24px;\n" +
                "}\n" +
                ".btn { color: var(--primary-color); }\n";
        writeFile("theme.css", css);

        List<IndexSymbolEntry> cssEntries = indexFile("theme.css");
        IndexSymbolEntry varEntry = findEntryByKey(cssEntries, SymbolKey.cssVar("--primary-color"));
        assertNotNull("CSS variable --primary-color must be indexed", varEntry);
        assertEquals("--primary-color", varEntry.getName());
        assertEquals(IndexSymbolEntry.KIND_CSS_VARIABLE, varEntry.getKind());
        assertTrue(varEntry.getDetail().contains("#3b82f6"));

        String html = "<!DOCTYPE html>\n" +
                "<html>\n" +
                "<head>\n" +
                "  <style>\n" +
                "    :root { --embedded-accent: #10b981; }\n" +
                "  </style>\n" +
                "</head>\n" +
                "<body></body>\n" +
                "</html>";
        writeFile("index.html", html);

        List<IndexSymbolEntry> htmlEntries = indexFile("index.html");
        IndexSymbolEntry embeddedVar = findEntryByKey(htmlEntries, SymbolKey.cssVar("--embedded-accent"));
        assertNotNull("Embedded HTML CSS variable --embedded-accent must be indexed", embeddedVar);
        assertEquals(IndexSymbolEntry.KIND_CSS_VARIABLE, embeddedVar.getKind());
        assertTrue(embeddedVar.getDetail().contains("#10b981"));
    }

    @Test
    public void testDualKeyJsExportsAndTopLevelGlobals() throws IOException {
        String js = "export const PI = 3.14159;\n" +
                "export function calculateArea(r) {\n" +
                "  const innerTemp = r * r;\n" +
                "  return PI * innerTemp;\n" +
                "}\n" +
                "function helperSecret(val) {\n" +
                "  const localSecret = val * 42;\n" +
                "  return localSecret;\n" +
                "}\n" +
                "const GLOBAL_CONFIG = 100;\n";
        writeFile("math.js", js);

        List<IndexSymbolEntry> entries = indexFile("math.js");

        // Dual-keying verification for exported function calculateArea
        IndexSymbolEntry exportDirect = findEntryByKey(entries, SymbolKey.jsExport("math.js", "calculateArea"));
        assertNotNull("Direct export key js:exp:math.js#calculateArea must exist", exportDirect);
        assertEquals(IndexSymbolEntry.KIND_JS_EXPORT, exportDirect.getKind());
        assertEquals(IndexSymbolEntry.FLAG_EXPORTED, exportDirect.getFlags() & IndexSymbolEntry.FLAG_EXPORTED);

        IndexSymbolEntry exportLookup = findEntryByKey(entries, SymbolKey.jsSymbolGlobalLookup("calculateArea", "math.js"));
        assertNotNull("Global symbol lookup key js:sym:calculatearea#math.js must exist", exportLookup);
        assertEquals(IndexSymbolEntry.KIND_JS_EXPORT, exportLookup.getKind());

        // Top-level non-exported script globals
        IndexSymbolEntry globalFn = findEntryByKey(entries, SymbolKey.jsGlobal("math.js", "helperSecret"));
        assertNotNull("Non-exported top-level function helperSecret must be indexed as KIND_JS_GLOBAL", globalFn);
        assertEquals(IndexSymbolEntry.KIND_JS_GLOBAL, globalFn.getKind());

        IndexSymbolEntry globalConst = findEntryByKey(entries, SymbolKey.jsGlobal("math.js", "GLOBAL_CONFIG"));
        assertNotNull("Non-exported top-level const GLOBAL_CONFIG must be indexed as KIND_JS_GLOBAL", globalConst);
        assertEquals(IndexSymbolEntry.KIND_JS_GLOBAL, globalConst.getKind());

        // Guardrail: NEVER index function-local variables in binary store!
        for (IndexSymbolEntry entry : entries) {
            assertNotEquals("Function-local variable 'innerTemp' must never be persisted in index", "innerTemp", entry.getName());
            assertNotEquals("Function-local variable 'localSecret' must never be persisted in index", "localSecret", entry.getName());
        }
    }

    @Test
    public void testObjectLiteralShapesAndReturnShapes() throws IOException {
        String js = "export const api = {\n" +
                "  endpoint: \"https://api.vcode.dev\",\n" +
                "  timeout: 5000,\n" +
                "  connect(host) {\n" +
                "    return host;\n" +
                "  }\n" +
                "};\n" +
                "export function createClient() {\n" +
                "  return {\n" +
                "    start() {},\n" +
                "    stop() {}\n" +
                "  };\n" +
                "}\n";
        writeFile("service.js", js);

        List<IndexSymbolEntry> entries = indexFile("service.js");

        // Object literal member properties
        IndexSymbolEntry endpoint = findEntryByKey(entries, SymbolKey.jsMember("service.js", "api", "endpoint"));
        assertNotNull("Object literal property 'api.endpoint' must be indexed under KIND_JS_MEMBER", endpoint);
        assertEquals("endpoint", endpoint.getName());
        assertEquals(IndexSymbolEntry.KIND_JS_MEMBER, endpoint.getKind());

        IndexSymbolEntry connect = findEntryByKey(entries, SymbolKey.jsMember("service.js", "api", "connect"));
        assertNotNull("Object literal method 'api.connect' must be indexed under KIND_JS_MEMBER", connect);
        assertEquals("connect", connect.getName());

        // Function return shapes
        IndexSymbolEntry returnStart = findEntryByKey(entries, SymbolKey.jsMember("service.js", "createClient.__return", "start"));
        assertNotNull("Returned object shape method 'createClient.__return.start' must be indexed", returnStart);
        assertEquals(IndexSymbolEntry.KIND_JS_MEMBER, returnStart.getKind());

        IndexSymbolEntry returnStop = findEntryByKey(entries, SymbolKey.jsMember("service.js", "createClient.__return", "stop"));
        assertNotNull("Returned object shape method 'createClient.__return.stop' must be indexed", returnStop);

        // Verification of @SHAPE: annotation in function export detail
        IndexSymbolEntry fnExport = findEntryByKey(entries, SymbolKey.jsExport("service.js", "createClient"));
        assertNotNull("createClient export must exist", fnExport);
        String returnShape = IndexSymbolEntry.extractReturnShape(fnExport.getDetail());
        assertEquals("@SHAPE:service.js#createClient.__return", returnShape);
    }

    @Test
    public void testTypeScriptInterfaces() throws IOException {
        String ts = "export interface Account {\n" +
                "  id: number;\n" +
                "  username: string;\n" +
                "}\n";
        writeFile("models.ts", ts);

        List<IndexSymbolEntry> entries = indexFile("models.ts");

        IndexSymbolEntry typeEntry = findEntryByKey(entries, SymbolKey.tsType("models.ts", "Account"));
        assertNotNull("TypeScript interface 'Account' must be indexed under KIND_TS_TYPE", typeEntry);
        assertEquals("Account", typeEntry.getName());
        assertEquals(IndexSymbolEntry.KIND_TS_TYPE, typeEntry.getKind());
    }

    private IndexSymbolEntry findEntryByKey(List<IndexSymbolEntry> entries, String key) {
        for (IndexSymbolEntry entry : entries) {
            if (entry.getKey().equals(key)) {
                return entry;
            }
        }
        return null;
    }
}
