package com.cocode.vcode.ide.core.editor.text;

/**
 * Classifies why a {@link TextTransaction} mutated a {@link Content} buffer so downstream
 * subsystems (undo history, autocomplete, diagnostics, external sync) can inspect intent
 * directly instead of relying on mutable boolean flags.
 */
public enum EditOrigin {
    USER_TYPING,
    IME_COMPOSE,
    COMPLETION,
    SNIPPET,
    AUTO_CLOSE,
    FORMAT,
    UNDO_REDO,
    EXTERNAL_RELOAD,
    EXTERNAL_DELETE,
    PROGRAMMATIC
}
