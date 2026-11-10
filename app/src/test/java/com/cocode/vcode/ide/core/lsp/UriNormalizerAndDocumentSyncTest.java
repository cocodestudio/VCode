package com.cocode.vcode.ide.core.lsp;

import android.content.Context;

import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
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
import org.robolectric.shadows.ShadowLooper;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Verifies canonical URI normalization across {@link DocumentStore} and {@link LspDocumentManager},
 * single-source-of-truth snapshot sharing, and synchronous debounce flushing in {@link LspEditorBridge}.
 */
@RunWith(RobolectricTestRunner.class)
public class UriNormalizerAndDocumentSyncTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Before
    public void setUp() {
        DocumentStore.getInstance().clear();
        LspDocumentManager.getInstance().clear();
    }

    @After
    public void tearDown() {
        DocumentStore.getInstance().clear();
        LspDocumentManager.getInstance().clear();
    }

    @Test
    public void testUriNormalizer_unifiesFileSchemesAndEncodings() throws IOException {
        File dir = tempFolder.newFolder("my project");
        File file = new File(dir, "index.js");
        String expected = file.getAbsolutePath();

        String rawPath = file.getPath();
        String fileSingleSlash = "file:" + rawPath.replace('\\', '/');
        String fileTripleSlash = file.toURI().toString();
        String percentEncoded = fileTripleSlash.replace(" ", "%20");

        assertEquals(expected, UriNormalizer.normalize(rawPath));
        assertEquals(expected, UriNormalizer.normalize(fileSingleSlash));
        assertEquals(expected, UriNormalizer.normalize(fileTripleSlash));
        assertEquals(expected, UriNormalizer.normalize(percentEncoded));
        assertNull(UriNormalizer.normalize(null));
    }

    @Test
    public void testLspDocumentManager_readsDirectlyFromDocumentStoreWithoutDuplicateText() throws IOException {
        File file = tempFolder.newFile("shared.js");
        String rawUri = file.getAbsolutePath();
        String fileUri = file.toURI().toString();

        TextSnapshot snapV1 = DocumentStore.getInstance().openDocument(fileUri, "javascript", 1, "const x = 1;\n");
        LspDocument docV1 = LspDocumentManager.getInstance().getDocument(rawUri);
        assertNotNull(docV1);
        assertEquals(1, docV1.version);
        assertEquals("javascript", docV1.languageId);
        assertSame("LspDocument view must share TextSnapshot's String without duplicating storage",
                snapV1.getText(), docV1.text);
        assertSame("Repeated getDocument calls for the same snapshot must return cached LspDocument",
                docV1, LspDocumentManager.getInstance().getDocument(fileUri));

        // Mutate via DocumentStore and confirm LspDocumentManager immediately reflects v2
        DocumentStore.getInstance().applyChange(
                fileUri,
                2,
                new LspRange(new LspPosition(0, 10), new LspPosition(0, 11)),
                1,
                "42"
        );
        TextSnapshot snapV2 = DocumentStore.getInstance().getSnapshot(rawUri);
        LspDocument docV2 = LspDocumentManager.getInstance().getDocument(rawUri);
        assertNotNull(snapV2);
        assertNotNull(docV2);
        assertNotSame(docV1, docV2);
        assertEquals(2, docV2.version);
        assertEquals("const x = 42;\n", docV2.text);
        assertSame(snapV2.getText(), docV2.text);

        // Closing in DocumentStore evicts LspDocumentManager view
        DocumentStore.getInstance().closeDocument(fileUri);
        assertNull(LspDocumentManager.getInstance().getDocument(rawUri));
        assertFalse(LspDocumentManager.getInstance().isDocumentOpen(fileUri));
    }

    @Test
    public void testFlushPendingChangesSync_cancels75msDebounceAndCommitsImmediately() throws IOException {
        Context context = RuntimeEnvironment.getApplication();
        CodeEditText editor = new CodeEditText(context, true) {
            {
                setFileTypeForTest(FileType.JAVASCRIPT);
            }
        };

        File jsFile = tempFolder.newFile("debounce.js");
        String uri = jsFile.getAbsolutePath();

        LspEditorBridge bridge = new LspEditorBridge();
        bridge.attach(editor);
        bridge.setFile(jsFile);
        bridge.clearContentSyncPending();
        ShadowLooper.idleMainLooper();

        try {
            Content content = editor.getContent();
            content.loadText("const item = 'abc';\nitem");
            // Simulate a keystroke insert '.' which schedules the 75ms changeSyncRunnable
            content.insert(1, 4, ".");
            int versionAfterKeystroke = bridge.docVersion.get();

            // Before the 75ms debounce fires, invoke flushPendingChangesSync() / requestHover()
            bridge.requestHover(new LspCallback<HoverInfo>() {
                @Override
                public void onResult(HoverInfo result) {
                }

                @Override
                public void onError(String errorMessage) {
                }
            });

            int flushedVersion = bridge.docVersion.get();
            assertTrue("flushPendingChangesSync must increment docVersion", flushedVersion > versionAfterKeystroke);

            TextSnapshot storeSnap = DocumentStore.getInstance().getSnapshot(uri);
            assertNotNull("DocumentStore must have committed snapshot immediately", storeSnap);
            assertEquals("const item = 'abc';\nitem.", storeSnap.getText());
            assertEquals(flushedVersion, storeSnap.getVersion());

            // Advance main looper past 75ms debounce window and verify docVersion does not re-trigger
            ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS);
            assertEquals(flushedVersion, bridge.docVersion.get());
        } finally {
            bridge.detach();
            bridge.reset();
            DocumentStore.getInstance().closeDocument(uri);
        }
    }

    @Test
    public void testStaleCallbackDiscardedWhenDocVersionAdvances() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        CodeEditText editor = new CodeEditText(context, true) {
            {
                setFileTypeForTest(FileType.JAVASCRIPT);
            }
        };

        File jsFile = tempFolder.newFile("stale.js");
        String uri = jsFile.getAbsolutePath();

        LspEditorBridge bridge = new LspEditorBridge();
        bridge.attach(editor);
        bridge.setFile(jsFile);
        bridge.clearContentSyncPending();
        ShadowLooper.idleMainLooper();

        try {
            Content content = editor.getContent();
            content.loadText("const str = 'hi';\nstr.");
            editor.setSelection(content.length());

            AtomicInteger deliveredCount = new AtomicInteger(0);
            AtomicBoolean errorDelivered = new AtomicBoolean(false);
            AtomicReference<List<LspCompletionItem>> itemsRef = new AtomicReference<>();
            CountDownLatch settledLatch = new CountDownLatch(1);

            bridge.requestCompletion(new LspCallback<List<LspCompletionItem>>() {
                @Override
                public void onResult(List<LspCompletionItem> result) {
                    deliveredCount.incrementAndGet();
                    itemsRef.set(result);
                    settledLatch.countDown();
                }

                @Override
                public void onError(String errorMessage) {
                    errorDelivered.set(true);
                    settledLatch.countDown();
                }
            });

            // Immediately bump docVersion to simulate a newer keystroke arriving before UI delivery
            bridge.docVersion.incrementAndGet();

            // Wait briefly for worker execution and drain main looper
            Thread.sleep(150);
            ShadowLooper.idleMainLooper();

            assertEquals("Stale completion result must be discarded when docVersion changed", 0, deliveredCount.get());
            assertFalse("Stale error must be discarded when docVersion changed", errorDelivered.get());
            assertNull(itemsRef.get());
        } finally {
            bridge.detach();
            bridge.reset();
            DocumentStore.getInstance().closeDocument(uri);
        }
    }
}
