package com.cocode.vcode.ide.views

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.cocode.vcode.ide.core.lsp.model.SymbolKind
import com.cocode.vcode.ide.editor.ui.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class BreadcrumbViewTest {

    private lateinit var context: Context
    private lateinit var breadcrumbView: BreadcrumbView

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.setTheme(androidx.appcompat.R.style.Theme_AppCompat_DayNight)
        breadcrumbView = BreadcrumbView(context)
    }

    private fun container(): LinearLayout = breadcrumbView.getChildAt(0) as LinearLayout

    private fun segmentLabel(segmentView: View): TextView {
        val row = segmentView as LinearLayout
        return (0 until row.childCount)
            .map { row.getChildAt(it) }
            .filterIsInstance<TextView>()
            .first()
    }

    @Test
    fun equalityShortCircuitPreservesChildViewsAndUpdatesListener() {
        val sym = BreadcrumbView.BreadcrumbSymbol("App", SymbolKind.CLASS.value, 0, 50)
        var firstClicks = 0
        var secondClicks = 0

        breadcrumbView.setPathAndSymbols(
            "MyProj",
            "src/App.tsx",
            listOf(sym),
            BreadcrumbView.OnSymbolClickListener { _, _, _ -> firstClicks++ }
        )

        val root = container()
        val initialChildren = (0 until root.childCount).map { root.getChildAt(it) }

        breadcrumbView.setPathAndSymbols(
            "MyProj",
            "src/App.tsx",
            listOf(sym),
            BreadcrumbView.OnSymbolClickListener { _, _, _ -> secondClicks++ }
        )

        assertEquals(initialChildren.size, root.childCount)
        for (i in initialChildren.indices) {
            assertSame("Child $i should be reused on identical state", initialChildren[i], root.getChildAt(i))
        }

        // Last child is the symbol segment; clicking should invoke the updated listener
        root.getChildAt(root.childCount - 1).performClick()
        assertEquals(0, firstClicks)
        assertEquals(1, secondClicks)
    }

    @Test
    fun incrementalSymbolTailDiffingPreservesBasePathAndUpdatesFileColor() {
        val sym1 = BreadcrumbView.BreadcrumbSymbol("render()", SymbolKind.METHOD.value, 10, 40)
        val sym2 = BreadcrumbView.BreadcrumbSymbol("build()", SymbolKind.FUNCTION.value, 50, 90)

        breadcrumbView.setPathAndSymbols("Demo", "src/main.ts", listOf(sym1), null)
        val root = container()
        // Base path: Project, divider, src, divider, main.ts = 5 views; + divider + sym1 = 7 views
        assertEquals(7, root.childCount)
        val baseViews = (0 until 5).map { root.getChildAt(it) }
        val fileLabel = segmentLabel(root.getChildAt(4))
        assertEquals(
            ContextCompat.getColor(context, R.color.vcode_text_secondary),
            fileLabel.currentTextColor
        )

        // Update only symbols -> base path views must be identical instances
        breadcrumbView.setPathAndSymbols("Demo", "src/main.ts", listOf(sym1, sym2), null)
        assertEquals(9, root.childCount)
        for (i in baseViews.indices) {
            assertSame(baseViews[i], root.getChildAt(i))
        }
        assertEquals("build()", segmentLabel(root.getChildAt(8)).text.toString())

        // Transition to empty symbols -> file segment becomes active primary color
        breadcrumbView.setPathAndSymbols("Demo", "src/main.ts", emptyList(), null)
        assertEquals(5, root.childCount)
        assertEquals(
            ContextCompat.getColor(context, R.color.vcode_text_primary),
            fileLabel.currentTextColor
        )
    }

    @Test
    fun pathNormalizationHandlesBackslashesAndEmptySegments() {
        breadcrumbView.setPath("VCode", "src\\components\\\\Button.tsx")
        val root = container()
        // Project, divider, src, divider, components, divider, Button.tsx = 7 views
        assertEquals(7, root.childCount)
        assertEquals("VCode", segmentLabel(root.getChildAt(0)).text.toString())
        assertEquals("src", segmentLabel(root.getChildAt(2)).text.toString())
        assertEquals("components", segmentLabel(root.getChildAt(4)).text.toString())
        assertEquals("Button.tsx", segmentLabel(root.getChildAt(6)).text.toString())
    }

    @Test
    fun segmentClicksLongClicksAndHighlightStateWorkAccurately() {
        val sym = BreadcrumbView.BreadcrumbSymbol("Button", SymbolKind.FUNCTION.value, 10, 80, 19, 25, null, 0)
        val pathEvents = mutableListOf<Triple<BreadcrumbView.SegmentType, String, String>>()
        var clickedSymbol: Pair<BreadcrumbView.BreadcrumbSymbol, Int>? = null
        var longClickedSymbol: BreadcrumbView.BreadcrumbSymbol? = null
        var longClickedPath: Triple<BreadcrumbView.SegmentType, String, String>? = null

        breadcrumbView.setOnPathSegmentClickListener { _, type, relPath, name ->
            pathEvents.add(Triple(type, relPath, name))
        }
        breadcrumbView.setOnPathSegmentLongClickListener { type, relPath, name ->
            longClickedPath = Triple(type, relPath, name)
        }
        breadcrumbView.setOnSymbolLongClickListener { s ->
            longClickedSymbol = s
        }
        breadcrumbView.setPathAndSymbols(
            "App",
            "src/components/Button.tsx",
            listOf(sym),
            BreadcrumbView.OnSymbolClickListener { _, s, idx ->
                clickedSymbol = s to idx
            }
        )

        val root = container()
        val projectSeg = root.getChildAt(0)
        val folderSeg = root.getChildAt(4)
        val fileSeg = root.getChildAt(6)
        val symbolSeg = root.getChildAt(8)

        projectSeg.performClick()
        folderSeg.performClick()
        fileSeg.performClick()
        symbolSeg.performClick()
        assertTrue(symbolSeg.performLongClick())
        assertTrue(fileSeg.performLongClick())

        assertEquals(
            listOf(
                Triple(BreadcrumbView.SegmentType.PROJECT, "", "App"),
                Triple(BreadcrumbView.SegmentType.FOLDER, "src/components", "components"),
                Triple(BreadcrumbView.SegmentType.FILE, "src/components/Button.tsx", "Button.tsx")
            ),
            pathEvents
        )
        assertEquals(sym to 0, clickedSymbol)
        assertEquals(sym, longClickedSymbol)
        assertEquals(
            Triple(BreadcrumbView.SegmentType.FILE, "src/components/Button.tsx", "Button.tsx"),
            longClickedPath
        )

        // Highlight & restore
        val beforeBg = symbolSeg.background
        breadcrumbView.setHighlightedSegment(symbolSeg)
        assertNotNull(symbolSeg.background)
        assertNotEquals(beforeBg, symbolSeg.background)

        breadcrumbView.setHighlightedSegment(null)
    }

    @Test
    fun symbolKindSemanticColorsAreDistinctAndKindDriven() {
        assertEquals(
            R.color.vcode_accent_secondary,
            BreadcrumbView.getSymbolColorResId(SymbolKind.CLASS, "App", true)
        )
        assertEquals(
            R.color.vcode_accent_secondary,
            BreadcrumbView.getSymbolColorResId(SymbolKind.INTERFACE, "Props", true)
        )
        assertEquals(
            R.color.vcode_accent_primary,
            BreadcrumbView.getSymbolColorResId(SymbolKind.FUNCTION, "render", true)
        )
        assertEquals(
            R.color.vcode_accent_primary,
            BreadcrumbView.getSymbolColorResId(SymbolKind.METHOD, "init", true)
        )
        assertEquals(
            R.color.vcode_lang_ts,
            BreadcrumbView.getSymbolColorResId(SymbolKind.VARIABLE, "count", true)
        )
        assertEquals(
            R.color.vcode_lang_ts,
            BreadcrumbView.getSymbolColorResId(SymbolKind.CONSTANT, "MAX", true)
        )
        assertEquals(
            R.color.vcode_lang_html,
            BreadcrumbView.getSymbolColorResId(SymbolKind.FIELD, "<div>", true)
        )
        assertEquals(
            R.color.vcode_lang_css,
            BreadcrumbView.getSymbolColorResId(SymbolKind.PROPERTY, "padding", true)
        )
        assertEquals(
            R.color.vcode_lang_md,
            BreadcrumbView.getSymbolColorResId(SymbolKind.STRING, "Heading", true)
        )
        assertEquals(
            R.color.vcode_text_secondary,
            BreadcrumbView.getSymbolColorResId(SymbolKind.CLASS, "App", false)
        )
    }
}
