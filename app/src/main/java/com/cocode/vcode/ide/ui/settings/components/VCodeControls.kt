package com.cocode.vcode.ide.ui.settings.components

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.unit.dp
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme

/**
 * Unified VCode Compose Checkbox using VCodeTheme color tokens.
 */
@Composable
fun VCodeCheckbox(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val colors = VCodeTheme.colors
    Checkbox(
        checked = checked,
        onCheckedChange = onCheckedChange,
        enabled = enabled,
        modifier = modifier,
        colors = CheckboxDefaults.colors(
            checkedColor = colors.accentPrimary,
            uncheckedColor = colors.outlineVariant,
            checkmarkColor = colors.onPrimary,
            disabledCheckedColor = colors.accentPrimary.copy(alpha = 0.45f),
            disabledUncheckedColor = colors.textHint
        )
    )
}

/**
 * Unified VCode Compose RadioButton indicator matching VCodeTheme selection tokens.
 */
@Composable
fun VCodeRadioButton(
    selected: Boolean,
    modifier: Modifier = Modifier
) {
    val colors = VCodeTheme.colors
    Box(
        modifier = modifier
            .size(20.dp)
            .clip(CircleShape)
            .border(
                width = if (selected) 6.dp else 2.dp,
                color = if (selected) colors.accentPrimary else colors.outlineVariant,
                shape = CircleShape
            )
    )
}

/**
 * Unified VCode Compose Switch using VCodeTheme surface, border, and accent tokens.
 */
@Composable
fun VCodeSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val colors = VCodeTheme.colors
    Switch(
        checked = checked,
        enabled = enabled,
        onCheckedChange = onCheckedChange,
        modifier = modifier.scale(0.85f),
        colors = SwitchDefaults.colors(
            checkedThumbColor = colors.onPrimary,
            checkedTrackColor = colors.accentPrimary,
            uncheckedThumbColor = colors.textSecondary,
            uncheckedTrackColor = colors.bgElevated,
            uncheckedBorderColor = colors.outlineVariant,
            disabledCheckedThumbColor = colors.onPrimary,
            disabledCheckedTrackColor = colors.accentPrimary.copy(alpha = 0.5f),
            disabledUncheckedThumbColor = colors.textHint,
            disabledUncheckedTrackColor = colors.bgElevated
        )
    )
}
