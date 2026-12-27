package com.cocode.vcode.ide.views.compose.menu

import androidx.annotation.ColorInt
import androidx.annotation.DrawableRes
import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Single tile inside a horizontal [PopupMenuEntry.QuickActionRow].
 */
@Immutable
data class QuickActionItem(
    val id: Int,
    val title: String,
    @param:DrawableRes val iconRes: Int,
    val isDestructive: Boolean = false,
    val enabled: Boolean = true,
    val onClick: () -> Unit
)

/**
 * Immutable entry model rendered inside [CustomPopupMenuContent].
 */
@Immutable
sealed interface PopupMenuEntry {

    @Immutable
    data class ActionItem(
        val id: Int,
        @param:DrawableRes val iconRes: Int = 0,
        val iconTintColor: Int? = null,
        val textColor: Int? = null,
        val rotationDegrees: Float = 0f,
        val title: String,
        val hasSubmenu: Boolean = false,
        @param:ColorInt val statusDotColor: Int? = null,
        val onClick: (() -> Unit)? = null
    ) : PopupMenuEntry

    @Immutable
    data class ToggleItem(
        val id: Int,
        @param:DrawableRes val iconRes: Int = 0,
        val iconTintColor: Int? = null,
        val title: String,
        val checked: Boolean,
        val keepOpenOnToggle: Boolean = true,
        val onToggle: ((Boolean) -> Unit)? = null
    ) : PopupMenuEntry

    @Immutable
    data class QuickActionRow(
        val actions: List<QuickActionItem>
    ) : PopupMenuEntry

    @Immutable
    data class SegmentSwitcherRow(
        val segments: List<String>,
        val initialSelectedIndex: Int,
        val onSegmentSelected: (Int) -> Unit
    ) : PopupMenuEntry

    @Immutable
    data object Divider : PopupMenuEntry
}

/**
 * Immutable UI state snapshot for [CustomPopupMenuContent].
 */
@Immutable
data class CustomPopupMenuState(
    val entries: List<PopupMenuEntry> = emptyList(),
    val customCardBackgroundColor: Int? = null,
    val customTextColor: Int? = null,
    val minWidthDp: Dp = 160.dp,
    val maxWidthDp: Dp = 400.dp,
    val exactWidthDp: Dp? = null,
    val maxHeightDp: Dp = 480.dp,
    val isAboveCursor: Boolean = false,
    val isVisible: Boolean = false
)
