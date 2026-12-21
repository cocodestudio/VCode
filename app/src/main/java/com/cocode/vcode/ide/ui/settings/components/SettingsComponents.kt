package com.cocode.vcode.ide.ui.settings.components

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme

/**
 * Shared top-level scaffold for VCode Compose settings screens with a sticky header
 * and edge-to-edge themed background.
 */
@Composable
fun SettingsScreenScaffold(
    title: String,
    subtitle: String? = null,
    onNavigateBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    floatingActionButton: @Composable () -> Unit = {},
    scrollable: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val toolbarHeight = dimensionResource(EditorUiR.dimen.vcode_app_toolbar_height)
    val horizontalGap = dimensionResource(EditorUiR.dimen.vcode_app_gap_horizontal)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bgDeep)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Sticky top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(toolbarHeight)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onNavigateBack,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        painter = painterResource(id = EditorUiR.drawable.ic_chevron_left),
                        contentDescription = null,
                        tint = colors.textPrimary,
                        modifier = Modifier.size(24.dp)
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 4.dp)
                ) {
                    Text(
                        text = title,
                        color = colors.textPrimary,
                        style = typography.screenTitle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            color = colors.textSecondary,
                            style = typography.badge.copy(fontWeight = FontWeight.Normal),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                actions()
            }

            val bodyModifier = if (scrollable) {
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = horizontalGap)
                    .padding(top = 8.dp, bottom = 28.dp)
            } else {
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = horizontalGap)
            }

            Column(
                modifier = bodyModifier,
                verticalArrangement = Arrangement.spacedBy(16.dp),
                content = content
            )
        }

        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(20.dp)
        ) {
            floatingActionButton()
        }
    }
}

/**
 * Grouped settings card with a tracked uppercase header, 1.dp hairline border,
 * and automatic 1.dp hairline dividers between child rows.
 */
@Composable
fun SettingsSection(
    title: String,
    footer: String? = null,
    content: @Composable () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = title.uppercase(),
            color = colors.textSecondary,
            style = typography.sectionHeader,
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)
        )
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = colors.bgCard,
            border = BorderStroke(1.dp, colors.divider),
            shadowElevation = 0.dp
        ) {
            SubcomposeLayout(modifier = Modifier.fillMaxWidth()) { constraints ->
                val itemConstraints = constraints.copy(minHeight = 0)
                val itemPlaceables = subcompose("items", content).map { it.measure(itemConstraints) }

                val dividerPlaceables = if (itemPlaceables.size > 1) {
                    (0 until itemPlaceables.lastIndex).map { idx ->
                        subcompose("divider_$idx") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp)
                                    .height(1.dp)
                                    .background(colors.divider)
                            )
                        }.first().measure(itemConstraints)
                    }
                } else {
                    emptyList()
                }

                val totalHeight = itemPlaceables.sumOf { it.height } +
                    dividerPlaceables.sumOf { it.height }

                layout(constraints.maxWidth, totalHeight) {
                    var y = 0
                    itemPlaceables.forEachIndexed { idx, placeable ->
                        placeable.placeRelative(0, y)
                        y += placeable.height
                        if (idx < dividerPlaceables.size) {
                            val div = dividerPlaceables[idx]
                            div.placeRelative(0, y)
                            y += div.height
                        }
                    }
                }
            }
        }
        if (!footer.isNullOrBlank()) {
            Text(
                text = footer,
                color = colors.textSecondary,
                style = typography.badge.copy(
                    fontWeight = FontWeight.Normal,
                    lineHeight = typography.fieldLabel.lineHeight
                ),
                modifier = Modifier.padding(start = 6.dp, top = 6.dp)
            )
        }
    }
}

@Composable
fun SettingsToggleRow(
    title: String,
    description: String? = null,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.45f)
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        ) {
            Text(
                text = title,
                color = colors.textPrimary,
                style = typography.rowTitle
            )
            if (!description.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = description,
                    color = colors.textSecondary,
                    style = typography.description
                )
            }
        }
        VCodeSwitch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange
        )
    }
}

@Composable
fun SettingsStepperRow(
    title: String,
    description: String? = null,
    valueLabel: String,
    canDecrease: Boolean,
    canIncrease: Boolean,
    enabled: Boolean = true,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.45f)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        ) {
            Text(
                text = title,
                color = colors.textPrimary,
                style = typography.rowTitle
            )
            if (!description.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = description,
                    color = colors.textSecondary,
                    style = typography.description
                )
            }
        }
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(colors.bgElevated)
                .border(1.dp, colors.divider, RoundedCornerShape(8.dp))
                .padding(horizontal = 2.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .defaultMinSize(minWidth = 28.dp, minHeight = 28.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(enabled = enabled && canDecrease, onClick = onDecrease)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "-",
                    color = if (enabled && canDecrease) colors.textPrimary else colors.textHint,
                    style = typography.description.copy(fontWeight = FontWeight.SemiBold)
                )
            }
            Text(
                text = valueLabel,
                color = colors.textPrimary,
                style = typography.codeSmall,
                modifier = Modifier.padding(horizontal = 6.dp)
            )
            Box(
                modifier = Modifier
                    .defaultMinSize(minWidth = 28.dp, minHeight = 28.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(enabled = enabled && canIncrease, onClick = onIncrease)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "+",
                    color = if (enabled && canIncrease) colors.textPrimary else colors.textHint,
                    style = typography.description.copy(fontWeight = FontWeight.SemiBold)
                )
            }
        }
    }
}

@Composable
fun SettingsSelectionRow(
    title: String,
    description: String? = null,
    valueLabel: String,
    onClick: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        ) {
            Text(
                text = title,
                color = colors.textPrimary,
                style = typography.rowTitle
            )
            if (!description.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = description,
                    color = colors.textSecondary,
                    style = typography.description
                )
            }
        }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(colors.bgElevated)
                .padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Text(
                text = valueLabel,
                color = colors.accentPrimary,
                style = typography.codeBadge
            )
        }
        Spacer(modifier = Modifier.width(6.dp))
        Icon(
            painter = painterResource(id = EditorUiR.drawable.ic_chevron_right),
            contentDescription = null,
            tint = colors.textSecondary,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
fun SettingsNavigationRow(
    title: String,
    description: String? = null,
    @DrawableRes iconRes: Int? = null,
    badgeText: String? = null,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.45f)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (iconRes != null) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.bgElevated),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(id = iconRes),
                    contentDescription = null,
                    tint = colors.accentPrimary,
                    modifier = Modifier.size(18.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp)
        ) {
            Text(
                text = title,
                color = colors.textPrimary,
                style = typography.rowTitle
            )
            if (!description.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = description,
                    color = colors.textSecondary,
                    style = typography.description
                )
            }
        }
        if (!badgeText.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(colors.primaryContainer)
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text(
                    text = badgeText,
                    color = colors.onPrimaryContainer,
                    style = typography.badge
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
        }
        Icon(
            painter = painterResource(id = EditorUiR.drawable.ic_chevron_right),
            contentDescription = null,
            tint = colors.textSecondary,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
fun SettingsRadioRow(
    title: String,
    description: String? = null,
    selected: Boolean,
    onClick: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        VCodeRadioButton(selected = selected)
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = colors.textPrimary,
                style = typography.rowTitle.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                )
            )
            if (!description.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = description,
                    color = colors.textSecondary,
                    style = typography.description
                )
            }
        }
    }
}

@Composable
fun SettingsTextInputRow(
    title: String,
    description: String? = null,
    value: String,
    placeholder: String = "",
    onValueChange: (String) -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Text(
            text = title,
            color = colors.textPrimary,
            style = typography.rowTitle
        )
        if (!description.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = description,
                color = colors.textSecondary,
                style = typography.description
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        VCodeTextField(
            value = value,
            onValueChange = onValueChange,
            placeholder = placeholder,
            monospace = true,
            containerColor = colors.bgElevated
        )
    }
}

@Composable
fun SettingsSearchBar(
    query: String,
    placeholder: String,
    onQueryChange: (String) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    var isFocused by remember { mutableStateOf(false) }
    val borderColor by animateColorAsState(
        targetValue = if (isFocused) colors.accentPrimary else colors.outline,
        animationSpec = tween(durationMillis = 150),
        label = "searchBarBorder"
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(colors.bgCard)
            .border(1.dp, borderColor, RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painter = painterResource(id = EditorUiR.drawable.ic_magnifying_glass),
            contentDescription = null,
            tint = colors.textSecondary,
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.width(10.dp))
        Box(modifier = Modifier.weight(1f)) {
            if (query.isEmpty()) {
                Text(
                    text = placeholder,
                    color = colors.textHint,
                    style = typography.input.copy(color = colors.textHint)
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = typography.input.copy(color = colors.textPrimary),
                cursorBrush = SolidColor(colors.accentPrimary),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { isFocused = it.isFocused }
            )
        }
        if (query.isNotEmpty()) {
            Spacer(modifier = Modifier.width(4.dp))
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onClear),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(colors.bgElevated),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(id = EditorUiR.drawable.ic_xmark),
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(12.dp)
                    )
                }
            }
        }
    }
}

/**
 * Modal option picker matching VCode's 20dp `bgElevated` dialog spec.
 */
@Composable
fun <T> SettingsChoiceDialog(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val horizontalGap = dimensionResource(EditorUiR.dimen.vcode_app_gap_horizontal)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(0.86f)
                .widthIn(max = dimensionResource(EditorUiR.dimen.dialog_max_width)),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = colors.bgElevated,
                border = BorderStroke(1.dp, colors.divider),
                shadowElevation = 0.dp
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 20.dp)
                ) {
                    Text(
                        text = title,
                        color = colors.textPrimary,
                        style = typography.dialogTitle,
                        modifier = Modifier
                            .padding(start = 20.dp, end = 20.dp, bottom = 16.dp)
                    )
                    options.forEach { (value, label) ->
                        val isSelected = value == selected
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(value) }
                                .padding(horizontal = horizontalGap, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = label,
                                color = if (isSelected) colors.accentPrimary else colors.textPrimary,
                                style = typography.body.copy(
                                    fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal
                                ),
                                modifier = Modifier.weight(1f)
                            )
                            if (isSelected) {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_check),
                                    contentDescription = null,
                                    tint = colors.accentPrimary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp, end = 8.dp),
                        horizontalArrangement = Arrangement.End
                    ) {
                        VCodeTextButton(
                            text = stringResource(EditorUiR.string.vcode_action_cancel),
                            onClick = onDismiss,
                            contentColor = colors.textSecondary
                        )
                    }
                }
            }
        }
    }
}

/**
 * Reusable VCode Compose alert dialog (20dp corners, bgElevated, 1dp divider border, tablet max width).
 */
@Composable
fun VCodeAlertDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismissLabel: String? = null,
    isDestructive: Boolean = false
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(0.86f)
                .widthIn(max = dimensionResource(EditorUiR.dimen.dialog_max_width)),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = colors.bgElevated,
                border = BorderStroke(1.dp, colors.divider),
                shadowElevation = 0.dp
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp)
                ) {
                    Text(
                        text = title,
                        color = colors.textPrimary,
                        style = typography.dialogTitle
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = message,
                        color = colors.textSecondary,
                        style = typography.description
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (!dismissLabel.isNullOrBlank()) {
                            VCodeTextButton(
                                text = dismissLabel,
                                onClick = onDismiss,
                                contentColor = colors.textSecondary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                        if (isDestructive) {
                            VCodeDangerButton(
                                text = confirmLabel,
                                onClick = onConfirm,
                                useTextButtonTypography = true
                            )
                        } else {
                            VCodeTextButton(
                                text = confirmLabel,
                                onClick = onConfirm,
                                contentColor = colors.accentPrimary
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Callout card shown at the bottom of settings screens to link users to project-override
 * or configuration documentation without crowding the primary option groups.
 */
@Composable
fun SettingsInfoTipCard(
    title: String,
    description: String,
    actionLabel: String,
    onActionClick: () -> Unit,
    modifier: Modifier = Modifier,
    @DrawableRes iconRes: Int = EditorUiR.drawable.ic_lightbulb
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val shape = RoundedCornerShape(16.dp)

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(role = Role.Button, onClick = onActionClick),
        shape = shape,
        color = colors.bgCard,
        border = BorderStroke(1.dp, colors.accentPrimary.copy(alpha = 0.25f)),
        shadowElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.accentPrimary.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(id = iconRes),
                    contentDescription = null,
                    tint = colors.accentPrimary,
                    modifier = Modifier.size(18.dp)
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = title,
                    color = colors.textPrimary,
                    style = typography.button
                )
                Text(
                    text = description,
                    color = colors.textSecondary,
                    style = typography.description
                )
                Spacer(modifier = Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = actionLabel,
                        color = colors.accentPrimary,
                        style = typography.fieldLabel.copy(fontWeight = FontWeight.SemiBold)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(
                        painter = painterResource(id = EditorUiR.drawable.ic_chevron_right),
                        contentDescription = null,
                        tint = colors.accentPrimary,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }
    }
}

/**
 * Unified empty state (52dp bare icon, 16sp SemiBold title, 13sp description, optional pill CTA).
 */
@Composable
fun VCodeEmptyState(
    @DrawableRes iconRes: Int,
    title: String? = null,
    modifier: Modifier = Modifier,
    description: String? = null,
    iconTint: Color = VCodeTheme.colors.textHint,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val hasTitle = !title.isNullOrBlank()
    val hasDescription = !description.isNullOrBlank()

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                painter = painterResource(id = iconRes),
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(52.dp)
            )
            if (hasTitle || hasDescription) {
                Spacer(modifier = Modifier.height(16.dp))
            }
            if (hasTitle) {
                Text(
                    text = title!!,
                    color = colors.textPrimary,
                    style = typography.dialogTitle,
                    textAlign = TextAlign.Center
                )
            }
            if (hasTitle && hasDescription) {
                Spacer(modifier = Modifier.height(6.dp))
            }
            if (hasDescription) {
                Text(
                    text = description!!,
                    color = colors.textSecondary,
                    style = typography.emptyDescription,
                    textAlign = TextAlign.Center
                )
            }
            if (!actionLabel.isNullOrBlank() && onActionClick != null) {
                Spacer(modifier = Modifier.height(20.dp))
                VCodePrimaryButton(
                    text = actionLabel,
                    onClick = onActionClick
                )
            }
        }
    }
}

/**
 * Opens an external documentation URL in the user's browser, showing a short toast if none is available.
 */
fun openExternalUrl(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, R.string.vcode_no_browser_app_found_to, Toast.LENGTH_SHORT).show()
    }
}

/**
 * Launches Google Play directly on the app's listing, falling back to the browser URL when the Play Store app is unavailable.
 */
fun openPlayStoreListing(context: Context) {
    val packageName = context.packageName
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$packageName")))
    } catch (_: ActivityNotFoundException) {
        openExternalUrl(context, "https://play.google.com/store/apps/details?id=$packageName")
    }
}

/**
 * Opens Android's share sheet with a pre-filled invite and Play Store link for VCode.
 */
fun shareAppLink(context: Context) {
    val playUrl = "https://play.google.com/store/apps/details?id=${context.packageName}"
    val shareIntent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, context.getString(R.string.vcode_share_app_text, playUrl))
    }
    try {
        context.startActivity(
            Intent.createChooser(shareIntent, context.getString(R.string.vcode_share_app_chooser_title))
        )
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, R.string.vcode_no_browser_app_found_to, Toast.LENGTH_SHORT).show()
    }
}
