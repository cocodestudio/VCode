package com.cocode.vcode.ide.core.diagnostic

import com.cocode.vcode.ide.core.diagnostic.analyzers.JsTsDiagnosticAnalyzer
import com.cocode.vcode.ide.core.lsp.index.CrossFileUsageGraph
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexCoordinator
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService
import com.cocode.vcode.ide.core.lsp.model.DiagnosticTag
import com.cocode.vcode.ide.core.language.js.JsCrossFileGraphExtractor
import com.cocode.vcode.ide.core.language.js.JsLexer
import com.cocode.vcode.ide.core.language.js.JsParser
import com.cocode.vcode.ide.core.service.TextSnapshot
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CrossFileUnusedDiagnosticsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var projectDir: File
    private lateinit var coordinator: WorkspaceIndexCoordinator
    private val analyzer = JsTsDiagnosticAnalyzer()

    @Before
    fun setUp() {
        projectDir = tempFolder.newFolder("unused-diags-proj")
        coordinator = WorkspaceIndexService.getInstance().coordinator
        coordinator.clear()
        coordinator.projectRoot = projectDir.absolutePath
    }

    @After
    fun tearDown() {
        coordinator.clear()
    }

    private fun updateFileInGraph(file: File, code: String) {
        file.writeText(code)
        val snap = TextSnapshot(file.absolutePath, 1, "javascript", code)
        val tree = JsParser.parseFull(code, JsLexer.tokenize(code))
        val extracted = JsCrossFileGraphExtractor.extract(file.absolutePath, code, tree)
        coordinator.updateDocument(snap)
        coordinator.crossFileUsageGraph.updateFile(
            file.absolutePath,
            extracted.exports,
            extracted.imports
        ) { fromUri, spec ->
            CrossFileUsageGraph.resolveRelativeModule(fromUri, spec) { candidate ->
                File(candidate).exists() || coordinator.hasDocument(File(candidate))
            }
        }
    }

    @Test
    fun localUnusedVarInFileAIsFlaggedUnnecessary() {
        val fileA = File(projectDir, "a.js")
        val codeA = "function test() {\n  const localUnused = 42;\n  return 1;\n}\ntest();\n"
        updateFileInGraph(fileA, codeA)

        val diags = analyzer.analyzeSlow(TextSnapshot(fileA.absolutePath, 1, "javascript", codeA), null)
        val unused = diags.filter { it.code == "JS_UNUSED_VARIABLE" }
        assertTrue("Expected JS_UNUSED_VARIABLE for localUnused", unused.any { it.message.contains("localUnused") })
        assertTrue("Expected DiagnosticTag.UNNECESSARY", unused.all { it.tags.contains(DiagnosticTag.UNNECESSARY) })
    }

    @Test
    fun exportedVarUsedInFileBHasZeroUnusedInBothFiles() {
        val fileA = File(projectDir, "a.js")
        val fileB = File(projectDir, "b.js")
        val codeA = "export const x = 1;\n"
        val codeB = "import { x } from './a.js';\nconsole.log(x);\n"

        updateFileInGraph(fileA, codeA)
        updateFileInGraph(fileB, codeB)

        val diagsA = analyzer.analyzeSlow(TextSnapshot(fileA.absolutePath, 1, "javascript", codeA), null)
        val diagsB = analyzer.analyzeSlow(TextSnapshot(fileB.absolutePath, 1, "javascript", codeB), null)

        assertFalse(diagsA.any { it.code == "JS_UNUSED_VARIABLE" || it.code == "JS_UNUSED_IMPORT" })
        assertFalse(diagsB.any { it.code == "JS_UNUSED_VARIABLE" || it.code == "JS_UNUSED_IMPORT" })
    }

    @Test
    fun exportedVarImportedButUnusedInFileBClearsFileAAndFlagsFileB() {
        val fileA = File(projectDir, "a.js")
        val fileB = File(projectDir, "b.js")
        val codeA = "export const x = 1;\n"
        val codeB = "import { x } from './a.js';\n"

        updateFileInGraph(fileA, codeA)
        updateFileInGraph(fileB, codeB)

        val diagsA = analyzer.analyzeSlow(TextSnapshot(fileA.absolutePath, 1, "javascript", codeA), null)
        val diagsB = analyzer.analyzeSlow(TextSnapshot(fileB.absolutePath, 1, "javascript", codeB), null)

        assertFalse("File A should have 0 unused warnings", diagsA.any { it.code == "JS_UNUSED_VARIABLE" })
        val unusedImport = diagsB.firstOrNull { it.code == "JS_UNUSED_IMPORT" }
        assertTrue("File B should flag JS_UNUSED_IMPORT for x", unusedImport != null && unusedImport.message.contains("x"))
        assertTrue(unusedImport!!.tags.contains(DiagnosticTag.UNNECESSARY))

        // Removing import from File B updates cross-file graph immediately
        updateFileInGraph(fileB, "// removed\n")
        assertFalse(coordinator.isExportedSymbolConsumedExternally(fileA.absolutePath, "x", false))
    }
}
