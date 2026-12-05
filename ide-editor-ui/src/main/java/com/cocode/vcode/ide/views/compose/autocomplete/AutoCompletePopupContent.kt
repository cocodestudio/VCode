package com.cocode.vcode.ide.views.compose.autocomplete

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cocode.vcode.ide.core.lsp.model.CompletionItem
import com.cocode.vcode.ide.views.compose.popup.BouncyPopupSurface

private const val MAX_VISIBLE_ROWS = 5
private val CODE_ROW_HEIGHT_DP = 36.dp
private val PATH_ROW_HEIGHT_DP = 38.dp
private val POPUP_SHAPE = RoundedCornerShape(10.dp)

/**
 * Animated Jetpack Compose container for [com.cocode.vcode.ide.views.AutoCompletePopup].
 * Delegates cursor-anchored spring motion and surface styling to [BouncyPopupSurface].
 */
@Composable
fun AutoCompletePopupContent(
    state: AutoCompletePopupState,
    animationsEnabled: Boolean,
    onItemSelected: (CompletionItem) -> Unit,
    onExitAnimationComplete: () -> Unit,
    onContentSizeChanged: ((widthPx: Int, heightPx: Int) -> Unit)? = null
) {
    val listState = rememberLazyListState()
    LaunchedEffect(state.selectedIndex, state.items.size) {
        if (state.items.isNotEmpty()) {
            val clampedIdx = state.selectedIndex.coerceIn(0, state.items.lastIndex)
            val visibleIndices = listState.layoutInfo.visibleItemsInfo.map { it.index }
            if (clampedIdx !in visibleIndices) {
                listState.scrollToItem(clampedIdx)
            }
        }
    }

    val rowHeight = if (state.isPathMode) PATH_ROW_HEIGHT_DP else CODE_ROW_HEIGHT_DP
    val defaultMaxListHeight = rowHeight * MAX_VISIBLE_ROWS
    val maxListHeight = if (state.maxListHeightDp != Dp.Unspecified) {
        minOf(defaultMaxListHeight, state.maxListHeightDp)
    } else {
        defaultMaxListHeight
    }

    BouncyPopupSurface(
        visible = state.isVisible,
        isAboveCursor = state.isAboveCursor,
        animationsEnabled = animationsEnabled,
        shape = POPUP_SHAPE,
        modifier = Modifier.fillMaxWidth(),
        onContentSizeChanged = onContentSizeChanged,
        onExitAnimationComplete = onExitAnimationComplete
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxListHeight)
        ) {
            itemsIndexed(
                items = state.items,
                key = { idx, item -> "${idx}_${item.label}_${item.detail}" }
            ) { index, item ->
                val isSelected = index == state.selectedIndex
                val isPathRow = state.isPathMode ||
                    item.type == CompletionItem.Type.FILE ||
                    item.type == CompletionItem.Type.FOLDER
                if (isPathRow) {
                    PathCompletionRow(
                        item = item,
                        isSelected = isSelected,
                        activePrefix = state.activePrefix,
                        onClick = { onItemSelected(item) }
                    )
                } else {
                    CodeCompletionRow(
                        item = item,
                        isSelected = isSelected,
                        activePrefix = state.activePrefix,
                        onClick = { onItemSelected(item) }
                    )
                }
            }
        }
    }
}
