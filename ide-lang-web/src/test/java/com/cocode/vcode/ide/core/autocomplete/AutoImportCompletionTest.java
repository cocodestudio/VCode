package com.cocode.vcode.ide.core.autocomplete;

import com.cocode.vcode.ide.core.language.js.JsAutoCompleteEngine;
import com.cocode.vcode.ide.core.lsp.index.IndexCatalog;
import com.cocode.vcode.ide.core.lsp.index.IndexSymbolEntry;
import com.cocode.vcode.ide.core.lsp.index.SegmentedSymbolStore;
import com.cocode.vcode.ide.core.lsp.index.SymbolKey;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;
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

import static org.junit.Assert.*;

/**
 * Unit tests verifying cross-file import workflows:
 * 1. Relative import path calculation and catalog-driven IMPORT_PATH completions.
 * 2. Exact target-file symbol filtering for IMPORT_SPECIFIER clauses.
 * 3. Scope auto-import discovery and metadata attribution via js:sym: keys.
 * 4. Case A & B import statement generation and in-document merging.
 */
public class AutoImportCompletionTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private File projectRoot;
    private WorkspaceIndexService indexService;
    private SegmentedSymbolStore store;

    @Before
    public void setUp() throws IOException {
        projectRoot = tempFolder.newFolder("auto_import_workspace");
        File cacheDir = WorkspaceStoragePaths.symbolStoreDir(projectRoot);
        cacheDir.mkdirs();

        store = new SegmentedSymbolStore(projectRoot);
        indexService = WorkspaceIndexService.getInstance();
        indexService.setSegmentedStoreForTesting(store, projectRoot.getAbsolutePath());
        writeFile("package.json", "{}");
    }

    @After
    public void tearDown() {
        if (indexService != null) {
            indexService.clearInMemorySymbols();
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

    @Test
    public void testRelativeImportPathCalculation() {
        File currentFile = new File(projectRoot, "src/views/Home.js");

        // Same directory
        String sameDir = AutoImportHelper.computeRelativeImportSpecifier(
                currentFile, "src/views/Header.js", projectRoot.getAbsolutePath());
        assertEquals("./Header", sameDir);

        // Subdirectory
        File rootFile = new File(projectRoot, "src/index.js");
        String subDir = AutoImportHelper.computeRelativeImportSpecifier(
                rootFile, "src/utils/math.ts", projectRoot.getAbsolutePath());
        assertEquals("./utils/math", subDir);

        // Parent/sibling directory
        String parentRel = AutoImportHelper.computeRelativeImportSpecifier(
                currentFile, "src/utils/math.js", projectRoot.getAbsolutePath());
        assertEquals("../utils/math", parentRel);

        // Non-JS extension preserved
        String jsonRel = AutoImportHelper.computeRelativeImportSpecifier(
                currentFile, "src/config/schema.json", projectRoot.getAbsolutePath());
        assertEquals("../config/schema.json", jsonRel);

        String cssRel = AutoImportHelper.computeRelativeImportSpecifier(
                currentFile, "styles/theme.css", projectRoot.getAbsolutePath());
        assertEquals("../../styles/theme.css", cssRel);
    }

    @Test
    public void testAutoImportNewStatementInsertion() {
        File currentFile = new File(projectRoot, "src/views/App.js");

        // Case B1: Empty document
        String emptyDoc = "";
        String resultEmpty = AutoImportHelper.applyAutoImportToString(
                emptyDoc, "src/utils/math.js", "formatCurrency", currentFile);
        assertEquals("import { formatCurrency } from '../utils/math';\n", resultEmpty);

        // Case B2: Existing imports in document
        String docWithImports = "import React from 'react';\n"
                + "import { useState } from 'react';\n\n"
                + "export function App() {\n"
                + "    return 42;\n"
                + "}\n";

        String resultMerged = AutoImportHelper.applyAutoImportToString(
                docWithImports, "src/utils/math.js", "formatCurrency", currentFile);

        String expected = "import React from 'react';\n"
                + "import { useState } from 'react';\n"
                + "import { formatCurrency } from '../utils/math';\n\n"
                + "export function App() {\n"
                + "    return 42;\n"
                + "}\n";
        assertEquals(expected, resultMerged);
    }

    @Test
    public void testAutoImportExistingStatementMerge() {
        File currentFile = new File(projectRoot, "src/views/App.js");

        // Case A1: Merge into existing { a, b }
        String doc1 = "import { a, b } from '../utils/math';\n\nconst val = 1;";
        String res1 = AutoImportHelper.applyAutoImportToString(doc1, "src/utils/math.js", "formatCurrency", currentFile);
        assertEquals("import { a, b, formatCurrency } from '../utils/math';\n\nconst val = 1;", res1);

        // Case A2: Merge into empty braces { }
        String doc2 = "import { } from '../utils/math';\n\nconst val = 1;";
        String res2 = AutoImportHelper.applyAutoImportToString(doc2, "src/utils/math.js", "formatCurrency", currentFile);
        assertEquals("import { formatCurrency } from '../utils/math';\n\nconst val = 1;", res2);

        // Case A3: Merge into braces with trailing comma { a, }
        String doc3 = "import { a, } from '../utils/math';\n\nconst val = 1;";
        String res3 = AutoImportHelper.applyAutoImportToString(doc3, "src/utils/math.js", "formatCurrency", currentFile);
        assertEquals("import { a, formatCurrency } from '../utils/math';\n\nconst val = 1;", res3);

        // Case A4: Merge into default import: import math from '../utils/math';
        String doc4 = "import math from '../utils/math';\n\nconst val = 1;";
        String res4 = AutoImportHelper.applyAutoImportToString(doc4, "src/utils/math.js", "formatCurrency", currentFile);
        assertEquals("import math, { formatCurrency } from '../utils/math';\n\nconst val = 1;", res4);

        // Case A5: Already imported symbol -> returns exact document without modification
        String doc5 = "import { a, formatCurrency } from '../utils/math';\n\nconst val = 1;";
        TextEdit noEdit = AutoImportHelper.computeAutoImportEdit(doc5, "src/utils/math.js", "formatCurrency", currentFile);
        assertNull("Should return null edit when symbol is already imported", noEdit);
    }

    @Test
    public void testImportPathCatalogCompletions() throws IOException {
        writeFile("src/views/Home.js", "import ... from './';");
        writeFile("src/views/Header.js", "export const Header = {};");
        writeFile("src/utils/math.js", "export const add = (a, b) => a + b;");
        writeFile("src/config.json", "{ \"name\": \"app\" }");

        IndexCatalog catalog = store.getCatalog();
        catalog.recordFile("src/views/Header.js", new File(projectRoot, "src/views/Header.js"), 1);
        catalog.recordFile("src/utils/math.js", new File(projectRoot, "src/utils/math.js"), 1);
        catalog.recordFile("src/config.json", new File(projectRoot, "src/config.json"), 1);

        File curFile = new File(projectRoot, "src/views/Home.js");
        JsAutoCompleteEngine engine = new JsAutoCompleteEngine(null);
        engine.setCurrentFile(curFile);

        // Query when typing './'
        String text = "import { Header } from './'";
        int cursor = text.length() - 1; // inside quote after './'
        List<CompletionItem> suggestions = engine.getSuggestions(text, cursor);

        assertNotNull(suggestions);
        boolean foundHeader = false;
        for (CompletionItem item : suggestions) {
            if ("./Header.js".equals(item.getLabel()) || "./Header".equals(item.getLabel())) {
                foundHeader = true;
                assertEquals(CompletionItem.Type.FILE, item.getType());
                break;
            }
        }
        assertTrue("Catalog should suggest relative Header.js module", foundHeader);
    }

    @Test
    public void testImportSpecifierTargetFiltering() throws IOException {
        writeFile("src/utils/math.js", "export function calculateSum() {}\nexport class Matrix {}");
        writeFile("src/utils/other.js", "export function unrelatedSecret() {}");

        File mathFile = new File(projectRoot, "src/utils/math.js");
        File otherFile = new File(projectRoot, "src/utils/other.js");

        store.indexFiles(projectRoot, java.util.Arrays.asList(mathFile, otherFile), (f, rel, id) -> {
            List<IndexSymbolEntry> list = new java.util.ArrayList<>();
            String cleanRel = rel != null ? rel.replace('\\', '/') : "";
            if (cleanRel.endsWith("math.js")) {
                list.add(new IndexSymbolEntry(SymbolKey.jsExport("src/utils/math.js", "calculateSum"),
                        "calculateSum", IndexSymbolEntry.KIND_JS_EXPORT, IndexSymbolEntry.FLAG_EXPORTED, id, 1, "() => void"));
                list.add(new IndexSymbolEntry(SymbolKey.tsType("src/utils/math.js", "Matrix"),
                        "Matrix", IndexSymbolEntry.KIND_TS_TYPE, IndexSymbolEntry.FLAG_EXPORTED, id, 2, "class Matrix"));
            } else if (cleanRel.endsWith("other.js")) {
                list.add(new IndexSymbolEntry(SymbolKey.jsExport("src/utils/other.js", "unrelatedSecret"),
                        "unrelatedSecret", IndexSymbolEntry.KIND_JS_EXPORT, IndexSymbolEntry.FLAG_EXPORTED, id, 1, "() => void"));
            }
            return list;
        });

        File appFile = new File(projectRoot, "src/views/App.js");
        writeFile("src/views/App.js", "import {  } from '../utils/math';");

        JsAutoCompleteEngine engine = new JsAutoCompleteEngine(null);
        engine.setCurrentFile(appFile);
        String fullText = "import {  } from '../utils/math';";
        int cursor = fullText.indexOf('{') + 1; // inside braces

        List<CompletionItem> items = engine.getSuggestions(fullText, cursor);
        assertNotNull(items);

        Set<String> labels = new HashSet<>();
        for (CompletionItem item : items) {
            labels.add(item.getLabel());
        }

        assertTrue("Should suggest calculateSum from target module", labels.contains("calculateSum"));
        assertTrue("Should suggest Matrix type from target module", labels.contains("Matrix"));
        assertFalse("Must NOT suggest exports from unrelated modules", labels.contains("unrelatedSecret"));
    }

    @Test
    public void testScopeAutoImportQueryAndMetadata() throws IOException {
        writeFile("src/widgets/Button.js", "export function createButton() {}");
        File buttonFile = new File(projectRoot, "src/widgets/Button.js");

        store.indexFiles(projectRoot, Collections.singletonList(buttonFile), (f, rel, id) -> {
            List<IndexSymbolEntry> list = new java.util.ArrayList<>();
            list.add(new IndexSymbolEntry(
                    SymbolKey.jsSymbolGlobalLookup("createbutton", "src/widgets/Button.js"),
                    "createButton",
                    IndexSymbolEntry.KIND_JS_EXPORT,
                    IndexSymbolEntry.FLAG_EXPORTED,
                    id, 1, "() => Button"
            ));
            return list;
        });

        File appFile = new File(projectRoot, "src/views/App.js");
        writeFile("src/views/App.js", "function run() {\n    cre\n}");

        JsAutoCompleteEngine engine = new JsAutoCompleteEngine(null);
        engine.setCurrentFile(appFile);
        String fullText = "function run() {\n    cre\n}";
        int cursor = fullText.indexOf("cre") + 3;

        List<CompletionItem> items = engine.getSuggestions(fullText, cursor);
        assertNotNull(items);

        CompletionItem buttonItem = null;
        for (CompletionItem item : items) {
            if ("createButton".equals(item.getLabel())) {
                buttonItem = item;
                break;
            }
        }

        assertNotNull("Should contain createButton as auto-import suggestion", buttonItem);
        assertEquals("+ src/widgets/Button.js", buttonItem.getDetail());
        assertEquals("+ src/widgets/Button.js", buttonItem.getLabelDetails().description);
        assertEquals("../widgets/Button", buttonItem.getAutoImportPath());
        assertEquals(3, buttonItem.getReplaceLength());
    }

    @Test
    public void testAutoImportPreservedAcrossTextEditResolution() {
        CompletionItem item = new CompletionItem("calculateTotal", "calculateTotal", "Auto-import from utils/math.js", CompletionItem.Type.FUNCTION, 0);
        item.setAutoImportPath("./utils/math");
        item.setReplaceLength(4);

        CompletionItem resolved = item.withResolvedTextEdit(
                new com.cocode.vcode.ide.core.service.TextSnapshot("/tmp/app.js", 1, "javascript", "calc"),
                4,
                com.cocode.vcode.ide.core.lsp.model.CompletionItemKind.FUNCTION,
                null,
                null
        );
        assertEquals("calculateTotal", resolved.label);
        assertEquals("./utils/math", resolved.getAutoImportPath());
        assertEquals(4, resolved.getReplaceLength());
    }

    @Test
    public void testMultiFileSymbolDisambiguationAndAutoImport() throws IOException {
        writeFile("src/utils/math.js", "export function calculateTotal(price, tax) { return price + tax; }");
        writeFile("src/services/calc.js", "export function calculateTotal(items) { return items.length; }");

        File mathFile = new File(projectRoot, "src/utils/math.js");
        File calcFile = new File(projectRoot, "src/services/calc.js");

        java.util.List<File> files = new java.util.ArrayList<>();
        files.add(mathFile);
        files.add(calcFile);

        store.indexFiles(projectRoot, files, (f, rel, id) -> {
            java.util.List<IndexSymbolEntry> list = new java.util.ArrayList<>();
            String name = "calculateTotal";
            list.add(new IndexSymbolEntry(
                    SymbolKey.jsSymbolGlobalLookup(name, rel),
                    name,
                    IndexSymbolEntry.KIND_JS_EXPORT,
                    IndexSymbolEntry.FLAG_EXPORTED,
                    id, 1, "(price, tax)"
            ));
            return list;
        });

        File mainFile = new File(projectRoot, "src/index.js");
        writeFile("src/index.js", "const res = calc");

        JsAutoCompleteEngine engine = new JsAutoCompleteEngine(null);
        engine.setCurrentFile(mainFile);
        String fullText = "const res = calc";
        int cursor = fullText.length();

        List<CompletionItem> items = engine.getSuggestions(fullText, cursor);
        assertNotNull(items);

        List<CompletionItem> calcItems = new java.util.ArrayList<>();
        for (CompletionItem item : items) {
            if ("calculateTotal".equals(item.getLabel())) {
                calcItems.add(item);
            }
        }

        // Both files export calculateTotal, so two disambiguated suggestions must appear
        assertEquals("Must suggest calculateTotal from both files", 2, calcItems.size());

        Set<String> details = new HashSet<>();
        Set<String> paths = new HashSet<>();
        for (CompletionItem ci : calcItems) {
            details.add(ci.getDetail());
            paths.add(ci.getAutoImportPath());

            TextEdit edit = AutoImportHelper.computeAutoImportEdit(fullText, ci.getAutoImportPath(), ci.getLabel(), mainFile);
            assertNotNull("AutoImportHelper must generate import edit", edit);
            assertTrue("Import statement must import calculateTotal", edit.newText.contains("import { calculateTotal }"));
            assertTrue("Import statement must reference correct specifier", edit.newText.contains(ci.getAutoImportPath()));
        }

        assertTrue("Must include detail for utils/math.js", details.contains("+ src/utils/math.js"));
        assertTrue("Must include detail for services/calc.js", details.contains("+ src/services/calc.js"));
        assertTrue("Must include path ./utils/math", paths.contains("./utils/math"));
        assertTrue("Must include path ./services/calc", paths.contains("./services/calc"));
    }

    @Test
    public void testDuplicatePathSlashDeduplication() throws IOException {
        File mathFile = new File(projectRoot, "src/utils/math.js");
        writeFile("src/utils/math.js", "export function calculateTotal(price, tax) { return price + tax; }");

        store.indexFiles(projectRoot, Collections.singletonList(mathFile), (f, rel, id) -> {
            java.util.List<IndexSymbolEntry> list = new java.util.ArrayList<>();
            String name = "calculateTotal";
            // Duplicate entries simulated with slash vs backslash
            list.add(new IndexSymbolEntry(
                    SymbolKey.PREFIX_JS_SYMBOL + "calculatetotal#src/utils/math.js",
                    name,
                    IndexSymbolEntry.KIND_JS_EXPORT,
                    IndexSymbolEntry.FLAG_EXPORTED,
                    id, 1, "(price, tax)"
            ));
            list.add(new IndexSymbolEntry(
                    SymbolKey.PREFIX_JS_SYMBOL + "calculatetotal#src\\utils\\math.js",
                    name,
                    IndexSymbolEntry.KIND_JS_EXPORT,
                    IndexSymbolEntry.FLAG_EXPORTED,
                    id, 1, "(price, tax)"
            ));
            return list;
        });

        File mainFile = new File(projectRoot, "src/index.js");
        writeFile("src/index.js", "const res = calc");

        JsAutoCompleteEngine engine = new JsAutoCompleteEngine(null);
        engine.setCurrentFile(mainFile);
        String fullText = "const res = calc";
        int cursor = fullText.length();

        List<CompletionItem> items = engine.getSuggestions(fullText, cursor);
        assertNotNull(items);

        int count = 0;
        for (CompletionItem item : items) {
            if ("calculateTotal".equals(item.getLabel())) {
                count++;
            }
        }

        assertEquals("Same symbol from same file must be deduplicated to exactly 1 item", 1, count);
    }

    @Test
    public void testClassicScriptIncludesSiblingGlobalsAtTier3WithoutAutoImport() throws IOException {
        writeFile("index.html",
                "<!DOCTYPE html><html><head>\n"
                        + "<script src=\"globals.js\"></script>\n"
                        + "<script src=\"app.js\"></script>\n"
                        + "<script type=\"module\" src=\"moduleEntry.js\"></script>\n"
                        + "</head><body></body></html>");
        String globalsCode =
                "function sharedHelper(x) { const innerSecret = 1; return x; }\n"
                        + "var legacyMode = 'classic';\n"
                        + "let activeCounter = 0;\n"
                        + "const SHARED_TOKEN = 'abc';\n";
        writeFile("globals.js", globalsCode);
        writeFile("app.js", "shared");
        writeFile("moduleEntry.js", "const x = shared;\n");
        writeFile("exportMod.js", "export function sharedExported() {}\n");

        File globalsFile = new File(projectRoot, "globals.js");
        File appFile = new File(projectRoot, "app.js");
        File modFile = new File(projectRoot, "moduleEntry.js");
        File exportModFile = new File(projectRoot, "exportMod.js");

        // Live snapshot also works without waiting on full project disk index
        indexService.updateDocumentSnapshot(globalsFile.getAbsolutePath(), globalsCode, "javascript");
        store.indexFiles(projectRoot, java.util.Collections.singletonList(exportModFile), (f, rel, id) -> {
            java.util.List<IndexSymbolEntry> list = new java.util.ArrayList<>();
            list.add(new IndexSymbolEntry(
                    SymbolKey.jsSymbolGlobalLookup("sharedexported", rel),
                    "sharedExported",
                    IndexSymbolEntry.KIND_JS_EXPORT,
                    IndexSymbolEntry.FLAG_EXPORTED,
                    id, 1, "() => void"));
            return list;
        });

        JsAutoCompleteEngine classicEngine = new JsAutoCompleteEngine(null);
        classicEngine.setCurrentFile(appFile);

        // Verify function / var / let / const globals appear at Tier 3 (+100) without ES6 import edits
        List<CompletionItem> fnItems = classicEngine.getSuggestions("shared", 6);
        CompletionItem helperItem = findByLabel(fnItems, "sharedHelper");
        assertNotNull("Top-level function from sibling JS must be suggested in classic script", helperItem);
        assertEquals("Sibling classic-script globals must use Tier 3 (+100) boost", 100, helperItem.getProximityBoost());
        assertNull("Classic script must not attach ES6 autoImportPath", helperItem.getAutoImportPath());

        // Exported symbol from a module should NOT trigger ES6 auto-import in classic script
        assertNull("Classic script must suppress ES6 auto-import suggestions", findByLabel(fnItems, "sharedExported"));

        // Local variables inside globals.js functions must NOT leak into sibling scope
        assertNull("Inner function local must not leak as workspace global",
                findByLabel(classicEngine.getSuggestions("inner", 5), "innerSecret"));

        // Verify var / let / const top-level declarations
        CompletionItem varItem = findByLabel(classicEngine.getSuggestions("legacy", 6), "legacyMode");
        assertNotNull("Top-level var from sibling JS must be suggested", varItem);
        assertEquals(100, varItem.getProximityBoost());
        assertNull(varItem.getAutoImportPath());

        CompletionItem letItem = findByLabel(classicEngine.getSuggestions("activeC", 7), "activeCounter");
        assertNotNull("Top-level let from sibling JS must be suggested", letItem);
        assertEquals(100, letItem.getProximityBoost());
        assertNull(letItem.getAutoImportPath());

        CompletionItem constItem = findByLabel(classicEngine.getSuggestions("SHARED_T", 8), "SHARED_TOKEN");
        assertNotNull("Top-level const from sibling JS must be suggested", constItem);
        assertEquals(100, constItem.getProximityBoost());
        assertNull(constItem.getAutoImportPath());

        // Conversely, an explicit <script type="module"> file keeps ES6 auto-import and does not pull classic script globals
        JsAutoCompleteEngine moduleEngine = new JsAutoCompleteEngine(null);
        moduleEngine.setCurrentFile(modFile);
        List<CompletionItem> modItems = moduleEngine.getSuggestions("shared", 6);
        assertNull("Explicit <script type=\"module\"> must not inherit classic globals implicitly",
                findByLabel(modItems, "sharedHelper"));
        CompletionItem autoImportItem = findByLabel(modItems, "sharedExported");
        assertNotNull("Explicit <script type=\"module\"> must retain ES6 auto-import", autoImportItem);
        assertNotNull(autoImportItem.getAutoImportPath());
    }

    private static CompletionItem findByLabel(List<CompletionItem> items, String label) {
        if (items == null) return null;
        for (CompletionItem item : items) {
            if (label.equals(item.getLabel())) {
                return item;
            }
        }
        return null;
    }
}
