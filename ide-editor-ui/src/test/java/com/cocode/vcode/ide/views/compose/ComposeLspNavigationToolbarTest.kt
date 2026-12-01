package com.cocode.vcode.ide.views.compose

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
import com.cocode.vcode.ide.core.lsp.LspCallback
import com.cocode.vcode.ide.core.lsp.LspEditorBridge
import com.cocode.vcode.ide.core.lsp.model.Hover
import com.cocode.vcode.ide.core.lsp.model.LspLocation
import com.cocode.vcode.ide.views.CodeEditText
import com.cocode.vcode.ide.views.LspNavigationToolbar
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import com.cocode.vcode.ide.views.compose.toolbar.LspNavigationToolbarContent
import com.cocode.vcode.ide.views.compose.toolbar.LspNavigationToolbarState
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class ComposeLspNavigationToolbarTest {

    private class FakeEditor(context: Context, private val sourceText: String, private val offset: Int) : CodeEditText(context) {
        init {
            getContent().loadText(sourceText)
            setSelection(offset)
        }

        override fun hasFocus(): Boolean = true
        override fun isTypingText(): Boolean = false
        override fun isAutoCompleteVisible(): Boolean = false
        override fun isSignatureHintVisible(): Boolean = false
        override fun hasSelection(): Boolean = false
        override fun getSelectionStart(): Int = offset
        override fun getSelectionEnd(): Int = offset
        override fun getCursorScreenCoords(offset: Int): IntArray = intArrayOf(140, 200, 224)
    }

    private class FakeBridge : LspEditorBridge() {
        var defCallback: LspCallback<LspLocation>? = null
        var refCallback: LspCallback<List<LspLocation>>? = null
        var renameCallback: LspCallback<List<LspLocation>>? = null
        var hoverCallback: LspCallback<Hover>? = null

        override fun isLspActive(): Boolean = true
        override fun requestDefinition(callback: LspCallback<LspLocation>?) { defCallback = callback }
        override fun requestReferences(callback: LspCallback<List<LspLocation>>?) { refCallback = callback }
        override fun requestRename(callback: LspCallback<List<LspLocation>>?) { renameCallback = callback }
        override fun requestHover(callback: LspCallback<Hover>?) { hoverCallback = callback }
    }

    @Test
    fun pillSizesDynamicallyForOneVsFourVisibleActions() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val density = activity.resources.displayMetrics.density

        fun measurePillWidth(state: LspNavigationToolbarState): Int {
            val cv = ComposeView(activity)
            cv.setContent {
                VCodeTheme(darkTheme = true) {
                    LspNavigationToolbarContent(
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

        val oneActionWidth = measurePillWidth(
            LspNavigationToolbarState(showRename = true, isAboveCursor = true, isVisible = true)
        )
        val fourActionWidth = measurePillWidth(
            LspNavigationToolbarState(
                showDefinition = true,
                showReferences = true,
                showRename = true,
                showHover = true,
                isAboveCursor = true,
                isVisible = true
            )
        )

        // 1 button: 42dp + 12dp outer padding = 54dp; 4 buttons + 3 x 1dp dividers: 171dp + 12dp = 183dp
        val expectedOnePx = Math.round(54f * density)
        val expectedFourPx = Math.round(183f * density)
        assertTrue(
            "Expected 1-action pill (~$expectedOnePx px) < 4-action pill (~$expectedFourPx px), got $oneActionWidth vs $fourActionWidth",
            oneActionWidth < fourActionWidth
        )
        assertTrue(Math.abs(oneActionWidth - expectedOnePx) <= 2)
        assertTrue(Math.abs(fourActionWidth - expectedFourPx) <= 2)
    }

    @Test
    fun performActionRenameCapturesRealSymbolWordBeforeHide() {
        val context: Context = RuntimeEnvironment.getApplication()
        val source = "const calculateTotal = () => 42;\ncalculateTotal();"
        val cursorOffset = source.lastIndexOf("calculateTotal") + 4
        val editor = FakeEditor(context, source, cursorOffset)
        val bridge = FakeBridge()
        val toolbar = LspNavigationToolbar(context)
        toolbar.bindEditor(editor)
        toolbar.bindBridge(bridge)

        var requestedSymbol: String? = null
        var requestedLocations: List<LspLocation>? = null
        toolbar.setNavigationListener(object : LspNavigationToolbar.NavigationListener {
            override fun onNavigate(loc: LspLocation) {}
            override fun onShowReferences(refs: List<LspLocation>) {}
            override fun onRenameSymbol(newName: String, locations: List<LspLocation>) {}
            override fun onRequestSymbolRename(currentName: String, locations: List<LspLocation>) {
                requestedSymbol = currentName
                requestedLocations = locations
            }
        })

        toolbar.onCursorIdle(cursorOffset)
        val renameLoc = LspLocation("file:///app.js", 1, 0, 1, 14)
        bridge.defCallback?.onResult(LspLocation("file:///app.js", 0, 6, 0, 20))
        bridge.refCallback?.onResult(emptyList())
        bridge.renameCallback?.onResult(listOf(renameLoc))
        bridge.hoverCallback?.onResult(null)

        assertTrue(toolbar.isVisible())
        assertTrue(toolbar.isActionVisible("definition"))
        assertFalse(toolbar.isActionVisible("references"))
        assertTrue(toolbar.isActionVisible("rename"))
        assertFalse(toolbar.isActionVisible("hover"))

        assertTrue(toolbar.performAction("rename"))
        assertFalse(toolbar.isVisible())
        assertEquals("calculateTotal", requestedSymbol)
        assertEquals(listOf(renameLoc), requestedLocations)
    }

    @Test
    fun hideIsLogicallyImmediateWindowIsNonFocusableAndExitCompletes() {
        val context: Context = RuntimeEnvironment.getApplication()
        Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)

        val editor = FakeEditor(context, "const value = 1;", 6)
        val bridge = FakeBridge()
        val toolbar = LspNavigationToolbar(context)
        toolbar.bindEditor(editor)
        toolbar.bindBridge(bridge)

        val pw = toolbar.getPopupWindow()
        assertNotNull(pw)
        assertFalse(pw!!.isFocusable)
        assertFalse(pw.isOutsideTouchable)
        assertFalse(pw.isClippingEnabled)
        assertEquals(0f, pw.elevation, 0.001f)
        assertEquals(0, pw.animationStyle)

        toolbar.onCursorIdle(6)
        bridge.defCallback?.onResult(LspLocation("file:///app.js", 0, 6, 0, 11))
        bridge.refCallback?.onResult(listOf(LspLocation("file:///app.js", 0, 6, 0, 11)))
        bridge.renameCallback?.onResult(emptyList())
        bridge.hoverCallback?.onResult(Hover("### `value`\n\nNumeric constant"))

        assertTrue(toolbar.isVisible())
        assertTrue(pw.isShowing)

        // Reduced-motion / Robolectric dismisses synchronously and hides logical state immediately.
        toolbar.hide()
        assertFalse(toolbar.isVisible())
        assertFalse(pw.isShowing)
        assertFalse(toolbar.isActionVisible("definition"))

        // Animated exit completion over 110ms inside Recomposer.
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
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
                    LspNavigationToolbarContent(
                        state = LspNavigationToolbarState(
                            showDefinition = true,
                            showHover = true,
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
