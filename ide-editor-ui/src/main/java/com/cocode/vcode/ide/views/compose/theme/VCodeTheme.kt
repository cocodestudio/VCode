package com.cocode.vcode.ide.views.compose.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

object VCodeTheme {
    val colors: VCodeColors
        @Composable
        @ReadOnlyComposable
        get() = LocalVCodeColors.current

    val typography: VCodeTypography
        @Composable
        @ReadOnlyComposable
        get() = LocalVCodeTypography.current
}

@Composable
fun VCodeTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colors = if (darkTheme) DarkVCodeColors else LightVCodeColors
    val context = LocalContext.current
    val typography = remember(context) { VCodeTypography.fromContext(context) }
    val materialColors = remember(colors) { colors.toMaterialColorScheme() }

    CompositionLocalProvider(
        LocalVCodeColors provides colors,
        LocalVCodeTypography provides typography
    ) {
        MaterialTheme(
            colorScheme = materialColors,
            typography = typography.materialTypography,
            content = content
        )
    }
}

private fun VCodeColors.toMaterialColorScheme(): ColorScheme {
    return if (isDark) {
        darkColorScheme(
            primary = accentPrimary,
            onPrimary = onPrimary,
            primaryContainer = primaryContainer,
            onPrimaryContainer = onPrimaryContainer,
            secondary = accentSecondary,
            tertiary = accentSuccess,
            error = accentError,
            background = bgDeep,
            onBackground = textPrimary,
            surface = bgSurface,
            onSurface = textPrimary,
            surfaceVariant = surfaceVariant,
            onSurfaceVariant = onSurfaceVariant,
            surfaceContainerLowest = bgDeep,
            surfaceContainerLow = bgSurface,
            surfaceContainer = bgCard,
            surfaceContainerHigh = bgElevated,
            surfaceContainerHighest = bgElevated,
            outline = outline,
            outlineVariant = outlineVariant
        )
    } else {
        lightColorScheme(
            primary = accentPrimary,
            onPrimary = onPrimary,
            primaryContainer = primaryContainer,
            onPrimaryContainer = onPrimaryContainer,
            secondary = accentSecondary,
            tertiary = accentSuccess,
            error = accentError,
            background = bgDeep,
            onBackground = textPrimary,
            surface = bgSurface,
            onSurface = textPrimary,
            surfaceVariant = surfaceVariant,
            onSurfaceVariant = onSurfaceVariant,
            surfaceContainerLowest = bgDeep,
            surfaceContainerLow = bgSurface,
            surfaceContainer = bgCard,
            surfaceContainerHigh = bgElevated,
            surfaceContainerHighest = bgElevated,
            outline = outline,
            outlineVariant = outlineVariant
        )
    }
}
