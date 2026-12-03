package com.cocode.vcode.ide.views.compose

import android.content.Context
import android.graphics.Color
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.widget.PopupWindow
import androidx.activity.ComponentActivity
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import com.cocode.vcode.ide.editor.ui.R
import com.cocode.vcode.ide.views.CustomPopupMenu
import com.cocode.vcode.ide.views.compose.menu.CustomPopupMenuContent
import com.cocode.vcode.ide.views.compose.menu.CustomPopupMenuState
import com.cocode.vcode.ide.views.compose.menu.PopupMenuEntry
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class ComposeCustomPopupMenuTest {

    @Test
    fun actionItemsRotationTintCustomColorsAndDividersRenderAndMeasure() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val entries = listOf(
            PopupMenuEntry.ActionItem(
                id = 1,
                iconRes = R.drawable.ic_chevron_down,
                iconTintColor = Color.CYAN,
                rotationDegrees = 180f,
                title = "Move Line Up"
            ),
            PopupMenuEntry.Divider,
            PopupMenuEntry.ActionItem(
                id = 2,
                iconRes = R.drawable.ic_code,
                title = "Format Selection"
            )
        )

        var measuredW = 0
        var measuredH = 0
        val cv = ComposeView(activity)
        cv.setContent {
            VCodeTheme(darkTheme = true) {
                CustomPopupMenuContent(
                    state = CustomPopupMenuState(
                        entries = entries,
                        customCardBackgroundColor = Color.DKGRAY,
                        customTextColor = Color.WHITE,
                        minWidthDp = 160.dp,
                        maxWidthDp = 400.dp,
                        maxHeightDp = 480.dp,
                        isAboveCursor = false,
                        isVisible = true
                    ),
                    animationsEnabled = false,
                    onActionClick = {},
                    onToggleClick = { _, _ -> },
                    onContentSizeChanged = { w, h ->
                        measuredW = w
                        measuredH = h
                    }
                )
            }
        }
        activity.setContentView(cv)
        cv.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.AT_MOST)
        )
        cv.layout(0, 0, cv.measuredWidth, cv.measuredHeight)

        assertTrue(cv.measuredWidth > 0)
        assertTrue(cv.measuredHeight > 0)
        // IntrinsicSize.Max must wrap content rather than expanding to maxWidthDp (400dp).
        val maxContentPx = Math.round(280f * activity.resources.displayMetrics.density)
        assertTrue("Expected compact width (< $maxContentPx px), got ${cv.measuredWidth}", cv.measuredWidth < maxContentPx)
        assertEquals(cv.measuredWidth, measuredW)
        assertEquals(cv.measuredHeight, measuredH)
    }

    @Test
    fun toggleItemsFlipCheckedStateAndRespectKeepOpenOnToggle() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val anchor = View(activity)
        activity.setContentView(anchor)

        val toggleEvents = mutableListOf<Boolean>()
        val closeOnToggleEvents = mutableListOf<Boolean>()

        val menu = CustomPopupMenu(activity, anchor)
            .addToggleItem(R.drawable.ic_code, "Word Wrap", false, true) { checked ->
                toggleEvents.add(checked)
            }
            .addToggleItem(R.drawable.ic_lightbulb, "Auto Close", true, false) { checked ->
                closeOnToggleEvents.add(checked)
            }

        menu.show()
        assertTrue(menu.isShowing())
        assertEquals(listOf("Word Wrap", "Auto Close"), menu.getActionTitles())

        // First toggle has keepOpenOnToggle = true -> menu stays open and flips false -> true -> false.
        assertTrue(menu.toggleItem(0))
        assertTrue(menu.isShowing())
        assertEquals(listOf(true), toggleEvents)

        assertTrue(menu.toggleItem(0))
        assertTrue(menu.isShowing())
        assertEquals(listOf(true, false), toggleEvents)

        // Second toggle has keepOpenOnToggle = false -> menu dismisses after toggling.
        assertTrue(menu.toggleItem(1))
        assertFalse(menu.isShowing())
        assertEquals(listOf(false), closeOnToggleEvents)
    }

    @Test
    fun showAtAnchorRectFlipsAboveWhenNearBottomAndEnforcesWindowFlags() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val tokenView = View(activity)
        activity.setContentView(tokenView)

        val dm = activity.resources.displayMetrics
        val menu = CustomPopupMenu(activity, tokenView)
            .addItem(R.drawable.ic_copy, "Item 1", null)
            .addItem(R.drawable.ic_copy, "Item 2", null)
            .addItem(R.drawable.ic_copy, "Item 3", null)

        val pw = menu.getPopupWindow()
        assertTrue(pw.isFocusable)
        assertTrue(pw.isOutsideTouchable)
        assertFalse(pw.isClippingEnabled)
        assertEquals(0f, pw.elevation, 0.001f)
        assertEquals(0, pw.animationStyle)
        assertEquals(PopupWindow.INPUT_METHOD_NEEDED, pw.inputMethodMode)

        // Anchor near top -> opens below (isAboveAnchor = false)
        menu.showAtAnchorRect(tokenView, 40, 40, 140, 80)
        assertTrue(menu.isShowing())
        assertFalse(menu.isAboveAnchor())

        // Anchor near bottom -> flips above (isAboveAnchor = true)
        menu.showAtAnchorRect(tokenView, 40, dm.heightPixels - 40, 140, dm.heightPixels - 10)
        assertTrue(menu.isShowing())
        assertTrue(menu.isAboveAnchor())

        menu.dismissImmediate()
        assertFalse(menu.isShowing())
    }

    @Test
    fun escapeAndBackKeysOnHostContainerTriggerDismiss() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val anchor = View(activity)
        activity.setContentView(anchor)

        val menu = CustomPopupMenu(activity, anchor)
            .addItem(R.drawable.ic_copy, "Copy", null)

        // Test KEYCODE_ESCAPE
        menu.show()
        assertTrue(menu.isShowing())
        val contentView = menu.getPopupWindow().contentView
        assertTrue(contentView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE)))
        assertTrue(contentView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ESCAPE)))
        assertFalse(menu.isShowing())

        // Test KEYCODE_BACK
        menu.show()
        assertTrue(menu.isShowing())
        assertTrue(contentView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
        assertTrue(contentView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)))
        assertFalse(menu.isShowing())

        // Test direct PopupWindow.dismiss() (PopupDecorView path on phone Back / swipe-back)
        menu.show()
        assertTrue(menu.isShowing())
        menu.getPopupWindow().dismiss()
        assertFalse(menu.isShowing())
        assertFalse(menu.getPopupWindow().isShowing)
    }

    @Test
    fun dismissCompletesExitAnimationOver110msAndBypassesUnderZeroScale() {
        val context: Context = RuntimeEnvironment.getApplication()
        Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)

        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val anchor = View(activity)
        activity.setContentView(anchor)

        val menu = CustomPopupMenu(activity, anchor)
            .addItem(R.drawable.ic_copy, "Copy", null)
        menu.show()
        assertTrue(menu.isShowing())

        // Reduced-motion / zero animator scale dismisses synchronously.
        menu.dismiss()
        assertFalse(menu.isShowing())
        assertFalse(menu.getPopupWindow().isShowing)

        // Animated exit completion over 110ms inside Recomposer.
        val frameClock = BroadcastFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + frameClock)
        val recomposer = Recomposer(scope.coroutineContext)
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            recomposer.runRecomposeAndApplyChanges()
        }
        try {
            var visible by mutableStateOf(true)
            var exitCount = 0
            val cv = ComposeView(activity)
            cv.setParentCompositionContext(recomposer)
            cv.setContent {
                VCodeTheme(darkTheme = false) {
                    CustomPopupMenuContent(
                        state = CustomPopupMenuState(
                            entries = listOf(PopupMenuEntry.ActionItem(1, R.drawable.ic_copy, title = "Copy")),
                            isAboveCursor = false,
                            isVisible = visible
                        ),
                        animationsEnabled = true,
                        onActionClick = {},
                        onToggleClick = { _, _ -> },
                        onExitAnimationComplete = { exitCount++ }
                    )
                }
            }
            activity.setContentView(cv)
            cv.measure(
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST)
            )
            cv.layout(0, 0, cv.measuredWidth, cv.measuredHeight)

            var nanos = 0L
            fun pump(ms: Long = 30L) {
                Snapshot.sendApplyNotifications()
                nanos += ms * 1_000_000L
                frameClock.sendFrame(nanos)
            }

            repeat(15) { pump() }
            assertEquals(0, exitCount)

            visible = false
            pump(16L)
            assertEquals(0, exitCount)
            repeat(6) { pump(30L) }
            assertEquals(1, exitCount)
        } finally {
            recomposer.cancel()
            scope.cancel()
        }
    }
}
