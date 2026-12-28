package com.cocode.vcode.ide.core.keybinding;

import com.cocode.vcode.ide.core.platform.IdeStringProvider;
import com.cocode.vcode.ide.core.platform.StoragePaths;
import java.io.File;
import java.nio.file.Files;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class KeybindingHardeningTest {

    private File tempDir;
    private KeybindingManager manager;

    @Before
    public void setUp() throws Exception {
        tempDir = Files.createTempDirectory("vcode-kb-hardening").toFile();
        KeybindingManager.resetInstanceForTest();
        manager = new KeybindingManager(StoragePaths.forRootDir(tempDir), IdeStringProvider.fallback());
        KeybindingManager.installInstance(manager);
        manager.resetToDefaults();
    }

    @After
    public void tearDown() {
        KeybindingManager.resetInstanceForTest();
        if (tempDir != null && tempDir.exists()) {
            File[] files = tempDir.listFiles();
            if (files != null) {
                for (File f : files) {
                    f.delete();
                }
            }
            tempDir.delete();
        }
    }

    @Test
    public void altGrPrintableInput_neverTriggersShortcuts() {
        // Bind a shortcut to Ctrl+Alt+7 to simulate international AltGr collision with '{'.
        manager.setKeybinding(KeyCommand.SAVE_ALL, KeyStroke.fromString("Ctrl+Alt+7"));

        KeyInput altGrBrace = new KeyInput(KeyInput.KEYCODE_0 + 7, true, true, true, false, false, true, '{');
        assertTrue(altGrBrace.isAltGrPrintable());
        assertNull(manager.findCommand(altGrBrace, KeyCommand.Scope.GLOBAL));
        assertNull(manager.findCommand(altGrBrace, KeyCommand.Scope.EDITOR));

        // RightAlt+Q -> '@' on German layouts must also pass through as text.
        manager.setKeybinding(KeyCommand.OPEN_SETTINGS, KeyStroke.fromString("Alt+Q"));
        KeyInput rightAltAt = new KeyInput(KeyStroke.parseKeyCode("Q"), true, false, true, false, false, true, '@');
        assertTrue(rightAltAt.isAltGrPrintable());
        assertNull(manager.findCommand(rightAltAt, KeyCommand.Scope.GLOBAL));

        // Non-printable Ctrl+Alt+7 (unicodeChar == 0) still resolves the shortcut.
        KeyInput chordOnly = new KeyInput(KeyInput.KEYCODE_0 + 7, true, true, true, false, false, false, 0);
        assertEquals(KeyCommand.SAVE_ALL, manager.findCommand(chordOnly, KeyCommand.Scope.GLOBAL));
    }

    @Test
    public void ctrlShiftZ_defaultsToRedoButYieldsWhenUnboundOrReboundInKeybindingsJson() {
        KeyInput ctrlShiftZ = new KeyInput(KeyInput.KEYCODE_Z, true, true, false, true, false);

        // Untouched default REDO resolves Ctrl+Shift+Z via secondary default alias.
        assertEquals(KeyCommand.REDO, manager.findCommand(ctrlShiftZ, KeyCommand.Scope.EDITOR));

        // Explicit user unbind of REDO disables the default secondary alias.
        assertTrue(manager.parseJsonAndApply("[{\"command\":\"editor.action.redo\",\"key\":\"\"}]"));
        assertNull(manager.getKeyStroke(KeyCommand.REDO));
        assertNull(manager.findCommand(ctrlShiftZ, KeyCommand.Scope.EDITOR));

        // Reset and explicitly rebind Ctrl+Shift+Z to another command: user command wins.
        manager.resetToDefaults();
        assertTrue(manager.parseJsonAndApply("[{\"command\":\"editor.action.find\",\"key\":\"Ctrl+Shift+Z\"}]"));
        assertEquals(KeyCommand.FIND, manager.findCommand(ctrlShiftZ, KeyCommand.Scope.GLOBAL));
        assertEquals(KeyCommand.FIND, manager.findCommand(ctrlShiftZ, KeyCommand.Scope.EDITOR));
    }

    @Test
    public void findNextAndFindPrev_defaultToF3AndShiftF3AndSupportUserRebinding() {
        KeyStroke f3 = KeyStroke.fromString("F3");
        KeyStroke shiftF3 = KeyStroke.fromString("Shift+F3");
        assertEquals(f3, manager.getKeyStroke(KeyCommand.FIND_NEXT));
        assertEquals(shiftF3, manager.getKeyStroke(KeyCommand.FIND_PREV));

        KeyInput f3Input = new KeyInput(KeyStroke.parseKeyCode("F3"), true, false, false, false, false);
        KeyInput shiftF3Input = new KeyInput(KeyStroke.parseKeyCode("F3"), true, false, false, true, false);
        assertEquals(KeyCommand.FIND_NEXT, manager.findCommand(f3Input, KeyCommand.Scope.GLOBAL));
        assertEquals(KeyCommand.FIND_PREV, manager.findCommand(shiftF3Input, KeyCommand.Scope.GLOBAL));

        // User can rebind FIND_NEXT and unbind FIND_PREV via JSON.
        assertTrue(manager.parseJsonAndApply(
                "[{\"command\":\"editor.action.findNext\",\"key\":\"F4\"}," +
                        "{\"command\":\"editor.action.findPrev\",\"key\":\"none\"}]"));
        assertNull(manager.findCommand(f3Input, KeyCommand.Scope.GLOBAL));
        assertNull(manager.findCommand(shiftF3Input, KeyCommand.Scope.GLOBAL));
        KeyInput f4Input = new KeyInput(KeyStroke.parseKeyCode("F4"), true, false, false, false, false);
        assertEquals(KeyCommand.FIND_NEXT, manager.findCommand(f4Input, KeyCommand.Scope.GLOBAL));
    }
}
