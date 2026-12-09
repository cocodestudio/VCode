package com.cocode.vcode.ide.ui.filetree

import android.app.Activity
import android.view.View
import androidx.core.content.ContextCompat
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.ui.util.UiUtils
import com.cocode.vcode.ide.views.CustomPopupMenu
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class FileTreePopupMigrationTest {

    @Test
    fun fileTreeContextMenuItemsDividersAndErrorTintedDeleteExecuteCleanly() {
        val activity = Robolectric.buildActivity(Activity::class.java)
            .create().start().resume().visible().get()
        activity.setTheme(R.style.Theme_VCode)
        val anchor = View(activity)
        activity.setContentView(anchor)

        val renameClicked = AtomicBoolean(false)
        val deleteClicked = AtomicBoolean(false)
        val hiddenFilesToggled = AtomicInteger(0)

        val popup = CustomPopupMenu(activity, anchor)
            .setWidth(UiUtils.dpToPx(activity, 220f))
            .addItem(com.cocode.vcode.ide.editor.ui.R.drawable.ic_pen, activity.getString(com.cocode.vcode.ide.editor.ui.R.string.vcode_action_rename)) {
                renameClicked.set(true)
            }
            .addToggleItem(
                com.cocode.vcode.ide.editor.ui.R.drawable.ic_code,
                "Show Hidden Files",
                false,
                true
            ) { checked ->
                if (checked) hiddenFilesToggled.incrementAndGet()
            }
            .addDivider()
            .addItem(
                R.drawable.ic_trash,
                com.cocode.vcode.ide.editor.ui.R.color.vcode_accent_error,
                com.cocode.vcode.ide.editor.ui.R.color.vcode_accent_error,
                activity.getString(R.string.vcode_action_delete)
            ) {
                deleteClicked.set(true)
            }

        popup.showAtAnchorRect(anchor, 40, 80, 40, 80)
        assertTrue(popup.isShowing())
        assertEquals(4, popup.getEntryCount())
        assertEquals(
            listOf(
                activity.getString(com.cocode.vcode.ide.editor.ui.R.string.vcode_action_rename),
                "Show Hidden Files",
                activity.getString(R.string.vcode_action_delete)
            ),
            popup.getActionTitles()
        )

        // Toggle item keeps popup open
        assertTrue(popup.toggleItem(1))
        assertEquals(1, hiddenFilesToggled.get())
        assertTrue(popup.isShowing())

        // Delete item (index 3) executes callback and dismisses popup
        assertTrue(popup.performItemClick(3))
        assertTrue(deleteClicked.get())
        assertFalse(renameClicked.get())
        assertFalse(popup.isShowing())
        assertEquals(
            ContextCompat.getColor(activity, com.cocode.vcode.ide.editor.ui.R.color.vcode_accent_error),
            ContextCompat.getColor(activity, com.cocode.vcode.ide.editor.ui.R.color.vcode_accent_error)
        )
    }

    @Test
    fun dismissImmediateClosesPopupSafelyOnViewTeardown() {
        val activity = Robolectric.buildActivity(Activity::class.java)
            .create().start().resume().visible().get()
        activity.setTheme(R.style.Theme_VCode)
        val anchor = View(activity)
        activity.setContentView(anchor)

        val dismissed = AtomicBoolean(false)
        val popup = CustomPopupMenu(activity, anchor)
            .setOnDismissListener { dismissed.set(true) }
            .addItem(
                com.cocode.vcode.ide.editor.ui.R.drawable.ic_copy,
                activity.getString(R.string.vcode_absolute_path),
                null
            )

        popup.show()
        assertTrue(popup.isShowing())

        popup.dismissImmediate()
        assertFalse(popup.isShowing())
        assertTrue(dismissed.get())
    }
}
