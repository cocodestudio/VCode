package com.cocode.vcode.ide.views.editor;

import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.data.model.AppSettings;

import org.junit.Test;

import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link EditorState} covering configuration defaults, position clamping,
 * fold collapse bitmasks, and selection normalization.
 */
public class EditorStateTest {

    @Test
    public void testSettingsAndTabSizeUpdateIndentUnitAndConfig() {
        EditorState state = new EditorState();
        AppSettings settings = new AppSettings();
        settings.tabSize = 4;
        settings.insertSpaces = true;
        settings.wordWrap = true;
        settings.enableDiagnostics = true;
        settings.showSquigglyLines = true;
        settings.fontSize = 18;

        state.applySettings(settings);

        assertEquals(4, state.getConfig().tabSize);
        assertEquals("    ", state.getIndentUnit());
        assertTrue(state.getConfig().wordWrap);
        assertTrue(state.getConfig().showSquigglyLines);
        assertEquals(18f, state.getConfig().fontSizeSp, 0.01f);
        assertNotNull(state.getIndentEngine());

        settings.insertSpaces = false;
        state.applySettings(settings);
        assertEquals("\t", state.getIndentUnit());
    }

    @Test
    public void testFoldCollapseMaskAndPositionClamping() {
        EditorState state = new EditorState();
        state.getContent().loadText("line0\nline1\nline2\nline3\nline4");
        state.setFileType(FileType.JAVASCRIPT);

        state.getDecorations().foldingRanges = Collections.singletonList(new FoldingRange(1, 3));
        state.getDecorations().collapsedStartLines.add(1);
        state.updateLineCollapsedMask(state.getContent().lineCount());

        assertFalse(state.isLineInsideCollapsedBlock(0));
        assertFalse(state.isLineInsideCollapsedBlock(1));
        assertTrue(state.isLineInsideCollapsedBlock(2));
        assertTrue(state.isLineInsideCollapsedBlock(3));
        assertFalse(state.isLineInsideCollapsedBlock(4));

        ContentPosition clamped = state.clampPosition(new ContentPosition(99, 99));
        assertEquals(4, clamped.line);
        assertEquals(5, clamped.column);

        state.setSelectionAnchor(new ContentPosition(0, 2));
        state.setCursor(new ContentPosition(0, 5));
        assertTrue(state.hasSelection());
        assertEquals(2, state.getSelectionStart());
        assertEquals(5, state.getSelectionEnd());
    }
}
