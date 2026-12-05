package com.cocode.vcode.ide.core.editor.text;

/**
 * Immutable UTF-8 byte and point delta corresponding to a single incremental {@link Content} edit.
 * Used by incremental parsers (such as Tree-sitter {@code ts_tree_edit}) without forcing a
 * dependency from the text buffer layer onto any concrete parser package.
 */
public class Utf8EditRecord {

    public final long fromVersion;
    public final long toVersion;
    public final int startByte;
    public final int oldEndByte;
    public final int newEndByte;
    public final int startRow;
    public final int startColByte;
    public final int oldEndRow;
    public final int oldEndColByte;
    public final int newEndRow;
    public final int newEndColByte;

    public Utf8EditRecord(long fromVersion, long toVersion,
                          int startByte, int oldEndByte, int newEndByte,
                          int startRow, int startColByte,
                          int oldEndRow, int oldEndColByte,
                          int newEndRow, int newEndColByte) {
        this.fromVersion = fromVersion;
        this.toVersion = toVersion;
        this.startByte = startByte;
        this.oldEndByte = oldEndByte;
        this.newEndByte = newEndByte;
        this.startRow = startRow;
        this.startColByte = startColByte;
        this.oldEndRow = oldEndRow;
        this.oldEndColByte = oldEndColByte;
        this.newEndRow = newEndRow;
        this.newEndColByte = newEndColByte;
    }
}
