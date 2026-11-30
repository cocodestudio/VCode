package com.cocode.vcode.ide.core.service;

import com.cocode.vcode.ide.core.diagnostic.DiagnosticEngine;
import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.lsp.OffsetIndexCache;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.model.Problem;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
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
        for (int i = 0; i < 50; i++) {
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

    @Test
    public void testLazySnapshotApplyChange_defersMaterialization() {
        Content content = new Content();
        content.insert(0, 0, "function greet() {\n  return 'hello';\n}\n");
        Content.ContentSnapshot snap = content.snapshot();

        documentStore.openDocument(TEST_URI, "javascript", 1, "initial");
        DocumentStore.EditDiff diff = documentStore.applyChange(TEST_URI, 2, snap);

        assertNotNull(diff);
        assertEquals(snap.length(), diff.newLength);

        TextSnapshot snapshot = documentStore.getSnapshot(TEST_URI);
        assertNotNull(snapshot);
        assertEquals(2, snapshot.getVersion());
        assertEquals("javascript", snapshot.getLanguageId());
        assertEquals(content.lineCount(), snapshot.getLineCount());
        assertEquals(content.length(), snapshot.length());

        // Coordinate conversion without requiring eager text
        com.cocode.vcode.ide.core.lsp.model.LspPosition pos = snapshot.toPosition(10);
        assertEquals(0, pos.line);
        assertEquals(10, pos.character);

        // Materialize on access
        assertEquals("function greet() {\n  return 'hello';\n}\n", snapshot.getText());
        assertEquals("  return 'hello';", snapshot.getLine(1));
    }

    @Test
    public void testLazySnapshotFollowedByIncrementalEdit() {
        Content content = new Content();
        content.insert(0, 0, "line 1\nline 2\nline 3\n");
        Content.ContentSnapshot snap = content.snapshot();

        documentStore.openDocument(TEST_URI, "javascript", 1, "initial");
        documentStore.applyChange(TEST_URI, 2, snap);

        // Perform incremental edit on top of snapshot: replace 'line 2' with 'modified line'
        LspRange range = new LspRange(new LspPosition(1, 0), new LspPosition(1, 6));
        documentStore.applyChange(TEST_URI, 3, range, 6, "modified line");

        TextSnapshot snapshot = documentStore.getSnapshot(TEST_URI);
        assertNotNull(snapshot);
        assertEquals(3, snapshot.getVersion());
        assertEquals("line 1\nmodified line\nline 3\n", snapshot.getText());
        assertEquals(4, snapshot.getLineCount());
    }

    @Test
    public void testOpenDocumentWithSnapshot() {
        Content content = new Content();
        content.insert(0, 0, "const config = { active: true };\n");
        Content.ContentSnapshot snap = content.snapshot();

        TextSnapshot snapshot = documentStore.openDocument(TEST_URI, "javascript", 1, snap);
        assertNotNull(snapshot);
        assertEquals(1, snapshot.getVersion());
        assertEquals(snap.length(), snapshot.length());
        assertEquals("const config = { active: true };\n", snapshot.getText());
    }

    @Test
    public void testConcurrentGetTextMemoization_invokesSupplierAtMostOnce() throws Exception {
        java.util.concurrent.atomic.AtomicInteger supplierInvocationCount = new java.util.concurrent.atomic.AtomicInteger(0);
        String expectedText = "function heavyMaterialization() { return 42; }\n";
        java.util.function.Supplier<String> supplier = () -> {
            supplierInvocationCount.incrementAndGet();
            try {
                Thread.sleep(10);
            } catch (InterruptedException ignored) {
            }
            return expectedText;
        };

        TextSnapshot snapshot = new TextSnapshot(TEST_URI, 1, "javascript", supplier, null);
        int threadCount = 8;
        java.util.concurrent.ExecutorService executor = java.util.concurrent.Executors.newFixedThreadPool(threadCount);
        java.util.concurrent.CountDownLatch startLatch = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch doneLatch = new java.util.concurrent.CountDownLatch(threadCount);
        String[] results = new String[threadCount];

        for (int i = 0; i < threadCount; i++) {
            final int index = i;
            executor.submit(() -> {
                try {
                    startLatch.await();
                    results[index] = snapshot.getText();
                } catch (Exception e) {
                    throw new RuntimeException(e);
                } finally {
                    doneLatch.countDown();
                }
            });
        }

        startLatch.countDown();
        boolean finished = doneLatch.await(5, java.util.concurrent.TimeUnit.SECONDS);
        executor.shutdown();
        assertTrue("All concurrent worker threads must complete within timeout", finished);

        assertEquals("Supplier must be invoked at most once across concurrent worker threads",
                1, supplierInvocationCount.get());

        for (int i = 0; i < threadCount; i++) {
            assertSame("All threads must receive the exact same memoized String instance",
                    results[0], results[i]);
            assertEquals(expectedText, results[i]);
        }
    }

    @Test
    public void testRenameOpenDocumentsSingleFile() {
        String oldUri = "file:///workspace/src/app.js";
        String newUri = "file:///workspace/src/main.js";
        String text = "const initial = 123;";

        documentStore.openDocument(oldUri, "javascript", 4, text);
        assertTrue(documentStore.isDocumentOpen(oldUri));

        documentStore.renameOpenDocuments(oldUri, newUri);

        assertFalse("Old URI should be removed", documentStore.isDocumentOpen(oldUri));
        assertTrue("New URI should be active", documentStore.isDocumentOpen(newUri));

        TextSnapshot snapshot = documentStore.getSnapshot(newUri);
        assertNotNull(snapshot);
        assertEquals(4, snapshot.getVersion());
        assertEquals("javascript", snapshot.getLanguageId());
        assertEquals(text, snapshot.getText());
    }

    @Test
    public void testRenameOpenDocumentsDirectoryRecursive() {
        String file1 = "file:///workspace/src/index.js";
        String file2 = "file:///workspace/src/components/Button.js";
        String unaffected = "file:///workspace/src2/other.js";

        documentStore.openDocument(file1, "javascript", 1, "index content");
        documentStore.openDocument(file2, "javascript", 2, "button content");
        documentStore.openDocument(unaffected, "javascript", 3, "unaffected content");

        // Rename /workspace/src -> /workspace/lib
        documentStore.renameOpenDocuments("file:///workspace/src", "file:///workspace/lib");

        assertFalse(documentStore.isDocumentOpen(file1));
        assertFalse(documentStore.isDocumentOpen(file2));

        String newFile1 = "file:///workspace/lib/index.js";
        String newFile2 = "file:///workspace/lib/components/Button.js";

        assertTrue(documentStore.isDocumentOpen(newFile1));
        assertTrue(documentStore.isDocumentOpen(newFile2));
        assertTrue(documentStore.isDocumentOpen(unaffected));

        assertEquals("index content", documentStore.getSnapshot(newFile1).getText());
        assertEquals("button content", documentStore.getSnapshot(newFile2).getText());
        assertEquals("unaffected content", documentStore.getSnapshot(unaffected).getText());
    }

    @Test
    public void testRenameOpenDocumentsWithContentSnapshot() {
        Content content = new Content();
        content.insert(0, 0, "export default function App() {}");
        Content.ContentSnapshot contentSnapshot = content.snapshot();

        String oldUri = "file:///workspace/src/App.js";
        String newUri = "file:///workspace/src/AppRenamed.js";

        documentStore.openDocument(oldUri, "javascript", 10, contentSnapshot);
        assertTrue(documentStore.isDocumentOpen(oldUri));

        documentStore.renameOpenDocuments(oldUri, newUri);

        assertFalse(documentStore.isDocumentOpen(oldUri));
        assertTrue(documentStore.isDocumentOpen(newUri));

        TextSnapshot snapshot = documentStore.getSnapshot(newUri);
        assertNotNull(snapshot);
        assertEquals(10, snapshot.getVersion());
        assertEquals("export default function App() {}", snapshot.getText());
    }

    @Test
    public void testCloseOpenDocumentsUnderPathSingleFile() {
        String fileUri = "file:///workspace/src/app.js";
        documentStore.openDocument(fileUri, "javascript", 1, "const a = 1;");
        assertTrue(documentStore.isDocumentOpen(fileUri));

        java.util.List<String> closed = documentStore.closeOpenDocumentsUnderPath(fileUri);
        assertEquals(1, closed.size());
        assertFalse(documentStore.isDocumentOpen(fileUri));
        assertNull(documentStore.getSnapshot(fileUri));
    }

    @Test
    public void testCloseOpenDocumentsUnderPathRecursiveDirectory() {
        String file1 = "file:///workspace/src/app.js";
        String file2 = "file:///workspace/src/components/Button.js";
        String sibling = "file:///workspace/src_sibling/other.js";

        documentStore.openDocument(file1, "javascript", 1, "app");
        documentStore.openDocument(file2, "javascript", 2, "btn");
        documentStore.openDocument(sibling, "javascript", 3, "other");

        java.util.List<String> closed = documentStore.closeOpenDocumentsUnderPath("file:///workspace/src");
        assertEquals(2, closed.size());
        assertFalse(documentStore.isDocumentOpen(file1));
        assertFalse(documentStore.isDocumentOpen(file2));
        assertTrue("Sibling directory with matching prefix must not be closed", documentStore.isDocumentOpen(sibling));
    }

    @Test
    public void testRenameOpenDocumentsClearsDiagnosticCache() {
        String oldUri = "file:///workspace/src/stale.js";
        String newUri = "file:///workspace/src/fresh.js";

        documentStore.openDocument(oldUri, "javascript", 1, "const x = 1;");
        Diagnostic diag = new Diagnostic(new LspRange(new LspPosition(0, 0), new LspPosition(0, 5)),
                DiagnosticSeverity.WARNING, "Syntax warning");
        DiagnosticEngine.updateFastLaneDiagnostics(oldUri, new java.io.File(oldUri), Collections.singletonList(diag));
        assertFalse(DiagnosticEngine.getMergedProblems(oldUri).isEmpty());

        documentStore.renameOpenDocuments(oldUri, newUri);

        assertTrue("Diagnostic cache for oldUri must be cleared on rename",
                DiagnosticEngine.getMergedProblems(oldUri).isEmpty());
        assertTrue(documentStore.isDocumentOpen(newUri));
    }
}
