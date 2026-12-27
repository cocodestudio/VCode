package com.cocode.vcode.ide.ui.git.compose

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentManager
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.git.core.GitGraphLayoutEngine
import com.cocode.vcode.ide.git.model.CommitGraphRow
import com.cocode.vcode.ide.git.model.CommitItem
import com.cocode.vcode.ide.ui.commitdetails.CommitDetailsActivity
import com.cocode.vcode.ide.ui.dialogs.ConfirmDialogConfig
import com.cocode.vcode.ide.ui.dialogs.ResetCommitDialog
import com.cocode.vcode.ide.ui.dialogs.UnifiedConfirmDialog
import com.cocode.vcode.ide.ui.git.GitViewModel
import com.cocode.vcode.ide.ui.settings.components.VCodeEmptyState
import com.cocode.vcode.ide.ui.settings.components.VCodeTonalButton
import com.cocode.vcode.ide.ui.sheets.common.ActionItem
import com.cocode.vcode.ide.ui.sheets.common.IconTintMode
import com.cocode.vcode.ide.ui.sheets.common.OptionsLayoutStyle
import com.cocode.vcode.ide.ui.sheets.common.OptionsSheetConfig
import com.cocode.vcode.ide.ui.sheets.common.UnifiedOptionsBottomSheet
import com.cocode.vcode.ide.ui.sheets.git.ReflogBottomSheet
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import com.cocode.vcode.ide.editor.ui.R as EditorUiR

private val CommitCardShape = RoundedCornerShape(12.dp)
private val CommitPillShape = RoundedCornerShape(6.dp)

/**
 * Redesigned commit history screen with case-insensitive search (message, SHA, author),
 * accurate HEAD badge matching, Compose Canvas timeline rail, and 40dp overflow targets.
 */
@Composable
fun GitHistoryScreen(
    viewModel: GitViewModel,
    projectPath: String?,
    fragmentManager: FragmentManager,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val fullHistory by viewModel.commitHistory.observeAsComposeState(emptyList())
    val hasMoreCommits by viewModel.hasMoreCommits.observeAsComposeState(false)
    val isLoadingMore by viewModel.isLoadingMoreCommits.observeAsComposeState(false)
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var showReflog by rememberSaveable { mutableStateOf(false) }

    // Capture HEAD before filtering so search results never falsely badge an older commit as HEAD.
    val headSha = remember(fullHistory) { fullHistory.firstOrNull()?.sha }

    val filteredCommits = remember(fullHistory, searchQuery) {
        GitUiLogic.filterCommits(fullHistory, searchQuery)
    }

    val isSearchActive = searchQuery.isNotBlank()
    val graphRows = remember(filteredCommits, isSearchActive) {
        if (isSearchActive) emptyList()
        else GitGraphLayoutEngine.computeLayout(filteredCommits)
    }
    // Anchor every row to one global lane grid so lane 0 never shifts horizontally across rows.
    val globalMaxLanes = remember(graphRows) {
        (graphRows.maxOfOrNull { it.totalLanes } ?: 1).coerceIn(1, 6)
    }

    val openCommitDetails: (CommitItem) -> Unit = { item ->
        val intent = Intent(context, CommitDetailsActivity::class.java).apply {
            putExtra("project_path", projectPath)
            putExtra("commit_sha", item.sha)
            putExtra("commit_msg", item.message)
            putExtra("commit_author", item.author)
            putExtra("commit_time", item.timestamp)
        }
        context.startActivity(intent)
    }

    val openCommitOverflow: (CommitItem) -> Unit = { item ->
        val shortLabel = item.shortSha.orEmpty().ifEmpty { item.sha.orEmpty().take(7) }
        val items = listOf(
            ActionItem(
                "cherry_pick",
                context.getString(R.string.vcode_git_action_cherry_pick),
                null,
                R.drawable.ic_code_commit,
                IconTintMode.DEFAULT
            ),
            ActionItem(
                "checkout_detached",
                context.getString(R.string.vcode_git_action_checkout_detached),
                null,
                R.drawable.ic_code_commit,
                IconTintMode.DEFAULT
            ),
            ActionItem(
                "revert",
                context.getString(R.string.vcode_git_action_revert),
                null,
                R.drawable.ic_rotate_left,
                IconTintMode.DEFAULT
            ),
            ActionItem(
                "reset",
                context.getString(R.string.vcode_git_action_reset_to_here),
                null,
                R.drawable.ic_backward_step,
                IconTintMode.DEFAULT
            ),
            ActionItem(
                "copy",
                context.getString(R.string.vcode_git_action_copy_sha),
                null,
                EditorUiR.drawable.ic_copy,
                IconTintMode.DEFAULT
            )
        )
        val config = OptionsSheetConfig(
            "commit_options",
            context.getString(R.string.vcode_git_commit_options_title, shortLabel),
            null,
            OptionsLayoutStyle.LIST,
            items
        )
        UnifiedOptionsBottomSheet.newInstance(config)
            .setOnOptionSelectedListener { id ->
                when (id) {
                    "cherry_pick" -> viewModel.cherryPick(item.sha)
                    "checkout_detached" -> {
                        val confirm = ConfirmDialogConfig(
                            "checkout_detached_confirm",
                            context.getString(R.string.vcode_git_action_checkout_detached),
                            context.getString(R.string.vcode_git_checkout_detached_confirm_desc, shortLabel),
                            context.getString(R.string.vcode_checkout_branch),
                            context.getString(EditorUiR.string.vcode_action_cancel),
                            false,
                            R.drawable.ic_code_branch
                        )
                        UnifiedConfirmDialog.newInstance(confirm)
                            .setOnConfirmListener { viewModel.checkoutCommitDetached(item.sha) }
                            .show(fragmentManager, "UnifiedConfirmDialog")
                    }
                    "revert" -> viewModel.revertCommit(item.sha)
                    "reset" -> ResetCommitDialog.newInstance(item)
                        .show(fragmentManager, "ResetCommitDialog")
                    "copy" -> {
                        val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cb?.setPrimaryClip(ClipData.newPlainText("SHA", item.sha))
                        Toast.makeText(context, R.string.vcode_commit_sha_copied, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show(fragmentManager, "CommitOptionsSheet")
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(VCodeTheme.colors.bgDeep)
    ) {
        if (fullHistory.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                VCodeEmptyState(
                    iconRes = EditorUiR.drawable.ic_clock_rotate,
                    title = stringResource(R.string.vcode_no_commits_yet),
                    description = stringResource(R.string.vcode_commits_you_make_appear_here)
                )
            }
            return@Column
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            GitSearchField(
                query = searchQuery,
                placeholder = stringResource(R.string.vcode_search_commits),
                onQueryChange = { searchQuery = it },
                onClear = { searchQuery = "" },
                modifier = Modifier.weight(1f)
            )
            Surface(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(role = Role.Button) { showReflog = true },
                shape = RoundedCornerShape(12.dp),
                color = VCodeTheme.colors.bgCard,
                border = BorderStroke(1.dp, VCodeTheme.colors.divider),
                tonalElevation = 0.dp
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        painter = painterResource(id = EditorUiR.drawable.ic_clock_rotate),
                        contentDescription = stringResource(R.string.vcode_git_reflog),
                        tint = VCodeTheme.colors.textSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        if (filteredCommits.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                VCodeEmptyState(
                    iconRes = EditorUiR.drawable.ic_magnifying_glass,
                    title = stringResource(R.string.vcode_git_no_matching_commits),
                    description = stringResource(R.string.vcode_git_no_matching_commits_desc)
                )
            }
            return@Column
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(0.dp),
            contentPadding = PaddingValues(top = 8.dp, bottom = 16.dp)
        ) {
            itemsIndexed(
                items = filteredCommits,
                key = { _, item -> item.sha }
            ) { index, item ->
                val isHead = GitUiLogic.isHeadCommit(item.sha, headSha)
                val isFirst = index == 0
                val isLast = index == filteredCommits.lastIndex

                CommitTimelineRow(
                    item = item,
                    graphRow = if (!isSearchActive && index < graphRows.size) graphRows[index] else null,
                    globalMaxLanes = globalMaxLanes,
                    isHead = isHead,
                    isFirst = isFirst,
                    isLast = isLast && !hasMoreCommits,
                    onClick = { openCommitDetails(item) },
                    onOverflowClick = { openCommitOverflow(item) }
                )
            }

            if (hasMoreCommits && searchQuery.isBlank()) {
                item(key = "load_more_commits") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isLoadingMore) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = VCodeTheme.colors.accentPrimary
                                )
                                Text(
                                    text = stringResource(R.string.vcode_git_loading_more_commits),
                                    style = VCodeTheme.typography.description,
                                    color = VCodeTheme.colors.textSecondary
                                )
                            }
                        } else {
                            VCodeTonalButton(
                                text = stringResource(R.string.vcode_git_load_older_commits),
                                onClick = { viewModel.loadMoreCommits() },
                                useTextButtonTypography = true
                            )
                        }
                    }
                }
            }
        }
    }

    if (showReflog && viewModel.repository != null) {
        ReflogBottomSheet(
            repository = viewModel.repository,
            onResetRequested = { entry ->
                showReflog = false
                ResetCommitDialog.newInstance(entry.newSha, entry.shortSha, entry.message)
                    .show(fragmentManager, "ResetReflogDialog")
            },
            onDismiss = { showReflog = false }
        )
    }
}

@Composable
private fun CommitTimelineRow(
    item: CommitItem,
    graphRow: CommitGraphRow?,
    globalMaxLanes: Int,
    isHead: Boolean,
    isFirst: Boolean,
    isLast: Boolean,
    onClick: () -> Unit,
    onOverflowClick: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val accentColor = colors.accentPrimary
    val lineColor = colors.outlineVariant
    val lanePalette = listOf(
        colors.accentPrimary,
        colors.accentSuccess,
        colors.accentWarning,
        colors.onPrimaryContainer,
        colors.accentError,
        colors.textSecondary
    )
    val maxVisibleLanes = 6
    val laneSpacing = 16.dp
    val railStartPad = 14.dp
    val railEndPad = 12.dp
    val cardBottomGap = 8.dp
    val visibleLanes = if (graphRow != null) globalMaxLanes.coerceIn(1, maxVisibleLanes) else 1
    val railWidth = railStartPad + laneSpacing * (visibleLanes - 1) + railEndPad

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
    ) {
        Canvas(
            modifier = Modifier
                .width(railWidth)
                .fillMaxHeight()
        ) {
            val cardBottomGapPx = cardBottomGap.toPx()
            val nodeY = (size.height - cardBottomGapPx) / 2f
            val nodeRadius = 4.5.dp.toPx()
            val strokeWidth = 2.dp.toPx()
            val railStartPadPx = railStartPad.toPx()
            val laneSpacingPx = laneSpacing.toPx()

            if (graphRow != null) {
                fun laneX(lane: Int): Float =
                    railStartPadPx + lane.coerceIn(0, maxVisibleLanes - 1) * laneSpacingPx

                fun laneColor(idx: Int): Color =
                    lanePalette[((idx % lanePalette.size) + lanePalette.size) % lanePalette.size]

                val incomingFromLanes = mutableSetOf<Int>()
                val outgoingNewTargetLanes = mutableSetOf<Int>()
                for (edge in graphRow.edges) {
                    if (edge.isIncoming && edge.fromLane != edge.toLane) {
                        incomingFromLanes.add(edge.fromLane)
                    } else if (!edge.isIncoming && edge.fromLane != edge.toLane) {
                        val wasActiveBefore = edge.toLane < graphRow.activeLanesBefore.size &&
                            graphRow.activeLanesBefore[edge.toLane] >= 0
                        if (!wasActiveBefore) {
                            outgoingNewTargetLanes.add(edge.toLane)
                        }
                    }
                }

                // 1a. Straight top-half lines only for lanes active before this commit.
                graphRow.activeLanesBefore.forEachIndexed { lane, colorIdx ->
                    if (lane < maxVisibleLanes && colorIdx >= 0 && !incomingFromLanes.contains(lane)) {
                        val x = laneX(lane)
                        drawLine(
                            color = laneColor(colorIdx),
                            start = Offset(x, 0f),
                            end = Offset(x, nodeY),
                            strokeWidth = strokeWidth,
                            cap = StrokeCap.Round
                        )
                    }
                }

                // 1b. Straight bottom-half pass-through lines (skip lanes drawn by outgoing curves).
                graphRow.activeLanesAfter.forEachIndexed { lane, colorIdx ->
                    if (lane < maxVisibleLanes && colorIdx >= 0 &&
                        lane != graphRow.lane && !outgoingNewTargetLanes.contains(lane)
                    ) {
                        val x = laneX(lane)
                        drawLine(
                            color = laneColor(colorIdx),
                            start = Offset(x, nodeY),
                            end = Offset(x, size.height),
                            strokeWidth = strokeWidth,
                            cap = StrokeCap.Round
                        )
                    }
                }

                // 1c. Straight outgoing edge for primary parent staying in commit lane.
                for (edge in graphRow.edges) {
                    if (!edge.isIncoming && edge.fromLane == edge.toLane && edge.fromLane < maxVisibleLanes) {
                        val x = laneX(edge.fromLane)
                        drawLine(
                            color = laneColor(edge.colorIndex),
                            start = Offset(x, nodeY),
                            end = Offset(x, size.height),
                            strokeWidth = strokeWidth,
                            cap = StrokeCap.Round
                        )
                    }
                }

                // 2. Smooth cubic-bezier S-curves for incoming collapses and outgoing merges/branches.
                val curvePath = Path()
                for (edge in graphRow.edges) {
                    if (edge.fromLane == edge.toLane) continue
                    if (edge.fromLane >= maxVisibleLanes && edge.toLane >= maxVisibleLanes) continue
                    val fromX = laneX(edge.fromLane)
                    val toX = laneX(edge.toLane)
                    val edgeCol = laneColor(edge.colorIndex)
                    curvePath.reset()
                    if (edge.isIncoming) {
                        val midY = nodeY * 0.45f
                        curvePath.moveTo(fromX, 0f)
                        curvePath.cubicTo(fromX, midY, toX, midY, toX, nodeY)
                    } else {
                        val midY = nodeY + (size.height - nodeY) * 0.55f
                        curvePath.moveTo(fromX, nodeY)
                        curvePath.cubicTo(fromX, midY, toX, midY, toX, size.height)
                    }
                    drawPath(
                        path = curvePath,
                        color = edgeCol,
                        style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
                    )
                }

                // 3. Halo mask in screen background color so lines terminate cleanly around the node.
                val cx = laneX(graphRow.lane)
                val nodeCol = laneColor(graphRow.colorIndex)
                drawCircle(
                    color = colors.bgDeep,
                    radius = nodeRadius + 2.dp.toPx(),
                    center = Offset(cx, nodeY)
                )

                // 4. Crisp commit node.
                if (isHead || graphRow.isMerge) {
                    drawCircle(
                        color = nodeCol,
                        radius = 2.8.dp.toPx(),
                        center = Offset(cx, nodeY)
                    )
                    drawCircle(
                        color = nodeCol,
                        radius = 6.dp.toPx(),
                        center = Offset(cx, nodeY),
                        style = Stroke(width = 1.8.dp.toPx())
                    )
                } else {
                    drawCircle(
                        color = colors.bgDeep,
                        radius = nodeRadius,
                        center = Offset(cx, nodeY)
                    )
                    drawCircle(
                        color = nodeCol,
                        radius = nodeRadius,
                        center = Offset(cx, nodeY),
                        style = Stroke(width = 2.2.dp.toPx())
                    )
                }
            } else {
                val centerX = railStartPadPx
                if (!isFirst) {
                    drawLine(
                        color = lineColor,
                        start = Offset(centerX, 0f),
                        end = Offset(centerX, nodeY),
                        strokeWidth = strokeWidth,
                        cap = StrokeCap.Round
                    )
                }
                if (!isLast) {
                    drawLine(
                        color = lineColor,
                        start = Offset(centerX, nodeY),
                        end = Offset(centerX, size.height),
                        strokeWidth = strokeWidth,
                        cap = StrokeCap.Round
                    )
                }
                drawCircle(
                    color = colors.bgDeep,
                    radius = nodeRadius + 2.dp.toPx(),
                    center = Offset(centerX, nodeY)
                )
                if (isHead) {
                    drawCircle(
                        color = accentColor,
                        radius = 2.8.dp.toPx(),
                        center = Offset(centerX, nodeY)
                    )
                    drawCircle(
                        color = accentColor,
                        radius = 6.dp.toPx(),
                        center = Offset(centerX, nodeY),
                        style = Stroke(width = 1.8.dp.toPx())
                    )
                } else {
                    drawCircle(
                        color = colors.bgDeep,
                        radius = nodeRadius,
                        center = Offset(centerX, nodeY)
                    )
                    drawCircle(
                        color = accentColor,
                        radius = nodeRadius,
                        center = Offset(centerX, nodeY),
                        style = Stroke(width = 2.2.dp.toPx())
                    )
                }
            }
        }

        Surface(
            modifier = Modifier
                .weight(1f)
                .padding(end = 16.dp, bottom = cardBottomGap)
                .clip(CommitCardShape)
                .clickable(onClick = onClick),
            shape = CommitCardShape,
            color = colors.bgCard,
            border = BorderStroke(
                width = 1.dp,
                color = if (isHead) accentColor.copy(alpha = 0.35f) else colors.divider
            ),
            tonalElevation = 0.dp
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (isHead) {
                            Box(
                                modifier = Modifier
                                    .clip(CommitPillShape)
                                    .background(colors.primaryContainer)
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = stringResource(R.string.vcode_head_badge),
                                    style = typography.codeBadge.copy(fontWeight = FontWeight.Bold),
                                    color = colors.onPrimaryContainer,
                                    maxLines = 1
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .clip(CommitPillShape)
                                .background(colors.bgElevated)
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = item.shortSha.orEmpty(),
                                style = typography.codeBadge,
                                color = colors.accentPrimary,
                                maxLines = 1
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Text(
                        text = item.message.orEmpty(),
                        style = typography.rowTitle,
                        color = colors.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )

                    Spacer(modifier = Modifier.height(4.dp))

                    Text(
                        text = "${item.author.orEmpty()} • ${item.timestamp.orEmpty()}",
                        style = typography.description,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = onOverflowClick),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(id = EditorUiR.drawable.ic_ellipsis_vertical),
                        contentDescription = stringResource(R.string.vcode_git_more_options),
                        tint = colors.textSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}
