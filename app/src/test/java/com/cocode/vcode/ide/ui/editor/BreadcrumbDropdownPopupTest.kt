package com.cocode.vcode.ide.ui.editor

import android.app.Activity
import android.view.View
import android.widget.FrameLayout
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.core.lsp.OffsetIndexCache
import com.cocode.vcode.ide.core.lsp.model.DocumentSymbol
import com.cocode.vcode.ide.core.lsp.model.LspPosition
import com.cocode.vcode.ide.core.lsp.model.LspRange
import com.cocode.vcode.ide.core.lsp.model.SymbolKind
import com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer
import com.cocode.vcode.ide.views.BreadcrumbView
import com.cocode.vcode.ide.views.CodeEditText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class BreadcrumbDropdownPopupTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private lateinit var activity: Activity
    private lateinit var breadcrumbView: BreadcrumbView
    private lateinit var popup: BreadcrumbDropdownPopup

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.setTheme(R.style.Theme_VCode)
        val root = FrameLayout(activity)
        breadcrumbView = BreadcrumbView(activity)
        root.addView(breadcrumbView)
        activity.setContentView(root)
        popup = BreadcrumbDropdownPopup(activity, breadcrumbView)
    }

    private fun range(sLine: Int, sCol: Int, eLine: Int, eCol: Int) =
        LspRange(LspPosition(sLine, sCol), LspPosition(eLine, eCol))

    @Test
    fun directoryScanPrunesHiddenDirsAndSortsFoldersBeforeFiles() {
        val root = tempFolder.newFolder("proj")
        File(root, ".git").mkdirs()
        File(root, ".vcode").mkdirs()
        File(root, ".nomedia").createNewFile()
        val zFolder = File(root, "z_folder").apply { mkdirs() }
        val aFolder = File(root, "a_folder").apply { mkdirs() }
        val activeFile = File(aFolder, "index.html").apply { createNewFile() }
        File(root, "zeta.js").createNewFile()
        File(root, "alpha.html").createNewFile()

        val rootEntries = BreadcrumbDropdownPopup.scanDirectoryEntries(root, activeFile)
        assertEquals(
            listOf("a_folder", "z_folder", "alpha.html", "zeta.js"),
            rootEntries.map { it.file.name }
        )
        assertTrue(rootEntries[0].isDirectory)
        assertTrue("Active-path folder should be flagged active", rootEntries[0].isActive)
        assertFalse(rootEntries[1].isActive)
        assertFalse(rootEntries[2].isDirectory)

        val subEntries = BreadcrumbDropdownPopup.scanDirectoryEntries(aFolder, activeFile)
        assertEquals(1, subEntries.size)
        assertEquals("index.html", subEntries[0].file.name)
        assertTrue("Active file should be flagged active", subEntries[0].isActive)
    }

    @Test
    fun filterThresholdMatchesDesktopIdeRule() {
        assertFalse(BreadcrumbDropdownPopup.shouldShowFilter(0))
        assertFalse(BreadcrumbDropdownPopup.shouldShowFilter(8))
        assertTrue(BreadcrumbDropdownPopup.shouldShowFilter(9))
        assertTrue(BreadcrumbDropdownPopup.shouldShowFilter(25))
    }

    @Test
    fun resolveScopedSymbolsSelectsRootAndNestedSiblingsSafely() {
        val text = "class App {\n  render() {}\n  mount() {}\n}\nfunction helper() {}\n"
        val cache = OffsetIndexCache(text)

        val renderSym = DocumentSymbol(
            "render", null, SymbolKind.METHOD, null,
            range(1, 2, 1, 13), range(1, 2, 1, 8), emptyList()
        )
        val mountSym = DocumentSymbol(
            "mount", null, SymbolKind.METHOD, null,
            range(2, 2, 2, 12), range(2, 2, 2, 7), emptyList()
        )
        val appSym = DocumentSymbol(
            "App", null, SymbolKind.CLASS, null,
            range(0, 0, 3, 1), range(0, 6, 0, 9), listOf(renderSym, mountSym)
        )
        val helperSym = DocumentSymbol(
            "helper", null, SymbolKind.FUNCTION, null,
            range(4, 0, 4, 20), range(4, 9, 4, 15), emptyList()
        )

        val roots = listOf(appSym, helperSym)
        val chain = CodeFileViewer.buildBreadcrumbChain(
            roots, cache, text.indexOf("render") + 2, text.length
        )
        assertEquals(2, chain.size)

        val viewer = CodeFileViewer()
        viewer.seedSymbolCacheForTest("/proj/app.js", 1L, cache, roots)

        breadcrumbView.setPathAndSymbols("proj", "app.js", chain, null)
        val anchor: View = breadcrumbView
        popup.showForSymbol(anchor, viewer, chain, 0) {}

        val topScoped = BreadcrumbDropdownPopup.resolveScopedSymbols(roots, cache, text.length, 0, chain)
        assertEquals(listOf("App", "helper"), topScoped.map { it.name })

        val nestedScoped = BreadcrumbDropdownPopup.resolveScopedSymbols(roots, cache, text.length, 1, chain)
        assertEquals(listOf("render", "mount"), nestedScoped.map { it.name })

        // Out-of-bounds symbolIndex should not throw
        val safeFallback = BreadcrumbDropdownPopup.resolveScopedSymbols(roots, cache, text.length, 5, chain)
        assertTrue(safeFallback.isEmpty())

        popup.dismiss()
        assertFalse(popup.isShowing())
    }

    @Test
    fun uuidProjectRootDisplaysHumanReadableProjectNameAndRelativePath() {
        val uuidRoot = tempFolder.newFolder("a1b2c3d4-e5f6-7890-abcd-ef1234567890")
        val srcDir = File(uuidRoot, "src").apply { mkdirs() }
        val compDir = File(srcDir, "components").apply { mkdirs() }

        assertEquals(
            "MyWebApp",
            BreadcrumbDropdownPopup.resolveDisplayFolderName(uuidRoot, uuidRoot, "MyWebApp")
        )
        assertEquals(
            "components",
            BreadcrumbDropdownPopup.resolveDisplayFolderName(compDir, uuidRoot, "MyWebApp")
        )
        assertEquals(
            "MyWebApp / src / components",
            BreadcrumbDropdownPopup.resolveDisplayRelativePath(compDir, uuidRoot, "MyWebApp")
        )
    }

    @Test
    fun recursiveOutlineFilterFindsCollapsedChildrenAndSplitExpandWorks() {
        val text = "class App {\n  render() {}\n  mount() {}\n}\n"
        val cache = OffsetIndexCache(text)
        val renderSym = DocumentSymbol(
            "render", null, SymbolKind.METHOD, null,
            range(1, 2, 1, 13), range(1, 2, 1, 8), emptyList()
        )
        val mountSym = DocumentSymbol(
            "mount", null, SymbolKind.METHOD, null,
            range(2, 2, 2, 12), range(2, 2, 2, 7), emptyList()
        )
        val appSym = DocumentSymbol(
            "App", null, SymbolKind.CLASS, null,
            range(0, 0, 3, 1), range(0, 6, 0, 9), listOf(renderSym, mountSym)
        )
        val roots = listOf(appSym)

        // Collapsed by default -> only App visible
        val collapsed = BreadcrumbDropdownPopup.buildOutlineItems(
            roots, cache, text.length, 0, emptyList(), emptySet(), ""
        )
        assertEquals(listOf("App"), collapsed.map { it.displayName })
        assertTrue(collapsed[0].hasChildren)
        assertFalse(collapsed[0].isExpanded)

        // Expanded App -> App, render, mount visible
        val appKey = BreadcrumbDropdownPopup.symbolKey(appSym, text.indexOf("App"))
        val expanded = BreadcrumbDropdownPopup.buildOutlineItems(
            roots, cache, text.length, 0, emptyList(), setOf(appKey), ""
        )
        assertEquals(listOf("App", "render", "mount"), expanded.map { it.displayName })

        // Recursive filter while collapsed -> finds render directly with containerName = App
        val filtered = BreadcrumbDropdownPopup.buildOutlineItems(
            roots, cache, text.length, 0, emptyList(), emptySet(), "ren"
        )
        assertEquals(1, filtered.size)
        assertEquals("render", filtered[0].displayName)
        assertEquals("App", filtered[0].containerName)
    }

    @Test
    fun popupLifecycleAndRepeatedDismissAreSafe() {
        val text = "function alpha() {}\n"
        val cache = OffsetIndexCache(text)
        val alphaSym = DocumentSymbol(
            "alpha", null, SymbolKind.FUNCTION, null,
            range(0, 0, 0, 19), range(0, 9, 0, 14), emptyList()
        )
        val viewer = CodeFileViewer()
        viewer.seedSymbolCacheForTest("/proj/main.js", 1L, cache, listOf(alphaSym))
        val chain = CodeFileViewer.buildBreadcrumbChain(listOf(alphaSym), cache, 10, text.length)

        breadcrumbView.setPathAndSymbols("proj", "main.js", chain, null)
        popup.showForSymbol(breadcrumbView, viewer, chain, 0) {}
        assertTrue(popup.isShowing())

        popup.dismiss()
        assertFalse(popup.isShowing())

        // Repeated dismiss & up-folder calls when closed must be no-ops without exceptions
        popup.dismiss()
        popup.navigateUpFolder()
        assertFalse(popup.isShowing())
    }

    @Test
    fun preShowHookFiresBeforePopupAppearsAndSkipsOnRetapToggleClose() {
        val text = "function alpha() {}\n"
        val cache = OffsetIndexCache(text)
        val alphaSym = DocumentSymbol(
            "alpha", null, SymbolKind.FUNCTION, null,
            range(0, 0, 0, 19), range(0, 9, 0, 14), emptyList()
        )
        val viewer = CodeFileViewer()
        viewer.seedSymbolCacheForTest("/proj/main.js", 1L, cache, listOf(alphaSym))
        val chain = CodeFileViewer.buildBreadcrumbChain(listOf(alphaSym), cache, 10, text.length)
        breadcrumbView.setPathAndSymbols("proj", "main.js", chain, null)

        var willShowCalls = 0
        var wasShowingDuringHook = true
        lateinit var hookedPopup: BreadcrumbDropdownPopup
        hookedPopup = BreadcrumbDropdownPopup(activity, breadcrumbView) {
            willShowCalls++
            wasShowingDuringHook = hookedPopup.isShowing()
        }

        // First tap opens popup and invokes onWillShow before showAtLocation
        hookedPopup.showForSymbol(breadcrumbView, viewer, chain, 0) {}
        assertTrue(hookedPopup.isShowing())
        assertEquals(1, willShowCalls)
        assertFalse(wasShowingDuringHook)

        // Re-tap same anchor toggles closed without invoking onWillShow again
        hookedPopup.showForSymbol(breadcrumbView, viewer, chain, 0) {}
        assertFalse(hookedPopup.isShowing())
        assertEquals(1, willShowCalls)
    }

    @Test
    fun codeEditTextDismissAllPopupsIsIdempotentAndPreservesTextAndCursor() {
        val editor = CodeEditText(activity)
        editor.setText("const value = 42;")
        // setText() parses lines on IdeScheduler's compute pool before posting back to the main looper.
        val deadline = System.currentTimeMillis() + 5_000L
        while (editor.isSettingText && System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper()
        }
        ShadowLooper.idleMainLooper()
        editor.setSelection(6, 11)

        editor.dismissAllPopups()
        editor.dismissAllPopups()
        ShadowLooper.idleMainLooper()

        assertEquals("const value = 42;", editor.textAsString)
        assertEquals(6, editor.selectionStart)
        assertEquals(11, editor.selectionEnd)
    }
}
