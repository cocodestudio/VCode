package com.cocode.vcode.ide.views;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.KeyEvent;
import android.widget.FrameLayout;

import org.robolectric.RuntimeEnvironment;

import com.cocode.vcode.ide.core.editor.highlight.HighlightToken;
import com.cocode.vcode.ide.core.editor.text.ContentLine;
import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.core.language.base.SyntaxHighlighter;
import com.cocode.vcode.ide.core.language.js.JsSyntaxHighlighter;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.snippet.SnippetSession;
import org.robolectric.shadows.ShadowLooper;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30)
public class CodeEditTextTest {

    private CodeEditText editor;
    private InputConnection inputConnection;

    @Before
    public void setUp() {
        Context context = RuntimeEnvironment.getApplication();
        // Required theme for CodeEditText instantiation
        context.setTheme(com.cocode.vcode.ide.R.style.Theme_VCode);
        
        editor = new CodeEditText(context) {
            @Override
            public void setText(CharSequence text) {
                super.setText(text);
                pumpUntilTextLoaded();
            }

            @Override
            public void setText(CharSequence text, Object bufferType) {
                super.setText(text, bufferType);
                pumpUntilTextLoaded();
            }

            private void pumpUntilTextLoaded() {
                long deadline = System.currentTimeMillis() + 5000;
                while (isSettingText() && System.currentTimeMillis() < deadline) {
                    try {
                        Thread.sleep(10);
                    } catch (InterruptedException ignored) {}
                    ShadowLooper.idleMainLooper();
                }
                ShadowLooper.idleMainLooper();
            }
        };
        
        EditorInfo editorInfo = new EditorInfo();
        inputConnection = editor.onCreateInputConnection(editorInfo);
        assertNotNull("InputConnection should not be null", inputConnection);
    }

    @Test
    public void testSetTextAndGetText() {
        editor.setText("Hello\nWorld");
        assertEquals("Hello\nWorld", editor.getText().toString());
        
        // Ensure cursor is moved to start after setting text
        // (This behavior is defined in CodeEditText#setText)
        // Testing side-effects of initialization
        assertTrue("Editor should have some total length", editor.getText().length() > 0);
    }

    @Test
    public void testTypingThroughInputConnection() {
        editor.setText("hello");
        // Initial text "hello" has 5 characters. Assuming cursor is at 0 (or we manually set it).
        // Let's set selection to end of text
        inputConnection.setSelection(5, 5);
        
        inputConnection.commitText(" world", 1);
        
        assertEquals("hello world", editor.getText().toString());
    }

    @Test
    public void testBackspaceThroughInputConnection() {
        editor.setText("abc");
        inputConnection.setSelection(3, 3); // Cursor at end
        
        // Simulating backspace
        KeyEvent downEvent = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL);
        inputConnection.sendKeyEvent(downEvent);
        
        assertEquals("ab", editor.getText().toString());
    }

    @Test
    public void testAutoCloseBrackets() {
        editor.setAutoCloseBrackets(true);
        editor.setText("");
        inputConnection.setSelection(0, 0);
        
        // Type open parenthesis
        inputConnection.commitText("(", 1);
        ShadowLooper.idleMainLooper();
        
        // The editor should auto-close the parenthesis
        assertEquals("()", editor.getText().toString());
    }

    @Test
    public void testUndoRedoSingleEdit() {
        editor.setText("Line 1");
        inputConnection.setSelection(6, 6);
        
        // Ensure UndoStack is ready
        assertFalse(editor.canUndo());
        
        // Type " appended"
        inputConnection.commitText(" appended", 1);
        assertEquals("Line 1 appended", editor.getText().toString());
        assertTrue("Should be able to undo after typing", editor.canUndo());
        
        // Undo
        editor.undo();
        assertEquals("Line 1", editor.getText().toString());
        
        // Redo
        editor.redo();
        assertEquals("Line 1 appended", editor.getText().toString());
    }

    @Test
    public void testSetFileTypeChangesHighlighting() {
        // Just verify it doesn't crash and properly accepts the file type
        editor.setFileType(FileType.HTML);
        editor.setText("<html></html>");
        
        editor.setFileType(FileType.CSS);
        editor.setText("body { color: red; }");
        
        // Setting text runs tokenization internally.
        // We verify that the text matches and no exceptions were thrown.
        assertEquals("body { color: red; }", editor.getText().toString());
    }

    @Test
    public void testAutoCloseQuotes() {
        editor.setAutoCloseQuotes(true);
        editor.setText("");
        inputConnection.setSelection(0, 0);
        
        // Type double quote
        inputConnection.commitText("\"", 1);
        ShadowLooper.idleMainLooper();
        
        // The editor should auto-close the quote
        assertEquals("\"\"", editor.getText().toString());
    }
    
    @Test
    public void testAutoCloseBracketsCursorPosition() {
        editor.setAutoCloseBrackets(true);
        editor.setText("");
        inputConnection.setSelection(0, 0);
        
        // Type open parenthesis
        inputConnection.commitText("(", 1);
        ShadowLooper.idleMainLooper();
        
        assertEquals("()", editor.getText().toString());
        // Cursor should be between the parentheses
        assertEquals(1, editor.getSelectionStart());
    }
    
    @Test
    public void testAutoIndentationOnEnter() {
        editor.setFileType(FileType.JAVASCRIPT);
        editor.setTabSize(4);
        editor.setText("function test() {");
        inputConnection.setSelection(17, 17);
        
        // Simulate pressing Enter
        KeyEvent enterEvent = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER);
        inputConnection.sendKeyEvent(enterEvent);
        ShadowLooper.idleMainLooper();
        
        // The next line should be auto-indented with 4 spaces (default)
        String expected = "function test() {\n    ";
        assertEquals(expected, editor.getText().toString());
    }

    @Test
    public void testCursorPaintStrokeWidthUsesDensity() {
        float expectedWidth = 2f * editor.getDensity();
        assertEquals(expectedWidth, editor.getCursorPaint().getStrokeWidth(), 0.001f);
    }

    @Test
    public void testSelectWordAtDoesNotSelectDistantWordsOnPunctuation() {
        editor.setText("body {\n  margin: 0;\n}");
        // "  margin: 0;" -> col 10 is '0', col 11 is ';', col 12 is after ';'
        assertTrue("Selecting after ';' selects the punctuation token",
                editor.selectWordAt(new ContentPosition(1, 12)));
        assertEquals(";", editor.getSelectedText());
        assertTrue("Selecting on '{' selects the brace token",
                editor.selectWordAt(new ContentPosition(0, 5)));
        assertEquals("{", editor.getSelectedText());
    }

    @Test
    public void testSelectWordAtBetweenTagsDoesNotSelectTag() {
        editor.setText("<div></div>");
        // "<div></div>" -> '<'(0), 'd'(1), 'i'(2), 'v'(3), '>'(4), '<'(5), '/'(6), 'd'(7)
        // Position 5 is between '>' and '<' — selects the punctuation run "></" rather than "div".
        assertTrue("Selecting between tags selects the punctuation run",
                editor.selectWordAt(new ContentPosition(0, 5)));
        assertEquals("></", editor.getSelectedText());
    }

    @Test
    public void testSelectWordAtSelectsWordDirectly() {
        editor.setText("<div></div>");
        // Opening tag "div" is from col 1 to 4
        assertTrue(editor.selectWordAt(new ContentPosition(0, 2)));
        assertEquals(1, editor.getSelectionStart());
        assertEquals(4, editor.getSelectionEnd());

        // Closing tag "div" is from col 7 to 10
        assertTrue(editor.selectWordAt(new ContentPosition(0, 8)));
        assertEquals(7, editor.getSelectionStart());
        assertEquals(10, editor.getSelectionEnd());
    }

    @Test
    public void testSelectWordAtEndOfWordBoundary() {
        editor.setText("hello world");
        // Col 5 is space right after 'hello'
        assertTrue(editor.selectWordAt(new ContentPosition(0, 5)));
        assertEquals(0, editor.getSelectionStart());
        assertEquals(5, editor.getSelectionEnd());

        // Col 11 is end of line right after 'world'
        assertTrue(editor.selectWordAt(new ContentPosition(0, 11)));
        assertEquals(6, editor.getSelectionStart());
        assertEquals(11, editor.getSelectionEnd());
    }

    @Test
    public void testAutoCloseBracketSkipOver() {
        editor.setAutoCloseBrackets(true);
        editor.setText("");

        // Type 'p' then '{'
        inputConnection.commitText("p", 1);
        inputConnection.commitText("{", 1);
        ShadowLooper.runUiThreadTasks();

        // Should be "p{}" with cursor at index 2 (between { and })
        assertEquals("p{}", editor.getText().toString());
        assertEquals(2, editor.getSelectionStart());

        // Type '}' -> should skip over existing '}' without duplicating to "p{}}"
        inputConnection.commitText("}", 1);
        ShadowLooper.runUiThreadTasks();

        assertEquals("p{}", editor.getText().toString());
        assertEquals(3, editor.getSelectionStart());
    }

    @Test
    public void testAutoCloseQuoteSkipOver() {
        editor.setAutoCloseQuotes(true);
        editor.setText("");

        // Type '"' -> auto-close inserts '"'
        inputConnection.commitText("\"", 1);
        ShadowLooper.runUiThreadTasks();

        assertEquals("\"\"", editor.getText().toString());
        assertEquals(1, editor.getSelectionStart());

        // Type '"' -> should skip over without creating triple quotes
        inputConnection.commitText("\"", 1);
        ShadowLooper.runUiThreadTasks();

        assertEquals("\"\"", editor.getText().toString());
        assertEquals(2, editor.getSelectionStart());
    }

    @Test
    public void testAutoCloseBracketPairBackspace() {
        editor.setAutoCloseBrackets(true);
        editor.setText("");

        // Type '{' -> auto-close inserts '}'
        inputConnection.commitText("{", 1);
        ShadowLooper.runUiThreadTasks();
        assertEquals("{}", editor.getText().toString());
        assertEquals(1, editor.getSelectionStart());

        // Delete between pair -> deletes both '{' and '}'
        inputConnection.deleteSurroundingText(1, 0);
        ShadowLooper.runUiThreadTasks();
        assertEquals("", editor.getText().toString());
        assertEquals(0, editor.getSelectionStart());
    }

    @Test
    public void testInsertCompletionWithReplaceAfterLength() {
        // Document has "p{}" with cursor at 2 (between { and })
        editor.setText("p{}");
        inputConnection.setSelection(2, 2);
        assertEquals(2, editor.getSelectionStart());

        CompletionItem emmetItem = new CompletionItem("p{}", "<p>$0</p>", "Emmet", CompletionItem.Type.SNIPPET, 0);
        emmetItem.setReplaceLength(2); // replace "p{" before cursor
        emmetItem.setReplaceAfterLength(1); // replace "}" after cursor

        editor.insertCompletion(emmetItem);
        ShadowLooper.runUiThreadTasks();

        // Trailing '}' must be cleanly consumed, leaving "<p></p>" with cursor at pipe (col 3)
        assertEquals("<p></p>", editor.getText().toString());
        assertEquals(3, editor.getSelectionStart());
    }

    @Test
    public void testInsertCompletionConsumesStrayBraceWithoutExplicitReplaceAfterLength() {
        editor.setAutoCloseBrackets(true);
        editor.setText("p{hello}");
        inputConnection.setSelection(7, 7); // between 'o' and '}'

        CompletionItem emmetItem = new CompletionItem("p{hello}", "<p>hello</p>$0", "Emmet", CompletionItem.Type.SNIPPET, 0);
        emmetItem.setReplaceLength(7); // "p{hello"
        emmetItem.setReplaceAfterLength(0); // 0, but editor should detect trailing '}'

        editor.insertCompletion(emmetItem);
        ShadowLooper.runUiThreadTasks();

        assertEquals("<p>hello</p>", editor.getText().toString());
    }

    @Test
    public void testInsertCompletionConsumesStrayBracketWithoutExplicitReplaceAfterLength() {
        editor.setAutoCloseBrackets(true);
        editor.setText("a[href=\"#\"]");
        inputConnection.setSelection(10, 10); // between '"' and ']'

        CompletionItem emmetItem = new CompletionItem("a[href=\"#\"]", "<a href=\"#\"></a>$0", "Emmet", CompletionItem.Type.SNIPPET, 0);
        emmetItem.setReplaceLength(10);
        emmetItem.setReplaceAfterLength(0);

        editor.insertCompletion(emmetItem);
        ShadowLooper.runUiThreadTasks();

        assertEquals("<a href=\"#\"></a>", editor.getText().toString());
    }

    @Test
    public void testInsertCompletionConsumesDuplicateBracket() {
        editor.setAutoCloseBrackets(true);
        editor.setText("p{hello}}");
        inputConnection.setSelection(8, 8); // between the first and second '}'

        CompletionItem emmetItem = new CompletionItem("p{hello}", "<p>hello</p>$0", "Emmet", CompletionItem.Type.SNIPPET, 0);
        emmetItem.setReplaceLength(8);
        emmetItem.setReplaceAfterLength(0);

        editor.insertCompletion(emmetItem);
        ShadowLooper.runUiThreadTasks();

        assertEquals("<p>hello</p>", editor.getText().toString());
    }

    @Test
    public void testInsertCompletionPreservesOuterBracesWhenAutoCloseDisabled() {
        editor.setAutoCloseBrackets(false);
        editor.setText("p{hello}\n}");
        inputConnection.setSelection(8, 8); // after '}'

        CompletionItem emmetItem = new CompletionItem("p{hello}", "<p>hello</p>$0", "Emmet", CompletionItem.Type.SNIPPET, 0);
        emmetItem.setReplaceLength(8);
        emmetItem.setReplaceAfterLength(0);

        editor.insertCompletion(emmetItem);
        ShadowLooper.runUiThreadTasks();

        // Outer brace on next line should NOT be deleted
        assertEquals("<p>hello</p>\n}", editor.getText().toString());
    }

    @Test
    public void testInsertCompletionReplacesTypedWordConWithConsoleLog() {
        editor.setText("con");
        inputConnection.setSelection(3, 3);

        CompletionItem item = new CompletionItem("console.log", "console.log(|);", "Built-in", CompletionItem.Type.BUILTIN, 0);
        item.setReplaceLength(3);

        editor.insertCompletion(item);
        ShadowLooper.runUiThreadTasks();

        assertEquals("console.log();", editor.getText().toString());
    }

    @Test
    public void testInsertCompletionReplacesEntireTypedWordWhenReplaceLengthIsStale() {
        // User typed "con", but item had stale replaceLength of 2 from earlier "co"
        editor.setText("con");
        inputConnection.setSelection(3, 3);

        CompletionItem item = new CompletionItem("console.log", "console.log(|);", "Built-in", CompletionItem.Type.BUILTIN, 0);
        item.setReplaceLength(2); // Stale replaceLength

        editor.insertCompletion(item);
        ShadowLooper.runUiThreadTasks();

        // Must completely replace "con" and NOT leave leading "c" ("cconsole.log();")
        assertEquals("console.log();", editor.getText().toString());
    }

    @Test
    public void testComposingTextSkipOverClosingBracket() {
        editor.setAutoCloseBrackets(true);
        editor.setText("p{}");
        inputConnection.setSelection(2, 2);

        inputConnection.setComposingText("hello", 1);
        inputConnection.commitText("}", 1);
        ShadowLooper.runUiThreadTasks();

        assertEquals("p{hello}", editor.getText().toString());
        assertEquals(8, editor.getSelectionStart());
    }

    @Test
    public void testKeyboardArrowNavigationAndSelection() {
        editor.setText("Hello\nWorld");
        editor.setCursorPosition(0, 0, false);
        assertEquals(0, editor.getSelectionStart());
        assertEquals(0, editor.getSelectionEnd());

        // Right arrow moves 1 char
        editor.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT));
        assertEquals(1, editor.getSelectionStart());

        // Shift + Right arrow expands selection
        KeyEvent shiftRight = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, 0, KeyEvent.META_SHIFT_ON);
        editor.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT, shiftRight);
        assertEquals(1, editor.getSelectionStart());
        assertEquals(2, editor.getSelectionEnd());
        assertTrue(editor.hasSelection());

        // Left arrow without shift collapses selection
        editor.onKeyDown(KeyEvent.KEYCODE_DPAD_LEFT, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT));
        assertFalse(editor.hasSelection());
        assertEquals(1, editor.getSelectionStart());
    }

    @Test
    public void testKeyboardWordNavigationAndDeletion() {
        editor.setText("const greeting = 'hello';");
        editor.setCursorPosition(0, 0, false);

        // Ctrl + Right jumps word
        KeyEvent ctrlRight = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, 0, KeyEvent.META_CTRL_ON);
        editor.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT, ctrlRight);
        assertEquals(5, editor.getSelectionStart()); // after "const"

        // Next word
        editor.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT, ctrlRight);
        assertEquals(14, editor.getSelectionStart()); // after "greeting"

        // Ctrl + Backspace deletes word backward
        KeyEvent ctrlDel = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL, 0, KeyEvent.META_CTRL_ON);
        editor.onKeyDown(KeyEvent.KEYCODE_DEL, ctrlDel);
        assertEquals("const  = 'hello';", editor.getText().toString());
    }

    @Test
    public void testKeyboardHomeEndAndDocBoundaries() {
        editor.setText("  line one\n  line two");
        editor.setCursorPosition(0, 0, false);

        // End key
        editor.onKeyDown(KeyEvent.KEYCODE_MOVE_END, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MOVE_END));
        assertEquals(10, editor.getSelectionStart()); // at end of "  line one"

        // Home key (smart home: jumps to first non-whitespace at index 2)
        editor.onKeyDown(KeyEvent.KEYCODE_MOVE_HOME, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MOVE_HOME));
        assertEquals(2, editor.getSelectionStart());

        // Second Home key jumps to col 0
        editor.onKeyDown(KeyEvent.KEYCODE_MOVE_HOME, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MOVE_HOME));
        assertEquals(0, editor.getSelectionStart());

        // Ctrl + End (document boundary end)
        KeyEvent ctrlEnd = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MOVE_END, 0, KeyEvent.META_CTRL_ON);
        editor.onKeyDown(KeyEvent.KEYCODE_MOVE_END, ctrlEnd);
        assertEquals(editor.getText().length(), editor.getSelectionStart());

        // Ctrl + Home (document boundary start)
        KeyEvent ctrlHome = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MOVE_HOME, 0, KeyEvent.META_CTRL_ON);
        editor.onKeyDown(KeyEvent.KEYCODE_MOVE_HOME, ctrlHome);
        assertEquals(0, editor.getSelectionStart());
    }

    @Test
    public void testForwardDeleteAndCtrlForwardDelete() {
        editor.setText("foo bar baz");
        editor.setCursorPosition(0, 0, false);

        // Forward delete 'f'
        editor.onKeyDown(KeyEvent.KEYCODE_FORWARD_DEL, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_FORWARD_DEL));
        assertEquals("oo bar baz", editor.getText().toString());

        // Ctrl + Forward delete deletes next word "oo"
        KeyEvent ctrlForwardDel = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_FORWARD_DEL, 0, KeyEvent.META_CTRL_ON);
        editor.onKeyDown(KeyEvent.KEYCODE_FORWARD_DEL, ctrlForwardDel);
        assertEquals(" bar baz", editor.getText().toString());
    }

    @Test
    public void testDeleteLineAndUndo() {
        editor.setText("line1\nline2\nline3");
        editor.setCursorPosition(1, 2, false);

        KeyEvent ctrlShiftK = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_K, 0, KeyEvent.META_CTRL_ON | KeyEvent.META_SHIFT_ON);
        boolean handled = editor.onKeyDown(KeyEvent.KEYCODE_K, ctrlShiftK);
        assertTrue(handled);
        assertEquals("line1\nline3", editor.getText().toString());

        KeyEvent ctrlZ = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_Z, 0, KeyEvent.META_CTRL_ON);
        boolean undoHandled = editor.onKeyDown(KeyEvent.KEYCODE_Z, ctrlZ);
        assertTrue(undoHandled);
        assertEquals("line1\nline2\nline3", editor.getText().toString());

        // Test deleting last line
        editor.setCursorPosition(2, 2, false); // on "line3"
        editor.onKeyDown(KeyEvent.KEYCODE_K, ctrlShiftK);
        assertEquals("line1\nline2", editor.getText().toString());

        editor.onKeyDown(KeyEvent.KEYCODE_Z, ctrlZ);
        assertEquals("line1\nline2\nline3", editor.getText().toString());
    }

    @Test
    public void testCtrlDeleteAndUndo() {
        editor.setText("hello world foo bar");
        editor.setCursorPosition(0, 6, false);

        KeyEvent ctrlDel = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_FORWARD_DEL, 0, KeyEvent.META_CTRL_ON);
        boolean handled = editor.onKeyDown(KeyEvent.KEYCODE_FORWARD_DEL, ctrlDel);
        assertTrue(handled);
        assertEquals("hello  foo bar", editor.getText().toString());

        KeyEvent ctrlZ = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_Z, 0, KeyEvent.META_CTRL_ON);
        boolean undoHandled = editor.onKeyDown(KeyEvent.KEYCODE_Z, ctrlZ);
        assertTrue(undoHandled);
        assertEquals("hello world foo bar", editor.getText().toString());
    }

    @Test
    public void testCtrlTabDoesNotIndent() {
        editor.setText("line1\nline2");
        editor.setCursorPosition(0, 0, false);

        KeyEvent ctrlTab = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB, 0, KeyEvent.META_CTRL_ON);
        boolean handled = editor.onKeyDown(KeyEvent.KEYCODE_TAB, ctrlTab);
        assertFalse(handled);
        assertEquals("line1\nline2", editor.getText().toString());
    }

    @Test
    public void testFormatTextUndoAndPreservesHistory() {
        editor.setText("line 1");
        inputConnection.setSelection(6, 6);
        inputConnection.commitText("\nline 2", 1);
        assertEquals("line 1\nline 2", editor.getText().toString());
        assertTrue(editor.canUndo());

        // Format document
        editor.formatText("line 1\nline 2\n// formatted");
        assertEquals("line 1\nline 2\n// formatted", editor.getText().toString());
        assertTrue("Format should be undoable", editor.canUndo());

        // Undo format
        editor.undo();
        assertEquals("line 1\nline 2", editor.getText().toString());

        // Undo typing before format
        editor.undo();
        assertEquals("line 1", editor.getText().toString());

        // Redo typing
        editor.redo();
        assertEquals("line 1\nline 2", editor.getText().toString());

        // Redo format
        editor.redo();
        assertEquals("line 1\nline 2\n// formatted", editor.getText().toString());
    }

    @Test
    public void testReplaceRangeUndoRedo() {
        editor.setText("hello world foo");
        editor.replaceRange(6, 11, "everyone");
        assertEquals("hello everyone foo", editor.getText().toString());
        assertTrue(editor.canUndo());

        editor.undo();
        assertEquals("hello world foo", editor.getText().toString());

        editor.redo();
        assertEquals("hello everyone foo", editor.getText().toString());
    }

    @Test
    public void testMoveLineUndoRedo() {
        editor.setText("first\nsecond\nthird");
        editor.setCursorPosition(1, 2, false);

        editor.moveLine(true); // move "second" up
        assertEquals("second\nfirst\nthird", editor.getText().toString());
        assertTrue(editor.canUndo());

        editor.undo();
        assertEquals("first\nsecond\nthird", editor.getText().toString());

        editor.redo();
        assertEquals("second\nfirst\nthird", editor.getText().toString());
    }

    @Test
    public void testCopyLineDownUndo() {
        editor.setText("lineA\nlineB");
        editor.setCursorPosition(0, 2, false);

        editor.copyLine(false); // copy down
        assertEquals("lineA\nlineA\nlineB", editor.getText().toString());
        assertTrue(editor.canUndo());

        editor.undo();
        assertEquals("lineA\nlineB", editor.getText().toString());
    }

    @Test
    public void testCtrlShiftZRedo() {
        editor.setText("abc");
        inputConnection.setSelection(3, 3);
        inputConnection.commitText("d", 1);
        assertEquals("abcd", editor.getText().toString());

        // Undo via Ctrl+Z
        KeyEvent ctrlZ = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_Z, 0, KeyEvent.META_CTRL_ON);
        boolean undoHandled = editor.onKeyDown(KeyEvent.KEYCODE_Z, ctrlZ);
        assertTrue(undoHandled);
        assertEquals("abc", editor.getText().toString());
        assertTrue(editor.canRedo());

        // Redo via Ctrl+Shift+Z
        KeyEvent ctrlShiftZ = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_Z, 0, KeyEvent.META_CTRL_ON | KeyEvent.META_SHIFT_ON);
        boolean redoHandled = editor.onKeyDown(KeyEvent.KEYCODE_Z, ctrlShiftZ);
        assertTrue(redoHandled);
        assertEquals("abcd", editor.getText().toString());
    }

    @Test
    public void testAutomaticReferenceChange_doesNotTriggerAutoComplete() {
        editor.setFileType(FileType.JAVASCRIPT);
        editor.setText("const obj = { prop: 123 };\nobj.prop;");
        editor.setSelection(31);

        editor.updateRefactoredContent("const obj = { renamedProp: 123 };\nobj.renamedProp;");
        ShadowLooper.idleMainLooper();

        assertFalse("Autocomplete popup must not show on automatic reference changes",
                editor.isAutoCompleteVisible());
        assertFalse("Programmatic change flag must be reset", editor.isProgrammaticChange());
    }

    @Test
    public void testFormatText_doesNotTriggerAutoComplete() {
        editor.setFileType(FileType.JAVASCRIPT);
        editor.setText("const obj = { prop: 123 };\nobj.prop;");
        editor.setSelection(31);

        editor.formatText("const obj = {\n  prop: 123\n};\nobj.prop;");
        ShadowLooper.idleMainLooper();

        assertFalse("Autocomplete popup must not show on code formatting",
                editor.isAutoCompleteVisible());
        assertFalse("Programmatic change flag must be reset", editor.isProgrammaticChange());
    }

    @Test
    public void testDeletion_whenAutoCompleteNotShowing_doesNotTriggerAutoComplete() {
        editor.setFileType(FileType.JAVASCRIPT);
        editor.setText("obj.prop");
        editor.setSelection(8);

        assertFalse("Popup must not be showing initially", editor.isAutoCompleteVisible());

        for (int i = 0; i < 4; i++) {
            KeyEvent delEvent = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL);
            inputConnection.sendKeyEvent(delEvent);
        }
        ShadowLooper.idleMainLooper();

        assertEquals("obj.", editor.getText().toString());
        assertFalse("Deleting characters when autocomplete was closed must NOT open autocomplete popup",
                editor.isAutoCompleteVisible());
    }

    @Test
    public void testDeletion_whenAutoCompleteShowing_retainsVisibilityForFiltering() {
        editor.setFileType(FileType.JAVASCRIPT);
        editor.setText("obj.prop");
        editor.setSelection(8);

        List<CompletionItem> items = new java.util.ArrayList<>();
        items.add(new CompletionItem("prop", "prop", "number", CompletionItem.Type.VALUE, 0));
        editor.showLspCompletions(items);
        assertTrue("Popup must be showing", editor.isAutoCompleteVisible());

        KeyEvent delEvent = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL);
        inputConnection.sendKeyEvent(delEvent);

        assertEquals("obj.pro", editor.getText().toString());
        assertTrue("wasAutoCompleteVisibleBeforeDelete must be true when popup was visible",
                editor.wasAutoCompleteVisibleBeforeDelete());
    }

    @Test
    public void testInsertCompletion_insideImport_stripsParentheses() {
        editor.setFileType(FileType.JAVASCRIPT);
        editor.setText("import { d } from 'lodash';");
        editor.setSelection(10);

        CompletionItem item = new CompletionItem("debounce", "debounce(|)", "lodash (npm)", CompletionItem.Type.FUNCTION, 0);
        item.setReplaceLength(1);
        editor.insertCompletion(item);

        assertEquals("import { debounce } from 'lodash';", editor.getText().toString());
    }

    @Test
    public void testInsertCompletion_normalCode_retainsParentheses() {
        editor.setFileType(FileType.JAVASCRIPT);
        editor.setText("const fn = deb;");
        editor.setSelection(14);

        CompletionItem item = new CompletionItem("debounce", "debounce(|)", "lodash (npm)", CompletionItem.Type.FUNCTION, 0);
        item.setReplaceLength(3);
        editor.insertCompletion(item);

        assertEquals("const fn = debounce();", editor.getText().toString());
    }

    @Test
    public void testWordBatchingUndoRedo() {
        editor.setText("");
        inputConnection.setSelection(0, 0);

        String word = "function";
        for (int i = 0; i < word.length(); i++) {
            inputConnection.commitText(String.valueOf(word.charAt(i)), 1);
        }
        assertEquals("function", editor.getText().toString());

        editor.undo();
        assertEquals("", editor.getText().toString());

        editor.redo();
        assertEquals("function", editor.getText().toString());
    }

    @Test
    public void testMultiWordTypingUndoesWordByWord() {
        editor.setText("");
        inputConnection.setSelection(0, 0);

        String text = "hello world";
        for (int i = 0; i < text.length(); i++) {
            inputConnection.commitText(String.valueOf(text.charAt(i)), 1);
        }
        assertEquals("hello world", editor.getText().toString());

        // 1st Undo: removes "world"
        editor.undo();
        assertEquals("hello ", editor.getText().toString());

        // 2nd Undo: removes " "
        editor.undo();
        assertEquals("hello", editor.getText().toString());

        // 3rd Undo: removes "hello"
        editor.undo();
        assertEquals("", editor.getText().toString());
    }

    @Test
    public void testAutoCloseBracketAtomicUndo() {
        editor.setAutoCloseBrackets(true);
        editor.setText("");
        inputConnection.setSelection(0, 0);

        inputConnection.commitText("{", 1);
        ShadowLooper.idleMainLooper();
        assertEquals("{}", editor.getText().toString());

        editor.undo();
        assertEquals("", editor.getText().toString());
    }



    @Test
    public void testSnippetTabstopExitDoesNotThrowNpe() {
        editor.setText("");
        editor.setSelection(0);

        CompletionItem item = new CompletionItem("log", "console.log(${1:msg});$0", "snippet", CompletionItem.Type.SNIPPET, 0);
        editor.insertCompletion(item);

        assertTrue(editor.hasActiveSnippetSession());
        assertEquals("console.log(msg);", editor.getText().toString());

        // Advance to final tabstop ($0) which exits the session
        editor.advanceSnippetTabstop();

        assertFalse("Session should terminate cleanly on reaching exit tabstop", editor.hasActiveSnippetSession());
        assertEquals("Cursor must be placed at the final exit tabstop offset",
                editor.getText().length(), editor.getSelectionStart());
    }

    @Test
    public void testOnDrawDoesNotInvokeSyntaxHighlighter() {
        AtomicInteger highlightViewportCalls = new AtomicInteger(0);
        AtomicInteger tokenizeLineCalls = new AtomicInteger(0);
        AtomicInteger computeEndStateCalls = new AtomicInteger(0);

        JsSyntaxHighlighter trackingHighlighter = new JsSyntaxHighlighter((Void) null) {
            @Override
            public void highlightViewport(com.cocode.vcode.ide.core.editor.text.Content content, int startLine, int endLine) {
                highlightViewportCalls.incrementAndGet();
                super.highlightViewport(content, startLine, endLine);
            }

            @Override
            public List<HighlightToken> tokenizeLine(String line, int lineIndex, int startState) {
                tokenizeLineCalls.incrementAndGet();
                return super.tokenizeLine(line, lineIndex, startState);
            }

            @Override
            public int computeEndState(com.cocode.vcode.ide.core.editor.text.ContentLine line, int startState) {
                computeEndStateCalls.incrementAndGet();
                return super.computeEndState(line, startState);
            }
        };

        editor.getContent().loadText("const a = 1;\nconst b = 2;\nreturn a + b;");
        editor.setSyntaxHighlighterForTest(trackingHighlighter);

        editor.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(800, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(600, android.view.View.MeasureSpec.EXACTLY)
        );
        editor.layout(0, 0, 800, 600);

        // Allow any background highlighting from initial layout/load to settle before verifying onDraw isolation
        ShadowLooper.idleMainLooper();
        try {
            Thread.sleep(50);
        } catch (InterruptedException ignored) {}
        ShadowLooper.idleMainLooper();

        for (int i = 0; i < editor.getContent().lineCount(); i++) {
            editor.getContent().getLine(i).setTokens(null);
        }
        highlightViewportCalls.set(0);
        tokenizeLineCalls.set(0);
        computeEndStateCalls.set(0);

        editor.onDraw(new Canvas());

        assertEquals(0, highlightViewportCalls.get());
        assertEquals(0, tokenizeLineCalls.get());
        assertEquals(0, computeEndStateCalls.get());
    }

    @Test
    public void testScheduleViewportHighlightRunsOnCpuThreadAndCallsPostInvalidateOnAnimation() throws InterruptedException {
        AtomicInteger postInvalidateCalls = new AtomicInteger(0);
        CountDownLatch postInvalidateLatch = new CountDownLatch(1);
        Context context = RuntimeEnvironment.getApplication();
        context.setTheme(com.cocode.vcode.ide.R.style.Theme_VCode);
        CodeEditText customEditor = new CodeEditText(context) {
            @Override
            public void postInvalidateOnAnimation() {
                postInvalidateCalls.incrementAndGet();
                postInvalidateLatch.countDown();
                super.postInvalidateOnAnimation();
            }
        };
        customEditor.getContent().loadText("const line0 = 0;\nconst line1 = 1;\nconst line2 = 2;\nconst line3 = 3;\nconst line4 = 4;\nconst line5 = 5;");

        CountDownLatch workerDone = new CountDownLatch(1);
        AtomicBoolean ranOffMainThread = new AtomicBoolean(false);
        SyntaxHighlighter customHighlighter = new SyntaxHighlighter((Void) null) {
            @Override
            public void highlightViewport(com.cocode.vcode.ide.core.editor.text.Content content, int startLine, int endLine) {
                ranOffMainThread.set(Thread.currentThread() != Looper.getMainLooper().getThread());
                for (int i = startLine; i <= endLine; i++) {
                    content.getLine(i).setTokens(Collections.singletonList(
                            new HighlightToken(i, 0, Math.min(5, content.lineLength(i)), 0xFF112233, false)
                    ));
                }
                workerDone.countDown();
            }
        };

        customEditor.setSyntaxHighlighterForTest(customHighlighter);
        customEditor.scheduleViewportHighlight(1, 4);

        assertTrue("Background highlighting must complete promptly on CPU executor",
                workerDone.await(3, TimeUnit.SECONDS));
        assertTrue("highlightViewport must execute off the Android main thread", ranOffMainThread.get());
        assertTrue("postInvalidateOnAnimation should be called at least once",
                postInvalidateLatch.await(3, TimeUnit.SECONDS));
        assertTrue("postInvalidateOnAnimation call count must be positive", postInvalidateCalls.get() > 0);
        assertNotNull(customEditor.getContent().getLine(2).getTokens());
    }

    @Test
    public void testOnScrollChangedSchedulesViewportHighlight() throws InterruptedException {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 120; i++) {
            sb.append("const row").append(i).append(" = ").append(i).append(";\n");
        }
        editor.getContent().loadText(sb.toString());

        CountDownLatch scrollHighlighted = new CountDownLatch(1);
        AtomicBoolean sawLowerRows = new AtomicBoolean(false);
        SyntaxHighlighter tracker = new SyntaxHighlighter((Void) null) {
            @Override
            public void highlightViewport(com.cocode.vcode.ide.core.editor.text.Content content, int startLine, int endLine) {
                super.highlightViewport(content, startLine, endLine);
                if (endLine >= 20) {
                    sawLowerRows.set(true);
                    scrollHighlighted.countDown();
                }
            }
        };

        editor.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(800, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(400, android.view.View.MeasureSpec.EXACTLY)
        );
        editor.layout(0, 0, 800, 400);
        editor.setSyntaxHighlighterForTest(tracker);
        editor.scrollTo(0, 1200);

        assertTrue("Scrolling viewport must trigger asynchronous highlighting for scrolled rows",
                scrollHighlighted.await(3, TimeUnit.SECONDS));
        assertTrue(sawLowerRows.get());
    }

    @Test
    public void testEditShiftsTokensImmediatelyBeforeAsyncRehighlightCompletes() throws InterruptedException {
        editor.getContent().loadText("const item = 42;");

        CountDownLatch initialPassDone = new CountDownLatch(1);
        CountDownLatch workerEntered = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        CountDownLatch secondPassDone = new CountDownLatch(1);
        AtomicBoolean gateEnabled = new AtomicBoolean(false);

        SyntaxHighlighter gatedHighlighter = new SyntaxHighlighter((Void) null) {
            @Override
            public void highlightViewport(com.cocode.vcode.ide.core.editor.text.Content content, int startLine, int endLine) {
                if (gateEnabled.get()) {
                    workerEntered.countDown();
                    try {
                        releaseWorker.await(3, TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                    }
                    content.getLine(0).setTokens(Collections.singletonList(
                            new HighlightToken(0, 0, 5, 0xFFAA0000, false)
                    ));
                    secondPassDone.countDown();
                } else {
                    content.getLine(0).setTokens(Collections.singletonList(
                            new HighlightToken(0, 13, 15, 0xFF0000AA, false)
                    ));
                    initialPassDone.countDown();
                }
            }
        };

        ContentLine line0 = editor.getContent().getLine(0);
        editor.setSyntaxHighlighterForTest(gatedHighlighter);
        assertTrue("Initial highlight pass must finish before testing edit shift",
                initialPassDone.await(3, TimeUnit.SECONDS));

        line0.setTokens(Collections.singletonList(
                new HighlightToken(0, 13, 15, 0xFF0000AA, false)
        ));
        gateEnabled.set(true);

        // Mutate before '42' (col 6) while background pass is gated
        editor.getContent().insert(0, 6, "new_");
        editor.scheduleViewportHighlight(0, 0);

        List<HighlightToken> immediateTokens = line0.getTokens();
        assertNotNull("Existing tokens must not be cleared synchronously during edits", immediateTokens);
        assertEquals(1, immediateTokens.size());
        assertEquals("Number token '42' must shift +4 cols synchronously", 17, immediateTokens.get(0).startCol);
        assertEquals(19, immediateTokens.get(0).endCol);
        assertTrue("Line tokens must be marked dirty pending background re-parse", line0.isTokensDirty());

        assertTrue("Gated background pass must start", workerEntered.await(3, TimeUnit.SECONDS));
        releaseWorker.countDown();
        assertTrue("Async re-highlight must finish once released", secondPassDone.await(3, TimeUnit.SECONDS));
        assertFalse("Fresh background tokens must clear dirty flag", line0.isTokensDirty());
    }

    @Test
    public void testScheduleViewportHighlightLostWakeupReDispatch() throws InterruptedException {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 50; i++) {
            sb.append("line ").append(i).append(";\n");
        }
        editor.getContent().loadText(sb.toString());

        CountDownLatch firstPassEntered = new CountDownLatch(1);
        CountDownLatch releaseFirstPass = new CountDownLatch(1);
        CountDownLatch secondPassDone = new CountDownLatch(1);
        AtomicInteger passes = new AtomicInteger(0);
        AtomicBoolean sawSecondRange = new AtomicBoolean(false);

        SyntaxHighlighter highlighter = new SyntaxHighlighter((Void) null) {
            @Override
            public void highlightViewport(com.cocode.vcode.ide.core.editor.text.Content content, int startLine, int endLine) {
                int p = passes.incrementAndGet();
                if (p == 1) {
                    firstPassEntered.countDown();
                    try {
                        releaseFirstPass.await(3, TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                    }
                } else if (p >= 2) {
                    if (startLine >= 30) {
                        sawSecondRange.set(true);
                    }
                    secondPassDone.countDown();
                }
            }
        };

        editor.setSyntaxHighlighterForTest(highlighter);
        editor.scheduleViewportHighlight(0, 5);

        assertTrue("First worker must enter execution", firstPassEntered.await(3, TimeUnit.SECONDS));

        // While first worker is actively running, schedule another range.
        // The CAS will fail to schedule a new worker immediately, but the finally block
        // must detect the sequence update and re-dispatch on the CPU executor.
        editor.scheduleViewportHighlight(30, 40);

        releaseFirstPass.countDown();

        assertTrue("Second worker pass must be re-dispatched and complete without lost wakeup",
                secondPassDone.await(3, TimeUnit.SECONDS));
        assertTrue("Second worker pass must process updated range", sawSecondRange.get());
    }

    @Test
    public void testInsertCompletion_dollarIdentifierNotTreatedAsSnippet() {
        editor.setFileType(FileType.JAVASCRIPT);
        editor.setText("$e");
        editor.setSelection(2);

        CompletionItem dollarIdent = new CompletionItem("$el", "$el", "HTMLElement", CompletionItem.Type.VALUE, 0);
        dollarIdent.setReplaceLength(2);
        editor.insertCompletion(dollarIdent);
        ShadowLooper.runUiThreadTasks();

        assertEquals("$el", editor.getText().toString());
        assertEquals(3, editor.getSelectionStart());

        editor.setText("jq");
        editor.setSelection(2);
        CompletionItem trailingDollar = new CompletionItem("jquery$", "jquery$", "Variable", CompletionItem.Type.VALUE, 0);
        trailingDollar.setReplaceLength(2);
        editor.insertCompletion(trailingDollar);
        ShadowLooper.runUiThreadTasks();

        assertEquals("jquery$", editor.getText().toString());
    }

    @Test
    public void testInsertCompletion_logicalOrPreservedAndSinglePipeMovesCursor() {
        editor.setFileType(FileType.JAVASCRIPT);
        editor.setText("const x = fa");
        editor.setSelection(12);

        CompletionItem fallbackExpr = new CompletionItem("fallback || defaultVal", "fallback || defaultVal", "Expression", CompletionItem.Type.VALUE, 0);
        fallbackExpr.setReplaceLength(2);
        editor.insertCompletion(fallbackExpr);
        ShadowLooper.runUiThreadTasks();

        assertEquals("const x = fallback || defaultVal", editor.getText().toString());

        editor.setText("deb");
        editor.setSelection(3);
        CompletionItem singlePipe = new CompletionItem("debounce", "debounce(|)", "Function", CompletionItem.Type.FUNCTION, 0);
        singlePipe.setReplaceLength(3);
        editor.insertCompletion(singlePipe);
        ShadowLooper.runUiThreadTasks();

        assertEquals("debounce()", editor.getText().toString());
        assertEquals(9, editor.getSelectionStart());
    }

    @Test
    public void testInsertCompletion_immutableAdditionalTextEditsWithAutoImportDoesNotThrow() {
        editor.setFileType(FileType.JAVASCRIPT);
        editor.setText("\ndeb");
        editor.setSelection(4);

        com.cocode.vcode.ide.core.lsp.model.TextEdit extraEdit =
                new com.cocode.vcode.ide.core.lsp.model.TextEdit(
                        new com.cocode.vcode.ide.core.lsp.model.LspRange(0, 0, 0, 0),
                        "// auto\n");

        CompletionItem item = new CompletionItem("debounce", "debounce()", "lodash", CompletionItem.Type.FUNCTION, -1);
        item.setReplaceLength(3);
        item.setAutoImportPath("./utils/debounce");
        item.setAdditionalTextEdits(Collections.singletonList(extraEdit));

        editor.insertCompletion(item);
        ShadowLooper.runUiThreadTasks();

        String text = editor.getText().toString();
        assertTrue("Expected auto-import statement to be inserted cleanly: " + text,
                text.contains("import { debounce } from './utils/debounce';"));
        assertTrue("Expected existing additional edit to be preserved: " + text,
                text.contains("// auto"));
        assertTrue("Expected completion text to be inserted: " + text,
                text.contains("debounce()"));
    }

    @Test
    public void testCommitAndFinishComposingText_cancelsCompletionOnTerminators() {
        editor.setFileType(FileType.JAVASCRIPT);
        editor.setText("let a");
        editor.setSelection(5);

        inputConnection.setComposingText("alpha", 1);
        inputConnection.commitText(";", 1);
        ShadowLooper.idleMainLooper();

        assertFalse("Terminator commit must not open autocomplete popup", editor.isAutoCompleteVisible());

        inputConnection.setComposingText("beta ", 1);
        inputConnection.finishComposingText();
        ShadowLooper.idleMainLooper();

        assertFalse("Finishing composing text with whitespace must keep autocomplete closed", editor.isAutoCompleteVisible());
    }

    @Test
    public void testMirroredSnippetTypingUndoAndRedoInSingleStep() {
        editor.getContent().loadText("");
        editor.setSelection(0);

        CompletionItem snippet = new CompletionItem("tag", "<${1:tag}></$1>$0", "HTML tag", CompletionItem.Type.SNIPPET, 0);
        editor.insertCompletion(snippet);
        ShadowLooper.idleMainLooper();

        assertTrue(editor.hasActiveSnippetSession());
        assertEquals("<tag></tag>", editor.getText().toString());
        assertEquals(1, editor.getSelectionStart());
        assertEquals(4, editor.getSelectionEnd());

        // Type 'd' (replacing selected "tag"), then 'i', then 'v'
        inputConnection.commitText("d", 1);
        inputConnection.commitText("i", 1);
        inputConnection.commitText("v", 1);
        ShadowLooper.idleMainLooper();
        assertEquals("<div></div>", editor.getText().toString());

        // Single undo must revert BOTH primary and mirror updates for 'v' together
        editor.undo();
        assertEquals("<di></di>", editor.getText().toString());
        assertEquals(3, editor.getSelectionStart());

        // Single redo must restore BOTH primary and mirror 'v' together and place cursor after "div"
        editor.redo();
        assertEquals("<div></div>", editor.getText().toString());
        assertEquals(4, editor.getSelectionStart());

        // Undo backwards step-by-step down to original expanded snippet
        editor.undo();
        assertEquals("<di></di>", editor.getText().toString());
        editor.undo();
        assertEquals("<d></d>", editor.getText().toString());
        editor.undo();
        assertEquals("<tag></tag>", editor.getText().toString());
        editor.undo();
        assertEquals("", editor.getText().toString());
    }

    @Test
    public void testMirroredSnippetBackspaceAndForwardDeleteSingleUndo() {
        editor.getContent().loadText("");
        editor.setSelection(0);

        CompletionItem snippet = new CompletionItem("tag", "<${1:tag}></$1>$0", "HTML tag", CompletionItem.Type.SNIPPET, 0);
        editor.insertCompletion(snippet);
        ShadowLooper.idleMainLooper();
        assertEquals("<tag></tag>", editor.getText().toString());

        // Collapse cursor to end of "tag" and press hardware Backspace
        editor.setSelection(4);
        editor.onKeyDown(KeyEvent.KEYCODE_DEL, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL));
        ShadowLooper.idleMainLooper();
        assertEquals("<ta></ta>", editor.getText().toString());
        assertEquals(3, editor.getSelectionStart());

        // Single undo reverts backspace across both primary and mirror
        editor.undo();
        assertEquals("<tag></tag>", editor.getText().toString());
        assertEquals(4, editor.getSelectionStart());

        // Start another mirrored snippet and test Forward Delete at start of primary
        editor.getContent().loadText("");
        editor.getUndoStack().reset();
        editor.setSelection(0);
        editor.insertCompletion(snippet);
        ShadowLooper.idleMainLooper();
        editor.setSelection(1);
        editor.onKeyDown(KeyEvent.KEYCODE_FORWARD_DEL, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_FORWARD_DEL));
        ShadowLooper.idleMainLooper();
        assertEquals("<ag></ag>", editor.getText().toString());
        assertEquals(1, editor.getSelectionStart());

        editor.undo();
        assertEquals("<tag></tag>", editor.getText().toString());
        assertEquals(1, editor.getSelectionStart());
    }

    @Test
    public void testImeComposingInsideMirroredTabstopUndoesInSingleStep() {
        editor.getContent().loadText("");
        editor.setSelection(0);

        CompletionItem snippet = new CompletionItem("assign", "const ${1:x} = $1;$0", "snippet", CompletionItem.Type.SNIPPET, 0);
        editor.insertCompletion(snippet);
        ShadowLooper.idleMainLooper();
        assertEquals("const x = x;", editor.getText().toString());

        // Live IME composing updates mirror live without leaving partial undo units
        inputConnection.setComposingText("c", 1);
        assertEquals("const c = c;", editor.getText().toString());
        inputConnection.setComposingText("co", 1);
        assertEquals("const co = co;", editor.getText().toString());
        inputConnection.commitText("count", 1);
        ShadowLooper.idleMainLooper();
        assertEquals("const count = count;", editor.getText().toString());

        // One undo reverts entire composition across both primary and mirror
        editor.undo();
        assertEquals("const x = x;", editor.getText().toString());

        // One redo restores entire composition across both primary and mirror
        editor.redo();
        assertEquals("const count = count;", editor.getText().toString());
    }

    @Test
    public void testPrecedingMirrorShiftsCaretCompensationInCodeEditText() {
        editor.getContent().loadText("");
        editor.setSelection(0);

        // Preceding mirror at [0, 3], primary at [6, 9], trailing mirror at [12, 15]
        SnippetSession.TabstopGroup g1 = new SnippetSession.TabstopGroup(
                1, new SnippetSession.TextRange(6, 9, 2), "foo", null);
        g1.addMirrorRange(new SnippetSession.TextRange(0, 3, 1));
        g1.addMirrorRange(new SnippetSession.TextRange(12, 15, 3));
        SnippetSession.TabstopGroup g0 = new SnippetSession.TabstopGroup(
                0, new SnippetSession.TextRange(15, 15, 4), "", null);

        SnippetSession session = new SnippetSession(Arrays.asList(g1, g0), "foo + foo + foo", 0, 15);
        editor.startSnippetSession(session);
        ShadowLooper.idleMainLooper();

        assertTrue(editor.hasActiveSnippetSession());
        assertEquals("foo + foo + foo", editor.getText().toString());
        assertEquals(6, editor.getSelectionStart());
        assertEquals(9, editor.getSelectionEnd());

        // Replace selected primary "foo" with "counter" (3 chars -> 7 chars, delta = +4)
        inputConnection.commitText("counter", 1);
        ShadowLooper.idleMainLooper();

        // Preceding mirror at [0, 3] was also replaced with "counter" (+4 chars).
        // Text is now: "counter + counter + counter"
        // Primary was originally [6, 9], now shifted to [10, 17].
        // Active caret must be at offset 17 (immediately after "counter"), NOT lagged at 13.
        assertEquals("counter + counter + counter", editor.getText().toString());
        assertEquals(17, editor.getSelectionStart());
        assertEquals(17, editor.getSelectionEnd());
    }

    @Test
    public void testPrecedingMirrorImeComposingShiftBounds() {
        editor.getContent().loadText("");
        editor.setSelection(0);

        // Preceding mirror at [0, 3], primary at [6, 9], trailing mirror at [12, 15]
        SnippetSession.TabstopGroup g1 = new SnippetSession.TabstopGroup(
                1, new SnippetSession.TextRange(6, 9, 2), "foo", null);
        g1.addMirrorRange(new SnippetSession.TextRange(0, 3, 1));
        g1.addMirrorRange(new SnippetSession.TextRange(12, 15, 3));
        SnippetSession.TabstopGroup g0 = new SnippetSession.TabstopGroup(
                0, new SnippetSession.TextRange(15, 15, 4), "", null);

        SnippetSession session = new SnippetSession(Arrays.asList(g1, g0), "foo + foo + foo", 0, 15);
        editor.startSnippetSession(session);
        ShadowLooper.idleMainLooper();

        assertTrue(editor.hasActiveSnippetSession());
        assertEquals(6, editor.getSelectionStart());
        assertEquals(9, editor.getSelectionEnd());

        // First IME composing step: "c" (replaces selected primary "foo" [6, 9] with "c")
        // Preceding mirror shrank from 3 to 1 (-2), shifting primary from 6 to 4.
        inputConnection.setComposingText("c", 1);
        ShadowLooper.idleMainLooper();
        assertEquals("c + c + c", editor.getText().toString());
        assertEquals(4, editor.composingStart);
        assertEquals(5, editor.composingEnd);

        // Second IME composing step: "counter" (must replace [4, 5], NOT stale [6, 9])
        inputConnection.setComposingText("counter", 1);
        ShadowLooper.idleMainLooper();
        assertEquals("counter + counter + counter", editor.getText().toString());
        // Preceding mirror grew from 1 to 7 (+6), shifting primary from 4 to 10.
        assertEquals(10, editor.composingStart);
        assertEquals(17, editor.composingEnd);
        assertEquals(17, editor.getSelectionStart());

        // Finish composing
        inputConnection.finishComposingText();
        ShadowLooper.idleMainLooper();
        assertEquals("counter + counter + counter", editor.getText().toString());
        assertEquals(-1, editor.composingStart);
    }

    @Test
    public void testSnippetChoiceCompletionDismissesPopupAndAdvancesOnTab() {
        editor.getContent().loadText("");
        editor.setSelection(0);

        CompletionItem snippet = new CompletionItem("cls",
                "${1|public,private,protected|} class ${2:MyClass} { $0 }", "snippet", CompletionItem.Type.SNIPPET, 0);
        editor.insertCompletion(snippet);
        ShadowLooper.idleMainLooper();

        assertTrue(editor.hasActiveSnippetSession());
        assertTrue("Choice popup must be showing for tabstop with choices", editor.isAutoCompletePopupShowing());

        // Select the 'protected' choice
        CompletionItem choiceItem = new CompletionItem("protected", "protected", "choice", CompletionItem.Type.VALUE, 0);
        choiceItem.setSnippetChoice(true);
        editor.insertCompletion(choiceItem);
        ShadowLooper.idleMainLooper();

        // Popup must be dismissed immediately and caret parked at end of primary without re-opening popup
        assertFalse("Choice popup must be dismissed after selecting choice", editor.isAutoCompletePopupShowing());
        assertEquals("protected class MyClass {  }", editor.getText().toString());
        assertEquals(9, editor.getSelectionStart());
        assertEquals(9, editor.getSelectionEnd());

        // Pressing Tab must now advance to $2 ("MyClass")
        KeyEvent tabEvent = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB);
        assertTrue(editor.onKeyDown(KeyEvent.KEYCODE_TAB, tabEvent));
        ShadowLooper.idleMainLooper();

        assertTrue(editor.hasActiveSnippetSession());
        assertEquals(2, editor.getActiveSnippetSessionForTest().getActiveGroup().getIndex());
        assertEquals("MyClass", editor.getSelectedText());
    }

    @Test
    public void testSnippetSessionSurvivesUndoOfTypingAndCancelsOnInitialExpansionUndo() {
        editor.getContent().loadText("");
        editor.setSelection(0);

        CompletionItem snippet = new CompletionItem("tag", "<${1:tag}></$1>$0", "HTML tag", CompletionItem.Type.SNIPPET, 0);
        editor.insertCompletion(snippet);
        ShadowLooper.idleMainLooper();

        assertTrue(editor.hasActiveSnippetSession());
        assertEquals("<tag></tag>", editor.getText().toString());

        // Type 'div' in $1
        inputConnection.commitText("div", 1);
        ShadowLooper.idleMainLooper();
        assertEquals("<div></div>", editor.getText().toString());
        assertTrue(editor.hasActiveSnippetSession());

        // Undo typing: restores '<tag></tag>'
        editor.undo();
        ShadowLooper.idleMainLooper();
        assertEquals("<tag></tag>", editor.getText().toString());
        assertTrue("Session must survive undo of edit inside tabstop", editor.hasActiveSnippetSession());

        // Redo typing: restores '<div></div>'
        editor.redo();
        ShadowLooper.idleMainLooper();
        assertEquals("<div></div>", editor.getText().toString());
        assertTrue("Session must survive redo", editor.hasActiveSnippetSession());

        // Undo back down to original expanded snippet
        editor.undo();
        ShadowLooper.idleMainLooper();
        assertEquals("<tag></tag>", editor.getText().toString());
        assertTrue(editor.hasActiveSnippetSession());

        // Undo initial snippet expansion: reverts buffer to empty
        editor.undo();
        ShadowLooper.idleMainLooper();
        assertEquals("", editor.getText().toString());
        assertFalse("Session must terminate when initial snippet expansion is undone", editor.hasActiveSnippetSession());
    }

    @Test
    public void testImeComposingCommitsCleanlyOnTabAndShiftTab() {
        editor.getContent().loadText("");
        editor.setSelection(0);

        CompletionItem snippet = new CompletionItem("fn",
                "function ${1:name}(${2:arg}) { return $2; }$0", "snippet", CompletionItem.Type.SNIPPET, 0);
        editor.insertCompletion(snippet);
        ShadowLooper.idleMainLooper();
        assertTrue(editor.hasActiveSnippetSession());

        // Start IME composition in $1, then immediately press TAB without calling commitText
        inputConnection.setComposingText("compute", 1);
        assertTrue(editor.getText().toString().startsWith("function compute(arg)"));

        KeyEvent tabDown = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB);
        assertTrue(inputConnection.sendKeyEvent(tabDown));
        ShadowLooper.idleMainLooper();

        assertTrue("Snippet session must stay active on Tab during composing", editor.hasActiveSnippetSession());
        assertEquals("compute", editor.getText().toString().substring(9, 16));
        // Cursor selection must now sit on $2 ("arg")
        assertEquals("arg", editor.getSelectedText());

        // Compose in mirrored $2, then Shift+Tab back to $1
        inputConnection.setComposingText("item", 1);
        assertEquals("function compute(item) { return item; }", editor.getText().toString());

        KeyEvent shiftTabDown = new KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN,
                KeyEvent.KEYCODE_TAB, 0, KeyEvent.META_SHIFT_ON);
        assertTrue(inputConnection.sendKeyEvent(shiftTabDown));
        ShadowLooper.idleMainLooper();

        assertTrue(editor.hasActiveSnippetSession());
        assertEquals("compute", editor.getSelectedText());
        assertEquals("function compute(item) { return item; }", editor.getText().toString());

        // Pending composing from $2 was committed as one undo unit across primary & mirror
        editor.undo();
        assertEquals("function compute(arg) { return arg; }", editor.getText().toString());
    }

    @Test
    public void testNestedPlaceholderDeletedThroughEditorSkipsInnerTabstopOnTab() {
        editor.getContent().loadText("");
        editor.setSelection(0);

        CompletionItem snippet = new CompletionItem("nested",
                "${1:fn(${2:arg})}, ${3:end}$0", "snippet", CompletionItem.Type.SNIPPET, 0);
        editor.insertCompletion(snippet);
        ShadowLooper.idleMainLooper();
        assertEquals("fn(arg), end", editor.getText().toString());
        assertEquals("fn(arg)", editor.getSelectedText());

        // Overwrite $1 across inner $2
        inputConnection.commitText("value", 1);
        ShadowLooper.idleMainLooper();
        assertEquals("value, end", editor.getText().toString());

        // Press Tab via InputConnection: must skip consumed $2 and select $3 ("end")
        assertTrue(inputConnection.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB)));
        assertEquals("end", editor.getSelectedText());

        // Press Shift+Tab: must skip consumed $2 and return to $1 ("value")
        KeyEvent shiftTab = new KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN,
                KeyEvent.KEYCODE_TAB, 0, KeyEvent.META_SHIFT_ON);
        assertTrue(inputConnection.sendKeyEvent(shiftTab));
        assertEquals("value", editor.getSelectedText());
    }

    @Test
    public void testChoiceNodePopupDisplayedOnExpansionAndTabAndAppliesSelection() {
        editor.getContent().loadText("");
        editor.setSelection(0);

        // 1. ChoiceNode on initial tabstop ($1) displays popup immediately upon expansion
        CompletionItem firstChoiceSnippet = new CompletionItem("req",
                "method: ${1|GET,POST,DELETE|} -> ${2:ok};$0", "snippet", CompletionItem.Type.SNIPPET, 0);
        editor.insertCompletion(firstChoiceSnippet);
        ShadowLooper.idleMainLooper();

        AutoCompletePopup popup = editor.getAutoCompletePopupForTest();
        assertNotNull(popup);
        assertTrue("ChoiceNode on $1 must show AutoCompletePopup immediately", editor.isAutoCompleteVisible());
        assertEquals("GET", popup.getSelectedItem().getLabel());

        // Select second choice ("POST") with D-pad + Enter
        editor.onKeyDown(KeyEvent.KEYCODE_DPAD_DOWN, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN));
        assertEquals("POST", popup.getSelectedItem().getLabel());
        editor.onKeyDown(KeyEvent.KEYCODE_ENTER, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER));
        ShadowLooper.idleMainLooper();

        assertEquals("method: POST -> ok;", editor.getText().toString());
        assertFalse("Choice popup must dismiss after choosing an option", editor.isAutoCompleteVisible());
        assertTrue("Snippet session must remain active after selecting choice", editor.hasActiveSnippetSession());

        // Tab to $2 ("ok") then exit at $0
        editor.onKeyDown(KeyEvent.KEYCODE_TAB, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB));
        assertEquals("ok", editor.getSelectedText());
        assertFalse(editor.isAutoCompleteVisible());

        // 2. ChoiceNode on $2 with mirror shows popup on Tab/Shift+Tab and syncs mirror atomically
        editor.getContent().loadText("");
        editor.getUndoStack().reset();
        editor.setSelection(0);

        CompletionItem mirroredChoice = new CompletionItem("typed",
                "let ${1:kind}: ${2|string,number,boolean|} = default_$2;$0", "snippet", CompletionItem.Type.SNIPPET, 0);
        editor.insertCompletion(mirroredChoice);
        ShadowLooper.idleMainLooper();
        assertFalse("$1 without choices must not show choice popup", editor.isAutoCompleteVisible());

        // Tab to $2 ChoiceNode
        editor.onKeyDown(KeyEvent.KEYCODE_TAB, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB));
        assertTrue("ChoiceNode on $2 must display AutoCompletePopup on Tab", editor.isAutoCompleteVisible());
        assertEquals("string", popup.getSelectedItem().getLabel());

        // Choose "number" -> updates both primary $2 and mirror $2
        editor.onKeyDown(KeyEvent.KEYCODE_DPAD_DOWN, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN));
        editor.onKeyDown(KeyEvent.KEYCODE_ENTER, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER));
        ShadowLooper.idleMainLooper();
        assertEquals("let kind: number = default_number;", editor.getText().toString());

        // Retreat to $1, then Tab back to $2 -> ChoiceNode popup opens again
        KeyEvent shiftTab = new KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN,
                KeyEvent.KEYCODE_TAB, 0, KeyEvent.META_SHIFT_ON);
        editor.onKeyDown(KeyEvent.KEYCODE_TAB, shiftTab);
        assertEquals("kind", editor.getSelectedText());
        assertFalse(editor.isAutoCompleteVisible());

        editor.onKeyDown(KeyEvent.KEYCODE_TAB, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB));
        assertTrue("Retreating then returning to ChoiceNode $2 must re-display choices", editor.isAutoCompleteVisible());

        // Shift+Tab while ChoiceNode popup is showing must retreat cleanly instead of accepting popup item
        editor.onKeyDown(KeyEvent.KEYCODE_TAB, shiftTab);
        assertEquals("kind", editor.getSelectedText());
        assertFalse(editor.isAutoCompleteVisible());

        // Undo the choice replacement reverts both primary & mirror atomically in one step
        editor.undo();
        assertEquals("let kind: string = default_string;", editor.getText().toString());
    }

    @Test
    public void testImeComposingInterruptedByTouchTapFlushesUndo() {
        editor.getContent().loadText("hello world");
        editor.getUndoStack().reset();
        editor.setSelection(11);

        inputConnection.setComposingText("!", 1);
        assertEquals("hello world!", editor.getText().toString());
        assertTrue(editor.composingStart != -1);

        long downTime = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, 0f, 0f, 0);
        MotionEvent up = MotionEvent.obtain(downTime, downTime + 20, MotionEvent.ACTION_UP, 0f, 0f, 0);
        try {
            editor.onTouchEvent(down);
            editor.onTouchEvent(up);
        } finally {
            down.recycle();
            up.recycle();
        }
        ShadowLooper.idleMainLooper();

        assertEquals(-1, editor.composingStart);
        assertEquals(-1, editor.composingEnd);
        assertTrue("Touch tap during composing must preserve composing undo entry", editor.canUndo());

        editor.undo();
        assertEquals("hello world", editor.getText().toString());
        assertEquals(11, editor.getSelectionStart());

        editor.redo();
        assertEquals("hello world!", editor.getText().toString());
    }

    @Test
    public void testImeComposingInterruptedByCursorMovesAndSelectionFlushesUndo() {
        editor.getContent().loadText("alpha ");
        editor.getUndoStack().reset();
        editor.setSelection(6);

        // 1. Interrupted by moveCursorHorizontal
        inputConnection.setComposingText("beta", 1);
        assertEquals("alpha beta", editor.getText().toString());
        editor.moveCursorHorizontal(false, false);
        assertEquals(-1, editor.composingStart);
        assertEquals(-1, editor.composingEnd);
        assertTrue(editor.canUndo());
        editor.undo();
        assertEquals("alpha ", editor.getText().toString());

        // 2. Interrupted by InputConnection.setSelection
        editor.setSelection(6);
        inputConnection.setComposingText("gamma", 1);
        assertEquals("alpha gamma", editor.getText().toString());
        inputConnection.setSelection(0, 0);
        assertEquals(-1, editor.composingStart);
        assertEquals(-1, editor.composingEnd);
        assertTrue(editor.canUndo());
        editor.undo();
        assertEquals("alpha ", editor.getText().toString());
    }

    @Test
    public void testImeComposingInterruptedByRestartInputAndCloseConnectionFlushesUndo() {
        editor.getContent().loadText("start ");
        editor.getUndoStack().reset();
        editor.setSelection(6);

        // 1. InputMethodManager.restartInput() calls onCreateInputConnection()
        inputConnection.setComposingText("mid", 1);
        assertEquals("start mid", editor.getText().toString());
        InputConnection restartedIc = editor.onCreateInputConnection(new EditorInfo());
        assertNotNull(restartedIc);
        assertEquals(-1, editor.composingStart);
        assertEquals(-1, editor.composingEnd);
        assertTrue("Restarting input connection must flush composing undo", editor.canUndo());

        editor.undo();
        assertEquals("start ", editor.getText().toString());

        // 2. Closing the InputConnection directly must also flush composing undo
        restartedIc.setComposingText("end", 1);
        assertEquals("start end", editor.getText().toString());
        restartedIc.closeConnection();
        assertEquals(-1, editor.composingStart);
        assertEquals(-1, editor.composingEnd);
        assertTrue("Closing input connection must flush composing undo", editor.canUndo());

        editor.undo();
        assertEquals("start ", editor.getText().toString());
    }

    @Test
    public void testUnmodifiedComposingRegionDoesNotPushNoOpUndoOnInterrupt() {
        editor.getContent().loadText("hello");
        editor.getUndoStack().reset();
        editor.setSelection(5);

        inputConnection.setComposingRegion(0, 5);
        assertEquals(0, editor.composingStart);
        assertEquals(5, editor.composingEnd);

        editor.setSelection(0);
        assertEquals(-1, editor.composingStart);
        assertEquals(-1, editor.composingEnd);
        assertFalse("Unmodified composing region must not push a bogus undo entry", editor.canUndo());
    }

    @Test
    public void testMirroredSnippetComposingInterruptedByRestartInputAndSelectionPreservesAtomicUndo() {
        editor.getContent().loadText("");
        editor.setSelection(0);

        CompletionItem snippet = new CompletionItem("assign", "const ${1:x} = $1;$0", "snippet", CompletionItem.Type.SNIPPET, 0);
        editor.insertCompletion(snippet);
        ShadowLooper.idleMainLooper();
        assertEquals("const x = x;", editor.getText().toString());

        // Start IME composing in mirrored placeholder and interrupt with IMM restartInput()
        inputConnection.setComposingText("val", 1);
        assertEquals("const val = val;", editor.getText().toString());
        InputConnection restarted = editor.onCreateInputConnection(new EditorInfo());
        assertNotNull(restarted);
        assertEquals(-1, editor.composingStart);
        assertEquals(-1, editor.composingEnd);

        // Single undo reverts both primary and mirror atomically
        editor.undo();
        assertEquals("const x = x;", editor.getText().toString());

        // Interrupt composing with selection change + focus loss inside non-mirrored text
        editor.undo(); // revert snippet
        editor.getContent().loadText("base ");
        editor.getUndoStack().reset();
        editor.setSelection(5);
        restarted.setComposingText("added", 1);
        assertEquals("base added", editor.getText().toString());
        editor.setSelection(0);
        assertEquals(-1, editor.composingStart);
        assertEquals(-1, editor.composingEnd);
        editor.undo();
        assertEquals("base ", editor.getText().toString());
    }

    @Test
    public void testFlushActiveComposingSyncImeGuardPreventsRecursion() {
        editor.getContent().loadText("word");
        editor.getUndoStack().reset();
        editor.setSelection(4);

        // No active composition -> syncIme=true must NOT call restartInput.
        int baselineRestarts = editor.composingRestartInputCountForTest;
        assertFalse(editor.flushActiveComposingToUndo(true));
        assertEquals(baselineRestarts, editor.composingRestartInputCountForTest);

        // Internal IME lifecycle paths (commitText, finishComposingText, onCreateInputConnection,
        // closeConnection, onFocusChanged(false), onDetachedFromWindow) must NEVER call restartInput.
        inputConnection.setComposingText("ing", 1);
        assertEquals("wording", editor.getText().toString());
        inputConnection.finishComposingText();
        assertEquals(baselineRestarts, editor.composingRestartInputCountForTest);

        inputConnection.setComposingText("s", 1);
        inputConnection.commitText("smith", 1);
        assertEquals(baselineRestarts, editor.composingRestartInputCountForTest);

        inputConnection.setComposingText("2", 1);
        InputConnection secondIc = editor.onCreateInputConnection(new EditorInfo());
        assertNotNull(secondIc);
        assertEquals(baselineRestarts, editor.composingRestartInputCountForTest);

        secondIc.setComposingText("x", 1);
        secondIc.closeConnection();
        assertEquals(baselineRestarts, editor.composingRestartInputCountForTest);

        secondIc = editor.onCreateInputConnection(new EditorInfo());
        secondIc.setComposingText("y", 1);
        editor.onFocusChanged(false, 0, null);
        assertEquals(baselineRestarts, editor.composingRestartInputCountForTest);

        // External cursor move with active composing flushes composing locally and syncs via
        // updateSelection instead of calling restartInput (prevents IME flicker during scrubbing).
        secondIc.setComposingText("z", 1);
        assertTrue(editor.composingStart >= 0);
        editor.moveCursorHorizontal(false, false);
        assertEquals(baselineRestarts, editor.composingRestartInputCountForTest);
        assertEquals(-1, editor.composingStart);
        assertEquals(-1, editor.composingEnd);
    }

    @Test
    public void testSetComposingTextOverSelectionPreservesOriginalTextAndSelectionOnUndo() {
        // 1. Forward selection [6, 11] ("world")
        editor.getContent().loadText("hello world!");
        editor.getUndoStack().reset();
        editor.setSelection(6, 11);
        assertEquals("world", editor.getSelectedText());

        inputConnection.setComposingText("th", 1);
        assertEquals("hello th!", editor.getText().toString());
        inputConnection.setComposingText("there", 1);
        assertEquals("hello there!", editor.getText().toString());
        inputConnection.finishComposingText();
        assertEquals("hello there!", editor.getText().toString());

        editor.undo();
        assertEquals("hello world!", editor.getText().toString());
        assertEquals(6, editor.getSelectionStart());
        assertEquals(11, editor.getSelectionEnd());

        editor.redo();
        assertEquals("hello there!", editor.getText().toString());

        // 2. Reversed selection (cursor at 6, anchor at 11)
        editor.getContent().loadText("hello world!");
        editor.getUndoStack().reset();
        editor.setSelection(11);
        for (int i = 0; i < 5; i++) {
            editor.moveCursorHorizontal(false, true);
        }
        assertEquals("world", editor.getSelectedText());
        assertEquals(6, editor.getSelectionStart());
        assertEquals(11, editor.getSelectionEnd());

        inputConnection.setComposingText("VCode", 1);
        assertEquals("hello VCode!", editor.getText().toString());
        inputConnection.commitText("VCode", 1);
        assertEquals("hello VCode!", editor.getText().toString());

        editor.undo();
        assertEquals("hello world!", editor.getText().toString());
        assertEquals(6, editor.getSelectionStart());
        assertEquals(11, editor.getSelectionEnd());
    }

    @Test
    public void testDeleteSurroundingTextExpandsSurrogatePairsAtomicallyAndFlushesComposing() {
        editor.getContent().loadText("A🚀B");
        editor.getUndoStack().reset();
        editor.setSelection(3); // right after "A🚀"

        // Asking to delete 1 UTF-16 code unit before cursor would split \uD83D\uDE80.
        inputConnection.deleteSurroundingText(1, 0);
        assertEquals("AB", editor.getText().toString());
        assertEquals(1, editor.getSelectionStart());

        editor.undo();
        assertEquals("A🚀B", editor.getText().toString());
        assertEquals(3, editor.getSelectionStart());

        // Asking to delete 1 UTF-16 code unit after cursor before "🚀" must also remove full pair.
        editor.setSelection(1);
        inputConnection.deleteSurroundingText(0, 1);
        assertEquals("AB", editor.getText().toString());
        assertEquals(1, editor.getSelectionStart());

        // Active composing is flushed cleanly to undo before deleteSurroundingText runs.
        editor.getContent().loadText("foo");
        editor.getUndoStack().reset();
        editor.setSelection(3);
        inputConnection.setComposingText("bar", 1);
        assertEquals("foobar", editor.getText().toString());
        inputConnection.deleteSurroundingText(1, 0);
        assertEquals("fooba", editor.getText().toString());
        assertTrue(editor.canUndo());
        editor.undo();
        assertEquals("foobar", editor.getText().toString());
        editor.undo();
        assertEquals("foo", editor.getText().toString());
    }

    @Test
    public void testImeBatchEditCoalescesNotificationsAndUnwindsSafelyOnClose() {
        editor.getContent().loadText("");
        editor.getUndoStack().reset();
        editor.setSelection(0);

        AtomicInteger contentChanges = new AtomicInteger(0);
        editor.addContentChangeListener(contentChanges::incrementAndGet);

        // Nested beginBatchEdit defers listener notifications until outermost endBatchEdit.
        assertTrue(inputConnection.beginBatchEdit());
        assertEquals(1, editor.getImeBatchDepthForTest());
        inputConnection.commitText("a", 1);
        inputConnection.commitText("b", 1);
        assertEquals(0, contentChanges.get());

        assertTrue(inputConnection.beginBatchEdit());
        assertEquals(2, editor.getImeBatchDepthForTest());
        inputConnection.commitText("c", 1);
        assertTrue(inputConnection.endBatchEdit());
        assertEquals(1, editor.getImeBatchDepthForTest());
        assertEquals(0, contentChanges.get());

        assertTrue(inputConnection.endBatchEdit());
        assertEquals(0, editor.getImeBatchDepthForTest());
        assertEquals(1, contentChanges.get());

        // UndoStack must remain unstuck after batch edits.
        assertEquals("abc", editor.getText().toString());
        assertTrue(editor.canUndo());
        editor.undo();
        assertEquals("", editor.getText().toString());

        // Aborted batch without endBatchEdit must unwind cleanly in closeConnection & onCreateInputConnection.
        editor.setSelection(0);
        inputConnection.beginBatchEdit();
        inputConnection.commitText("x", 1);
        assertEquals(1, editor.getImeBatchDepthForTest());
        assertEquals(2, contentChanges.get()); // +1 from undo above, batch edit still deferred
        inputConnection.closeConnection();
        assertEquals(0, editor.getImeBatchDepthForTest());
        assertEquals(3, contentChanges.get());

        InputConnection freshIc = editor.onCreateInputConnection(new EditorInfo());
        freshIc.beginBatchEdit();
        freshIc.commitText("y", 1);
        assertEquals(1, editor.getImeBatchDepthForTest());
        editor.onCreateInputConnection(new EditorInfo());
        assertEquals(0, editor.getImeBatchDepthForTest());
        assertEquals(4, contentChanges.get());
        assertEquals("xy", editor.getText().toString());
        editor.undo();
        assertEquals("", editor.getText().toString());
        editor.redo();
        assertEquals("xy", editor.getText().toString());
    }

    @Test
    public void testOnDrawTabStopsSplitColorRunsWithoutResettingVisualCol() {
        editor.setTabSize(4);
        editor.setWordWrap(false);
        editor.getContent().loadText("a\tb\tc");
        ContentLine line0 = editor.getContent().getLine(0);
        line0.setTokens(Arrays.asList(
                new HighlightToken(0, 0, 1, 0xFFFF0000, false),
                new HighlightToken(0, 1, 2, 0xFF00FF00, false),
                new HighlightToken(0, 2, 3, 0xFF0000FF, false),
                new HighlightToken(0, 3, 5, 0xFFFFFF00, false)
        ));

        editor.measure(
                View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY)
        );
        editor.layout(0, 0, 1200, 400);

        List<String> drawnTexts = new ArrayList<>();
        List<Float> drawnXs = new ArrayList<>();
        Canvas recordingCanvas = new Canvas() {
            @Override
            public void drawText(char[] text, int index, int count, float x, float y, Paint paint) {
                drawnTexts.add(new String(text, index, count));
                drawnXs.add(x);
            }

            @Override
            public void drawText(String text, float x, float y, Paint paint) {
                drawnTexts.add(text);
                drawnXs.add(x);
            }
        };

        editor.onDraw(recordingCanvas);

        for (String segment : drawnTexts) {
            assertFalse("Canvas.drawText must never receive raw tab characters", segment.contains("\t"));
        }

        int idxA = drawnTexts.indexOf("a");
        int idxB = drawnTexts.indexOf("b");
        int idxC = drawnTexts.indexOf("c");
        assertTrue(idxA >= 0 && idxB >= 0 && idxC >= 0);

        float spaceW = editor.getCharWidth();
        float padL = editor.getPaddingLeft();

        // "a" is at visualCol 0; '\t' advances 1 -> 4; "b" is at visualCol 4; '\t' advances 5 -> 8; "c" at 8.
        assertEquals(padL, drawnXs.get(idxA), 0.5f);
        assertEquals(padL + 4f * spaceW, drawnXs.get(idxB), 0.5f);
        assertEquals(padL + 8f * spaceW, drawnXs.get(idxC), 0.5f);

        // getCursorScreenCoords() and touchToPosition() must match onDraw() X coordinates.
        assertEquals(Math.round(drawnXs.get(idxB)), editor.getCursorScreenCoords(2)[0], 1.5f);
        assertEquals(Math.round(drawnXs.get(idxC)), editor.getCursorScreenCoords(4)[0], 1.5f);

        float touchY = editor.getPaddingTop() + 1f;
        assertEquals(new ContentPosition(0, 2), editor.touchToPosition(drawnXs.get(idxB) + spaceW * 0.25f, touchY));
        assertEquals(new ContentPosition(0, 4), editor.touchToPosition(drawnXs.get(idxC) + spaceW * 0.25f, touchY));

        // Verify unpaired high surrogate never causes an infinite draw loop.
        editor.getContent().loadText("x\uD83Dy");
        editor.onDraw(recordingCanvas);

        // Wrapped sub-rows reset visualCol to 0 at srStart so tabs on sub-row 1 stay consistent.
        float wrapW = 10f * spaceW + editor.getPaddingLeft() + editor.getPaddingRight();
        int wrapPx = Math.round(wrapW);
        editor.setWordWrap(true);
        editor.getContent().loadText("hello w\tz");
        editor.measure(
                View.MeasureSpec.makeMeasureSpec(wrapPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY)
        );
        editor.layout(0, 0, wrapPx, 400);
        drawnTexts.clear();
        drawnXs.clear();
        editor.onDraw(recordingCanvas);

        int idxZ = drawnTexts.indexOf("z");
        assertTrue("Wrapped sub-row tail 'z' must be drawn", idxZ >= 0);
        assertEquals(Math.round(drawnXs.get(idxZ)), editor.getCursorScreenCoords(8)[0], 1.5f);
        assertEquals(new ContentPosition(0, 8),
                editor.touchToPosition(drawnXs.get(idxZ) + spaceW * 0.25f, editor.getPaddingTop() + editor.getEditorLineHeight() + 1f));
    }

    @Test
    public void testReloadExternalContentClearsUndoStack() {
        editor.getContent().loadText("line 1\nline 2\n");
        editor.getUndoStack().recordInsert(0, 6, " appended", null, null);
        editor.getUndoStack().commitPending();
        assertTrue("Undo stack should have recorded edits", editor.getUndoStack().canUndo());

        editor.reloadExternalContent("line A\nline B\nline C\n");
        assertEquals("line A\nline B\nline C\n", editor.getTextAsString());
        assertFalse("Undo stack must be cleared after external reload", editor.getUndoStack().canUndo());
        assertFalse("Redo stack must be cleared after external reload", editor.getUndoStack().canRedo());

        // Performing undo must be a safe no-op that leaves the buffer intact
        editor.undo();
        assertEquals("line A\nline B\nline C\n", editor.getTextAsString());
    }

    @Test
    public void testReloadExternalContentClampsCursorAndSelectionAnchor() {
        editor.getContent().loadText("0123456789\n0123456789\n0123456789\n0123456789\n");
        editor.setCursorPosition(2, 8, false);
        editor.setCursorPosition(3, 9, true);

        // Reload with much shorter 2-line content
        editor.reloadExternalContent("hi\nbye");
        assertEquals("hi\nbye", editor.getTextAsString());

        // Line 3 -> clamped to line 1; column 9 -> clamped to line length 3 ("bye")
        ContentPosition cur = editor.getCursorPositionForTest();
        assertEquals(1, cur.line);
        assertEquals(3, cur.column);

        // Selection anchor was line 2, col 8 -> clamped to line 1, col 3 ("bye"),
        // which equals cursor, so selection collapses to null (no selection)
        assertEquals(null, editor.getSelectionAnchorForTest());

        // Test with selection anchor clamped to a distinct position within bounds
        editor.getContent().loadText("first line long\nsecond line long\nthird line long\n");
        editor.setCursorPosition(0, 2, false);
        editor.setCursorPosition(2, 10, true);

        editor.reloadExternalContent("abc\ndef");
        assertEquals(1, editor.getCursorPositionForTest().line);
        assertEquals(3, editor.getCursorPositionForTest().column);
        assertNotNull(editor.getSelectionAnchorForTest());
        assertEquals(0, editor.getSelectionAnchorForTest().line);
        assertEquals(2, editor.getSelectionAnchorForTest().column);
    }

    @Test
    public void testReloadExternalContentCancelsSnippetSessionAndResetsIme() {
        editor.getContent().loadText("foo\n");
        SnippetSession.TabstopGroup g1 = new SnippetSession.TabstopGroup(
                1, new SnippetSession.TextRange(0, 3, 1), "foo", null);
        SnippetSession session = new SnippetSession(Collections.singletonList(g1), "foo\n", 0, 3);
        editor.startSnippetSession(session);
        ShadowLooper.idleMainLooper();
        assertTrue("Snippet session should be active", editor.isSnippetSessionActive());

        editor.composingStart = 0;
        editor.composingEnd = 3;

        editor.reloadExternalContent("bar\n");
        ShadowLooper.idleMainLooper();

        assertFalse("Snippet session must be cancelled on reload", editor.isSnippetSessionActive());
        assertEquals(-1, editor.composingStart);
        assertEquals(-1, editor.composingEnd);
    }

    @Test
    public void testReloadExternalContentFileDeleted_clearsBufferAndResetsState() {
        editor.getContent().loadText("existing content to be deleted\n");
        editor.getUndoStack().recordInsert(0, 5, "edit", null, null);
        editor.getUndoStack().commitPending();
        assertTrue("Undo stack should have edits", editor.getUndoStack().canUndo());

        editor.composingStart = 0;
        editor.composingEnd = 4;

        editor.reloadExternalContent("", true);
        ShadowLooper.idleMainLooper();

        assertEquals("", editor.getTextAsString());
        assertFalse("Undo stack must be cleared when file is deleted", editor.getUndoStack().canUndo());
        assertFalse("Redo stack must be cleared when file is deleted", editor.getUndoStack().canRedo());
        assertEquals(-1, editor.composingStart);
        assertEquals(-1, editor.composingEnd);
        assertEquals(0, editor.getCursorPositionForTest().line);
        assertEquals(0, editor.getCursorPositionForTest().column);
        assertEquals(null, editor.getSelectionAnchorForTest());
    }

    @Test
    public void testWordWrapBreakSplicing_onNewlineInsertAndDelete() {
        String longLine = "This is a very long line designed to wrap across multiple sub-rows in word wrap mode.";
        editor.getContent().loadText(longLine + "\nshort line\nthird line");

        int wrapPx = 300;
        editor.setWordWrap(true);
        editor.measure(
                View.MeasureSpec.makeMeasureSpec(wrapPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY)
        );
        editor.layout(0, 0, wrapPx, 600);
        ShadowLooper.idleMainLooper();

        int initialLineCount = editor.getContent().lineCount();
        assertEquals(3, initialLineCount);
        assertEquals(initialLineCount, editor.getLineWrapBreaksCountForTest());
        assertNotNull("Long line 0 must have word wrap breaks", editor.getLineWrapBreaksForTest(0));

        // Insert newline in the middle of line 0
        editor.getContent().insert(0, 20, "\n");
        ShadowLooper.idleMainLooper();

        int afterInsertCount = editor.getContent().lineCount();
        assertEquals(4, afterInsertCount);
        assertEquals("Breaks array size must match content line count after insert",
                afterInsertCount, editor.getLineWrapBreaksCountForTest());

        // Delete the inserted newline to merge lines back
        editor.getContent().delete(0, 20, 1, 0);
        ShadowLooper.idleMainLooper();

        int afterDeleteCount = editor.getContent().lineCount();
        assertEquals(3, afterDeleteCount);
        assertEquals("Breaks array size must match content line count after delete",
                afterDeleteCount, editor.getLineWrapBreaksCountForTest());

        // Verify touchToPosition does not throw on any line or sub-row
        ContentPosition pos = editor.touchToPosition(150f, editor.getPaddingTop() + 10f);
        assertNotNull(pos);
        assertTrue(pos.line >= 0 && pos.line < afterDeleteCount);
        assertTrue(pos.column >= 0 && pos.column <= editor.getContent().lineLength(pos.line));
    }

    @Test
    public void testWordWrapBreakSplicing_onMultiLineReplace() {
        editor.getContent().loadText("line 0\nline 1\nline 2\nline 3");
        int wrapPx = 300;
        editor.setWordWrap(true);
        editor.measure(
                View.MeasureSpec.makeMeasureSpec(wrapPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY)
        );
        editor.layout(0, 0, wrapPx, 600);
        ShadowLooper.idleMainLooper();

        assertEquals(4, editor.getContent().lineCount());
        assertEquals(4, editor.getLineWrapBreaksCountForTest());

        // Replace lines 1..2 with 3 new lines
        editor.getContent().replace(1, 0, 2, 6, "replacement A\nreplacement B\nreplacement C");
        ShadowLooper.idleMainLooper();

        int newLineCount = editor.getContent().lineCount();
        assertEquals(5, newLineCount);
        assertEquals("Breaks array size must match content line count after multi-line replace",
                newLineCount, editor.getLineWrapBreaksCountForTest());
    }

    @Test
    public void testScratchBufferDoesNotBleedCharsFromLongerPreviousLine() {
        String longLine = "1234567890ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
        String shortLine = "short";
        editor.getContent().loadText(longLine + "\n" + shortLine);

        editor.setWordWrap(false);
        editor.measure(
                View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY)
        );
        editor.layout(0, 0, 1200, 600);

        List<String> renderedSegments = new ArrayList<>();
        Canvas recordingCanvas = new Canvas() {
            @Override
            public void drawText(char[] text, int index, int count, float x, float y, Paint paint) {
                renderedSegments.add(new String(text, index, count));
            }
        };

        editor.onDraw(recordingCanvas);

        boolean foundShortLine = false;
        for (String seg : renderedSegments) {
            if (seg.startsWith(shortLine)) {
                foundShortLine = true;
                assertEquals("Rendered short line segment must never bleed leftover characters from lineBuffer",
                        shortLine, seg);
            }
        }
        assertTrue("Short line must be drawn", foundShortLine);
    }

    @Test
    public void testTouchToPosition_boundsClampingNeverThrows() {
        editor.getContent().loadText("first line\nsecond line");
        int wrapPx = 300;
        editor.setWordWrap(true);
        editor.measure(
                View.MeasureSpec.makeMeasureSpec(wrapPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY)
        );
        editor.layout(0, 0, wrapPx, 600);

        // Negative coordinates
        ContentPosition p1 = editor.touchToPosition(-500f, -500f);
        assertNotNull(p1);
        assertEquals(0, p1.line);
        assertEquals(0, p1.column);

        // Huge coordinates far past the document bounds
        ContentPosition p2 = editor.touchToPosition(10000f, 10000f);
        assertNotNull(p2);
        assertEquals(1, p2.line);
        assertEquals(editor.getContent().lineLength(1), p2.column);
    }

    @Test
    public void testWordWrapBreakSplicing_htmlDocumentOnDeviceScenario() {
        String html = "<!DOCTYPE html>\n" +
                "<html>\n" +
                "<head>\n" +
                "    <title>Test Page</title>\n" +
                "    <link rel=\"stylesheet\" href=\"styles.css\" type=\"text/css\" media=\"all\">\n" +
                "</head>\n" +
                "<body>\n" +
                "    <h2 onclick=\"\" class=\"container\" id=\"new\">Welcome to VCode</h2>\n" +
                "</body>\n" +
                "</html>";
        editor.getContent().loadText(html);

        float charW = editor.getCharWidth();
        int wrapPx = Math.round(25 * Math.max(1f, charW) + editor.getPaddingLeft() + editor.getPaddingRight());
        editor.setWordWrap(true);
        editor.measure(
                View.MeasureSpec.makeMeasureSpec(wrapPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY)
        );
        editor.layout(0, 0, wrapPx, 1200);
        ShadowLooper.idleMainLooper();

        int lineCount = editor.getContent().lineCount();
        assertEquals(10, lineCount);
        assertEquals(lineCount, editor.getLineWrapBreaksCountForTest());

        // Line 4 (<link rel...>) and Line 7 (<h2 onclick...>) are long and wrap
        assertNotNull(editor.getLineWrapBreaksForTest(4));
        assertTrue(editor.getLineWrapBreaksForTest(4).length >= 2);
        assertNotNull(editor.getLineWrapBreaksForTest(7));
        assertTrue(editor.getLineWrapBreaksForTest(7).length >= 2);

        // Insert newline after </title> on line 3
        int titleLineLen = editor.getContent().lineLength(3);
        editor.getContent().insert(3, titleLineLen, "\n");
        ShadowLooper.idleMainLooper();

        assertEquals(11, editor.getContent().lineCount());
        assertEquals(11, editor.getLineWrapBreaksCountForTest());
        // <link> is now line 5, <h2> is line 8
        assertNotNull(editor.getLineWrapBreaksForTest(5));
        assertTrue(editor.getLineWrapBreaksForTest(5).length >= 2);
        assertNotNull(editor.getLineWrapBreaksForTest(8));
        assertTrue(editor.getLineWrapBreaksForTest(8).length >= 2);

        // Delete the inserted newline
        editor.getContent().delete(3, titleLineLen, 4, 0);
        ShadowLooper.idleMainLooper();

        assertEquals(10, editor.getContent().lineCount());
        assertEquals(10, editor.getLineWrapBreaksCountForTest());

        // <link> at line 4 and <h2> at line 7 still wrap
        assertNotNull(editor.getLineWrapBreaksForTest(4));
        assertTrue(editor.getLineWrapBreaksForTest(4).length >= 2);
        assertNotNull(editor.getLineWrapBreaksForTest(7));
        assertTrue(editor.getLineWrapBreaksForTest(7).length >= 2);

        // </head> at line 5 has 0 wrap breaks (null or length <= 1)
        int[] headBreaks = editor.getLineWrapBreaksForTest(5);
        assertTrue(headBreaks == null || headBreaks.length <= 1);

        // touchToPosition across all visual rows and far-right X throws 0 exceptions
        int totalRows = editor.getTotalVisualRowsForTest();
        for (int r = 0; r < totalRows; r++) {
            float y = editor.getPaddingTop() + r * editor.getEditorLineHeight() + 2f;
            ContentPosition p1 = editor.touchToPosition(10f, y);
            assertNotNull(p1);
            ContentPosition pFar = editor.touchToPosition(wrapPx + 500f, y);
            assertNotNull(pFar);
        }

        // Draw onto recording canvas: never draws text longer than line.length()
        List<String> drawn = new ArrayList<>();
        Canvas recordingCanvas = new Canvas() {
            @Override
            public void drawText(char[] text, int index, int count, float x, float y, Paint paint) {
                drawn.add(new String(text, index, count));
            }
        };
        editor.onDraw(recordingCanvas);
        for (String segment : drawn) {
            assertFalse("Segment must never bleed '</head> rel=\"stylesheet\"'",
                    segment.contains("</head> rel"));
            assertFalse("Segment must never bleed 'Welcome to VCodess=\"container\"'",
                    segment.contains("Welcome to VCodess="));
        }

        // Test onReplace with net negative line delta
        editor.getContent().replace(1, 0, 3, 0, "");
        ShadowLooper.idleMainLooper();
        assertEquals(editor.getContent().lineCount(), editor.getLineWrapBreaksCountForTest());

        // Test onReplace with net positive line delta
        editor.getContent().replace(0, 0, 0, 0, "alpha\nbeta\ngamma\n");
        ShadowLooper.idleMainLooper();
        assertEquals(editor.getContent().lineCount(), editor.getLineWrapBreaksCountForTest());
    }

    @Test
    public void testAcceptCompletionViaTapTabEnterAndNumpadEnterActivatesSnippetSession() {
        // 1. Direct acceptance (tap): console.log with parameter placeholder
        editor.getContent().loadText("console.lo");
        editor.setSelection(10);
        CompletionItem consoleLog = new CompletionItem(
                "log", "log(${1:message})", "Built-in", CompletionItem.Type.SNIPPET, 0);
        consoleLog.setSnippet(true);
        consoleLog.setReplaceLength(2);

        editor.insertCompletion(consoleLog);
        ShadowLooper.idleMainLooper();

        assertEquals("console.log(message)", editor.getText().toString());
        assertTrue("Snippet session must be active after inserting method snippet", editor.isSnippetSessionActive());
        assertTrue("Placeholder range must be selected", editor.hasSelection());
        assertEquals("message", editor.getSelectedText());

        // Cancel session to test Enter key acceptance path
        editor.cancelSnippetSession();
        assertFalse(editor.isSnippetSessionActive());

        // 2. Acceptance via KEYCODE_ENTER from AutoCompletePopup
        editor.getContent().loadText("console.lo");
        editor.setSelection(10);
        editor.showLspCompletions(Collections.singletonList(consoleLog));
        assertTrue(editor.isAutoCompleteVisible());

        editor.onKeyDown(KeyEvent.KEYCODE_ENTER, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER));
        ShadowLooper.idleMainLooper();

        assertFalse("Popup must be dismissed after Enter acceptance", editor.isAutoCompleteVisible());
        assertTrue("Snippet session must be active after Enter acceptance", editor.isSnippetSessionActive());
        assertTrue(editor.hasSelection());
        assertEquals("message", editor.getSelectedText());

        editor.cancelSnippetSession();

        // 3. Acceptance via KEYCODE_TAB from AutoCompletePopup for keyword snippet
        String forLoop = "for (let ${1:i} = 0; ${1:i} < ${2:array}.length; ${1:i}++) {\n\t$0\n}";
        CompletionItem forSnippet = new CompletionItem("for", forLoop, "Keyword", CompletionItem.Type.SNIPPET, 0);
        forSnippet.setSnippet(true);
        forSnippet.setReplaceLength(3);

        editor.getContent().loadText("for");
        editor.setSelection(3);
        editor.showLspCompletions(Collections.singletonList(forSnippet));
        assertTrue(editor.isAutoCompleteVisible());

        editor.onKeyDown(KeyEvent.KEYCODE_TAB, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB));
        ShadowLooper.idleMainLooper();

        assertFalse(editor.isAutoCompleteVisible());
        assertTrue("SnippetSession must be active after Tab acceptance", editor.isSnippetSessionActive());
        assertTrue(editor.hasSelection());
        assertEquals("i", editor.getSelectedText());

        editor.cancelSnippetSession();

        // 4. Acceptance via KEYCODE_NUMPAD_ENTER from AutoCompletePopup
        editor.getContent().loadText("for");
        editor.setSelection(3);
        editor.showLspCompletions(Collections.singletonList(forSnippet));
        assertTrue(editor.isAutoCompleteVisible());

        editor.onKeyDown(KeyEvent.KEYCODE_NUMPAD_ENTER, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_NUMPAD_ENTER));
        ShadowLooper.idleMainLooper();

        assertFalse(editor.isAutoCompleteVisible());
        assertTrue("SnippetSession must be active after Numpad Enter acceptance", editor.isSnippetSessionActive());
        assertTrue(editor.hasSelection());
        assertEquals("i", editor.getSelectedText());

        editor.cancelSnippetSession();
        editor.cancelAutoComplete();
        ShadowLooper.idleMainLooper();
    }

    @Test
    public void testDetachedEditorReceivesExternalReloadAndDeleteUntilUnregistered() throws Exception {
        File tempFile = File.createTempFile("vcode_detached_sync", ".js");
        tempFile.deleteOnExit();

        editor.setCurrentFile(tempFile);
        editor.getContent().loadText("initial content\n");

        // Simulate attaching to a viewer container and detaching on tab switch (onDetachedFromWindow)
        FrameLayout container = new FrameLayout(editor.getContext());
        container.addView(editor);
        container.removeAllViews();
        ShadowLooper.idleMainLooper();

        // While detached (inactive background tab), external reloads must still apply
        DocumentStore store = DocumentStore.getInstance();
        store.notifyExternalReload(tempFile.getAbsolutePath(), "reloaded v2\n", 2L);
        ShadowLooper.idleMainLooper();
        assertEquals("reloaded v2\n", editor.getTextAsString());

        // While detached, external deletes must still clear the buffer
        store.notifyExternalDelete(tempFile.getAbsolutePath());
        ShadowLooper.idleMainLooper();
        assertEquals("", editor.getTextAsString());

        // After unregisterActiveEditor() (CodeFileViewer.destroy), events must no longer mutate buffer
        editor.getContent().loadText("before unregister\n");
        editor.unregisterActiveEditor();
        store.notifyExternalReload(tempFile.getAbsolutePath(), "ignored reload\n", 3L);
        store.notifyExternalDelete(tempFile.getAbsolutePath());
        ShadowLooper.idleMainLooper();
        assertEquals("before unregister\n", editor.getTextAsString());
    }
}
