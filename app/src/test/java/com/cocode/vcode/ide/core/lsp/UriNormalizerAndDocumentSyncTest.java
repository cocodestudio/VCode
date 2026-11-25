package com.cocode.vcode.ide.core.lsp;

import android.content.Context;

import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.Hover;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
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
 * Verifies canonical URI normalization across {@link DocumentStore} and {@link LanguageServiceFacade},
 * single-source-of-truth snapshot sharing, and synchronous debounce flushing in {@link LspEditorBridge}.
 */
@RunWith(RobolectricTestRunner.class)
public class UriNormalizerAndDocumentSyncTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Before
    public void setUp() {
        DocumentStore.getInstance().clear();
    }

    @After
    public void tearDown() {
        DocumentStore.getInstance().clear();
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
    public void testUriNormalizer_preservesContentUriAndCanonicalizesRelativeSegments() throws IOException {
        String safUri = "content://com.android.externalstorage.documents/document/primary%3Asrc%2Fapp.js";
        assertEquals("content:// URIs must stay verbatim without File or percent mangling",
                safUri, UriNormalizer.normalize(safUri));

        File sub = tempFolder.newFolder("sub");
        File target = new File(sub, "module.js");
        target.createNewFile();
        String expectedCanonical = target.getCanonicalPath();

        String dotDotRaw = sub.getPath() + File.separator + ".." + File.separator + "sub" + File.separator + "." + File.separator + "module.js";
        String dotDotUri = "file://" + dotDotRaw.replace('\\', '/');

        assertEquals(expectedCanonical, UriNormalizer.normalize(dotDotRaw));
        assertEquals(expectedCanonical, UriNormalizer.normalize(dotDotUri));
    }

    @Test
    public void testDocumentStore_handlesContentUriSafely() {
        String safUri = "content://com.android.externalstorage.documents/document/primary%3Anotes%2Ftodo.js";
        DocumentStore store = DocumentStore.getInstance();

        TextSnapshot opened = store.openDocument(safUri, "javascript", 1, "const a = 1;\n");
        assertEquals(safUri, opened.getUri());
        assertTrue(store.isDocumentOpen(safUri));
        assertEquals(1, store.getDocumentVersion(safUri));
        assertEquals("javascript", store.getLanguageId(safUri));
        assertTrue(store.getOpenUris().contains(safUri));

        store.applyChange(
                safUri,
                2,
                new LspRange(new LspPosition(0, 10), new LspPosition(0, 11)),
                1,
                "99"
        );
        TextSnapshot updated = store.getSnapshot(safUri);
        assertNotNull(updated);
        assertEquals("const a = 99;\n", updated.getText());
        assertEquals(2, store.getDocumentVersion(safUri));

        assertTrue(store.closeDocument(safUri));
        assertFalse(store.isDocumentOpen(safUri));
        assertNull(store.getSnapshot(safUri));
    }

    @Test
    public void testDocumentStore_resolvesDirectlyAcrossRawAndFileUrisWithoutDuplicateText() throws IOException {
        File file = tempFolder.newFile("shared.js");
        String rawUri = file.getAbsolutePath();
        String fileUri = file.toURI().toString();

        TextSnapshot snapV1 = DocumentStore.getInstance().openDocument(fileUri, "javascript", 1, "const x = 1;\n");
        TextSnapshot resolvedV1 = LanguageServiceFacade.getInstance().resolveSnapshot(rawUri);
        assertNotNull(resolvedV1);
        assertEquals(1, resolvedV1.getVersion());
        assertEquals("javascript", resolvedV1.getLanguageId());
        assertSame("Facade snapshot resolution must share DocumentStore's TextSnapshot String without copying",
                snapV1.getText(), resolvedV1.getText());
        assertSame("Repeated lookups across raw and file URIs must return the same TextSnapshot",
                snapV1, DocumentStore.getInstance().getSnapshot(rawUri));

        // Mutate via DocumentStore and confirm resolveSnapshot immediately reflects v2
        DocumentStore.getInstance().applyChange(
                fileUri,
                2,
                new LspRange(new LspPosition(0, 10), new LspPosition(0, 11)),
                1,
                "42"
        );
        TextSnapshot snapV2 = DocumentStore.getInstance().getSnapshot(rawUri);
        TextSnapshot resolvedV2 = LanguageServiceFacade.getInstance().resolveSnapshot(rawUri);
        assertNotNull(snapV2);
        assertNotNull(resolvedV2);
        assertNotSame(snapV1, resolvedV2);
        assertEquals(2, resolvedV2.getVersion());
        assertEquals("const x = 42;\n", resolvedV2.getText());
        assertSame(snapV2.getText(), resolvedV2.getText());

        // Closing in DocumentStore evicts snapshot cleanly
        DocumentStore.getInstance().closeDocument(fileUri);
        assertNull(DocumentStore.getInstance().getSnapshot(rawUri));
        assertFalse(DocumentStore.getInstance().isDocumentOpen(fileUri));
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
            bridge.requestHover(new LspCallback<Hover>() {
                @Override
                public void onResult(Hover result) {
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
            AtomicReference<List<CompletionItem>> itemsRef = new AtomicReference<>();
            CountDownLatch settledLatch = new CountDownLatch(1);

            bridge.requestCompletion(new LspCallback<List<CompletionItem>>() {
                @Override
                public void onResult(List<CompletionItem> result) {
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
