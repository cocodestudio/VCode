package com.cocode.vcode.ide.core.keybinding;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import java.util.Locale;
import java.util.Objects;

/**
 * Immutable value object representing a physical key combination (modifiers + key code).
 * Supports both PC (Ctrl) and Mac (Cmd/Meta) seamlessly.
 */
public final class KeyStroke {

    public final int keyCode;
    public final boolean ctrl;
    public final boolean alt;
    public final boolean shift;
    public final boolean meta;

    public KeyStroke(int keyCode, boolean ctrl, boolean alt, boolean shift, boolean meta) {
        this.keyCode = keyCode;
        // Normalize: if either ctrl or meta is pressed, mark ctrl as true for uniform comparison
        this.ctrl = ctrl || meta;
        this.alt = alt;
        this.shift = shift;
        this.meta = false; // normalized into ctrl
    }

    /**
     * Checks if this KeyStroke matches an incoming platform-neutral KeyInput.
     */
    public boolean matches(@Nullable KeyInput input) {
        if (input == null || !input.actionDown) {
            return false;
        }
        if (input.keyCode != this.keyCode) {
            return false;
        }

        boolean eventCtrlOrMeta = input.ctrl || input.meta;
        if (this.ctrl != eventCtrlOrMeta) {
            return false;
        }
        if (this.alt != input.alt) {
            return false;
        }
        if (this.shift != input.shift) {
            return false;
        }

        return true;
    }

    /**
     * Constructs a KeyStroke directly from a platform-neutral KeyInput.
     * Returns null if the input represents only a modifier key (Shift, Ctrl, Alt, Meta).
     */
    @Nullable
    public static KeyStroke fromKeyInput(@Nullable KeyInput input) {
        if (input == null) return null;
        int code = input.keyCode;
        if (isModifierKeyCode(code) || code == KeyInput.KEYCODE_BACK) return null;

        boolean ctrl = input.ctrl || input.meta;
        boolean alt = input.alt;
        boolean shift = input.shift;

        return new KeyStroke(code, ctrl, alt, shift, false);
    }

    /**
     * Parses a key specification string such as "Ctrl+Shift+P", "Alt+Up", "F5", "Ctrl+,".
     */
    @Nullable
    public static KeyStroke fromString(@Nullable String spec) {
        if (spec == null || spec.trim().isEmpty()) {
            return null;
        }
        spec = spec.trim();

        boolean ctrl = false;
        boolean alt = false;
        boolean shift = false;
        boolean meta = false;

        String keyPart;
        // Handle cases like "Ctrl++" or "Ctrl+="
        if (spec.endsWith("++")) {
            keyPart = "+";
            spec = spec.substring(0, spec.length() - 2);
        } else {
            int lastPlus = spec.lastIndexOf('+');
            if (lastPlus >= 0 && lastPlus < spec.length() - 1) {
                keyPart = spec.substring(lastPlus + 1).trim();
                spec = spec.substring(0, lastPlus);
            } else {
                keyPart = spec;
                spec = "";
            }
        }

        if (!spec.isEmpty()) {
            String[] modifiers = spec.split("\\+");
            for (String mod : modifiers) {
                String m = mod.trim().toLowerCase(Locale.US);
                switch (m) {
                    case "ctrl":
                    case "control":
                        ctrl = true;
                        break;
                    case "alt":
                    case "option":
                        alt = true;
                        break;
                    case "shift":
                        shift = true;
                        break;
                    case "meta":
                    case "cmd":
                    case "command":
                        meta = true;
                        break;
                }
            }
        }

        int keyCode = parseKeyCode(keyPart);
        if (keyCode == KeyInput.KEYCODE_UNKNOWN) {
            return null;
        }

        return new KeyStroke(keyCode, ctrl, alt, shift, meta);
    }

    /**
     * Formats this KeyStroke into a compact specification string (e.g. "Ctrl+Shift+P").
     */
    @NonNull
    public String toSpecString() {
        StringBuilder sb = new StringBuilder();
        if (ctrl) sb.append("Ctrl+");
        if (alt) sb.append("Alt+");
        if (shift) sb.append("Shift+");
        sb.append(keyCodeToString(keyCode));
        return sb.toString();
    }

    /**
     * Formats this KeyStroke for user-facing UI badges (e.g. "Ctrl + Shift + P").
     */
    @NonNull
    public String toDisplayString() {
        StringBuilder sb = new StringBuilder();
        if (ctrl) sb.append("Ctrl + ");
        if (alt) sb.append("Alt + ");
        if (shift) sb.append("Shift + ");
        sb.append(keyCodeToString(keyCode));
        return sb.toString();
    }

    /**
     * Returns individual token strings for badge rendering (e.g. ["Ctrl", "Shift", "P"]).
     */
    @NonNull
    public java.util.List<String> toDisplayParts() {
        java.util.List<String> parts = new java.util.ArrayList<>(4);
        if (ctrl) parts.add("Ctrl");
        if (alt) parts.add("Alt");
        if (shift) parts.add("Shift");
        parts.add(keyCodeToString(keyCode));
        return parts;
    }

    public static boolean isModifierKeyCode(int keyCode) {
        return keyCode == KeyInput.KEYCODE_CTRL_LEFT || keyCode == KeyInput.KEYCODE_CTRL_RIGHT
                || keyCode == KeyInput.KEYCODE_SHIFT_LEFT || keyCode == KeyInput.KEYCODE_SHIFT_RIGHT
                || keyCode == KeyInput.KEYCODE_ALT_LEFT || keyCode == KeyInput.KEYCODE_ALT_RIGHT
                || keyCode == KeyInput.KEYCODE_META_LEFT || keyCode == KeyInput.KEYCODE_META_RIGHT;
    }

    public static int parseKeyCode(String key) {
        if (key == null || key.isEmpty()) return KeyInput.KEYCODE_UNKNOWN;
        String upper = key.trim().toUpperCase(Locale.US);

        if (upper.length() == 1) {
            char ch = upper.charAt(0);
            if (ch >= 'A' && ch <= 'Z') {
                return KeyInput.KEYCODE_A + (ch - 'A');
            }
            if (ch >= '0' && ch <= '9') {
                return KeyInput.KEYCODE_0 + (ch - '0');
            }
            switch (ch) {
                case ',': return KeyInput.KEYCODE_COMMA;
                case '.': return KeyInput.KEYCODE_PERIOD;
                case '/': return KeyInput.KEYCODE_SLASH;
                case '\\': return KeyInput.KEYCODE_BACKSLASH;
                case '-':
                case '_': return KeyInput.KEYCODE_MINUS;
                case '=':
                case '+': return KeyInput.KEYCODE_EQUALS;
                case ';': return KeyInput.KEYCODE_SEMICOLON;
                case '\'': return KeyInput.KEYCODE_APOSTROPHE;
                case '`': return KeyInput.KEYCODE_GRAVE;
                case '[': return KeyInput.KEYCODE_LEFT_BRACKET;
                case ']': return KeyInput.KEYCODE_RIGHT_BRACKET;
            }
        }

        switch (upper) {
            case "ENTER":
            case "RETURN":
                return KeyInput.KEYCODE_ENTER;
            case "TAB":
                return KeyInput.KEYCODE_TAB;
            case "SPACE":
            case "SPACEBAR":
                return KeyInput.KEYCODE_SPACE;
            case "BACKSPACE":
                return KeyInput.KEYCODE_DEL;
            case "DELETE":
            case "DEL":
                return KeyInput.KEYCODE_FORWARD_DEL;
            case "ESC":
            case "ESCAPE":
                return KeyInput.KEYCODE_ESCAPE;
            case "HOME":
                return KeyInput.KEYCODE_MOVE_HOME;
            case "END":
                return KeyInput.KEYCODE_MOVE_END;
            case "PAGEUP":
            case "PAGE_UP":
            case "PAGE UP":
                return KeyInput.KEYCODE_PAGE_UP;
            case "PAGEDOWN":
            case "PAGE_DOWN":
            case "PAGE DOWN":
                return KeyInput.KEYCODE_PAGE_DOWN;
            case "UP":
            case "ARROWUP":
                return KeyInput.KEYCODE_DPAD_UP;
            case "DOWN":
            case "ARROWDOWN":
                return KeyInput.KEYCODE_DPAD_DOWN;
            case "LEFT":
            case "ARROWLEFT":
                return KeyInput.KEYCODE_DPAD_LEFT;
            case "RIGHT":
            case "ARROWRIGHT":
                return KeyInput.KEYCODE_DPAD_RIGHT;
            case "F1": return KeyInput.KEYCODE_F1;
            case "F2": return KeyInput.KEYCODE_F1 + 1;
            case "F3": return KeyInput.KEYCODE_F1 + 2;
            case "F4": return KeyInput.KEYCODE_F1 + 3;
            case "F5": return KeyInput.KEYCODE_F1 + 4;
            case "F6": return KeyInput.KEYCODE_F1 + 5;
            case "F7": return KeyInput.KEYCODE_F1 + 6;
            case "F8": return KeyInput.KEYCODE_F1 + 7;
            case "F9": return KeyInput.KEYCODE_F1 + 8;
            case "F10": return KeyInput.KEYCODE_F1 + 9;
            case "F11": return KeyInput.KEYCODE_F1 + 10;
            case "F12": return KeyInput.KEYCODE_F12;
            default:
                return KeyInput.KEYCODE_UNKNOWN;
        }
    }

    @NonNull
    public static String keyCodeToString(int keyCode) {
        if (keyCode >= KeyInput.KEYCODE_A && keyCode <= KeyInput.KEYCODE_Z) {
            return String.valueOf((char) ('A' + (keyCode - KeyInput.KEYCODE_A)));
        }
        if (keyCode >= KeyInput.KEYCODE_0 && keyCode <= KeyInput.KEYCODE_0 + 9) {
            return String.valueOf((char) ('0' + (keyCode - KeyInput.KEYCODE_0)));
        }
        if (keyCode >= KeyInput.KEYCODE_F1 && keyCode <= KeyInput.KEYCODE_F12) {
            return "F" + (1 + (keyCode - KeyInput.KEYCODE_F1));
        }

        switch (keyCode) {
            case KeyInput.KEYCODE_COMMA: return ",";
            case KeyInput.KEYCODE_PERIOD: return ".";
            case KeyInput.KEYCODE_SLASH: return "/";
            case KeyInput.KEYCODE_BACKSLASH: return "\\";
            case KeyInput.KEYCODE_MINUS: return "-";
            case KeyInput.KEYCODE_EQUALS: return "=";
            case KeyInput.KEYCODE_SEMICOLON: return ";";
            case KeyInput.KEYCODE_APOSTROPHE: return "'";
            case KeyInput.KEYCODE_GRAVE: return "`";
            case KeyInput.KEYCODE_LEFT_BRACKET: return "[";
            case KeyInput.KEYCODE_RIGHT_BRACKET: return "]";
            case KeyInput.KEYCODE_ENTER: return "Enter";
            case KeyInput.KEYCODE_TAB: return "Tab";
            case KeyInput.KEYCODE_SPACE: return "Space";
            case KeyInput.KEYCODE_DEL: return "Backspace";
            case KeyInput.KEYCODE_FORWARD_DEL: return "Delete";
            case KeyInput.KEYCODE_ESCAPE: return "Esc";
            case KeyInput.KEYCODE_MOVE_HOME: return "Home";
            case KeyInput.KEYCODE_MOVE_END: return "End";
            case KeyInput.KEYCODE_PAGE_UP: return "PageUp";
            case KeyInput.KEYCODE_PAGE_DOWN: return "PageDown";
            case KeyInput.KEYCODE_DPAD_UP: return "Up";
            case KeyInput.KEYCODE_DPAD_DOWN: return "Down";
            case KeyInput.KEYCODE_DPAD_LEFT: return "Left";
            case KeyInput.KEYCODE_DPAD_RIGHT: return "Right";
            default:
                return "Key_" + keyCode;
        }
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        KeyStroke that = (KeyStroke) o;
        return keyCode == that.keyCode &&
                ctrl == that.ctrl &&
                alt == that.alt &&
                shift == that.shift;
    }

    @Override
    public int hashCode() {
        return Objects.hash(keyCode, ctrl, alt, shift);
    }

    @NonNull
    @Override
    public String toString() {
        return toSpecString();
    }
}
