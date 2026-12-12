package com.cocode.vcode.ide.ui.settings.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme

private val INPUT_SHAPE = RoundedCornerShape(12.dp)

/**
 * Unified VCode text input field (48dp minHeight, 12dp radius, 1dp animated focus/error border).
 */
@Composable
fun VCodeTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    fieldModifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String = "",
    errorText: String? = null,
    monospace: Boolean = false,
    singleLine: Boolean = true,
    containerColor: Color? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    leadingContent: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null
) {
    VCodeTextFieldShell(
        isEmpty = value.isEmpty(),
        label = label,
        placeholder = placeholder,
        helperText = null,
        errorText = errorText,
        monospace = monospace,
        containerColor = containerColor,
        modifier = modifier,
        leadingContent = leadingContent,
        trailingContent = trailingContent
    ) { textStyle, onFocusChanged ->
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = singleLine,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            textStyle = textStyle,
            cursorBrush = SolidColor(VCodeTheme.colors.accentPrimary),
            modifier = fieldModifier
                .fillMaxWidth()
                .onFocusChanged { onFocusChanged(it.isFocused) }
        )
    }
}

/**
 * [TextFieldValue] overload of [VCodeTextField] supporting programmatic selection ranges
 * and optional helper text below the input container.
 */
@Composable
fun VCodeTextField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    modifier: Modifier = Modifier,
    fieldModifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String = "",
    helperText: String? = null,
    errorText: String? = null,
    monospace: Boolean = false,
    singleLine: Boolean = true,
    containerColor: Color? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    leadingContent: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null
) {
    VCodeTextFieldShell(
        isEmpty = value.text.isEmpty(),
        label = label,
        placeholder = placeholder,
        helperText = helperText,
        errorText = errorText,
        monospace = monospace,
        containerColor = containerColor,
        modifier = modifier,
        leadingContent = leadingContent,
        trailingContent = trailingContent
    ) { textStyle, onFocusChanged ->
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = singleLine,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            textStyle = textStyle,
            cursorBrush = SolidColor(VCodeTheme.colors.accentPrimary),
            modifier = fieldModifier
                .fillMaxWidth()
                .onFocusChanged { onFocusChanged(it.isFocused) }
        )
    }
}

@Composable
private fun VCodeTextFieldShell(
    isEmpty: Boolean,
    label: String?,
    placeholder: String,
    helperText: String?,
    errorText: String?,
    monospace: Boolean,
    containerColor: Color?,
    modifier: Modifier = Modifier,
    leadingContent: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
    fieldContent: @Composable (textStyle: androidx.compose.ui.text.TextStyle, onFocusChanged: (Boolean) -> Unit) -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    var isFocused by remember { mutableStateOf(false) }

    val targetBorderColor = when {
        !errorText.isNullOrBlank() -> colors.accentError
        isFocused -> colors.accentPrimary
        else -> colors.outline
    }
    val borderColor by animateColorAsState(
        targetValue = targetBorderColor,
        animationSpec = tween(durationMillis = 150),
        label = "vcodeTextFieldBorder"
    )
    val textStyle = (if (monospace) typography.code else typography.input).copy(color = colors.textPrimary)

    Column(modifier = modifier.fillMaxWidth()) {
        if (!label.isNullOrBlank()) {
            Text(
                text = label,
                color = colors.textSecondary,
                style = typography.fieldLabel
            )
            Spacer(modifier = Modifier.height(6.dp))
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .clip(INPUT_SHAPE)
                .background(containerColor ?: colors.bgCard)
                .border(1.dp, borderColor, INPUT_SHAPE)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (leadingContent != null) {
                leadingContent()
                Spacer(modifier = Modifier.width(4.dp))
            }
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart
            ) {
                if (isEmpty && placeholder.isNotEmpty()) {
                    Text(
                        text = placeholder,
                        color = colors.textHint,
                        style = textStyle.copy(color = colors.textHint)
                    )
                }
                fieldContent(textStyle) { isFocused = it }
            }
            if (trailingContent != null) {
                Spacer(modifier = Modifier.width(8.dp))
                trailingContent()
            }
        }
        if (!errorText.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = errorText,
                color = colors.accentError,
                style = typography.badge.copy(fontWeight = FontWeight.Normal)
            )
        } else if (!helperText.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = helperText,
                color = colors.textHint,
                style = typography.badge.copy(fontWeight = FontWeight.Normal)
            )
        }
    }
}
