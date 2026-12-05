package com.cocode.vcode.ide.core.diagnostic

import com.cocode.vcode.ide.core.diagnostic.analyzers.SyntaxMessageFormatter
import com.cocode.vcode.ide.core.lsp.model.Diagnostic
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity
import com.cocode.vcode.ide.core.lsp.model.LspPosition
import com.cocode.vcode.ide.core.lsp.model.LspRange
import com.cocode.vcode.ide.core.platform.IdeStringProvider
import com.cocode.vcode.ide.core.quickfix.CssQuickFixProvider
import com.cocode.vcode.ide.core.quickfix.HtmlQuickFixProvider
import com.cocode.vcode.ide.core.quickfix.JsTsQuickFixProvider
import com.cocode.vcode.ide.core.quickfix.JsonQuickFixProvider
import com.cocode.vcode.ide.core.quickfix.MarkdownQuickFixProvider
import com.cocode.vcode.ide.core.quickfix.QuickFixEngine
import com.cocode.vcode.ide.core.service.TextSnapshot
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyntaxMessageFormatterAndQuickFixCoverageTest {

    private val stringProvider = IdeStringProvider.fallback()

    private fun registerAllProviders(): QuickFixEngine {
        QuickFixEngine.registerProvider(JsTsQuickFixProvider())
        QuickFixEngine.registerProvider(HtmlQuickFixProvider())
        QuickFixEngine.registerProvider(CssQuickFixProvider())
        QuickFixEngine.registerProvider(JsonQuickFixProvider())
        QuickFixEngine.registerProvider(MarkdownQuickFixProvider())
        return QuickFixEngine
    }

    @Test
    fun syntaxMessageFormatterProducesActionableMessagesAcrossAll6Languages() {
        val cases = listOf(
            Triple("javascript", "const x = obj.", LspPosition(0, 13)),
            Triple("javascript", "const x = ;", LspPosition(0, 10)),
            Triple("javascript", "if () {}", LspPosition(0, 3)),
            Triple("typescript", "const fn = (a: string => {}", LspPosition(0, 21)),
            Triple("html", "<div class=\"box\"", LspPosition(0, 16)),
            Triple("css", ".card { color: red ", LspPosition(0, 18)),
            Triple("json", "{ \"a\" 1 }", LspPosition(0, 6)),
            Triple("markdown", "# Heading", LspPosition(0, 8))
        )

        for ((lang, src, pos) in cases) {
            val msg = SyntaxMessageFormatter.format(
                lang, src, pos.line, pos.character, pos.line, pos.character + 1, isMissing = true
            )
            assertFalse("Bare 'Syntax error' for $lang ($src): $msg", msg.equals("Syntax error", ignoreCase = true))
            assertFalse("Bare missing element for $lang ($src): $msg", msg.equals("Syntax error: missing element", ignoreCase = true))
            assertFalse("Vague near '.' for $lang ($src): $msg", msg.equals("Syntax error near '.'", ignoreCase = true))
            assertTrue("Expected descriptive message for $lang: $msg", msg.length >= 12)
        }
    }

    @Test
    fun deterministicQuickFixesCoverAllProvidersWithoutDuplicates() {
        val engine = registerAllProviders()

        // JS: const reassignment + console.log
        val jsCode = "const a = 1;\na = 2;\nconsole.log(a);\n"
        val jsSnap = TextSnapshot("file:///test.js", 1, "javascript", jsCode)
        val jsFixes = engine.provideQuickFixes(
            jsSnap,
            null,
            listOf(
                Diagnostic(LspRange(1, 0, 1, 1), DiagnosticSeverity.ERROR, "JS_CONST_REASSIGNMENT", "js", "Assignment to constant variable 'a'"),
                Diagnostic(LspRange(2, 0, 2, 14), DiagnosticSeverity.INFORMATION, "JS_CONSOLE_STATEMENT", "js", "Unexpected 'console.log()' statement")
            ),
            stringProvider,
            null
        )
        assertTrue(jsFixes.any { it.title.contains("const") && it.title.contains("let") })
        assertTrue(jsFixes.any { it.title.contains("Remove console statement") })

        // TS: : any -> : unknown and non-null assertion !
        val tsCode = "const x: any = y!;\n"
        val tsSnap = TextSnapshot("file:///test.ts", 1, "typescript", tsCode)
        val tsFixes = engine.provideQuickFixes(
            tsSnap,
            null,
            listOf(
                Diagnostic(LspRange(0, 9, 0, 12), DiagnosticSeverity.WARNING, "TS_EXPLICIT_ANY", "ts", "Unexpected 'any'"),
                Diagnostic(LspRange(0, 15, 0, 17), DiagnosticSeverity.WARNING, "TS_NON_NULL_ASSERTION", "ts", "Forbidden non-null assertion")
            ),
            stringProvider,
            null
        )
        assertTrue(tsFixes.any { it.title.contains("unknown") })
        assertTrue(tsFixes.any { it.title.contains("non-null assertion") })

        // HTML: lang, viewport, title, void closing, duplicate attr
        val htmlCode = "<html><head></head><body><br></br><div id=\"a\" id=\"b\"></div></body></html>"
        val htmlSnap = TextSnapshot("file:///test.html", 1, "html", htmlCode)
        val htmlFixes = engine.provideQuickFixes(
            htmlSnap,
            null,
            listOf(
                Diagnostic(LspRange(0, 0, 0, 6), DiagnosticSeverity.WARNING, "HTML_MISSING_LANG", "html", "Missing lang"),
                Diagnostic(LspRange(0, 6, 0, 12), DiagnosticSeverity.WARNING, "HTML_MISSING_VIEWPORT", "html", "Missing viewport"),
                Diagnostic(LspRange(0, 6, 0, 12), DiagnosticSeverity.WARNING, "HTML_MISSING_TITLE", "html", "Missing <title>"),
                Diagnostic(LspRange(0, 29, 0, 34), DiagnosticSeverity.ERROR, "HTML_VOID_ELEMENT_CLOSING", "html", "Void element"),
                Diagnostic(LspRange(0, 46, 0, 52), DiagnosticSeverity.WARNING, "HTML_DUPLICATE_ATTR", "html", "Duplicate attribute")
            ),
            stringProvider,
            null
        )
        assertTrue(htmlFixes.any { it.title.contains("lang=\"en\"") })
        assertTrue(htmlFixes.any { it.title.contains("viewport") })
        assertTrue(htmlFixes.any { it.title.contains("title") })
        assertTrue(htmlFixes.any { it.title.contains("void element") })
        assertTrue(htmlFixes.any { it.title.contains("duplicate attribute") })

        // CSS: !important, unused var
        val cssCode = ":root { --dead: 1px; }\n.a { color: red !important; }\n"
        val cssSnap = TextSnapshot("file:///test.css", 1, "css", cssCode)
        val cssFixes = engine.provideQuickFixes(
            cssSnap,
            null,
            listOf(
                Diagnostic(LspRange(0, 8, 0, 20), DiagnosticSeverity.WARNING, "CSS_VAR_UNUSED", "css", "Unused CSS custom property"),
                Diagnostic(LspRange(1, 16, 1, 26), DiagnosticSeverity.WARNING, "CSS_IMPORTANT_USAGE", "css", "Avoid !important")
            ),
            stringProvider,
            null
        )
        assertTrue(cssFixes.any { it.title.contains("unused CSS variable") })
        assertTrue(cssFixes.any { it.title.contains("!important") })

        // JSON: comment removal
        val jsonCode = "{\n  // comment\n  \"a\": 1\n}\n"
        val jsonSnap = TextSnapshot("file:///test.json", 1, "json", jsonCode)
        val jsonFixes = engine.provideQuickFixes(
            jsonSnap,
            null,
            listOf(Diagnostic(LspRange(1, 2, 1, 12), DiagnosticSeverity.ERROR, "JSON_COMMENTS_DISALLOWED", "json", "Comments are not allowed in JSON")),
            stringProvider,
            null
        )
        assertTrue(jsonFixes.any { it.title == "Remove comment" })

        // Markdown: trailing whitespace, hard tab, empty blockquote, heading increment, missing alt, raw URL
        val mdCode = "# H1\n### H3\n\tindented  \n>\n![](img.png)\nhttps://example.com\n"
        val mdSnap = TextSnapshot("file:///test.md", 1, "markdown", mdCode)
        val mdFixes = engine.provideQuickFixes(
            mdSnap,
            null,
            listOf(
                Diagnostic(LspRange(1, 0, 1, 6), DiagnosticSeverity.WARNING, "MD_HEADING_INCREMENT", "markdown", "Heading level skipped", null, mapOf("expectedLevel" to 2)),
                Diagnostic(LspRange(2, 0, 2, 1), DiagnosticSeverity.WARNING, "MD_HARD_TAB", "markdown", "Hard tab"),
                Diagnostic(LspRange(2, 9, 2, 11), DiagnosticSeverity.INFORMATION, "MD_TRAILING_WHITESPACE", "markdown", "Trailing whitespace"),
                Diagnostic(LspRange(3, 0, 3, 1), DiagnosticSeverity.INFORMATION, "MD_EMPTY_BLOCKQUOTE", "markdown", "Empty blockquote"),
                Diagnostic(LspRange(4, 0, 4, 12), DiagnosticSeverity.WARNING, "MD_MISSING_IMAGE_ALT", "markdown", "Image missing alt text"),
                Diagnostic(LspRange(5, 0, 5, 19), DiagnosticSeverity.INFORMATION, "MD_RAW_URL", "markdown", "Raw URL")
            ),
            stringProvider,
            null
        )
        assertTrue(mdFixes.any { it.title.contains("h2") })
        assertTrue(mdFixes.any { it.title.contains("4 spaces") })
        assertTrue(mdFixes.any { it.title.contains("trailing whitespace") })
        assertTrue(mdFixes.any { it.title.contains("empty blockquote") })
        assertTrue(mdFixes.any { it.title.contains("alt text") })
        assertTrue(mdFixes.any { it.title.contains("angle brackets") })

        // Ambiguous diagnostics MUST NOT get forced quick fixes
        val ambiguousFixes = engine.provideQuickFixes(
            jsSnap,
            null,
            listOf(
                Diagnostic(LspRange(0, 0, 0, 5), DiagnosticSeverity.WARNING, "JS_DIVISION_BY_ZERO", "js", "Division by zero produces Infinity or NaN"),
                Diagnostic(LspRange(0, 0, 0, 5), DiagnosticSeverity.ERROR, "TS_TYPE_MISMATCH", "ts", "Type mismatch"),
                Diagnostic(LspRange(0, 0, 0, 5), DiagnosticSeverity.ERROR, "SYNTAX_ERROR", "js", "Expected ')' to close expression")
            ),
            stringProvider,
            null
        )
        assertTrue("Ambiguous diagnostics must not produce forced fixes: $ambiguousFixes", ambiguousFixes.isEmpty())
    }
}
