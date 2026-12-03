package com.cocode.vcode.ide.views.compose.menu

import androidx.annotation.DrawableRes
import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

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
