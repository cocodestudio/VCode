package com.cocode.vcode.ide.views.compose.autocomplete

import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import com.cocode.vcode.ide.core.lsp.model.CompletionItem
import com.cocode.vcode.ide.core.lsp.model.CompletionItemTag

/**
 * Immutable UI snapshot consumed by [AutoCompletePopupContent] and its row composables.
 */
@Immutable
data class AutoCompletePopupState(
    val items: List<CompletionItem> = emptyList(),
    val selectedIndex: Int = 0,
    val activePrefix: String = "",
    val isPathMode: Boolean = false,
    val isAboveCursor: Boolean = false,
    val isVisible: Boolean = false,
    val maxListHeightDp: Dp = Dp.Unspecified
)

/**
 * Builds the primary single-line [AnnotatedString] with case-insensitive matched prefix emphasis
 * and optional strikethrough for deprecated items.
 */
internal fun buildHighlightedLabel(
    label: String,
    activePrefix: String,
    highlightColor: androidx.compose.ui.graphics.Color,
    baseColor: androidx.compose.ui.graphics.Color,
    isDeprecated: Boolean
): AnnotatedString = buildAnnotatedString {
    val baseDecoration = if (isDeprecated) TextDecoration.LineThrough else TextDecoration.None
    append(label)
    if (baseDecoration != TextDecoration.None) {
        addStyle(SpanStyle(textDecoration = baseDecoration), 0, label.length)
    }

    val cleanPrefix = normalizeMatchPrefix(activePrefix, label)
    if (cleanPrefix.isEmpty() || label.isEmpty()) return@buildAnnotatedString

    val startIdx = label.indexOf(cleanPrefix, ignoreCase = true)
    if (startIdx >= 0) {
        val endIdx = (startIdx + cleanPrefix.length).coerceAtMost(label.length)
        addStyle(
            SpanStyle(
                color = highlightColor,
                fontWeight = FontWeight.Bold,
                textDecoration = baseDecoration
            ),
            startIdx,
            endIdx
        )
        return@buildAnnotatedString
    }

    // Highlight fuzzy subsequence characters when prefix doesn't match contiguously.
    var pIdx = 0
    for (i in label.indices) {
        if (pIdx >= cleanPrefix.length) break
        if (label[i].equals(cleanPrefix[pIdx], ignoreCase = true)) {
            addStyle(
                SpanStyle(
                    color = highlightColor,
                    fontWeight = FontWeight.Bold,
                    textDecoration = baseDecoration
                ),
                i,
                i + 1
            )
            pIdx++
        }
    }
    if (baseColor != androidx.compose.ui.graphics.Color.Unspecified) {
        // Explicit base color spans are already inherited from Text(color = baseColor).
    }
}

private fun normalizeMatchPrefix(activePrefix: String, label: String): String {
    if (activePrefix.isEmpty()) return ""
    var candidate = activePrefix
    if (candidate.startsWith("<") && !label.startsWith("<")) {
        candidate = candidate.removePrefix("</").removePrefix("<")
    }
    if (candidate.startsWith(".") && !label.startsWith(".")) {
        candidate = candidate.substring(1)
    }
    if (candidate.startsWith("#") && !label.startsWith("#")) {
        candidate = candidate.substring(1)
    }
    return candidate
}

internal fun isItemDeprecated(item: CompletionItem): Boolean {
    return item.tags.contains(CompletionItemTag.DEPRECATED)
}
