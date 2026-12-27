package com.cocode.vcode.ide.ui.filetree

import android.app.Activity
import android.view.View
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.data.filetree.DiagnosticCountBadge
import com.cocode.vcode.ide.data.model.FileNode
import com.cocode.vcode.ide.ui.filetree.helper.FileClipboardHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class FileTreeSelectionAndBadgesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun adapter_multiSelectTracksSelectionTogglesSelectAllAndClearsCleanly() {
        val rootDir = tempFolder.newFolder("sel_proj")
        val fileA = File(rootDir, "a.kt").apply { createNewFile() }
        val fileB = File(rootDir, "b.kt").apply { createNewFile() }

        val root = FileNode(rootDir, 0, true, "", 0L, true).apply {
            isExpanded = true
            isChildrenLoaded = true
            children = listOf(
                FileNode(fileA, 1, false, "a.kt", 0L, true),
                FileNode(fileB, 1, false, "b.kt", 0L, true)
            )
        }

        val adapter = FileTreeAdapter(null, 16, 1.0f)
        adapter.setRootPath(rootDir.absolutePath)
        adapter.setTree(listOf(root))

        var lastMode = false
        var lastCount = -1
        adapter.onSelectionChanged = { mode, count ->
            lastMode = mode
            lastCount = count
        }

        adapter.enterSelectionMode(fileA)
        assertTrue(adapter.isSelectionMode())
        assertTrue(lastMode)
        assertEquals(1, lastCount)

        adapter.toggleSelection(fileB)
        assertEquals(2, adapter.getSelectedFiles().size)

        adapter.toggleSelection(fileA)
        assertEquals(1, adapter.getSelectedFiles().size)

        adapter.selectAllVisible()
        assertEquals(2, adapter.getSelectedFiles().size)

        adapter.clearSelection()
        assertEquals(0, adapter.getSelectedFiles().size)

        adapter.exitSelectionMode()
        assertFalse(adapter.isSelectionMode())
        assertEquals(0, lastCount)
    }

    @Test
    fun adapter_appliesDiagnosticAndDirtyPayloadsWithoutClearingExpansionState() {
        val activity = Robolectric.buildActivity(Activity::class.java)
            .create().start().resume().get()
        activity.setTheme(R.style.Theme_VCode)

        val rootDir = tempFolder.newFolder("badge_proj")
        val srcDir = File(rootDir, "src").apply { mkdirs() }
        val appFile = File(srcDir, "App.kt").apply { createNewFile() }

        val srcNode = FileNode(srcDir, 1, true, "src", 0L, true).apply {
            isExpanded = true
            isChildrenLoaded = true
        }
        val appNode = FileNode(appFile, 2, false, "src/App.kt", 0L, true)
        srcNode.children = listOf(appNode)

        val adapter = FileTreeAdapter(null, 16, 1.0f)
        adapter.setRootPath(rootDir.absolutePath)
        adapter.setDiagnosticBadges(mapOf("src/App.kt" to DiagnosticCountBadge(3, 1)))
        adapter.setDirtyFilePaths(setOf(appFile.absolutePath))

        val rowView = FileTreeRowView(activity, 16)
        val holder = FileTreeAdapter.NodeViewHolder(rowView, adapter)
        holder.bind(FileTreeAdapter.TreeDisplayItem.NodeItem(appNode, false, ""))

        assertEquals(View.VISIBLE, rowView.dirtyDot.visibility)
        assertEquals(View.VISIBLE, rowView.diagnosticBadge.visibility)
        assertEquals("3", rowView.diagnosticBadge.text.toString())
        assertTrue(srcNode.isExpanded)

        adapter.setDiagnosticBadges(mapOf("src/App.kt" to DiagnosticCountBadge(0, 2)))
        holder.updateDiagnosticBadge(appNode)
        assertEquals("2", rowView.diagnosticBadge.text.toString())

        adapter.setDirtyFilePaths(emptySet())
        holder.updateDirtyState(appNode)
        assertEquals(View.GONE, rowView.dirtyDot.visibility)
        assertTrue(srcNode.isExpanded)
    }

    @Test
    fun clipboardHelper_multiItemCopyAndPasteHandlesCollisionsAndRejectsSelfDescendant() {
        val activity = Robolectric.buildActivity(Activity::class.java)
            .create().start().resume().get()
        shadowOf(activity.application).grantPermissions(
            "${activity.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
        )
        val rootDir = tempFolder.newFolder("multi_paste")
        val folder = File(rootDir, "dir").apply { mkdirs() }
        val nested = File(folder, "sub").apply { mkdirs() }
        val file1 = File(rootDir, "one.txt").apply { writeText("1") }
        val existingDest = File(nested, "one.txt").apply { writeText("existing") }

        val blockedLatch = CountDownLatch(1)
        var blockedOk = true
        FileClipboardHelper.performPasteMultiple(activity, listOf(folder), false, nested) { ok, _, _ ->
            blockedOk = ok
            blockedLatch.countDown()
        }
        assertTrue(blockedLatch.await(3, TimeUnit.SECONDS))
        assertFalse(blockedOk)

        val copyLatch = CountDownLatch(1)
        var copyOk = false
        var pastedTargets: List<File> = emptyList()
        FileClipboardHelper.performPasteMultiple(activity, listOf(file1), false, nested) { ok, _, targets ->
            copyOk = ok
            pastedTargets = targets
            copyLatch.countDown()
        }
        val deadline = System.currentTimeMillis() + 3000L
        while (!copyLatch.await(20, TimeUnit.MILLISECONDS) && System.currentTimeMillis() < deadline) {
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        }
        assertTrue(copyOk)
        assertEquals(1, pastedTargets.size)
        assertEquals("one_1.txt", pastedTargets[0].name)
        assertTrue(existingDest.exists())
    }
}
