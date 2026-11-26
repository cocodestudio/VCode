package com.cocode.vcode.ide.core.lsp;

import android.content.Context;

import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.CompletionItemKind;
import com.cocode.vcode.ide.core.lsp.model.InsertTextFormat;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.model.MarkupKind;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;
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
import java.io.FileWriter;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Verifies unified keystroke-to-bridge completion routing, terminator cancellation,
 * async ContentSnapshot dispatch without UI-thread toString(), lossless LSP metadata
 * round-trips, lazy TextSnapshot caching, and plaintext DocumentStore upgrades.
 */
@RunWith(RobolectricTestRunner.class)
public class CompletionPipelineUnificationTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private static final class RecordingCodeEditText extends CodeEditText {
        final AtomicBoolean programmaticOverride = new AtomicBoolean(false);
        final AtomicBoolean undoRedoOverride = new AtomicBoolean(false);
        final AtomicBoolean applyingHighlightOverride = new AtomicBoolean(false);
        final AtomicBoolean deletingOverride = new AtomicBoolean(false);
        final AtomicBoolean autoClosingOverride = new AtomicBoolean(false);
        final AtomicBoolean wasVisibleBeforeDeleteOverride = new AtomicBoolean(false);
        final AtomicBoolean autoCompleteVisible = new AtomicBoolean(false);
        final AtomicBoolean getTextCalled = new AtomicBoolean(false);
        final AtomicInteger dismissPopupCount = new AtomicInteger(0);
        final AtomicInteger dismissSignatureCount = new AtomicInteger(0);
        final AtomicReference<List<CompletionItem>> shownCompletions = new AtomicReference<>();
        volatile CountDownLatch shownLatch;

        RecordingCodeEditText(Context context) {
            super(context, true);
            setFileTypeForTest(FileType.JAVASCRIPT);
        }

        void resetCounters() {
            dismissPopupCount.set(0);
            dismissSignatureCount.set(0);
            getTextCalled.set(false);
            shownCompletions.set(null);
        }

        @Override
        public CharSequence getText() {
            getTextCalled.set(true);
            return super.getText();
        }

        @Override
        public void showLspCompletions(List<CompletionItem> items) {
            shownCompletions.set(items);
            autoCompleteVisible.set(items != null && !items.isEmpty());
            CountDownLatch latch = shownLatch;
            if (latch != null) {
                latch.countDown();
            }
        }

        @Override
        public void dismissAutoCompletePopup() {
            autoCompleteVisible.set(false);
            dismissPopupCount.incrementAndGet();
        }

        @Override
        public void dismissSignatureHint() {
            dismissSignatureCount.incrementAndGet();
        }

        @Override
        public boolean isAutoCompleteVisible() {
            return autoCompleteVisible.get();
        }

        @Override
        public boolean isProgrammaticChange() {
            return super.isProgrammaticChange() || programmaticOverride.get();
        }

        @Override
        public boolean isUndoRedoActive() {
            return super.isUndoRedoActive() || undoRedoOverride.get();
        }

        @Override
        public boolean isApplyingHighlight() {
            return super.isApplyingHighlight() || applyingHighlightOverride.get();
        }

        @Override
        public boolean isDeletingText() {
            return super.isDeletingText() || deletingOverride.get();
        }

        @Override
        public boolean isAutoClosing() {
            return super.isAutoClosing() || autoClosingOverride.get();
        }

        @Override
        public boolean wasAutoCompleteVisibleBeforeDelete() {
            return super.wasAutoCompleteVisibleBeforeDelete() || wasVisibleBeforeDeleteOverride.get();
        }
    }

    private Context context;
    private RecordingCodeEditText editor;
    private Content realContent;
    private LspEditorBridge bridge;
    private File jsFile;

    @Before
    public void setUp() throws IOException {
        context = RuntimeEnvironment.getApplication();
        context.setTheme(com.cocode.vcode.ide.R.style.Theme_VCode);
        com.cocode.vcode.ide.core.language.api.LanguageHub.getInstance().initialize(context);

        editor = new RecordingCodeEditText(context);
        realContent = editor.getContent();

        jsFile = tempFolder.newFile("app.js");
        bridge = new LspEditorBridge();
        bridge.attach(editor);
        bridge.setFile(jsFile);
        bridge.clearContentSyncPending();
        ShadowLooper.idleMainLooper();
        editor.resetCounters();
    }

    @After
    public void tearDown() {
        if (bridge != null) {
            bridge.detach();
            bridge.reset();
        }
        if (jsFile != null) {
            String uri = jsFile.getAbsolutePath();
            LanguageServiceFacade.getInstance().didClose(uri);
            DocumentStore.getInstance().closeDocument(uri);
        }
    }

    private void setEditorTextAndCursor(String text, int line, int col) {
        editor.programmaticOverride.set(true);
        try {
            realContent.loadText(text);
            int flat = realContent.flatOffset(new ContentPosition(line, col));
            editor.setSelection(flat);
        } finally {
            editor.programmaticOverride.set(false);
        }
        bridge.cancelPendingCompletion();
        ShadowLooper.idleMainLooper();
    }

    private boolean awaitLatchAndIdleMainLooper(CountDownLatch latch, long timeoutMs) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (System.nanoTime() < deadline) {
            ShadowLooper.idleMainLooper();
            if (latch.await(15, TimeUnit.MILLISECONDS)) {
                ShadowLooper.idleMainLooper();
                return true;
            }
        }
        ShadowLooper.idleMainLooper();
        return latch.getCount() == 0;
    }

    @Test
    public void testUnifiedTriggers_acceptRequiredSymbolsAndTemplateInterpolation() throws InterruptedException {
        String[] triggers = new String[]{
                "obj.",
                "ns:",
                "<",
                "<di",
                "getElementById(\"",
                "./utils/",
                "@",
                "@param",
                "jQuery$",
                "`hello ${",
                "myVar"
        };
        for (String text : triggers) {
            setEditorTextAndCursor(text, 0, text.length());
            bridge.requestCompletion(0, text.length());
            assertNotNull("Expected completion request to start for trigger text: " + text,
                    bridge.getActiveCompletionToken());
        }

        // End-to-end async completion round-trip via requestCompletion(line, col)
        String jsSource = "const msg = 'hello';\nmsg.";
        setEditorTextAndCursor(jsSource, 1, 4);
        editor.shownCompletions.set(null);
        editor.shownLatch = new CountDownLatch(1);
        bridge.requestCompletion(1, 4);

        assertTrue("Timed out waiting for async bridge completions",
                awaitLatchAndIdleMainLooper(editor.shownLatch, 5000));
        List<CompletionItem> delivered = editor.shownCompletions.get();
        assertNotNull("Bridge must deliver converted completions to editor", delivered);
        assertFalse("Expected String prototype completions after 'msg.'", delivered.isEmpty());
        boolean hasStringMethod = false;
        for (CompletionItem ci : delivered) {
            if ("toUpperCase".equals(ci.getLabel()) || "slice".equals(ci.getLabel())) {
                hasStringMethod = true;
                break;
            }
        }
        assertTrue("Expected String method completion after 'msg.': " + delivered, hasStringMethod);
        assertFalse("LspEditorBridge must capture ContentSnapshot instead of calling editor.getText()",
                editor.getTextCalled.get());
    }

    @Test
    public void testTerminatorChars_cancelPendingCompletionImmediately() {
        setEditorTextAndCursor("obj.", 0, 4);
        bridge.requestCompletion(0, 4);
        assertNotNull(bridge.getActiveCompletionToken());

        String[] terminators = new String[]{"let x = 1;", "let x = ", "let\t", "fn()", "arr[0]", "if (true) {}"};
        for (String termText : terminators) {
            setEditorTextAndCursor(termText, 0, termText.length());
            bridge.requestCompletion(0, termText.length());
            assertNull("Expected terminator to clear active completion token: " + termText,
                    bridge.getActiveCompletionToken());
            assertFalse(editor.autoCompleteVisible.get());
        }

        // Newline terminator on line 1, col 0
        setEditorTextAndCursor("obj.\n", 1, 0);
        bridge.requestCompletion(1, 0);
        assertNull(bridge.getActiveCompletionToken());
        assertTrue("Expected dismissAutoCompletePopup() on terminators",
                editor.dismissPopupCount.get() >= terminators.length + 1);
    }

    @Test
    public void testContentMutationDeletionAutoCloseAndUndo_bridgeLifecycle() {
        setEditorTextAndCursor("", 0, 0);
        editor.resetCounters();

        // Undo suppresses completion and cancels pending token
        editor.undoRedoOverride.set(true);
        realContent.insert(0, 0, "temp");
        editor.setSelection(4);
        assertTrue(editor.dismissPopupCount.get() > 0);
        assertTrue(editor.dismissSignatureCount.get() > 0);
        assertNull(bridge.getActiveCompletionToken());
        editor.undoRedoOverride.set(false);

        // Deleting when popup was hidden cancels instead of triggering completion
        editor.resetCounters();
        editor.autoCompleteVisible.set(false);
        editor.wasVisibleBeforeDeleteOverride.set(false);
        editor.deletingOverride.set(true);
        realContent.delete(0, 3, 0, 4);
        editor.setSelection(3);
        editor.deletingOverride.set(false);
        assertTrue(editor.dismissPopupCount.get() > 0);
        assertNull(bridge.getActiveCompletionToken());

        // Auto-closing a bracket preserves completion scheduling without throwing
        editor.autoClosingOverride.set(true);
        realContent.insert(0, 3, "()");
        editor.autoClosingOverride.set(false);
        assertNull("Pending scheduled runnable waits on debounce before creating active token",
                bridge.getActiveCompletionToken());
        bridge.cancelPendingCompletion();
        ShadowLooper.idleMainLooper();
    }

    @Test
    public void testAsyncSnapshotRequests_neverFlattenContentViaEditorGetText() throws InterruptedException {
        setEditorTextAndCursor("const title = 'VCode';\ntitle.", 1, 6);
        editor.getTextCalled.set(false);

        CountDownLatch callbackLatch = new CountDownLatch(1);
        AtomicReference<List<CompletionItem>> callbackItems = new AtomicReference<>();
        bridge.requestCompletion(new LspCallback<List<CompletionItem>>() {
            @Override
            public void onResult(List<CompletionItem> result) {
                callbackItems.set(result);
                callbackLatch.countDown();
            }

            @Override
            public void onError(String errorMessage) {
                callbackLatch.countDown();
            }
        });

        // Exercise the other snapshot-capturing LSP entry points as well
        bridge.requestDefinition(null);
        bridge.requestReferences(null);
        bridge.requestHover(null);
        bridge.requestSignatureHelp(null);
        bridge.requestFormatting(null);

        // UI thread must only capture ContentSnapshot, never editor.getText()
        assertFalse("UI-thread request paths must never flatten Content via editor.getText()",
                editor.getTextCalled.get());

        assertTrue("Timed out waiting for requestCompletion callback",
                awaitLatchAndIdleMainLooper(callbackLatch, 5000));
        assertNotNull(callbackItems.get());
        assertFalse("Expected completions from ContentSnapshot path", callbackItems.get().isEmpty());
        assertFalse("Background completion path must never call editor.getText()",
                editor.getTextCalled.get());
    }

    @Test
    public void testLosslessMetadataRoundTrip_canonicalCompletionItemAndResolvedTextEdit() {
        TextSnapshot snapshot = new TextSnapshot("/tmp/sample.js", 1, "javascript", "con");

        CompletionItem richItem = new CompletionItem(
                "console.log",
                "console.log()",
                "Built-in",
                CompletionItem.Type.FUNCTION,
                -1,
                "/tmp/lib.js"
        );
        richItem.setReplaceLength(3);
        richItem.setReplaceAfterLength(2);
        richItem.setProximityBoost(140);
        richItem.setSortScore(950);
        richItem.setFilterText("console.log");
        richItem.setAutoImportPath("./lib");
        richItem.setDocumentation("Logs output to stdout.");
        richItem.setAdditionalTextEdits(Collections.singletonList(
                new TextEdit(new LspRange(0, 0, 0, 0), "// header\n")
        ));

        CompletionItem resolved = richItem.withResolvedTextEdit(snapshot, 3, CompletionItemKind.FUNCTION, null, null);

        assertEquals(CompletionItemKind.FUNCTION, resolved.kind);
        assertEquals(InsertTextFormat.PLAIN_TEXT, resolved.insertTextFormat);
        assertEquals("console.log()", resolved.insertText);
        assertFalse("Canonical model insertText must not inject legacy '|' cursor markers",
                resolved.insertText != null && resolved.insertText.contains("|"));
        assertNotNull(resolved.documentation);
        assertEquals(MarkupKind.MARKDOWN, resolved.documentation.kind);
        assertEquals("Logs output to stdout.", resolved.documentation.value);
        assertNotNull(resolved.textEdit);
        assertEquals("console.log()", resolved.textEdit.newText);
        assertEquals(-1, resolved.getCursorOffset());
        assertEquals(3, resolved.getReplaceLength());
        assertEquals(2, resolved.getReplaceAfterLength());
        assertEquals(140, resolved.getProximityBoost());
        assertEquals(950, resolved.getSortScore());
        assertEquals("console.log", resolved.getFilterText());
        assertEquals("./lib", resolved.getAutoImportPath());
        assertEquals("/tmp/lib.js", resolved.getSourceUri());
        assertEquals("Logs output to stdout.", resolved.getDocumentation());
        assertNotNull(resolved.additionalTextEdits);
        assertEquals(1, resolved.additionalTextEdits.size());
        assertEquals(CompletionItem.Type.FUNCTION, resolved.getType());
    }

    @Test
    public void testLazyTextSnapshot_resolveSnapshotAndLanguageHubCompletion() throws IOException {
        AtomicInteger supplierCalls = new AtomicInteger(0);
        TextSnapshot lazy = new TextSnapshot("/tmp/lazy.js", 3, "javascript", () -> {
            supplierCalls.incrementAndGet();
            return "const value = 42;\nreturn value;";
        }, null);
        assertEquals("Supplier must remain un-evaluated until text is requested", 0, supplierCalls.get());

        assertEquals(18, lazy.toOffset(new com.cocode.vcode.ide.core.lsp.model.LspPosition(1, 0)));
        assertEquals("Lazy supplier should materialize once when accessed", 1, supplierCalls.get());
        OffsetIndexCache idx = lazy.getOffsetIndexCache();
        assertNotNull(idx);
        assertEquals(2, idx.getLineCount());

        // Write a file to disk and ensure resolveSnapshot upgrades plaintext and respects live edits
        File diskFile = tempFolder.newFile("live.js");
        try (FileWriter fw = new FileWriter(diskFile)) {
            fw.write("const fromDisk = true;");
        }
        String uri = diskFile.getAbsolutePath();
        LanguageServiceFacade facade = LanguageServiceFacade.getInstance();
        facade.didClose(uri);

        TextSnapshot diskFallback = facade.resolveSnapshot(uri);
        assertNotNull(diskFallback);
        assertEquals(0, diskFallback.getVersion());
        assertEquals("javascript", diskFallback.getLanguageId());

        // Simulate plaintext DocumentStore entry upgraded by concrete JS languageId
        DocumentStore.getInstance().openDocument(uri, "plaintext", 1, "const msg = 'hi';\nmsg.");
        TextSnapshot initialSnap = facade.resolveSnapshot(uri);
        assertNotNull(initialSnap);
        assertEquals("plaintext", initialSnap.getLanguageId());

        DocumentStore.getInstance().openDocument(uri, "javascript", 2, "const msg = 'hi';\nmsg.");
        TextSnapshot resolvedAfterOpen = facade.resolveSnapshot(uri);
        assertNotNull(resolvedAfterOpen);
        assertEquals("javascript", resolvedAfterOpen.getLanguageId());
        assertEquals("const msg = 'hi';\nmsg.", resolvedAfterOpen.getText());

        // Verify LanguageHub routes javascript completion using TextSnapshot
        LspServer server = LanguageHub.getInstance().getOrStartServer("javascript");
        assertNotNull(server);
        List<CompletionItem> items = server.completion(
                new TextSnapshot(uri, 4, "javascript", "const msg = 'hi';\nmsg."),
                new com.cocode.vcode.ide.core.lsp.model.LspPosition(1, 4)
        );
        assertNotNull(items);
        assertFalse("LanguageHub JS server should return String prototype completions", items.isEmpty());

        facade.didClose(uri);
        DocumentStore.getInstance().closeDocument(uri);
    }
}
