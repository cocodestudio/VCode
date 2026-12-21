package com.cocode.vcode.ide.core.language.js;

import com.cocode.vcode.ide.core.lsp.index.IndexSymbolEntry;
import com.cocode.vcode.ide.core.lsp.index.SegmentedSymbolStore;
import com.cocode.vcode.ide.core.lsp.index.SymbolKey;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.platform.WorkspaceStoragePaths;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Verification test suite for the deterministic 5-layer member and type resolver
 * for JavaScript and TypeScript dot-access expressions (obj., a.b.c., fn().).
 */
public class DeterministicMemberResolverTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private File projectRoot;
    private WorkspaceIndexService indexService;
    private SegmentedSymbolStore store;
    private JsAutoCompleteEngine engine;

    @Before
    public void setUp() throws IOException {
        projectRoot = tempFolder.newFolder("resolver_test_workspace");
        File cacheDir = WorkspaceStoragePaths.symbolStoreDir(projectRoot);
        cacheDir.mkdirs();

        store = new SegmentedSymbolStore(projectRoot);
        indexService = WorkspaceIndexService.getInstance();
        indexService.setSegmentedStoreForTesting(store, projectRoot.getAbsolutePath());

        engine = new JsAutoCompleteEngine(null);
        engine.setWorkspaceRoot(projectRoot);
    }

    @After
    public void tearDown() {
        if (indexService != null) {
            indexService.setSegmentedStoreForTesting(null, null);
        }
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

    private Set<String> getLabels(List<CompletionItem> items) {
        Set<String> labels = new HashSet<>();
        for (CompletionItem item : items) {
            labels.add(item.getLabel());
        }
        return labels;
    }

    @Test
    public void testDomElementReturnChaining() {
        String code = "const btn = document.getElementById('myBtn');\nbtn.classList.";
        int cursor = code.length();

        List<CompletionItem> items = engine.getSuggestions(code, cursor);
        assertNotNull(items);
        Set<String> labels = getLabels(items);

        assertTrue("Expected classList.add", labels.contains("add"));
        assertTrue("Expected classList.remove", labels.contains("remove"));
        assertTrue("Expected classList.toggle", labels.contains("toggle"));
        assertTrue("Expected classList.contains", labels.contains("contains"));
    }

    @Test
    public void testDirectDomElementChaining() {
        String code = "document.getElementById('myBtn').classList.";
        int cursor = code.length();

        List<CompletionItem> items = engine.getSuggestions(code, cursor);
        assertNotNull(items);
        Set<String> labels = getLabels(items);

        assertTrue("Expected classList.add on chained call", labels.contains("add"));
        assertTrue("Expected classList.remove on chained call", labels.contains("remove"));
        assertTrue("Expected classList.toggle on chained call", labels.contains("toggle"));
    }

    @Test
    public void testCssStyleDeclarations() {
        String code = "const el = document.querySelector('.card');\nel.style.";
        int cursor = code.length();

        List<CompletionItem> items = engine.getSuggestions(code, cursor);
        assertNotNull(items);
        Set<String> labels = getLabels(items);

        // CSS properties in camelCase
        assertTrue("Expected camelCase style property 'backgroundColor'", labels.contains("backgroundColor"));
        assertTrue("Expected camelCase style property 'fontSize'", labels.contains("fontSize"));
        assertTrue("Expected camelCase style property 'display'", labels.contains("display"));

        // CSSStyleDeclaration interface methods
        assertTrue("Expected CSSStyleDeclaration.setProperty", labels.contains("setProperty"));
        assertTrue("Expected CSSStyleDeclaration.getPropertyValue", labels.contains("getPropertyValue"));
    }

    @Test
    public void testFetchPromiseReturnThen() {
        String code = "fetch('https://api.example.com/data').then(res => res.)";
        int cursor = code.lastIndexOf("res.") + 4;

        List<CompletionItem> items = engine.getSuggestions(code, cursor);
        assertNotNull(items);
        Set<String> labels = getLabels(items);

        assertTrue("Expected Response.json()", labels.contains("json"));
        assertTrue("Expected Response.text()", labels.contains("text"));
        assertTrue("Expected Response.blob()", labels.contains("blob"));
        assertTrue("Expected Response.status", labels.contains("status"));
        assertTrue("Expected Response.ok", labels.contains("ok"));
        assertTrue("Expected Response.headers", labels.contains("headers"));
    }

    @Test
    public void testAwaitFetchReturnType() {
        String code = "async function load() {\n    const res = await fetch('https://api.example.com');\n    res.\n}";
        int cursor = code.indexOf("res.") + 4;

        List<CompletionItem> items = engine.getSuggestions(code, cursor);
        assertNotNull(items);
        Set<String> labels = getLabels(items);

        assertTrue("Expected Response.json() for await fetch", labels.contains("json"));
        assertTrue("Expected Response.text() for await fetch", labels.contains("text"));
        assertTrue("Expected Response.status for await fetch", labels.contains("status"));
        assertTrue("Expected Response.ok for await fetch", labels.contains("ok"));
    }

    @Test
    public void testEventCallbackParameterInference() {
        String code = "const btn = document.getElementById('save');\nbtn.addEventListener('click', e => e.)";
        int cursor = code.lastIndexOf("e.") + 2;

        List<CompletionItem> items = engine.getSuggestions(code, cursor);
        assertNotNull(items);
        Set<String> labels = getLabels(items);

        assertTrue("Expected Event.target", labels.contains("target"));
        assertTrue("Expected Event.preventDefault()", labels.contains("preventDefault"));
        assertTrue("Expected Event.stopPropagation()", labels.contains("stopPropagation"));
        assertTrue("Expected Event.currentTarget", labels.contains("currentTarget"));
    }

    @Test
    public void testConstructorTypes() {
        // Map constructor
        String mapCode = "const m = new Map();\nm.";
        List<CompletionItem> mapItems = engine.getSuggestions(mapCode, mapCode.length());
        assertNotNull(mapItems);
        Set<String> mapLabels = getLabels(mapItems);
        assertTrue("Expected Map.set", mapLabels.contains("set"));
        assertTrue("Expected Map.get", mapLabels.contains("get"));
        assertTrue("Expected Map.has", mapLabels.contains("has"));
        assertTrue("Expected Map.delete", mapLabels.contains("delete"));
        assertTrue("Expected Map.clear", mapLabels.contains("clear"));

        // Direct new Map().
        String directMapCode = "new Map().";
        List<CompletionItem> directMapItems = engine.getSuggestions(directMapCode, directMapCode.length());
        assertNotNull(directMapItems);
        Set<String> directMapLabels = getLabels(directMapItems);
        assertTrue("Expected Map.set on new Map().", directMapLabels.contains("set"));

        // URL constructor
        String urlCode = "const u = new URL('https://example.com');\nu.";
        List<CompletionItem> urlItems = engine.getSuggestions(urlCode, urlCode.length());
        assertNotNull(urlItems);
        Set<String> urlLabels = getLabels(urlItems);
        assertTrue("Expected URL.hostname", urlLabels.contains("hostname"));
        assertTrue("Expected URL.pathname", urlLabels.contains("pathname"));
        assertTrue("Expected URL.searchParams", urlLabels.contains("searchParams"));

        // FormData constructor
        String fdCode = "const fd = new FormData();\nfd.";
        List<CompletionItem> fdItems = engine.getSuggestions(fdCode, fdCode.length());
        assertNotNull(fdItems);
        Set<String> fdLabels = getLabels(fdItems);
        assertTrue("Expected FormData.append", fdLabels.contains("append"));
        assertTrue("Expected FormData.delete", fdLabels.contains("delete"));
        assertTrue("Expected FormData.get", fdLabels.contains("get"));
        assertTrue("Expected FormData.has", fdLabels.contains("has"));
    }

    @Test
    public void testDynamicUsageInference() {
        String code = "function handle(user) {\n    user.name = 'Alice';\n    user.calculateScore();\n    user.\n}";
        int cursor = code.lastIndexOf("user.") + 5;

        List<CompletionItem> items = engine.getSuggestions(code, cursor);
        assertNotNull(items);

        CompletionItem nameItem = null;
        CompletionItem scoreItem = null;
        for (CompletionItem item : items) {
            if ("name".equals(item.getLabel())) nameItem = item;
            if ("calculateScore".equals(item.getLabel())) scoreItem = item;
        }

        assertNotNull("Dynamic property 'name' should be suggested", nameItem);
        assertEquals("prop", nameItem.getDetail());
        assertEquals(CompletionItem.Type.VALUE, nameItem.getType());
        assertEquals(140, nameItem.getProximityBoost());

        assertNotNull("Dynamic method 'calculateScore' should be suggested", scoreItem);
        assertEquals("method", scoreItem.getDetail());
        assertEquals("()", scoreItem.getLabelDetails().detail);
        assertEquals(CompletionItem.Type.FUNCTION, scoreItem.getType());
        assertEquals(140, scoreItem.getProximityBoost());
    }

    @Test
    public void testCleanFallbackAndKeywordSuppression() {
        String code = "function foo(untypedParam) {\n    untypedParam.\n}";
        int cursor = code.indexOf("untypedParam.") + "untypedParam.".length();

        List<CompletionItem> items = engine.getSuggestions(code, cursor);
        assertNotNull(items);
        assertTrue("Layer 5 clean fallback should yield empty list for untyped receiver without dynamic usage", items.isEmpty());

        Set<String> labels = getLabels(items);
        assertFalse("Keyword 'if' must never be suggested on dot access", labels.contains("if"));
        assertFalse("Keyword 'while' must never be suggested on dot access", labels.contains("while"));
        assertFalse("Keyword 'function' must never be suggested on dot access", labels.contains("function"));
        assertFalse("Global 'window' must never be suggested on dot access", labels.contains("window"));
        assertFalse("Global 'document' must never be suggested on dot access", labels.contains("document"));
    }

    @Test
    public void testCrossFileImportBinaryIndex() throws IOException {
        String relUtils = "src/utils.js";
        File utilsFile = new File(projectRoot, relUtils);
        writeFile(relUtils, "export const helper = { format: () => '', count: 0 };");

        store.indexFiles(projectRoot, Collections.singletonList(utilsFile), (f, rel, id) -> {
            List<IndexSymbolEntry> list = new java.util.ArrayList<>();
            list.add(new IndexSymbolEntry(SymbolKey.jsExport(relUtils, "helper"),
                    "helper", IndexSymbolEntry.KIND_JS_EXPORT, (byte) IndexSymbolEntry.FLAG_EXPORTED, id, 1, "Helper object"));
            list.add(new IndexSymbolEntry(SymbolKey.jsMember(relUtils, "helper", "format"),
                    "format", IndexSymbolEntry.KIND_JS_MEMBER, (byte) IndexSymbolEntry.FLAG_ASYNC, id, 1, "() => string"));
            list.add(new IndexSymbolEntry(SymbolKey.jsMember(relUtils, "helper", "count"),
                    "count", IndexSymbolEntry.KIND_JS_MEMBER, (byte) 0, id, 1, "number"));
            return list;
        });

        String testJs = "import { helper } from './utils';\nhelper.";
        File currentFile = new File(projectRoot, "src/main.js");
        writeFile("src/main.js", testJs);

        engine.setCurrentFile(currentFile);
        List<CompletionItem> items = engine.getSuggestions(testJs, testJs.length());
        assertNotNull(items);

        Set<String> labels = getLabels(items);
        assertTrue("Expected cross-file member 'format' via binary index", labels.contains("format"));
        assertTrue("Expected cross-file member 'count' via binary index", labels.contains("count"));
    }
}
