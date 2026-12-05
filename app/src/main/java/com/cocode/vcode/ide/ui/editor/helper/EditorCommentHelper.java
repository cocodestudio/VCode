package com.cocode.vcode.ide.ui.editor.helper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.core.editor.text.UndoStack;
import com.cocode.vcode.ide.core.language.api.CommentToggleSupport;
import com.cocode.vcode.ide.core.model.FileType;

/**
 * Compatibility facade delegating comment toggling to pure-Java {@link CommentToggleSupport}.
 */
public final class EditorCommentHelper {

    private EditorCommentHelper() {}

    public static class CommentTokens extends CommentToggleSupport.CommentTokens {
        public CommentTokens(@Nullable String linePrefix, @Nullable String blockStart, @Nullable String blockEnd) {
            super(linePrefix, blockStart, blockEnd);
        }
    }

    public static class CommentResult extends CommentToggleSupport.CommentResult {
        public CommentResult(ContentPosition newCursor, ContentPosition newSelectionAnchor) {
            super(newCursor, newSelectionAnchor);
        }
    }

    @NonNull
    public static CommentTokens getCommentTokens(@Nullable FileType fileType) {
        CommentToggleSupport.CommentTokens tokens = CommentToggleSupport.getCommentTokens(fileType);
        return new CommentTokens(tokens.linePrefix, tokens.blockStart, tokens.blockEnd);
    }

    @NonNull
    public static CommentResult toggleComment(
            @NonNull Content content,
            @NonNull UndoStack undoStack,
            int startLine,
            int endLine,
            @Nullable FileType fileType,
            @NonNull ContentPosition cursor,
            @Nullable ContentPosition selectionAnchor) {
        CommentToggleSupport.CommentResult result = CommentToggleSupport.toggleComment(
                content, undoStack, startLine, endLine, fileType, cursor, selectionAnchor);
        return new CommentResult(result.newCursor, result.newSelectionAnchor);
    }
}
