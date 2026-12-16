package com.cocode.vcode.ide.core.editor.indent;

import com.cocode.vcode.ide.core.model.FileType;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Pure-JVM tests for JSDoc Enter-key continuation and {@code /**} + Enter stub expansion
 * in {@link IndentationEngine}.
 */
public class JsDocIndentTest {

    @Test
    public void testDocOpenerEnterAboveFunctionGeneratesAlignedStub() {
        IndentationEngine engine = new IndentationEngine(2);
        String text = "  /**\n  function sum(a, b) { return a + b; }";
        int newlineIndex = text.indexOf('\n');

        IndentationEngine.JsDocEnterAction action =
                engine.getJsDocEnterAction(text, newlineIndex, FileType.JAVASCRIPT);
        assertNotNull(action);
        assertEquals("   * ", action.insertBeforeCursor);
        assertEquals(0, action.deleteAfterCursor);
        assertTrue(action.insertAfterCursor.contains("\n   * @param {any} a"));
        assertTrue(action.insertAfterCursor.contains("\n   * @param {any} b"));
        assertTrue(action.insertAfterCursor.contains("\n   * @returns {any} "));
        assertTrue(action.insertAfterCursor.endsWith("\n   */"));
    }

    @Test
    public void testDocOpenerAlreadyClosedOnSameLineMovesCloserCleanly() {
        IndentationEngine engine = new IndentationEngine(2);
        String text = "/**\n*/\nfunction hello() {}";
        int newlineIndex = text.indexOf('\n');

        IndentationEngine.JsDocEnterAction action =
                engine.getJsDocEnterAction(text, newlineIndex, FileType.JAVASCRIPT);
        assertNotNull(action);
        assertEquals(" * ", action.insertBeforeCursor);
        assertEquals(2, action.deleteAfterCursor);
        assertTrue(action.insertAfterCursor.endsWith("\n */"));
    }

    @Test
    public void testEnterInsideOpenJsDocContinuesAsteriskPrefix() {
        IndentationEngine engine = new IndentationEngine(2);
        String text = "  /**\n   * hello world\n   */";
        int newlineIndex = text.indexOf('\n', 6);

        IndentationEngine.JsDocEnterAction action =
                engine.getJsDocEnterAction(text, newlineIndex, FileType.JAVASCRIPT);
        assertNotNull(action);
        assertEquals("   * ", action.insertBeforeCursor);
        assertEquals("", action.insertAfterCursor);
    }

    @Test
    public void testEnterAfterClosingLineExitsDocblockWithOpenerIndent() {
        IndentationEngine engine = new IndentationEngine(2);
        String text = "  /**\n   * doc\n   */\n";
        int newlineIndex = text.lastIndexOf('\n');

        IndentationEngine.JsDocEnterAction action =
                engine.getJsDocEnterAction(text, newlineIndex, FileType.JAVASCRIPT);
        assertNotNull(action);
        assertEquals("  ", action.insertBeforeCursor);
        assertEquals("", action.insertAfterCursor);
    }

    @Test
    public void testEnterInsideStringLiteralDoesNotTriggerJsDoc() {
        IndentationEngine engine = new IndentationEngine(2);
        String text = "const s = \"/**\n\";";
        int newlineIndex = text.indexOf('\n');

        IndentationEngine.JsDocEnterAction action =
                engine.getJsDocEnterAction(text, newlineIndex, FileType.JAVASCRIPT);
        assertNull(action);
    }
}
