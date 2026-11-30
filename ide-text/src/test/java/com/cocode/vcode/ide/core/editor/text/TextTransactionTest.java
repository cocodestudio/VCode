package com.cocode.vcode.ide.core.editor.text;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Verifies immutable {@link TextTransaction} emission, {@link EditOrigin} tagging,
 * UTF-8 delta accuracy, and {@link UndoStack} origin propagation across {@link Content} edits.
 */
public class TextTransactionTest {

    @Test
    public void testInsertDeleteReplaceEmitAccurateImmutableTransactions() {
        Content content = new Content("const a = 1;\nconst b = 2;");
        List<TextTransaction> captured = new ArrayList<>();
        content.addChangeListener(new ContentChangeListener() {
            @Override
            public void onInsert(int line, int column, CharSequence inserted) {}

            @Override
            public void onDelete(int startLine, int startColumn, int endLine, int endColumn) {}

            @Override
            public void onTransaction(TextTransaction transaction) {
                captured.add(transaction);
            }
        });

        content.insert(0, 12, "\nconst x = 9;", EditOrigin.USER_TYPING,
                new ContentPosition(0, 12), new ContentPosition(1, 12));
        content.replace(1, 6, 1, 7, "renamed", EditOrigin.COMPLETION,
                new ContentPosition(1, 7), new ContentPosition(1, 13));
        content.delete(1, 0, 2, 0, EditOrigin.EXTERNAL_DELETE);

        assertEquals(3, captured.size());

        TextTransaction ins = captured.get(0);
        assertEquals(EditOrigin.USER_TYPING, ins.origin());
        assertTrue(ins.isInsertion());
        assertFalse(ins.suppressesIntelligencePopups());
        assertEquals(ins.baseVersion() + 1, ins.newVersion());
        assertEquals("\nconst x = 9;", ins.insertedText());
        assertEquals("", ins.deletedText());
        assertEquals(1, ins.newEndLine());
        assertEquals(12, ins.newEndCol());
        assertNotNull(ins.utf8Edit());
        assertEquals(ins.baseVersion(), ins.utf8Edit().fromVersion);
        assertEquals(ins.newVersion(), ins.utf8Edit().toVersion);

        TextTransaction rep = captured.get(1);
        assertEquals(EditOrigin.COMPLETION, rep.origin());
        assertTrue(rep.isReplacement());
        assertEquals("x", rep.deletedText());
        assertEquals("renamed", rep.insertedText());
        assertEquals(1, rep.startLine());
        assertEquals(6, rep.startCol());
        assertEquals(1, rep.oldEndLine());
        assertEquals(7, rep.oldEndCol());
        assertEquals(13, rep.newEndCol());

        TextTransaction del = captured.get(2);
        assertEquals(EditOrigin.EXTERNAL_DELETE, del.origin());
        assertTrue(del.isDeletion());
        assertTrue(del.isExternalMutation());
        assertTrue(del.suppressesIntelligencePopups());
        assertEquals("const renamed = 9;\n", del.deletedText());
        assertEquals("", del.insertedText());
    }

    @Test
    public void testUndoStackTagsTransactionsWithUndoRedoOrigin() {
        Content content = new Content("hello");
        UndoStack stack = new UndoStack();
        List<EditOrigin> origins = new ArrayList<>();
        content.addChangeListener(new ContentChangeListener() {
            @Override
            public void onInsert(int line, int column, CharSequence inserted) {}

            @Override
            public void onDelete(int startLine, int startColumn, int endLine, int endColumn) {}

            @Override
            public void onTransaction(TextTransaction transaction) {
                origins.add(transaction.origin());
            }
        });

        UndoStack.EditorSnapshot before = new UndoStack.EditorSnapshot(new ContentPosition(0, 5), null, 0, 0);
        UndoStack.EditorSnapshot after = new UndoStack.EditorSnapshot(new ContentPosition(0, 11), null, 0, 0);
        content.insert(0, 5, " world", EditOrigin.USER_TYPING, before.cursor, after.cursor);
        stack.recordInsert(0, 5, " world", before, after);
        stack.commitPending();

        stack.undo(content);
        assertEquals("hello", content.getText());
        stack.redo(content);
        assertEquals("hello world", content.getText());

        assertEquals(3, origins.size());
        assertEquals(EditOrigin.USER_TYPING, origins.get(0));
        assertEquals(EditOrigin.UNDO_REDO, origins.get(1));
        assertEquals(EditOrigin.UNDO_REDO, origins.get(2));
    }
}
