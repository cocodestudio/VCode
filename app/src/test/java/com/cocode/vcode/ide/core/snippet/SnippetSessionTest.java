package com.cocode.vcode.ide.core.snippet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.core.editor.text.UndoStack;
import com.cocode.vcode.ide.core.snippet.ast.ParsedSnippet;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Test;

/**
 * Unit test suite verifying interactive SnippetSession lifecycle, tabstop navigation,
 * mirror synchronization, and dynamic buffer delta adjustments.
 */
public class SnippetSessionTest {

    @Test
    public void testSimpleNavigationCycle() {
        ParsedSnippet parsed = TextMateSnippetParser.parse("for (${1:let} ${2:i} = 0; $2 < ${3:len}; $2++) {\n\t$0\n}");
        assertNotNull(parsed);

        SnippetSession session = SnippetSession.create(parsed, 0, "");
        assertTrue(session.isActive());
        assertEquals(0, session.getActiveIndex());

        // Tabstop 1: ${1:let}
        SnippetSession.TabstopGroup g1 = session.getActiveGroup();
        assertNotNull(g1);
        assertEquals(1, g1.getIndex());
        assertEquals("let", g1.getDefaultValue());
        assertEquals(5, g1.getPrimaryRange().getStart());
        assertEquals(8, g1.getPrimaryRange().getEnd());

        // Advance to tabstop 2: ${2:i} with mirrors
        boolean hasNext = session.nextTabstop();
        assertTrue(hasNext);
        SnippetSession.TabstopGroup g2 = session.getActiveGroup();
        assertNotNull(g2);
        assertEquals(2, g2.getIndex());
        assertEquals("i", g2.getDefaultValue());
        assertEquals(2, g2.getMirrorRanges().size());

        // Advance to tabstop 3: ${3:len}
        hasNext = session.nextTabstop();
        assertTrue(hasNext);
        SnippetSession.TabstopGroup g3 = session.getActiveGroup();
        assertNotNull(g3);
        assertEquals(3, g3.getIndex());
        assertEquals("len", g3.getDefaultValue());

        // Retreat to tabstop 2
        boolean hasPrev = session.previousTabstop();
        assertTrue(hasPrev);
        assertEquals(2, session.getActiveGroup().getIndex());

        // Advance to tabstop 3 again
        session.nextTabstop();
        assertEquals(3, session.getActiveGroup().getIndex());

        // Advance to $0 (final exit)
        hasNext = session.nextTabstop();
        assertFalse(hasNext);
        assertFalse(session.isActive());
        assertNull(session.getActiveGroup());
    }

    @Test
    public void testMirrorSynchronization() {
        // Snippet: let ${1:name} = 1; console.log($1, $1);
        ParsedSnippet parsed = TextMateSnippetParser.parse("let ${1:name} = 1; console.log($1, $1);$0");
        assertNotNull(parsed);

        Content content = new Content();
        SnippetSession session = SnippetSession.create(parsed, 0, "");
        content.loadText(session.getExpandedText());

        assertEquals("let name = 1; console.log(name, name);", content.getText());

        SnippetSession.TabstopGroup g1 = session.getActiveGroup();
        assertNotNull(g1);
        assertEquals(2, g1.getMirrorRanges().size());

        // User replaces "name" with "counter" at [4, 8)
        // Simulate: delete 4 chars at 4, insert "counter" (7 chars)
        content.replace(0, 4, 0, 8, "counter");
        session.handleTextChange(4, 4, 7, content);

        assertEquals("let counter = 1; console.log(counter, counter);", content.getText());
        assertEquals(4, g1.getPrimaryRange().getStart());
        assertEquals(11, g1.getPrimaryRange().getEnd());

        // Check mirror 1 and mirror 2 offsets shifted
        List<SnippetSession.TextRange> mirrors = g1.getMirrorRanges();
        assertEquals("counter", content.getSubstring(mirrors.get(0).getStart(), mirrors.get(0).getEnd()));
        assertEquals("counter", content.getSubstring(mirrors.get(1).getStart(), mirrors.get(1).getEnd()));
    }

    @Test
    public void testChoicesTabstop() {
        ParsedSnippet parsed = TextMateSnippetParser.parse("fetch(url, { method: '${1|GET,POST,PUT,DELETE|}' });");
        assertNotNull(parsed);

        SnippetSession session = SnippetSession.create(parsed, 0, "");
        assertTrue(session.isActive());

        SnippetSession.TabstopGroup g1 = session.getActiveGroup();
        assertNotNull(g1);
        assertEquals("GET", g1.getDefaultValue());
        assertTrue(g1.hasChoices());
        assertEquals(4, g1.getChoices().size());
        assertEquals("GET", g1.getChoices().get(0));
        assertEquals("POST", g1.getChoices().get(1));
    }

    @Test
    public void testMultiLineBaseIndentation() {
        ParsedSnippet parsed = TextMateSnippetParser.parse("if (${1:condition}) {\n\t${2:body}\n}");
        assertNotNull(parsed);

        SnippetSession session = SnippetSession.create(parsed, 12, "    ", "\t");
        String expanded = session.getExpandedText();

        assertTrue(expanded.contains("\n    \tbody\n    }"));
        assertEquals(12, session.getSnippetStart());
        assertEquals(12 + expanded.length(), session.getSnippetEnd());
    }

    @Test
    public void testDynamicIndentationTwoSpaces() {
        ParsedSnippet parsed = TextMateSnippetParser.parse("for (;;) {\n\t${1:item}\n}");
        assertNotNull(parsed);

        SnippetSession session = SnippetSession.create(parsed, 0, "", "  ");
        String expanded = session.getExpandedText();
        assertEquals("for (;;) {\n  item\n}", expanded);
    }

    @Test
    public void testDynamicIndentationFourSpaces() {
        ParsedSnippet parsed = TextMateSnippetParser.parse("for (;;) {\n\t${1:item}\n}");
        assertNotNull(parsed);

        SnippetSession session = SnippetSession.create(parsed, 0, "", "    ");
        String expanded = session.getExpandedText();
        assertEquals("for (;;) {\n    item\n}", expanded);
    }

    @Test
    public void testDynamicIndentationTabs() {
        ParsedSnippet parsed = TextMateSnippetParser.parse("for (;;) {\n\t${1:item}\n}");
        assertNotNull(parsed);

        SnippetSession session = SnippetSession.create(parsed, 0, "", "\t");
        String expanded = session.getExpandedText();
        assertEquals("for (;;) {\n\titem\n}", expanded);
    }

    @Test
    public void testDynamicIndentationWithBaseIndentAndUnit() {
        ParsedSnippet parsed = TextMateSnippetParser.parse("while (true) {\n\t${1:step};\n}");
        assertNotNull(parsed);

        // Base indentation: 4 spaces, indent unit: 2 spaces
        SnippetSession session = SnippetSession.create(parsed, 20, "    ", "  ");
        String expanded = session.getExpandedText();
        assertEquals("while (true) {\n      step;\n    }", expanded);
        assertEquals(20, session.getSnippetStart());
        assertEquals(20 + expanded.length(), session.getSnippetEnd());
    }

    @Test
    public void testCancelOnEditOutsideSnippetBounds() {
        ParsedSnippet parsed = TextMateSnippetParser.parse("const x = ${1:10};");
        assertNotNull(parsed);

        SnippetSession session = SnippetSession.create(parsed, 10, "");
        assertTrue(session.isActive());

        // Edit at offset 2 (before snippet start 10)
        session.handleTextChange(2, 0, 1, null);
        assertFalse(session.isActive());
    }

    @Test
    public void testSnippetWithoutPlaceholdersTerminatesImmediately() {
        ParsedSnippet parsed = TextMateSnippetParser.parse("console.log();$0");
        assertNotNull(parsed);

        SnippetSession session = SnippetSession.create(parsed, 0, "");
        // Only final exit tabstop exists, so session should immediately be non-active
        assertFalse(session.isActive());
        assertEquals(14, session.getFinalCursorOffset());
    }

    @Test
    public void testDocumentEditorIntegrationAndAtomicUndo() {
        ParsedSnippet parsed = TextMateSnippetParser.parse("<${1:tag}>content</$1>$0");
        assertNotNull(parsed);

        Content content = new Content();
        SnippetSession session = SnippetSession.create(parsed, 0, "");
        content.loadText(session.getExpandedText());
        assertEquals("<tag>content</tag>", content.getText());

        UndoStack undoStack = new UndoStack();
        session.setDocumentEditor((startOffset, endOffset, oldText, newText) -> {
            ContentPosition startPos = content.positionAt(startOffset);
            ContentPosition endPos = content.positionAt(endOffset);
            UndoStack.EditorSnapshot before = new UndoStack.EditorSnapshot(startPos, null, 0, 0);
            content.replace(startPos.line, startPos.column, endPos.line, endPos.column, newText);
            ContentPosition afterPos = UndoStack.advancePosition(startPos.line, startPos.column, newText);
            UndoStack.EditorSnapshot after = new UndoStack.EditorSnapshot(afterPos, null, 0, 0);
            undoStack.recordReplace(startPos.line, startPos.column, endPos.line, endPos.column,
                    oldText, newText, before, after);
        });

        // Simulate typing "header" into tabstop 1 [1, 4)
        undoStack.beginAtomicGroup();
        ContentPosition pStart = content.positionAt(1);
        ContentPosition pEnd = content.positionAt(4);
        UndoStack.EditorSnapshot snapBefore = new UndoStack.EditorSnapshot(pStart, null, 0, 0);
        ContentPosition pAfter = UndoStack.advancePosition(1, 1, "header");
        UndoStack.EditorSnapshot snapAfter = new UndoStack.EditorSnapshot(pAfter, null, 0, 0);
        undoStack.recordReplace(pStart.line, pStart.column, pEnd.line, pEnd.column,
                "tag", "header", snapBefore, snapAfter);

        content.replace(0, 1, 0, 4, "header");
        session.handleTextChange(1, 3, 6, content);
        undoStack.endAtomicGroup();

        // Verify both opening tag and closing mirror tag were synchronized
        assertEquals("<header>content</header>", content.getText());

        // Perform a single undo operation
        assertTrue(undoStack.canUndo());
        undoStack.undo(content);

        // Verify that atomic undo reverted BOTH primary and mirror tabstops together
        assertEquals("<tag>content</tag>", content.getText());

        // Perform redo
        assertTrue(undoStack.canRedo());
        undoStack.redo(content);

        // Verify that redo restores both primary and mirror tabstops together
        assertEquals("<header>content</header>", content.getText());
    }

    @Test
    public void testZeroAllocationPositionAtInContent() {
        Content content = new Content("first line\nsecond line\nthird");
        ContentPosition reusablePos = new ContentPosition(0, 0);

        // Test offset 0
        content.positionAt(0, reusablePos);
        assertEquals(0, reusablePos.line);
        assertEquals(0, reusablePos.column);

        // Test offset on first line
        content.positionAt(5, reusablePos);
        assertEquals(0, reusablePos.line);
        assertEquals(5, reusablePos.column);

        // Test offset on second line (offset 11 is start of line 1)
        content.positionAt(11, reusablePos);
        assertEquals(1, reusablePos.line);
        assertEquals(0, reusablePos.column);

        content.positionAt(14, reusablePos);
        assertEquals(1, reusablePos.line);
        assertEquals(3, reusablePos.column);

        // Test beyond end of document
        content.positionAt(100, reusablePos);
        assertEquals(2, reusablePos.line);
        assertEquals(5, reusablePos.column);
    }

    @Test
    public void testEmptyMirrorsSequentialEditsDoNotDrift() {
        ParsedSnippet parsed = TextMateSnippetParser.parse("const $1 = ${2:0}; // $1, $1$0");
        assertNotNull(parsed);

        Content content = new Content();
        SnippetSession session = SnippetSession.create(parsed, 0, "");
        content.loadText(session.getExpandedText());
        assertEquals("const  = 0; // , ", content.getText());

        // Type "abc" one character at a time into initially empty $1
        content.insert(0, 6, "a");
        session.handleTextChange(6, 0, 1, content);
        assertEquals("const a = 0; // a, a", content.getText());

        content.insert(0, 7, "b");
        session.handleTextChange(7, 0, 1, content);
        assertEquals("const ab = 0; // ab, ab", content.getText());

        content.insert(0, 8, "c");
        session.handleTextChange(8, 0, 1, content);
        assertEquals("const abc = 0; // abc, abc", content.getText());

        // Shrink back by deleting 'c'
        content.delete(0, 8, 0, 9);
        session.handleTextChange(8, 1, 0, content);
        assertEquals("const ab = 0; // ab, ab", content.getText());

        // Downstream $2 ("0") and $0 must track exact offsets
        assertTrue(session.nextTabstop());
        SnippetSession.TabstopGroup g2 = session.getActiveGroup();
        assertNotNull(g2);
        assertEquals("0", content.getSubstring(g2.getPrimaryRange().getStart(), g2.getPrimaryRange().getEnd()));
        assertFalse(session.nextTabstop());
        assertEquals(content.totalLength(), session.getFinalCursorOffset());
    }

    @Test
    public void testAdjacentZeroWidthMirrorsStayAligned() {
        SnippetSession.TabstopGroup g1 = new SnippetSession.TabstopGroup(
                1, new SnippetSession.TextRange(0, 0), "", null);
        g1.addMirrorRange(new SnippetSession.TextRange(0, 0));
        g1.addMirrorRange(new SnippetSession.TextRange(0, 0));
        SnippetSession.TabstopGroup g0 = new SnippetSession.TabstopGroup(
                0, new SnippetSession.TextRange(0, 0), "", null);

        Content content = new Content("");
        SnippetSession session = new SnippetSession(Arrays.asList(g1, g0), "", 0, 0);

        content.insert(0, 0, "x");
        session.handleTextChange(0, 0, 1, content);
        assertEquals("xxx", content.getText());
        assertEquals(0, g1.getPrimaryRange().getStart());
        assertEquals(1, g1.getPrimaryRange().getEnd());
        assertEquals(1, g1.getMirrorRange(0).getStart());
        assertEquals(2, g1.getMirrorRange(0).getEnd());
        assertEquals(2, g1.getMirrorRange(1).getStart());
        assertEquals(3, g1.getMirrorRange(1).getEnd());

        content.insert(0, 1, "y");
        session.handleTextChange(1, 0, 1, content);
        assertEquals("xyxyxy", content.getText());
        assertEquals(6, session.getFinalCursorOffset());
    }

    @Test
    public void testMirrorBeforePrimaryAndUnsortedMirrorOrder() {
        SnippetSession.TabstopGroup g1 = new SnippetSession.TabstopGroup(
                1, new SnippetSession.TextRange(6, 9), "foo", null);
        // Intentionally add trailing mirror before preceding mirror
        g1.addMirrorRange(new SnippetSession.TextRange(12, 15));
        g1.addMirrorRange(new SnippetSession.TextRange(0, 3));
        SnippetSession.TabstopGroup g0 = new SnippetSession.TabstopGroup(
                0, new SnippetSession.TextRange(15, 15), "", null);

        Content content = new Content("foo + foo + foo");
        SnippetSession session = new SnippetSession(Arrays.asList(g1, g0), "foo + foo + foo", 0, 15);

        content.replace(0, 6, 0, 9, "hello");
        session.handleTextChange(6, 3, 5, content);

        assertEquals("hello + hello + hello", content.getText());
        assertEquals(8, g1.getPrimaryRange().getStart());
        assertEquals(13, g1.getPrimaryRange().getEnd());
        assertEquals(21, session.getFinalCursorOffset());
    }

    @Test
    public void testNestedPlaceholderConsumedByOuterDeleteIsSkippedOnTabNavigation() {
        ParsedSnippet parsed = TextMateSnippetParser.parse("${1:fn(${2:arg})}, ${3:next}$0");
        assertNotNull(parsed);

        Content content = new Content();
        SnippetSession session = SnippetSession.create(parsed, 0, "");
        content.loadText(session.getExpandedText());
        assertEquals("fn(arg), next", content.getText());

        // Replace entire $1 ("fn(arg)") with "val", spanning across inner $2 ("arg")
        content.replace(0, 0, 0, 7, "val");
        session.handleTextChange(0, 7, 3, content);
        assertEquals("val, next", content.getText());

        SnippetSession.TabstopGroup g2 = session.getGroups().get(1);
        assertTrue("Inner $2 must be marked consumed when deletion spans its range", g2.isConsumed());

        // Pressing Tab must skip consumed $2 and jump straight to $3 ("next")
        assertTrue(session.nextTabstop());
        SnippetSession.TabstopGroup active = session.getActiveGroup();
        assertNotNull(active);
        assertEquals(3, active.getIndex());
        assertEquals("next", content.getSubstring(active.getPrimaryRange().getStart(), active.getPrimaryRange().getEnd()));

        // Pressing Shift+Tab must skip consumed $2 and return straight to $1 ("val")
        assertTrue(session.previousTabstop());
        active = session.getActiveGroup();
        assertNotNull(active);
        assertEquals(1, active.getIndex());
        assertEquals("val", content.getSubstring(active.getPrimaryRange().getStart(), active.getPrimaryRange().getEnd()));
    }

    @Test
    public void testNestedPlaceholderWithMirrorInsideOuterPlaceholder() {
        ParsedSnippet parsed = TextMateSnippetParser.parse("${1:fn(${2:arg}, $2)}$0");
        assertNotNull(parsed);

        Content content = new Content();
        SnippetSession session = SnippetSession.create(parsed, 0, "");
        content.loadText(session.getExpandedText());
        assertEquals("fn(arg, arg)", content.getText());

        assertTrue(session.nextTabstop());
        assertEquals(2, session.getActiveGroup().getIndex());

        // Replace $2 primary ("arg") with "itemName" — must also expand outer $1 and shift $0
        content.replace(0, 3, 0, 6, "itemName");
        session.handleTextChange(3, 3, 8, content);

        assertEquals("fn(itemName, itemName)", content.getText());
        assertEquals(22, session.getGroups().get(0).getPrimaryRange().getEnd());
        assertEquals(22, session.getFinalCursorOffset());
    }

    @Test
    public void testAdjacentEmptySiblingNotMarkedConsumedOnOuterDelete() {
        SnippetSession.TabstopGroup g1 = new SnippetSession.TabstopGroup(
                1, new SnippetSession.TextRange(0, 2), "ab", null);
        SnippetSession.TabstopGroup g2 = new SnippetSession.TabstopGroup(
                2, new SnippetSession.TextRange(2, 2), "", null);
        SnippetSession.TabstopGroup g0 = new SnippetSession.TabstopGroup(
                0, new SnippetSession.TextRange(2, 2), "", null);

        Content content = new Content("ab");
        SnippetSession session = new SnippetSession(Arrays.asList(g1, g2, g0), "ab", 0, 2);

        content.delete(0, 0, 0, 2);
        session.handleTextChange(0, 2, 0, content);

        assertFalse("Adjacent empty sibling $2 must remain navigable", g2.isConsumed());
        assertTrue(session.nextTabstop());
        assertEquals(2, session.getActiveGroup().getIndex());
        assertEquals(0, g2.getPrimaryRange().getStart());
        assertEquals(0, g2.getPrimaryRange().getEnd());
    }

    @Test
    public void testRelaxedBoundaryAllowsPrimaryEndGrowthAndCancelsOutside() {
        ParsedSnippet parsed = TextMateSnippetParser.parse("${1:hi}");
        assertNotNull(parsed);

        Content content = new Content();
        SnippetSession session = SnippetSession.create(parsed, 0, "");
        content.loadText(session.getExpandedText());

        content.insert(0, 2, "!");
        session.handleTextChange(2, 0, 1, content);
        assertTrue(session.isActive());
        assertEquals(3, session.getSnippetEnd());
        assertEquals(3, session.getActiveGroup().getPrimaryRange().getEnd());

        // Edit strictly beyond updated snippetEnd cancels
        session.handleTextChange(4, 0, 1, content);
        assertFalse(session.isActive());
    }
}
