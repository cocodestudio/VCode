package com.cocode.vcode.ide.views.compose.theme

import android.content.Context
import android.content.res.AssetManager
import androidx.compose.material3.Typography
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.cocode.vcode.ide.utils.FontManager

@Immutable
data class VCodeTypography(
    val codeFontFamily: FontFamily,
    val uiFontFamily: FontFamily,
    val materialTypography: Typography,
    val screenTitle: TextStyle,
    val modalTitle: TextStyle,
    val dialogTitle: TextStyle,
    val sectionHeader: TextStyle,
    val rowTitle: TextStyle,
    val fieldLabel: TextStyle,
    val body: TextStyle,
    val input: TextStyle,
    val description: TextStyle,
    val emptyDescription: TextStyle,
    val button: TextStyle,
    val textButton: TextStyle,
    val badge: TextStyle,
    val code: TextStyle,
    val codeSmall: TextStyle,
    val codeBadge: TextStyle
) {
    companion object {
        private const val CODE_REGULAR = "fonts/JetBrainsMono-Regular.ttf"
        private const val CODE_BOLD = "fonts/JetBrainsMono-Bold.ttf"
        private const val UI_REGULAR = "fonts/Sora-Regular.ttf"
        private const val UI_MEDIUM = "fonts/Sora-Medium.ttf"
        private const val UI_SEMIBOLD = "fonts/Sora-SemiBold.ttf"

        val Fallback = create(FontFamily.Monospace, FontFamily.SansSerif)

        fun create(codeFontFamily: FontFamily, uiFontFamily: FontFamily): VCodeTypography {
            val screenTitle = TextStyle(fontFamily = uiFontFamily, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 28.sp)
            val modalTitle = TextStyle(fontFamily = uiFontFamily, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, lineHeight = 24.sp)
            val dialogTitle = TextStyle(fontFamily = uiFontFamily, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp)
            val sectionHeader = TextStyle(fontFamily = uiFontFamily, fontWeight = FontWeight.SemiBold, fontSize = 11.sp, lineHeight = 16.sp, letterSpacing = 0.8.sp)
            val rowTitle = TextStyle(fontFamily = uiFontFamily, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp)
            val fieldLabel = TextStyle(fontFamily = uiFontFamily, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp)
            val body = TextStyle(fontFamily = uiFontFamily, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp)
            val input = TextStyle(fontFamily = uiFontFamily, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 18.sp)
            val description = TextStyle(fontFamily = uiFontFamily, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 17.sp)
            val emptyDescription = TextStyle(fontFamily = uiFontFamily, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 18.sp)
            val button = TextStyle(fontFamily = uiFontFamily, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, lineHeight = 18.sp, letterSpacing = 0.sp)
            val textButton = TextStyle(fontFamily = uiFontFamily, fontWeight = FontWeight.SemiBold, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.sp)
            val badge = TextStyle(fontFamily = uiFontFamily, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 0.2.sp)
            val code = TextStyle(fontFamily = codeFontFamily, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 18.sp)
            val codeSmall = TextStyle(fontFamily = codeFontFamily, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 16.sp)
            val codeBadge = TextStyle(fontFamily = codeFontFamily, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 14.sp)

            val materialTypography = Typography(
                displayLarge = TextStyle(fontFamily = uiFontFamily, fontWeight = FontWeight.SemiBold, fontSize = 32.sp, lineHeight = 40.sp),
                displayMedium = TextStyle(fontFamily = uiFontFamily, fontWeight = FontWeight.SemiBold, fontSize = 28.sp, lineHeight = 36.sp),
                displaySmall = TextStyle(fontFamily = uiFontFamily, fontWeight = FontWeight.SemiBold, fontSize = 24.sp, lineHeight = 32.sp),
                headlineLarge = TextStyle(fontFamily = uiFontFamily, fontWeight = FontWeight.SemiBold, fontSize = 24.sp, lineHeight = 32.sp),
                headlineMedium = TextStyle(fontFamily = uiFontFamily, fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 28.sp),
                headlineSmall = screenTitle,
                titleLarge = screenTitle,
                titleMedium = dialogTitle,
                titleSmall = rowTitle,
                bodyLarge = body,
                bodyMedium = emptyDescription,
                bodySmall = badge,
                labelLarge = button,
                labelMedium = fieldLabel,
                labelSmall = badge
            )
            return VCodeTypography(
                codeFontFamily = codeFontFamily,
                uiFontFamily = uiFontFamily,
                materialTypography = materialTypography,
                screenTitle = screenTitle,
                modalTitle = modalTitle,
                dialogTitle = dialogTitle,
                sectionHeader = sectionHeader,
                rowTitle = rowTitle,
                fieldLabel = fieldLabel,
                body = body,
                input = input,
                description = description,
                emptyDescription = emptyDescription,
                button = button,
                textButton = textButton,
                badge = badge,
                code = code,
                codeSmall = codeSmall,
                codeBadge = codeBadge
            )
        }

        @Volatile
        private var cached: VCodeTypography? = null

        fun fromContext(context: Context?): VCodeTypography {
            if (context == null) return Fallback
            cached?.let { return it }
            // Warm FontManager's shared Typeface cache for Java/Canvas views alongside Compose.
            runCatching {
                FontManager.getInstance().getCodeFont(context)
                FontManager.getInstance().getUiFont(context)
            }
            val assets = runCatching { context.applicationContext.assets }.getOrNull() ?: return Fallback

            val codeFamily = loadCodeFontFamily(assets)
            val uiFamily = loadUiFontFamily(assets)
            return create(codeFamily, uiFamily).also { cached = it }
        }

        private fun loadCodeFontFamily(assets: AssetManager): FontFamily {
            val fonts = buildList {
                if (assetExists(assets, CODE_REGULAR)) {
                    add(Font(CODE_REGULAR, assets, FontWeight.Normal))
                }
                if (assetExists(assets, CODE_BOLD)) {
                    add(Font(CODE_BOLD, assets, FontWeight.Bold))
                }
            }
            return if (fonts.isNotEmpty()) FontFamily(fonts) else FontFamily.Monospace
        }

        private fun loadUiFontFamily(assets: AssetManager): FontFamily {
            val fonts = buildList {
                if (assetExists(assets, UI_REGULAR)) {
                    add(Font(UI_REGULAR, assets, FontWeight.Normal))
                }
                if (assetExists(assets, UI_MEDIUM)) {
                    add(Font(UI_MEDIUM, assets, FontWeight.Medium))
                }
                if (assetExists(assets, UI_SEMIBOLD)) {
                    add(Font(UI_SEMIBOLD, assets, FontWeight.SemiBold))
                }
            }
            return if (fonts.isNotEmpty()) FontFamily(fonts) else FontFamily.SansSerif
        }

        private fun assetExists(assets: AssetManager, path: String): Boolean {
            return runCatching {
                assets.open(path).close()
                true
            }.getOrDefault(false)
        }
    }
}

val LocalVCodeTypography = staticCompositionLocalOf { VCodeTypography.Fallback }
