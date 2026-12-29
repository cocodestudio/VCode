package com.cocode.vcode.ide.ui.tour

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.graphics.Color
import android.graphics.RectF
import android.view.View
import androidx.core.graphics.ColorUtils
import com.cocode.focora.Focora
import org.junit.After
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
class TourFoundationTest {

    @After
    fun tearDown() {
        TourDebugConfig.setDebugModeOverrideForTest(null)
    }

    @Test
    fun releaseBuild_flagDebuggableFalse_forcesNormalModeAndDisablesAlwaysShow() {
        val context = contextWithDebuggableFlag(isDebuggable = false)
        TourDebugConfig.setDebugModeOverrideForTest(TourDebugConfig.DebugTourMode.ALWAYS_SHOW)

        assertFalse(TourDebugConfig.isDebuggable(context))
        assertEquals(TourDebugConfig.DebugTourMode.NORMAL, TourDebugConfig.resolveMode(context))
        assertFalse(TourDebugConfig.isAlwaysShowEnabled(context))
    }

    @Test
    fun debugBuild_flagDebuggableTrue_respectsDebugOverride() {
        val context = contextWithDebuggableFlag(isDebuggable = true)

        TourDebugConfig.setDebugModeOverrideForTest(TourDebugConfig.DebugTourMode.NORMAL)
        assertTrue(TourDebugConfig.isDebuggable(context))
        assertEquals(TourDebugConfig.DebugTourMode.NORMAL, TourDebugConfig.resolveMode(context))
        assertFalse(TourDebugConfig.isAlwaysShowEnabled(context))

        TourDebugConfig.setDebugModeOverrideForTest(TourDebugConfig.DebugTourMode.ALWAYS_SHOW)
        assertEquals(TourDebugConfig.DebugTourMode.ALWAYS_SHOW, TourDebugConfig.resolveMode(context))
        assertTrue(TourDebugConfig.isAlwaysShowEnabled(context))
    }

    @Test
    fun convertScreenRectToContentRect_returnsNullWhenEmptyOrOffscreen() {
        assertNull(
            TourCoordinator.convertScreenRectToContentRect(
                screenRect = RectF(10f, 10f, 10f, 50f),
                contentScreenX = 0,
                contentScreenY = 0,
                contentWidth = 500,
                contentHeight = 800
            )
        )
        assertNull(
            TourCoordinator.convertScreenRectToContentRect(
                screenRect = RectF(600f, 10f, 700f, 50f),
                contentScreenX = 0,
                contentScreenY = 0,
                contentWidth = 500,
                contentHeight = 800
            )
        )
        assertNull(
            TourCoordinator.convertScreenRectToContentRect(
                screenRect = RectF(10f, 10f, 100f, 50f),
                contentScreenX = 0,
                contentScreenY = 200,
                contentWidth = 500,
                contentHeight = 800
            )
        )
        assertNull(
            TourCoordinator.convertScreenRectToContentRect(
                screenRect = RectF(10f, 10f, 100f, 50f),
                contentScreenX = 0,
                contentScreenY = 0,
                contentWidth = 0,
                contentHeight = 800
            )
        )
    }

    @Test
    fun composeTourAnchorRegistry_updatesReadsAndRemovesBoundsSafely() {
        val registry = ComposeTourAnchorRegistry()
        val ownerA = Any()
        val ownerB = Any()

        registry.update(TourKeys.PREVIEW, RectF(10f, 20f, 110f, 80f), ownerA)
        val firstRead = registry.getWindowBounds(TourKeys.PREVIEW)
        assertNotNull(firstRead)
        assertEquals(RectF(10f, 20f, 110f, 80f), firstRead)

        // Mutating the returned copy must not affect stored state.
        firstRead!!.set(0f, 0f, 1f, 1f)
        assertEquals(RectF(10f, 20f, 110f, 80f), registry.getWindowBounds(TourKeys.PREVIEW))

        // A stale owner disposing must not remove bounds written by a newer owner.
        registry.update(TourKeys.PREVIEW, RectF(30f, 40f, 130f, 100f), ownerB)
        registry.remove(TourKeys.PREVIEW, ownerA)
        assertEquals(RectF(30f, 40f, 130f, 100f), registry.getWindowBounds(TourKeys.PREVIEW))

        registry.remove(TourKeys.PREVIEW, ownerB)
        assertNull(registry.getWindowBounds(TourKeys.PREVIEW))

        registry.update(TourKeys.TERMINAL, RectF(5f, 5f, 50f, 50f))
        registry.clear()
        assertNull(registry.getWindowBounds(TourKeys.TERMINAL))
    }

    @Test
    fun tourKeys_areUniqueAndUnversionedForSmartStepTracking() {
        val all = TourKeys.ALL
        assertEquals(all.size, all.toSet().size)
        val versionSuffix = Regex("""_v\d+$""")
        for (key in all) {
            assertTrue("Expected non-blank key", key.isNotBlank())
            assertFalse("Key must stay unversioned for Smart Step Tracking: $key", versionSuffix.containsMatchIn(key))
        }
    }

    @Test
    fun tourThemeFactory_lightAndDarkModes_populateV110NativeStylingFields() {
        val context = RuntimeEnvironment.getApplication()
        for (isDark in listOf(false, true)) {
            val theme = TourThemeFactory.create(context, isDark = isDark)

            val overlayAlpha = Color.alpha(theme.overlayColor)
            assertTrue("Expected translucent dark scrim alpha in [0xA0, 0xE5], got $overlayAlpha", overlayAlpha in 0xA0..0xE5)

            val scrimLuminance = ColorUtils.calculateLuminance(ColorUtils.setAlphaComponent(theme.overlayColor, 0xFF))
            assertTrue("Expected dark scrim luminance < 0.2, got $scrimLuminance", scrimLuminance < 0.2)

            val tooltipLuminance = ColorUtils.calculateLuminance(theme.tooltipBackgroundColor)
            if (isDark) {
                assertTrue("Expected dark tooltip background, got $tooltipLuminance", tooltipLuminance < 0.2)
            } else {
                assertTrue("Expected bright light tooltip background, got $tooltipLuminance", tooltipLuminance > 0.8)
            }

            assertEquals(theme.tooltipBackgroundColor, theme.arrowColor)
            assertEquals(20f, theme.tooltipCornerRadiusDp, 0.001f)
            assertEquals(1f, theme.tooltipBorderWidthDp, 0.001f)
            assertEquals(20, theme.tooltipPaddingHorizontalDp)
            assertEquals(18, theme.tooltipPaddingVerticalDp)
            assertEquals(13.5f, theme.titleTextSizeSp, 0.001f)
            assertEquals(11.5f, theme.descTextSizeSp, 0.001f)
            assertEquals(11f, theme.nextButtonTextSizeSp, 0.001f)
            assertEquals(11f, theme.skipButtonTextSizeSp, 0.001f)
            assertEquals(14, theme.buttonPaddingHorizontalDp)
            assertEquals(7, theme.buttonPaddingVerticalDp)
            assertEquals(0f, theme.buttonMinHeightDp, 0.001f)
            assertEquals(Color.TRANSPARENT, theme.skipButtonBackgroundColor)
            assertEquals(0f, theme.skipButtonBorderWidthDp, 0.001f)
        }
    }

    @Test
    fun convertScreenRectToContentRect_alignsPopupMirrorAndSpotlightUnderStatusBarAndSplitScreen() {
        // Simulate split-screen + status bar where android.R.id.content starts at (54, 120) on screen.
        val converted = TourCoordinator.convertScreenRectToContentRect(
            screenRect = RectF(454f, 620f, 580f, 734f),
            contentScreenX = 54,
            contentScreenY = 120,
            contentWidth = 1026,
            contentHeight = 2000
        )

        assertNotNull(converted)
        assertEquals(400f, converted!!.left, 0.001f)
        assertEquals(500f, converted.top, 0.001f)
        assertEquals(526f, converted.right, 0.001f)
        assertEquals(614f, converted.bottom, 0.001f)
    }

    @Test
    fun tourStepSpec_defaultsToBlockingTargetClicks() {
        val context = RuntimeEnvironment.getApplication()
        val spec = TourStepSpec.forView(
            view = View(context),
            title = "Title",
            description = "Description"
        )
        assertFalse(spec.allowTargetClick)
        assertFalse(spec.advanceOnTargetTap)
    }

    @Test
    fun tourOptionTracker_normalMode_partialSubsetThenFullSubset_showsOnlyUnseenOptions() {
        val context = contextWithDebuggableFlag(isDebuggable = true)
        TourDebugConfig.setDebugModeOverrideForTest(TourDebugConfig.DebugTourMode.NORMAL)
        clearTourOptionsPrefs(context)

        val session = mutableSetOf<String>()
        TourOptionTracker.markSeen(context, TourKeys.LSP_TOOLBAR, session, listOf("hover"))

        val allOptions = listOf("definition", "references", "rename", "hover")
        val remaining = TourOptionTracker.filterUnseen(context, TourKeys.LSP_TOOLBAR, session, allOptions) { it }
        assertEquals(listOf("definition", "references", "rename"), remaining)
    }

    @Test
    fun tourOptionTracker_normalMode_disjointSubsets_showsSecondSubset() {
        val context = contextWithDebuggableFlag(isDebuggable = true)
        TourDebugConfig.setDebugModeOverrideForTest(TourDebugConfig.DebugTourMode.NORMAL)
        clearTourOptionsPrefs(context)

        val session = mutableSetOf<String>()
        TourOptionTracker.markSeen(context, TourKeys.LSP_TOOLBAR, session, listOf("definition", "hover"))

        val secondSubset = listOf("references", "rename")
        val remaining = TourOptionTracker.filterUnseen(context, TourKeys.LSP_TOOLBAR, session, secondSubset) { it }
        assertEquals(listOf("references", "rename"), remaining)
    }

    @Test
    fun tourOptionTracker_normalMode_persistsAcrossFreshSessionSets() {
        val context = contextWithDebuggableFlag(isDebuggable = true)
        TourDebugConfig.setDebugModeOverrideForTest(TourDebugConfig.DebugTourMode.NORMAL)
        clearTourOptionsPrefs(context)

        val firstSession = mutableSetOf<String>()
        TourOptionTracker.markSeen(context, TourKeys.LSP_TOOLBAR, firstSession, listOf("definition", "hover"))

        // Simulate Activity restart with a brand-new empty session set.
        val restartedSession = mutableSetOf<String>()
        val allOptions = listOf("definition", "references", "rename", "hover")
        val remaining = TourOptionTracker.filterUnseen(context, TourKeys.LSP_TOOLBAR, restartedSession, allOptions) { it }
        assertEquals(listOf("references", "rename"), remaining)
    }

    @Test
    fun tourOptionTracker_alwaysShowMode_usesSessionOnlyAndIgnoresPersistedPrefs() {
        val context = contextWithDebuggableFlag(isDebuggable = true)
        clearTourOptionsPrefs(context)

        // Persist "definition" in NORMAL mode first.
        TourDebugConfig.setDebugModeOverrideForTest(TourDebugConfig.DebugTourMode.NORMAL)
        TourOptionTracker.markSeen(context, TourKeys.LSP_TOOLBAR, mutableSetOf(), listOf("definition"))

        // Switch to ALWAYS_SHOW: fresh session ignores persisted "definition".
        TourDebugConfig.setDebugModeOverrideForTest(TourDebugConfig.DebugTourMode.ALWAYS_SHOW)
        val debugSession = mutableSetOf<String>()
        val initial = TourOptionTracker.filterUnseen(
            context, TourKeys.LSP_TOOLBAR, debugSession, listOf("definition", "hover")
        ) { it }
        assertEquals(listOf("definition", "hover"), initial)

        // Same-session dedup prevents replay loops while still revealing newly appearing options.
        TourOptionTracker.markSeen(context, TourKeys.LSP_TOOLBAR, debugSession, listOf("hover"))
        val richer = TourOptionTracker.filterUnseen(
            context, TourKeys.LSP_TOOLBAR, debugSession, listOf("definition", "references", "rename", "hover")
        ) { it }
        assertEquals(listOf("definition", "references", "rename"), richer)

        // Reopening Activity in ALWAYS_SHOW (fresh session set) replays everything cleanly.
        val freshDebugSession = mutableSetOf<String>()
        val afterReopen = TourOptionTracker.filterUnseen(
            context, TourKeys.LSP_TOOLBAR, freshDebugSession, listOf("definition", "hover")
        ) { it }
        assertEquals(listOf("definition", "hover"), afterReopen)
    }

    @Test
    fun hasUnseenSteps_usesPublicFocoraProgressApis() {
        val context = contextWithDebuggableFlag(isDebuggable = true)
        Focora.reset(context, TourKeys.SELECTION_MORE)

        // NORMAL mode: unseen initially, false once markCompleted records stepCount.
        TourDebugConfig.setDebugModeOverrideForTest(TourDebugConfig.DebugTourMode.NORMAL)
        assertEquals(0, Focora.getSeenStepCount(context, TourKeys.SELECTION_MORE))
        assertTrue(TourCoordinator.hasUnseenSteps(context, TourKeys.SELECTION_MORE, 1))

        Focora.markCompleted(context, TourKeys.SELECTION_MORE, 1)
        assertEquals(1, Focora.getSeenStepCount(context, TourKeys.SELECTION_MORE))
        assertFalse(TourCoordinator.hasUnseenSteps(context, TourKeys.SELECTION_MORE, 1))

        // Appending a second step reports unseen again.
        assertTrue(TourCoordinator.hasUnseenSteps(context, TourKeys.SELECTION_MORE, 2))

        // Reset clears progress back to unseen.
        Focora.reset(context, TourKeys.SELECTION_MORE)
        assertEquals(0, Focora.getSeenStepCount(context, TourKeys.SELECTION_MORE))
        assertTrue(TourCoordinator.hasUnseenSteps(context, TourKeys.SELECTION_MORE, 1))

        // ALWAYS_SHOW debug mode always reports unseen even after completion.
        Focora.markCompleted(context, TourKeys.SELECTION_MORE, 1)
        TourDebugConfig.setDebugModeOverrideForTest(TourDebugConfig.DebugTourMode.ALWAYS_SHOW)
        assertTrue(TourCoordinator.hasUnseenSteps(context, TourKeys.SELECTION_MORE, 1))
    }

    @Test
    fun dismissImeAndRun_runsImmediatelyWhenImeHiddenAndCancelIsSafe() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val coordinator = TourCoordinator(activity)
        var ran = false

        val cancel = coordinator.dismissImeAndRun(500L) {
            ran = true
        }
        assertTrue("Expected immediate execution when IME is hidden", ran)
        // Invoking cancel handle after completion must be a safe no-op.
        cancel.run()
    }

    private fun clearTourOptionsPrefs(context: Context) {
        context.applicationContext
            .getSharedPreferences("vcode_tour_options", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    private fun contextWithDebuggableFlag(isDebuggable: Boolean): Context {
        val base = RuntimeEnvironment.getApplication()
        val info = ApplicationInfo(base.applicationInfo).apply {
            flags = if (isDebuggable) {
                flags or ApplicationInfo.FLAG_DEBUGGABLE
            } else {
                flags and ApplicationInfo.FLAG_DEBUGGABLE.inv()
            }
        }
        return object : ContextWrapper(base) {
            override fun getApplicationInfo(): ApplicationInfo = info
        }
    }
}
