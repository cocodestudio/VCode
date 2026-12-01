package com.cocode.vcode.ide.views.compose.autocomplete

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cocode.vcode.ide.core.lsp.model.CompletionItem
import com.cocode.vcode.ide.core.lsp.presentation.CompletionPresentationNormalizer
import com.cocode.vcode.ide.core.model.FileType
import com.cocode.vcode.ide.core.platform.PlatformFileOps
import com.cocode.vcode.ide.editor.ui.R
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import com.cocode.vcode.ide.views.util.ViewIconHelper
import java.util.Locale

private val PATH_ROW_HEIGHT = 38.dp
private val PATH_PILL_SHAPE = RoundedCornerShape(2.dp)
private const val MAX_PATH_META_CHARS = 18

/**
 * Renders a filesystem path or `.gitignore` completion row with vector file/folder icons,
 * prefix-highlighted filename, and right-aligned size, folder tag, or start-ellipsized parent path.
 */
@Composable
fun PathCompletionRow(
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

    val isFolder = item.type == CompletionItem.Type.FOLDER
    val labelText = item.label
    val deprecated = isItemDeprecated(item)

    val centerText = remember(labelText, activePrefix, colors, deprecated) {
        buildHighlightedLabel(
            label = labelText,
            activePrefix = activePrefix,
            highlightColor = colors.accentPrimary,
            baseColor = colors.popupTextPrimary,
            isDeprecated = deprecated
        )
    }

    val rawDesc = item.labelDetails?.description?.takeIf { it.isNotEmpty() }
        ?: item.detail.orEmpty()
    val displayDesc = remember(rawDesc) {
        if (rawDesc.contains('/') && rawDesc.length > MAX_PATH_META_CHARS) {
            CompletionPresentationNormalizer.truncateStart(rawDesc, MAX_PATH_META_CHARS)
        } else {
            rawDesc
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(PATH_ROW_HEIGHT)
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
                    .background(colors.popupSelectionIndicator, PATH_PILL_SHAPE)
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
                val (iconResId, iconTint) = if (isFolder) {
                    val tint = if (item.customColor != 0) Color(item.customColor) else colors.accentPrimary
                    R.drawable.ic_folder to tint
                } else {
                    val ext = PlatformFileOps.getExtension(labelText.lowercase(Locale.ROOT))
                    val fileType = FileType.fromExtension(ext)
                    val resId = ViewIconHelper.getIconResId(fileType)
                    val tint = if (item.customColor != 0) {
                        Color(item.customColor)
                    } else {
                        val colorRes = ViewIconHelper.getColorResId(fileType)
                        if (colorRes != 0) colorResource(colorRes) else colors.accentPrimary
                    }
                    resId to tint
                }

                Image(
                    painter = painterResource(id = iconResId),
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    colorFilter = ColorFilter.tint(iconTint)
                )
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

            if (displayDesc.isNotEmpty()) {
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = displayDesc,
                    modifier = Modifier.widthIn(max = 112.dp),
                    color = colors.popupTextSecondary,
                    fontFamily = typography.uiFontFamily,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
