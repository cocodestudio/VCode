package com.cocode.vcode.ide.core.diagnostic

import com.cocode.vcode.ide.core.lsp.CancellationToken
import com.cocode.vcode.ide.core.lsp.model.Diagnostic
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity
import com.cocode.vcode.ide.core.lsp.model.DiagnosticTag
import com.cocode.vcode.ide.core.lsp.model.LspPosition
import com.cocode.vcode.ide.core.lsp.model.LspRange
import com.cocode.vcode.ide.core.lsp.model.ResourceOperation
import com.cocode.vcode.ide.core.lsp.model.TextEdit
import com.cocode.vcode.ide.core.lsp.model.WorkspaceEdit
import com.cocode.vcode.ide.core.model.Problem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class DiagnosticCorePipelineTest {

    private lateinit var testFile: File
    private lateinit var testUri: String

    @Before
    fun setUp() {
        DiagnosticEngine.clearAllLaneCaches()
        testFile = File("sample/test.js")
        testUri = testFile.absolutePath
    }

    @After
    fun tearDown() {
        DiagnosticEngine.clearAllLaneCaches()
    }

    @Test
    fun diagnosticTagsAndSourceRoundTripOntoProblem() {
        val diag = Diagnostic(
            LspRange(LspPosition(2, 4), LspPosition(2, 10)),
            DiagnosticSeverity.WARNING,
            "JS_UNUSED_VARIABLE",
            "js-analyzer",
            "Variable 'unused' is declared but never used",
            listOf(DiagnosticTag.UNNECESSARY, DiagnosticTag.DEPRECATED),
            mapOf("name" to "unused")
        )

        val fromModel = diag.toProblem(testFile)
        assertEquals("js-analyzer", fromModel.source)
        assertTrue(fromModel.isUnnecessary)
        assertTrue(fromModel.isDeprecated)
        assertEquals("JS_UNUSED_VARIABLE", fromModel.code)

        val fromCollector = DiagnosticCollector.toProblem(diag, testFile)
        assertEquals("js-analyzer", fromCollector.source)
        assertTrue(fromCollector.isUnnecessary)
        assertTrue(fromCollector.isDeprecated)

        val roundTripped = Diagnostic.fromProblem(fromModel)
        assertEquals("js-analyzer", roundTripped.source)
        assertTrue(roundTripped.tags.contains(DiagnosticTag.UNNECESSARY))
        assertTrue(roundTripped.tags.contains(DiagnosticTag.DEPRECATED))
    }

    @Test
    fun canonicalDeduplicationMergesDifferentSourcesAndPrefersHigherSeverityAndRichData() {
        val fastWarn = Problem(
            testFile,
            5,
            3,
            4,
            "Duplicate key 'a'",
            Problem.Severity.WARNING,
            "JSON_DUPLICATE_KEY",
            "syntax-rule",
            null,
            false,
            false
        )
        val slowErrorWithData = Problem(
            testFile,
            5,
            3,
            4,
            "Duplicate key 'a'",
            Problem.Severity.ERROR,
            "JSON_DUPLICATE_KEY",
            "json-lsp",
            mapOf("key" to "a"),
            false,
            false
        )

        DiagnosticEngine.updateFastLane(testUri, listOf(fastWarn))
        val merged = DiagnosticEngine.updateSlowLane(testUri, listOf(slowErrorWithData))

        assertEquals(1, merged.size)
        val winner = merged[0]
        assertEquals(Problem.Severity.ERROR, winner.severity)
        assertEquals("json-lsp", winner.source)
        assertNotNull(winner.data)
    }

    @Test
    fun workspaceEditResourceOperationsAndIsEmptySemantics() {
        val emptyEdit = WorkspaceEdit()
        assertTrue(emptyEdit.isEmpty)

        val folderOp = ResourceOperation.CreateFolder("file:///project/src/utils")
        val fileOp = ResourceOperation.CreateFile(
            uri = "file:///project/src/utils/helper.js",
            initialContent = "export function helper() {}\n",
            openAfterCreate = true
        )
        val deleteOp = ResourceOperation.DeleteFile("file:///project/src/old.js")

        emptyEdit.withResourceOperation(folderOp)
            .withResourceOperation(fileOp)
            .withResourceOperation(deleteOp)

        assertFalse(emptyEdit.isEmpty)
        assertEquals(3, emptyEdit.resourceOperations.size)
        assertTrue(emptyEdit.resourceOperations[0] is ResourceOperation.CreateFolder)
        assertTrue(emptyEdit.resourceOperations[1] is ResourceOperation.CreateFile)
        assertTrue(emptyEdit.resourceOperations[2] is ResourceOperation.DeleteFile)

        val textOnlyEdit = WorkspaceEdit(
            mapOf("file:///project/src/main.js" to listOf(TextEdit(LspRange(0, 0, 0, 0), "// header\n")))
        )
        assertFalse(textOnlyEdit.isEmpty)
        assertTrue(textOnlyEdit.resourceOperations.isEmpty())
    }

    @Test
    fun cancelledTokenDoesNotOverwriteCachedLaneAndShiftCachedProblemsTracksEdits() {
        val initial = Problem(testFile, 4, 10, 3, "Undeclared 'foo'", Problem.Severity.ERROR, "JS_UNDEFINED_VARIABLE")
        DiagnosticEngine.updateSlowLane(testUri, listOf(initial))

        val cancelledToken = CancellationToken()
        cancelledToken.cancel()
        val afterCancelled = DiagnosticEngine.updateSlowLane(testUri, emptyList(), cancelledToken)
        assertEquals(1, afterCancelled.size)

        // Insert 2 lines above line 4 -> shifts problem from line 4 to line 6
        DiagnosticCollector.shiftCachedProblemsOnEdit(testUri, 2, 1, 2, 0)
        val shifted = DiagnosticEngine.getMergedProblems(testUri)
        assertEquals(1, shifted.size)
        assertEquals(6, shifted[0].line)

        // Edit inside the problem span (line 6, col 11) -> evicts stale problem
        DiagnosticCollector.shiftCachedProblemsOnEdit(testUri, 6, 11, 0, 1)
        val evicted = DiagnosticEngine.getMergedProblems(testUri)
        assertTrue(evicted.isEmpty())
    }
}
