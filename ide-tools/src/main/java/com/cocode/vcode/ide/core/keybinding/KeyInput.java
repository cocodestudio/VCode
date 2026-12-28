package com.cocode.vcode.ide.core.keybinding;

/**
 * Platform-neutral immutable representation of a hardware key event.
 * Keycode integer values mirror Android's {@code KeyEvent.KEYCODE_*} constants so UI
 * boundaries can forward key codes without translation tables.
 */
public final class KeyInput {

    public static final int KEYCODE_UNKNOWN = 0;
    public static final int KEYCODE_BACK = 4;
    public static final int KEYCODE_0 = 7;
    public static final int KEYCODE_DPAD_UP = 19;
    public static final int KEYCODE_DPAD_DOWN = 20;
    public static final int KEYCODE_DPAD_LEFT = 21;
    public static final int KEYCODE_DPAD_RIGHT = 22;
    public static final int KEYCODE_A = 29;
    public static final int KEYCODE_Z = 54;
    public static final int KEYCODE_COMMA = 55;
    public static final int KEYCODE_PERIOD = 56;
    public static final int KEYCODE_ALT_LEFT = 57;
    public static final int KEYCODE_ALT_RIGHT = 58;
    public static final int KEYCODE_SHIFT_LEFT = 59;
    public static final int KEYCODE_SHIFT_RIGHT = 60;
    public static final int KEYCODE_TAB = 61;
    public static final int KEYCODE_SPACE = 62;
    public static final int KEYCODE_ENTER = 66;
    public static final int KEYCODE_DEL = 67;
    public static final int KEYCODE_GRAVE = 68;
    public static final int KEYCODE_MINUS = 69;
    public static final int KEYCODE_EQUALS = 70;
    public static final int KEYCODE_LEFT_BRACKET = 71;
    public static final int KEYCODE_RIGHT_BRACKET = 72;
    public static final int KEYCODE_BACKSLASH = 73;
    public static final int KEYCODE_SEMICOLON = 74;
    public static final int KEYCODE_APOSTROPHE = 75;
    public static final int KEYCODE_SLASH = 76;
    public static final int KEYCODE_PAGE_UP = 92;
    public static final int KEYCODE_PAGE_DOWN = 93;
    public static final int KEYCODE_ESCAPE = 111;
    public static final int KEYCODE_FORWARD_DEL = 112;
    public static final int KEYCODE_CTRL_LEFT = 113;
    public static final int KEYCODE_CTRL_RIGHT = 114;
    public static final int KEYCODE_META_LEFT = 117;
    public static final int KEYCODE_META_RIGHT = 118;
    public static final int KEYCODE_MOVE_HOME = 122;
    public static final int KEYCODE_MOVE_END = 123;
    public static final int KEYCODE_F1 = 131;
    public static final int KEYCODE_F12 = 142;
    public static final int KEYCODE_NUMPAD_ENTER = 160;

    public final int keyCode;
    public final boolean actionDown;
    public final boolean ctrl;
    public final boolean alt;
    public final boolean shift;
    public final boolean meta;
    public final boolean rightAlt;
    public final int unicodeChar;

    public KeyInput(int keyCode, boolean ctrl, boolean alt, boolean shift, boolean meta) {
        this(keyCode, true, ctrl, alt, shift, meta, false, 0);
    }

    public KeyInput(int keyCode, boolean actionDown, boolean ctrl, boolean alt, boolean shift, boolean meta) {
        this(keyCode, actionDown, ctrl, alt, shift, meta, false, 0);
    }

    public KeyInput(int keyCode,
                    boolean actionDown,
                    boolean ctrl,
                    boolean alt,
                    boolean shift,
                    boolean meta,
                    boolean rightAlt,
                    int unicodeChar) {
        this.keyCode = keyCode;
        this.actionDown = actionDown;
        this.ctrl = ctrl;
        this.alt = alt;
        this.shift = shift;
        this.meta = meta;
        this.rightAlt = rightAlt;
        this.unicodeChar = unicodeChar;
    }

    /**
     * Returns true when this event represents an AltGr printable character (e.g. {@code '{'},
     * {@code '}'}, {@code '@'}, {@code '\\'} on international keyboards) so shortcut resolution
     * never hijacks text entry.
     */
    public boolean isAltGrPrintable() {
        return ((ctrl && alt) || rightAlt)
                && unicodeChar != 0
                && !Character.isISOControl(unicodeChar);
    }
}
