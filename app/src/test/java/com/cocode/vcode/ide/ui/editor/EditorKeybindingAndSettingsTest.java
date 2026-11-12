package com.cocode.vcode.ide.ui.editor;

import android.app.Activity;
import android.content.Context;
import android.view.KeyEvent;
import android.view.View;

import com.cocode.vcode.ide.core.keybinding.KeyCommand;
import com.cocode.vcode.ide.core.keybinding.KeyStroke;
import com.cocode.vcode.ide.core.keybinding.KeybindingManager;
import com.cocode.vcode.ide.core.lsp.HoverInfo;
import com.cocode.vcode.ide.core.lsp.LspSignatureHelp;
import com.cocode.vcode.ide.core.model.CompletionItem;
import com.cocode.vcode.ide.data.model.AppSettings;
import com.cocode.vcode.ide.data.repository.SettingsRepository;
import com.cocode.vcode.ide.data.settings.SettingsJsonSerializer;
import com.cocode.vcode.ide.views.AutoCompletePopup;
import com.cocode.vcode.ide.views.CodeEditText;
import com.cocode.vcode.ide.views.CodeEditorLayout;
import com.cocode.vcode.ide.views.HoverDocPopup;
import com.cocode.vcode.ide.views.LineNumberView;
import com.cocode.vcode.ide.views.SignatureHintPopup;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Tests modal keybinding precedence, live font/wrap/popup metric synchronization,
 * and debounced settings persistence with immediate UI listener propagation.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30)
public class EditorKeybindingAndSettingsTest {

    private Context context;
    private KeybindingManager keybindingManager;
    private ActivityController<Activity> activityController;
    private Activity activity;
    private CodeEditorLayout editorLayout;
    private CodeEditText editor;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        context.setTheme(androidx.appcompat.R.style.Theme_AppCompat_DayNight);
        keybindingManager = KeybindingManager.getInstance(context);
        keybindingManager.resetToDefaults();

        activityController = Robolectric.buildActivity(Activity.class).setup();
        activity = activityController.get();
        activity.setTheme(androidx.appcompat.R.style.Theme_AppCompat_DayNight);

        editorLayout = new CodeEditorLayout(activity);
        activity.setContentView(editorLayout);
        layoutEditorAt(420, 480);
        editor = editorLayout.getCodeEditText();
    }

    @After
    public void tearDown() {
        if (keybindingManager != null) {
            keybindingManager.resetToDefaults();
        }
        File extFile = SettingsJsonSerializer.getExternalSettingsFile(context);
        if (extFile.exists()) {
            //noinspection ResultOfMethodCallIgnored
            extFile.delete();
        }
        if (activityController != null) {
            activityController.pause().stop().destroy();
        }
    }

    private void layoutEditorAt(int widthPx, int heightPx) {
        int wSpec = View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY);
        int hSpec = View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY);
        editorLayout.measure(wSpec, hSpec);
        editorLayout.layout(0, 0, widthPx, heightPx);
    }

    @Test
    public void testModalPrecedence_autoCompletePopupBlocksKeybindingManagerAndConsumesKeys() {
        // Bind global and editor shortcuts onto unmodified keys that AutoCompletePopup must exclusively own
        keybindingManager.setKeybinding(KeyCommand.SAVE_ALL, new KeyStroke(KeyEvent.KEYCODE_ENTER, false, false, false, false));
        keybindingManager.setKeybinding(KeyCommand.FIND, new KeyStroke(KeyEvent.KEYCODE_ESCAPE, false, false, false, false));
        keybindingManager.setKeybinding(KeyCommand.FORMAT_DOCUMENT, new KeyStroke(KeyEvent.KEYCODE_DPAD_DOWN, false, false, false, false));
        keybindingManager.setKeybinding(KeyCommand.TOGGLE_COMMENT, new KeyStroke(KeyEvent.KEYCODE_DPAD_UP, false, false, false, false));
        keybindingManager.setKeybinding(KeyCommand.INDENT, new KeyStroke(KeyEvent.KEYCODE_TAB, false, false, false, false));

        editor.getContent().loadText("con");
        editor.setSelection(3);

        List<CompletionItem> items = Arrays.asList(
                new CompletionItem("console", "console", "global", CompletionItem.Type.KEYWORD, 0),
                new CompletionItem("const", "const", "keyword", CompletionItem.Type.KEYWORD, 1)
        );
        editor.showLspCompletions(items);
        assertTrue("AutoCompletePopup should be showing", editor.isAutoCompletePopupShowing());

        int[] interceptedKeys = new int[]{
                KeyEvent.KEYCODE_TAB,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_ESCAPE
        };
        for (int keyCode : interceptedKeys) {
            KeyEvent ev = new KeyEvent(KeyEvent.ACTION_DOWN, keyCode);
            assertNull("Scope.EDITOR must yield to AutoCompletePopup for keyCode " + keyCode,
                    keybindingManager.findCommand(ev, KeyCommand.Scope.EDITOR, editor));
            assertNull("Scope.GLOBAL must yield to AutoCompletePopup for keyCode " + keyCode,
                    keybindingManager.findCommand(ev, KeyCommand.Scope.GLOBAL, editor));
        }

        // Ctrl+Tab remains untouched so tab switching still resolves cleanly
        KeyEvent ctrlTab = new KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB, 0, KeyEvent.META_CTRL_ON);
        assertEquals(KeyCommand.NEXT_TAB, keybindingManager.findCommand(ctrlTab, KeyCommand.Scope.GLOBAL, editor));

        AutoCompletePopup popup = editor.getAutoCompletePopupForTest();
        assertNotNull(popup);
        assertEquals("console", popup.getSelectedItem().getLabel());

        // Navigate list down then up inside AutoCompletePopup
        assertTrue(editor.onKeyDown(KeyEvent.KEYCODE_DPAD_DOWN, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)));
        assertEquals("const", popup.getSelectedItem().getLabel());
        assertTrue(editor.onKeyDown(KeyEvent.KEYCODE_DPAD_UP, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP)));
        assertEquals("console", popup.getSelectedItem().getLabel());

        // Dismiss via ESCAPE without clearing text or invoking KeybindingManager
        assertTrue(editor.onKeyDown(KeyEvent.KEYCODE_ESCAPE, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE)));
        assertFalse(editor.isAutoCompletePopupShowing());
        assertEquals("con", editor.getTextAsString());

        // Re-open and accept via TAB without inserting raw tab spaces
        editor.showLspCompletions(items);
        assertTrue(editor.onKeyDown(KeyEvent.KEYCODE_DPAD_DOWN, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)));
        assertTrue(editor.onKeyDown(KeyEvent.KEYCODE_TAB, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB)));
        ShadowLooper.idleMainLooper();
        assertFalse(editor.isAutoCompletePopupShowing());
        assertEquals("const", editor.getTextAsString());
    }

    @Test
    public void testModalPrecedence_snippetSessionConsumesTabShiftTabAndEscape() {
        keybindingManager.setKeybinding(KeyCommand.INDENT, new KeyStroke(KeyEvent.KEYCODE_TAB, false, false, false, false));
        keybindingManager.setKeybinding(KeyCommand.OUTDENT, new KeyStroke(KeyEvent.KEYCODE_TAB, false, false, true, false));
        keybindingManager.setKeybinding(KeyCommand.SAVE_ALL, new KeyStroke(KeyEvent.KEYCODE_ESCAPE, false, false, false, false));

        editor.getContent().loadText("");
        editor.setSelection(0);
        editor.insertSnippet("call(${1:first}, ${2:second})$0");
        ShadowLooper.idleMainLooper();

        assertTrue("SnippetSession must be active after snippet insertion", editor.isSnippetSessionActive());
        assertEquals("first", editor.getSelectedText());

        KeyEvent tabEvent = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB);
        KeyEvent shiftTabEvent = new KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB, 0, KeyEvent.META_SHIFT_ON);
        KeyEvent escEvent = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE);

        assertNull(keybindingManager.findCommand(tabEvent, KeyCommand.Scope.EDITOR, editor));
        assertNull(keybindingManager.findCommand(shiftTabEvent, KeyCommand.Scope.EDITOR, editor));
        assertNull(keybindingManager.findCommand(escEvent, KeyCommand.Scope.GLOBAL, editor));

        // Tab jumps forward to $2 instead of indenting
        assertTrue(editor.onKeyDown(KeyEvent.KEYCODE_TAB, tabEvent));
        assertEquals("second", editor.getSelectedText());
        assertEquals("call(first, second)", editor.getTextAsString());

        // Shift+Tab retreats back to $1 instead of outdenting
        assertTrue(editor.onKeyDown(KeyEvent.KEYCODE_TAB, shiftTabEvent));
        assertEquals("first", editor.getSelectedText());

        // Escape cancels snippet session instead of dispatching SAVE_ALL
        assertTrue(editor.onKeyDown(KeyEvent.KEYCODE_ESCAPE, escEvent));
        assertFalse(editor.isSnippetSessionActive());
        assertEquals("call(first, second)", editor.getTextAsString());
    }

    @Test
    public void testReconfigureFromSettings_syncsGutterMetricsWordWrapAndPopups() {
        String wrappedSource = "\talpha beta gamma delta epsilon zeta eta theta iota kappa lambda mu";
        editor.getContent().loadText(wrappedSource);
        editor.setSelection(40);

        AppSettings smallSettings = new AppSettings();
        smallSettings.fontSize = 11;
        smallSettings.tabSize = 2;
        smallSettings.wordWrap = true;
        smallSettings.showLineNumbers = true;

        editorLayout.reconfigureFromSettings(smallSettings);
        layoutEditorAt(240, 420);

        LineNumberView gutter = editorLayout.getLineNumberView();
        assertEquals(editor.getEditorLineHeight(), gutter.getLineHeightPx());
        assertEquals(editor.getTextSizePx(), gutter.getTextSizePx(), 0.01f);
        assertEquals(editor.getTypeface(), gutter.getTypeface());

        int initialRows = editor.getTotalVisualRowsForTest();
        float initialCharWidth = editor.getCharWidth();
        int initialLineHeight = editor.getEditorLineHeight();

        // 1. AutoCompletePopup reposition on font change
        List<CompletionItem> items = Collections.singletonList(
                new CompletionItem("delta", "delta", "ident", CompletionItem.Type.KEYWORD, 0));
        editor.showLspCompletions(items);
        AutoCompletePopup acPopup = editor.getAutoCompletePopupForTest();
        assertTrue(editor.isAutoCompletePopupShowing());
        int acYBefore = acPopup.getLastPopupY();

        AppSettings largeSettings = new AppSettings(smallSettings);
        largeSettings.fontSize = 22;
        largeSettings.tabSize = 8;

        editorLayout.reconfigureFromSettings(largeSettings);

        assertTrue("Char width should increase with larger fontSize", editor.getCharWidth() > initialCharWidth);
        assertTrue("Space width should increase with larger fontSize", editor.getSpaceWidth() > 0f);
        assertTrue("Line height should increase with larger fontSize", editor.getEditorLineHeight() > initialLineHeight);
        assertEquals("LineNumberView height must match CodeEditText", editor.getEditorLineHeight(), gutter.getLineHeightPx());
        assertEquals("LineNumberView textSize must match CodeEditText", editor.getTextSizePx(), gutter.getTextSizePx(), 0.01f);
        assertEquals("LineNumberView typeface must match CodeEditText", editor.getTypeface(), gutter.getTypeface());
        assertTrue("WordWrap visual rows must expand after fontSize + tabSize increase",
                editor.getTotalVisualRowsForTest() > initialRows);
        assertNotNull("WordWrap break offsets must be populated", editor.getLineWrapBreaksForTest(0));
        assertTrue("AutoCompletePopup must remain open and update screen Y after font increase",
                editor.isAutoCompletePopupShowing() && acPopup.getLastPopupY() != acYBefore);
        editor.dismissAutoCompletePopup();

        // 2. SignatureHintPopup reposition on font change
        editorLayout.reconfigureFromSettings(smallSettings);
        LspSignatureHelp.LspSignatureInformation sigInfo = new LspSignatureHelp.LspSignatureInformation(
                "call(arg1, arg2)", "docs",
                Collections.singletonList(new LspSignatureHelp.LspParameterInformation("arg1", "param")));
        editor.showSignatureHint(new LspSignatureHelp(Collections.singletonList(sigInfo), 0, 0));
        assertTrue(editor.isSignatureHintVisible());
        SignatureHintPopup sigPopup = editor.getSignatureHintPopupForTest();
        int sigYBefore = sigPopup.getDelegate().getLastPopupY();

        editorLayout.reconfigureFromSettings(largeSettings);
        assertTrue("SignatureHintPopup must recalculate position after font resize",
                editor.isSignatureHintVisible() && sigPopup.getDelegate().getLastPopupY() != sigYBefore);
        editor.dismissSignatureHint();

        // 3. HoverDocPopup reposition on font change
        editorLayout.reconfigureFromSettings(smallSettings);
        editor.showHoverDoc(new HoverInfo("Hover documentation content"));
        assertTrue(editor.isHoverDocVisible());
        HoverDocPopup hoverPopup = editor.getHoverDocPopupForTest();
        int hoverYBefore = hoverPopup.getDelegate().getLastPopupY();

        editorLayout.reconfigureFromSettings(largeSettings);
        assertTrue("HoverDocPopup must recalculate position after font resize",
                editor.isHoverDocVisible() && hoverPopup.getDelegate().getLastPopupY() != hoverYBefore);
        editor.dismissHoverDoc();
    }

    @Test
    public void testSettingsRepository_notifiesListenersImmediatelyAndDebouncesDiskWrites400ms() throws Exception {
        File extFile = SettingsJsonSerializer.getExternalSettingsFile(context);
        if (extFile.exists()) {
            //noinspection ResultOfMethodCallIgnored
            extFile.delete();
        }

        SettingsRepository repo = new SettingsRepository(context);
        List<Integer> observedFontSizes = new ArrayList<>();
        SettingsRepository.OnSettingsChangedListener listener = s -> observedFontSizes.add(s.fontSize);
        repo.addListener(listener);

        try {
            int[] sliderTicks = new int[]{14, 16, 18, 22};
            for (int tick : sliderTicks) {
                AppSettings s = new AppSettings();
                s.fontSize = tick;
                repo.saveSettings(s);
            }

            // Listeners and in-memory load reflect every change immediately before 400ms elapses
            assertEquals(Arrays.asList(14, 16, 18, 22), observedFontSizes);
            assertEquals(22, repo.loadSettings().fontSize);
            assertTrue("Disk write must remain pending during 400ms debounce window", repo.hasPendingDiskWrite());

            // Advance 250ms (< 400ms): disk write still must NOT have flushed
            ShadowLooper.idleMainLooper(250, TimeUnit.MILLISECONDS);
            assertTrue("Disk write must still be pending before 400ms elapses", repo.hasPendingDiskWrite());
            assertFalse("settings.json should not have been written before 400ms debounce window expires",
                    extFile.exists() && extFile.length() > 0);

            // Advance remaining 200ms (>= 400ms) and let I/O executor complete persistence
            ShadowLooper.idleMainLooper(200, TimeUnit.MILLISECONDS);
            long deadline = System.currentTimeMillis() + 3000L;
            while (repo.hasPendingDiskWrite() && System.currentTimeMillis() < deadline) {
                Thread.sleep(15);
            }

            assertFalse("Pending disk write should be cleared after debounce flush completes", repo.hasPendingDiskWrite());
            assertTrue("settings.json should exist on disk after debounce", extFile.exists());

            String jsonText = new String(Files.readAllBytes(extFile.toPath()), StandardCharsets.UTF_8);
            JSONObject root = new JSONObject(jsonText);
            assertEquals("Only final coalesced fontSize (22) should be written to settings.json",
                    22, root.getJSONObject("editor").getInt("fontSize"));
        } finally {
            repo.removeListener(listener);
            repo.flushPendingSavesSync();
        }
    }
}

