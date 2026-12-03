package com.cocode.vcode.ide.views

import android.content.Context
import android.graphics.Color
import android.view.View
import android.widget.PopupWindow
import androidx.core.content.ContextCompat
import com.cocode.vcode.ide.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class CustomPopupMenuTest {

    private lateinit var context: Context
    private lateinit var anchor: View

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.setTheme(R.style.Theme_VCode)
        val activity = Robolectric.buildActivity(android.app.Activity::class.java)
            .create().start().resume().visible().get()
        activity.setTheme(R.style.Theme_VCode)
        anchor = View(activity)
        activity.setContentView(anchor)
    }

    @Test
    fun testDefaultPopupWindowFlagsAndZeroNativeElevation() {
        val popup = CustomPopupMenu(context, anchor)
        val popupWindow = popup.getPopupWindow()
        assertNotNull(popupWindow)

        assertTrue(popupWindow.isFocusable)
        assertTrue(popupWindow.isOutsideTouchable)
        assertFalse(popupWindow.isClippingEnabled)
        assertEquals(0f, popupWindow.elevation, 0.01f)
        assertEquals(0, popupWindow.animationStyle)
        assertEquals(PopupWindow.INPUT_METHOD_NEEDED, popupWindow.inputMethodMode)
    }

    @Test
    fun testAddItemAndActionExecution() {
        val popup = CustomPopupMenu(context, anchor)
        val clicked = AtomicBoolean(false)

        popup.addItem(com.cocode.vcode.ide.editor.ui.R.drawable.ic_lightbulb, "Fix Issue") {
            clicked.set(true)
        }
        popup.show()

        assertTrue(popup.isShowing())
        assertEquals(1, popup.getEntryCount())
        assertEquals(listOf("Fix Issue"), popup.getActionTitles())

        assertTrue(popup.performItemClick(0))
        assertTrue(clicked.get())
        assertFalse(popup.isShowing())
    }

    @Test
    fun testCustomBackgroundAndTextColorsAreStored() {
        val popup = CustomPopupMenu(context, anchor)
        val bgColor = ContextCompat.getColor(context, com.cocode.vcode.ide.editor.ui.R.color.vcode_bg_surface)
        popup.setCardBackgroundColor(bgColor)
        popup.setTextColor(Color.RED)
        popup.addItem(com.cocode.vcode.ide.editor.ui.R.drawable.ic_lightbulb, "Title", null)

        assertEquals(bgColor, popup.getCustomCardBackgroundColor())
        assertEquals(Color.RED, popup.getCustomTextColor())
    }

    @Test
    fun testAddDividerIncrementsEntryCount() {
        val popup = CustomPopupMenu(context, anchor)
        popup.addItem(com.cocode.vcode.ide.editor.ui.R.drawable.ic_copy, "Item 1", null)
        popup.addDivider()
        popup.addItem(R.drawable.ic_scissors, "Item 2", null)

        assertEquals(3, popup.getEntryCount())
        assertEquals(listOf("Item 1", "Item 2"), popup.getActionTitles())
    }
}
