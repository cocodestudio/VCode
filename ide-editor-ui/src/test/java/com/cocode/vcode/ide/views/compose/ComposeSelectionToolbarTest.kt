package com.cocode.vcode.ide.views.compose

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.provider.Settings
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import com.cocode.vcode.ide.views.CodeEditText
import com.cocode.vcode.ide.views.SelectionToolbar
import com.cocode.vcode.ide.views.compose.selection.SelectionToolbarContent
import com.cocode.vcode.ide.views.compose.selection.SelectionToolbarState
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class ComposeSelectionToolbarTest {

    @Test
    fun pillSizesDynamicallyForCursorModeVsFullSelection() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()

        fun measurePillWidth(state: SelectionToolbarState): Int {
            val cv = ComposeView(activity)
            cv.setContent {
                VCodeTheme(darkTheme = true) {
                    SelectionToolbarContent(
                        state = state,
                        animationsEnabled = false,
                        onActionClick = {}
                    )
                }
            }
            activity.setContentView(cv)
            cv.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST)
            )
            cv.layout(0, 0, cv.measuredWidth, cv.measuredHeight)
            return cv.measuredWidth
        }

        val twoActionWidth = measurePillWidth(
            SelectionToolbarState(
                showSelectAll = true,
                showMore = true,
                isAboveCursor = true,
                isVisible = true
            )
        )
        val fiveActionWidth = measurePillWidth(
            SelectionToolbarState(
                showCut = true,
                showCopy = true,
                showPaste = true,
                showSelectAll = true,
                showMore = true,
                isAboveCursor = true,
                isVisible = true
            )
        )

        assertTrue(twoActionWidth > 0)
        assertTrue(fiveActionWidth > twoActionWidth)
    }

    @Test
    fun overflowToggleActionExecutionAndNonFocusableFlagsWork() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("test", "sample"))

        val editor = CodeEditText(activity)
        activity.setContentView(editor)
        editor.setText("const a = 1;\nconst b = 2;")
        val deadline = System.currentTimeMillis() + 5000
        while (editor.isSettingText && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
            ShadowLooper.idleMainLooper()
        }
        ShadowLooper.idleMainLooper()
        editor.setSelection(0, 5)

        val toolbar = SelectionToolbar(activity)
        toolbar.bindEditor(editor)

        val pw = toolbar.getPopupWindow()
        assertFalse(pw.isFocusable)
        assertFalse(pw.isOutsideTouchable)
        assertFalse(pw.isClippingEnabled)
        assertEquals(0f, pw.elevation, 0.001f)
        assertEquals(0, pw.animationStyle)

        toolbar.show()
        assertTrue(toolbar.isVisible())

        assertTrue(toolbar.performAction("more"))
        assertTrue(toolbar.isMoreMenuShowing())
        val menu = toolbar.getMoreMenu()
        assertNotNull(menu)
        assertEquals(8, menu!!.getEntryCount())

        // Execute Copy Line Down (index 1)
        assertTrue(menu.performItemClick(1))
        assertEquals("const a = 1;\nconst a = 1;\nconst b = 2;", editor.text.toString())
        assertFalse(toolbar.isMoreMenuShowing())
        assertFalse(toolbar.isVisible())
    }

    @Test
    fun hideIsLogicallyImmediateAndExitAnimationCompletesOver110ms() {
        val context: Context = RuntimeEnvironment.getApplication()
        Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)

        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val editor = CodeEditText(activity)
        activity.setContentView(editor)
        editor.setText("hello world")
        val deadline = System.currentTimeMillis() + 5000
        while (editor.isSettingText && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
            ShadowLooper.idleMainLooper()
        }
        ShadowLooper.idleMainLooper()
        editor.setSelection(0, 5)

        val toolbar = SelectionToolbar(activity)
        toolbar.bindEditor(editor)
        toolbar.show()
        assertTrue(toolbar.isVisible())

        // Reduced-motion / zero animator scale dismisses synchronously.
        toolbar.hide()
        assertFalse(toolbar.isVisible())
        assertFalse(toolbar.getPopupWindow().isShowing)
        assertFalse(toolbar.isActionVisible("cut"))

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
                    SelectionToolbarContent(
                        state = SelectionToolbarState(
                            showCut = true,
                            showCopy = true,
                            showMore = true,
                            isAboveCursor = true,
                            isVisible = visible
                        ),
                        animationsEnabled = true,
                        onActionClick = {},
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
