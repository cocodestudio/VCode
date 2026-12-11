package com.cocode.vcode.ide.views.compose.theme

import android.content.res.Configuration
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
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
    darkTheme: Boolean = resolveIsDarkTheme(),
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

@Composable
private fun resolveIsDarkTheme(): Boolean {
    // Prefer the Activity/View's AppCompat-aware configuration over a raw system lookup so
    // explicit Light mode stays Light even when the device is set to dark mode.
    val configNightMask = LocalConfiguration.current.uiMode and Configuration.UI_MODE_NIGHT_MASK
    if (configNightMask != Configuration.UI_MODE_NIGHT_UNDEFINED) {
        return configNightMask == Configuration.UI_MODE_NIGHT_YES
    }
    val contextNightMask = LocalContext.current.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
    if (contextNightMask != Configuration.UI_MODE_NIGHT_UNDEFINED) {
        return contextNightMask == Configuration.UI_MODE_NIGHT_YES
    }
    return isSystemInDarkTheme()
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
            onError = onError,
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
            onError = onError,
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
