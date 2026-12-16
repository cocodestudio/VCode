package com.cocode.vcode.ide.ui.editor

import android.app.Activity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import com.cocode.vcode.ide.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class FloatingFindReplaceViewTest {

    private lateinit var activity: Activity
    private lateinit var container: FrameLayout
    private lateinit var findView: FloatingFindReplaceView

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.setTheme(R.style.Theme_VCode)
        container = FrameLayout(activity)
        activity.setContentView(container)

        findView = FloatingFindReplaceView(activity)
        container.addView(
            findView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        container.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY)
        )
        container.layout(0, 0, 1080, 1920)
    }

    @Test
    fun stateTransitions_hiddenExpandedCollapsedExpandedHidden() {
        assertEquals(FloatingFindReplaceView.State.HIDDEN, findView.state)
        assertEquals(View.GONE, findView.visibility)

        findView.openFind("hello")
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertEquals(FloatingFindReplaceView.State.EXPANDED, findView.state)
        assertEquals(View.VISIBLE, findView.visibility)
        assertEquals(View.VISIBLE, findView.getFloatingCardView().visibility)
        assertEquals(View.GONE, findView.getCollapsedFabView().visibility)

        findView.collapse()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertEquals(FloatingFindReplaceView.State.COLLAPSED, findView.state)
        assertEquals(View.GONE, findView.getFloatingCardView().visibility)
        assertEquals(View.VISIBLE, findView.getCollapsedFabView().visibility)

        findView.expand()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertEquals(FloatingFindReplaceView.State.EXPANDED, findView.state)
        assertEquals(View.VISIBLE, findView.getFloatingCardView().visibility)
        assertEquals(View.GONE, findView.getCollapsedFabView().visibility)

        findView.close()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertEquals(FloatingFindReplaceView.State.HIDDEN, findView.state)
        assertEquals(View.GONE, findView.visibility)
        assertEquals(View.GONE, findView.getFloatingCardView().visibility)
        assertEquals(View.GONE, findView.getCollapsedFabView().visibility)
    }

    @Test
    fun clampFloatingPosition_respectsNormalKeyboardAndNarrowBounds() {
        // Normal viewport: 1080x1920, card 340x220, margins 12..1068, 8..1908
        val (nx, ny) = FloatingFindReplaceView.clampFloatingPosition(
            x = 2000f,
            y = -50f,
            cardW = 340f,
            cardH = 220f,
            boundsLeft = 12f,
            boundsTop = 8f,
            boundsRight = 1068f,
            boundsBottom = 1908f
        )
        assertEquals(728f, nx, 0.01f)
        assertEquals(8f, ny, 0.01f)

        // Reduced height (soft keyboard open): bottom shrinks to 700
        val (kx, ky) = FloatingFindReplaceView.clampFloatingPosition(
            x = -100f,
            y = 650f,
            cardW = 340f,
            cardH = 260f,
            boundsLeft = 12f,
            boundsTop = 8f,
            boundsRight = 1068f,
            boundsBottom = 700f
        )
        assertEquals(12f, kx, 0.01f)
        assertEquals(440f, ky, 0.01f)

        // Narrow screen where card width approaches viewport width
        val (narrowX, narrowY) = FloatingFindReplaceView.clampFloatingPosition(
            x = 50f,
            y = 50f,
            cardW = 320f,
            cardH = 200f,
            boundsLeft = 12f,
            boundsTop = 8f,
            boundsRight = 320f,
            boundsBottom = 500f
        )
        assertEquals(12f, narrowX, 0.01f)
        assertEquals(50f, narrowY, 0.01f)
    }

    @Test
    fun collapsePreservesQueryReplaceFlagsAndHighlights_whileCloseClearsHighlights() {
        var clearCount = 0
        findView.onClearHighlights = { clearCount++ }

        findView.openReplace("target")
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        // Populate replace input and toggle option chips
        val editTexts = collectEditTexts(findView.getFloatingCardView())
        assertEquals(2, editTexts.size)
        editTexts[1].setText("replacement")

        val chips = collectOptionChips(findView.getFloatingCardView())
        assertEquals(3, chips.size)
        chips[0].performClick() // Aa
        chips[2].performClick() // .*

        assertTrue(findView.isReplaceExpanded())
        assertTrue(findView.isCaseSensitive())
        assertFalse(findView.isWholeWord())
        assertTrue(findView.isUseRegex())

        // Collapse must NOT clear highlights and must preserve all inputs/flags
        findView.collapse()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertEquals(0, clearCount)
        assertEquals("target", findView.getCurrentQuery())
        assertEquals("replacement", findView.getCurrentReplaceText())
        assertTrue(findView.isReplaceExpanded())
        assertTrue(findView.isCaseSensitive())
        assertFalse(findView.isWholeWord())
        assertTrue(findView.isUseRegex())

        // Expand back and verify state is still intact
        findView.expand()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertEquals("target", findView.getCurrentQuery())
        assertEquals("replacement", findView.getCurrentReplaceText())
        assertEquals(0, clearCount)

        // Close MUST clear highlights
        findView.close()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertEquals(1, clearCount)
    }

    @Test
    fun bottomRightStackingOffset_adjustsAboveVisiblePreviewFabs() {
        val none = FloatingFindReplaceView.computeCollapsedBottomMarginPx(
            baseMarginPx = 16,
            fabSizePx = 50,
            fabGapPx = 12,
            interPreviewGapPx = 14,
            togglePreviewVisible = false,
            viewPreviewVisible = false
        )
        val oneFab = FloatingFindReplaceView.computeCollapsedBottomMarginPx(
            baseMarginPx = 16,
            fabSizePx = 50,
            fabGapPx = 12,
            interPreviewGapPx = 14,
            togglePreviewVisible = true,
            viewPreviewVisible = false
        )
        val twoFabs = FloatingFindReplaceView.computeCollapsedBottomMarginPx(
            baseMarginPx = 16,
            fabSizePx = 50,
            fabGapPx = 12,
            interPreviewGapPx = 14,
            togglePreviewVisible = true,
            viewPreviewVisible = true
        )

        assertEquals(16, none)
        assertEquals(78, oneFab)
        assertEquals(142, twoFabs)

        // Verify live view layoutParams update when preview FAB visibility changes
        findView.updatePreviewFabStacking(togglePreviewVisible = false, viewPreviewVisible = false)
        val baseMargin = findView.getCollapsedBottomMarginPx()
        findView.updatePreviewFabStacking(togglePreviewVisible = true, viewPreviewVisible = false)
        val oneFabMargin = findView.getCollapsedBottomMarginPx()
        findView.updatePreviewFabStacking(togglePreviewVisible = true, viewPreviewVisible = true)
        val twoFabMargin = findView.getCollapsedBottomMarginPx()

        assertTrue(oneFabMargin > baseMargin)
        assertTrue(twoFabMargin > oneFabMargin)
    }

    private fun collectEditTexts(root: View): List<EditText> {
        val out = mutableListOf<EditText>()
        fun walk(v: View) {
            if (v is EditText) {
                out.add(v)
            } else if (v is android.view.ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
        }
        walk(root)
        return out
    }

    private fun collectOptionChips(root: View): List<TextView> {
        val out = mutableListOf<TextView>()
        val labels = setOf(
            activity.getString(com.cocode.vcode.ide.editor.ui.R.string.vcode_find_case),
            activity.getString(com.cocode.vcode.ide.editor.ui.R.string.vcode_find_word),
            activity.getString(com.cocode.vcode.ide.editor.ui.R.string.vcode_find_regex)
        )
        fun walk(v: View) {
            if (v is TextView && v !is EditText && v.text?.toString() in labels) {
                out.add(v)
            } else if (v is android.view.ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
        }
        walk(root)
        return out
    }
}
