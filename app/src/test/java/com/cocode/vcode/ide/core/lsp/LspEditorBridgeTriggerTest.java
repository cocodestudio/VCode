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
}

