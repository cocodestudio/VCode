package com.cocode.vcode.ide.core.lsp;

import android.content.Context;

import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.core.extension.LanguageExtensionRegistry;
import com.cocode.vcode.ide.core.extension.LanguageModule;
import com.cocode.vcode.ide.core.extension.LanguageServiceProviderRegistry;
import com.cocode.vcode.ide.core.lsp.model.CompletionItemKind;
import com.cocode.vcode.ide.core.lsp.model.InsertTextFormat;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.model.MarkupKind;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;
import com.cocode.vcode.ide.core.model.CompletionItem;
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
        LanguageServiceFacade.getInstance().setApplicationContext(context);
        LspClientManager.getInstance().setApplicationContext(context);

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
            LspDocumentManager.getInstance().closeDocument(uri);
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
        AtomicReference<List<LspCompletionItem>> callbackItems = new AtomicReference<>();
        bridge.requestCompletion(new LspCallback<List<LspCompletionItem>>() {
            @Override
            public void onResult(List<LspCompletionItem> result) {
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
    public void testLosslessMetadataRoundTrip_acrossConverterAndBridgeConvertToLegacy() {
        LspDocument doc = new LspDocument("/tmp/sample.js", "con", "javascript", 1);
        com.cocode.vcode.ide.core.lsp.LspPosition pos = new com.cocode.vcode.ide.core.lsp.LspPosition(0, 3);

        CompletionItem richLegacy = new CompletionItem(
                "console.log",
                "console.log()",
                "Built-in",
                CompletionItem.Type.FUNCTION,
                -1,
                "/tmp/lib.js"
        );
        richLegacy.setReplaceLength(3);
        richLegacy.setReplaceAfterLength(2);
        richLegacy.setProximityBoost(140);
        richLegacy.setSortScore(950);
        richLegacy.setFilterText("console.log");
        richLegacy.setAutoImportPath("./lib");
        richLegacy.setDocumentation("Logs output to stdout.");
        richLegacy.setAdditionalTextEdits(Collections.singletonList(
                new TextEdit(new LspRange(0, 0, 0, 0), "// header\n")
        ));

        com.cocode.vcode.ide.core.lsp.model.CompletionItem modelItem =
                LspCompletionConverter.toModelItem(richLegacy, doc, 3, CompletionItemKind.FUNCTION);

        assertEquals(CompletionItemKind.FUNCTION, modelItem.kind);
        assertEquals(InsertTextFormat.PLAIN_TEXT, modelItem.insertTextFormat);
        assertEquals("console.log()", modelItem.insertText);
        assertFalse("Modern model insertText must not inject legacy '|' cursor markers",
                modelItem.insertText != null && modelItem.insertText.contains("|"));
        assertNotNull(modelItem.documentation);
        assertEquals(MarkupKind.MARKDOWN, modelItem.documentation.kind);
        assertEquals("Logs output to stdout.", modelItem.documentation.value);
        assertNotNull(modelItem.additionalTextEdits);
        assertEquals(1, modelItem.additionalTextEdits.size());

        List<LspCompletionItem> lspItems = LspCompletionConverter.fromModelItems(
                Collections.singletonList(modelItem), doc, pos, false);
        assertEquals(1, lspItems.size());

        LspCompletionItem roundTrippedLsp = lspItems.get(0);
        assertEquals(-1, roundTrippedLsp.cursorOffset);
        assertEquals(3, roundTrippedLsp.replaceLength);
        assertEquals(2, roundTrippedLsp.replaceAfterLength);
        assertEquals(140, roundTrippedLsp.proximityBoost);
        assertEquals(950, roundTrippedLsp.sortScore);
        assertEquals("console.log", roundTrippedLsp.filterText);
        assertEquals("./lib", roundTrippedLsp.autoImportPath);
        assertEquals("/tmp/lib.js", roundTrippedLsp.sourceUri);
        assertEquals("Logs output to stdout.", roundTrippedLsp.documentation);
        assertNotNull(roundTrippedLsp.additionalTextEdits);
        assertEquals(1, roundTrippedLsp.additionalTextEdits.size());

        List<CompletionItem> backToLegacy = bridge.convertToLegacy(lspItems);
        assertEquals(1, backToLegacy.size());
        CompletionItem finalLegacy = backToLegacy.get(0);
        assertEquals(-1, finalLegacy.getCursorOffset());
        assertEquals(3, finalLegacy.getReplaceLength());
        assertEquals(2, finalLegacy.getReplaceAfterLength());
        assertEquals(140, finalLegacy.getProximityBoost());
        assertEquals(950, finalLegacy.getSortScore());
        assertEquals("console.log", finalLegacy.getFilterText());
        assertEquals("./lib", finalLegacy.getAutoImportPath());
        assertEquals("/tmp/lib.js", finalLegacy.getSourceUri());
        assertEquals("Logs output to stdout.", finalLegacy.getDocumentation());
        assertNotNull(finalLegacy.getAdditionalTextEdits());
        assertEquals(1, finalLegacy.getAdditionalTextEdits().size());
        assertEquals(CompletionItem.Type.FUNCTION, finalLegacy.getType());

        // Legacy convert() still preserves PIPE cursor marker behavior for CursorPlacementTest compatibility
        CompletionItem pipeSrc = new CompletionItem(
                "warn", "console.warn()", "warn detail", CompletionItem.Type.FUNCTION, -1);
        pipeSrc.setDocumentation("Logs a warning message.");
        LspCompletionItem pipeLsp =
                LspCompletionConverter.convert(Collections.singletonList(pipeSrc)).get(0);
        assertEquals("console.warn(|)", pipeLsp.insertText);
        assertEquals(-1, pipeLsp.cursorOffset);
        assertEquals("warn detail", pipeLsp.detail);
        assertEquals("Logs a warning message.", pipeLsp.documentation);
    }

    @Test
    public void testLazyTextSnapshot_resolveSnapshotAndLegacyModuleUpgradePlaintext() throws IOException {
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

        // Simulate plaintext DocumentStore / LspDocumentManager entry upgraded by concrete JS languageId
        DocumentStore.getInstance().openDocument(uri, "plaintext", 1, "const msg = 'hi';\nmsg.");
        LspDocumentManager.getInstance().openDocument(uri, "const msg = 'hi';\nmsg.", "plaintext", 1);

        TextSnapshot upgraded = facade.resolveSnapshot(uri);
        assertNotNull(upgraded);
        assertEquals("plaintext", upgraded.getLanguageId());

        LspDocumentManager.getInstance().openDocument(uri, "const msg = 'hi';\nmsg.", "javascript", 2);
        TextSnapshot resolvedAfterLspOpen = facade.resolveSnapshot(uri);
        assertNotNull(resolvedAfterLspOpen);
        assertEquals("javascript", resolvedAfterLspOpen.getLanguageId());
        assertEquals("const msg = 'hi';\nmsg.", resolvedAfterLspOpen.getText());

        // Verify LegacyLspLanguageModule upgrades plaintext LspDocumentManager state during completion
        LspDocumentManager.getInstance().openDocument(uri, "const msg = 'hi';\nmsg.", "plaintext", 3);
        LanguageModule jsModule = LanguageExtensionRegistry.getInstance().getModule("javascript");
        assertNotNull(jsModule);
        LanguageServiceProviderRegistry.CompletionProvider provider =
                LanguageExtensionRegistry.getInstance().getProviderRegistry().getCompletionProvider("javascript");
        assertNotNull(provider);
        List<com.cocode.vcode.ide.core.lsp.model.CompletionItem> items = provider.provideCompletion(
                new TextSnapshot(uri, 4, "javascript", "const msg = 'hi';\nmsg."),
                new com.cocode.vcode.ide.core.lsp.model.LspPosition(1, 4),
                new CancellationToken()
        );
        assertNotNull(items);
        assertFalse("LegacyLspLanguageModule should complete after upgrading plaintext doc", items.isEmpty());
        LspDocument upgradedDoc = LspDocumentManager.getInstance().getDocument(uri);
        assertNotNull(upgradedDoc);
        assertEquals("javascript", upgradedDoc.languageId);

        facade.didClose(uri);
        LspDocumentManager.getInstance().closeDocument(uri);
    }
}
