package com.cocode.vcode.ide.views;

import android.content.Context;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

import com.cocode.vcode.ide.core.completion.staticdata.StaticAssetReader;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.language.js.JsAutoCompleteEngine;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.model.FileType;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Validates the retirement of legacy raw cursor pipe markers across
 * JavaScript, CSS, and HTML language specifications in favor of
 * standard TextMate tabstops.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30)
public class DataSpecificationsModernizationTest {

    private Context context;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        StaticCompletionLoader.resetForTest();
        StaticAssetReader.resetForTest();
    }

    @After
    public void tearDown() {
        StaticCompletionLoader.resetForTest();
        StaticAssetReader.resetForTest();
    }

    @Test
    public void testJavaScriptArrayPrototypeSnippetsHaveStandardTabstops() throws Exception {
        String json = loadAsset("data/javascript.json");
        JSONObject root = new JSONObject(json);
        JSONArray keywords = root.getJSONArray("keywords");

        Map<String, JSONObject> map = new HashMap<>();
        for (int i = 0; i < keywords.length(); i++) {
            JSONObject obj = keywords.getJSONObject(i);
            map.put(obj.getString("label"), obj);
        }

        // High-frequency array prototype methods must use TextMate placeholders
        assertSnippetMatches(map, "forEach", "forEach((${1:item}) => {\n\t$0\n})");
        assertSnippetMatches(map, "map", "map((${1:item}) => {\n\t$0\n})");
        assertSnippetMatches(map, "filter", "filter((${1:item}) => ${2:true})");
        assertSnippetMatches(map, "reduce", "reduce((${1:acc}, ${2:item}) => {\n\t$0\n}, ${3:initialValue})");
        assertSnippetMatches(map, "find", "find((${1:item}) => ${2:true})");
        assertSnippetMatches(map, "some", "some((${1:item}) => ${2:condition})");
        assertSnippetMatches(map, "every", "every((${1:item}) => ${2:condition})");
        assertSnippetMatches(map, "DOMContentLoaded", "document.addEventListener('DOMContentLoaded', (${1:event}) => {\n\t$0\n});");
    }

    @Test
    public void testJavaScriptKeywordsAndControlFlowModernized() throws Exception {
        String json = loadAsset("data/javascript.json");
        JSONObject root = new JSONObject(json);
        JSONArray keywords = root.getJSONArray("keywords");

        Map<String, JSONObject> map = new HashMap<>();
        for (int i = 0; i < keywords.length(); i++) {
            JSONObject obj = keywords.getJSONObject(i);
            map.put(obj.getString("label"), obj);
        }

        assertSnippetMatches(map, "else if", "else if (${1:condition}) {\n\t$0\n}");
        assertSnippetMatches(map, "for...of", "for (const ${1:item} of ${2:iterable}) {\n\t$0\n}");
        assertSnippetMatches(map, "for...in", "for (const ${1:key} in ${2:object}) {\n\t$0\n}");
        assertSnippetMatches(map, "do", "do {\n\t$0\n} while (${1:condition});");
        assertSnippetMatches(map, "switch", "switch (${1:key}) {\n\tcase ${2:value}:\n\t\t$0\n\t\tbreak;\n\tdefault:\n\t\tbreak;\n}");
        assertSnippetMatches(map, "case", "case ${1:value}:\n\t$0\n\tbreak;");
        assertSnippetMatches(map, "import default", "import ${1:module} from '${2:path}';");
        assertSnippetMatches(map, "import *", "import * as ${1:name} from '${2:path}';");
        assertSnippetMatches(map, "export default", "export default ${1:expression};");
        assertSnippetMatches(map, "try", "try {\n\t$0\n} catch (${1:error}) {\n\tconsole.error(${1:error});\n}");
        assertSnippetMatches(map, "throw", "throw new Error('${1:message}');");
        assertSnippetMatches(map, "=> (inline)", "(${1:params}) => $0");
        assertSnippetMatches(map, "async function", "async function ${1:name}(${2:params}) {\n\t$0\n}");
        assertSnippetMatches(map, "export function", "export function ${1:name}(${2:params}) {\n\t$0\n}");

        // Verify remaining modernizations (class, import, console, fetch, etc.)
        assertSnippetMatches(map, "class", "class ${1:Name} {\n\tconstructor($2) {\n\t\t$0\n\t}\n}");
        assertSnippetMatches(map, "import", "import { ${1:name} } from '${2:module}';");
        assertSnippetMatches(map, "console.warn", "console.warn(${1:message});");
        assertSnippetMatches(map, "console.error", "console.error(${1:error});");
        assertSnippetMatches(map, "fetch", "fetch('${1:url}')");
        assertSnippetMatches(map, "document.getElementById", "document.getElementById('${1:id}')");
        assertSnippetMatches(map, "destructure object", "const { ${1:property} } = ${2:object};");
        assertSnippetMatches(map, "destructure array", "const [${1:item}] = ${2:array};");
    }

    @Test
    public void testCssMediaFeaturesHaveTextMateTabstops() throws Exception {
        String json = loadAsset("data/css.json");
        JSONObject root = new JSONObject(json);
        JSONArray mediaFeatures = root.getJSONArray("mediaFeatures");

        assertTrue("mediaFeatures must not be empty", mediaFeatures.length() > 0);
        for (int i = 0; i < mediaFeatures.length(); i++) {
            JSONObject mf = mediaFeatures.getJSONObject(i);
            String label = mf.getString("label");
            String insert = mf.getString("insertText");
            assertFalse("mediaFeature insertText must not contain legacy pipe for: " + label, insert.contains("|"));
        }
    }

    @Test
    public void testJsAutoCompleteEngineEventMembersHaveNoPipe() {
        JsAutoCompleteEngine engine = new JsAutoCompleteEngine(null);
        String code = "document.addEventListener('click', (e) => {\n  e.prev";
        int offset = code.length();
        List<CompletionItem> items = engine.getSuggestions(code, offset);

        assertNotNull(items);
        CompletionItem prevDef = null;
        for (CompletionItem item : items) {
            if ("preventDefault".equals(item.getLabel())) {
                prevDef = item;
                break;
            }
        }

        assertNotNull("Expected preventDefault in Event member suggestions", prevDef);
        assertEquals("preventDefault()", prevDef.getEffectiveInsertText());
        assertFalse("Effective insertText must not contain legacy pipe", prevDef.getEffectiveInsertText().contains("|"));
        assertEquals("Cursor offset should position caret between parentheses", "preventDefault(".length(), prevDef.getCursorOffset());
    }

    @Test
    public void testCssFunctionsAndPseudosHaveStandardTabstops() throws Exception {
        String json = loadAsset("data/css.json");
        JSONObject root = new JSONObject(json);

        // 1. Pseudos
        JSONArray pseudos = root.getJSONArray("pseudos");
        Map<String, String> pseudoInserts = new HashMap<>();
        for (int i = 0; i < pseudos.length(); i++) {
            JSONObject p = pseudos.getJSONObject(i);
            pseudoInserts.put(p.getString("label"), p.getString("insertText"));
        }

        assertEquals("nth-child(${1:n})", pseudoInserts.get(":nth-child()"));
        assertEquals("not(${1:selector})", pseudoInserts.get(":not()"));
        assertEquals("is(${1:selector})", pseudoInserts.get(":is()"));
        assertEquals("where(${1:selector})", pseudoInserts.get(":where()"));
        assertEquals("has(${1:selector})", pseudoInserts.get(":has()"));

        // 2. Global functions
        JSONArray gFuncs = root.getJSONArray("globalFunctions");
        Map<String, String> gFuncMap = new HashMap<>();
        for (int i = 0; i < gFuncs.length(); i++) {
            String f = gFuncs.getString(i);
            int paren = f.indexOf('(');
            String name = paren > 0 ? f.substring(0, paren) : f;
            gFuncMap.put(name, f);
        }

        assertEquals("var(--${1:custom-property})", gFuncMap.get("var"));
        assertEquals("calc(${1:expression})", gFuncMap.get("calc"));
        assertEquals("linear-gradient(${1:direction}, ${2:from}, ${3:to})", gFuncMap.get("linear-gradient"));
        assertEquals("min(${1:val1}, ${2:val2})", gFuncMap.get("min"));
        assertEquals("max(${1:val1}, ${2:val2})", gFuncMap.get("max"));
        assertEquals("clamp(${1:min}, ${2:val}, ${3:max})", gFuncMap.get("clamp"));

        // 3. Color functions
        JSONArray cFuncs = root.getJSONArray("colorFunctions");
        Map<String, String> cFuncMap = new HashMap<>();
        for (int i = 0; i < cFuncs.length(); i++) {
            String f = cFuncs.getString(i);
            int paren = f.indexOf('(');
            String name = paren > 0 ? f.substring(0, paren) : f;
            cFuncMap.put(name, f);
        }

        assertEquals("rgb(${1:r}, ${2:g}, ${3:b})", cFuncMap.get("rgb"));
        assertEquals("rgba(${1:r}, ${2:g}, ${3:b}, ${4:a})", cFuncMap.get("rgba"));
        assertEquals("hsl(${1:h}, ${2:s}%, ${3:l}%)", cFuncMap.get("hsl"));
    }

    @Test
    public void testCssGlobalFunctionItemsHaveCleanLabelsInLoader() {
        List<CompletionItem> items = StaticCompletionLoader.getCssGlobalFunctionItems();
        assertNotNull(items);
        assertFalse(items.isEmpty());

        CompletionItem varItem = null;
        CompletionItem calcItem = null;
        for (CompletionItem ci : items) {
            if ("var()".equals(ci.getLabel())) varItem = ci;
            else if ("calc()".equals(ci.getLabel())) calcItem = ci;
        }

        assertNotNull("var() item must exist with clean function label", varItem);
        assertEquals("var()", varItem.getLabel());
        assertEquals("var(--${1:custom-property})", varItem.getEffectiveInsertText());

        assertNotNull("calc() item must exist with clean function label", calcItem);
        assertEquals("calc()", calcItem.getLabel());
        assertEquals("calc(${1:expression})", calcItem.getEffectiveInsertText());
    }

    @Test
    public void testHtmlTagDefinitionsHaveNoLegacyPipes() throws Exception {
        String json = loadAsset("data/html.json");
        JSONObject root = new JSONObject(json);
        JSONArray tags = root.getJSONArray("tags");

        assertEquals(171, tags.length());
        for (int i = 0; i < tags.length(); i++) {
            JSONObject tag = tags.getJSONObject(i);
            String name = tag.getString("name");
            boolean isVoid = tag.getBoolean("void");
            String snippet = tag.getString("snippet");

            assertFalse("HTML tag snippet must not contain legacy pipe for tag: " + name, snippet.contains("|"));
            if (isVoid) {
                assertEquals("Void element must insert open tag only", "<" + name + ">", snippet);
            } else if ("svg".equals(name)) {
                assertEquals("<svg viewBox=\"0 0 100 100\" xmlns=\"http://www.w3.org/2000/svg\">$0\n</svg>", snippet);
            } else {
                assertTrue("Non-void element must contain $0 tabstop: " + name, snippet.contains("$0"));
                assertEquals("<" + name + ">$0</" + name + ">", snippet);
            }
        }
    }

    @Test
    public void testEditorInsertionForOfSnippetExpandsCleanly() {
        CodeEditText editor = new CodeEditText(context);
        editor.setFileType(FileType.JAVASCRIPT);
        InputConnection ic = editor.onCreateInputConnection(new EditorInfo());

        editor.setText("for");
        while (editor.isSettingText()) {
            ShadowLooper.idleMainLooper();
        }
        ShadowLooper.idleMainLooper();
        ic.setSelection(3, 3);

        CompletionItem forOfItem = new CompletionItem(
                "for...of",
                "for (const ${1:item} of ${2:iterable}) {\n\t$0\n}",
                "Keyword",
                CompletionItem.Type.SNIPPET,
                0
        );
        forOfItem.setReplaceLength(3);

        editor.insertCompletion(forOfItem);
        ShadowLooper.runUiThreadTasks();

        String buffer = editor.getText().toString();
        assertFalse("Buffer must never contain raw pipe marker", buffer.contains("|"));
        assertTrue("Buffer should expand statement template", buffer.startsWith("for (const item of iterable)"));
        assertTrue("Editor should have active snippet session", editor.hasActiveSnippetSession());
    }

    @Test
    public void testEditorInsertionVarFunctionSnippetExpandsCleanly() {
        CodeEditText editor = new CodeEditText(context);
        editor.setFileType(FileType.CSS);
        InputConnection ic = editor.onCreateInputConnection(new EditorInfo());

        editor.setText("color: var");
        while (editor.isSettingText()) {
            ShadowLooper.idleMainLooper();
        }
        ShadowLooper.idleMainLooper();
        ic.setSelection(10, 10);

        CompletionItem varItem = new CompletionItem(
                "var()",
                "var(--${1:custom-property})",
                "CSS function",
                CompletionItem.Type.CSS_VALUE,
                0
        );
        varItem.setReplaceLength(3);

        editor.insertCompletion(varItem);
        ShadowLooper.runUiThreadTasks();

        String buffer = editor.getText().toString();
        assertFalse("Buffer must never contain raw pipe marker", buffer.contains("|"));
        assertEquals("color: var(--custom-property)", buffer);
        assertTrue("Editor should launch interactive session on placeholder", editor.hasActiveSnippetSession());
    }

    @Test
    public void testJsonSchemasHaveNoLegacyPipes() throws Exception {
        String jsonSchemas = loadAsset("data/json_schemas.json");
        assertFalse("json_schemas.json must never contain raw pipe markers", jsonSchemas.contains("|"));
    }

    private void assertSnippetMatches(Map<String, JSONObject> map, String label, String expectedInsert) throws Exception {
        JSONObject obj = map.get(label);
        assertNotNull("Snippet for '" + label + "' must exist in javascript.json", obj);
        assertEquals("Type must be SNIPPET for interactive expansion", "SNIPPET", obj.getString("type"));
        assertEquals("Insert text must match TextMate syntax", expectedInsert, obj.getString("insertText"));
        assertFalse("Snippet must not contain legacy pipe", obj.getString("insertText").contains("|"));
    }

    private String loadAsset(String path) throws Exception {
        File f = new File("src/main/assets/" + path);
        if (!f.exists()) f = new File("app/src/main/assets/" + path);
        if (!f.exists()) f = new File("../app/src/main/assets/" + path);
        try (InputStream is = new FileInputStream(f)) {
            byte[] buf = new byte[(int) f.length()];
            int read = is.read(buf);
            return new String(buf, 0, read, StandardCharsets.UTF_8);
        }
    }
}

