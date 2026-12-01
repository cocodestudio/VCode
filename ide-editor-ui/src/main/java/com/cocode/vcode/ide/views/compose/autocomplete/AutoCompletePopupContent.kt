package com.cocode.vcode.ide.views.compose.autocomplete

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.cocode.vcode.ide.core.lsp.model.CompletionItem
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

private const val MAX_VISIBLE_ROWS = 5
private val CODE_ROW_HEIGHT_DP = 36.dp
private val PATH_ROW_HEIGHT_DP = 38.dp
private val POPUP_SHAPE = RoundedCornerShape(10.dp)
private val POPUP_OUTER_PADDING = 6.dp
private val POPUP_SHADOW_ELEVATION = 2.dp
private val POPUP_AMBIENT_SHADOW = Color.Black.copy(alpha = 0.06f)
private val POPUP_SPOT_SHADOW = Color.Black.copy(alpha = 0.12f)

/**
 * Animated Jetpack Compose container for [com.cocode.vcode.ide.views.AutoCompletePopup].
 * Anchors spring-in/retract motion directly toward the cursor edge (`isAboveCursor`).
 */
@Composable
fun AutoCompletePopupContent(
    state: AutoCompletePopupState,
    animationsEnabled: Boolean,
    onItemSelected: (CompletionItem) -> Unit,
    onExitAnimationComplete: () -> Unit
) {
    val colors = VCodeTheme.colors
    val density = LocalDensity.current
    val latestOnExitComplete by rememberUpdatedState(onExitAnimationComplete)

    val scale = remember { Animatable(if (animationsEnabled) 0.88f else 1f) }
    val alpha = remember { Animatable(if (animationsEnabled) 0f else 1f) }
    val translationY = remember { Animatable(0f) }

    val enterOffsetPx = with(density) { (if (state.isAboveCursor) 6.dp else -6.dp).toPx() }
    val exitOffsetPx = with(density) { (if (state.isAboveCursor) 4.dp else -4.dp).toPx() }

    LaunchedEffect(state.isVisible, animationsEnabled) {
        if (!animationsEnabled) {
            scale.snapTo(1f)
            alpha.snapTo(if (state.isVisible) 1f else 0f)
            translationY.snapTo(0f)
            return@LaunchedEffect
        }

        if (state.isVisible) {
            // Only snap from starting pose if currently near hidden so keystroke updates stay calm.
            if (alpha.value < 0.25f) {
                scale.snapTo(0.88f)
                translationY.snapTo(enterOffsetPx)
            }
            coroutineScope {
                launch {
                    scale.animateTo(
                        targetValue = 1f,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioMediumBouncy,
                            stiffness = Spring.StiffnessMediumLow
                        )
                    )
                }
                launch {
                    translationY.animateTo(
                        targetValue = 0f,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioMediumBouncy,
                            stiffness = Spring.StiffnessMediumLow
                        )
                    )
                }
                launch {
                    alpha.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(
                            durationMillis = 120,
                            easing = FastOutSlowInEasing
                        )
                    )
                }
            }
        } else {
            val exitSpec = tween<Float>(durationMillis = 110, easing = FastOutLinearInEasing)
            coroutineScope {
                launch { scale.animateTo(0.90f, exitSpec) }
                launch { alpha.animateTo(0f, exitSpec) }
                launch { translationY.animateTo(exitOffsetPx, exitSpec) }
            }
            latestOnExitComplete()
        }
    }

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
    val maxListHeight = rowHeight * MAX_VISIBLE_ROWS

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(POPUP_OUTER_PADDING)
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
                this.alpha = alpha.value
                this.translationY = translationY.value
                transformOrigin = TransformOrigin(0.5f, if (state.isAboveCursor) 1f else 0f)
            }
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .shadow(
                    elevation = POPUP_SHADOW_ELEVATION,
                    shape = POPUP_SHAPE,
                    clip = false,
                    ambientColor = POPUP_AMBIENT_SHADOW,
                    spotColor = POPUP_SPOT_SHADOW
                ),
            shape = POPUP_SHAPE,
            color = colors.popupBackground,
            border = BorderStroke(1.dp, colors.popupBorder),
            shadowElevation = 0.dp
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
}
