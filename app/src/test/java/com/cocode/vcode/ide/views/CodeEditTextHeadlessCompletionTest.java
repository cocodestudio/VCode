package com.cocode.vcode.ide.views;

import android.content.Context;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.core.lsp.LspDocumentManager;
import com.cocode.vcode.ide.core.lsp.LspEditorBridge;
import com.cocode.vcode.ide.core.lsp.model.InsertTextFormat;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;
import com.cocode.vcode.ide.core.model.CompletionItem;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.snippet.SnippetSession;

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
import static org.junit.Assert.assertTrue;

/**
 * Exercises {@link CodeEditText} completion insertion, deletion gating, and IME terminator
 * cancellation using the headless constructor so Robolectric executes without SDK 30 resource skips.
 */
@RunWith(RobolectricTestRunner.class)
public class CodeEditTextHeadlessCompletionTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private static final class HeadlessCodeEditText extends CodeEditText {
        final AtomicBoolean popupVisible = new AtomicBoolean(false);
        final AtomicBoolean getTextCalled = new AtomicBoolean(false);
        final AtomicInteger cancelCount = new AtomicInteger(0);
        final AtomicInteger dismissPopupCount = new AtomicInteger(0);
        final AtomicReference<List<CompletionItem>> shownItems = new AtomicReference<>();
        volatile CountDownLatch shownLatch;

        HeadlessCodeEditText(Context context) {
            super(context, true);
            setFileTypeForTest(FileType.JAVASCRIPT);
        }

        @Override
        public CharSequence getText() {
            getTextCalled.set(true);
            return super.getText();
        }

        @Override
        public boolean isAutoCompleteVisible() {
            return popupVisible.get();
        }

        @Override
        public void cancelAutoComplete() {
            cancelCount.incrementAndGet();
            super.cancelAutoComplete();
        }

        @Override
        public void dismissAutoCompletePopup() {
            dismissPopupCount.incrementAndGet();
            popupVisible.set(false);
            super.dismissAutoCompletePopup();
        }

        @Override
        public void showLspCompletions(List<CompletionItem> items) {
            shownItems.set(items);
            popupVisible.set(items != null && !items.isEmpty());
            CountDownLatch latch = shownLatch;
            if (latch != null) {
                latch.countDown();
            }
        }
    }

    private HeadlessCodeEditText editor;
    private LspEditorBridge bridge;
    private File jsFile;

    @Before
    public void setUp() throws IOException {
        Context context = RuntimeEnvironment.getApplication();
        context.setTheme(com.cocode.vcode.ide.R.style.Theme_VCode);
        LanguageServiceFacade.getInstance().setApplicationContext(context);
        com.cocode.vcode.ide.core.lsp.LspClientManager.getInstance().setApplicationContext(context);

        editor = new HeadlessCodeEditText(context);

        tempFolder.newFile("package.json");
        jsFile = tempFolder.newFile("headless_completion.js");
        bridge = new LspEditorBridge();
        bridge.attach(editor);
        bridge.setFile(jsFile);
        bridge.clearContentSyncPending();
        ShadowLooper.idleMainLooper();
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

    private void loadBuffer(String text, int cursorFlat) {
        Content content = editor.getContent();
        editor.setProgrammaticChange(true);
        try {
            content.loadText(text);
            editor.setSelection(cursorFlat);
        } finally {
            editor.setProgrammaticChange(false);
        }
        bridge.cancelPendingCompletion();
        ShadowLooper.idleMainLooper();
    }

    private boolean awaitLatchAndIdleMainLooper(CountDownLatch latch, long timeoutMs)
            throws InterruptedException {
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
    public void testInsertCompletion_dollarIdentifiersPreservedLiterally() {
        loadBuffer("$e", 2);
        CompletionItem dollarPrefix =
                new CompletionItem("$el", "$el", "HTMLElement", CompletionItem.Type.VALUE, 0);
        dollarPrefix.setReplaceLength(2);
        editor.insertCompletion(dollarPrefix);
        ShadowLooper.idleMainLooper();

        assertEquals("$el", editor.getContent().getText());
        assertEquals(3, editor.getSelectionStart());

        loadBuffer("jq", 2);
        CompletionItem dollarSuffix =
                new CompletionItem("jquery$", "jquery$", "Variable", CompletionItem.Type.VALUE, 0);
        dollarSuffix.setReplaceLength(2);
        editor.insertCompletion(dollarSuffix);
        ShadowLooper.idleMainLooper();

        assertEquals("jquery$", editor.getContent().getText());
    }

    @Test
    public void testInsertCompletion_logicalOrAndSinglePipeAndMutableAdditionalEdits() {
        loadBuffer("const x = fa", 12);
        CompletionItem fallbackExpr = new CompletionItem(
                "fallback || defaultVal",
                "fallback || defaultVal",
                "Expression",
                CompletionItem.Type.VALUE,
                0);
        fallbackExpr.setReplaceLength(2);
        editor.insertCompletion(fallbackExpr);
        ShadowLooper.idleMainLooper();

        assertEquals("const x = fallback || defaultVal", editor.getContent().getText());

        loadBuffer("deb", 3);
        CompletionItem singlePipe =
                new CompletionItem("debounce", "debounce(|)", "Function", CompletionItem.Type.FUNCTION, 0);
        singlePipe.setReplaceLength(3);
        editor.insertCompletion(singlePipe);
        ShadowLooper.idleMainLooper();

        assertEquals("debounce()", editor.getContent().getText());
        assertEquals(9, editor.getSelectionStart());

        loadBuffer("\ndeb", 4);
        TextEdit extraEdit = new TextEdit(new LspRange(0, 0, 0, 0), "// auto\n");
        CompletionItem withImmutableEdits = new CompletionItem(
                "debounce", "debounce()", "lodash", CompletionItem.Type.FUNCTION, -1);
        withImmutableEdits.setReplaceLength(3);
        withImmutableEdits.setAutoImportPath("utils/debounce.js");
        withImmutableEdits.setAdditionalTextEdits(Collections.singletonList(extraEdit));

        editor.insertCompletion(withImmutableEdits);
        ShadowLooper.idleMainLooper();

        String text = editor.getContent().getText();
        assertTrue("Expected auto-import edit to apply cleanly: " + text,
                text.contains("import { debounce } from './utils/debounce';"));
        assertTrue("Expected caller additionalTextEdit to remain intact: " + text,
                text.contains("// auto"));
        assertTrue("Expected completion body to be inserted: " + text,
                text.contains("debounce()"));
    }

    @Test
    public void testInputConnection_terminatorsCancelCompletionWithoutReopening() {
        loadBuffer("let a", 5);
        InputConnection ic = editor.onCreateInputConnection(new EditorInfo());
        assertNotNull(ic);

        editor.popupVisible.set(true);
        editor.cancelCount.set(0);
        ic.setComposingText("alpha", 1);
        ic.commitText(";", 1);
        ShadowLooper.idleMainLooper();

        assertTrue("Semicolon commit must invoke cancelAutoComplete()",
                editor.cancelCount.get() >= 1);
        assertFalse("Terminator commit must keep autocomplete closed", editor.isAutoCompleteVisible());

        editor.popupVisible.set(true);
        editor.cancelCount.set(0);
        ic.setComposingText("beta ", 1);
        ic.finishComposingText();
        ShadowLooper.idleMainLooper();

        assertTrue("Finishing composing text on space must invoke cancelAutoComplete()",
                editor.cancelCount.get() >= 1);
        assertFalse("Finishing composing text on whitespace must keep autocomplete closed",
                editor.isAutoCompleteVisible());
    }

    @Test
    public void testExecuteDeletion_andTriggerAutoComplete_delegateThroughBridgeSafely()
            throws InterruptedException {
        loadBuffer("temp", 4);
        editor.popupVisible.set(false);
        editor.cancelCount.set(0);

        editor.executeDeletion(() -> {
            editor.getContent().delete(0, 3, 0, 4);
            ContentPosition pos = editor.getContent().positionAt(3);
            editor.setSelection(editor.getContent().flatOffset(pos));
        });
        ShadowLooper.idleMainLooper();

        assertFalse(editor.wasAutoCompleteVisibleBeforeDelete());
        assertTrue("Deleting with hidden popup must cancel completion",
                editor.cancelCount.get() >= 1);

        loadBuffer("const label = 'abc';\nlabel.", 27);
        editor.getTextCalled.set(false);
        editor.shownItems.set(null);
        editor.shownLatch = new CountDownLatch(1);
        editor.triggerAutoComplete(true);

        assertTrue("Expected triggerAutoComplete to deliver completions via LspEditorBridge",
                awaitLatchAndIdleMainLooper(editor.shownLatch, 5000));
        List<CompletionItem> items = editor.shownItems.get();
        assertNotNull(items);
        assertFalse("Expected String completions from bridge", items.isEmpty());
        assertFalse("Manual completion trigger must never call editor.getText()",
                editor.getTextCalled.get());
    }

    @Test
    public void testInsertCompletion_consoleLogActivatesSnippetSessionWithPlaceholderSelected() {
        loadBuffer("console.lo", 10);

        CompletionItem logItem = new CompletionItem(
                "log", "log(${1:message})", "Built-in", CompletionItem.Type.SNIPPET, 0);
        logItem.setSnippet(true);
        logItem.setInsertTextFormat(InsertTextFormat.SNIPPET);
        logItem.setReplaceLength(2);

        editor.insertCompletion(logItem);
        ShadowLooper.idleMainLooper();

        assertEquals("console.log(message)", editor.getContent().getText());
        assertTrue("Snippet session must be active after inserting parametric method snippet",
                editor.isSnippetSessionActive());
        assertTrue("Placeholder $1 must be selected so subsequent typing replaces it immediately",
                editor.hasSelection());
        assertEquals("message", editor.getSelectedText());

        // Replace the active placeholder via commit text
        InputConnection ic = editor.onCreateInputConnection(new EditorInfo());
        assertNotNull(ic);
        ic.commitText("\"hello world\"", 1);
        ShadowLooper.idleMainLooper();

        assertEquals("console.log(\"hello world\")", editor.getContent().getText());
        assertFalse("Selection should collapse after replacing placeholder", editor.hasSelection());

        // Tab should advance to the exit position right after closing parenthesis
        editor.advanceSnippetTabstop();
        ShadowLooper.idleMainLooper();

        assertFalse("Session should terminate on final tabstop exit", editor.isSnippetSessionActive());
        assertEquals(editor.getContent().getText().length(), editor.getSelectionStart());
    }

    @Test
    public void testInsertCompletion_forKeywordSnippetTraversesAndSyncsMirrors() {
        loadBuffer("for", 3);

        String template = "for (let ${1:i} = 0; ${1:i} < ${2:array}.length; ${1:i}++) {\n\t$0\n}";
        CompletionItem forItem = new CompletionItem("for", template, "Keyword", CompletionItem.Type.SNIPPET, 0);
        forItem.setSnippet(true);
        forItem.setInsertTextFormat(InsertTextFormat.SNIPPET);
        forItem.setReplaceLength(3);

        editor.insertCompletion(forItem);
        ShadowLooper.idleMainLooper();

        assertTrue("Keyword snippet insertion must activate interactive SnippetSession",
                editor.isSnippetSessionActive());
        assertTrue("First tabstop $1 must be selected", editor.hasSelection());
        assertEquals("i", editor.getSelectedText());

        // Replacing $1 must simultaneously synchronize all 3 mirrored occurrences
        InputConnection ic = editor.onCreateInputConnection(new EditorInfo());
        assertNotNull(ic);
        ic.commitText("idx", 1);
        ShadowLooper.idleMainLooper();

        String bufferAfterEdit = editor.getContent().getText();
        assertTrue("Expected first mirror to update: " + bufferAfterEdit,
                bufferAfterEdit.contains("let idx = 0"));
        assertTrue("Expected second mirror to update: " + bufferAfterEdit,
                bufferAfterEdit.contains("idx < array.length"));
        assertTrue("Expected third mirror to update: " + bufferAfterEdit,
                bufferAfterEdit.contains("idx++"));

        // Advance to tabstop $2 (array)
        editor.advanceSnippetTabstop();
        ShadowLooper.idleMainLooper();

        assertTrue("SnippetSession must still be active at $2", editor.isSnippetSessionActive());
        assertEquals("array", editor.getSelectedText());

        // Shift+Tab should retreat back to $1 (idx)
        editor.retreatSnippetTabstop();
        ShadowLooper.idleMainLooper();

        assertTrue("SnippetSession must remain active after retreat", editor.isSnippetSessionActive());
        assertEquals("idx", editor.getSelectedText());

        // Advance through $2 to $0 (final exit)
        editor.advanceSnippetTabstop();
        ShadowLooper.idleMainLooper();
        editor.advanceSnippetTabstop();
        ShadowLooper.idleMainLooper();

        assertFalse("SnippetSession must terminate cleanly on reaching $0",
                editor.isSnippetSessionActive());
        ContentPosition exitPos = editor.getCursorPositionForTest();
        assertNotNull(exitPos);
        assertEquals("Cursor must land on the indented line inside the loop body", 1, exitPos.line);
    }

    @Test
    public void testInsertCompletion_zeroArgAndZeroDollarSnippetsPlaceCursorAccurately() {
        // 1. HTML tag with $0 placeholder: <h2>$0</h2>
        loadBuffer("<h1></h1>\n<h2", 13);
        CompletionItem h2Item = new CompletionItem("h2", "<h2>$0</h2>", "Tag", CompletionItem.Type.SNIPPET, 0);
        h2Item.setSnippet(true);
        h2Item.setInsertTextFormat(InsertTextFormat.SNIPPET);
        h2Item.setReplaceLength(3);

        editor.insertCompletion(h2Item);
        ShadowLooper.idleMainLooper();

        assertEquals("<h1></h1>\n<h2></h2>", editor.getContent().getText());
        assertFalse("Zero-placeholder snippet ($0 only) must terminate session immediately",
                editor.isSnippetSessionActive());
        assertEquals("Cursor must be placed exactly inside <h2>|</h2>",
                editor.getContent().getText().indexOf("</h2>"), editor.getSelectionStart());

        // 2. CSS property with $0 placeholder: display: $0;
        loadBuffer("body {\n  dis", 12);
        CompletionItem cssItem = new CompletionItem("display", "display: $0;", "CSS Property", CompletionItem.Type.SNIPPET, 0);
        cssItem.setSnippet(true);
        cssItem.setInsertTextFormat(InsertTextFormat.SNIPPET);
        cssItem.setReplaceLength(3);

        editor.insertCompletion(cssItem);
        ShadowLooper.idleMainLooper();

        assertEquals("body {\n  display: ;", editor.getContent().getText());
        assertFalse(editor.isSnippetSessionActive());
        assertEquals("Cursor must be placed between ': ' and ';'",
                editor.getContent().getText().indexOf(';'), editor.getSelectionStart());
    }

    @Test
    public void testInsertCompletion_autoImportCoordinatesShiftWithSnippetSession() {
        loadBuffer("\nconst res = ma", 15);

        CompletionItem mathItem = new CompletionItem(
                "max", "max(${1:a}, ${2:b})", "math", CompletionItem.Type.SNIPPET, 0);
        mathItem.setSnippet(true);
        mathItem.setInsertTextFormat(InsertTextFormat.SNIPPET);
        mathItem.setReplaceLength(2);

        TextEdit importEdit = new TextEdit(
                new LspRange(0, 0, 0, 0),
                "import { max } from './math';\n");
        mathItem.setAdditionalTextEdits(Collections.singletonList(importEdit));

        editor.insertCompletion(mathItem);
        ShadowLooper.idleMainLooper();

        String fullText = editor.getContent().getText();
        assertTrue("Import statement must appear at the top: " + fullText,
                fullText.startsWith("import { max } from './math';\n"));
        assertTrue("Method invocation must be present: " + fullText,
                fullText.contains("const res = max(a, b)"));

        assertTrue("SnippetSession must activate even with top-of-file auto-import shift",
                editor.isSnippetSessionActive());
        assertTrue("Active placeholder range must be selected", editor.hasSelection());
        assertEquals("a", editor.getSelectedText());
    }
}
