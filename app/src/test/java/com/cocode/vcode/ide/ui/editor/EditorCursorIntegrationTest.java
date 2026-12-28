package com.cocode.vcode.ide.ui.editor;

import android.content.Context;
import android.view.KeyEvent;

import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.LineEnding;
import com.cocode.vcode.ide.core.keybinding.KeyCommand;
import com.cocode.vcode.ide.core.keybinding.KeyInput;
import com.cocode.vcode.ide.core.keybinding.KeyStroke;
import com.cocode.vcode.ide.core.keybinding.KeybindingManager;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.platform.IdeStringProvider;
import com.cocode.vcode.ide.core.platform.StoragePaths;
import com.cocode.vcode.ide.data.model.EditorFile;
import com.cocode.vcode.ide.data.model.ProjectState;
import com.cocode.vcode.ide.data.repository.ProjectStateRepository;
import com.cocode.vcode.ide.views.CodeEditText;
import com.cocode.vcode.ide.views.SelectionToolbar;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class EditorCursorIntegrationTest {

    @After
    public void tearDown() {
        KeybindingManager.resetInstanceForTest();
    }

    @Test
    public void keybindingsJson_saveAndReloadUpdatesActiveBindingsImmediately() throws Exception {
        File dir = Files.createTempDirectory("vcode-p3-kb").toFile();
        KeybindingManager km = new KeybindingManager(StoragePaths.forRootDir(dir), IdeStringProvider.fallback());
        KeybindingManager.installInstance(km);
        km.resetToDefaults();

        File kbFile = km.getKeybindingsJsonFile();
        String json = "[{\"command\":\"editor.action.findNext\",\"key\":\"Ctrl+G\"},"
                + "{\"command\":\"editor.action.redo\",\"key\":\"\"}]";
        Files.write(kbFile.toPath(), json.getBytes(StandardCharsets.UTF_8));

        assertTrue(km.reload());
        assertEquals(KeyCommand.FIND_NEXT, km.findCommand(new KeyInput(KeyEvent.KEYCODE_G, true, false, false, false), KeyCommand.Scope.GLOBAL));
        assertNull(km.getKeyStroke(KeyCommand.REDO));
        assertNull(km.findCommand(new KeyInput(KeyEvent.KEYCODE_Z, true, false, true, false), KeyCommand.Scope.EDITOR));

        // Corrupt JSON keeps previous valid bindings intact.
        Files.write(kbFile.toPath(), "{broken".getBytes(StandardCharsets.UTF_8));
        assertFalse(km.reload());
        assertEquals(KeyStroke.fromString("Ctrl+G"), km.getKeyStroke(KeyCommand.FIND_NEXT));
    }

    @Test
    public void editorKeyDispatcher_routesFindNextPrevThroughKeybindingManagerAndRespectsUnbind() throws Exception {
        File dir = Files.createTempDirectory("vcode-p3-f3").toFile();
        KeybindingManager km = new KeybindingManager(StoragePaths.forRootDir(dir), IdeStringProvider.fallback());
        KeybindingManager.installInstance(km);
        km.resetToDefaults();

        KeyInput f3 = new KeyInput(KeyEvent.KEYCODE_F3, true, false, false, false, false);
        KeyInput shiftF3 = new KeyInput(KeyEvent.KEYCODE_F3, true, false, false, true, false);
        assertEquals(KeyCommand.FIND_NEXT, km.findCommand(f3, KeyCommand.Scope.GLOBAL));
        assertEquals(KeyCommand.FIND_PREV, km.findCommand(shiftF3, KeyCommand.Scope.GLOBAL));

        // Rebind FIND_NEXT to F4 and unbind FIND_PREV.
        assertTrue(km.parseJsonAndApply(
                "[{\"command\":\"editor.action.findNext\",\"key\":\"F4\"},"
                        + "{\"command\":\"editor.action.findPrev\",\"key\":\"none\"}]"));
        assertNull(km.findCommand(f3, KeyCommand.Scope.GLOBAL));
        assertNull(km.findCommand(shiftF3, KeyCommand.Scope.GLOBAL));
        assertEquals(KeyCommand.FIND_NEXT, km.findCommand(
                new KeyInput(KeyEvent.KEYCODE_F4, true, false, false, false, false), KeyCommand.Scope.GLOBAL));
    }

    @Test
    public void readOnlyMode_keepsFocusAliveBlocksFindReplaceAndHidesMutatingSelectionActions() {
        Context ctx = RuntimeEnvironment.getApplication();
        CodeEditText editor = new CodeEditText(ctx);
        editor.getContent().loadText("alpha beta alpha");
        editor.setSelection(0, 5);
        editor.setReadOnly(true);

        assertTrue(editor.isReadOnly());
        assertTrue(editor.isFocusable());
        assertTrue(editor.isFocusableInTouchMode());

        FloatingFindReplaceView findView = new FloatingFindReplaceView(ctx);
        findView.setEditor(editor);
        assertTrue(findView.isReadOnly());
        findView.setReplaceExpanded(true, false);
        assertFalse(findView.isReplaceExpanded());

        SelectionToolbar toolbar = new SelectionToolbar(ctx);
        toolbar.bindEditor(editor);
        assertFalse(toolbar.performAction("cut"));
        assertFalse(toolbar.performAction("paste"));
        assertFalse(toolbar.performAction("more"));
    }

    @Test
    public void tabSwitchAndProjectState_preserveSelectionRangeAndHorizontalScroll() {
        ProjectState state = new ProjectState("proj1");
        state.setCursorFor("src/main.js", 4);
        state.setSelectionEndFor("src/main.js", 12);
        state.setScrollXFor("src/main.js", 180);
        state.setScrollFor("src/main.js", 320);

        ProjectState snapshot = ProjectStateRepository.snapshotState(state);
        assertEquals(4, snapshot.getCursorFor("src/main.js"));
        assertEquals(12, snapshot.getSelectionEndFor("src/main.js"));
        assertEquals(180, snapshot.getScrollXFor("src/main.js"));
        assertEquals(320, snapshot.getScrollFor("src/main.js"));

        EditorFile ef = new EditorFile("id1", new File("src/main.js"), "hello world!!", FileType.JAVASCRIPT);
        ef.setCursorPosition(snapshot.getCursorFor("src/main.js"));
        ef.setSelectionEnd(snapshot.getSelectionEndFor("src/main.js"));
        ef.setScrollX(snapshot.getScrollXFor("src/main.js"));
        ef.setScrollY(snapshot.getScrollFor("src/main.js"));
        assertEquals(4, ef.getCursorPosition());
        assertEquals(12, ef.getSelectionEnd());
        assertEquals(180, ef.getScrollX());
        assertEquals(320, ef.getScrollY());
    }

    @Test
    public void crlfFile_roundTripsLineEndingsLosslesslyOnSave() {
        Content content = new Content();
        content.loadText("line1\r\nline2\r\nline3");
        assertEquals(LineEnding.CRLF, content.getLineEnding());
        assertFalse(content.getText().contains("\r"));

        content.insert(1, 5, " edited");
        assertEquals("line1\nline2 edited\nline3", content.getText());
        assertEquals("line1\r\nline2 edited\r\nline3", content.toFullTextWithLineEnding());

        EditorFile ef = new EditorFile("crlf1", new File("win.txt"), content.getText(), FileType.TEXT);
        ef.setLineEnding(content.getLineEnding());
        assertEquals("line1\r\nline2 edited\r\nline3", ef.getContentWithLineEnding());
        assertFalse(ef.getContent().contains("\r"));
    }
}
