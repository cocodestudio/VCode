package com.cocode.vcode.ide.ui.tour

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.graphics.Color
import android.graphics.RectF
import android.view.View
import androidx.core.graphics.ColorUtils
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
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
    fun convertWindowRectToContentRect_subtractsInsetOffsetCleanly() {
        val converted = TourCoordinator.convertWindowRectToContentRect(
            windowRect = RectF(40f, 120f, 240f, 200f),
            contentX = 16,
            contentY = 80,
            contentWidth = 1080,
            contentHeight = 2000
        )

        assertNotNull(converted)
        assertEquals(24f, converted!!.left, 0.001f)
        assertEquals(40f, converted.top, 0.001f)
        assertEquals(224f, converted.right, 0.001f)
        assertEquals(120f, converted.bottom, 0.001f)
    }

    @Test
    fun convertWindowRectToContentRect_returnsNullWhenEmptyOrOffscreen() {
        assertNull(
            TourCoordinator.convertWindowRectToContentRect(
                windowRect = RectF(10f, 10f, 10f, 50f),
                contentX = 0,
                contentY = 0,
                contentWidth = 500,
                contentHeight = 800
            )
        )
        assertNull(
            TourCoordinator.convertWindowRectToContentRect(
                windowRect = RectF(600f, 10f, 700f, 50f),
                contentX = 0,
                contentY = 0,
                contentWidth = 500,
                contentHeight = 800
            )
        )
        assertNull(
            TourCoordinator.convertWindowRectToContentRect(
                windowRect = RectF(10f, 10f, 100f, 50f),
                contentX = 0,
                contentY = 200,
                contentWidth = 500,
                contentHeight = 800
            )
        )
        assertNull(
            TourCoordinator.convertWindowRectToContentRect(
                windowRect = RectF(10f, 10f, 100f, 50f),
                contentX = 0,
                contentY = 0,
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
    fun tourThemeFactory_lightMode_usesDarkScrimAndHighContrastTooltip() {
        val context = RuntimeEnvironment.getApplication()
        val theme = TourThemeFactory.create(context, isDark = false)

        val overlayAlpha = Color.alpha(theme.overlayColor)
        assertTrue("Expected translucent dark scrim alpha in [0xA0, 0xE5], got $overlayAlpha", overlayAlpha in 0xA0..0xE5)

        val scrimLuminance = ColorUtils.calculateLuminance(ColorUtils.setAlphaComponent(theme.overlayColor, 0xFF))
        val tooltipLuminance = ColorUtils.calculateLuminance(theme.tooltipBackgroundColor)
        assertTrue("Expected dark scrim luminance < 0.2, got $scrimLuminance", scrimLuminance < 0.2)
        assertTrue("Expected bright light tooltip background, got $tooltipLuminance", tooltipLuminance > 0.8)
        assertEquals(theme.tooltipBackgroundColor, theme.arrowColor)
        assertEquals(14f, theme.titleTextSizeSp, 0.001f)
        assertEquals(12.5f, theme.descTextSizeSp, 0.001f)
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
