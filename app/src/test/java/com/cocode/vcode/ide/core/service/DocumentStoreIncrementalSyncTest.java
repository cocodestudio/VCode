package com.cocode.vcode.ide.core.service;

import com.cocode.vcode.ide.core.lsp.OffsetIndexCache;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying {@link DocumentStore} versioning, incremental edit splicing,
 * coordinate mapping through {@link OffsetIndexCache}, and performance budgets.
 */
public class DocumentStoreIncrementalSyncTest {

    private DocumentStore documentStore;
    private static final String TEST_URI = "file:///workspace/src/app.js";

    @Before
    public void setUp() {
        documentStore = DocumentStore.getInstance();
        documentStore.clear();
    }

    @After
    public void tearDown() {
        if (documentStore != null) {
            documentStore.clear();
        }
    }

    @Test
    public void testInitialDocumentOpen() {
        String text = "function hello() {\n  return 1;\n}\n";
        TextSnapshot snapshot = documentStore.openDocument(TEST_URI, "javascript", 1, text);

        assertNotNull(snapshot);
        assertEquals(1, snapshot.getVersion());
        assertEquals("javascript", snapshot.getLanguageId());
        assertEquals(text, snapshot.getText());
        assertEquals(4, snapshot.getLineCount());
        assertEquals("function hello() {", snapshot.getLine(0));
        assertEquals("  return 1;", snapshot.getLine(1));
        assertEquals("}", snapshot.getLine(2));
    }

    @Test
    public void testSingleLineEdit() {
        String initial = "function hello() {\n  return 1;\n}\n";
        documentStore.openDocument(TEST_URI, "javascript", 1, initial);

        // Replace '1' with '42' on line 1: start at (1, 9), end at (1, 10)
        LspRange range = new LspRange(new LspPosition(1, 9), new LspPosition(1, 10));
        DocumentStore.EditDiff diff = documentStore.applyChange(TEST_URI, 2, range, 1, "42");

        assertNotNull(diff);
        assertEquals(1, diff.oldLength);
        assertEquals(2, diff.newLength);
        assertEquals("42", diff.text);

        TextSnapshot snapshot = documentStore.getSnapshot(TEST_URI);
        assertNotNull(snapshot);
        assertEquals(2, snapshot.getVersion());
        assertEquals("function hello() {\n  return 42;\n}\n", snapshot.getText());
        assertEquals("  return 42;", snapshot.getLine(1));

        // Coordinate to offset check
        int offsetOf42 = snapshot.toOffset(new LspPosition(1, 9));
        assertEquals('4', snapshot.getText().charAt(offsetOf42));
    }

    @Test
    public void testMultilineInsertAndRemove() {
        String initial = "first line\nsecond line\nthird line\n";
        documentStore.openDocument(TEST_URI, "javascript", 1, initial);

        // Replace 'second line' with 3 lines
        LspRange range = new LspRange(new LspPosition(1, 0), new LspPosition(1, 11));
        documentStore.applyChange(TEST_URI, 2, range, 11, "alpha\nbeta\ngamma");

        TextSnapshot snapshot = documentStore.getSnapshot(TEST_URI);
        assertNotNull(snapshot);
        assertEquals(2, snapshot.getVersion());
        assertEquals("first line\nalpha\nbeta\ngamma\nthird line\n", snapshot.getText());
        assertEquals(6, snapshot.getLineCount());
        assertEquals("alpha", snapshot.getLine(1));
        assertEquals("beta", snapshot.getLine(2));
        assertEquals("gamma", snapshot.getLine(3));
        assertEquals("third line", snapshot.getLine(4));

        // Delete 'beta\n'
        LspRange deleteRange = new LspRange(new LspPosition(2, 0), new LspPosition(3, 0));
        documentStore.applyChange(TEST_URI, 3, deleteRange, 5, "");

        TextSnapshot afterDelete = documentStore.getSnapshot(TEST_URI);
        assertNotNull(afterDelete);
        assertEquals(3, afterDelete.getVersion());
        assertEquals("first line\nalpha\ngamma\nthird line\n", afterDelete.getText());
        assertEquals(5, afterDelete.getLineCount());
        assertEquals("gamma", afterDelete.getLine(2));
    }

    @Test
    public void testFullDocumentReplacement() {
        documentStore.openDocument(TEST_URI, "javascript", 1, "old content");
        documentStore.applyChange(TEST_URI, 2, null, 0, "completely new content");

        TextSnapshot snapshot = documentStore.getSnapshot(TEST_URI);
        assertNotNull(snapshot);
        assertEquals(2, snapshot.getVersion());
        assertEquals("completely new content", snapshot.getText());
        assertEquals(1, snapshot.getLineCount());
    }

    @Test
    public void testSnapshotReuseWithoutEdits() {
        documentStore.openDocument(TEST_URI, "javascript", 1, "test content");
        TextSnapshot first = documentStore.getSnapshot(TEST_URI);

        for (int i = 0; i < 20; i++) {
            TextSnapshot subsequent = documentStore.getSnapshot(TEST_URI);
            assertSame("Snapshot must be cached and reused across unchanged versions", first, subsequent);
        }
    }

    @Test
    public void testIncrementalSyncLatencyMicrobenchmark() {
        // Construct a 5,000-line buffer
        StringBuilder sb = new StringBuilder(100_000);
        for (int i = 0; i < 5000; i++) {
            sb.append("const item_").append(i).append(" = ").append(i).append(";\n");
        }
        documentStore.openDocument(TEST_URI, "javascript", 1, sb.toString());

        // Warm up JIT
        for (int i = 0; i < 10; i++) {
            LspRange warmRange = new LspRange(new LspPosition(2500, 6), new LspPosition(2500, 7));
            documentStore.applyChange(TEST_URI, 2 + i, warmRange, 1, "x");
        }

        // Measure latency of 1-character edit in the middle of a 5,000-line buffer
        long startNanos = System.nanoTime();
        LspRange testRange = new LspRange(new LspPosition(2500, 6), new LspPosition(2500, 7));
        documentStore.applyChange(TEST_URI, 100, testRange, 1, "y");
        long elapsedNanos = System.nanoTime() - startNanos;

        double elapsedMs = elapsedNanos / 1_000_000.0;
        // Target threshold: < 2.0 ms
        assertTrue("Incremental sync on 5,000-line buffer must execute in < 2.0 ms (actual: " + elapsedMs + " ms)",
                elapsedMs < 2.0);
    }
}
