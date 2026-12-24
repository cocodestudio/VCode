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
import androidx.compose.ui.graphics.Path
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
                R.drawable.ic_code_merge,
                IconTintMode.DEFAULT
            ),
            ActionItem(
                "checkout_detached",
                context.getString(R.string.vcode_git_action_checkout_detached),
                null,
                R.drawable.ic_code_branch,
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
                R.drawable.ic_rotate_left,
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
            contentPadding = PaddingValues(start = 12.dp, end = 16.dp, top = 4.dp, bottom = 20.dp)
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
    val laneWidthDp = 14.dp
    val maxVisibleLanes = 6
    val laneCount = graphRow?.totalLanes?.coerceIn(1, maxVisibleLanes) ?: 1
    val canvasWidth = if (graphRow != null) maxOf(28.dp, laneWidthDp * laneCount) else 28.dp

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
    ) {
        Canvas(
            modifier = Modifier
                .width(canvasWidth)
                .fillMaxHeight()
        ) {
            val centerY = size.height / 2f
            val nodeRadius = 4.5.dp.toPx()
            val strokeWidth = 2.dp.toPx()

            if (graphRow != null) {
                val stepX = size.width / laneCount.toFloat()
                fun laneX(lane: Int): Float = stepX * (lane.coerceIn(0, laneCount - 1) + 0.5f)
                fun laneColor(idx: Int): androidx.compose.ui.graphics.Color =
                    lanePalette[((idx % lanePalette.size) + lanePalette.size) % lanePalette.size]

                // Pass-through lines entering from top
                graphRow.activeLanesBefore.forEachIndexed { lane, colorIdx ->
                    if (lane < maxVisibleLanes && colorIdx >= 0 && lane != graphRow.lane) {
                        val x = laneX(lane)
                        drawLine(
                            color = laneColor(colorIdx),
                            start = Offset(x, 0f),
                            end = Offset(x, centerY),
                            strokeWidth = strokeWidth
                        )
                    }
                }
                if (graphRow.lane < graphRow.activeLanesBefore.size
                    && graphRow.activeLanesBefore[graphRow.lane] >= 0
                ) {
                    val x = laneX(graphRow.lane)
                    drawLine(
                        color = laneColor(graphRow.colorIndex),
                        start = Offset(x, 0f),
                        end = Offset(x, centerY - nodeRadius),
                        strokeWidth = strokeWidth
                    )
                }

                // Pass-through lines exiting to bottom
                graphRow.activeLanesAfter.forEachIndexed { lane, colorIdx ->
                    if (lane < maxVisibleLanes && colorIdx >= 0 && lane != graphRow.lane) {
                        val x = laneX(lane)
                        drawLine(
                            color = laneColor(colorIdx),
                            start = Offset(x, centerY),
                            end = Offset(x, size.height),
                            strokeWidth = strokeWidth
                        )
                    }
                }

                // Branch/merge connector edges
                val curvePath = Path()
                for (edge in graphRow.edges) {
                    if (edge.fromLane >= maxVisibleLanes && edge.toLane >= maxVisibleLanes) continue
                    val fromX = laneX(edge.fromLane)
                    val toX = laneX(edge.toLane)
                    val edgeCol = laneColor(edge.colorIndex)
                    if (edge.fromLane == edge.toLane) {
                        drawLine(
                            color = edgeCol,
                            start = Offset(fromX, centerY + nodeRadius),
                            end = Offset(toX, size.height),
                            strokeWidth = strokeWidth
                        )
                    } else {
                        curvePath.reset()
                        curvePath.moveTo(fromX, centerY)
                        curvePath.cubicTo(
                            fromX, (centerY + size.height) * 0.55f,
                            toX, centerY + (size.height - centerY) * 0.25f,
                            toX, size.height
                        )
                        drawPath(
                            path = curvePath,
                            color = edgeCol,
                            style = Stroke(width = strokeWidth)
                        )
                    }
                }

                // Commit node
                val cx = laneX(graphRow.lane)
                val nodeCol = laneColor(graphRow.colorIndex)
                if (isHead || graphRow.isMerge) {
                    drawCircle(
                        color = nodeCol,
                        radius = nodeRadius,
                        center = Offset(cx, centerY)
                    )
                    if (graphRow.isMerge) {
                        drawCircle(
                            color = colors.bgDeep,
                            radius = nodeRadius + 2.dp.toPx(),
                            center = Offset(cx, centerY),
                            style = Stroke(width = 1.5.dp.toPx())
                        )
                        drawCircle(
                            color = nodeCol,
                            radius = nodeRadius + 2.5.dp.toPx(),
                            center = Offset(cx, centerY),
                            style = Stroke(width = 1.2.dp.toPx())
                        )
                    }
                } else {
                    drawCircle(
                        color = colors.bgDeep,
                        radius = nodeRadius,
                        center = Offset(cx, centerY)
                    )
                    drawCircle(
                        color = nodeCol,
                        radius = nodeRadius,
                        center = Offset(cx, centerY),
                        style = Stroke(width = strokeWidth)
                    )
                }
            } else {
                val centerX = size.width / 2f
                if (!isFirst) {
                    drawLine(
                        color = lineColor,
                        start = Offset(centerX, 0f),
                        end = Offset(centerX, centerY - nodeRadius),
                        strokeWidth = strokeWidth
                    )
                }
                if (!isLast) {
                    drawLine(
                        color = lineColor,
                        start = Offset(centerX, centerY + nodeRadius),
                        end = Offset(centerX, size.height),
                        strokeWidth = strokeWidth
                    )
                }
                if (isHead) {
                    drawCircle(
                        color = accentColor,
                        radius = nodeRadius,
                        center = Offset(centerX, centerY)
                    )
                } else {
                    drawCircle(
                        color = colors.bgDeep,
                        radius = nodeRadius,
                        center = Offset(centerX, centerY)
                    )
                    drawCircle(
                        color = accentColor,
                        radius = nodeRadius,
                        center = Offset(centerX, centerY),
                        style = Stroke(width = strokeWidth)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(6.dp))

        Surface(
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 4.dp)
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
