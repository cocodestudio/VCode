package com.cocode.vcode.ide.views.compose

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import com.cocode.vcode.ide.core.model.Problem
import com.cocode.vcode.ide.views.DiagnosticBar
import com.cocode.vcode.ide.views.compose.diagnostic.DiagnosticBarContent
import com.cocode.vcode.ide.views.compose.diagnostic.DiagnosticBarState
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import com.cocode.vcode.ide.views.editor.EditorRenderer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class ComposeDiagnosticBarTest {

    @Test
    fun diagnosticBarStateTransitionsAndQuickFixCount() {
        val context: Context = RuntimeEnvironment.getApplication()
        val bar = DiagnosticBar(context)

        assertTrue(bar.currentState.isLoading)
        assertFalse(bar.currentState.isClean)
        assertEquals(0, bar.currentState.cursorQuickFixCount)

        bar.update(0, 0, 0)
        assertFalse(bar.currentState.isLoading)
        assertTrue(bar.currentState.isClean)
        assertEquals(0, bar.currentState.totalProblems)

        bar.update(2, 3, 1)
        assertFalse(bar.currentState.isLoading)
        assertFalse(bar.currentState.isClean)
        assertEquals(2, bar.currentState.errorCount)
        assertEquals(3, bar.currentState.warningCount)
        assertEquals(1, bar.currentState.infoCount)
        assertEquals(6, bar.currentState.totalProblems)

        bar.updateCursorQuickFixes(2)
        assertEquals(2, bar.currentState.cursorQuickFixCount)

        bar.setLoading()
        assertTrue(bar.currentState.isLoading)
        assertEquals(0, bar.currentState.totalProblems)
    }

    @Test
    fun composeDiagnosticBarRendersStatesAndDispatchesGestures() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val frameClock = BroadcastFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + frameClock)
        val recomposer = Recomposer(scope.coroutineContext)
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            recomposer.runRecomposeAndApplyChanges()
        }

        try {
            var state by mutableStateOf(DiagnosticBarState(isLoading = true))
            var openProblemsCount = 0
            var quickFixCount = 0
            var jumpNextCount = 0

            val cv = ComposeView(activity)
            cv.setParentCompositionContext(recomposer)
            cv.setContent {
                VCodeTheme(darkTheme = false) {
                    DiagnosticBarContent(
                        state = state,
                        onOpenProblems = { openProblemsCount++ },
                        onQuickFixClick = { quickFixCount++ },
                        onJumpToNextProblem = { jumpNextCount++ }
                    )
                }
            }
            activity.setContentView(cv)

            fun pumpFrames() {
                Snapshot.sendApplyNotifications()
                frameClock.sendFrame(16_000_000L)
                frameClock.sendFrame(250_000_000L)
                org.robolectric.shadows.ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
            }

            pumpFrames()
            val owner = cv.getChildAt(0).javaClass.getMethod("getSemanticsOwner")
                .invoke(cv.getChildAt(0)) as SemanticsOwner

            // 1. Loading state
            assertNotNull(findByTag(owner.unmergedRootSemanticsNode, "diagnostic_bar_loading"))
            assertNull(findByTag(owner.unmergedRootSemanticsNode, "diagnostic_bar_clean"))
            assertNull(findByTag(owner.unmergedRootSemanticsNode, "diagnostic_bar_quick_fix_spark"))

            // 2. Clean state
            state = DiagnosticBarState(isLoading = false, errorCount = 0, warningCount = 0, infoCount = 0)
            pumpFrames()
            assertNotNull(findByTag(owner.unmergedRootSemanticsNode, "diagnostic_bar_clean"))
            assertNull(findByTag(owner.unmergedRootSemanticsNode, "diagnostic_bar_loading"))

            // 3. Error / Warning / Info + Quick-Fix spark
            state = DiagnosticBarState(
                isLoading = false,
                errorCount = 2,
                warningCount = 1,
                infoCount = 4,
                cursorQuickFixCount = 1
            )
            pumpFrames()
            val errorNode = findByTag(owner.unmergedRootSemanticsNode, "diagnostic_bar_errors")
            val warningNode = findByTag(owner.unmergedRootSemanticsNode, "diagnostic_bar_warnings")
            val infoNode = findByTag(owner.unmergedRootSemanticsNode, "diagnostic_bar_infos")
            val sparkNode = findByTag(owner.unmergedRootSemanticsNode, "diagnostic_bar_quick_fix_spark")
            assertNotNull(errorNode)
            assertNotNull(warningNode)
            assertNotNull(infoNode)
            assertNotNull(sparkNode)

            // Tap pill body -> onOpenProblems
            val clickableBody = findFirstClickableAncestor(errorNode!!)
            assertNotNull(clickableBody)
            clickableBody!!.config[SemanticsActions.OnClick].action?.invoke()
            assertEquals(1, openProblemsCount)

            // Long-press pill body -> onJumpToNextProblem
            clickableBody.config[SemanticsActions.OnLongClick].action?.invoke()
            assertEquals(1, jumpNextCount)

            // Tap Quick-Fix spark -> onQuickFixClick
            sparkNode!!.config[SemanticsActions.OnClick].action?.invoke()
            assertEquals(1, quickFixCount)
        } finally {
            recomposer.cancel()
            scope.cancel()
        }
    }

    @Test
    fun squigglyFilterDrawsOnlyErrorAndWarningNeverInfo() {
        val error = Problem(null, 1, 1, 3, "Err", Problem.Severity.ERROR)
        val warning = Problem(null, 1, 1, 3, "Warn", Problem.Severity.WARNING)
        val info = Problem(null, 1, 1, 3, "Info", Problem.Severity.INFO)

        assertTrue(EditorRenderer.shouldDrawSquiggly(error))
        assertTrue(EditorRenderer.shouldDrawSquiggly(warning))
        assertFalse(EditorRenderer.shouldDrawSquiggly(info))
        assertFalse(EditorRenderer.shouldDrawSquiggly(null as Problem?))
    }

    private fun findByTag(node: SemanticsNode, tag: String): SemanticsNode? {
        val nodeTag = node.config.getOrNull(SemanticsProperties.TestTag)
        if (nodeTag == tag) return node
        for (child in node.children) {
            val found = findByTag(child, tag)
            if (found != null) return found
        }
        return null
    }

    private fun findFirstClickableAncestor(node: SemanticsNode): SemanticsNode? {
        var cur: SemanticsNode? = node
        while (cur != null) {
            if (cur.config.contains(SemanticsActions.OnClick)) return cur
            cur = cur.parent
        }
        return null
    }

    private fun <T> androidx.compose.ui.semantics.SemanticsConfiguration.getOrNull(
        key: androidx.compose.ui.semantics.SemanticsPropertyKey<T>
    ): T? = if (contains(key)) this[key] else null
}
