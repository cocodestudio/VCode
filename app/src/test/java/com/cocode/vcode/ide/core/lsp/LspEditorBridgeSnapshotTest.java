package com.cocode.vcode.ide.core.lsp;

import android.content.Context;

import com.cocode.vcode.ide.core.model.FileType;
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
 * Unit tests verifying cheap main-thread {@link LspDocument} snapshot caching and reuse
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
        FeatureFlags.P0_SAFETY_FIXES_ENABLED = true;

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
        FeatureFlags.P0_SAFETY_FIXES_ENABLED = true;
        if (bridge != null) {
            bridge.detach();
            bridge.reset();
        }
    }

    @Test
    public void testSnapshotReuseWhenVersionUnchanged() {
        LspDocument firstSnapshot = bridge.buildSnapshot();
        assertNotNull(firstSnapshot);
        assertEquals(testFile1.getAbsolutePath(), firstSnapshot.uri);

        // Caret movement and selection changes do not increment docVersion.
        // Consecutive snapshot requests must return the exact same cached instance.
        for (int i = 0; i < 50; i++) {
            LspDocument subsequentSnapshot = bridge.buildSnapshot();
            assertSame("Snapshot must be reused without string allocation when version is unchanged",
                    firstSnapshot, subsequentSnapshot);
        }
    }

    @Test
    public void testSnapshotRebuiltWhenVersionIncrements() {
        LspDocument firstSnapshot = bridge.buildSnapshot();
        assertNotNull(firstSnapshot);

        // Simulate a content edit incrementing docVersion
        bridge.docVersion.incrementAndGet();

        LspDocument secondSnapshot = bridge.buildSnapshot();
        assertNotNull(secondSnapshot);
        assertNotSame("Snapshot must be rebuilt once docVersion increments", firstSnapshot, secondSnapshot);
        assertEquals(bridge.docVersion.get(), secondSnapshot.version);

        // Further calls without edit should reuse second snapshot
        LspDocument thirdSnapshot = bridge.buildSnapshot();
        assertSame(secondSnapshot, thirdSnapshot);
    }

    @Test
    public void testSnapshotInvalidatedOnFileSwitch() {
        LspDocument firstFileSnapshot = bridge.buildSnapshot();
        assertNotNull(firstFileSnapshot);

        // Switch active editor file
        bridge.setFile(testFile2);

        LspDocument secondFileSnapshot = bridge.buildSnapshot();
        assertNotNull(secondFileSnapshot);
        assertNotSame("Snapshot must be invalidated and rebuilt for the new file",
                firstFileSnapshot, secondFileSnapshot);
        assertEquals(testFile2.getAbsolutePath(), secondFileSnapshot.uri);
    }

    @Test
    public void testFallbackWhenFlagDisabled() {
        FeatureFlags.P0_SAFETY_FIXES_ENABLED = false;

        LspDocument firstSnapshot = bridge.buildSnapshot();
        LspDocument secondSnapshot = bridge.buildSnapshot();

        assertNotNull(firstSnapshot);
        assertNotNull(secondSnapshot);
        assertNotSame("Without safety flag, snapshots must not be cached across calls",
                firstSnapshot, secondSnapshot);
    }
}
