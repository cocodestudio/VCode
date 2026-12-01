package com.cocode.vcode.ide.views.compose.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

@Immutable
data class VCodeColors(
    val isDark: Boolean,
    val bgDeep: Color,
    val bgSurface: Color,
    val bgCard: Color,
    val bgElevated: Color,
    val surfaceVariant: Color,
    val onSurfaceVariant: Color,
    val divider: Color,
    val outline: Color,
    val outlineVariant: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textHint: Color,
    val accentPrimary: Color,
    val onPrimary: Color,
    val primaryContainer: Color,
    val onPrimaryContainer: Color,
    val accentSecondary: Color,
    val accentSuccess: Color,
    val accentWarning: Color,
    val accentError: Color,
    val accentJson: Color,
    val selectionHighlight: Color,
    val popupBackground: Color,
    val popupBorder: Color,
    val popupTextPrimary: Color,
    val popupTextSecondary: Color,
    val popupSelectionBackground: Color,
    val popupSelectionIndicator: Color
)

val LightVCodeColors = VCodeColors(
    isDark = false,
    bgDeep = Color(0xFFF0F2F8),
    bgSurface = Color(0xFFFFFFFF),
    bgCard = Color(0xFFF7F8FC),
    bgElevated = Color(0xFFECEEF6),
    surfaceVariant = Color(0xFFE1E4F0),
    onSurfaceVariant = Color(0xFF5A6080),
    divider = Color(0xFFDDE0EC),
    outline = Color(0xFFDDE0EC),
    outlineVariant = Color(0xFFC1C4D0),
    textPrimary = Color(0xFF0D0F1A),
    textSecondary = Color(0xFF5A6080),
    textHint = Color(0xFF9BA3C0),
    accentPrimary = Color(0xFF2B6EE8),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD6E4FF),
    onPrimaryContainer = Color(0xFF001A41),
    accentSecondary = Color(0xFF6340E0),
    accentSuccess = Color(0xFF1FB870),
    accentWarning = Color(0xFFD4850A),
    accentError = Color(0xFFD93B38),
    accentJson = Color(0xFFB58B00),
    selectionHighlight = Color(0x4D2B6EE8),
    popupBackground = Color(0xFFFFFFFF),
    popupBorder = Color(0xFFDCE1EC),
    popupTextPrimary = Color(0xFF0D0F1A),
    popupTextSecondary = Color(0xFF474D66),
    popupSelectionBackground = Color(0xFFEEF1F7),
    popupSelectionIndicator = Color(0xFF363E57)
)

val DarkVCodeColors = VCodeColors(
    isDark = true,
    bgDeep = Color(0xFF0D0F14),
    bgSurface = Color(0xFF13161E),
    bgCard = Color(0xFF1C2030),
    bgElevated = Color(0xFF242840),
    surfaceVariant = Color(0xFF242840),
    onSurfaceVariant = Color(0xFF7B82A0),
    divider = Color(0xFF1E2235),
    outline = Color(0xFF1E2235),
    outlineVariant = Color(0xFF3A3F5C),
    textPrimary = Color(0xFFE8EAF2),
    textSecondary = Color(0xFF7B82A0),
    textHint = Color(0xFF3E4560),
    accentPrimary = Color(0xFF4F8EF7),
    onPrimary = Color(0xFF00327A),
    primaryContainer = Color(0xFF004799),
    onPrimaryContainer = Color(0xFFD6E4FF),
    accentSecondary = Color(0xFF7C5CFC),
    accentSuccess = Color(0xFF3DD68C),
    accentWarning = Color(0xFFF5A623),
    accentError = Color(0xFFF25F5C),
    accentJson = Color(0xFFE5C07B),
    selectionHighlight = Color(0x4D4F8EF7),
    popupBackground = Color(0xFF1E2333),
    popupBorder = Color(0xFF353C54),
    popupTextPrimary = Color(0xFFF1F3FA),
    popupTextSecondary = Color(0xFFA3ACC9),
    popupSelectionBackground = Color(0xFF2B3248),
    popupSelectionIndicator = Color(0xFFC2CAE0)
)

val LocalVCodeColors = staticCompositionLocalOf { LightVCodeColors }
