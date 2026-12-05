package com.cocode.vcode.ide.views.compose.selection

import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cocode.vcode.ide.editor.ui.R
import com.cocode.vcode.ide.views.compose.popup.BouncyPopupSurface
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import kotlin.math.roundToInt

private val PILL_SHAPE = RoundedCornerShape(999.dp)
private val TEXT_BUTTON_HORIZONTAL_PADDING = 14.dp
private val TEXT_BUTTON_VERTICAL_PADDING = 11.dp
private val MORE_BUTTON_WIDTH = 42.dp
private val MORE_BUTTON_HEIGHT = 38.dp
private val MORE_ICON_SIZE = 18.dp
private val DIVIDER_WIDTH = 1.dp
private val DIVIDER_HEIGHT = 16.dp

private data class SelectionTextActionSpec(
    val action: String,
    @param:StringRes val labelRes: Int
)

/**
 * Animated Jetpack Compose floating selection pill hosted inside [BouncyPopupSurface].
 * Renders visible primary actions separated by hairline dividers and reports the
 * screen-coordinate bounds of the overflow trigger for [CustomPopupMenu] anchoring.
 */
@Composable
fun SelectionToolbarContent(
    state: SelectionToolbarState,
    animationsEnabled: Boolean,
    onActionClick: (String) -> Unit,
    onMoreAnchorBoundsChanged: ((left: Int, top: Int, right: Int, bottom: Int) -> Unit)? = null,
    onContentSizeChanged: ((widthPx: Int, heightPx: Int) -> Unit)? = null,
    onExitAnimationComplete: () -> Unit = {}
) {
    val colors = VCodeTheme.colors
    val hostView = LocalView.current
    val textActions = buildList {
        if (state.showCut) add(SelectionTextActionSpec("cut", R.string.vcode_action_cut))
        if (state.showCopy) add(SelectionTextActionSpec("copy", R.string.vcode_action_copy))
        if (state.showPaste) add(SelectionTextActionSpec("paste", R.string.vcode_action_paste))
        if (state.showSelectAll) add(SelectionTextActionSpec("selectAll", R.string.vcode_action_select_all))
    }

    BouncyPopupSurface(
        visible = state.isVisible,
        isAboveCursor = state.isAboveCursor,
        animationsEnabled = animationsEnabled,
        shape = PILL_SHAPE,
        onContentSizeChanged = onContentSizeChanged,
        onExitAnimationComplete = onExitAnimationComplete
    ) {
        Row(
            modifier = Modifier
                .widthIn(max = state.maxWidthDp)
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically
        ) {
            var renderedCount = 0
            textActions.forEach { spec ->
                if (renderedCount > 0) {
                    PillDivider(colors.popupBorder)
                }
                renderedCount++
                val label = stringResource(spec.labelRes)
                Box(
                    modifier = Modifier
                        .clickable { onActionClick(spec.action) }
                        .padding(
                            horizontal = TEXT_BUTTON_HORIZONTAL_PADDING,
                            vertical = TEXT_BUTTON_VERTICAL_PADDING
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        color = colors.popupTextPrimary,
                        fontFamily = VCodeTheme.typography.uiFontFamily,
                        fontWeight = FontWeight.Medium,
                        fontSize = 13.sp,
                        maxLines = 1
                    )
                }
            }

            if (state.showMore) {
                if (renderedCount > 0) {
                    PillDivider(colors.popupBorder)
                }
                val moreDesc = stringResource(R.string.vcode_action_more_options)
                Box(
                    modifier = Modifier
                        .size(width = MORE_BUTTON_WIDTH, height = MORE_BUTTON_HEIGHT)
                        .semantics { contentDescription = moreDesc }
                        .onGloballyPositioned { coords ->
                            if (onMoreAnchorBoundsChanged != null) {
                                val rootBounds = coords.boundsInRoot()
                                val screenLoc = IntArray(2)
                                hostView.getLocationOnScreen(screenLoc)
                                onMoreAnchorBoundsChanged(
                                    screenLoc[0] + rootBounds.left.roundToInt(),
                                    screenLoc[1] + rootBounds.top.roundToInt(),
                                    screenLoc[0] + rootBounds.right.roundToInt(),
                                    screenLoc[1] + rootBounds.bottom.roundToInt()
                                )
                            }
                        }
                        .clickable { onActionClick("more") },
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.ic_ellipsis_vertical),
                        contentDescription = null,
                        modifier = Modifier.size(MORE_ICON_SIZE),
                        colorFilter = ColorFilter.tint(colors.popupTextPrimary)
                    )
                }
            }
        }
    }
}

@Composable
private fun PillDivider(color: androidx.compose.ui.graphics.Color) {
    Box(
        modifier = Modifier
            .width(DIVIDER_WIDTH)
            .height(DIVIDER_HEIGHT)
            .background(color)
    )
}
