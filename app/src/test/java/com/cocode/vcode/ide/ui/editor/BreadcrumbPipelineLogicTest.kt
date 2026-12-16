package com.cocode.vcode.ide.ui.editor

import com.cocode.vcode.ide.core.lsp.OffsetIndexCache
import com.cocode.vcode.ide.core.lsp.model.DocumentSymbol
import com.cocode.vcode.ide.core.lsp.model.LspPosition
import com.cocode.vcode.ide.core.lsp.model.LspRange
import com.cocode.vcode.ide.core.lsp.model.SymbolKind
import com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Deterministic unit tests for enclosing symbol chain resolution, tie-breaking,
 * symbol name formatting, and versioned symbol cache state in [CodeFileViewer].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class BreadcrumbPipelineLogicTest {

    private fun pos(line: Int, col: Int) = LspPosition(line, col)
    private fun range(sLine: Int, sCol: Int, eLine: Int, eCol: Int) =
        LspRange(pos(sLine, sCol), pos(eLine, eCol))

    @Test
    fun strictContainmentBeatsEndBoundaryBetweenAdjacentSiblings() {
        val text = "function foo() { return 1; }function bar() { return 2; }"
        val cache = OffsetIndexCache(text)
        val fooEnd = text.indexOf("function bar")
        val barEnd = text.length

        val foo = DocumentSymbol(
            "foo", null, SymbolKind.FUNCTION, null,
            range(0, 0, 0, fooEnd),
            range(0, 9, 0, 12),
            emptyList()
        )
        val bar = DocumentSymbol(
            "bar", null, SymbolKind.FUNCTION, null,
            range(0, fooEnd, 0, barEnd),
            range(0, fooEnd + 9, 0, fooEnd + 12),
            emptyList()
        )

        val chainAtBoundary = CodeFileViewer.buildBreadcrumbChain(
            listOf(foo, bar), cache, fooEnd, text.length
        )
        assertEquals(1, chainAtBoundary.size)
        assertEquals("bar()", chainAtBoundary[0].name)

        // End-boundary fallback when no following sibling starts at barEnd
        val chainAtLastEnd = CodeFileViewer.buildBreadcrumbChain(
            listOf(foo, bar), cache, barEnd, text.length
        )
        assertEquals(1, chainAtLastEnd.size)
        assertEquals("bar()", chainAtLastEnd[0].name)
    }

    @Test
    fun narrowestSpanWinsOverOuterOverlappingSibling() {
        val text = "0123456789".repeat(10)
        val cache = OffsetIndexCache(text)

        val wide = DocumentSymbol(
            "outer", null, SymbolKind.FUNCTION, null,
            range(0, 0, 0, 100),
            range(0, 0, 0, 5),
            emptyList()
        )
        val narrow = DocumentSymbol(
            "inner", null, SymbolKind.FUNCTION, null,
            range(0, 20, 0, 60),
            range(0, 20, 0, 25),
            emptyList()
        )

        val chain = CodeFileViewer.buildBreadcrumbChain(listOf(wide, narrow), cache, 35, text.length)
        assertEquals(1, chain.size)
        assertEquals("inner()", chain[0].name)
        assertEquals(20, chain[0].selectionStartOffset)
        assertEquals(25, chain[0].selectionEndOffset)
    }

    @Test
    fun cursorOutsideAllSymbolRangesReturnsEmptyChain() {
        val text = "// header comment\nfunction main() { return 0; }\n"
        val cache = OffsetIndexCache(text)
        val main = DocumentSymbol(
            "main", null, SymbolKind.FUNCTION, null,
            range(1, 0, 1, 29),
            range(1, 9, 1, 13),
            emptyList()
        )

        val chain = CodeFileViewer.buildBreadcrumbChain(listOf(main), cache, 5, text.length)
        assertTrue(chain.isEmpty())
    }

    @Test
    fun deepNestingTracksDepthsAndClampsSelectionOffsets() {
        val text = "class App {\n  render() {\n    if (ok) {\n      return 1;\n    }\n  }\n}\n"
        val cache = OffsetIndexCache(text)

        val ifSym = DocumentSymbol(
            "if (ok)", null, SymbolKind.VARIABLE, null,
            range(2, 4, 4, 5),
            range(2, 4, 2, 11),
            emptyList()
        )
        val renderSym = DocumentSymbol(
            "render", "void", SymbolKind.METHOD, null,
            range(1, 2, 5, 3),
            range(1, 2, 1, 8),
            listOf(ifSym)
        )
        val appSym = DocumentSymbol(
            "App", null, SymbolKind.CLASS, null,
            range(0, 0, 6, 1),
            range(0, 6, 0, 9),
            listOf(renderSym)
        )

        val cursorInsideIf = text.indexOf("return 1")
        val chain = CodeFileViewer.buildBreadcrumbChain(listOf(appSym), cache, cursorInsideIf, text.length)

        assertEquals(3, chain.size)
        assertEquals("class App", chain[0].name)
        assertEquals(0, chain[0].depth)
        assertEquals(text.indexOf("App"), chain[0].selectionStartOffset)
        assertEquals(text.indexOf("App") + 3, chain[0].selectionEndOffset)

        assertEquals("render()", chain[1].name)
        assertEquals(1, chain[1].depth)
        assertEquals("void", chain[1].detail)
        assertEquals(text.indexOf("render"), chain[1].selectionStartOffset)

        assertEquals("if (ok)", chain[2].name)
        assertEquals(2, chain[2].depth)
    }

    @Test
    fun formatSymbolNameAvoidsDuplicatePrefixesAndSuffixes() {
        val dummyRange = range(0, 0, 0, 1)

        assertEquals("class App", CodeFileViewer.formatSymbolName(DocumentSymbol("App", SymbolKind.CLASS, dummyRange)))
        assertEquals("class App", CodeFileViewer.formatSymbolName(DocumentSymbol("class App", SymbolKind.CLASS, dummyRange)))
        assertEquals("interface Props", CodeFileViewer.formatSymbolName(DocumentSymbol("Props", SymbolKind.INTERFACE, dummyRange)))
        assertEquals("interface Props", CodeFileViewer.formatSymbolName(DocumentSymbol("interface Props", SymbolKind.INTERFACE, dummyRange)))
        assertEquals("run()", CodeFileViewer.formatSymbolName(DocumentSymbol("run", SymbolKind.FUNCTION, dummyRange)))
        assertEquals("run()", CodeFileViewer.formatSymbolName(DocumentSymbol("run()", SymbolKind.METHOD, dummyRange)))
        assertEquals("constructor", CodeFileViewer.formatSymbolName(DocumentSymbol("constructor", SymbolKind.METHOD, dummyRange)))
        assertEquals("<div#main>", CodeFileViewer.formatSymbolName(DocumentSymbol("div", "#main", SymbolKind.FIELD, null, dummyRange, dummyRange, null)))
        assertEquals("<span.badge>", CodeFileViewer.formatSymbolName(DocumentSymbol("<span>", ".badge", SymbolKind.FIELD, null, dummyRange, dummyRange, null)))
        assertEquals("<header>", CodeFileViewer.formatSymbolName(DocumentSymbol("header", SymbolKind.MODULE, dummyRange)))
    }

    @Test
    fun versionedSymbolCacheHitsOnSameVersionAndInvalidatesOnVersionChange() {
        val viewer = CodeFileViewer()
        val uri = "/project/src/app.js"
        val cache = OffsetIndexCache("function demo() {}")
        val sym = DocumentSymbol("demo", SymbolKind.FUNCTION, range(0, 0, 0, 18))

        viewer.seedSymbolCacheForTest(uri, 7L, cache, listOf(sym))

        assertTrue(viewer.isSymbolCacheHit(uri, 7L))
        assertFalse(viewer.isSymbolCacheHit(uri, 8L))
        assertFalse(viewer.isSymbolCacheHit("/project/src/other.js", 7L))
        assertEquals(1, viewer.cachedDocumentSymbols.size)
        assertSame(cache, viewer.cachedOffsetIndexCache)

        viewer.invalidateSymbolCache()
        assertFalse(viewer.isSymbolCacheHit(uri, 7L))
        assertTrue(viewer.cachedDocumentSymbols.isEmpty())
        assertNull(viewer.cachedOffsetIndexCache)
    }
}
