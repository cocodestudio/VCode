package com.cocode.vcode.ide.core.lsp.index;

import com.cocode.vcode.ide.core.autocomplete.ProjectSymbolIndex;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.lsp.SymbolEntry;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.utils.FileUtils;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying immediate and complete symbol index invalidation
 * when files or directories are deleted from the workspace.
 */
public class WorkspaceIndexFileDeletionTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private File projectRoot;
    private WorkspaceIndexService indexService;

    @Before
    public void setUp() throws IOException {
        projectRoot = tempFolder.newFolder("vcode_deletion_test_workspace");
        indexService = WorkspaceIndexService.getInstance();
        indexService.clear();
        indexService.setSegmentedStoreForTesting(new SegmentedSymbolStore(projectRoot), projectRoot.getAbsolutePath());
    }

    @After
    public void tearDown() {
        if (indexService != null) {
            indexService.clear();
        }
    }

    @Test
    public void testSingleFileDeletionPurgesSymbolsAndDefinitions() throws IOException {
        File jsFile = new File(projectRoot, "mathUtils.js");
        try (FileWriter writer = new FileWriter(jsFile)) {
            writer.write("export function calculateInvoiceTotal(amount, taxRate) {\n"
                    + "    return amount + (amount * taxRate);\n"
                    + "}\n"
                    + "export const DEFAULT_CURRENCY = 'USD';\n");
        }

        File cssFile = new File(projectRoot, "theme.css");
        try (FileWriter writer = new FileWriter(cssFile)) {
            writer.write(".invoice-card { background: #fff; }\n"
                    + "#invoice-header { font-weight: bold; }\n"
                    + ":root { --invoice-accent: #007acc; }\n");
        }

        // Index the files synchronously for test
        indexService.indexFileSyncForTest(jsFile);
        indexService.indexFileSyncForTest(cssFile);

        // Verify JS symbols and definitions exist
        List<SymbolEntry> jsSymbols = indexService.findSymbolsByPrefix("calculateInvoiceTotal");
        assertNotNull(jsSymbols);
        assertFalse("JS symbol should be present before deletion", jsSymbols.isEmpty());
        assertEquals("calculateInvoiceTotal", jsSymbols.get(0).name);

        List<LspLocation> defs = indexService.findDefinitions("calculateInvoiceTotal");
        assertNotNull(defs);
        assertFalse("Definition should resolve before deletion", defs.isEmpty());

        // Verify CSS symbols exist
        List<CompletionItem> cssClasses = indexService.getCssClassItems();
        boolean hasCard = false;
        for (CompletionItem item : cssClasses) {
            if ("invoice-card".equals(item.getLabel())) {
                hasCard = true;
                break;
            }
        }
        assertTrue("CSS class item should exist before deletion", hasCard);

        List<CompletionItem> cssVars = indexService.getCssVariableItems();
        boolean hasVar = false;
        for (CompletionItem item : cssVars) {
            if ("--invoice-accent".equals(item.getLabel())) {
                hasVar = true;
                break;
            }
        }
        assertTrue("CSS variable item should exist before deletion", hasVar);

        // Delete JS file from disk and notify index
        assertTrue("File deletion must succeed", jsFile.delete());
        indexService.onFileDeleted(jsFile);

        // Verify JS symbols and definitions are completely purged
        List<SymbolEntry> jsAfter = indexService.findSymbolsByPrefix("calculateInvoiceTotal");
        assertTrue("JS symbols must be empty after file deletion", jsAfter.isEmpty());

        List<LspLocation> defsAfter = indexService.findDefinitions("calculateInvoiceTotal");
        assertTrue("Definitions must be empty after file deletion", defsAfter.isEmpty());

        assertTrue("File symbols map must be purged", indexService.getFileSymbols(jsFile.getAbsolutePath()).isEmpty());

        // Delete CSS file and notify index via ProjectSymbolIndex facade
        assertTrue("CSS file deletion must succeed", cssFile.delete());
        ProjectSymbolIndex.getInstance().onFileDeleted(cssFile);

        boolean hasCardAfter = false;
        for (CompletionItem item : indexService.getCssClassItems()) {
            if ("invoice-card".equals(item.getLabel())) {
                hasCardAfter = true;
                break;
            }
        }
        assertFalse("CSS class item must be purged after file deletion", hasCardAfter);

        boolean hasVarAfter = false;
        for (CompletionItem item : indexService.getCssVariableItems()) {
            if ("--invoice-accent".equals(item.getLabel())) {
                hasVarAfter = true;
                break;
            }
        }
        assertFalse("CSS variable item must be purged after file deletion", hasVarAfter);
    }

    @Test
    public void testDirectoryDeletionPurgesAllContainedFileSymbols() throws IOException {
        File componentsDir = new File(projectRoot, "components");
        assertTrue(componentsDir.mkdirs());

        File buttonFile = new File(componentsDir, "Button.js");
        try (FileWriter writer = new FileWriter(buttonFile)) {
            writer.write("export function renderPrimaryButton() { return '<button/>'; }\n");
        }

        File modalFile = new File(componentsDir, "Modal.js");
        try (FileWriter writer = new FileWriter(modalFile)) {
            writer.write("export function openConfirmationModal() { return true; }\n");
        }

        indexService.indexFile(buttonFile);
        indexService.indexFile(modalFile);

        assertFalse(indexService.findSymbolsByPrefix("renderPrimaryButton").isEmpty());
        assertFalse(indexService.findSymbolsByPrefix("openConfirmationModal").isEmpty());

        // Delete components directory recursively
        assertTrue("Directory deletion must succeed", FileUtils.deleteRecursive(componentsDir));

        // Notify directory deletion
        indexService.onDirectoryDeleted(componentsDir);

        // All symbols from all files inside the directory must be purged
        assertTrue("Symbols in deleted directory must be purged",
                indexService.findSymbolsByPrefix("renderPrimaryButton").isEmpty());
        assertTrue("Symbols in deleted directory must be purged",
                indexService.findSymbolsByPrefix("openConfirmationModal").isEmpty());

        assertTrue(indexService.findDefinitions("renderPrimaryButton").isEmpty());
        assertTrue(indexService.findDefinitions("openConfirmationModal").isEmpty());
    }

    @Test
    public void testSegmentedStoreQueryExcludesInvalidatedFileEntries() throws IOException {
        SegmentedSymbolStore store = new SegmentedSymbolStore(projectRoot);

        File jsFile = new File(projectRoot, "service.js");
        try (FileWriter writer = new FileWriter(jsFile)) {
            writer.write("export function executePayment() {}\n");
        }

        store.indexFiles(projectRoot, Collections.singletonList(jsFile), (file, relPath, fileId) -> {
            IndexSymbolEntry entry = new IndexSymbolEntry(
                    SymbolKey.jsExport(relPath, "executePayment"),
                    "executePayment",
                    IndexSymbolEntry.KIND_JS_EXPORT,
                    IndexSymbolEntry.FLAG_EXPORTED,
                    fileId,
                    1,
                    "() => void"
            );
            return Collections.singletonList(entry);
        });

        // Verify symbol is returned
        List<IndexSymbolEntry> found = store.query(SegmentSearchQuery.prefix(SymbolKey.jsExportPathPrefix("service.js"), 10));
        assertEquals(1, found.size());
        assertEquals("executePayment", found.get(0).getName());

        // Invalidate file
        store.invalidateFile("service.js");

        // Query must immediately return empty without requiring full segment rebuild
        List<IndexSymbolEntry> afterInvalidate = store.query(SegmentSearchQuery.prefix(SymbolKey.jsExportPathPrefix("service.js"), 10));
        assertTrue("Query must exclude entries from invalidated files", afterInvalidate.isEmpty());

        store.close();
    }

    @Test
    public void testDirectoryDeletionPurgesLiveBufferEntriesAndQueryPrefix() throws IOException {
        File subDir = new File(projectRoot, "live_folder");
        assertTrue(subDir.mkdirs());
        File widgetFile = new File(subDir, "widget.js");
        String code = "export function mountLiveWidget() { return 1; }\n";
        try (FileWriter writer = new FileWriter(widgetFile)) {
            writer.write(code);
        }

        indexService.indexFileSyncForTest(widgetFile);
        indexService.updateDocument(new TextSnapshot(
                widgetFile.getAbsolutePath(), 2, "javascript",
                code + "export function editedLiveWidget() { return 2; }\n"));

        List<IndexSymbolEntry> beforeDelete = indexService.queryPrefix(SymbolKey.PREFIX_JS_EXPORT, 50);
        boolean hasLiveBefore = false;
        for (IndexSymbolEntry e : beforeDelete) {
            if ("editedLiveWidget".equals(e.getName()) || "mountLiveWidget".equals(e.getName())) {
                hasLiveBefore = true;
                break;
            }
        }
        assertTrue("Live or indexed symbol in live_folder should appear in queryPrefix", hasLiveBefore);

        assertTrue(FileUtils.deleteRecursive(subDir));
        indexService.onDirectoryDeleted(subDir);

        List<IndexSymbolEntry> afterDelete = indexService.queryPrefix(SymbolKey.PREFIX_JS_EXPORT, 50);
        for (IndexSymbolEntry e : afterDelete) {
            assertFalse("Deleted directory live entry leaked in queryPrefix: " + e.getName(),
                    "editedLiveWidget".equals(e.getName()) || "mountLiveWidget".equals(e.getName()));
        }
    }
}
