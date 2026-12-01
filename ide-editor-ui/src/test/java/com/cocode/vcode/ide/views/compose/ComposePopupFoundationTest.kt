package com.cocode.vcode.ide.views.compose

import android.content.Context
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontFamily
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import com.cocode.vcode.ide.views.compose.popup.ComposePopupViewTreeOwner
import com.cocode.vcode.ide.views.compose.theme.DarkVCodeColors
import com.cocode.vcode.ide.views.compose.theme.LightVCodeColors
import com.cocode.vcode.ide.views.compose.theme.VCodeColors
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import com.cocode.vcode.ide.views.compose.theme.VCodeTypography
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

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
        assertEquals(Color(0xFF2B6EE8), LightVCodeColors.accentPrimary)
        assertEquals(Color(0xFFB58B00), LightVCodeColors.accentJson)

        assertEquals(true, DarkVCodeColors.isDark)
        assertEquals(Color(0xFF0D0F14), DarkVCodeColors.bgDeep)
        assertEquals(Color(0xFF13161E), DarkVCodeColors.bgSurface)
        assertEquals(Color(0xFF242840), DarkVCodeColors.bgElevated)
        assertEquals(Color(0xFFE8EAF2), DarkVCodeColors.textPrimary)
        assertEquals(Color(0xFF4F8EF7), DarkVCodeColors.accentPrimary)
        assertEquals(Color(0xFFE5C07B), DarkVCodeColors.accentJson)
    }

    @Test
    fun typographyFallsBackCleanlyWithoutAppAssets() {
        val context: Context = RuntimeEnvironment.getApplication()
        val typography = VCodeTypography.fromContext(context)
        assertEquals(FontFamily.Monospace, typography.codeFontFamily)
        assertEquals(FontFamily.SansSerif, typography.uiFontFamily)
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
