package com.cocode.vcode.ide.core.lsp.resolution;

import android.content.Context;

import com.cocode.vcode.ide.core.autocomplete.types.TypeDefinitionIndexer;
import com.cocode.vcode.ide.core.language.js.JsAutoCompleteEngine;

import com.cocode.vcode.ide.core.lsp.model.CompletionItem;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30)
public class BareImportCompletionTest {

    private File testProjectDir;
    private File mainJs;
    private JsAutoCompleteEngine engine;

    @Before
    public void setUp() throws Exception {

        PackageManifestCache.getInstance().clear();
        TypeDefinitionIndexer.clearIndexedPackages();

        File baseTemp = new File(System.getProperty("java.io.tmpdir"), "vcode_bare_import_test_" + System.currentTimeMillis());
        testProjectDir = new File(baseTemp, "project");
        testProjectDir.mkdirs();

        // Setup package.json
        writeFile(new File(testProjectDir, "package.json"), "{\n" +
                "  \"name\": \"test-app\",\n" +
                "  \"version\": \"1.0.0\",\n" +
                "  \"dependencies\": {\n" +
                "    \"axios\": \"^1.6.2\",\n" +
                "    \"express\": \"^4.18.2\"\n" +
                "  }\n" +
                "}");

        // Setup package-lock.json with axios and express
        File lockFile = new File(testProjectDir, "package-lock.json");
        String lockContent = "{\n" +
                "  \"name\": \"test-app\",\n" +
                "  \"version\": \"1.0.0\",\n" +
                "  \"lockfileVersion\": 3,\n" +
                "  \"packages\": {\n" +
                "    \"node_modules/axios\": {\n" +
                "      \"version\": \"1.6.2\"\n" +
                "    },\n" +
                "    \"node_modules/express\": {\n" +
                "      \"version\": \"4.18.2\"\n" +
                "    }\n" +
                "  }\n" +
                "}";
        writeFile(lockFile, lockContent);

        // Setup node_modules/axios with .d.ts typings
        File axiosDir = new File(testProjectDir, "node_modules/axios");
        axiosDir.mkdirs();
        writeFile(new File(axiosDir, "package.json"), "{\n" +
                "  \"name\": \"axios\",\n" +
                "  \"version\": \"1.6.2\",\n" +
                "  \"main\": \"index.js\",\n" +
                "  \"types\": \"index.d.ts\"\n" +
                "}");
        writeFile(new File(axiosDir, "index.js"), "module.exports = {};");
        writeFile(new File(axiosDir, "index.d.ts"),
                "export function get(url: string): any;\n" +
                "export function post(url: string, data: any): any;\n" +
                "export function request(config: any): any;\n");

        mainJs = new File(testProjectDir, "main.js");
        writeFile(mainJs, "import axios from 'axios';\n");

        Context ctx = RuntimeEnvironment.getApplication();
        engine = new JsAutoCompleteEngine(ctx);
        engine.setCurrentFile(mainJs);
        engine.setWorkspaceRoot(testProjectDir);
    }

    @After
    public void tearDown() {
        deleteDir(testProjectDir.getParentFile());
        PackageManifestCache.getInstance().clear();
        TypeDefinitionIndexer.clearIndexedPackages();
    }

    private void deleteDir(File dir) {
        if (dir == null || !dir.exists()) return;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isDirectory()) deleteDir(f);
                else f.delete();
            }
        }
        dir.delete();
    }

    private void writeFile(File file, String content) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        try (FileWriter writer = new FileWriter(file)) {
            writer.write(content);
        }
    }

    private static Set<String> extractLabels(List<CompletionItem> items) {
        Set<String> labels = new HashSet<>();
        if (items != null) {
            for (CompletionItem item : items) {
                labels.add(item.getLabel());
            }
        }
        return labels;
    }

    @Test
    public void testBareImportPathCompletion() {
        // Typing: import ... from 'ax|'
        String code = "import axios from 'ax";
        List<CompletionItem> items = engine.getSuggestions(code, code.length());
        assertNotNull(items);
        assertFalse(items.isEmpty());

        Set<String> labels = extractLabels(items);
        assertTrue("Import path suggestions must contain 'axios'", labels.contains("axios"));
        assertFalse("Import path suggestions for 'ax' must filter out 'express'", labels.contains("express"));
    }

    @Test
    public void testMemberCompletionFromTypings() {
        // Typing: axios.|
        String code = "import axios from 'axios';\naxios.";
        List<CompletionItem> items = engine.getSuggestions(code, code.length());
        assertNotNull(items);
        assertFalse("Member completions for 'axios.' must not be empty", items.isEmpty());

        Set<String> labels = extractLabels(items);
        assertTrue("Typings must suggest 'get'", labels.contains("get"));
        assertTrue("Typings must suggest 'post'", labels.contains("post"));
        assertTrue("Typings must suggest 'request'", labels.contains("request"));
    }
}
