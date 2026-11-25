package com.cocode.vcode.ide.core.keybinding;

/**
 * Modal editor state contract queried by {@link KeybindingManager} before dispatching
 * shortcuts so active completion popups, snippet tabstops, or floating overlays keep
 * priority over unmodified navigation and dismissal keys.
 */
public interface ModalKeyTarget {

    boolean isAutoCompletePopupShowing();

    boolean isSnippetSessionActive();

    boolean isAnyFloatingPopupShowing();
}
