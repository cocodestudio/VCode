package com.cocode.vcode.ide.ui.filetree

import android.app.Activity
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.data.model.FileNode
import com.cocode.vcode.ide.ui.sheets.common.UnifiedInputBottomSheet
import com.cocode.vcode.ide.ui.util.FileIconHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class FileTreeBehaviorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun collapseAll_keepsRootExpandedAndCollapsesAllSubdirectories() {
        val rootDir = tempFolder.newFolder("collapse_proj")
        val subDir = File(rootDir, "src").apply { mkdirs() }
        val nestedDir = File(subDir, "ui").apply { mkdirs() }

        val root = FileNode(rootDir, 0, true, "", 0L, true).apply {
            isExpanded = true
            isChildrenLoaded = true
        }
        val sub = FileNode(subDir, 1, true, "src", 0L, true).apply {
            isExpanded = true
            isChildrenLoaded = true
        }
        val nested = FileNode(nestedDir, 2, true, "src/ui", 0L, true).apply {
            isExpanded = true
            isChildrenLoaded = true
        }
        sub.children = listOf(nested)
        root.children = listOf(sub)

        val adapter = FileTreeAdapter(null, 16, 1.0f)
        adapter.setRootPath(rootDir.absolutePath)
        adapter.setTree(listOf(root))

        var persistedPaths: Set<String>? = null
        adapter.onExpandedPathsChanged = { persistedPaths = it }

        adapter.collapseAll()

        assertTrue(root.isExpanded)
        assertFalse(sub.isExpanded)
        assertFalse(nested.isExpanded)
        assertEquals(setOf(rootDir.absolutePath), persistedPaths)
    }

    @Test
    fun expandedEmptyAndUnreadableFolders_emitPlaceholderRows() {
        val rootDir = tempFolder.newFolder("placeholder_proj")
        val emptyDir = File(rootDir, "empty").apply { mkdirs() }
        val deniedDir = File(rootDir, "denied").apply { mkdirs() }

        val root = FileNode(rootDir, 0, true, "", 0L, true).apply {
            isExpanded = true
            isChildrenLoaded = true
        }
        val emptyNode = FileNode(emptyDir, 1, true, "empty", 0L, true).apply {
            isExpanded = true
            isChildrenLoaded = true
            children = emptyList()
        }
        val deniedNode = FileNode(deniedDir, 1, true, "denied", 0L, false).apply {
            isExpanded = true
            isChildrenLoaded = true
            children = emptyList()
        }
        root.children = listOf(emptyNode, deniedNode)

        val adapter = FileTreeAdapter(null, 16, 1.0f)
        adapter.setRootPath(rootDir.absolutePath)
        adapter.setTree(listOf(root))

        val placeholders = adapter.getCurrentItemsForTest()
            .filterIsInstance<FileTreeAdapter.TreeDisplayItem.PlaceholderItem>()

        assertEquals(2, placeholders.size)
        assertEquals(FileTreeAdapter.PlaceholderKind.EMPTY_FOLDER, placeholders[0].kind)
        assertEquals(FileTreeAdapter.PlaceholderKind.PERMISSION_DENIED, placeholders[1].kind)
    }

    @Test
    fun activeFileHighlight_updatesTargetedRowsWithoutLosingExpandedState() {
        val rootDir = tempFolder.newFolder("active_proj")
        val srcDir = File(rootDir, "src").apply { mkdirs() }
        val fileA = File(srcDir, "A.kt").apply { createNewFile() }
        val fileB = File(srcDir, "B.kt").apply { createNewFile() }

        val root = FileNode(rootDir, 0, true, "", 0L, true).apply {
            isExpanded = true
            isChildrenLoaded = true
        }
        val src = FileNode(srcDir, 1, true, "src", 0L, true).apply {
            isExpanded = true
            isChildrenLoaded = true
        }
        val nodeA = FileNode(fileA, 2, false, "src/A.kt", 0L, true)
        val nodeB = FileNode(fileB, 2, false, "src/B.kt", 0L, true)
        src.children = listOf(nodeA, nodeB)
        root.children = listOf(src)

        val adapter = FileTreeAdapter(null, 16, 1.0f)
        adapter.setRootPath(rootDir.absolutePath)
        adapter.setTree(listOf(root))
        adapter.setActiveFilePath(fileA.absolutePath)

        val activeFirst = adapter.getCurrentItemsForTest()
            .filterIsInstance<FileTreeAdapter.TreeDisplayItem.NodeItem>()
            .filter { it.isActiveFile }
        assertEquals(listOf(fileA.absolutePath), activeFirst.map { it.node.absolutePath })
        assertTrue(src.isExpanded)

        adapter.setActiveFilePath(fileB.absolutePath)
        val activeSecond = adapter.getCurrentItemsForTest()
            .filterIsInstance<FileTreeAdapter.TreeDisplayItem.NodeItem>()
            .filter { it.isActiveFile }
        assertEquals(listOf(fileB.absolutePath), activeSecond.map { it.node.absolutePath })
        assertTrue(src.isExpanded)
    }

    @Test
    fun backwardBreadcrumbTrim_trimsOnlyBeforeLeafAndNeverRestores() {
        // ["MyApp", "assets", "public"] -> count = 3
        val afterClickAssets = UnifiedInputBottomSheet.trimBreadcrumbDepth(3, 1)
        assertEquals(2, afterClickAssets)

        // Clicking current leaf is a no-op
        assertEquals(2, UnifiedInputBottomSheet.trimBreadcrumbDepth(afterClickAssets, 1))
        // Cannot click forward past current count
        assertEquals(2, UnifiedInputBottomSheet.trimBreadcrumbDepth(afterClickAssets, 2))

        // Clicking root trims to ["MyApp"]
        val afterClickRoot = UnifiedInputBottomSheet.trimBreadcrumbDepth(afterClickAssets, 0)
        assertEquals(1, afterClickRoot)
        assertEquals(1, UnifiedInputBottomSheet.trimBreadcrumbDepth(afterClickRoot, 0))
    }

    @Test
    fun fileIconSpec_resolvesDistinctIconsForExtensionsAndDirectories() {
        val activity = Robolectric.buildActivity(Activity::class.java)
            .create().start().resume().get()
        activity.setTheme(R.style.Theme_VCode)

        val jsSpec = FileIconHelper.resolveFileIconSpec(activity, "app.js", false)
        val htmlSpec = FileIconHelper.resolveFileIconSpec(activity, "index.html", false)
        val jsonSpec = FileIconHelper.resolveFileIconSpec(activity, "package.json", false)
        val dirSpec = FileIconHelper.resolveFileIconSpec(activity, "components", true)

        assertNotEquals(jsSpec.iconResId, htmlSpec.iconResId)
        assertNotEquals(htmlSpec.iconResId, jsonSpec.iconResId)
        assertNotEquals(jsSpec.iconResId, dirSpec.iconResId)
    }
}
