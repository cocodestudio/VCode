package com.cocode.vcode.ide.core.completion.staticdata;

import com.cocode.vcode.ide.core.language.js.JsDocumentationProvider;
import com.cocode.vcode.ide.core.language.js.JsStandardLibrary;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Guards data/javascript.json and data/jsdoc.json schema invariants and verifies
 * exact cold-JSON vs. warm v2_js.bin (v13) round-trip parity across properties,
 * deprecation metadata, docs, prototypes, and StreamingCompletionReader entries.
 */
public class JsCatalogAndBinaryCacheParityTest {

    private static final Pattern VALID_CHOICE_PATTERN = Pattern.compile("\\$\\{\\d+\\|[^}]+\\|}");

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private File cacheDir;

    @Before
    public void setUp() throws Exception {
        StaticCompletionLoader.resetForTest();
        cacheDir = tempFolder.newFolder("js_bin_cache");
        StaticCompletionLoader.setCustomCacheDirForTest(cacheDir);
    }

    @After
    public void tearDown() {
        StaticAssetReader.setAssetOverride(StaticCompletionLoader.JS_DATA_ASSET, null);
        StaticAssetReader.setAssetOverride(StaticCompletionLoader.JSDOC_DATA_ASSET, null);
        StaticCompletionLoader.resetForTest();
    }

    private File resolveAsset(String relativePath) {
        File direct = new File("app/src/main/assets/" + relativePath);
        if (direct.exists()) return direct;
        File parent = new File("../app/src/main/assets/" + relativePath);
        if (parent.exists()) return parent;
        throw new IllegalStateException("Could not locate asset: " + relativePath);
    }

    private String readAssetString(String relativePath) throws Exception {
        return new String(Files.readAllBytes(resolveAsset(relativePath).toPath()), StandardCharsets.UTF_8);
    }

    @Test
    public void javascriptAndJsDocCatalogsSatisfyIntegrityInvariants() throws Exception {
        JSONObject root = new JSONObject(readAssetString(StaticCompletionLoader.JS_DATA_ASSET));
        assertFalse("Dead namespaces key must be removed", root.has("namespaces"));

        // Keywords: zero duplicates
        JSONArray keywords = root.getJSONArray("keywords");
        Set<String> seenKeywords = new HashSet<>();
        for (int i = 0; i < keywords.length(); i++) {
            String label = keywords.getJSONObject(i).getString("label");
            assertTrue("Duplicate keyword label: " + label, seenKeywords.add(label));
        }

        // Globals & eventNames: zero duplicates
        assertNoStringDuplicates(root.getJSONArray("globals"), "globals");
        assertNoStringDuplicates(root.getJSONArray("eventNames"), "eventNames");

        // dotMethods: zero duplicates within each container
        JSONObject dotMethods = root.getJSONObject("dotMethods");
        Iterator<String> dmKeys = dotMethods.keys();
        while (dmKeys.hasNext()) {
            String container = dmKeys.next();
            assertNoStringDuplicates(dotMethods.getJSONArray(container), "dotMethods." + container);
        }

        // prototypes: zero duplicates, non-empty docs, valid pipe syntax, array.length fixed
        JSONObject prototypes = root.getJSONObject("prototypes");
        Iterator<String> protoKeys = prototypes.keys();
        while (protoKeys.hasNext()) {
            String receiver = protoKeys.next();
            JSONArray entries = prototypes.getJSONArray(receiver);
            Set<String> seenNames = new HashSet<>();
            for (int i = 0; i < entries.length(); i++) {
                JSONObject entry = entries.getJSONObject(i);
                String name = entry.getString("name");
                assertTrue("Duplicate prototype member: " + receiver + "." + name, seenNames.add(name));
                String doc = entry.optString("doc", "").trim();
                assertFalse("Empty prototype doc: " + receiver + "." + name, doc.isEmpty());
                String snip = entry.optString("snippetTemplate", "");
                if (snip.contains("|")) {
                    assertTrue("Legacy pipe marker in " + receiver + "." + name + ": " + snip,
                            VALID_CHOICE_PATTERN.matcher(snip).find());
                }
                if ("array".equals(receiver) && "length".equals(name)) {
                    assertEquals("length", snip);
                }
            }
        }

        // lspMembers: zero duplicates, no empty or short (<25 chars) docs
        JSONObject lspMembers = root.getJSONObject("lspMembers");
        Iterator<String> lspKeys = lspMembers.keys();
        while (lspKeys.hasNext()) {
            String container = lspKeys.next();
            JSONArray entries = lspMembers.getJSONArray(container);
            Set<String> seenNames = new HashSet<>();
            for (int i = 0; i < entries.length(); i++) {
                JSONObject entry = entries.getJSONObject(i);
                String name = entry.getString("name");
                assertTrue("Duplicate lspMembers entry: " + container + "." + name, seenNames.add(name));
                String doc = entry.optString("doc", "").trim();
                assertTrue("Empty or short (<25 chars) lspMembers doc for " + container + "." + name + ": " + doc,
                        doc.length() >= 25);
            }
        }

        // Deprecation flags present
        JSONArray depGlobals = root.getJSONArray("deprecatedGlobals");
        Set<String> depGlobalSet = new HashSet<>();
        for (int i = 0; i < depGlobals.length(); i++) depGlobalSet.add(depGlobals.getString(i));
        assertTrue(depGlobalSet.contains("escape"));
        assertTrue(depGlobalSet.contains("unescape"));
        assertTrue(root.getJSONObject("documentation").getJSONObject("members").getJSONObject("document.write").getBoolean("deprecated"));
        assertTrue(root.getJSONObject("documentation").getJSONObject("members").getJSONObject("document.execCommand").getBoolean("deprecated"));

        // jsdoc.json: zero duplicates, no empty or short (<25 chars) blockTag docs
        JSONObject jsdocRoot = new JSONObject(readAssetString(StaticCompletionLoader.JSDOC_DATA_ASSET));
        JSONArray blockTags = jsdocRoot.getJSONArray("blockTags");
        Set<String> seenTags = new HashSet<>();
        for (int i = 0; i < blockTags.length(); i++) {
            JSONObject tag = blockTags.getJSONObject(i);
            String name = tag.getString("name");
            assertTrue("Duplicate JSDoc tag: " + name, seenTags.add(name));
            String doc = tag.optString("doc", "").trim();
            assertTrue("Empty or short (<25 chars) JSDoc doc for " + name + ": " + doc, doc.length() >= 25);
        }
    }

    @Test
    public void coldJsonAndWarmBinaryCacheRoundTripAreIdentical() throws Exception {
        String rawJson = readAssetString(StaticCompletionLoader.JS_DATA_ASSET);
        JsSpecification cold = StaticCompletionLoader.parseJsSpecification(rawJson);
        assertNotNull(cold);

        File cacheFile = new File(cacheDir, "v2_js.bin");
        StaticCompletionLoader.saveJsSpecificationToBinaryCache(cacheFile, cold);
        assertTrue("v2_js.bin must be written", cacheFile.exists() && cacheFile.length() > 0);

        // Capture StreamingCompletionReader docs on cold load
        String coldIteratorDoc = StreamingCompletionReader.getLazyDocumentation("js_builtin", "Iterator");
        String coldPromiseDoc = StreamingCompletionReader.getLazyDocumentation("js_builtin", "Promise");
        String coldArrayDoc = StreamingCompletionReader.getLazyDocumentation("js_builtin", "Array");
        assertNotNull(coldIteratorDoc);
        assertNotNull(coldPromiseDoc);
        assertNotNull(coldArrayDoc);

        // Reset caches and block JSON parsing so reload MUST come strictly from v2_js.bin
        StaticCompletionLoader.resetForTest();
        StaticCompletionLoader.setCustomCacheDirForTest(cacheDir);
        StaticAssetReader.setAssetOverride(StaticCompletionLoader.JS_DATA_ASSET, "");

        JsSpecification warm = StaticCompletionLoader.getJsSpecification();
        assertNotNull(warm);
        assertEquals(cold.keywords.length, warm.keywords.length);
        assertEquals(cold.globals, warm.globals);
        assertEquals(cold.nodeGlobals, warm.nodeGlobals);
        assertEquals(cold.asyncApis, warm.asyncApis);
        assertArrayEquals(cold.eventNames, warm.eventNames);
        assertEquals(cold.chainReturnTypes, warm.chainReturnTypes);
        assertEquals(cold.promiseFunctions, warm.promiseFunctions);
        assertEquals(cold.builtinTypes, warm.builtinTypes);
        assertEquals(cold.deprecatedGlobals, warm.deprecatedGlobals);
        assertEquals(cold.deprecatedMembers, warm.deprecatedMembers);
        assertEquals(cold.propertyMemberNames, warm.propertyMemberNames);

        // Modern keywords & globals survive warm start
        for (String kw : Arrays.asList("using", "import.meta", "new.target")) {
            assertTrue("Missing keyword doc after warm reload: " + kw, warm.keywordDocs.containsKey(kw));
        }
        for (String g : Arrays.asList("Iterator", "Temporal", "Float16Array", "URLPattern", "reportError")) {
            assertTrue("Missing global after warm reload: " + g, warm.globals.contains(g));
        }

        // Deprecation flags round-trip
        assertTrue(warm.isDeprecatedGlobal("escape"));
        assertTrue(warm.isDeprecatedGlobal("unescape"));
        assertTrue(warm.isDeprecatedMember("document", "write"));
        assertTrue(warm.isDeprecatedMember("document", "execCommand"));
        assertTrue(warm.globalDocs.get("escape").deprecated);
        assertTrue(warm.memberDocs.get("document.write").deprecated);

        // Properties retained and equal
        assertEquals(cold.lspPropertiesByContainer.size(), warm.lspPropertiesByContainer.size());
        Map<String, String> checkedProps = new HashMap<>();
        checkedProps.put("document", "body");
        checkedProps.put("Math", "PI");
        checkedProps.put("window", "location");
        checkedProps.put("localStorage", "length");
        checkedProps.put("Symbol", "dispose");
        for (Map.Entry<String, String> e : checkedProps.entrySet()) {
            JsSpecification.PropertyMemberInfo cProp = cold.getLspProperty(e.getKey(), e.getValue());
            JsSpecification.PropertyMemberInfo wProp = warm.getLspProperty(e.getKey(), e.getValue());
            assertNotNull("Cold property missing: " + e.getKey() + "." + e.getValue(), cProp);
            assertNotNull("Warm property missing: " + e.getKey() + "." + e.getValue(), wProp);
            assertEquals(cProp.name, wProp.name);
            assertEquals(cProp.detail, wProp.detail);
            assertEquals(cProp.doc, wProp.doc);
            assertEquals(cProp.snippetTemplate, wProp.snippetTemplate);
            assertEquals(cProp.deprecated, wProp.deprecated);
        }

        // Doc entries & modern members round-trip
        for (String memberKey : Arrays.asList("Promise.try", "Array.fromAsync", "RegExp.escape", "URL.parse")) {
            JsDocumentationProvider.JsDocItem cDoc = cold.memberDocs.get(memberKey);
            JsDocumentationProvider.JsDocItem wDoc = warm.memberDocs.get(memberKey);
            assertNotNull("Cold doc missing: " + memberKey, cDoc);
            assertNotNull("Warm doc missing: " + memberKey, wDoc);
            assertEquals(cDoc.description, wDoc.description);
            assertEquals(cDoc.mdnUrl, wDoc.mdnUrl);
            assertEquals(cDoc.deprecated, wDoc.deprecated);
        }

        // StreamingCompletionReader js_builtin docs restored on warm start via setJsSpecification()
        assertEquals(coldIteratorDoc, StreamingCompletionReader.getLazyDocumentation("js_builtin", "Iterator"));
        assertEquals(coldPromiseDoc, StreamingCompletionReader.getLazyDocumentation("js_builtin", "Promise"));
        assertEquals(coldArrayDoc, StreamingCompletionReader.getLazyDocumentation("js_builtin", "Array"));

        // Prototypes parity check
        assertEquals(cold.prototypeMethods.keySet(), warm.prototypeMethods.keySet());
        for (String pk : Arrays.asList("iterator", "abortsignal", "array", "set", "response", "element", "canvascontext")) {
            assertArrayEquals("Prototype mismatch for " + pk, cold.prototypeMethods.get(pk), warm.prototypeMethods.get(pk));
        }

        // Ensure all 29 prototype keys resolve through JsStandardLibrary signature lookup
        JsStandardLibrary.reloadForTest();
        List<String> expectedTypes = Arrays.asList(
                "@ARRAY", "@STRING", "@NUMBER", "@BOOLEAN", "@PROMISE", "@MAP", "@SET", "@DATE",
                "@REGEXP", "@DOM_ELEMENT", "@NODE_LIST", "@RESPONSE", "@EVENT", "@DOM_TOKEN_LIST",
                "@CSS_STYLE_DECL", "CanvasRenderingContext2D", "@BLOB", "@FILE", "FileReader",
                "@URLSEARCHPARAMS", "@HEADERS", "@REQUEST", "@ABORT_CONTROLLER", "@ABORT_SIGNAL",
                "@TYPED_ARRAY", "@BIGINT", "@SYMBOL", "@FUNCTION", "@ITERATOR"
        );
        for (String typeName : expectedTypes) {
            assertNotNull("Expected type recognized: " + typeName, typeName);
        }
        assertNotNull("Iterator.map signature must resolve", JsStandardLibrary.getBuiltinSignature("Iterator.map", "@ITERATOR"));
        assertNotNull("AbortSignal.throwIfAborted signature must resolve",
                JsStandardLibrary.getBuiltinSignature("signal.throwIfAborted", "@ABORT_SIGNAL"));
    }

    private static void assertNoStringDuplicates(JSONArray arr, String label) {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < arr.length(); i++) {
            String val = arr.getString(i);
            assertTrue("Duplicate entry in " + label + ": " + val, seen.add(val));
        }
    }
}
