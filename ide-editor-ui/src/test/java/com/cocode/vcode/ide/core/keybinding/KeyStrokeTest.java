package com.cocode.vcode.ide.core.keybinding;

import android.view.KeyEvent;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30)
public class KeyStrokeTest {

    @Test
    public void testParseSimpleAndModifierCombinations() {
        KeyStroke s1 = KeyStroke.fromString("Ctrl+S");
        assertNotNull(s1);
        assertEquals(KeyEvent.KEYCODE_S, s1.keyCode);
        assertTrue(s1.ctrl);
        assertFalse(s1.alt);
        assertFalse(s1.shift);
        assertEquals("Ctrl+S", s1.toSpecString());
        assertEquals("Ctrl + S", s1.toDisplayString());

        KeyStroke s2 = KeyStroke.fromString("Ctrl+Shift+P");
        assertNotNull(s2);
        assertEquals(KeyEvent.KEYCODE_P, s2.keyCode);
        assertTrue(s2.ctrl);
        assertTrue(s2.shift);
        assertFalse(s2.alt);
        assertEquals("Ctrl+Shift+P", s2.toSpecString());

        KeyStroke s3 = KeyStroke.fromString("Shift+Alt+Down");
        assertNotNull(s3);
        assertEquals(KeyEvent.KEYCODE_DPAD_DOWN, s3.keyCode);
        assertFalse(s3.ctrl);
        assertTrue(s3.shift);
        assertTrue(s3.alt);
        assertEquals("Alt+Shift+Down", s3.toSpecString());

        KeyStroke s4 = KeyStroke.fromString("F5");
        assertNotNull(s4);
        assertEquals(KeyEvent.KEYCODE_F5, s4.keyCode);
        assertFalse(s4.ctrl);
        assertFalse(s4.alt);
        assertFalse(s4.shift);
        assertEquals("F5", s4.toSpecString());

        KeyStroke s5 = KeyStroke.fromString("Ctrl+,");
        assertNotNull(s5);
        assertEquals(KeyEvent.KEYCODE_COMMA, s5.keyCode);
        assertTrue(s5.ctrl);
        assertEquals("Ctrl+,", s5.toSpecString());

        KeyStroke s6 = KeyStroke.fromString("Ctrl++");
        assertNotNull(s6);
        assertEquals(KeyEvent.KEYCODE_EQUALS, s6.keyCode);
        assertTrue(s6.ctrl);

        KeyStroke s7 = KeyStroke.fromString("Cmd+S");
        assertNotNull(s7);
        assertEquals(KeyEvent.KEYCODE_S, s7.keyCode);
        assertTrue(s7.ctrl); // Normalized to ctrl
    }

    @Test
    public void testKeyEventMatching() {
        KeyStroke stroke = KeyStroke.fromString("Ctrl+S");
        assertNotNull(stroke);

        // PC Ctrl+S
        KeyInput pcCtrlS = new KeyInput(KeyEvent.KEYCODE_S, true, false, false, false);
        assertTrue(stroke.matches(pcCtrlS));

        // Mac Cmd+S (meta=true)
        KeyInput macCmdS = new KeyInput(KeyEvent.KEYCODE_S, false, false, false, true);
        assertTrue(stroke.matches(macCmdS));

        // Plain 'S' should not match
        KeyInput plainS = new KeyInput(KeyEvent.KEYCODE_S, false, false, false, false);
        assertFalse(stroke.matches(plainS));

        // Ctrl+Shift+S should not match Ctrl+S
        KeyInput ctrlShiftS = new KeyInput(KeyEvent.KEYCODE_S, true, false, true, false);
        assertFalse(stroke.matches(ctrlShiftS));

        // Action UP should not match
        KeyInput keyUp = new KeyInput(KeyEvent.KEYCODE_S, false, true, false, false, false);
        assertFalse(stroke.matches(keyUp));
    }

    @Test
    public void testFromKeyEvent() {
        // Physical keypress: Ctrl + F
        KeyInput event = new KeyInput(KeyEvent.KEYCODE_F, true, false, false, false);
        KeyStroke stroke = KeyStroke.fromKeyInput(event);
        assertNotNull(stroke);
        assertEquals(KeyEvent.KEYCODE_F, stroke.keyCode);
        assertTrue(stroke.ctrl);
        assertFalse(stroke.shift);

        // Modifier-only keypress should return null
        KeyInput shiftOnly = new KeyInput(KeyEvent.KEYCODE_SHIFT_LEFT, false, false, false, false);
        assertNull(KeyStroke.fromKeyInput(shiftOnly));

        // Back keypress should return null (reserved for navigation)
        KeyInput backEvent = new KeyInput(KeyEvent.KEYCODE_BACK, false, false, false, false);
        assertNull(KeyStroke.fromKeyInput(backEvent));
    }

    @Test
    public void testEqualsAndHashCode() {
        KeyStroke s1 = KeyStroke.fromString("Ctrl+Shift+F");
        KeyStroke s2 = KeyStroke.fromString("Shift+Ctrl+F");
        KeyStroke s3 = KeyStroke.fromString("Ctrl+F");

        assertEquals(s1, s2);
        assertEquals(s1.hashCode(), s2.hashCode());
        assertFalse(s1.equals(s3));
    }

    @Test
    public void testToDisplayParts() {
        KeyStroke stroke = KeyStroke.fromString("Ctrl+Shift+P");
        assertNotNull(stroke);
        java.util.List<String> parts = stroke.toDisplayParts();
        assertEquals(3, parts.size());
        assertEquals("Ctrl", parts.get(0));
        assertEquals("Shift", parts.get(1));
        assertEquals("P", parts.get(2));
    }
}
