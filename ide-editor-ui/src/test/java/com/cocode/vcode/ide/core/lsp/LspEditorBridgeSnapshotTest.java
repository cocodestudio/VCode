package com.cocode.vcode.ide.core.lsp;

import android.content.Context;

import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.views.CodeEditText;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.IOException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;

/**
 * Unit tests verifying cheap main-thread {@link TextSnapshot} snapshot caching and reuse
 * in {@link LspEditorBridge} to eliminate redundant string allocations.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30)
public class LspEditorBridgeSnapshotTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private LspEditorBridge bridge;
    private CodeEditText editor;
    private File testFile1;
    private File testFile2;

    @Before
    public void setUp() throws IOException {

        Context context = RuntimeEnvironment.getApplication();
        context.setTheme(androidx.appcompat.R.style.Theme_AppCompat_DayNight);

        editor = new CodeEditText(context);
        editor.setFileType(FileType.JAVASCRIPT);
        editor.setText("function testSnapshot() {\n  return 42;\n}\n");

        testFile1 = tempFolder.newFile("test1.js");
        testFile2 = tempFolder.newFile("test2.js");

        bridge = new LspEditorBridge();
        bridge.attach(editor);
        bridge.setFile(testFile1);
    }

    @After
    public void tearDown() {
        if (bridge != null) {
            bridge.detach();
            bridge.reset();
        }
    }

    @Test
    public void testSnapshotReuseWhenVersionUnchanged() {
        TextSnapshot firstSnapshot = bridge.buildSnapshot();
        assertNotNull(firstSnapshot);
        assertEquals(testFile1.getAbsolutePath(), firstSnapshot.getUri());

        // Caret movement and selection changes do not increment docVersion.
        // Consecutive snapshot requests must return the exact same cached instance.
        for (int i = 0; i < 50; i++) {
            TextSnapshot subsequentSnapshot = bridge.buildSnapshot();
            assertSame("Snapshot must be reused without string allocation when version is unchanged",
                    firstSnapshot, subsequentSnapshot);
        }
    }

    @Test
    public void testSnapshotRebuiltWhenVersionIncrements() {
        TextSnapshot firstSnapshot = bridge.buildSnapshot();
        assertNotNull(firstSnapshot);

        // Simulate a content edit incrementing docVersion
        bridge.docVersion.incrementAndGet();

        TextSnapshot secondSnapshot = bridge.buildSnapshot();
        assertNotNull(secondSnapshot);
        assertNotSame("Snapshot must be rebuilt once docVersion increments", firstSnapshot, secondSnapshot);
        assertEquals(bridge.docVersion.get(), secondSnapshot.getVersion());

        // Further calls without edit should reuse second snapshot
        TextSnapshot thirdSnapshot = bridge.buildSnapshot();
        assertSame(secondSnapshot, thirdSnapshot);
    }

    @Test
    public void testSnapshotInvalidatedOnFileSwitch() {
        TextSnapshot firstFileSnapshot = bridge.buildSnapshot();
        assertNotNull(firstFileSnapshot);

        // Switch active editor file
        bridge.setFile(testFile2);

        TextSnapshot secondFileSnapshot = bridge.buildSnapshot();
        assertNotNull(secondFileSnapshot);
        assertNotSame("Snapshot must be invalidated and rebuilt for the new file",
                firstFileSnapshot, secondFileSnapshot);
        assertEquals(testFile2.getAbsolutePath(), secondFileSnapshot.getUri());
    }

    @Test
    public void testSnapshotInvalidatedOnReset() {
        TextSnapshot firstSnapshot = bridge.buildSnapshot();
        assertNotNull(firstSnapshot);

        bridge.reset();
        bridge.attach(editor);
        bridge.setFile(testFile1);

        TextSnapshot rebuiltSnapshot = bridge.buildSnapshot();
        assertNotNull(rebuiltSnapshot);
        assertNotSame("Resetting bridge must invalidate cached snapshot",
                firstSnapshot, rebuiltSnapshot);
    }

    @Test
    public void testFlushPendingChangesSync_commitsLazySnapshotToDocumentStore() {
        bridge.clearContentSyncPending();
        DocumentStore store = DocumentStore.getInstance();
        store.clear();

        editor.getContent().insert(0, 0, "function testSnapshot() {\n  return 42;\n}\n");
        bridge.flushPendingChangesSync();

        TextSnapshot snapshot = store.getSnapshot(testFile1.getAbsolutePath());
        assertNotNull("DocumentStore must have snapshot after flushPendingChangesSync", snapshot);
        assertEquals("javascript", snapshot.getLanguageId());
        assertEquals("function testSnapshot() {\n  return 42;\n}\n", snapshot.getText());

        int initialVersion = snapshot.getVersion();

        // Perform edit in editor
        editor.getContent().insert(0, 0, "// leading comment\n");
        bridge.flushPendingChangesSync();

        TextSnapshot updatedSnapshot = store.getSnapshot(testFile1.getAbsolutePath());
        assertNotNull(updatedSnapshot);
        assertEquals(initialVersion + 1, updatedSnapshot.getVersion());
        assertEquals("// leading comment\nfunction testSnapshot() {\n  return 42;\n}\n", updatedSnapshot.getText());
    }
}
