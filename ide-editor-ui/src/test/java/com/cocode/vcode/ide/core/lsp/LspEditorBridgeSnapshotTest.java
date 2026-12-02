package com.cocode.vcode.ide.core.lsp;

import android.content.Context;
import android.os.Looper;

import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.language.api.LanguagePlugin;
import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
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
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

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

    @Test
    public void testCodeEditTextShiftsCollapsedFoldsSynchronouslyOnInsertAndDelete() {
        editor.getContent().loadText("const top = 1;\nfunction foo() {\n  return 1;\n}\n");
        editor.setFoldingRanges(Collections.singletonList(new FoldingRange(1, 2)));
        editor.toggleFold(1);

        assertTrue(editor.isLineCollapsed(1));
        assertTrue(editor.isLineInsideCollapsedBlock(2));
        assertFalse(editor.isLineInsideCollapsedBlock(3));

        // Insert a new line above the collapsed fold -> shifts 1 -> 2 without unfolding
        editor.getContent().insert(0, 0, "const header = 0;\n");
        assertFalse(editor.isLineCollapsed(1));
        assertTrue(editor.isLineCollapsed(2));
        assertFalse(editor.isLineInsideCollapsedBlock(2));
        assertTrue(editor.isLineInsideCollapsedBlock(3));
        assertFalse(editor.isLineInsideCollapsedBlock(4));

        // Delete the line above the collapsed fold -> shifts 2 -> 1 without unfolding
        editor.getContent().delete(0, 0, 1, 0);
        assertTrue(editor.isLineCollapsed(1));
        assertTrue(editor.isLineInsideCollapsedBlock(2));
        assertFalse(editor.isLineInsideCollapsedBlock(3));
    }

    @Test
    public void testStaleVersionAndUriFoldingResponsesAreDroppedAndPreviousTokenCancelled() throws Exception {
        bridge.clearContentSyncPending();
        DocumentStore.getInstance().clear();
        editor.setFoldingRanges(Collections.emptyList());
        editor.getContent().loadText("function test() {\n  return 1;\n}\n");
        bridge.flushPendingChangesSync();

        LanguageHub hub = LanguageHub.getInstance();
        LanguagePlugin.FoldingRangeProvider previousProvider = hub.getFoldingRangeProvider("javascript");
        List<CancellationToken> capturedTokens = new CopyOnWriteArrayList<>();
        CountDownLatch firstEntered = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch secondEntered = new CountDownLatch(1);
        CountDownLatch releaseSecond = new CountDownLatch(1);
        CountDownLatch thirdEntered = new CountDownLatch(1);
        CountDownLatch releaseThird = new CountDownLatch(1);
        AtomicInteger callCount = new AtomicInteger(0);

        try {
            hub.registerFoldingRangeProvider("javascript", (snapshot, token) -> {
                int idx = callCount.incrementAndGet();
                if (token != null) {
                    capturedTokens.add(token);
                }
                if (idx == 1) {
                    firstEntered.countDown();
                    try {
                        releaseFirst.await(2, TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                    }
                    return Collections.singletonList(new FoldingRange(0, 1));
                }
                if (idx == 2) {
                    secondEntered.countDown();
                    try {
                        releaseSecond.await(2, TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                    }
                    return Collections.singletonList(new FoldingRange(0, 2));
                }
                if (idx == 4) {
                    thirdEntered.countDown();
                    try {
                        releaseThird.await(2, TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                    }
                    return Collections.singletonList(new FoldingRange(0, 2));
                }
                return Collections.singletonList(new FoldingRange(1, 2));
            });

            // 1. Stale version response must be dropped when content version advances mid-flight
            long v1 = editor.getContent().getVersion();
            bridge.getIntelligenceController().requestAndApplyFoldingRanges(testFile1.getAbsolutePath(), v1);
            assertTrue("First fold provider call must start", firstEntered.await(2, TimeUnit.SECONDS));

            editor.getContent().insert(0, 0, "// mutated\n");
            releaseFirst.countDown();
            Thread.sleep(100);
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            assertTrue("Stale version fold response must be dropped", editor.getFoldingRanges().isEmpty());

            // 2. Starting a new folding request cancels the previous in-flight token
            long v2 = editor.getContent().getVersion();
            bridge.flushPendingChangesSync();
            bridge.getIntelligenceController().requestAndApplyFoldingRanges(testFile1.getAbsolutePath(), v2);
            assertTrue("Second fold provider call must start", secondEntered.await(2, TimeUnit.SECONDS));
            bridge.getIntelligenceController().requestAndApplyFoldingRanges(testFile1.getAbsolutePath(), v2);
            assertTrue("In-flight folding token must be cancelled when superseded", capturedTokens.get(1).isCancelled());
            releaseSecond.countDown();
            Thread.sleep(100);
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            // 3. Switching active file drops responses for the previous URI
            editor.setFoldingRanges(Collections.emptyList());
            long v3 = editor.getContent().getVersion();
            bridge.getIntelligenceController().requestAndApplyFoldingRanges(testFile1.getAbsolutePath(), v3);
            assertTrue("Third fold provider call must start", thirdEntered.await(2, TimeUnit.SECONDS));
            bridge.setFile(testFile2);
            releaseThird.countDown();
            Thread.sleep(100);
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            assertTrue("Stale URI fold response must be dropped after file switch", editor.getFoldingRanges().isEmpty());
        } finally {
            releaseFirst.countDown();
            releaseSecond.countDown();
            releaseThird.countDown();
            if (previousProvider != null) {
                hub.registerFoldingRangeProvider("javascript", previousProvider);
            }
        }
    }
}
