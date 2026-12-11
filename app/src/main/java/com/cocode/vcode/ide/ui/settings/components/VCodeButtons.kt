package com.cocode.vcode.ide.ui.settings.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme

private val BUTTON_HEIGHT = 40.dp
private val BUTTON_PADDING = PaddingValues(horizontal = 24.dp, vertical = 12.dp)
private val TEXT_BUTTON_PADDING = PaddingValues(horizontal = 16.dp, vertical = 12.dp)

/**
 * Unified compact full-pill primary CTA button (40dp height, 13sp Sora SemiBold).
 */
@Composable
fun VCodePrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    useTextButtonTypography: Boolean = false
) {
    val colors = VCodeTheme.colors
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(BUTTON_HEIGHT),
        shape = CircleShape,
        contentPadding = BUTTON_PADDING,
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.accentPrimary,
            contentColor = colors.onPrimary,
            disabledContainerColor = colors.accentPrimary.copy(alpha = 0.4f),
            disabledContentColor = colors.onPrimary.copy(alpha = 0.7f)
        )
    ) {
        ButtonLabel(text = text, isTextButton = useTextButtonTypography)
    }
}

/**
 * Unified compact full-pill tonal secondary button (40dp height, 13sp Sora SemiBold).
 */
@Composable
fun VCodeTonalButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    useTextButtonTypography: Boolean = false
) {
    val colors = VCodeTheme.colors
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(BUTTON_HEIGHT),
        shape = CircleShape,
        contentPadding = BUTTON_PADDING,
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = colors.bgElevated,
            contentColor = colors.textPrimary
        )
    ) {
        ButtonLabel(text = text, isTextButton = useTextButtonTypography)
    }
}

/**
 * Unified compact full-pill outlined button (40dp height, 1dp outline border, 13sp Sora SemiBold).
 */
@Composable
fun VCodeOutlinedButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    borderColor: Color? = null,
    contentColor: Color? = null,
    useTextButtonTypography: Boolean = false
) {
    val colors = VCodeTheme.colors
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(BUTTON_HEIGHT),
        shape = CircleShape,
        contentPadding = BUTTON_PADDING,
        border = BorderStroke(1.dp, borderColor ?: colors.outline),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = contentColor ?: colors.textPrimary
        )
    ) {
        ButtonLabel(text = text, isTextButton = useTextButtonTypography)
    }
}

/**
 * Unified compact full-pill text button (40dp height, 12sp Sora SemiBold).
 */
@Composable
fun VCodeTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentColor: Color? = null
) {
    val colors = VCodeTheme.colors
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(BUTTON_HEIGHT),
        shape = CircleShape,
        contentPadding = TEXT_BUTTON_PADDING,
        colors = ButtonDefaults.textButtonColors(
            contentColor = contentColor ?: colors.accentPrimary
        )
    ) {
        ButtonLabel(text = text, isTextButton = true)
    }
}

/**
 * Unified compact full-pill destructive button using `accentError` / `onError` contrast tokens.
 */
@Composable
fun VCodeDangerButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    useTextButtonTypography: Boolean = false
) {
    val colors = VCodeTheme.colors
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(BUTTON_HEIGHT),
        shape = CircleShape,
        contentPadding = BUTTON_PADDING,
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.accentError,
            contentColor = colors.onError,
            disabledContainerColor = colors.accentError.copy(alpha = 0.4f),
            disabledContentColor = colors.onError.copy(alpha = 0.7f)
        )
    ) {
        ButtonLabel(text = text, isTextButton = useTextButtonTypography)
    }
}

/**
 * Unified 56dp circular FloatingActionButton using `painterResource` vector icons.
 */
@Composable
fun VCodeFab(
    @DrawableRes iconRes: Int,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = VCodeTheme.colors
    FloatingActionButton(
        onClick = onClick,
        modifier = modifier.size(56.dp),
        shape = CircleShape,
        containerColor = colors.accentPrimary,
        contentColor = colors.onPrimary,
        elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 2.dp)
    ) {
        Icon(
            painter = painterResource(id = iconRes),
            contentDescription = contentDescription,
            modifier = Modifier.size(22.dp)
        )
    }
}

@Composable
private fun ButtonLabel(
    text: String,
    isTextButton: Boolean = false
) {
    val typography = VCodeTheme.typography
    Text(
        text = text,
        style = if (isTextButton) typography.textButton else typography.button,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}
