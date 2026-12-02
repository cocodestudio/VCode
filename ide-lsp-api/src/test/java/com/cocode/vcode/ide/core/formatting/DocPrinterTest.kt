package com.cocode.vcode.ide.core.formatting

import com.cocode.vcode.ide.core.formatting.doc.Doc
import com.cocode.vcode.ide.core.formatting.doc.DocPrinter
import com.cocode.vcode.ide.core.formatting.doc.align
import com.cocode.vcode.ide.core.formatting.doc.breakParent
import com.cocode.vcode.ide.core.formatting.doc.concat
import com.cocode.vcode.ide.core.formatting.doc.conditionalGroup
import com.cocode.vcode.ide.core.formatting.doc.cursor
import com.cocode.vcode.ide.core.formatting.doc.fill
import com.cocode.vcode.ide.core.formatting.doc.group
import com.cocode.vcode.ide.core.formatting.doc.hardline
import com.cocode.vcode.ide.core.formatting.doc.ifBreak
import com.cocode.vcode.ide.core.formatting.doc.indent
import com.cocode.vcode.ide.core.formatting.doc.join
import com.cocode.vcode.ide.core.formatting.doc.line
import com.cocode.vcode.ide.core.formatting.doc.lineSuffix
import com.cocode.vcode.ide.core.formatting.doc.softline
import com.cocode.vcode.ide.core.formatting.doc.text
import com.cocode.vcode.ide.core.lsp.CancellationToken
import com.cocode.vcode.ide.core.lsp.OperationCancelledException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DocPrinterTest {

    @Test
    fun groupFitsOnSingleLineWithinPrintWidth() {
        val doc = group(
            concat(
                text("call("),
                indent(concat(softline, join(concat(text(","), line), listOf(text("a"), text("b"), text("c"))))),
                softline,
                text(")")
            )
        )
        val printed = DocPrinter.print(doc, FormatterOptions(printWidth = 40))
        assertEquals("call(a, b, c)", printed.text)
    }

    @Test
    fun groupBreaksAcrossLinesWhenExceedingPrintWidth() {
        val doc = group(
            concat(
                text("call("),
                indent(concat(softline, join(concat(text(","), line), listOf(text("alpha"), text("beta"), text("gamma"))))),
                softline,
                text(")")
            )
        )
        val printed = DocPrinter.print(doc, FormatterOptions(printWidth = 40).copy(printWidth = 40))
        // Still fits in 40 chars: "call(alpha, beta, gamma)" is 24 chars.
        assertEquals("call(alpha, beta, gamma)", printed.text)

        val narrow = group(
            concat(
                text("veryLongFunctionName("),
                indent(concat(softline, join(concat(text(","), line), listOf(text("firstArgumentName"), text("secondArgumentName"))))),
                softline,
                text(")")
            )
        )
        val broken = DocPrinter.print(narrow, FormatterOptions(printWidth = 40, tabWidth = 2))
        assertEquals(
            "veryLongFunctionName(\n  firstArgumentName,\n  secondArgumentName\n)",
            broken.text
        )
    }

    @Test
    fun respectsUseTabsAndTabWidth() {
        val doc = group(
            concat(
                text("{"),
                indent(concat(hardline, text("a: 1"))),
                hardline,
                text("}")
            )
        )
        val spaces4 = DocPrinter.print(doc, FormatterOptions(tabWidth = 4, useTabs = false))
        assertEquals("{\n    a: 1\n}", spaces4.text)

        val tabs = DocPrinter.print(doc, FormatterOptions(tabWidth = 2, useTabs = true))
        assertEquals("{\n\ta: 1\n}", tabs.text)
    }

    @Test
    fun lineSuffixFlushesTrailingCommentBeforeNewline() {
        val doc = concat(
            text("const a = 1;"),
            lineSuffix(text(" // trailing")),
            hardline,
            text("const b = 2;")
        )
        val printed = DocPrinter.print(doc)
        assertEquals("const a = 1; // trailing\nconst b = 2;", printed.text)
    }

    @Test
    fun fillPacksWordsUpToPrintWidth() {
        val doc = fill(
            text("one"), line,
            text("two"), line,
            text("three"), line,
            text("four"), line,
            text("five")
        )
        val printed = DocPrinter.print(doc, FormatterOptions(printWidth = 40))
        assertEquals("one two three four five", printed.text)

        val longDoc = fill(
            text("alphaBetaGamma"), line,
            text("deltaEpsilonZeta"), line,
            text("etaThetaIotaKappa"), line,
            text("lambdaMuNu")
        )
        val wrapped = DocPrinter.print(longDoc, FormatterOptions(printWidth = 40))
        assertEquals("alphaBetaGamma deltaEpsilonZeta\netaThetaIotaKappa lambdaMuNu", wrapped.text)
    }

    @Test
    fun conditionalGroupSelectsFirstFittingState() {
        val doc = conditionalGroup(
            listOf(
                concat(text("short("), text("a, b, c, d, e, f, g, h, i, j, k, l, m, n, o"), text(")")),
                concat(text("medium("), hardline, text("  body"), hardline, text(")"))
            )
        )
        val printed = DocPrinter.print(doc, FormatterOptions(printWidth = 40))
        assertEquals("medium(\n  body\n)", printed.text)
    }

    @Test
    fun breakParentForcesEnclosingGroupToBreak() {
        val doc = group(
            concat(
                text("["),
                indent(concat(softline, text("a"), ifBreak(text(","), text("")), breakParent)),
                softline,
                text("]")
            )
        )
        val printed = DocPrinter.print(doc, FormatterOptions(printWidth = 80))
        assertEquals("[\n  a,\n]", printed.text)
    }

    @Test
    fun cursorOffsetIsRemappedAccurately() {
        val doc = group(
            concat(
                text("function "),
                text("test() {"),
                indent(concat(hardline, text("const x = "), cursor(), text("42;"))),
                hardline,
                text("}")
            )
        )
        val lfPrinted = DocPrinter.print(doc, FormatterOptions(tabWidth = 2, endOfLine = EndOfLine.LF))
        val expectedOffsetLf = lfPrinted.text.indexOf("42;")
        assertEquals(expectedOffsetLf, lfPrinted.cursorOffset)

        val crlfPrinted = DocPrinter.print(doc, FormatterOptions(tabWidth = 2, endOfLine = EndOfLine.CRLF))
        val expectedOffsetCrlf = crlfPrinted.text.indexOf("42;")
        assertEquals(expectedOffsetCrlf, crlfPrinted.cursorOffset)
    }

    @Test
    fun alignSpacesAndPrefixWork() {
        val doc = concat(
            text("let "),
            align(4, concat(text("a = 1,"), hardline, text("b = 2;")))
        )
        val printed = DocPrinter.print(doc)
        assertEquals("let a = 1,\n    b = 2;", printed.text)
    }

    @Test
    fun deepNestingDoesNotOverflowStack() {
        var doc: Doc = text("leaf")
        repeat(600) {
            doc = group(indent(concat(softline, doc)))
        }
        val printed = DocPrinter.print(doc, FormatterOptions(printWidth = 80))
        assertTrue(printed.text.endsWith("leaf"))
    }

    @Test(expected = OperationCancelledException::class)
    fun cancelledTokenAbortsPrinting() {
        val token = CancellationToken()
        token.cancel()
        val parts = (1..400).map { text("item$it") }
        DocPrinter.print(concat(parts), FormatterOptions.DEFAULT, token)
    }

    @Test
    fun eolNormalizerDetectsAndConvertsLineEndings() {
        assertEquals(EndOfLine.CRLF, EolNormalizer.detectDominantEol("a\r\nb\r\nc\n"))
        assertEquals(EndOfLine.LF, EolNormalizer.detectDominantEol("a\nb\nc\r\n"))
        assertEquals("a\nb\nc", EolNormalizer.normalizeToLf("a\r\nb\rc"))
        assertEquals("a\r\nb\r\n", EolNormalizer.applyEol("a\nb\n", EndOfLine.CRLF))
    }

    @Test
    fun pragmaUtilsDetectsAndInsertsFormatPragma() {
        assertTrue(PragmaUtils.hasPragma("/** @format */\nconst x = 1;"))
        assertTrue(PragmaUtils.hasPragma("#!/usr/bin/env node\n// @format\nconst x = 1;"))
        assertTrue(PragmaUtils.hasPragma("<!-- @format -->\n<div></div>"))
        assertFalse(PragmaUtils.hasPragma("const x = 1;"))

        assertEquals("/** @format */\n\nconst x = 1;", PragmaUtils.insertPragma("const x = 1;", "javascript"))
        assertEquals("<!-- @format -->\n\n<div></div>", PragmaUtils.insertPragma("<div></div>", "html"))
        assertEquals("/* @format */\n\nbody {}", PragmaUtils.insertPragma("body {}", "css"))
    }
}
