package com.cocode.vcode.ide.views.compose.diagnostic

import androidx.compose.runtime.Immutable

/**
 * Immutable UI state backing [DiagnosticBarContent].
 */
@Immutable
data class DiagnosticBarState(
    val isLoading: Boolean = true,
    val errorCount: Int = 0,
    val warningCount: Int = 0,
    val infoCount: Int = 0,
    val cursorQuickFixCount: Int = 0
) {
    val totalProblems: Int
        get() = errorCount + warningCount + infoCount

    val isClean: Boolean
        get() = !isLoading && totalProblems == 0
}
