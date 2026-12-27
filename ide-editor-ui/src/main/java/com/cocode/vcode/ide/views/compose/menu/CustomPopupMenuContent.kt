package com.cocode.vcode.ide.views.compose.menu

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cocode.vcode.ide.editor.ui.R
import com.cocode.vcode.ide.views.compose.popup.BouncyPopupSurface
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme

private val MENU_CORNER_RADIUS = 10.dp
private val ROW_HORIZONTAL_PADDING = 14.dp
private val ROW_VERTICAL_PADDING = 11.dp
private val ICON_SIZE = 18.dp
private val ICON_TEXT_GAP = 12.dp
private val CONTAINER_VERTICAL_PADDING = 8.dp
private val DIVIDER_VERTICAL_PADDING = 4.dp

/**
 * Animated Jetpack Compose popup menu hosted inside [BouncyPopupSurface].
 * Supports action items, interactive toggle/switch items, hairline dividers,
 * and vertical scrolling when constrained by display height.
 */
@Composable
fun CustomPopupMenuContent(
    state: CustomPopupMenuState,
    animationsEnabled: Boolean,
    onActionClick: (PopupMenuEntry.ActionItem) -> Unit,
    onToggleClick: (PopupMenuEntry.ToggleItem, Boolean) -> Unit,
    onQuickActionClick: (QuickActionItem) -> Unit = { it.onClick() },
    onContentSizeChanged: ((widthPx: Int, heightPx: Int) -> Unit)? = null,
    onExitAnimationComplete: () -> Unit = {}
) {
    val colors = VCodeTheme.colors
    val cardBackground = state.customCardBackgroundColor?.let { Color(it) }
    val textColor = state.customTextColor?.let { Color(it) } ?: colors.popupTextPrimary

    BouncyPopupSurface(
        visible = state.isVisible,
        isAboveCursor = state.isAboveCursor,
        animationsEnabled = animationsEnabled,
        shape = RoundedCornerShape(MENU_CORNER_RADIUS),
        backgroundColor = cardBackground,
        onContentSizeChanged = onContentSizeChanged,
        onExitAnimationComplete = onExitAnimationComplete
    ) {
        val widthModifier = if (state.exactWidthDp != null) {
            Modifier.width(state.exactWidthDp)
        } else {
            Modifier
                .widthIn(min = state.minWidthDp, max = state.maxWidthDp)
                .width(IntrinsicSize.Max)
        }

        Column(
            modifier = widthModifier
                .heightIn(max = state.maxHeightDp)
                .verticalScroll(rememberScrollState())
                .padding(vertical = CONTAINER_VERTICAL_PADDING)
        ) {
            state.entries.forEach { entry ->
                when (entry) {
                    is PopupMenuEntry.ActionItem -> {
                        ActionMenuRow(
                            item = entry,
                            textColor = entry.textColor?.let { Color(it) } ?: textColor,
                            defaultIconTint = colors.popupTextSecondary,
                            onClick = { onActionClick(entry) }
                        )
                    }
                    is PopupMenuEntry.ToggleItem -> {
                        ToggleMenuRow(
                            item = entry,
                            textColor = textColor,
                            defaultIconTint = colors.popupTextSecondary,
                            onToggle = { newChecked -> onToggleClick(entry, newChecked) }
                        )
                    }
                    is PopupMenuEntry.QuickActionRow -> {
                        QuickActionStripRow(
                            actions = entry.actions,
                            defaultTextColor = textColor,
                            defaultIconTint = colors.popupTextSecondary,
                            onActionClick = onQuickActionClick
                        )
                    }
                    is PopupMenuEntry.SegmentSwitcherRow -> {
                        SegmentSwitcherStripRow(entry = entry)
                    }
                    PopupMenuEntry.Divider -> {
                        HorizontalDivider(
                            modifier = Modifier.padding(vertical = DIVIDER_VERTICAL_PADDING),
                            thickness = 1.dp,
                            color = colors.popupBorder
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ActionMenuRow(
    item: PopupMenuEntry.ActionItem,
    textColor: Color,
    defaultIconTint: Color,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = ROW_HORIZONTAL_PADDING, vertical = ROW_VERTICAL_PADDING),
        verticalAlignment = Alignment.CenterVertically
    ) {
        MenuIcon(
            iconRes = item.iconRes,
            iconTintColor = item.iconTintColor,
            rotationDegrees = item.rotationDegrees,
            defaultIconTint = defaultIconTint
        )
        Text(
            text = item.title,
            modifier = Modifier.weight(1f),
            color = textColor,
            style = VCodeTheme.typography.emptyDescription.copy(fontWeight = FontWeight.Medium),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (item.statusDotColor != null) {
            Spacer(modifier = Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(Color(item.statusDotColor))
            )
        }
        if (item.hasSubmenu) {
            Spacer(modifier = Modifier.width(8.dp))
            Image(
                painter = painterResource(id = R.drawable.ic_chevron_right),
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                colorFilter = ColorFilter.tint(defaultIconTint)
            )
        }
    }
}

@Composable
private fun QuickActionStripRow(
    actions: List<QuickActionItem>,
    defaultTextColor: Color,
    defaultIconTint: Color,
    onActionClick: (QuickActionItem) -> Unit
) {
    val colors = VCodeTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        actions.forEach { action ->
            val iconColor = when {
                !action.enabled -> colors.textHint
                action.isDestructive -> colors.accentError
                else -> defaultIconTint
            }
            val labelColor = when {
                !action.enabled -> colors.textHint
                action.isDestructive -> colors.accentError
                else -> defaultTextColor
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 52.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = action.enabled, role = Role.Button) { onActionClick(action) }
                    .padding(horizontal = 2.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Image(
                    painter = painterResource(id = action.iconRes),
                    contentDescription = action.title,
                    modifier = Modifier.size(18.dp),
                    colorFilter = ColorFilter.tint(iconColor)
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = action.title,
                    color = labelColor,
                    style = VCodeTheme.typography.badge.copy(fontWeight = FontWeight.Medium),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun SegmentSwitcherStripRow(entry: PopupMenuEntry.SegmentSwitcherRow) {
    val colors = VCodeTheme.colors
    var selectedIndex by remember(entry) { mutableIntStateOf(entry.initialSelectedIndex) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        entry.segments.forEachIndexed { index, segment ->
            if (index > 0) {
                Image(
                    painter = painterResource(id = R.drawable.ic_chevron_right),
                    contentDescription = null,
                    modifier = Modifier
                        .padding(horizontal = 3.dp)
                        .size(12.dp),
                    colorFilter = ColorFilter.tint(colors.textHint)
                )
            }
            val selected = index == selectedIndex
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = if (selected) colors.accentPrimary.copy(alpha = 0.14f) else colors.bgElevated,
                border = BorderStroke(
                    width = 1.dp,
                    color = if (selected) colors.accentPrimary else colors.popupBorder
                ),
                shadowElevation = 0.dp,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(role = Role.Tab) {
                        if (selectedIndex != index) {
                            selectedIndex = index
                            entry.onSegmentSelected(index)
                        }
                    }
            ) {
                Text(
                    text = segment,
                    color = if (selected) colors.accentPrimary else colors.popupTextPrimary,
                    style = VCodeTheme.typography.badge.copy(
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                )
            }
        }
    }
}

@Composable
private fun ToggleMenuRow(
    item: PopupMenuEntry.ToggleItem,
    textColor: Color,
    defaultIconTint: Color,
    onToggle: (Boolean) -> Unit
) {
    val colors = VCodeTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = item.checked,
                role = Role.Switch,
                onValueChange = onToggle
            )
            .padding(horizontal = ROW_HORIZONTAL_PADDING, vertical = ROW_VERTICAL_PADDING),
        verticalAlignment = Alignment.CenterVertically
    ) {
        MenuIcon(
            iconRes = item.iconRes,
            iconTintColor = item.iconTintColor,
            rotationDegrees = 0f,
            defaultIconTint = defaultIconTint
        )
        Text(
            text = item.title,
            modifier = Modifier.weight(1f),
            color = textColor,
            style = VCodeTheme.typography.emptyDescription.copy(fontWeight = FontWeight.Medium),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.width(ICON_TEXT_GAP))
        Switch(
            checked = item.checked,
            onCheckedChange = null,
            modifier = Modifier.scale(0.75f),
            colors = SwitchDefaults.colors(
                checkedThumbColor = colors.onPrimary,
                checkedTrackColor = colors.accentPrimary,
                uncheckedThumbColor = colors.popupTextSecondary,
                uncheckedTrackColor = colors.surfaceVariant,
                uncheckedBorderColor = colors.popupBorder
            )
        )
    }
}

@Composable
private fun MenuIcon(
    iconRes: Int,
    iconTintColor: Int?,
    rotationDegrees: Float,
    defaultIconTint: Color
) {
    if (iconRes == 0) return
    val tint = iconTintColor?.let { Color(it) } ?: defaultIconTint
    val baseModifier = Modifier.size(ICON_SIZE)
    val iconModifier = if (rotationDegrees != 0f) baseModifier.rotate(rotationDegrees) else baseModifier
    Image(
        painter = painterResource(id = iconRes),
        contentDescription = null,
        modifier = iconModifier,
        colorFilter = ColorFilter.tint(tint)
    )
    Spacer(modifier = Modifier.width(ICON_TEXT_GAP))
}
