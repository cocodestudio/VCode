package com.cocode.vcode.ide.ui.editor;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.view.KeyEvent;
import android.view.View;

import com.cocode.vcode.ide.core.keybinding.KeyCommand;
import com.cocode.vcode.ide.core.keybinding.KeyStroke;
import com.cocode.vcode.ide.core.keybinding.KeybindingManager;
import com.cocode.vcode.ide.core.lsp.model.Hover;
import com.cocode.vcode.ide.core.lsp.model.SignatureHelp;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.data.model.AppSettings;
import com.cocode.vcode.ide.data.prefs.PreferenceKeys;
import com.cocode.vcode.ide.data.repository.SettingsRepository;
import com.cocode.vcode.ide.data.settings.SettingsJsonSerializer;
import com.cocode.vcode.ide.ui.editor.AndroidKeyInputMapper;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import com.cocode.vcode.ide.core.lsp.model.ParameterInformation;
import com.cocode.vcode.ide.core.lsp.model.SignatureInformation;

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
        keybindingManager = KeybindingManager.getInstance();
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
        File extFile = SettingsJsonSerializer.getExternalSettingsFile(context.getExternalFilesDir(null));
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
                    keybindingManager.findCommand(AndroidKeyInputMapper.fromKeyEvent(ev), KeyCommand.Scope.EDITOR, editor));
            assertNull("Scope.GLOBAL must yield to AutoCompletePopup for keyCode " + keyCode,
                    keybindingManager.findCommand(AndroidKeyInputMapper.fromKeyEvent(ev), KeyCommand.Scope.GLOBAL, editor));
        }

        // Ctrl+Tab remains untouched so tab switching still resolves cleanly
        KeyEvent ctrlTab = new KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB, 0, KeyEvent.META_CTRL_ON);
        assertEquals(KeyCommand.NEXT_TAB, keybindingManager.findCommand(AndroidKeyInputMapper.fromKeyEvent(ctrlTab), KeyCommand.Scope.GLOBAL, editor));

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

        assertNull(keybindingManager.findCommand(AndroidKeyInputMapper.fromKeyEvent(tabEvent), KeyCommand.Scope.EDITOR, editor));
        assertNull(keybindingManager.findCommand(AndroidKeyInputMapper.fromKeyEvent(shiftTabEvent), KeyCommand.Scope.EDITOR, editor));
        assertNull(keybindingManager.findCommand(AndroidKeyInputMapper.fromKeyEvent(escEvent), KeyCommand.Scope.GLOBAL, editor));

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
        layoutEditorAt(240, 420);
        ShadowLooper.idleMainLooper();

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
        layoutEditorAt(240, 420);
        ShadowLooper.idleMainLooper();
        SignatureInformation sigInfo = new SignatureInformation(
                "call(arg1, arg2)", "docs",
                Collections.singletonList(new ParameterInformation("arg1", "param")));
        editor.showSignatureHint(new SignatureHelp(Collections.singletonList(sigInfo), 0, 0));
        assertTrue(editor.isSignatureHintVisible());
        SignatureHintPopup sigPopup = editor.getSignatureHintPopupForTest();
        int sigYBefore = sigPopup.getDelegate().getLastPopupY();

        editorLayout.reconfigureFromSettings(largeSettings);
        layoutEditorAt(240, 420);
        ShadowLooper.idleMainLooper();
        assertTrue("SignatureHintPopup must recalculate position after font resize",
                editor.isSignatureHintVisible() && sigPopup.getDelegate().getLastPopupY() != sigYBefore);
        editor.dismissSignatureHint();

        // 3. HoverDocPopup reposition on font change
        editorLayout.reconfigureFromSettings(smallSettings);
        layoutEditorAt(240, 420);
        ShadowLooper.idleMainLooper();
        editor.showHoverDoc(new Hover("Hover documentation content"));
        assertTrue(editor.isHoverDocVisible());
        HoverDocPopup hoverPopup = editor.getHoverDocPopupForTest();
        int hoverYBefore = hoverPopup.getDelegate().getLastPopupY();

        editorLayout.reconfigureFromSettings(largeSettings);
        layoutEditorAt(240, 420);
        ShadowLooper.idleMainLooper();
        assertTrue("HoverDocPopup must recalculate position after font resize",
                editor.isHoverDocVisible() && hoverPopup.getDelegate().getLastPopupY() != hoverYBefore);
        editor.dismissHoverDoc();
    }

    @Test
    public void testSettingsRepository_notifiesListenersImmediatelyAndDebouncesDiskWrites400ms() throws Exception {
        File extFile = SettingsJsonSerializer.getExternalSettingsFile(context.getExternalFilesDir(null));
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

    @Test
    public void testWordWrapSliderDrag_largeDocumentThrottlesOffscreenWrapToScheduler() throws Exception {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 600; i++) {
            sb.append("long line ").append(i).append(" with several words that need wrapping when word wrap is enabled in the editor layout\n");
        }
        editor.getContent().loadText(sb.toString());
        assertTrue("Document must exceed 500 lines", editor.getContent().lineCount() > 500);

        AppSettings initSettings = new AppSettings();
        initSettings.wordWrap = true;
        initSettings.fontSize = 12;
        initSettings.tabSize = 4;
        editorLayout.reconfigureFromSettings(initSettings);
        layoutEditorAt(300, 500);
        ShadowLooper.idleMainLooper();

        // Simulate slider drag step changing fontSize
        AppSettings dragSettings = new AppSettings(initSettings);
        dragSettings.fontSize = 18;
        editorLayout.reconfigureFromSettings(dragSettings);

        // Synchronous pass must populate the visible window immediately
        assertNotNull("Visible window breaks must be recomputed synchronously", editor.getLineWrapBreaksForTest(0));

        // Advance looper and allow background task on Scheduler CPU pool to finalize offscreen lines
        ShadowLooper.idleMainLooper();
        long deadline = System.currentTimeMillis() + 3000L;
        while (editor.getLineWrapBreaksForTest(590) == null && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
            ShadowLooper.idleMainLooper();
        }

        assertNotNull("Offscreen lines must be wrapped by the background scheduler worker", editor.getLineWrapBreaksForTest(590));
    }

    @Test
    public void testSettingsRepository_mergedProjectSettingsDoNotPolluteGlobalPreferences() throws Exception {
        File projectDir = new File(context.getCacheDir(), "test_proj_" + System.currentTimeMillis());
        assertTrue(projectDir.mkdirs());
        try {
            File projectSettingsFile = new File(projectDir, "project_settings.json");
            JSONObject projectJson = new JSONObject();
            projectJson.put("tabSize", 8);
            projectJson.put("insertSpaces", false);
            Files.write(projectSettingsFile.toPath(), projectJson.toString().getBytes(StandardCharsets.UTF_8));

            SettingsRepository repo = new SettingsRepository(context);
            AppSettings global = repo.loadSettings();
            int originalGlobalTabSize = global.tabSize;
            boolean originalGlobalInsertSpaces = global.insertSpaces;

            // Load merged settings overlay
            AppSettings merged = repo.loadMergedSettings(projectDir);
            assertEquals("Project override tabSize should be 8", 8, merged.tabSize);
            assertFalse("Project override insertSpaces should be false", merged.insertSpaces);
            assertTrue(merged.hasProjectOverride("tabSize"));
            assertTrue(merged.hasProjectOverride("insertSpaces"));

            // Verify global settings remain intact
            assertEquals("Global settings tabSize must not be polluted", originalGlobalTabSize, repo.loadSettings().tabSize);
            assertEquals("Global settings insertSpaces must not be polluted", originalGlobalInsertSpaces, repo.loadSettings().insertSpaces);

            // User edits a global preference (fontSize) while inside project
            merged.fontSize = 26;
            repo.saveSettings(merged);

            // Global preferences should reflect the new fontSize, while retaining global tabSize and insertSpaces
            AppSettings savedGlobal = repo.loadSettings();
            assertEquals(26, savedGlobal.fontSize);
            assertEquals("Global tabSize must NOT be overwritten by project override value", originalGlobalTabSize, savedGlobal.tabSize);
            assertEquals("Global insertSpaces must NOT be overwritten by project override value", originalGlobalInsertSpaces, savedGlobal.insertSpaces);

            repo.flushPendingSavesSync();
            SharedPreferences prefs = context.getSharedPreferences("vcode_settings", Context.MODE_PRIVATE);
            assertEquals(originalGlobalTabSize, prefs.getInt(PreferenceKeys.TAB_SIZE, -1));
            assertEquals(originalGlobalInsertSpaces, prefs.getBoolean(PreferenceKeys.INSERT_SPACES, !originalGlobalInsertSpaces));

            // Test explicit saveProjectSettings
            Map<String, Object> newOverrides = new HashMap<>();
            newOverrides.put("tabSize", 6);
            repo.saveProjectSettings(projectDir, newOverrides);

            AppSettings reloadedMerged = repo.loadMergedSettings(projectDir);
            assertEquals(6, reloadedMerged.tabSize);
            assertEquals(originalGlobalTabSize, repo.loadSettings().tabSize);

            // User explicitly edits tabSize in settings: should update global preference without reverting
            reloadedMerged.tabSize = 3;
            repo.saveSettings(reloadedMerged);
            repo.flushPendingSavesSync();
            assertEquals("Explicit user modification to tabSize must update global preference", 3, repo.loadSettings().tabSize);
        } finally {
            // Clean up test directory
            File[] files = projectDir.listFiles();
            if (files != null) {
                for (File f : files) {
                    f.delete();
                }
            }
            projectDir.delete();
        }
    }

    @Test
    public void testEditorViewModel_globalSettingsBroadcastPreservesProjectOverrides() throws Exception {
        File projectDir = new File(context.getCacheDir(), "vm_proj_" + System.currentTimeMillis());
        assertTrue(projectDir.mkdirs());
        try {
            File projectSettingsFile = new File(projectDir, "project_settings.json");
            JSONObject projectJson = new JSONObject();
            projectJson.put("tabSize", 8);
            projectJson.put("wordWrap", true);
            Files.write(projectSettingsFile.toPath(), projectJson.toString().getBytes(StandardCharsets.UTF_8));

            SettingsRepository repo = new SettingsRepository(context);
            EditorViewModel viewModel = new EditorViewModel(
                    context,
                    new com.cocode.vcode.ide.data.repository.FileRepository(),
                    new com.cocode.vcode.ide.data.repository.ProjectStateRepository(),
                    repo,
                    new com.cocode.vcode.ide.data.repository.ProjectRepository(context)
            );
            viewModel.loadProject(projectDir);
            ShadowLooper.idleMainLooper();
            Thread.sleep(50);
            ShadowLooper.idleMainLooper();

            // User adjusts global fontSize slider
            AppSettings globalUpdate = new AppSettings(repo.loadSettings());
            globalUpdate.fontSize = 22;
            repo.saveSettings(globalUpdate);

            ShadowLooper.idleMainLooper();
            AppSettings vmSettings = viewModel.getSettingsLiveData().getValue();
            assertNotNull(vmSettings);
            assertEquals("Global fontSize update must be received", 22, vmSettings.fontSize);
            assertEquals("Project tabSize override must be preserved on global broadcasts", 8, vmSettings.tabSize);
            assertTrue("Project wordWrap override must be preserved on global broadcasts", vmSettings.wordWrap);
        } finally {
            File[] files = projectDir.listFiles();
            if (files != null) {
                for (File f : files) {
                    f.delete();
                }
            }
            projectDir.delete();
        }
    }

    @Test
    public void testSettingsRepository_monotonicDiskPersistPreventsOutOrOrderClobber() throws Exception {
        SettingsRepository repo = new SettingsRepository(context);
        AppSettings s1 = new AppSettings(repo.loadSettings());
        s1.fontSize = 20;
        repo.saveSettings(s1);

        AppSettings s2 = new AppSettings(s1);
        s2.fontSize = 28;
        repo.saveSettings(s2);

        // Concurrently flush while debounce write is queued
        repo.flushPendingSavesSync();

        AppSettings loaded = repo.loadSettings();
        assertEquals(28, loaded.fontSize);
    }

    @Test
    public void testNumpadEnterCommitsCompletionAndEscapeDismissesFloatingPopups() {
        List<CompletionItem> items = Arrays.asList(
                new CompletionItem("console", "console", "global", CompletionItem.Type.KEYWORD, 0),
                new CompletionItem("const", "const", "keyword", CompletionItem.Type.KEYWORD, 1)
        );
        editor.getContent().loadText("con");
        editor.setSelection(3);
        editor.showLspCompletions(items);
        assertTrue(editor.isAutoCompletePopupShowing());

        KeyEvent numpadEnter = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_NUMPAD_ENTER);
        assertTrue("Modal gate must intercept KEYCODE_NUMPAD_ENTER for autocomplete",
                keybindingManager.isModalIntercepted(AndroidKeyInputMapper.fromKeyEvent(numpadEnter), editor));
        assertTrue(editor.onKeyDown(KeyEvent.KEYCODE_NUMPAD_ENTER, numpadEnter));
        ShadowLooper.idleMainLooper();
        assertFalse("AutoCompletePopup must be dismissed after accepting suggestion via NUMPAD_ENTER",
                editor.isAutoCompletePopupShowing());
        assertEquals("console", editor.getTextAsString());

        // Test floating hover doc escape dismissal
        editor.showHoverDoc(new Hover("Floating documentation text"));
        assertTrue(editor.isHoverDocVisible());
        assertTrue(editor.isAnyFloatingPopupShowing());

        KeyEvent escEvent = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE);
        assertTrue("Modal gate must intercept plain Escape for active floating popups",
                keybindingManager.isModalIntercepted(AndroidKeyInputMapper.fromKeyEvent(escEvent), editor));
        assertTrue(editor.onKeyDown(KeyEvent.KEYCODE_ESCAPE, escEvent));
        assertFalse(editor.isHoverDocVisible());
        assertFalse(editor.isAnyFloatingPopupShowing());
    }

    @Test
    public void testBackgroundWordWrap_preservesScrollAnchorOnLargeDocument() throws Exception {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 600; i++) {
            sb.append("line ").append(i).append(" with content that should wrap nicely when word wrap is enabled in the editor\n");
        }
        editor.getContent().loadText(sb.toString());
        AppSettings settings = new AppSettings();
        settings.wordWrap = true;
        settings.fontSize = 14;
        editorLayout.reconfigureFromSettings(settings);
        layoutEditorAt(300, 500);
        ShadowLooper.idleMainLooper();

        // Scroll down to line 200
        int targetLine = 200;
        int targetScrollY = editor.visualRowOf(targetLine) * editor.getLineHeightPx();
        editor.scrollTo(0, targetScrollY);
        assertEquals(targetScrollY, editor.getScrollY());

        // Reconfigure fontSize to trigger throttled viewport wrap
        AppSettings dragSettings = new AppSettings(settings);
        dragSettings.fontSize = 20;
        editorLayout.reconfigureFromSettings(dragSettings);

        // Wait for background worker to complete
        ShadowLooper.idleMainLooper();
        long deadline = System.currentTimeMillis() + 10000L;
        while (editor.getLineWrapBreaksForTest(590) == null && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
            ShadowLooper.idleMainLooper();
        }

        ShadowLooper.idleMainLooper();
        // Viewport should maintain anchoring near targetLine
        int visualRow = editor.getLineHeightPx() > 0 ? editor.getScrollY() / editor.getLineHeightPx() : 0;
        int anchoredLine = editor.visualRowToLogicalLine(visualRow);
        assertEquals("Scroll anchoring must keep the visible line stable after offscreen wrap merges", targetLine, anchoredLine);
    }
}

