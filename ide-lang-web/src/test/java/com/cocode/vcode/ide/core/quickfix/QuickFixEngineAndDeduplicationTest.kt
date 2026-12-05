package com.cocode.vcode.ide.core.quickfix

import com.cocode.vcode.ide.core.language.api.LanguageHub
import com.cocode.vcode.ide.core.language.web.WebLanguagePack
import com.cocode.vcode.ide.core.lsp.model.CodeAction
import com.cocode.vcode.ide.core.lsp.model.CodeActionKind
import com.cocode.vcode.ide.core.lsp.model.Diagnostic
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity
import com.cocode.vcode.ide.core.lsp.model.LspPosition
import com.cocode.vcode.ide.core.lsp.model.LspRange
import com.cocode.vcode.ide.core.lsp.model.ResourceOperation
import com.cocode.vcode.ide.core.lsp.model.TextEdit
import com.cocode.vcode.ide.core.lsp.model.WorkspaceEdit
import com.cocode.vcode.ide.core.platform.IdeStringProvider
import com.cocode.vcode.ide.core.service.TextSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class QuickFixEngineAndDeduplicationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val strings = IdeStringProvider.fallback()

    @Before
    fun setUp() {
        WebLanguagePack.registerAll(LanguageHub.getInstance())
    }

    private fun diag(
        range: LspRange,
        severity: DiagnosticSeverity,
        code: String,
        source: String,
        message: String,
        data: Any? = null
    ) = Diagnostic(range, severity, code, source, message, null, data)

    private fun provide(snap: TextSnapshot, diagnostic: Diagnostic): List<CodeAction> =
        QuickFixEngine.provideQuickFixes(snap, null, listOf(diagnostic), strings, null)

    @Test
    fun deduplicateActionsRemovesIdenticalTitleAndEditFingerprints() {
        val uri = "file:///workspace/app.js"
        val range = LspRange(LspPosition(0, 0), LspPosition(0, 4))
        val edit1 = WorkspaceEdit(mapOf(uri to listOf(TextEdit(range, "color"))))
        val edit2 = WorkspaceEdit(mapOf(uri to listOf(TextEdit(range, "color"))))
        val edit3 = WorkspaceEdit(mapOf(uri to listOf(TextEdit(range, "column"))))

        val actions = listOf(
            CodeAction("Change to 'color'", CodeActionKind.QUICKFIX, edit1),
            CodeAction("  change to 'color' ", CodeActionKind.QUICKFIX, edit2),
            CodeAction("Change to 'column'", CodeActionKind.QUICKFIX, edit3)
        )

        val deduped = QuickFixEngine.deduplicateActions(actions)
        assertEquals(2, deduped.size)
        assertEquals("Change to 'color'", deduped[0].title)
        assertEquals("Change to 'column'", deduped[1].title)
    }

    @Test
    fun zeroDuplicatesAcrossCoreDiagnosticCodes() {
        val mdSnap = TextSnapshot("file:///ws/README.md", 1, "markdown", "See [Guide](./docs/guide.md).")
        val mdDiag = diag(
            LspRange(LspPosition(0, 4), LspPosition(0, 28)),
            DiagnosticSeverity.WARNING,
            "MD_BROKEN_LINK",
            "markdown",
            "Broken link",
            mapOf("targetPath" to "./docs/guide.md", "rawPath" to "./docs/guide.md")
        )
        val mdFixes = provide(mdSnap, mdDiag)
        assertEquals(mdFixes.map { it.title.trim().lowercase() }.distinct().size, mdFixes.size)
        assertTrue(mdFixes.any { it.title == "Create missing file './docs/guide.md'" })

        val jsonSnap = TextSnapshot("file:///ws/pkg.json", 1, "json", "{\n  \"foo\": 1,\n  \"foo\": 2\n}")
        val jsonDiag = diag(
            LspRange(LspPosition(2, 2), LspPosition(2, 7)),
            DiagnosticSeverity.WARNING,
            "JSON_DUPLICATE_KEY",
            "json",
            "Duplicate key 'foo'",
            mapOf("key" to "foo")
        )
        val jsonFixes = provide(jsonSnap, jsonDiag)
        assertEquals(jsonFixes.map { it.title.trim().lowercase() }.distinct().size, jsonFixes.size)
        assertTrue(jsonFixes.any { it.title == "Remove duplicate key 'foo'" })

        val htmlSnap = TextSnapshot("file:///ws/index.html", 1, "html", "<div><span>hi</span>")
        val htmlDiag = diag(
            LspRange(LspPosition(0, 0), LspPosition(0, 5)),
            DiagnosticSeverity.WARNING,
            "HTML_UNCLOSED_TAG",
            "html",
            "Unclosed tag <div>",
            mapOf("tag" to "div")
        )
        val htmlFixes = provide(htmlSnap, htmlDiag)
        assertEquals(htmlFixes.map { it.title.trim().lowercase() }.distinct().size, htmlFixes.size)
        assertTrue(htmlFixes.any { it.title == "Insert closing tag </div>" })

        val jsSnap = TextSnapshot("file:///ws/app.js", 1, "javascript", "import { unused } from './a.js';\n")
        val jsDiag = diag(
            LspRange(LspPosition(0, 9), LspPosition(0, 15)),
            DiagnosticSeverity.WARNING,
            "JS_UNUSED_IMPORT",
            "javascript",
            "Unused import 'unused'"
        )
        val jsFixes = provide(jsSnap, jsDiag)
        assertEquals(jsFixes.map { it.title.trim().lowercase() }.distinct().size, jsFixes.size)
        assertTrue(jsFixes.isNotEmpty())
    }

    @Test
    fun jsUnusedImportRemovesSingleSpecifierOrWholeStatement() {
        val partialCode = "import { used, unused } from './helpers.js';\nconsole.log(used);\n"
        val partialSnap = TextSnapshot("file:///ws/partial.js", 1, "javascript", partialCode)
        val partialDiag = diag(
            LspRange(LspPosition(0, 15), LspPosition(0, 21)),
            DiagnosticSeverity.WARNING,
            "JS_UNUSED_IMPORT",
            "javascript",
            "Unused import 'unused'"
        )
        val partialFixes = provide(partialSnap, partialDiag)
        val partialRemove = partialFixes.firstOrNull { it.edit?.changes?.isNotEmpty() == true }
        assertNotNull(partialRemove)
        val partialEdit = partialRemove!!.edit!!.changes[partialSnap.uri]!!.first()
        val patchedPartial = applyLineEdit(partialCode, partialEdit)
        assertTrue(patchedPartial.contains("used"))
        assertFalse(patchedPartial.contains("unused"))

        val soleCode = "import { onlyUnused } from './helpers.js';\nconst a = 1;\n"
        val soleSnap = TextSnapshot("file:///ws/sole.js", 1, "javascript", soleCode)
        val soleDiag = diag(
            LspRange(LspPosition(0, 9), LspPosition(0, 19)),
            DiagnosticSeverity.WARNING,
            "JS_UNUSED_IMPORT",
            "javascript",
            "Unused import 'onlyUnused'"
        )
        val soleFixes = provide(soleSnap, soleDiag)
        val soleRemove = soleFixes.firstOrNull { it.edit?.changes?.isNotEmpty() == true }
        assertNotNull(soleRemove)
        val soleEdit = soleRemove!!.edit!!.changes[soleSnap.uri]!!.first()
        val patchedSole = applyLineEdit(soleCode, soleEdit)
        assertFalse(patchedSole.contains("onlyUnused"))
        assertTrue(patchedSole.contains("const a = 1;"))
    }

    @Test
    fun jsMissingModuleGeneratesCreateFolderAndCreateFileWithExportStubs() {
        val dir = tempFolder.newFolder("js-missing-mod")
        val appFile = File(dir, "app.js")
        val code = "import { sum, multiply } from './utils/math.js';\nconsole.log(sum(1, 2), multiply(2, 3));\n"
        val snap = TextSnapshot(appFile.toURI().toString(), 1, "javascript", code)
        val targetUri = File(dir, "utils/math.js").toURI().toString()
        val parentDirUri = File(dir, "utils").toURI().toString()
        val diag = diag(
            LspRange(LspPosition(0, 30), LspPosition(0, 47)),
            DiagnosticSeverity.ERROR,
            "JS_MISSING_MODULE",
            "javascript",
            "Cannot find module './utils/math.js'",
            mapOf(
                "rawPath" to "./utils/math.js",
                "resolvedTargetUri" to targetUri,
                "missingParentDirUri" to parentDirUri,
                "importedSymbols" to listOf("sum", "multiply")
            )
        )

        val fixes = provide(snap, diag)
        val createFix = fixes.firstOrNull { action ->
            action.edit?.resourceOperations?.any { it is ResourceOperation.CreateFile } == true
        }
        assertNotNull(createFix)

        val ops = createFix!!.edit!!.resourceOperations
        assertTrue(ops.any { it is ResourceOperation.CreateFolder && it.uri.contains("utils") })
        val createFile = ops.filterIsInstance<ResourceOperation.CreateFile>().first()
        assertTrue(createFile.uri.endsWith("math.js"))
        assertTrue(createFile.initialContent.contains("export function sum"))
        assertTrue(createFile.initialContent.contains("export function multiply"))
    }

    @Test
    fun htmlMissingLinkedFileGeneratesCreateFolderAndCreateFile() {
        val dir = tempFolder.newFolder("html-missing-link")
        val htmlFile = File(dir, "index.html")
        val code = "<html><head><script src=\"./scripts/app.js\"></script></head></html>"
        val snap = TextSnapshot(htmlFile.toURI().toString(), 1, "html", code)
        val targetUri = File(dir, "scripts/app.js").toURI().toString()
        val parentDirUri = File(dir, "scripts").toURI().toString()
        val diag = diag(
            LspRange(LspPosition(0, 25), LspPosition(0, 41)),
            DiagnosticSeverity.WARNING,
            "HTML_MISSING_LINKED_FILE",
            "html",
            "Linked file './scripts/app.js' not found",
            mapOf(
                "rawPath" to "./scripts/app.js",
                "resolvedTargetUri" to targetUri,
                "missingParentDirUri" to parentDirUri
            )
        )

        val fixes = provide(snap, diag)
        val createFix = fixes.firstOrNull { action ->
            action.edit?.resourceOperations?.any { it is ResourceOperation.CreateFile } == true
        }
        assertNotNull(createFix)
        val ops = createFix!!.edit!!.resourceOperations
        assertTrue(ops.any { it is ResourceOperation.CreateFolder && it.uri.contains("scripts") })
        assertTrue(ops.any { it is ResourceOperation.CreateFile && it.uri.endsWith("app.js") })
    }

    @Test
    fun htmlEmbeddedCssAndJsQuickFixesRemapToHostHtmlUriWithoutDuplicates() {
        val html = """
            <html>
            <head>
            <style>
            .box { colr: red; }
            </style>
            </head>
            <body>
            <script>
            const unusedVar = 42;
            </script>
            </body>
            </html>
        """.trimIndent()
        val hostUri = "file:///workspace/index.html"
        val snap = TextSnapshot(hostUri, 1, "html", html)

        val cssCol = html.lines()[3].indexOf("colr")
        val cssDiag = diag(
            LspRange(LspPosition(3, cssCol), LspPosition(3, cssCol + 4)),
            DiagnosticSeverity.WARNING,
            "CSS_UNKNOWN_PROPERTY",
            "css",
            "Unknown CSS property 'colr'",
            mapOf("suggestedProperty" to "color")
        )
        val cssFixes = provide(snap, cssDiag)
        assertTrue(cssFixes.isNotEmpty())
        assertTrue(cssFixes.any { it.title == "Change to 'color'" })
        cssFixes.forEach { action ->
            val keys = action.edit?.changes?.keys ?: emptySet()
            assertTrue("Expected host URI mapping, got $keys", keys.all { it == hostUri })
        }
        assertEquals(cssFixes.map { it.title.trim().lowercase() }.distinct().size, cssFixes.size)

        val jsCol = html.lines()[8].indexOf("unusedVar")
        val jsDiag = diag(
            LspRange(LspPosition(8, jsCol), LspPosition(8, jsCol + 9)),
            DiagnosticSeverity.WARNING,
            "JS_UNUSED_VARIABLE",
            "javascript",
            "Unused variable 'unusedVar'"
        )
        val jsFixes = provide(snap, jsDiag)
        assertTrue(jsFixes.isNotEmpty())
        jsFixes.forEach { action ->
            val keys = action.edit?.changes?.keys ?: emptySet()
            assertTrue("Expected host URI mapping, got $keys", keys.all { it == hostUri })
        }
        assertEquals(jsFixes.map { it.title.trim().lowercase() }.distinct().size, jsFixes.size)
    }

    private fun applyLineEdit(source: String, edit: TextEdit): String {
        val lineStarts = mutableListOf(0)
        for (i in source.indices) {
            if (source[i] == '\n') lineStarts.add(i + 1)
        }
        val startOffset = lineStarts[edit.range.start.line] + edit.range.start.character
        val endOffset = lineStarts[edit.range.end.line] + edit.range.end.character
        return source.substring(0, startOffset) + edit.newText + source.substring(endOffset)
    }
}
