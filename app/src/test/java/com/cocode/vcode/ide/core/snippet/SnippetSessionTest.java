package com.cocode.vcode.ide.core.snippet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.snippet.ast.ParsedSnippet;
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

        SnippetSession session = SnippetSession.create(parsed, 12, "    ");
        String expanded = session.getExpandedText();

        assertTrue(expanded.contains("\n    \tbody\n    }"));
        assertEquals(12, session.getSnippetStart());
        assertEquals(12 + expanded.length(), session.getSnippetEnd());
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
}
