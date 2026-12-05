package com.cocode.vcode.ide.core.performance;

import com.cocode.vcode.ide.core.completion.staticdata.StaticAssetReader;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.core.editor.text.UndoStack;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Performance and RAM optimization regression tests verifying zero-allocation
 * snapshot caching in {@link Content} and memory eviction of raw static asset JSON buffers.
 */
public class RamOptimizationTest {

    private Content content;
    private UndoStack undoStack;

    @Before
    public void setUp() {
        content = new Content();
        undoStack = new UndoStack();
    }

    @After
    public void tearDown() {
        StaticAssetReader.resetForTest();
        StaticCompletionLoader.resetForTest();
    }

    private UndoStack.EditorSnapshot snap(int line, int col) {
        return new UndoStack.EditorSnapshot(new ContentPosition(line, col), null, 0, 0);
    }

    @Test
    public void testContentFullTextSnapshotCachingZeroAllocation() {
        content = new Content("function calculateTotal(items) {\n  let sum = 0;\n  for (let item of items) {\n    sum += item.price;\n  }\n  return sum;\n}");
        int initialModCount = content.getModCount();

        // Initial snapshot generation
        String firstSnapshot = content.getText();

        // 100 consecutive calls without mutations must return the exact same String instance
        for (int i = 0; i < 100; i++) {
            String subsequent = content.getText();
            assertSame("Full-text snapshot must be cached and reused without reallocating string", firstSnapshot, subsequent);
        }

        assertEquals("Mod count must remain unchanged during read-only access", initialModCount, content.getModCount());
    }

    @Test
    public void testContentSnapshotInvalidationOnInsert() {
        content = new Content("const x = 10;");
        String snapshotBefore = content.getText();
        int modBefore = content.getModCount();

        content.insert(0, 13, "\nconst y = 20;");
        assertEquals("Insert must increment modCount", modBefore + 1, content.getModCount());

        String snapshotAfter = content.getText();
        assertNotSame("Mutating the document must invalidate the cached snapshot", snapshotBefore, snapshotAfter);
        assertEquals("const x = 10;\nconst y = 20;", snapshotAfter);

        // Subsequent reads reuse the new snapshot
        assertSame("Subsequent reads must cache the new snapshot", snapshotAfter, content.getText());
    }

    @Test
    public void testContentSnapshotInvalidationOnDelete() {
        content = new Content("const greeting = 'hello world';");
        String snapshotBefore = content.getText();
        int modBefore = content.getModCount();

        // Delete ' world'
        content.delete(0, 23, 0, 29);
        assertEquals("Delete must increment modCount", modBefore + 1, content.getModCount());

        String snapshotAfter = content.getText();
        assertNotSame("Delete must invalidate previous full-text snapshot", snapshotBefore, snapshotAfter);
        assertEquals("const greeting = 'hello';", snapshotAfter);
        assertSame(snapshotAfter, content.getText());
    }

    @Test
    public void testContentSnapshotInvalidationOnReplace() {
        content = new Content("let status = 'pending';");
        String snapshotBefore = content.getText();
        int modBefore = content.getModCount();

        content.replace(0, 14, 0, 21, "active");
        assertEquals("Replace must increment modCount", modBefore + 1, content.getModCount());

        String snapshotAfter = content.getText();
        assertNotSame("Replace must invalidate previous full-text snapshot", snapshotBefore, snapshotAfter);
        assertEquals("let status = 'active';", snapshotAfter);
        assertSame(snapshotAfter, content.getText());
    }

    @Test
    public void testContentSnapshotInvalidationOnLoadText() {
        content = new Content("first document");
        String first = content.getText();
        int modBefore = content.getModCount();

        content.loadText("second document completely replaced");
        assertEquals("loadText must increment modCount", modBefore + 1, content.getModCount());

        String second = content.getText();
        assertNotSame(first, second);
        assertEquals("second document completely replaced", second);
        assertSame(second, content.getText());
    }

    @Test
    public void testContentUndoRedoBumpsModCountAndRebuildsSnapshot() {
        content = new Content("");
        UndoStack.EditorSnapshot before = snap(0, 0);
        UndoStack.EditorSnapshot after = snap(0, 7);

        content.insert(0, 0, "initial");
        undoStack.recordInsert(0, 0, "initial", before, after);
        undoStack.commitPending();

        String snapshot1 = content.getText();
        assertEquals("initial", snapshot1);
        int mod1 = content.getModCount();

        // Undo
        undoStack.undo(content);
        assertTrue(content.getModCount() > mod1);
        String snapshot2 = content.getText();
        assertNotSame(snapshot1, snapshot2);
        assertEquals("", snapshot2);

        // Redo
        undoStack.redo(content);
        assertTrue(content.getModCount() > mod1 + 1);
        String snapshot3 = content.getText();
        assertNotSame(snapshot2, snapshot3);
        assertEquals("initial", snapshot3);
    }

    @Test
    public void testStaticAssetReaderClearRawJsonStrings() {
        String testAsset = "completions/sample_test_asset.json";
        String sampleJson = "{\"items\":[{\"name\":\"testKey\",\"type\":\"string\"}]}";

        StaticAssetReader.setAssetOverride(testAsset, sampleJson);
        String cached = StaticAssetReader.readAsset(testAsset);
        assertEquals(sampleJson, cached);

        // Clear raw JSON strings
        StaticAssetReader.clearRawJsonStrings();
        StaticCompletionLoader.clearRawJsonStrings();

        // Verify reader remains functional without crashing
        StaticAssetReader.resetForTest();
    }
}
