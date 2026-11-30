package com.cocode.vcode.ide.core.diagnostic;

import android.content.Context;

import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.LspEditorBridge;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.Scheduler;
import com.cocode.vcode.ide.views.CodeEditText;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying real-time problem coordinate shifting and stale problem eviction
 * during buffer edits in {@link DiagnosticCollector}, {@link DiagnosticEngine}, and {@link LspEditorBridge}.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class DiagnosticLineDriftTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private static final String TEST_URI = "file:///workspace/src/drift_test.js";
    private File testFile;
    private CodeEditText editor;
    private LspEditorBridge bridge;

    @Before
    public void setUp() throws IOException {
        DiagnosticEngine.clearAllLaneCaches();
        Scheduler.getInstance().cancelAll();
        DocumentStore.getInstance().clear();

        testFile = tempFolder.newFile("drift_test.js");
        Context context = RuntimeEnvironment.getApplication();
        editor = new CodeEditText(context, true) {};
        bridge = new LspEditorBridge();
    }

    @After
    public void tearDown() {
        if (bridge != null) {
            bridge.detach();
            bridge.reset();
            bridge = null;
        }
        Scheduler.getInstance().cancelAll();
        DocumentStore.getInstance().clear();
        DiagnosticEngine.clearAllLaneCaches();
    }

    @Test
    public void testSingleLineInsertShiftsDownstreamColumns() {
        Problem problem = new Problem(testFile, 10, 15, 4, "Syntax warning", Problem.Severity.WARNING);
        DiagnosticEngine.updateSlowLane(TEST_URI, Collections.singletonList(problem));

        // Insert 5 characters on line 10 at column 5 (before the problem)
        DiagnosticEngine.shiftCachedProblemsOnEdit(TEST_URI, 10, 5, 0, 5);

        List<Problem> merged = DiagnosticEngine.getMergedProblems(TEST_URI);
        assertEquals(1, merged.size());
        Problem shifted = merged.get(0);
        assertEquals(10, shifted.getLine());
        assertEquals(20, shifted.getColumn());
    }

    @Test
    public void testSingleLineInsertDoesNotShiftPrecedingColumns() {
        Problem problem = new Problem(testFile, 10, 5, 4, "Syntax warning", Problem.Severity.WARNING);
        DiagnosticEngine.updateSlowLane(TEST_URI, Collections.singletonList(problem));

        // Insert 5 characters on line 10 at column 12 (after the problem)
        DiagnosticEngine.shiftCachedProblemsOnEdit(TEST_URI, 10, 12, 0, 5);

        List<Problem> merged = DiagnosticEngine.getMergedProblems(TEST_URI);
        assertEquals(1, merged.size());
        Problem shifted = merged.get(0);
        assertEquals(10, shifted.getLine());
        assertEquals(5, shifted.getColumn());
    }

    @Test
    public void testMultilineInsertShiftsDownstreamLines() {
        Problem problemA = new Problem(testFile, 12, 4, 3, "Problem A", Problem.Severity.ERROR);
        Problem problemB = new Problem(testFile, 20, 8, 6, "Problem B", Problem.Severity.WARNING);
        List<Problem> list = new ArrayList<>();
        list.add(problemA);
        list.add(problemB);
        DiagnosticEngine.updateSlowLane(TEST_URI, list);

        // Insert 3 newlines on line 5
        DiagnosticEngine.shiftCachedProblemsOnEdit(TEST_URI, 5, 1, 3, 0);

        List<Problem> merged = DiagnosticEngine.getMergedProblems(TEST_URI);
        assertEquals(2, merged.size());
        assertEquals(15, merged.get(0).getLine());
        assertEquals(23, merged.get(1).getLine());
    }

    @Test
    public void testMultilineInsertOnSplitLineShiftsProblemAtOrAfterSplitPoint() {
        // Problem is at line 10, column 10
        Problem problem = new Problem(testFile, 10, 10, 5, "Split line problem", Problem.Severity.ERROR);
        DiagnosticEngine.updateSlowLane(TEST_URI, Collections.singletonList(problem));

        // Enter pressed at line 10, column 6 with 2 spaces indentation ("\n  ")
        // startLine1Based = 10, startCol1Based = 6, lineDelta = 1
        // colDelta = (1 + 2) - 6 = -3
        DiagnosticEngine.shiftCachedProblemsOnEdit(TEST_URI, 10, 6, 1, -3);

        List<Problem> merged = DiagnosticEngine.getMergedProblems(TEST_URI);
        assertEquals(1, merged.size());
        Problem shifted = merged.get(0);
        assertEquals(11, shifted.getLine());
        assertEquals(7, shifted.getColumn());
    }

    @Test
    public void testMultilineInsertOnSplitLinePreservesProblemBeforeSplitPoint() {
        // Problem is at line 10, column 3 (before split point at col 8)
        Problem problem = new Problem(testFile, 10, 3, 4, "Before split problem", Problem.Severity.WARNING);
        DiagnosticEngine.updateSlowLane(TEST_URI, Collections.singletonList(problem));

        // Enter pressed at line 10, column 8
        DiagnosticEngine.shiftCachedProblemsOnEdit(TEST_URI, 10, 8, 1, -7);

        List<Problem> merged = DiagnosticEngine.getMergedProblems(TEST_URI);
        assertEquals(1, merged.size());
        Problem shifted = merged.get(0);
        assertEquals(10, shifted.getLine());
        assertEquals(3, shifted.getColumn());
    }

    @Test
    public void testSingleLineDeleteSpanningProblemDropsItImmediately() {
        // Problem is at line 8, column 12, length 6 (range [12, 18))
        Problem problem = new Problem(testFile, 8, 12, 6, "Spanned error", Problem.Severity.ERROR);
        DiagnosticEngine.updateSlowLane(TEST_URI, Collections.singletonList(problem));

        // Delete columns 10 to 20 on line 8 (startCol1Based = 10, colDelta = -10, delEnd = 20)
        DiagnosticEngine.shiftCachedProblemsOnEdit(TEST_URI, 8, 10, 0, -10);

        List<Problem> merged = DiagnosticEngine.getMergedProblems(TEST_URI);
        assertTrue("Problem spanned by single-line deletion must be evicted immediately", merged.isEmpty());
    }

    @Test
    public void testSingleLineDeleteBeforeProblemShiftsColumn() {
        // Problem is at line 8, column 25, length 4
        Problem problem = new Problem(testFile, 8, 25, 4, "Downstream error", Problem.Severity.ERROR);
        DiagnosticEngine.updateSlowLane(TEST_URI, Collections.singletonList(problem));

        // Delete 5 characters at column 10 (columns 10 to 15)
        DiagnosticEngine.shiftCachedProblemsOnEdit(TEST_URI, 8, 10, 0, -5);

        List<Problem> merged = DiagnosticEngine.getMergedProblems(TEST_URI);
        assertEquals(1, merged.size());
        Problem shifted = merged.get(0);
        assertEquals(8, shifted.getLine());
        assertEquals(20, shifted.getColumn());
    }

    @Test
    public void testMultilineDeleteEvictsEnclosedProblemsAndShiftsSurvivingProblems() {
        // Setup problems:
        // p1: line 5, col 2, len 3 (before deletion start at line 5 col 10) -> survives on line 5
        // p2: line 5, col 12, len 4 (overlaps deletion start on line 5) -> dropped
        // p3: line 7, col 4, len 5 (completely enclosed between lines 5 and 9) -> dropped
        // p4: line 9, col 3, len 4 (overlaps deletion end on line 9, col < 8) -> dropped
        // p5: line 9, col 15, len 4 (after deletion end at line 9 col 8) -> survives and moves to line 5
        // p6: line 12, col 6, len 3 (below deletion) -> survives and shifts up
        Problem p1 = new Problem(testFile, 5, 2, 3, "p1", Problem.Severity.INFO);
        Problem p2 = new Problem(testFile, 5, 12, 4, "p2", Problem.Severity.ERROR);
        Problem p3 = new Problem(testFile, 7, 4, 5, "p3", Problem.Severity.WARNING);
        Problem p4 = new Problem(testFile, 9, 3, 4, "p4", Problem.Severity.WARNING);
        Problem p5 = new Problem(testFile, 9, 15, 4, "p5", Problem.Severity.ERROR);
        Problem p6 = new Problem(testFile, 12, 6, 3, "p6", Problem.Severity.INFO);

        List<Problem> all = new ArrayList<>();
        all.add(p1);
        all.add(p2);
        all.add(p3);
        all.add(p4);
        all.add(p5);
        all.add(p6);
        DiagnosticEngine.updateSlowLane(TEST_URI, all);

        // Delete from line 5 col 10 to line 9 col 8
        // startLine1Based = 5, startCol1Based = 10, endLine1Based = 9, endCol1Based = 8
        // lineDelta = -(9 - 5) = -4
        // colDelta = 10 - 8 = 2
        DiagnosticEngine.shiftCachedProblemsOnEdit(TEST_URI, 5, 10, -4, 2);

        List<Problem> merged = DiagnosticEngine.getMergedProblems(TEST_URI);
        assertEquals("Expected exactly 3 problems to survive", 3, merged.size());

        // p1 stays at line 5, col 2
        assertEquals(5, p1.getLine());
        assertEquals(2, p1.getColumn());

        // p5 moves to line 5, col = 10 + (15 - 8) = 17 (or 15 + 2 = 17)
        assertEquals(5, p5.getLine());
        assertEquals(17, p5.getColumn());

        // p6 shifts up by 4 lines (12 - 4 = 8)
        assertEquals(8, p6.getLine());
        assertEquals(6, p6.getColumn());
    }

    @Test
    public void testLspEditorBridgeShiftsAndClearsProblemsOnBufferMutationsImmediately() {
        String initialContent = "line 1\nline 2\nline 3\nconst staleProblemTarget = 123;\nline 5\n";
        editor.getContent().loadText(initialContent);

        bridge.attach(editor);
        bridge.setFile(testFile);
        bridge.clearContentSyncPending();
        bridge.setDiagnosticsEnabled(false);

        // Seed slow lane with problem on line 4 ("const staleProblemTarget = 123;")
        Problem error = new Problem(testFile, 4, 7, 18, "Unused variable", Problem.Severity.ERROR);
        DiagnosticEngine.updateSlowLane(testFile.getAbsolutePath(), Collections.singletonList(error));

        List<Problem> initial = DiagnosticEngine.getMergedProblems(testFile.getAbsolutePath());
        assertEquals(1, initial.size());
        assertEquals(4, initial.get(0).getLine());

        // Insert 2 newlines at the beginning of the file (row 0, col 0)
        editor.getContent().insert(0, 0, "\n\n");

        // The problem line must shift to line 6 immediately without waiting for background debounce
        List<Problem> afterInsert = DiagnosticEngine.getMergedProblems(testFile.getAbsolutePath());
        assertEquals(1, afterInsert.size());
        assertEquals(6, afterInsert.get(0).getLine());

        // Now delete across line 6 containing the problem (row index 5, cols 0..25)
        editor.getContent().delete(5, 0, 5, 25);

        List<Problem> afterDelete = DiagnosticEngine.getMergedProblems(testFile.getAbsolutePath());
        assertTrue("Stale problem must be evicted immediately on deletion", afterDelete.isEmpty());
    }

    @Test
    public void testTypingInsideProblemSpanEvictsStaleProblemImmediately() {
        // Flagged token "unkownVar" at line 4, col 7, length 9 (range [7, 16))
        Problem problem = new Problem(testFile, 4, 7, 9, "Unknown identifier: unkownVar", Problem.Severity.ERROR);
        DiagnosticEngine.updateSlowLane(TEST_URI, Collections.singletonList(problem));

        // User types 'n' inside "unkownVar" at col 10 (startCol1Based = 10, colDelta = 1)
        DiagnosticEngine.shiftCachedProblemsOnEdit(TEST_URI, 4, 10, 0, 1);

        List<Problem> merged = DiagnosticEngine.getMergedProblems(TEST_URI);
        assertTrue("Typing inside a problem span must evict the stale problem immediately", merged.isEmpty());
    }

    @Test
    public void testNewlineInsideProblemSpanEvictsStaleProblemImmediately() {
        // Flagged token "multilineToken" at line 6, col 10, length 14 (range [10, 24))
        Problem problem = new Problem(testFile, 6, 10, 14, "Syntax error", Problem.Severity.ERROR);
        DiagnosticEngine.updateSlowLane(TEST_URI, Collections.singletonList(problem));

        // User hits Enter at col 15 inside the token (startCol1Based = 15, lineDelta = 1, colDelta = -14)
        DiagnosticEngine.shiftCachedProblemsOnEdit(TEST_URI, 6, 15, 1, -14);

        List<Problem> merged = DiagnosticEngine.getMergedProblems(TEST_URI);
        assertTrue("Splitting a problem span across newlines must evict the stale problem immediately", merged.isEmpty());
    }

    @Test
    public void testContentReplaceEvictsFlaggedProblemAndShiftsTrailingProblem() {
        String code = "function test() {\n    const unkownVar = 1; const otherVar = 2;\n}\n";
        editor.getContent().loadText(code);

        bridge.attach(editor);
        bridge.setFile(testFile);
        bridge.clearContentSyncPending();
        bridge.setDiagnosticsEnabled(false);

        // 1-based coordinates:
        // "unkownVar" is on line 2, 0-based column 10..19 -> 1-based col 11..20, length 9
        Problem p1 = new Problem(testFile, 2, 11, 9, "Unknown identifier: unkownVar", Problem.Severity.ERROR);
        // "otherVar" is on line 2, 0-based column 31..39 -> 1-based col 32..40, length 8
        Problem p2 = new Problem(testFile, 2, 32, 8, "Unused variable: otherVar", Problem.Severity.WARNING);

        List<Problem> list = new ArrayList<>();
        list.add(p1);
        list.add(p2);
        DiagnosticEngine.updateSlowLane(testFile.getAbsolutePath(), list);

        List<Problem> initial = DiagnosticEngine.getMergedProblems(testFile.getAbsolutePath());
        assertEquals(2, initial.size());

        // QuickFix / atomic replacement: replace "unkownVar" (row 1, col 10..19, 9 chars) with "unknownVar" (10 chars)
        editor.getContent().replace(1, 10, 1, 19, "unknownVar");

        List<Problem> afterReplace = DiagnosticEngine.getMergedProblems(testFile.getAbsolutePath());
        assertEquals("Flagged problem must be evicted while trailing problem is preserved", 1, afterReplace.size());
        Problem remaining = afterReplace.get(0);
        assertEquals(2, remaining.getLine());
        // Trailing problem shifts right by 1 character (32 + 1 = 33)
        assertEquals(33, remaining.getColumn());
    }

    @Test
    public void testCancelledCancellationTokenDoesNotOverwriteShiftedCache() {
        // Fast lane has Problem A on line 3, column 5
        Problem problemA = new Problem(testFile, 3, 5, 4, "Syntax issue", Problem.Severity.ERROR);
        DiagnosticEngine.updateFastLane(TEST_URI, Collections.singletonList(problemA));

        // Buffer edit: 2 newlines inserted at top (line 1, col 1)
        DiagnosticEngine.shiftCachedProblemsOnEdit(TEST_URI, 1, 1, 2, 0);

        List<Problem> shifted = DiagnosticEngine.getMergedProblems(TEST_URI);
        assertEquals(1, shifted.size());
        assertEquals(5, shifted.get(0).getLine());

        // A stale background diagnostic task finishes with old pre-edit line numbers (line 3),
        // but its token was cancelled when the edit occurred
        CancellationToken cancelledToken = new CancellationToken();
        cancelledToken.cancel();

        Problem staleProblem = new Problem(testFile, 3, 5, 4, "Stale worker syntax issue", Problem.Severity.ERROR);
        List<Problem> result = DiagnosticEngine.updateFastLane(TEST_URI, Collections.singletonList(staleProblem), cancelledToken);

        // Result returned should still be the shifted problems (line 5), NOT the stale line 3
        assertEquals(1, result.size());
        assertEquals(5, result.get(0).getLine());

        // Cache must not have been overwritten
        List<Problem> cacheMerged = DiagnosticEngine.getMergedProblems(TEST_URI);
        assertEquals(1, cacheMerged.size());
        assertEquals(5, cacheMerged.get(0).getLine());

        // Same verification for updateSlowLane with cancelled token
        Problem staleSlowProblem = new Problem(testFile, 3, 15, 6, "Stale semantic issue", Problem.Severity.WARNING);
        List<Problem> slowResult = DiagnosticEngine.updateSlowLane(TEST_URI, Collections.singletonList(staleSlowProblem), cancelledToken);
        assertEquals(1, slowResult.size());
        assertEquals(5, slowResult.get(0).getLine());
    }

    @Test
    public void testActiveCancellationTokenUpdatesCacheNormally() {
        CancellationToken activeToken = new CancellationToken();
        Problem freshProblem = new Problem(testFile, 8, 12, 5, "Fresh error", Problem.Severity.ERROR);

        List<Problem> result = DiagnosticEngine.updateSlowLane(TEST_URI, Collections.singletonList(freshProblem), activeToken);
        assertEquals(1, result.size());
        assertEquals(8, result.get(0).getLine());
        assertEquals(12, result.get(0).getColumn());

        List<Problem> merged = DiagnosticEngine.getMergedProblems(TEST_URI);
        assertEquals(1, merged.size());
        assertEquals("Fresh error", merged.get(0).getMessage());
    }
}