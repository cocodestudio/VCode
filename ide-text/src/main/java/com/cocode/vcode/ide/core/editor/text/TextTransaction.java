package com.cocode.vcode.ide.core.editor.text;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.util.Objects;

/**
 * Immutable record describing a single atomic mutation applied to a {@link Content} document.
 */
public final class TextTransaction {

    private final long baseVersion;
    private final long newVersion;
    private final EditOrigin origin;
    private final int startLine;
    private final int startCol;
    private final int oldEndLine;
    private final int oldEndCol;
    private final int newEndLine;
    private final int newEndCol;
    private final String insertedText;
    private final String deletedText;
    @Nullable
    private final Utf8EditRecord utf8Edit;
    @Nullable
    private final ContentPosition beforeCursor;
    @Nullable
    private final ContentPosition afterCursor;

    public TextTransaction(long baseVersion,
                           long newVersion,
                           @NonNull EditOrigin origin,
                           int startLine,
                           int startCol,
                           int oldEndLine,
                           int oldEndCol,
                           int newEndLine,
                           int newEndCol,
                           @Nullable String insertedText,
                           @Nullable String deletedText,
                           @Nullable Utf8EditRecord utf8Edit,
                           @Nullable ContentPosition beforeCursor,
                           @Nullable ContentPosition afterCursor) {
        this.baseVersion = baseVersion;
        this.newVersion = newVersion;
        this.origin = Objects.requireNonNull(origin, "origin must not be null");
        this.startLine = startLine;
        this.startCol = startCol;
        this.oldEndLine = oldEndLine;
        this.oldEndCol = oldEndCol;
        this.newEndLine = newEndLine;
        this.newEndCol = newEndCol;
        this.insertedText = insertedText != null ? insertedText : "";
        this.deletedText = deletedText != null ? deletedText : "";
        this.utf8Edit = utf8Edit;
        this.beforeCursor = beforeCursor != null ? new ContentPosition(beforeCursor.line, beforeCursor.column) : null;
        this.afterCursor = afterCursor != null ? new ContentPosition(afterCursor.line, afterCursor.column) : null;
    }

    public long baseVersion() {
        return baseVersion;
    }

    public long newVersion() {
        return newVersion;
    }

    @NonNull
    public EditOrigin origin() {
        return origin;
    }

    public int startLine() {
        return startLine;
    }

    public int startCol() {
        return startCol;
    }

    public int oldEndLine() {
        return oldEndLine;
    }

    public int oldEndCol() {
        return oldEndCol;
    }

    public int newEndLine() {
        return newEndLine;
    }

    public int newEndCol() {
        return newEndCol;
    }

    @NonNull
    public String insertedText() {
        return insertedText;
    }

    @NonNull
    public String deletedText() {
        return deletedText;
    }

    @Nullable
    public Utf8EditRecord utf8Edit() {
        return utf8Edit;
    }

    @Nullable
    public ContentPosition beforeCursor() {
        return beforeCursor;
    }

    @Nullable
    public ContentPosition afterCursor() {
        return afterCursor;
    }

    public boolean isInsertion() {
        return deletedText.isEmpty() && !insertedText.isEmpty();
    }

    public boolean isDeletion() {
        return !deletedText.isEmpty() && insertedText.isEmpty();
    }

    public boolean isReplacement() {
        return !deletedText.isEmpty() && !insertedText.isEmpty();
    }

    public boolean isExternalMutation() {
        return origin == EditOrigin.EXTERNAL_RELOAD || origin == EditOrigin.EXTERNAL_DELETE;
    }

    public boolean suppressesIntelligencePopups() {
        return origin == EditOrigin.PROGRAMMATIC
                || origin == EditOrigin.UNDO_REDO
                || origin == EditOrigin.FORMAT
                || origin == EditOrigin.EXTERNAL_RELOAD
                || origin == EditOrigin.EXTERNAL_DELETE;
    }
}
