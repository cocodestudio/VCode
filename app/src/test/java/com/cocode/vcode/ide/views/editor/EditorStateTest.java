package com.cocode.vcode.ide.views.editor;

import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.core.keybinding.KeyCommand;
import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
import com.cocode.vcode.ide.core.lsp.model.FoldingRangeKind;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.data.model.AppSettings;
import com.cocode.vcode.ide.data.model.EditorFile;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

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

    @Test
    public void testShiftFoldsForEditPreservesAboveShiftsBelowAndUnfoldsOverlapping() {
        EditorState state = new EditorState();
        state.getContent().loadText("l0\nl1\nl2\nl3\nl4\nl5\nl6\nl7\nl8\nl9");
        List<FoldingRange> initial = Arrays.asList(
                new FoldingRange(0, 1),
                new FoldingRange(4, 6),
                new FoldingRange(7, 8)
        );
        state.getDecorations().foldingRanges = initial;
        state.getDecorations().collapsedStartLines.add(0);
        state.getDecorations().collapsedStartLines.add(4);
        state.getDecorations().collapsedStartLines.add(7);
        state.updateLineCollapsedMask(state.getContent().lineCount());

        // Insert 2 lines on line 2 (above fold 4..6 and 7..8, below fold 0..1)
        state.getContent().insert(2, 0, "a\nb\n");
        state.shiftFoldsForEdit(2, 2, 4);

        assertTrue(state.getDecorations().collapsedStartLines.contains(0));
        assertFalse(state.getDecorations().collapsedStartLines.contains(4));
        assertTrue(state.getDecorations().collapsedStartLines.contains(6));
        assertTrue(state.getDecorations().collapsedStartLines.contains(9));
        assertFalse(state.isLineInsideCollapsedBlock(5));
        assertTrue(state.isLineInsideCollapsedBlock(7));
        assertTrue(state.isLineInsideCollapsedBlock(8));
        assertTrue(state.isLineInsideCollapsedBlock(10));

        // Delete 1 line on line 3 (still above 6..8 and 9..10)
        state.getContent().delete(3, 0, 4, 0);
        state.shiftFoldsForEdit(3, 3, 2);

        assertTrue(state.getDecorations().collapsedStartLines.contains(0));
        assertTrue(state.getDecorations().collapsedStartLines.contains(5));
        assertTrue(state.getDecorations().collapsedStartLines.contains(8));
        assertTrue(state.isLineInsideCollapsedBlock(6));
        assertTrue(state.isLineInsideCollapsedBlock(7));

        // Mutating inside collapsed hidden interior (line 6 inside 5..7) unfolds fold at 5
        state.shiftFoldsForEdit(6, 6, 6);
        assertFalse(state.getDecorations().collapsedStartLines.contains(5));
        assertFalse(state.isLineInsideCollapsedBlock(6));
        assertFalse(state.isLineInsideCollapsedBlock(7));
        assertTrue(state.getDecorations().collapsedStartLines.contains(8));

        // Mutating fold header (line 8) unfolds fold at 8
        state.shiftFoldsForEdit(8, 8, 8);
        assertFalse(state.getDecorations().collapsedStartLines.contains(8));
        assertFalse(state.isLineInsideCollapsedBlock(9));
    }

    @Test
    public void testUnfoldRangesContainingAndIntersecting() {
        EditorState state = new EditorState();
        state.getContent().loadText("l0\nl1\nl2\nl3\nl4\nl5\nl6\nl7\nl8");
        state.getDecorations().foldingRanges = Arrays.asList(
                new FoldingRange(0, 3),
                new FoldingRange(5, 7)
        );
        state.getDecorations().collapsedStartLines.add(0);
        state.getDecorations().collapsedStartLines.add(5);
        state.updateLineCollapsedMask(state.getContent().lineCount());

        // Line 0 is the header, not hidden interior -> no unfold
        assertFalse(state.unfoldRangesContaining(0));
        assertTrue(state.getDecorations().collapsedStartLines.contains(0));

        // Line 2 is inside 0..3 -> unfolds 0, leaves 5 collapsed
        assertTrue(state.unfoldRangesContaining(2));
        assertFalse(state.getDecorations().collapsedStartLines.contains(0));
        assertFalse(state.isLineInsideCollapsedBlock(2));
        assertTrue(state.getDecorations().collapsedStartLines.contains(5));

        // Intersecting [4, 6] unfolds 5..7
        assertTrue(state.unfoldRangesIntersecting(4, 6));
        assertFalse(state.getDecorations().collapsedStartLines.contains(5));
        assertFalse(state.isLineInsideCollapsedBlock(6));
    }

    @Test
    public void testEditorFileAndKeyCommandFoldWiring() {
        EditorFile file = EditorFile.createVirtual("tab-1", "test.js", "vcode://test.js", "a\nb\nc", FileType.JAVASCRIPT);
        Set<Integer> collapsed = new HashSet<>(Arrays.asList(1, 5));
        file.setCollapsedFoldStartLines(collapsed);
        assertEquals(2, file.getCollapsedFoldStartLines().size());
        assertTrue(file.getCollapsedFoldStartLines().contains(1));
        assertTrue(file.getCollapsedFoldStartLines().contains(5));

        assertEquals("Ctrl+Shift+[", KeyCommand.FOLD_INNERMOST.getDefaultKeySpec());
        assertEquals("Ctrl+Shift+]", KeyCommand.UNFOLD_INNERMOST.getDefaultKeySpec());
        assertEquals("Ctrl+Shift+-", KeyCommand.FOLD_ALL.getDefaultKeySpec());
        assertEquals("Ctrl+Shift+=", KeyCommand.UNFOLD_ALL.getDefaultKeySpec());
    }

    @Test
    public void testFoldPillLabelFormattingAndHiddenDiagnosticSeverity() {
        assertEquals("/* \u22EF */", EditorState.formatFoldPillLabel(
                new FoldingRange(0, 0, 3, 0, FoldingRangeKind.COMMENT, "/* ... */")));
        assertEquals("<!-- \u22EF -->", EditorState.formatFoldPillLabel(
                new FoldingRange(0, 0, 2, 0, FoldingRangeKind.COMMENT, "<!-- ... -->")));
        assertEquals("\u22EF Auth (5)", EditorState.formatFoldPillLabel(
                new FoldingRange(0, 0, 5, 0, FoldingRangeKind.REGION, "Auth")));
        assertEquals("\u22EF 12 imports", EditorState.formatFoldPillLabel(
                new FoldingRange(0, 0, 11, 0, FoldingRangeKind.IMPORTS, "12 imports")));
        assertEquals("\u22EF 4 lines", EditorState.formatFoldPillLabel(new FoldingRange(0, 4)));
        assertEquals("\u22EF 1 line", EditorState.formatFoldPillLabel(new FoldingRange(0, 1)));

        EditorState state = new EditorState();
        state.getContent().loadText("l0\nl1\nl2\nl3\nl4\nl5\nl6");
        state.getDecorations().foldingRanges = Arrays.asList(
                new FoldingRange(0, 2),
                new FoldingRange(4, 6)
        );
        state.getDecorations().collapsedStartLines.add(0);
        state.getDecorations().collapsedStartLines.add(4);
        state.getDecorations().currentProblems = Arrays.asList(
                new Problem(null, 1, 0, 1, "Warn", Problem.Severity.WARNING, "W"),
                new Problem(null, 5, 0, 1, "Err", Problem.Severity.ERROR, "E"),
                new Problem(null, 6, 0, 1, "Warn2", Problem.Severity.WARNING, "W")
        );
        state.rebuildFoldPillMetadata();

        assertEquals(Integer.valueOf(1), state.getDecorations().foldHiddenSeverity.get(0));
        assertEquals(Integer.valueOf(2), state.getDecorations().foldHiddenSeverity.get(4));
        assertEquals("\u22EF 2 lines", state.getDecorations().foldPillLabels.get(0));
    }
}
