package com.cocode.vcode.ide.ui.tour

import android.content.Context
import android.graphics.Color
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
    private const val TOOLTIP_CORNER_RADIUS_DP = 20f
    private const val TOOLTIP_BORDER_WIDTH_DP = 1f
    private const val TOOLTIP_PADDING_HORIZONTAL_DP = 20
    private const val TOOLTIP_PADDING_VERTICAL_DP = 18
    private const val BUTTON_CORNER_RADIUS_DP = 999f
    private const val BUTTON_TEXT_SIZE_SP = 11f
    private const val BUTTON_PADDING_HORIZONTAL_DP = 14
    private const val BUTTON_PADDING_VERTICAL_DP = 7
    private const val SPOTLIGHT_BORDER_WIDTH_PX = 3f
    private const val SPOTLIGHT_PADDING_DP = 6f
    private const val TOOLTIP_ELEVATION_DP = 10f
    private const val TITLE_TEXT_SIZE_SP = 13.5f
    private const val DESC_TEXT_SIZE_SP = 11.5f

    fun create(context: Context, isDark: Boolean): FocoraTheme {
        val colors = if (isDark) DarkVCodeColors else LightVCodeColors
        val fonts = FontManager.getInstance()
        val uiSemiBold = fonts.getUiSemiBold(context)
        val uiRegular = fonts.getUiFont(context)
        val overlayAlpha = if (isDark) OVERLAY_ALPHA_DARK else OVERLAY_ALPHA_LIGHT
        val scrimArgb = ColorUtils.setAlphaComponent(DarkVCodeColors.bgDeep.toArgb(), overlayAlpha)
        val tooltipBgArgb = (if (isDark) DarkVCodeColors.bgElevated else LightVCodeColors.bgSurface).toArgb()
        val accentArgb = colors.accentPrimary.toArgb()
        val outlineArgb = colors.outline.toArgb()

        return FocoraTheme.Builder()
            .overlayColor(scrimArgb)
            .spotlightBorder(accentArgb, SPOTLIGHT_BORDER_WIDTH_PX)
            .spotlightPadding(SPOTLIGHT_PADDING_DP)
            .pulseRings(true)
            .pulseRingColor(accentArgb)
            .tooltipBackgroundColor(tooltipBgArgb)
            .tooltipCornerRadius(TOOLTIP_CORNER_RADIUS_DP)
            .tooltipBorder(outlineArgb, TOOLTIP_BORDER_WIDTH_DP)
            .tooltipPadding(TOOLTIP_PADDING_HORIZONTAL_DP, TOOLTIP_PADDING_VERTICAL_DP)
            .tooltipElevation(TOOLTIP_ELEVATION_DP)
            .titleTextColor(colors.textPrimary.toArgb())
            .titleTextSize(TITLE_TEXT_SIZE_SP)
            .titleTypeface(uiSemiBold)
            .descTextColor(colors.textSecondary.toArgb())
            .descTextSize(DESC_TEXT_SIZE_SP)
            .descTypeface(uiRegular)
            .buttonBackgroundColor(accentArgb)
            .buttonTextColor(colors.onPrimary.toArgb())
            .buttonTextSize(BUTTON_TEXT_SIZE_SP)
            // Leave buttonMinHeight unset so buttons wrap symmetrically around text + padding.
            .buttonPadding(BUTTON_PADDING_HORIZONTAL_DP, BUTTON_PADDING_VERTICAL_DP)
            .buttonCornerRadius(BUTTON_CORNER_RADIUS_DP)
            .nextButtonTypeface(uiSemiBold)
            .skipButtonTextColor(colors.textSecondary.toArgb())
            .skipButtonBackgroundColor(Color.TRANSPARENT)
            .skipButtonTypeface(uiRegular)
            .stepIndicatorColors(accentArgb, colors.divider.toArgb())
            .arrowColor(tooltipBgArgb)
            .respectReducedMotion(true)
            .build()
    }
}
