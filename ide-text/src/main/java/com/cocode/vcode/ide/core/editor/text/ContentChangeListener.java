package com.cocode.vcode.ide.core.editor.text;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;

/**
 * Observer interface for structural changes to a {@link Content} document.
 *
 * <p>This replaces Android's {@code TextWatcher} as the change-notification contract for the
 * new line-based text model. Subsystems that need to react to edits — the syntax-highlight
 * analyzer, bracket matcher, autocomplete engine, and the {@code TextWatcher} compatibility shim
 * in {@code CodeEditText} — register here rather than on an {@code Editable}.
 *
 * <p>Callbacks are <strong>always delivered on the thread that performed the mutation</strong>.
 * In practice that is the main thread (the UI thread is the only writer). Listeners must
 * not perform I/O or heavy computation inline; dispatch to a background executor instead.
 *
 * <p>A future snippet system that needs to hook into the mutation stream would register here —
 * the interface is intentionally general and requires no breaking changes to support that.
 */
public interface ContentChangeListener {

    /**
     * Called after text has been inserted into the document.
     *
     * @param line     Zero-indexed line at which the insertion begins.
     * @param column   Zero-indexed column at which the insertion begins.
     * @param inserted The exact character sequence that was inserted. May contain {@code '\n'}.
     */
    void onInsert(int line, int column, CharSequence inserted);

    /**
     * Called after a range of text has been deleted from the document.
     *
     * @param startLine   Zero-indexed line where the deleted range began.
     * @param startColumn Zero-indexed column where the deleted range began.
     * @param endLine     Zero-indexed line where the deleted range ended (inclusive of that line's
     *                    characters up to {@code endColumn}).
     * @param endColumn   Zero-indexed column just past the last deleted character on {@code endLine}.
     */
    void onDelete(int startLine, int startColumn, int endLine, int endColumn);

    /**
     * Called after a range of text has been deleted from the document, including the total
     * deleted character count. Defaults to invoking {@link #onDelete(int, int, int, int)}.
     *
     * @param startLine     Zero-indexed line where the deleted range began.
     * @param startColumn   Zero-indexed column where the deleted range began.
     * @param endLine       Zero-indexed line where the deleted range ended.
     * @param endColumn     Zero-indexed column just past the last deleted character on {@code endLine}.
     * @param deletedLength Exact count of characters deleted across the entire range.
     */
    default void onDelete(int startLine, int startColumn, int endLine, int endColumn, int deletedLength) {
        onDelete(startLine, startColumn, endLine, endColumn);
    }

    /**
     * Called after text in {@code [startLine, startColumn) .. [endLine, endColumn)} has been
     * atomically replaced with {@code inserted}. Defaults to invoking {@link #onDelete} followed
     * by {@link #onInsert} when {@code inserted} is non-empty so listeners that do not distinguish
     * single-step replacements from discrete mutations keep identical semantics.
     */
    default void onReplace(int startLine, int startColumn,
                           int endLine, int endColumn,
                           int deletedLength, CharSequence inserted) {
        onDelete(startLine, startColumn, endLine, endColumn, deletedLength);
        if (inserted != null && inserted.length() > 0) {
            onInsert(startLine, startColumn, inserted);
        }
    }

    /**
     * Optional notification carrying UTF-8 byte edit metadata and monotonic document version
     * transition immediately after an incremental mutation finishes.
     */
    default void onUtf8Edit(long fromVersion, long toVersion,
                            int startByte, int oldEndByte, int newEndByte,
                            int startRow, int startColByte,
                            int oldEndRow, int oldEndColByte,
                            int newEndRow, int newEndColByte) {
    }

    /**
     * Delivers the immutable {@link TextTransaction} (including {@link EditOrigin}, pre/post
     * coordinates, cursor snapshots, and UTF-8 delta) immediately after a mutation completes.
     */
    default void onTransaction(@NonNull TextTransaction transaction) {
    }
}
