package com.cocode.vcode.ide.core.vfs;

import com.cocode.vcode.ide.core.editor.search.SearchEngine;
import com.cocode.vcode.ide.core.lsp.FeatureFlags;
import com.cocode.vcode.ide.core.lsp.LspLocation;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService;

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
 * Benchmark and budget tests enforcing the < 15.0 MB heap ceiling for 500 project files
 * and < 10.0 ms symbol lookup latency in {@link WorkspaceIndexService} backed by {@link InvertedSymbolIndex}.
 */
public class WorkspaceIndexMemoryBudgetTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private File projectRoot;
    private WorkspaceIndexService indexService;
    private final List<File> testFiles = new ArrayList<>();

    @Before
    public void setUp() throws IOException {
        FeatureFlags.VFS_INDEX_REFACTOR_ENABLED = true;
        FeatureFlags.P0_SAFETY_FIXES_ENABLED = true;

        projectRoot = tempFolder.newFolder("vfs_memory_budget_workspace");
        indexService = WorkspaceIndexService.getInstance();
        indexService.clear();

        // Create 500 mock project files (JavaScript and CSS declarations)
        for (int i = 0; i < 500; i++) {
            File f = new File(projectRoot, "module_" + i + ".js");
            try (FileWriter writer = new FileWriter(f)) {
                writer.write("function func_" + i + "(arg) {\n" +
                        "  var local_" + i + " = arg * 2;\n" +
                        "  return local_" + i + ";\n" +
                        "}\n" +
                        "function commonHelper() {\n" +
                        "  return " + i + ";\n" +
                        "}\n");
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
    public void test500FilesMemoryCeilingAndLookupLatency() {
        // Measure baseline heap before indexing
        runGarbageCollection();
        long baselineMemory = getUsedMemoryBytes();

        // Index all 500 project files
        for (File f : testFiles) {
            indexService.indexFile(f);
        }

        // 1. Verify text eviction: closed files must NOT be retained in RAM documents map
        assertEquals(0, indexService.getDocuments().size());

        // Measure heap after indexing
        runGarbageCollection();
        long postIndexMemory = getUsedMemoryBytes();
        long indexDeltaBytes = Math.max(0, postIndexMemory - baselineMemory);
        double indexDeltaMb = indexDeltaBytes / (1024.0 * 1024.0);

        // 2. Enforce Hard Memory Ceiling Gate (< 15.0 MB)
        assertTrue("Index heap consumption of " + indexDeltaMb + " MB must be strictly < 15.0 MB",
                indexDeltaMb < 15.0);

        // 3. Symbol Lookup Latency Benchmark Gate (< 10.0 ms)
        // Warm up JIT
        for (int i = 0; i < 50; i++) {
            indexService.findDefinitions("func_250");
        }

        long startNano = System.nanoTime();
        List<LspLocation> definitions = indexService.findDefinitions("func_250");
        long latencyNano = System.nanoTime() - startNano;
        double latencyMs = latencyNano / 1_000_000.0;

        assertNotNull(definitions);
        assertFalse("Definition for func_250 should be found", definitions.isEmpty());
        assertTrue("Symbol lookup latency of " + latencyMs + " ms must be strictly < 10.0 ms",
                latencyMs < 10.0);

        // Verify common symbol occurring in all 500 files
        List<LspLocation> commonOccurrences = indexService.findDefinitions("commonHelper");
        assertEquals(500, commonOccurrences.size());
    }

    @Test
    public void testWorkspaceSearchRoutingThroughInvertedIndex() {
        for (File f : testFiles) {
            indexService.indexFile(f);
        }

        SearchEngine engine = new SearchEngine();

        // Symbol search should locate candidate files instantly through index
        long start = System.nanoTime();
        List<SearchEngine.WorkspaceMatch> matches = engine.searchWorkspace(
                projectRoot,
                "func_123",
                false,
                false,
                false,
                indexService.getInvertedIndex(),
                DefaultVirtualFileSystem.getInstance());
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;

        assertNotNull(matches);
        assertEquals(1, matches.size());
        assertEquals("module_123.js", matches.get(0).file.getName());
        assertTrue("Indexed search should execute in < 20 ms", elapsedMs < 20);
    }

    private void runGarbageCollection() {
        for (int i = 0; i < 3; i++) {
            System.gc();
            try {
                Thread.sleep(50);
            } catch (InterruptedException ignored) {
            }
        }
    }

    private long getUsedMemoryBytes() {
        Runtime rt = Runtime.getRuntime();
        return rt.totalMemory() - rt.freeMemory();
    }
}
