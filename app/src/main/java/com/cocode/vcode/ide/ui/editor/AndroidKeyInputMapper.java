package com.cocode.vcode.ide.ui.editor;

import android.view.KeyEvent;

import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.keybinding.KeyInput;
import com.cocode.vcode.ide.core.keybinding.KeyStroke;

/**
 * Translates Android {@link KeyEvent} instances into platform-neutral {@link KeyInput}
 * and {@link KeyStroke} values at the UI boundary.
 */
public final class AndroidKeyInputMapper {

    private AndroidKeyInputMapper() {
    }

    @Nullable
    public static KeyInput fromKeyEvent(@Nullable KeyEvent event) {
        if (event == null) {
            return null;
        }
        boolean rightAlt = (event.getMetaState() & KeyEvent.META_ALT_RIGHT_ON) != 0;
        return new KeyInput(
                event.getKeyCode(),
                event.getAction() == KeyEvent.ACTION_DOWN,
                event.isCtrlPressed(),
                event.isAltPressed(),
                event.isShiftPressed(),
                event.isMetaPressed(),
                rightAlt,
                event.getUnicodeChar()
        );
    }

    @Nullable
    public static KeyStroke toKeyStroke(@Nullable KeyEvent event) {
        return KeyStroke.fromKeyInput(fromKeyEvent(event));
    }
}
