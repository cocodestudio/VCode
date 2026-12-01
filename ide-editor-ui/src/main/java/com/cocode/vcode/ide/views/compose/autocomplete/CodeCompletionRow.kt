package com.cocode.vcode.ide.views.compose.autocomplete

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cocode.vcode.ide.core.lsp.model.CompletionItem
import com.cocode.vcode.ide.views.compose.theme.VCodeColors
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme

private val CODE_ROW_HEIGHT = 36.dp
private val SWATCH_SHAPE = RoundedCornerShape(4.dp)
private val BADGE_SHAPE = RoundedCornerShape(6.dp)
private val PILL_SHAPE = RoundedCornerShape(2.dp)

/**
 * Renders a single code/LSP completion suggestion row with optional CSS color swatch or kind badge,
 * primary label + muted inline signature detail, and right-aligned kind/origin tag.
 */
@Composable
fun CodeCompletionRow(
    item: CompletionItem,
    isSelected: Boolean,
    activePrefix: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    val rowBackground = if (isSelected) {
        colors.popupSelectionBackground
    } else {
        Color.Transparent
    }

    val labelText = item.label
    val inlineDetail = item.labelDetails?.detail?.takeIf { it.isNotEmpty() }
    val description = item.labelDetails?.description?.takeIf { it.isNotEmpty() }
        ?: item.detail.orEmpty()
    val deprecated = isItemDeprecated(item)

    val centerText = remember(labelText, inlineDetail, activePrefix, colors, deprecated) {
        val highlighted = buildHighlightedLabel(
            label = labelText,
            activePrefix = activePrefix,
            highlightColor = colors.accentPrimary,
            baseColor = colors.popupTextPrimary,
            isDeprecated = deprecated
        )
        if (inlineDetail == null) {
            highlighted
        } else {
            buildAnnotatedString {
                append(highlighted)
                val start = length
                append(" ")
                append(inlineDetail)
                addStyle(
                    SpanStyle(
                        color = colors.popupTextSecondary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Normal
                    ),
                    start,
                    length
                )
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(CODE_ROW_HEIGHT)
            .background(rowBackground)
            .clickable(onClick = onClick)
    ) {
        if (isSelected) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(vertical = 6.dp)
                    .width(2.5.dp)
                    .fillMaxHeight()
                    .background(colors.popupSelectionIndicator, PILL_SHAPE)
            )
        }

        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier.size(22.dp),
                contentAlignment = Alignment.Center
            ) {
                if (item.customColor != 0) {
                    Box(
                        modifier = Modifier
                            .size(16.dp)
                            .clip(SWATCH_SHAPE)
                            .background(Color(item.customColor))
                            .border(1.dp, colors.outlineVariant.copy(alpha = 0.7f), SWATCH_SHAPE)
                    )
                } else {
                    val badgeColor = resolveBadgeColor(item.type, colors)
                    val glyph = resolveBadgeGlyph(item.type)
                    Box(
                        modifier = Modifier
                            .size(22.dp)
                            .clip(BADGE_SHAPE)
                            .background(badgeColor.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = glyph,
                            color = badgeColor,
                            fontFamily = typography.uiFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            maxLines = 1
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            Text(
                text = centerText,
                modifier = Modifier.weight(1f),
                color = colors.popupTextPrimary,
                fontFamily = typography.codeFontFamily,
                fontSize = 13.sp,
                fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            if (description.isNotEmpty()) {
                Spacer(modifier = Modifier.width(8.dp))
                val isAutoImport = description.startsWith("+ ")
                Text(
                    text = description,
                    modifier = Modifier.widthIn(max = 108.dp),
                    color = if (isAutoImport) colors.accentPrimary else colors.popupTextSecondary,
                    fontFamily = typography.uiFontFamily,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

private fun resolveBadgeColor(type: CompletionItem.Type?, colors: VCodeColors): Color {
    return when (type) {
        CompletionItem.Type.TAG,
        CompletionItem.Type.BUILTIN,
        CompletionItem.Type.FOLDER -> colors.accentPrimary
        CompletionItem.Type.ATTRIBUTE,
        CompletionItem.Type.CSS_PROPERTY -> colors.accentSecondary
        CompletionItem.Type.VALUE,
        CompletionItem.Type.CSS_VALUE,
        CompletionItem.Type.FUNCTION -> colors.accentSuccess
        CompletionItem.Type.KEYWORD -> colors.accentWarning
        CompletionItem.Type.SNIPPET,
        CompletionItem.Type.JSON_KEY -> colors.accentJson
        CompletionItem.Type.FILE,
        null -> colors.popupTextSecondary
    }
}

private fun resolveBadgeGlyph(type: CompletionItem.Type?): String {
    return when (type) {
        CompletionItem.Type.TAG -> "T"
        CompletionItem.Type.ATTRIBUTE -> "A"
        CompletionItem.Type.VALUE,
        CompletionItem.Type.CSS_VALUE -> "V"
        CompletionItem.Type.CSS_PROPERTY -> "P"
        CompletionItem.Type.KEYWORD -> "K"
        CompletionItem.Type.FUNCTION -> "F"
        CompletionItem.Type.BUILTIN -> "B"
        CompletionItem.Type.SNIPPET -> "S"
        CompletionItem.Type.JSON_KEY -> "J"
        CompletionItem.Type.FOLDER -> "D"
        CompletionItem.Type.FILE -> "F"
        null -> "?"
    }
}
