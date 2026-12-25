package com.cocode.vcode.ide.ui.github

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import kotlin.math.abs

/**
 * Consumes leftover horizontal scroll and fling deltas so horizontal chip strips or
 * code/log viewers inside `HorizontalPager` never accidentally switch tabs.
 */
internal object ConsumeHorizontalScrollConnection : NestedScrollConnection {
    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource
    ): Offset = Offset(x = available.x, y = 0f)

    override suspend fun onPostFling(
        consumed: Velocity,
        available: Velocity
    ): Velocity = Velocity(x = available.x, y = 0f)
}

/**
 * Edge-to-edge horizontal scrolling row that isolates horizontal drags and flings from
 * an enclosing `HorizontalPager`, including when the strip does not overflow.
 */
@Composable
internal fun PagerSafeChipRow(
    modifier: Modifier = Modifier,
    horizontalPadding: Dp = 16.dp,
    spacing: Dp = 6.dp,
    content: @Composable RowScope.() -> Unit
) {
    val scrollState = rememberScrollState()
    Row(
        modifier = modifier
            .fillMaxWidth()
            // Must sit OUTSIDE horizontalScroll so overscroll/fling never leaks to HorizontalPager.
            .nestedScroll(ConsumeHorizontalScrollConnection)
            .pointerInput(scrollState) {
                val touchSlop = viewConfiguration.touchSlop
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var totalDx = 0f
                    var totalDy = 0f
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        val delta = change.position - change.previousPosition
                        totalDx += delta.x
                        totalDy += delta.y
                        val cannotScrollHorizontally =
                            !scrollState.canScrollBackward && !scrollState.canScrollForward
                        // When all chips fit on screen, horizontalScroll skips claiming drag;
                        // absorb horizontal drags here so the parent pager won't swipe instead.
                        if (cannotScrollHorizontally && abs(totalDx) > touchSlop && abs(totalDx) > abs(totalDy)) {
                            change.consume()
                        }
                    }
                }
            }
            .horizontalScroll(scrollState)
            .padding(horizontal = horizontalPadding),
        horizontalArrangement = Arrangement.spacedBy(spacing),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

/**
 * Shared 999dp pill filter/selection chip conforming to VCode's design system:
 * `1dp` hairline border, `0dp` elevation, `12sp` Medium text, capped width with ellipsis,
 * and accessibility selection semantics.
 */
@Composable
internal fun GitHubFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    role: Role = Role.Tab,
    enabled: Boolean = true
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    Box(
        modifier = modifier
            .defaultMinSize(minHeight = 40.dp)
            .semantics { this.selected = selected }
            .clip(CircleShape)
            .clickable(enabled = enabled, role = role, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 180.dp),
            shape = CircleShape,
            color = if (selected) colors.primaryContainer else colors.bgCard,
            border = BorderStroke(
                1.dp,
                if (selected) colors.accentPrimary.copy(alpha = 0.55f) else colors.divider
            ),
            tonalElevation = 0.dp
        ) {
            Box(
                modifier = Modifier
                    .defaultMinSize(minHeight = 32.dp)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    style = typography.description.copy(
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                    ),
                    color = when {
                        !enabled -> colors.textHint
                        selected -> colors.onPrimaryContainer
                        else -> colors.textSecondary
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/**
 * Resolves `bottom_sheet_max_width`, falling back to [BottomSheetDefaults.SheetMaxWidth]
 * on phones where `values/dimens.xml` defines `0dp`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun resolveGitHubSheetMaxWidth(): Dp {
    val raw = dimensionResource(id = EditorUiR.dimen.bottom_sheet_max_width)
    return if (raw > 0.dp) raw else BottomSheetDefaults.SheetMaxWidth
}
