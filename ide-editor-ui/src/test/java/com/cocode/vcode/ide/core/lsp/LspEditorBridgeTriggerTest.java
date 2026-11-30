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

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying autocomplete triggering discipline in {@link LspEditorBridge}.
 * Ensures semicolons, whitespace, and non-trigger delimiters dismiss autocomplete immediately,
 * even when preceding text on the line contains commas or function argument patterns.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30)
public class LspEditorBridgeTriggerTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private LspEditorBridge bridge;
    private CodeEditText editor;
    private File testFile;

    @Before
    public void setUp() throws IOException {
        Context context = RuntimeEnvironment.getApplication();
        context.setTheme(androidx.appcompat.R.style.Theme_AppCompat_DayNight);

        editor = new CodeEditText(context);
        editor.setFileType(FileType.JAVASCRIPT);

        testFile = tempFolder.newFile("sample.js");

        bridge = new LspEditorBridge();
        bridge.attach(editor);
        bridge.setFile(testFile);
    }

    @After
    public void tearDown() {
        if (bridge != null) {
            bridge.detach();
            bridge.reset();
        }
    }

    @Test
    public void testSemicolonDismissesAndSuppressesAutocomplete() {
        editor.setText("let x = 1;");
        editor.setSelection("let x = 1;".length());

        bridge.performCompletion();

        assertFalse("Popup must not be showing after typing semicolon", editor.isAutoCompleteVisible());
        assertNull("No active completion token should remain after semicolon", bridge.getActiveCompletionToken());
    }

    @Test
    public void testSpaceAfterCommaLineDismissesAutocomplete() {
        // Line contains commas, which previously caused lineHasCallArgHint to bypass whitespace check
        String text = "function test(a, b) { ";
        editor.setText(text);
        editor.setSelection(text.length());

        bridge.performCompletion();

        assertFalse("Popup must not show when typing spaces even if line has commas", editor.isAutoCompleteVisible());
        assertNull("Completion token must not be scheduled on whitespace", bridge.getActiveCompletionToken());
    }

    @Test
    public void testNewlineDismissesAutocomplete() {
        editor.setText("const arr = [1, 2];\n");
        editor.setSelection("const arr = [1, 2];\n".length());

        bridge.performCompletion();

        assertFalse("Popup must not show after newline", editor.isAutoCompleteVisible());
        assertNull("Completion token must not be scheduled on newline", bridge.getActiveCompletionToken());
    }

    @Test
    public void testClosingBracketDismissesAutocomplete() {
        editor.setText("const arr = [1, 2]");
        editor.setSelection("const arr = [1, 2]".length());

        bridge.performCompletion();

        assertFalse("Popup must not show after closing bracket", editor.isAutoCompleteVisible());
        assertNull("Completion token must not be scheduled on closing bracket", bridge.getActiveCompletionToken());
    }

    @Test
    public void testPrefixContinuationInHtmlDoesNotDismiss() {
        editor.setFileType(FileType.HTML);
        editor.setText("<h");
        editor.setSelection("<h".length());

        // Continuation characters in HTML
        assertTrue("Digit 2 must continue prefix in HTML (e.g. h2)", LspEditorBridge.isPrefixContinuationChar('2', "html"));
        assertTrue("Hyphen must continue prefix in HTML (e.g. data-id)", LspEditorBridge.isPrefixContinuationChar('-', "html"));
        assertTrue("Colon must continue prefix in HTML (e.g. xlink:href)", LspEditorBridge.isPrefixContinuationChar(':', "html"));

        editor.setText("<h2");
        editor.setSelection("<h2".length());
        bridge.performCompletion();
        assertTrue("Digit 2 remains a valid prefix continuation char", LspEditorBridge.isPrefixContinuationChar('2', "html"));
    }

    @Test
    public void testPrefixContinuationInCssDoesNotDismiss() {
        editor.setFileType(FileType.CSS);
        assertTrue("Hyphen must continue prefix in CSS (e.g. --var-name)", LspEditorBridge.isPrefixContinuationChar('-', "css"));
        assertTrue("Digits must continue prefix in CSS (e.g. h2, col-2)", LspEditorBridge.isPrefixContinuationChar('2', "css"));
        assertTrue("Multi-character continuation in CSS (--color-500)",
                LspEditorBridge.isPrefixContinuationChar('5', "css") && LspEditorBridge.isPrefixContinuationChar('0', "css"));
    }

    @Test
    public void testPrefixContinuationInJsAndTsDoesNotDismiss() {
        editor.setFileType(FileType.JAVASCRIPT);
        // Continuation for v -> v2, sha -> sha256, es -> es2022
        assertTrue("Digit 2 must continue prefix in JS (e.g. v2)", LspEditorBridge.isPrefixContinuationChar('2', "javascript"));
        assertTrue("Digit 5 must continue prefix in JS (e.g. sha256)", LspEditorBridge.isPrefixContinuationChar('5', "javascript"));
        assertTrue("Digit 6 must continue prefix in JS (e.g. sha256)", LspEditorBridge.isPrefixContinuationChar('6', "javascript"));
        assertTrue("Underscore must continue prefix in JS (e.g. _init)", LspEditorBridge.isPrefixContinuationChar('_', "javascript"));
        assertTrue("Dollar must continue prefix in JS (e.g. $1)", LspEditorBridge.isPrefixContinuationChar('$', "javascript"));

        editor.setFileType(FileType.TYPESCRIPT);
        assertTrue("Digit must continue prefix in TS", LspEditorBridge.isPrefixContinuationChar('1', "typescript"));
        assertTrue("Underscore must continue prefix in TS", LspEditorBridge.isPrefixContinuationChar('_', "typescript"));
    }
}

