package com.cocode.vcode.ide.core.language.treesitter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.core.language.ParseResult;
import com.cocode.vcode.ide.core.language.TextSource;

import org.junit.Test;

import java.util.List;

/**
 * Validates the {@link CstNode} domain model, byte range containment,
 * and {@link TreeSitterCursor} navigation over concrete syntax trees.
 */
public class TreeSitterCstNavigationTest {

    @Test
    public void testCstNodeAttributesAndPredicates() {
        CstNode identifierNode = new CstNode(
                "property_identifier",
                "member_expression",
                "expression_statement",
                14,
                12,
                10,
                15,
                1,
                4,
                1,
                9,
                CstNode.FLAG_NAMED
        );

        assertEquals("property_identifier", identifierNode.getType());
        assertEquals("member_expression", identifierNode.getParentType());
        assertEquals("expression_statement", identifierNode.getGrandparentType());
        assertEquals(14, identifierNode.getSymbolId());
        assertEquals(12, identifierNode.getParentSymbolId());
        assertEquals(10, identifierNode.getStartByte());
        assertEquals(15, identifierNode.getEndByte());
        assertEquals(5, identifierNode.getByteLength());
        assertEquals(1, identifierNode.getStartRow());
        assertEquals(4, identifierNode.getStartCol());
        assertEquals(1, identifierNode.getEndRow());
        assertEquals(9, identifierNode.getEndCol());

        assertTrue(identifierNode.isNamed());
        assertFalse(identifierNode.isError());
        assertFalse(identifierNode.hasError());
        assertFalse(identifierNode.isMissing());

        assertTrue(identifierNode.isIdentifier());
        assertTrue(identifierNode.isMemberAccess());
        assertFalse(identifierNode.isStringOrComment());

        assertTrue(identifierNode.containsOffset(10));
        assertTrue(identifierNode.containsOffset(12));
        assertTrue(identifierNode.containsOffset(15));
        assertFalse(identifierNode.containsOffset(9));
        assertFalse(identifierNode.containsOffset(16));
    }

    @Test
    public void testCstNodeErrorAndCommentPredicates() {
        CstNode errorNode = new CstNode(
                "ERROR",
                "program",
                null,
                -1,
                0,
                20,
                25,
                2,
                0,
                2,
                5,
                CstNode.FLAG_ERROR | CstNode.FLAG_HAS_ERROR
        );

        assertTrue(errorNode.isError());
        assertTrue(errorNode.hasError());

        CstNode commentNode = new CstNode(
                "comment",
                "program",
                null,
                3,
                0,
                0,
                12,
                0,
                0,
                0,
                12,
                0
        );

        assertTrue(commentNode.isStringOrComment());
        assertFalse(commentNode.isIdentifier());
        assertFalse(commentNode.isMemberAccess());
    }

    @Test
    public void testCursorSafetyOnNullOrClosedHandles() {
        TreeSitterCursor emptyCursor = new TreeSitterCursor(0L);
        assertFalse(emptyCursor.isValid());
        assertEquals(0L, emptyCursor.getNativeTreeHandle());
        assertNull(emptyCursor.getNodeAt(10));
        assertNull(emptyCursor.getNodeText(0, 5));
        assertTrue(emptyCursor.getNodeAncestryTypes(10).isEmpty());

        TreeSitterCursor nullCursor = TreeSitterCursor.from(null);
        assertFalse(nullCursor.isValid());
        assertNull(nullCursor.getNodeAt(0));
    }

    @Test
    public void testCursorWithLiveOrFallbackParseResult() {
        String js = "const user = { name: 'Ada' };\nconsole.log(user.name);";
        TreeSitterSyntaxParser parser = new TreeSitterSyntaxParser("javascript");

        try (ParseResult result = parser.parse(TextSource.from(js), null)) {
            assertNotNull(result);
            TreeSitterCursor cursor = TreeSitterCursor.from(result);
            assertNotNull(cursor);

            if (cursor.isValid()) {
                // Find node at 'user.name' -> should resolve property_identifier or member_expression
                int dotOffset = js.indexOf("user.name") + 5;
                CstNode node = cursor.getNodeAt(dotOffset);
                assertNotNull(node);
                assertTrue(node.getStartByte() <= dotOffset);
                assertTrue(node.getEndByte() >= dotOffset);

                List<String> ancestry = cursor.getNodeAncestryTypes(dotOffset);
                assertFalse(ancestry.isEmpty());

                String text = cursor.getNodeText(node);
                if (text != null) {
                    assertFalse(text.isEmpty());
                }
            } else {
                // Verify fallback behavior is safe
                assertNull(cursor.getNodeAt(0));
            }
        } finally {
            parser.close();
        }
    }
}

