package com.cocode.vcode.ide.core.lsp.index

import com.cocode.vcode.ide.core.language.js.JsCrossFileGraphExtractor
import com.cocode.vcode.ide.core.language.js.JsLexer
import com.cocode.vcode.ide.core.language.js.JsParser
import com.cocode.vcode.ide.core.service.TextSnapshot
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

class CrossFileUsageGraphTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var projectDir: File
    private lateinit var coordinator: WorkspaceIndexCoordinator

    @Before
    fun setUp() {
        projectDir = tempFolder.newFolder("cross-file-proj")
        coordinator = WorkspaceIndexService.getInstance().coordinator
        coordinator.clear()
        coordinator.projectRoot = projectDir.absolutePath
    }

    @After
    fun tearDown() {
        coordinator.clear()
    }

    private fun indexLive(file: File, code: String) {
        val snap = TextSnapshot(file.absolutePath, 1, "javascript", code)
        val tokens = JsLexer.tokenize(code)
        val tree = JsParser.parseFull(code, tokens)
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
    fun unimportedExportAndLocalUnusedAreNotConsumedExternally() {
        val fileA = File(projectDir, "a.js").apply { writeText("") }
        indexLive(fileA, "const localUnused = 1;\nexport const exportedUnused = 2;\n")

        assertFalse(coordinator.isExportedSymbolConsumedExternally(fileA.absolutePath, "localUnused", false))
        assertFalse(coordinator.isExportedSymbolConsumedExternally(fileA.absolutePath, "exportedUnused", false))
    }

    @Test
    fun exportedVariableImportedInFileBIsConsumedEvenIfUnusedInFileB() {
        val fileA = File(projectDir, "a.js").apply { writeText("") }
        val fileB = File(projectDir, "b.js").apply { writeText("") }

        indexLive(fileA, "export const foo = 42;\nexport const bar = 99;\n")
        indexLive(fileB, "import { foo } from './a';\n// foo not referenced further in b.js\n")

        assertTrue(coordinator.isExportedSymbolConsumedExternally(fileA.absolutePath, "foo", false))
        assertFalse(coordinator.isExportedSymbolConsumedExternally(fileA.absolutePath, "bar", false))

        val bImports = coordinator.crossFileUsageGraph.getFileImports(fileB.absolutePath)
        assertNotNull(bImports)
        assertEquals(1, bImports!!.edges.size)
        assertTrue(bImports.edges[0].importedNames.contains("foo"))
    }

    @Test
    fun barrelReExportDefaultNamespaceCommonJsAndClassicGlobals() {
        val leaf = File(projectDir, "leaf.js").apply { writeText("") }
        val barrel = File(projectDir, "index.js").apply { writeText("") }
        val consumer = File(projectDir, "consumer.js").apply { writeText("") }
        val cjsMod = File(projectDir, "cjs.js").apply { writeText("") }
        val cjsUser = File(projectDir, "cjsUser.js").apply { writeText("") }
        val classic1 = File(projectDir, "classic1.js").apply { writeText("") }
        val classic2 = File(projectDir, "classic2.js").apply { writeText("") }

        indexLive(leaf, "export const alpha = 1;\nexport default function mainFn() {}\n")
        indexLive(barrel, "export { alpha } from './leaf';\nexport * from './leaf';\n")
        indexLive(consumer, "import { alpha } from './index';\nimport * as ns from './leaf';\n")

        assertTrue(coordinator.isExportedSymbolConsumedExternally(leaf.absolutePath, "alpha", false))
        assertTrue(coordinator.isExportedSymbolConsumedExternally(leaf.absolutePath, "mainFn", true))

        indexLive(cjsMod, "module.exports = { helper: () => 1 };\n")
        indexLive(cjsUser, "const { helper } = require('./cjs');\n")
        assertTrue(coordinator.isExportedSymbolConsumedExternally(cjsMod.absolutePath, "helper", false))

        indexLive(classic1, "function sharedGlobal() { return 1; }\n")
        indexLive(classic2, "const x = sharedGlobal();\n")
        assertTrue(coordinator.isExportedSymbolConsumedExternally(classic1.absolutePath, "sharedGlobal", false))
    }

    @Test
    fun liveInvalidationFiresForFileAWhenFileBEditsImports() {
        val fileA = File(projectDir, "a.js").apply {
            writeText("export const foo = 1;\n")
        }
        val fileB = File(projectDir, "b.js").apply {
            writeText("import { foo } from './a';\n")
        }

        val invalidated = CopyOnWriteArrayList<Set<String>>()
        val listener = CrossFileInvalidationListener { uris -> invalidated.add(uris) }
        coordinator.addCrossFileInvalidationListener(listener)
        try {
            coordinator.indexFile(fileA)
            coordinator.indexFile(fileB)
            invalidated.clear()

            // Remove the import from File B and re-index File B
            fileB.writeText("// import removed\n")
            coordinator.indexFile(fileB)

            val canonA = CrossFileUsageGraph.canonicalize(fileA.absolutePath)!!
            assertTrue(
                "Expected File A ($canonA) to be invalidated, got: $invalidated",
                invalidated.any { set -> set.contains(canonA) }
            )
            assertFalse(coordinator.isExportedSymbolConsumedExternally(fileA.absolutePath, "foo", false))
        } finally {
            coordinator.removeCrossFileInvalidationListener(listener)
        }
    }
}
