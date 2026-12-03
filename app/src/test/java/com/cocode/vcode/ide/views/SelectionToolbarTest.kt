package com.cocode.vcode.ide.views

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class SelectionToolbarTest {

    private lateinit var context: Context
    private lateinit var editor: CodeEditText
    private lateinit var toolbar: SelectionToolbar
    private var clipboardManager: ClipboardManager? = null

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.setTheme(R.style.Theme_VCode)

        clipboardManager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboardManager?.setPrimaryClip(ClipData.newPlainText("test", "clipboard content"))

        editor = object : CodeEditText(context) {
            override fun setText(text: CharSequence?) {
                super.setText(text)
                pumpUntilTextLoaded()
            }

            override fun setText(text: CharSequence?, bufferType: Any?) {
                super.setText(text, bufferType)
                pumpUntilTextLoaded()
            }

            private fun pumpUntilTextLoaded() {
                val deadline = System.currentTimeMillis() + 5000
                while (isSettingText && System.currentTimeMillis() < deadline) {
                    try {
                        Thread.sleep(10)
                    } catch (_: InterruptedException) {
                    }
                    ShadowLooper.idleMainLooper()
                }
                ShadowLooper.idleMainLooper()
            }
        }
        toolbar = SelectionToolbar(context)
        toolbar.bindEditor(editor)

        val activity = Robolectric.buildActivity(android.app.Activity::class.java)
            .create().start().resume().visible().get()
        activity.setTheme(R.style.Theme_VCode)
        activity.setContentView(editor)
    }

    @Test
    fun testHasSelectionAndIsAllSelected() {
        editor.setText("const x = 42;\nconst y = 100;")

        assertFalse(editor.hasSelection())
        assertFalse(editor.isAllSelected)

        editor.setSelection(0, 5)
        assertTrue(editor.hasSelection())
        assertFalse(editor.isAllSelected)

        editor.selectAll()
        assertTrue(editor.hasSelection())
        assertTrue(editor.isAllSelected)
    }

    @Test
    fun testToolbarOptionsForPartialSelection() {
        editor.setText("hello world")
        editor.setSelection(0, 5)

        toolbar.show()
        assertTrue(toolbar.isVisible())

        assertTrue(toolbar.isActionVisible("cut"))
        assertTrue(toolbar.isActionVisible("copy"))
        assertTrue(toolbar.isActionVisible("paste"))
        assertTrue(toolbar.isActionVisible("selectAll"))
        assertTrue(toolbar.isActionVisible("more"))
    }

    @Test
    fun testToolbarOptionsForFullSelectionHidesSelectAll() {
        editor.setText("hello world")
        editor.selectAll()

        toolbar.show()
        assertTrue(toolbar.isVisible())

        assertTrue(toolbar.isActionVisible("cut"))
        assertTrue(toolbar.isActionVisible("copy"))
        assertTrue(toolbar.isActionVisible("paste"))
        assertFalse(toolbar.isActionVisible("selectAll"))
        assertTrue(toolbar.isActionVisible("more"))
    }

    @Test
    fun testToolbarOptionsForEmptyLineCursorMode() {
        editor.setText("line 1\n\nline 3")
        editor.setSelection(7)

        assertFalse(editor.hasSelection())

        toolbar.show()
        assertTrue(toolbar.isVisible())

        assertFalse(toolbar.isActionVisible("cut"))
        assertFalse(toolbar.isActionVisible("copy"))
        assertTrue(toolbar.isActionVisible("paste"))
        assertTrue(toolbar.isActionVisible("selectAll"))
        assertTrue(toolbar.isActionVisible("more"))
    }

    @Test
    fun testSelectAllButtonDoesNotDismissToolbar() {
        editor.setText("const alpha = 'beta';")
        editor.setSelection(0, 5)

        toolbar.show()
        assertTrue(toolbar.isVisible())
        assertTrue(toolbar.isActionVisible("selectAll"))

        assertTrue(toolbar.performAction("selectAll"))

        assertTrue("Toolbar should stay visible after tapping Select All", toolbar.isVisible())
        assertTrue(editor.isAllSelected)
        assertFalse(toolbar.isActionVisible("selectAll"))
        assertTrue(toolbar.isActionVisible("cut"))
        assertTrue(toolbar.isActionVisible("copy"))
        assertTrue(toolbar.isActionVisible("more"))
    }

    @Test
    fun testMoreMenuOpensOnClickAndToggles() {
        editor.setText("line 1\nline 2\nline 3")
        editor.setSelection(0, 6)

        toolbar.show()
        assertTrue(toolbar.isVisible())
        assertFalse(toolbar.isMoreMenuShowing())

        assertTrue(toolbar.performAction("more"))
        assertTrue("More menu should be showing after click", toolbar.isMoreMenuShowing())
        assertNotNull(toolbar.getMoreMenuPopup())

        val moreMenu = toolbar.getMoreMenu()
        assertNotNull(moreMenu)
        assertTrue(
            moreMenu!!.getActionTitles().contains(
                context.getString(com.cocode.vcode.ide.editor.ui.R.string.vcode_action_format_selection)
            )
        )

        assertTrue(toolbar.performAction("more"))
        assertFalse("More menu should be dismissed after second click", toolbar.isMoreMenuShowing())
    }

    @Test
    fun testMoreMenuHidesWhenToolbarHides() {
        editor.setText("hello world")
        editor.setSelection(0, 5)

        toolbar.show()
        assertTrue(toolbar.performAction("more"))
        assertTrue(toolbar.isMoreMenuShowing())

        toolbar.hide()
        assertFalse(toolbar.isVisible())
        assertFalse(toolbar.isMoreMenuShowing())
    }

    @Test
    fun testMoreMenuCopyLineDownAction() {
        editor.setText("line 1\nline 2")
        editor.setSelection(0)

        toolbar.show()
        assertTrue(toolbar.performAction("more"))
        assertTrue(toolbar.isMoreMenuShowing())

        val menu = toolbar.getMoreMenu()
        assertNotNull(menu)
        assertFalse(
            menu!!.getActionTitles().contains(
                context.getString(com.cocode.vcode.ide.editor.ui.R.string.vcode_action_format_selection)
            )
        )
        assertTrue(menu.performItemClick(1))

        assertEquals("line 1\nline 1\nline 2", editor.text.toString())
        assertFalse(toolbar.isMoreMenuShowing())
        assertFalse(toolbar.isVisible())
    }

    @Test
    fun testMoreMenuToggleCommentAction() {
        editor.setText("const a = 1;")
        editor.setSelection(0)

        toolbar.show()
        assertTrue(toolbar.performAction("more"))
        assertTrue(toolbar.isMoreMenuShowing())

        val menu = toolbar.getMoreMenu()
        assertNotNull(menu)
        assertTrue(menu!!.performItemClick(menu.getEntryCount() - 1))

        assertEquals("// const a = 1;", editor.text.toString())
        assertFalse(toolbar.isMoreMenuShowing())
        assertFalse(toolbar.isVisible())
    }

    @Test
    fun testMoreMenuHasZeroNativeElevationAndAnimation() {
        editor.setText("line 1\nline 2")
        editor.setSelection(0)

        toolbar.show()
        assertTrue(toolbar.performAction("more"))
        assertTrue(toolbar.isMoreMenuShowing())

        val popup = toolbar.getMoreMenuPopup()
        assertNotNull(popup)
        assertEquals(0f, popup!!.elevation, 0.01f)
        assertEquals(0, popup.animationStyle)
    }

    @Test
    fun testMoreMenuWidthFitsContentNotFullWidth() {
        editor.setText("line 1\nline 2")
        editor.setSelection(0)

        toolbar.show()
        assertTrue(toolbar.performAction("more"))
        ShadowLooper.idleMainLooper()
        assertTrue(toolbar.isMoreMenuShowing())

        val menu = toolbar.getMoreMenu()
        assertNotNull(menu)

        val screenWidth = context.resources.displayMetrics.widthPixels
        val outerPaddingTotal = Math.round(6f * context.resources.displayMetrics.density) * 2
        val maxAllowedWidth = (screenWidth * 0.92f).toInt() + outerPaddingTotal
        val windowWidth = menu!!.getPopupWindowWidth()

        assertTrue(
            "Popup width ($windowWidth) should be <= max allowed width ($maxAllowedWidth)",
            windowWidth <= maxAllowedWidth
        )
        assertTrue("Popup width should be greater than 0", windowWidth > 0)
        assertEquals(7, menu.getEntryCount())
        assertFalse(menu.isClippedRight())
        assertFalse(menu.isClippedBottom())
    }
}
