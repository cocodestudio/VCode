package com.cocode.vcode.ide.core.vfs;

import com.cocode.vcode.ide.core.lsp.index.InvertedSymbolIndex;

import org.junit.Before;
import org.junit.Test;

import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying {@link InvertedSymbolIndex} high-speed symbol lookups (< 1 ms latency),
 * multi-file query accuracy, and memory budget (< 1.5 MB for 50,000 occurrences).
 */
public class InvertedSymbolIndexTest {

    private InvertedSymbolIndex index;

    @Before
    public void setUp() {
        index = new InvertedSymbolIndex();
    }

    @Test
    public void testIndexAndQueryLatencyAcross50Files() {
        int fileCount = 50;
        int symbolsPerFile = 20; // 1,000 symbols total

        // Index 1,000 symbols across 50 files
        for (int f = 1; f <= fileCount; f++) {
            String path = "/project/src/module_" + f + ".js";
            int fileId = index.getOrCreateFileId(path);
            for (int s = 0; s < symbolsPerFile; s++) {
                String name = "symbol_f" + f + "_s" + s;
                index.indexSymbol(name, fileId, s * 40, 1);
            }
        }

        // Add a known target symbol "myFunc" into file 7 at offset 256
        String targetPath = "/project/src/module_7.js";
        int targetFileId = index.getFileId(targetPath);
        int targetOffset = 256;
        int targetKind = 2; // FUNCTION
        index.indexSymbol("myFunc", targetFileId, targetOffset, targetKind);

        // Warm up JIT
        for (int i = 0; i < 100; i++) {
            index.findOccurrences("myFunc");
        }

        // Benchmark query latency
        long startNano = System.nanoTime();
        List<InvertedSymbolIndex.Location> results = index.findOccurrences("myFunc");
        long elapsedNano = System.nanoTime() - startNano;
        double elapsedMs = elapsedNano / 1_000_000.0;

        // Verify latency is strictly < 1.0 ms
        assertTrue("findOccurrences took " + elapsedMs + " ms, expected < 1.0 ms", elapsedMs < 1.0);

        // Verify accurate file IDs and offsets
        assertNotNull(results);
        assertEquals(1, results.size());
        InvertedSymbolIndex.Location loc = results.get(0);
        assertEquals(targetFileId, loc.fileId);
        assertEquals(targetOffset, loc.offset);
        assertEquals(targetKind, loc.kind);
        assertEquals(targetPath, loc.uri);
    }

    @Test
    public void testMultiFileSymbolOccurrencesAndCandidateFiles() {
        // "render" occurs in 3 different files
        int f1 = index.getOrCreateFileId("/project/src/view1.js");
        int f2 = index.getOrCreateFileId("/project/src/view2.js");
        int f3 = index.getOrCreateFileId("/project/src/view3.js");

        index.indexSymbol("render", f1, 10, 2);
        index.indexSymbol("render", f2, 20, 2);
        index.indexSymbol("render", f3, 30, 2);

        List<InvertedSymbolIndex.Location> occs = index.findOccurrences("render");
        assertEquals(3, occs.size());

        Set<String> candidateFiles = index.findCandidateFiles("render");
        assertEquals(3, candidateFiles.size());
        assertTrue(candidateFiles.contains("/project/src/view1.js"));
        assertTrue(candidateFiles.contains("/project/src/view2.js"));
        assertTrue(candidateFiles.contains("/project/src/view3.js"));
    }

    @Test
    public void testFileRemovalCleansPostings() {
        int f1 = index.getOrCreateFileId("/project/src/test.js");
        index.indexSymbol("alpha", f1, 100, 1);
        index.indexSymbol("beta", f1, 200, 2);

        assertEquals(1, index.findOccurrences("alpha").size());
        assertEquals(1, index.findOccurrences("beta").size());

        // Remove file
        index.removeFile(f1);

        assertTrue(index.findOccurrences("alpha").isEmpty());
        assertTrue(index.findOccurrences("beta").isEmpty());
        assertTrue(index.findCandidateFiles("alpha").isEmpty());
    }

    @Test
    public void testMemoryFootprintFor50000Occurrences() {
        int fileCount = 500;
        int occurrencesPerFile = 100; // 50,000 total occurrences

        for (int f = 1; f <= fileCount; f++) {
            String path = "/project/src/file_" + f + ".js";
            int fileId = index.getOrCreateFileId(path);
            for (int s = 0; s < occurrencesPerFile; s++) {
                String sym = "sym_" + (s % 5000); // 5,000 distinct symbols reused across files
                index.indexSymbol(sym, fileId, s * 16, 1);
            }
        }

        assertEquals(50_000, index.getTotalOccurrences());

        long estimatedBytes = index.estimateMemoryBytes();
        double estimatedMb = estimatedBytes / (1024.0 * 1024.0);

        // Must remain strictly under 1.5 MB for 50,000 occurrences
        assertTrue("Estimated memory is " + estimatedMb + " MB, expected < 1.5 MB", estimatedMb < 1.5);
    }
}
