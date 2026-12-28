package com.cocode.vcode.ide.ui.tour

import android.content.Context
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import com.cocode.focora.FocoraTheme
import com.cocode.vcode.ide.utils.FontManager
import com.cocode.vcode.ide.views.compose.theme.DarkVCodeColors
import com.cocode.vcode.ide.views.compose.theme.LightVCodeColors

/**
 * Builds [FocoraTheme] instances strictly from VCode's existing color tokens and bundled Sora
 * typefaces so spotlight overlays match both Light and Dark modes without duplicating palettes.
 */
object TourThemeFactory {

    private const val OVERLAY_ALPHA_DARK = 0xD9
    private const val OVERLAY_ALPHA_LIGHT = 0xCC
    private const val TOOLTIP_CORNER_RADIUS_DP = 18f
    private const val BUTTON_CORNER_RADIUS_DP = 999f
    private const val SPOTLIGHT_BORDER_WIDTH_PX = 3f
    private const val SPOTLIGHT_PADDING_DP = 6f
    private const val TOOLTIP_ELEVATION_DP = 0f

    fun create(context: Context, isDark: Boolean): FocoraTheme {
        val colors = if (isDark) DarkVCodeColors else LightVCodeColors
        val fonts = FontManager.getInstance()
        val uiSemiBold = fonts.getUiSemiBold(context)
        val uiRegular = fonts.getUiFont(context)
        val overlayAlpha = if (isDark) OVERLAY_ALPHA_DARK else OVERLAY_ALPHA_LIGHT
        val accentArgb = colors.accentPrimary.toArgb()

        return FocoraTheme.Builder()
            .overlayColor(ColorUtils.setAlphaComponent(colors.bgDeep.toArgb(), overlayAlpha))
            .spotlightBorder(accentArgb, SPOTLIGHT_BORDER_WIDTH_PX)
            .spotlightPadding(SPOTLIGHT_PADDING_DP)
            .pulseRings(true)
            .pulseRingColor(accentArgb)
            .tooltipBackgroundColor(colors.bgElevated.toArgb())
            .tooltipCornerRadius(TOOLTIP_CORNER_RADIUS_DP)
            .tooltipElevation(TOOLTIP_ELEVATION_DP)
            .titleTextColor(colors.textPrimary.toArgb())
            .titleTypeface(uiSemiBold)
            .descTextColor(colors.textSecondary.toArgb())
            .descTypeface(uiRegular)
            .buttonBackgroundColor(accentArgb)
            .buttonTextColor(colors.onPrimary.toArgb())
            .buttonCornerRadius(BUTTON_CORNER_RADIUS_DP)
            .nextButtonTypeface(uiSemiBold)
            .skipButtonTypeface(uiRegular)
            .stepIndicatorColors(accentArgb, colors.divider.toArgb())
            .arrowColor(colors.bgElevated.toArgb())
            .respectReducedMotion(true)
            .build()
    }
}
