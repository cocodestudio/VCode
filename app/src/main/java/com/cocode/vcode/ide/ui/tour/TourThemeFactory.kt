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
 * typefaces. Always uses a dark dimmed scrim behind the spotlight so both Light and Dark tooltip
 * cards read with crisp contrast.
 */
object TourThemeFactory {

    private const val OVERLAY_ALPHA_DARK = 0xD9
    private const val OVERLAY_ALPHA_LIGHT = 0xB8
    private const val TOOLTIP_CORNER_RADIUS_DP = 18f
    private const val BUTTON_CORNER_RADIUS_DP = 999f
    private const val SPOTLIGHT_BORDER_WIDTH_PX = 3f
    private const val SPOTLIGHT_PADDING_DP = 6f
    private const val TOOLTIP_ELEVATION_DP = 10f
    private const val TITLE_TEXT_SIZE_SP = 14f
    private const val DESC_TEXT_SIZE_SP = 12.5f

    fun create(context: Context, isDark: Boolean): FocoraTheme {
        val colors = if (isDark) DarkVCodeColors else LightVCodeColors
        val fonts = FontManager.getInstance()
        val uiSemiBold = fonts.getUiSemiBold(context)
        val uiRegular = fonts.getUiFont(context)
        val overlayAlpha = if (isDark) OVERLAY_ALPHA_DARK else OVERLAY_ALPHA_LIGHT
        val scrimArgb = ColorUtils.setAlphaComponent(DarkVCodeColors.bgDeep.toArgb(), overlayAlpha)
        val tooltipBgArgb = (if (isDark) DarkVCodeColors.bgElevated else LightVCodeColors.bgSurface).toArgb()
        val accentArgb = colors.accentPrimary.toArgb()

        // Leave next/skip textAppearance unset so Focora 1.0.6 TooltipView preserves buttonTextColor
        // (13sp) and descTextColor (12sp) rather than falling back to the Activity text color.
        return FocoraTheme.Builder()
            .overlayColor(scrimArgb)
            .spotlightBorder(accentArgb, SPOTLIGHT_BORDER_WIDTH_PX)
            .spotlightPadding(SPOTLIGHT_PADDING_DP)
            .pulseRings(true)
            .pulseRingColor(accentArgb)
            .tooltipBackgroundColor(tooltipBgArgb)
            .tooltipCornerRadius(TOOLTIP_CORNER_RADIUS_DP)
            .tooltipElevation(TOOLTIP_ELEVATION_DP)
            .titleTextColor(colors.textPrimary.toArgb())
            .titleTextSize(TITLE_TEXT_SIZE_SP)
            .titleTypeface(uiSemiBold)
            .descTextColor(colors.textSecondary.toArgb())
            .descTextSize(DESC_TEXT_SIZE_SP)
            .descTypeface(uiRegular)
            .buttonBackgroundColor(accentArgb)
            .buttonTextColor(colors.onPrimary.toArgb())
            .buttonCornerRadius(BUTTON_CORNER_RADIUS_DP)
            .nextButtonTypeface(uiSemiBold)
            .skipButtonTypeface(uiRegular)
            .stepIndicatorColors(accentArgb, colors.divider.toArgb())
            .arrowColor(tooltipBgArgb)
            .respectReducedMotion(true)
            .build()
    }
}
