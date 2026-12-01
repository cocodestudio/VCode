package com.cocode.vcode.ide.views.compose.toolbar

import androidx.compose.runtime.Immutable

/**
 * Immutable UI snapshot rendered by [LspNavigationToolbarContent].
 */
@Immutable
data class LspNavigationToolbarState(
    val showDefinition: Boolean = false,
    val showReferences: Boolean = false,
    val showRename: Boolean = false,
    val showHover: Boolean = false,
    val isAboveCursor: Boolean = true,
    val isVisible: Boolean = false
)
