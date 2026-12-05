package com.cocode.vcode.ide.core.diagnostic

import com.cocode.vcode.ide.core.diagnostic.analyzers.CssDiagnosticAnalyzer
import com.cocode.vcode.ide.core.diagnostic.analyzers.JsTsDiagnosticAnalyzer
import com.cocode.vcode.ide.core.diagnostic.analyzers.JsonDiagnosticAnalyzer
import com.cocode.vcode.ide.core.diagnostic.analyzers.MarkdownDiagnosticAnalyzer
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity
import com.cocode.vcode.ide.core.lsp.model.DiagnosticTag
import com.cocode.vcode.ide.core.service.TextSnapshot
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LanguageDiagnosticsSuiteTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun jsAnalyzerEmitsInfoForLooseEqualityAndConsole() {
        val code = "const a = 1;\nif (a == 2) {\n  console.log(a);\n}\n"
        val snap = TextSnapshot("file:///proj/app.js", 1, "javascript", code)
        val diags = JsTsDiagnosticAnalyzer().analyzeSlow(snap, null)

        assertTrue(diags.any { it.code == "JS_LOOSE_EQUALITY" && it.severity == DiagnosticSeverity.INFORMATION })
        assertTrue(diags.any { it.code == "JS_CONSOLE_STATEMENT" && it.severity == DiagnosticSeverity.INFORMATION })
    }

    @Test
    fun cssAnalyzerEmitsUnknownPropertySuggestionAndUnusedVarTag() {
        val css = ":root { --unused-var: #fff; }\n.btn { colr: red; }\n"
        val snap = TextSnapshot("file:///proj/style.css", 1, "css", css)
        val diags = CssDiagnosticAnalyzer().analyzeSlow(snap, null)

        val unknown = diags.firstOrNull { it.code == "CSS_UNKNOWN_PROPERTY" }
        assertTrue(unknown != null && unknown.severity == DiagnosticSeverity.WARNING)
        val unusedVar = diags.firstOrNull { it.code == "CSS_VAR_UNUSED" }
        assertTrue(unusedVar != null && unusedVar.tags.contains(DiagnosticTag.UNNECESSARY))
    }

    @Test
    fun jsonAndJsoncRulesRespectCommentsAndDuplicateKeys() {
        val json = "{\n  \"a\": 1,\n  \"a\": 2\n}"
        val jsonDiags = JsonDiagnosticAnalyzer().analyzeSlow(TextSnapshot("file:///proj/data.json", 1, "json", json), null)
        assertTrue(jsonDiags.any { it.code == "JSON_DUPLICATE_KEY" })

        val jsonc = "{\n  // comment\n  \"a\": 1,\n}"
        val jsoncDiags = JsonDiagnosticAnalyzer().analyzeSlow(TextSnapshot("file:///proj/tsconfig.json", 1, "json", jsonc), null)
        assertTrue(jsoncDiags.none { it.message.contains("Comments are not permitted") })
    }

    @Test
    fun markdownAnalyzerEnrichesBrokenLinkWithMissingFileData() {
        val dir = tempFolder.newFolder("md-suite")
        val mdFile = File(dir, "README.md")
        val md = "# Title\n\nSee [Guide](docs/missing.md).\n"
        mdFile.writeText(md)

        val diags = MarkdownDiagnosticAnalyzer().analyzeSlow(TextSnapshot(mdFile.absolutePath, 1, "markdown", md), null)
        val broken = diags.firstOrNull { it.code == "MD_BROKEN_LINK" }
        assertTrue(broken != null && broken.data is Map<*, *>)
        val data = broken!!.data as Map<*, *>
        assertTrue(data["targetPath"] == "docs/missing.md")
        assertTrue(data.containsKey("missingParentDirUri"))
    }
}
