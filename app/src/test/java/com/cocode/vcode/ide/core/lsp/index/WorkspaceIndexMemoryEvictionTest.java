package com.cocode.vcode.ide.core.lsp.index;


import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.core.lsp.SymbolEntry;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying bounded RAM document retention and lazy disk fallback
 * in {@link WorkspaceIndexService} for closed workspace files.
 */
public class WorkspaceIndexMemoryEvictionTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private File projectRoot;
    private WorkspaceIndexService indexService;
    private final List<File> testFiles = new ArrayList<>();

    @Before
    public void setUp() throws IOException {

        projectRoot = tempFolder.newFolder("vcode_memory_test_workspace");
        indexService = WorkspaceIndexService.getInstance();
        indexService.clear();

        for (int i = 0; i < 50; i++) {
            File f = new File(projectRoot, "file_" + i + ".js");
            try (FileWriter writer = new FileWriter(f)) {
                writer.write("function func" + i + "() {\n  return " + i + ";\n}\n");
            }
            testFiles.add(f);
        }
    }

    @After
    public void tearDown() {

        if (indexService != null) {
            indexService.clear();
        }
    }

    @Test
    public void testClosedFilesDoNotRetainFullTextInRam() {
        for (File f : testFiles) {
            indexService.indexFile(f);
        }

        // Bounded retention check: documents map should be empty for closed files
        assertEquals(0, indexService.documents.size());

        // Verify extracted symbol metadata is preserved
        File firstFile = testFiles.get(0);
        List<SymbolEntry> symbols = indexService.getFileSymbols(firstFile.getAbsolutePath());
        assertNotNull(symbols);
        assertFalse(symbols.isEmpty());

        // Fallback check: lazy reading from disk on demand
        TextSnapshot readDoc = indexService.getDocument(firstFile.getAbsolutePath());
        assertNotNull(readDoc);
        assertNotNull(readDoc.getText());
        assertTrue(readDoc.getText().contains("func0"));

        // Confirm lazy read does not re-pollute the resident documents map
        assertEquals(0, indexService.documents.size());
    }

    @Test
    public void testActiveDocumentRetentionAndCloseEviction() {
        File file = testFiles.get(0);
        String uri = file.getAbsolutePath();

        indexService.updateDocumentSnapshot(uri, "function activeEdit() {\n  return 999;\n}\n", "javascript");
        assertTrue(indexService.documents.containsKey(uri));

        // When closed, verify document text is evicted from memory
        indexService.closeDocument(uri);
        assertFalse(indexService.documents.containsKey(uri));

        // Verify fallback reader accurately returns disk content
        TextSnapshot diskDoc = indexService.getDocument(uri);
        assertNotNull(diskDoc);
        assertTrue(diskDoc.getText().contains("func0"));
    }

    @Test
    public void testIndexingMultipleFilesKeepsDocumentMapClean() {
        File file = testFiles.get(0);
        indexService.indexFile(file);

        // Single pipeline truth: documents map never retains full text in RAM for closed files
        assertFalse(indexService.documents.containsKey(file.getAbsolutePath()));
        List<SymbolEntry> symbols = indexService.getFileSymbols(file.getAbsolutePath());
        assertNotNull(symbols);
        assertFalse(symbols.isEmpty());
    }
}
