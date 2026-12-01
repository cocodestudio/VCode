package com.cocode.vcode.ide.views;

import android.content.Context;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.model.FileType;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import static org.junit.Assert.assertEquals;

/**
 * Verifies editor caret placement inside HTML attribute quotes and folder path re-triggering.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30)
public class AttributeQuoteCursorAndPathLifecycleTest {

    private Context context;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
    }

    @Test
    public void testHtmlAttributeCursorStopsInsideQuotes() {
        CodeEditText editor = new CodeEditText(context);
        editor.setFileType(FileType.HTML);
        InputConnection ic = editor.onCreateInputConnection(new EditorInfo());

        editor.setText("<div cl>");
        while (editor.isSettingText()) ShadowLooper.idleMainLooper();
        ShadowLooper.idleMainLooper();
        ic.setSelection(7, 7);

        CompletionItem classItem = new CompletionItem("class", "class=\"\"", "Global attribute",
                CompletionItem.Type.ATTRIBUTE, 7);
        classItem.setReplaceLength(2);
        editor.insertCompletion(classItem);
        ShadowLooper.runUiThreadTasks();

        assertEquals("<div class=\"\">", editor.getText().toString());
        assertEquals(0, editor.getCursorLine());
        assertEquals(12, editor.getCursorColumn());
    }

    @Test
    public void testHtmlEventAttributeCursorInsideExistingEqualsAvoidsDoubling() {
        CodeEditText editor = new CodeEditText(context);
        editor.setFileType(FileType.HTML);
        InputConnection ic = editor.onCreateInputConnection(new EditorInfo());

        editor.setText("<button oncl=\"\">");
        while (editor.isSettingText()) ShadowLooper.idleMainLooper();
        ShadowLooper.idleMainLooper();
        ic.setSelection(12, 12);

        CompletionItem onclickItem = new CompletionItem("onclick", "onclick=\"\"", "Event attribute",
                CompletionItem.Type.ATTRIBUTE, 9);
        onclickItem.setReplaceLength(4);
        editor.insertCompletion(onclickItem);
        ShadowLooper.runUiThreadTasks();

        assertEquals("<button onclick=\"\">", editor.getText().toString());
        assertEquals(0, editor.getCursorLine());
        assertEquals(17, editor.getCursorColumn());
    }

    @Test
    public void testFolderCompletionInsertionReplacesSegmentAndReRequests() {
        CodeEditText editor = new CodeEditText(context);
        editor.setFileType(FileType.HTML);
        InputConnection ic = editor.onCreateInputConnection(new EditorInfo());

        editor.setText("<img src=\"ass\">");
        while (editor.isSettingText()) ShadowLooper.idleMainLooper();
        ShadowLooper.idleMainLooper();
        ic.setSelection(13, 13);

        CompletionItem folderItem = new CompletionItem("assets/", "assets/", "Directory",
                CompletionItem.Type.FOLDER, 0);
        folderItem.setReplaceLength(3);
        folderItem.setCommitTriggerReRequest(true);
        editor.insertCompletion(folderItem);
        ShadowLooper.runUiThreadTasks();

        assertEquals("<img src=\"assets/\">", editor.getText().toString());
        assertEquals(0, editor.getCursorLine());
        assertEquals(17, editor.getCursorColumn());
    }
}
