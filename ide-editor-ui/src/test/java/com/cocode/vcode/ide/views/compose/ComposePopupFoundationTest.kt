package com.cocode.vcode.ide.views.compose

import android.content.Context
import android.content.res.Configuration
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontFamily
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import com.cocode.vcode.ide.views.compose.popup.BouncyPopupSurface
import com.cocode.vcode.ide.views.compose.popup.ComposePopupViewTreeOwner
import com.cocode.vcode.ide.views.compose.popup.PopupAnimationPolicy
import com.cocode.vcode.ide.views.compose.theme.DarkVCodeColors
import com.cocode.vcode.ide.views.compose.theme.LightVCodeColors
import com.cocode.vcode.ide.views.compose.theme.VCodeColors
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import com.cocode.vcode.ide.views.compose.theme.VCodeTypography
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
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
class ComposePopupFoundationTest {

    @Test
    fun lightAndDarkTokensMatchPaletteValues() {
        assertEquals(false, LightVCodeColors.isDark)
        assertEquals(Color(0xFFF0F2F8), LightVCodeColors.bgDeep)
        assertEquals(Color(0xFFFFFFFF), LightVCodeColors.bgSurface)
        assertEquals(Color(0xFFECEEF6), LightVCodeColors.bgElevated)
        assertEquals(Color(0xFF0D0F1A), LightVCodeColors.textPrimary)
        assertEquals(Color(0xFF296CE5), LightVCodeColors.accentPrimary)
        assertEquals(Color(0xFF8F6D00), LightVCodeColors.accentJson)
        assertEquals(Color(0xFFFFFFFF), LightVCodeColors.popupBackground)
        assertEquals(Color(0xFFDDE0EC), LightVCodeColors.popupBorder)
        assertEquals(Color(0xFF0D0F1A), LightVCodeColors.popupTextPrimary)
        assertEquals(Color(0xFF474D66), LightVCodeColors.popupTextSecondary)
        assertEquals(Color(0xFFEEF1F7), LightVCodeColors.popupSelectionBackground)
        assertEquals(Color(0xFF363E57), LightVCodeColors.popupSelectionIndicator)
        assertNotEquals(LightVCodeColors.accentPrimary, LightVCodeColors.popupSelectionBackground)

        assertEquals(true, DarkVCodeColors.isDark)
        assertEquals(Color(0xFF0D0F14), DarkVCodeColors.bgDeep)
        assertEquals(Color(0xFF13161E), DarkVCodeColors.bgSurface)
        assertEquals(Color(0xFF242840), DarkVCodeColors.bgElevated)
        assertEquals(Color(0xFFE8EAF2), DarkVCodeColors.textPrimary)
        assertEquals(Color(0xFF5494FD), DarkVCodeColors.accentPrimary)
        assertEquals(Color(0xFFE5C07B), DarkVCodeColors.accentJson)
        assertEquals(Color(0xFF1E2333), DarkVCodeColors.popupBackground)
        assertEquals(Color(0xFF3A3F5C), DarkVCodeColors.popupBorder)
        assertEquals(Color(0xFFF1F3FA), DarkVCodeColors.popupTextPrimary)
        assertEquals(Color(0xFFA3ACC9), DarkVCodeColors.popupTextSecondary)
        assertEquals(Color(0xFF2B3248), DarkVCodeColors.popupSelectionBackground)
        assertEquals(Color(0xFFC2CAE0), DarkVCodeColors.popupSelectionIndicator)
        assertNotEquals(DarkVCodeColors.accentPrimary, DarkVCodeColors.popupSelectionBackground)
    }

    @Test
    fun syntaxAndCodeCardTokensAreOpaqueAndDistinctAcrossThemes() {
        assertEquals(Color(0xFFF7F8FC), LightVCodeColors.popupCodeCardBackground)
        assertEquals(Color(0xFFEEF1F7), LightVCodeColors.popupInlineCodeBackground)
        assertEquals(Color(0xFF161A27), DarkVCodeColors.popupCodeCardBackground)
        assertEquals(Color(0xFF2B3248), DarkVCodeColors.popupInlineCodeBackground)

        val tokenPairs = listOf(
            LightVCodeColors.popupCodeCardBackground to DarkVCodeColors.popupCodeCardBackground,
            LightVCodeColors.popupInlineCodeBackground to DarkVCodeColors.popupInlineCodeBackground,
            LightVCodeColors.syntaxFunction to DarkVCodeColors.syntaxFunction,
            LightVCodeColors.syntaxParam to DarkVCodeColors.syntaxParam,
            LightVCodeColors.syntaxKeyword to DarkVCodeColors.syntaxKeyword,
            LightVCodeColors.syntaxType to DarkVCodeColors.syntaxType,
            LightVCodeColors.syntaxString to DarkVCodeColors.syntaxString,
            LightVCodeColors.syntaxNumber to DarkVCodeColors.syntaxNumber,
            LightVCodeColors.syntaxOperator to DarkVCodeColors.syntaxOperator,
            LightVCodeColors.syntaxPunctuation to DarkVCodeColors.syntaxPunctuation,
            LightVCodeColors.syntaxComment to DarkVCodeColors.syntaxComment
        )

        tokenPairs.forEach { (light, dark) ->
            assertEquals(1f, light.alpha, 0.0001f)
            assertEquals(1f, dark.alpha, 0.0001f)
            assertNotEquals(light, dark)
        }
    }

    @Test
    fun popupAnimationPolicyReturnsFalseInRobolectric() {
        val context: Context = RuntimeEnvironment.getApplication()
        assertFalse(PopupAnimationPolicy.shouldAnimate(context))
        assertFalse(PopupAnimationPolicy.shouldAnimate(null))
    }

    @Test
    fun bouncyPopupSurfaceRendersAboveAndBelowCursorAndCompletesExit() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val frameClock = BroadcastFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + frameClock)
        val recomposer = Recomposer(scope.coroutineContext)
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            recomposer.runRecomposeAndApplyChanges()
        }

        try {
            var visible by mutableStateOf(true)
            var isAboveCursor by mutableStateOf(true)
            var animationsEnabled by mutableStateOf(false)
            var exitCompletedCount = 0

            val composeView = ComposeView(activity)
            composeView.setParentCompositionContext(recomposer)
            composeView.setContent {
                VCodeTheme(darkTheme = true) {
                    BouncyPopupSurface(
                        visible = visible,
                        isAboveCursor = isAboveCursor,
                        animationsEnabled = animationsEnabled,
                        onExitAnimationComplete = { exitCompletedCount++ }
                    ) {
                        Text("popup content", color = VCodeTheme.colors.popupTextPrimary)
                    }
                }
            }
            activity.setContentView(composeView)
            var timeNanos = 0L
            fun pumpFrame(advanceMs: Long = 16L) {
                Snapshot.sendApplyNotifications()
                timeNanos += advanceMs * 1_000_000L
                frameClock.sendFrame(timeNanos)
            }

            composeView.measure(
                View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST)
            )
            composeView.layout(0, 0, composeView.measuredWidth, composeView.measuredHeight)
            pumpFrame()
            assertTrue(composeView.measuredWidth > 0)
            assertTrue(composeView.measuredHeight > 0)
            assertEquals(0, exitCompletedCount)

            isAboveCursor = false
            pumpFrame()
            composeView.measure(
                View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST)
            )
            composeView.layout(0, 0, composeView.measuredWidth, composeView.measuredHeight)
            assertTrue(composeView.measuredHeight > 0)

            // Non-animated exit completes immediately.
            visible = false
            pumpFrame()
            assertEquals(1, exitCompletedCount)

            // Animated exit runs over EXIT_DURATION_MS (110ms) before invoking callback.
            animationsEnabled = true
            visible = true
            pumpFrame()
            repeat(15) { pumpFrame(30L) }

            visible = false
            pumpFrame()
            assertEquals(1, exitCompletedCount)
            repeat(6) { pumpFrame(30L) }
            assertEquals(2, exitCompletedCount)
        } finally {
            recomposer.cancel()
            scope.cancel()
        }
    }

    @Test
    fun typographyUsesBundledFontsAndFallsBackWhenContextIsNull() {
        val fallback = VCodeTypography.fromContext(null)
        assertEquals(FontFamily.Monospace, fallback.codeFontFamily)
        assertEquals(FontFamily.SansSerif, fallback.uiFontFamily)

        val context: Context = RuntimeEnvironment.getApplication()
        val typography = VCodeTypography.fromContext(context)
        assertNotEquals(FontFamily.Monospace, typography.codeFontFamily)
        assertNotEquals(FontFamily.SansSerif, typography.uiFontFamily)
    }

    @Test
    fun vcodeThemePropagatesLightAndDarkColorsInComposeView() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        var capturedLight: VCodeColors? = null
        var capturedDark: VCodeColors? = null

        val composeView = ComposeView(activity)
        composeView.setContent {
            VCodeTheme(darkTheme = false) {
                capturedLight = VCodeTheme.colors
                Text("light", color = VCodeTheme.colors.textPrimary)
            }
            VCodeTheme(darkTheme = true) {
                capturedDark = VCodeTheme.colors
                Text("dark", color = VCodeTheme.colors.textPrimary)
            }
        }
        activity.setContentView(composeView)
        composeView.measure(
            View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.AT_MOST)
        )
        composeView.layout(0, 0, 320, composeView.measuredHeight)

        assertEquals(LightVCodeColors, capturedLight)
        assertEquals(DarkVCodeColors, capturedDark)
    }

    @Test
    fun vcodeThemeFollowsActivityUiModeForLightAndDarkDefaults() {
        try {
            RuntimeEnvironment.setQualifiers("+notnight")
            val lightActivity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
            assertEquals(
                Configuration.UI_MODE_NIGHT_NO,
                lightActivity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            )
            var capturedLightDefault: VCodeColors? = null
            val lightComposeView = ComposeView(lightActivity)
            lightComposeView.setContent {
                VCodeTheme {
                    capturedLightDefault = VCodeTheme.colors
                    Text("default-light", color = VCodeTheme.colors.popupTextPrimary)
                }
            }
            lightActivity.setContentView(lightComposeView)
            lightComposeView.measure(
                View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.AT_MOST)
            )
            lightComposeView.layout(0, 0, 320, lightComposeView.measuredHeight)
            assertEquals(Color(0xFFFFFFFF), capturedLightDefault?.popupBackground)

            RuntimeEnvironment.setQualifiers("+night")
            val darkActivity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
            assertEquals(
                Configuration.UI_MODE_NIGHT_YES,
                darkActivity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            )
            var capturedDarkDefault: VCodeColors? = null
            val darkComposeView = ComposeView(darkActivity)
            darkComposeView.setContent {
                VCodeTheme {
                    capturedDarkDefault = VCodeTheme.colors
                    Text("default-dark", color = VCodeTheme.colors.popupTextPrimary)
                }
            }
            darkActivity.setContentView(darkComposeView)
            darkComposeView.measure(
                View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.AT_MOST)
            )
            darkComposeView.layout(0, 0, 320, darkComposeView.measuredHeight)
            assertEquals(DarkVCodeColors.popupBackground, capturedDarkDefault?.popupBackground)
        } finally {
            RuntimeEnvironment.setQualifiers("+notnight")
        }
    }

    @Test
    fun popupViewTreeOwnerPropagatesActivityOwners() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val anchorView = View(activity)
        activity.setContentView(anchorView)

        val composeView = ComposeView(activity)
        val helper = ComposePopupViewTreeOwner()
        helper.attach(composeView, anchorView)

        assertSame(activity, composeView.findViewTreeLifecycleOwner())
        assertSame(activity, composeView.findViewTreeViewModelStoreOwner())
        assertSame(activity, composeView.findViewTreeSavedStateRegistryOwner())
    }

    @Test
    fun popupViewTreeOwnerInstallsFallbackLifecycleForDetachedView() {
        val context: Context = RuntimeEnvironment.getApplication()
        val detachedAnchor = View(context)
        val composeView = ComposeView(context)
        val helper = ComposePopupViewTreeOwner()

        helper.attach(composeView, detachedAnchor)

        val lifecycleOwner = composeView.findViewTreeLifecycleOwner()
        val vmOwner = composeView.findViewTreeViewModelStoreOwner()
        val savedStateOwner = composeView.findViewTreeSavedStateRegistryOwner()

        assertNotNull(lifecycleOwner)
        assertNotNull(vmOwner)
        assertNotNull(savedStateOwner)
        assertEquals(Lifecycle.State.CREATED, lifecycleOwner!!.lifecycle.currentState)

        composeView.setContent {
            VCodeTheme(darkTheme = true) {
                Text("popup", color = VCodeTheme.colors.textPrimary)
            }
        }
        val container = FrameLayout(context)
        container.addView(composeView)
        assertTrue(container.childCount == 1)

        helper.onShow()
        assertEquals(Lifecycle.State.RESUMED, lifecycleOwner.lifecycle.currentState)

        helper.onDismiss()
        assertEquals(Lifecycle.State.CREATED, lifecycleOwner.lifecycle.currentState)

        helper.dispose()
        assertEquals(Lifecycle.State.DESTROYED, lifecycleOwner.lifecycle.currentState)
    }
}
