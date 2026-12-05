package com.cocode.vcode.ide.views.compose.selection

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Immutable UI state snapshot for [SelectionToolbarContent].
 */
@Immutable
data class SelectionToolbarState(
    val showCut: Boolean = false,
    val showCopy: Boolean = false,
    val showPaste: Boolean = false,
    val showSelectAll: Boolean = false,
    val showMore: Boolean = false,
    val maxWidthDp: Dp = 360.dp,
    val isAboveCursor: Boolean = true,
    val isVisible: Boolean = false
)
