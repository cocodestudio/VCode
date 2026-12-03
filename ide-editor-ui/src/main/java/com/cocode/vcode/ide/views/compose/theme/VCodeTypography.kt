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
    val materialTypography: Typography
) {
    companion object {
        private const val CODE_REGULAR = "fonts/JetBrainsMono-Regular.ttf"
        private const val CODE_BOLD = "fonts/JetBrainsMono-Bold.ttf"
        private const val UI_REGULAR = "fonts/Sora-Regular.ttf"
        private const val UI_MEDIUM = "fonts/Sora-Medium.ttf"
        private const val UI_SEMIBOLD = "fonts/Sora-SemiBold.ttf"

        val Fallback = create(FontFamily.Monospace, FontFamily.SansSerif)

        fun create(codeFontFamily: FontFamily, uiFontFamily: FontFamily): VCodeTypography {
            val materialTypography = Typography(
                bodyLarge = TextStyle(fontFamily = uiFontFamily, fontSize = 14.sp),
                bodyMedium = TextStyle(fontFamily = uiFontFamily, fontSize = 13.sp),
                bodySmall = TextStyle(fontFamily = uiFontFamily, fontSize = 11.sp),
                labelLarge = TextStyle(fontFamily = uiFontFamily, fontWeight = FontWeight.Medium, fontSize = 13.sp),
                labelMedium = TextStyle(fontFamily = uiFontFamily, fontWeight = FontWeight.Medium, fontSize = 11.sp),
                labelSmall = TextStyle(fontFamily = uiFontFamily, fontWeight = FontWeight.Medium, fontSize = 10.sp)
            )
            return VCodeTypography(
                codeFontFamily = codeFontFamily,
                uiFontFamily = uiFontFamily,
                materialTypography = materialTypography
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
