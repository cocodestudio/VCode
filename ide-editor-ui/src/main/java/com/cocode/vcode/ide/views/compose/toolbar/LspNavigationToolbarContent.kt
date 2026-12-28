package com.cocode.vcode.ide.views.compose.toolbar

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.unit.dp
import com.cocode.vcode.ide.editor.ui.R
import com.cocode.vcode.ide.views.compose.popup.BouncyPopupSurface
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import kotlin.math.roundToInt

private val PILL_SHAPE = RoundedCornerShape(999.dp)
private val BUTTON_WIDTH_DP = 42.dp
private val BUTTON_HEIGHT_DP = 38.dp
private val ICON_SIZE_DP = 18.dp
private val DIVIDER_WIDTH_DP = 1.dp
private val DIVIDER_HEIGHT_DP = 16.dp

private data class ToolbarActionSpec(
    val action: String,
    @DrawableRes val iconRes: Int,
    @StringRes val labelRes: Int
)

/**
 * Animated Jetpack Compose floating icon pill for [com.cocode.vcode.ide.views.LspNavigationToolbar].
 * Displays only available LSP actions in canonical order separated by hairline dividers.
 */
@Composable
fun LspNavigationToolbarContent(
    state: LspNavigationToolbarState,
    animationsEnabled: Boolean,
    onActionClick: (String) -> Unit,
    onActionBoundsChanged: ((action: String, left: Int, top: Int, right: Int, bottom: Int) -> Unit)? = null,
    onContentSizeChanged: ((widthPx: Int, heightPx: Int) -> Unit)? = null,
    onExitAnimationComplete: () -> Unit = {}
) {
    val colors = VCodeTheme.colors
    val hostView = LocalView.current
    val visibleActions = buildList {
        if (state.showDefinition) {
            add(ToolbarActionSpec("definition", R.drawable.ic_code, R.string.vcode_lsp_go_to_definition))
        }
        if (state.showReferences) {
            add(ToolbarActionSpec("references", R.drawable.ic_magnifying_glass, R.string.vcode_find_usages))
        }
        if (state.showRename) {
            add(ToolbarActionSpec("rename", R.drawable.ic_pen, R.string.vcode_action_rename))
        }
        if (state.showHover) {
            add(ToolbarActionSpec("hover", R.drawable.ic_book_open, R.string.vcode_action_hover_doc))
        }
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
            visibleActions.forEachIndexed { index, spec ->
                if (index > 0) {
                    Box(
                        modifier = Modifier
                            .width(DIVIDER_WIDTH_DP)
                            .height(DIVIDER_HEIGHT_DP)
                            .background(colors.popupBorder)
                    )
                }
                val description = stringResource(spec.labelRes)
                Box(
                    modifier = Modifier
                        .size(width = BUTTON_WIDTH_DP, height = BUTTON_HEIGHT_DP)
                        .semantics { contentDescription = description }
                        .onGloballyPositioned { coords ->
                            if (onActionBoundsChanged != null) {
                                val rootBounds = coords.boundsInRoot()
                                val screenLoc = IntArray(2)
                                hostView.getLocationOnScreen(screenLoc)
                                onActionBoundsChanged(
                                    spec.action,
                                    screenLoc[0] + rootBounds.left.roundToInt(),
                                    screenLoc[1] + rootBounds.top.roundToInt(),
                                    screenLoc[0] + rootBounds.right.roundToInt(),
                                    screenLoc[1] + rootBounds.bottom.roundToInt()
                                )
                            }
                        }
                        .clickable { onActionClick(spec.action) },
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(spec.iconRes),
                        contentDescription = description,
                        colorFilter = ColorFilter.tint(colors.popupTextPrimary),
                        modifier = Modifier.size(ICON_SIZE_DP)
                    )
                }
            }
        }
    }
}
