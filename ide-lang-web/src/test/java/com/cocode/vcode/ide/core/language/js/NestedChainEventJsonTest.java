package com.cocode.vcode.ide.core.language.js;

import com.cocode.vcode.ide.core.completion.staticdata.StaticAssetReader;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.language.ts.TsAutoCompleteEngine;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Verifies deep nested member chaining (anti-loop guard), standard JS/TS DOM event callback
 * inference, and JSON.parse / nested .json file dot completions.
 */
public class NestedChainEventJsonTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private JsAutoCompleteEngine engine;

    @Before
    public void setUp() {
        StaticCompletionLoader.resetForTest();
        StaticAssetReader.resetForTest();
        JsStandardLibrary.reloadForTest();
        engine = new JsAutoCompleteEngine();
    }

    @After
    public void tearDown() {
        StaticCompletionLoader.resetForTest();
        StaticAssetReader.resetForTest();
        JsStandardLibrary.reloadForTest();
    }

    private static Set<String> labelsOf(List<CompletionItem> items) {
        Set<String> labels = new HashSet<>();
        if (items != null) {
            for (CompletionItem ci : items) {
                labels.add(ci.getLabel());
            }
        }
        return labels;
    }

    @Test
    public void testNestedObjectLeafStringNeverLoopsParentKey() {
        String code = "const obj = { name: { lang: 'py' } };\nobj.name.lang.";
        List<CompletionItem> items = engine.getSuggestions(code, code.length());
        Set<String> labels = labelsOf(items);
        assertTrue("Leaf string property should suggest String methods", labels.contains("toUpperCase"));
        assertTrue("Leaf string property should suggest String methods", labels.contains("trim"));
        assertFalse("Must not loop parent key 'name'", labels.contains("name"));
        assertFalse("Must not loop own key 'lang'", labels.contains("lang"));
    }

    @Test
    public void testDeepNestedPrimitivesAndNonExistentProperty() {
        String deepNum = "const a = { b: { c: { d: { count: 42, ok: true } } } };\na.b.c.d.count.";
        Set<String> numLabels = labelsOf(engine.getSuggestions(deepNum, deepNum.length()));
        assertTrue("Deep nested number should suggest toFixed", numLabels.contains("toFixed"));
        assertFalse("Must not loop 'b'", numLabels.contains("b"));

        String deepMissing = "const obj = { name: { lang: 'py' } };\nobj.name.missing.";
        List<CompletionItem> missingItems = engine.getSuggestions(deepMissing, deepMissing.length());
        assertFalse("Non-existent nested property must not loop 'name'", labelsOf(missingItems).contains("name"));

        String aliased = "const obj = { name: { lang: 'py' } };\nconst l = obj.name.lang;\nl.";
        Set<String> aliasLabels = labelsOf(engine.getSuggestions(aliased, aliased.length()));
        assertTrue("Variable aliasing nested primitive must inherit String methods, found=" + aliasLabels,
                aliasLabels.contains("toUpperCase"));
        assertFalse("Aliased primitive must not loop 'name'", aliasLabels.contains("name"));
    }

    @Test
    public void testJsonNamespaceAndParsedJsonCompletionsSameAndCrossFile() throws Exception {
        String jsonNs = "JSON.";
        Set<String> nsLabels = labelsOf(engine.getSuggestions(jsonNs, jsonNs.length()));
        assertTrue(nsLabels.contains("parse"));
        assertTrue(nsLabels.contains("stringify"));
        assertTrue(nsLabels.contains("rawJSON"));
        assertTrue(nsLabels.contains("isRawJSON"));

        String inlineParse = "const cfg = JSON.parse('{\"user\":{\"name\":\"Ada\",\"age\":30}}');\ncfg.user.name.";
        Set<String> nameLabels = labelsOf(engine.getSuggestions(inlineParse, inlineParse.length()));
        assertTrue("Parsed JSON nested string should suggest String methods", nameLabels.contains("toUpperCase"));
        assertFalse("Parsed JSON nested string must not loop 'user'", nameLabels.contains("user"));

        String directChain = "JSON.parse('{\"db\":{\"host\":\"localhost\",\"port\":5432}}').db.";
        Set<String> dbLabels = labelsOf(engine.getSuggestions(directChain, directChain.length()));
        assertTrue(dbLabels.contains("host"));
        assertTrue(dbLabels.contains("port"));

        String localVarParse = "const raw = '{\"meta\":{\"tag\":\"v1\"}}';\nconst out = JSON.parse(raw);\nout.meta.tag.";
        assertTrue(labelsOf(engine.getSuggestions(localVarParse, localVarParse.length())).contains("startsWith"));

        File jsonFile = writeTempFile("config.json",
                "{\"db\":{\"host\":\"db.internal\",\"port\":5432},\"users\":[{\"role\":\"admin\"}]}");
        File mainJs = new File(tempFolder.getRoot(), "main.js");
        engine.setCurrentFile(mainJs);

        String importedNestedJson = "import cfg from './config.json';\ncfg.db.host.";
        assertTrue("Imported .json must support multi-level nested primitive types",
                labelsOf(engine.getSuggestions(importedNestedJson, importedNestedJson.length())).contains("toUpperCase"));

        String importedArrayJson = "import cfg from './config.json';\ncfg.users[0].";
        assertTrue("Imported .json array of objects must expose item keys",
                labelsOf(engine.getSuggestions(importedArrayJson, importedArrayJson.length())).contains("role"));

        writeTempFile("payload.js", "export const payloadJson = '{\"service\":{\"endpoint\":\"/api\"}}';\n");
        String crossFileParse = "import { payloadJson } from './payload.js';\nconst p = JSON.parse(payloadJson);\np.service.endpoint.";
        assertTrue("JSON.parse of cross-file exported string should infer nested members",
                labelsOf(engine.getSuggestions(crossFileParse, crossFileParse.length())).contains("startsWith"));

        String readFileJson = "const data = JSON.parse(fs.readFileSync('./" + jsonFile.getName() + "', 'utf8'));\ndata.db.";
        assertTrue("JSON.parse(readFileSync('*.json')) should suggest keys",
                labelsOf(engine.getSuggestions(readFileJson, readFileJson.length())).contains("host"));

        String fetchJson = "fetch('./" + jsonFile.getName() + "').then(r => r.json()).then(d => d.db.";
        Set<String> fetchLabels = labelsOf(engine.getSuggestions(fetchJson, fetchJson.length()));
        assertTrue("fetch('*.json').then(r => r.json()).then(...) should suggest keys, found=" + fetchLabels,
                fetchLabels.contains("host"));
    }

    @Test
    public void testStandardJsAndTsEventCallbacks() {
        String keydown = "document.addEventListener('keydown', (e) => { e.";
        Set<String> keyLabels = labelsOf(engine.getSuggestions(keydown, keydown.length()));
        assertTrue(keyLabels.contains("key"));
        assertTrue(keyLabels.contains("code"));
        assertTrue(keyLabels.contains("preventDefault"));

        String submit = "form.addEventListener('submit', function(ev) { ev.";
        assertTrue(labelsOf(engine.getSuggestions(submit, submit.length())).contains("submitter"));

        String wheel = "box.addEventListener('wheel', (e) => { e.";
        assertTrue(labelsOf(engine.getSuggestions(wheel, wheel.length())).contains("deltaY"));

        String touch = "box.addEventListener('touchstart', (e) => { e.";
        assertTrue(labelsOf(engine.getSuggestions(touch, touch.length())).contains("touches"));

        String drop = "el.addEventListener('drop', (e) => { e.dataTransfer.";
        assertTrue(labelsOf(engine.getSuggestions(drop, drop.length())).contains("files"));

        String paste = "el.addEventListener('paste', (e) => { e.";
        assertTrue(labelsOf(engine.getSuggestions(paste, paste.length())).contains("clipboardData"));

        String handleObj = "btn.addEventListener('click', { handleEvent(e) { e.";
        assertTrue(labelsOf(engine.getSuggestions(handleObj, handleObj.length())).contains("clientX"));

        String domAssign = "input.onclick = (e) => { e.target.value.";
        assertTrue(labelsOf(engine.getSuggestions(domAssign, domAssign.length())).contains("trim"));

        String classListChain = "btn.addEventListener('click', (e) => { e.target.classList.";
        assertTrue(labelsOf(engine.getSuggestions(classListChain, classListChain.length())).contains("toggle"));

        TsAutoCompleteEngine tsEngine = new TsAutoCompleteEngine();
        String tsKey = "const handler = (e: KeyboardEvent): void => { e.";
        Set<String> tsKeyLabels = labelsOf(tsEngine.getSuggestions(tsKey, tsKey.length()));
        assertTrue(tsKeyLabels.contains("key"));
        assertTrue(tsKeyLabels.contains("repeat"));
    }

    @Test
    public void testDirectObjectLiteralDotAndChainingIsolation() {
        String directNested = "const obj = { name: { lang: 'py' } }.";
        Set<String> directLabels = labelsOf(engine.getSuggestions(directNested, directNested.length()));
        assertTrue("Expected direct key 'name'", directLabels.contains("name"));
        assertFalse("Must not leak nested key 'lang' onto outer object literal", directLabels.contains("lang"));

        String directProp = "const obj = { name: { lang: 'py' } }.name.";
        Set<String> propLabels = labelsOf(engine.getSuggestions(directProp, directProp.length()));
        assertTrue("Chained direct literal .name. must suggest 'lang'", propLabels.contains("lang"));
        assertFalse("Chained direct literal .name. must not loop 'name'", propLabels.contains("name"));

        String directLeaf = "const obj = { name: { lang: 'py' } }.name.lang.";
        Set<String> leafLabels = labelsOf(engine.getSuggestions(directLeaf, directLeaf.length()));
        assertTrue("Chained leaf .name.lang. must suggest String methods", leafLabels.contains("toUpperCase"));
        assertFalse("Chained leaf must not loop 'name'", leafLabels.contains("name"));

        String parenNested = "({ name: { lang: 'py' } }).";
        Set<String> parenLabels = labelsOf(engine.getSuggestions(parenNested, parenNested.length()));
        assertTrue(parenLabels.contains("name"));
        assertFalse(parenLabels.contains("lang"));

        String parenChainLeaf = "({ name: { lang: 'py' } }).name.lang.";
        assertTrue(labelsOf(engine.getSuggestions(parenChainLeaf, parenChainLeaf.length())).contains("trim"));

        String shorthandAndMethod = "const shortA = 'hi', shortB = 2;\nconst s = { shortA, shortB, run() {} }.";
        Set<String> shortLabels = labelsOf(engine.getSuggestions(shorthandAndMethod, shorthandAndMethod.length()));
        assertTrue(shortLabels.contains("shortA"));
        assertTrue(shortLabels.contains("shortB"));
        assertTrue(shortLabels.contains("run"));

        String shorthandChain = "const shortA = 'hi';\nconst s = { shortA }.shortA.";
        assertTrue("Shorthand direct literal chain should resolve outer var type",
                labelsOf(engine.getSuggestions(shorthandChain, shorthandChain.length())).contains("toUpperCase"));

        String fnInsideObj = "const obj = { top: 1, fn() { const x = { inner: 2 }; } }.";
        Set<String> fnObjLabels = labelsOf(engine.getSuggestions(fnInsideObj, fnInsideObj.length()));
        assertTrue(fnObjLabels.contains("top"));
        assertTrue(fnObjLabels.contains("fn"));
        assertFalse("Nested object inside method body must not leak 'inner'", fnObjLabels.contains("inner"));

        String blockGuard = "if (true) { const innerVal = 1; }.";
        assertTrue("Block statement must not produce object literal completions",
                engine.getSuggestions(blockGuard, blockGuard.length()).isEmpty());
    }

    private File writeTempFile(String name, String content) throws Exception {
        File f = new File(tempFolder.getRoot(), name);
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
        }
        return f;
    }
}
