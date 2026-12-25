package com.cocode.vcode.ide.ui.git.compose

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.git.model.RemoteItem
import com.cocode.vcode.ide.ui.git.GitViewModel
import com.cocode.vcode.ide.ui.settings.components.VCodePrimaryButton
import com.cocode.vcode.ide.ui.settings.components.VCodeSwitch
import com.cocode.vcode.ide.ui.settings.components.VCodeTonalButton
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import com.cocode.vcode.ide.editor.ui.R as EditorUiR

private val HeroCardShape = RoundedCornerShape(16.dp)
private val CompactPillPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
private val SecondaryPillPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)

internal enum class RemoteStatusTone {
    IDLE, INFO, WARNING, ERROR
}

/**
 * Primary above-the-fold card for the Remote tab: active remote and branch selectors,
 * Sync/Fetch/Pull/Push actions, collapsible Sync Options, and an inline status footer.
 */
@Composable
internal fun GitRemoteHeroCard(
    activeRemote: RemoteItem?,
    targetBranch: String,
    aheadBehind: GitViewModel.AheadBehindInfo?,
    incomingReviewCount: Int,
    hasGitHubAuth: Boolean,
    isBusy: Boolean,
    isSyncing: Boolean,
    statusText: String,
    statusTone: RemoteStatusTone,
    pullWithRebase: Boolean,
    pullWithAutostash: Boolean,
    showSyncOptions: Boolean,
    onToggleSyncOptions: () -> Unit,
    onOpenManageRemotes: () -> Unit,
    onPickBranch: () -> Unit,
    onOpenRepoActions: () -> Unit,
    onPublishToGitHub: () -> Unit,
    onAddRemote: () -> Unit,
    onSync: () -> Unit,
    onFetch: () -> Unit,
    onPull: () -> Unit,
    onPush: () -> Unit,
    onFetchAll: () -> Unit,
    onReview: () -> Unit,
    onToggleRebase: (Boolean) -> Unit,
    onToggleAutostash: (Boolean) -> Unit,
    onForcePushLease: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val compactSubtitle = GitUiLogic.formatCompactRemoteSubtitle(activeRemote?.fetchUrl)
    val behindCount = maxOf(aheadBehind?.behind ?: 0, incomingReviewCount)
    val hasActivePullFlags = pullWithRebase || pullWithAutostash
    val chevronRotation by animateFloatAsState(
        targetValue = if (showSyncOptions) 180f else 0f,
        animationSpec = tween(durationMillis = 180),
        label = "syncOptionsChevron"
    )

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = HeroCardShape,
        color = colors.bgCard,
        border = BorderStroke(
            1.dp,
            if (statusTone == RemoteStatusTone.ERROR) colors.accentError.copy(alpha = 0.4f)
            else colors.divider
        ),
        tonalElevation = 0.dp
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Header row: active remote selector, branch pill, ahead/behind counter, overflow.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Wrap both pills in one weighted container so a trailing Spacer never steals
                    // half of the remaining width from the branch label.
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            modifier = Modifier
                                .defaultMinSize(minHeight = 36.dp)
                                .clip(CircleShape)
                                .clickable(enabled = !isBusy, role = Role.Button, onClick = onOpenManageRemotes),
                            shape = CircleShape,
                            color = colors.bgElevated,
                            border = BorderStroke(1.dp, colors.outline),
                            tonalElevation = 0.dp
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    painter = painterResource(id = EditorUiR.drawable.ic_globe),
                                    contentDescription = null,
                                    tint = if (activeRemote != null) colors.accentPrimary else colors.textSecondary,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = activeRemote?.name
                                        ?: stringResource(R.string.vcode_git_no_remote_configured),
                                    style = typography.codeBadge.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (activeRemote != null) colors.textPrimary else colors.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Icon(
                                    painter = painterResource(id = EditorUiR.drawable.ic_chevron_down),
                                    contentDescription = null,
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(8.dp))

                        Surface(
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .defaultMinSize(minHeight = 36.dp)
                                .clip(CircleShape)
                                .clickable(enabled = !isBusy, role = Role.Button, onClick = onPickBranch),
                            shape = CircleShape,
                            color = colors.primaryContainer,
                            border = BorderStroke(1.dp, colors.accentPrimary.copy(alpha = 0.28f)),
                            tonalElevation = 0.dp
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_code_branch),
                                    contentDescription = null,
                                    tint = colors.onPrimaryContainer,
                                    modifier = Modifier.size(13.dp)
                                )
                                Spacer(modifier = Modifier.width(5.dp))
                                Text(
                                    text = targetBranch.ifBlank {
                                        stringResource(R.string.vcode_select_target_branch_hint)
                                    },
                                    style = typography.codeBadge,
                                    color = colors.onPrimaryContainer,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                Spacer(modifier = Modifier.width(3.dp))
                                Icon(
                                    painter = painterResource(id = EditorUiR.drawable.ic_chevron_down),
                                    contentDescription = null,
                                    tint = colors.onPrimaryContainer,
                                    modifier = Modifier.size(13.dp)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.width(6.dp))

                    if (aheadBehind != null && (aheadBehind.ahead > 0 || aheadBehind.behind > 0)) {
                        GitAheadBehindPill(
                            ahead = aheadBehind.ahead,
                            behind = aheadBehind.behind
                        )
                        Spacer(modifier = Modifier.width(2.dp))
                    }

                    if (activeRemote != null) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .clickable(enabled = !isBusy, role = Role.Button, onClick = onOpenRepoActions),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                painter = painterResource(id = EditorUiR.drawable.ic_ellipsis_vertical),
                                contentDescription = stringResource(R.string.vcode_git_repo_actions),
                                tint = if (isBusy) colors.textHint else colors.textSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                if (compactSubtitle.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = compactSubtitle,
                        style = typography.codeSmall,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(end = 10.dp)
                    )
                }
            }

            if (activeRemote == null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = stringResource(R.string.vcode_git_no_remote_setup_desc),
                        style = typography.description,
                        color = colors.textSecondary
                    )
                    if (hasGitHubAuth) {
                        VCodePrimaryButton(
                            text = stringResource(R.string.vcode_git_publish_to_github),
                            onClick = onPublishToGitHub,
                            enabled = !isBusy,
                            modifier = Modifier.fillMaxWidth()
                        )
                        VCodeTonalButton(
                            text = stringResource(R.string.vcode_git_remote_add),
                            onClick = onAddRemote,
                            enabled = !isBusy,
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        VCodePrimaryButton(
                            text = stringResource(R.string.vcode_git_remote_add),
                            onClick = onAddRemote,
                            enabled = !isBusy,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    VCodePrimaryButton(
                        text = stringResource(R.string.vcode_git_remote_sync),
                        onClick = onSync,
                        enabled = !isBusy,
                        modifier = Modifier.fillMaxWidth()
                    )

                    // Compact 12dp horizontal padding keeps Fetch/Pull/Push untruncated on 360dp phones.
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CompactTonalPillButton(
                            text = stringResource(R.string.vcode_action_fetch),
                            onClick = onFetch,
                            enabled = !isBusy,
                            modifier = Modifier.weight(1f)
                        )
                        CompactOutlinedPillButton(
                            text = stringResource(R.string.vcode_action_pull),
                            onClick = onPull,
                            enabled = !isBusy,
                            modifier = Modifier.weight(1f)
                        )
                        CompactTonalPillButton(
                            text = stringResource(R.string.vcode_action_push),
                            onClick = onPush,
                            enabled = !isBusy,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (behindCount > 0) {
                            Surface(
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 40.dp)
                                    .clip(CircleShape)
                                    .clickable(enabled = !isBusy, role = Role.Button, onClick = onReview),
                                shape = CircleShape,
                                color = colors.primaryContainer,
                                border = BorderStroke(1.dp, colors.accentPrimary.copy(alpha = 0.3f)),
                                tonalElevation = 0.dp
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = stringResource(R.string.vcode_git_review_count, behindCount),
                                        style = typography.textButton,
                                        color = colors.onPrimaryContainer,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.weight(1f))

                        Surface(
                            modifier = Modifier
                                .defaultMinSize(minHeight = 40.dp)
                                .clip(CircleShape)
                                .clickable(role = Role.Button, onClick = onToggleSyncOptions),
                            shape = CircleShape,
                            color = Color.Transparent,
                            tonalElevation = 0.dp
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (hasActivePullFlags) {
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(colors.accentPrimary)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                }
                                Text(
                                    text = stringResource(R.string.vcode_git_sync_options),
                                    style = typography.textButton,
                                    color = colors.textSecondary,
                                    maxLines = 1
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Icon(
                                    painter = painterResource(id = EditorUiR.drawable.ic_chevron_down),
                                    contentDescription = null,
                                    tint = colors.textSecondary,
                                    modifier = Modifier
                                        .size(14.dp)
                                        .rotate(chevronRotation)
                                )
                            }
                        }
                    }
                }

                AnimatedVisibility(
                    visible = showSyncOptions,
                    enter = expandVertically(tween(180)) + fadeIn(tween(140)),
                    exit = shrinkVertically(tween(160)) + fadeOut(tween(120))
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        HorizontalDivider(thickness = 1.dp, color = colors.divider)

                        SwitchOptionRow(
                            label = stringResource(R.string.vcode_git_remote_pull_rebase),
                            checked = pullWithRebase,
                            enabled = !isBusy,
                            onCheckedChange = onToggleRebase
                        )
                        SwitchOptionRow(
                            label = stringResource(R.string.vcode_git_remote_pull_autostash),
                            checked = pullWithAutostash,
                            enabled = !isBusy,
                            onCheckedChange = onToggleAutostash
                        )

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = onFetchAll,
                                enabled = !isBusy,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(40.dp),
                                shape = CircleShape,
                                contentPadding = SecondaryPillPadding,
                                border = BorderStroke(1.dp, colors.outline),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.textPrimary)
                            ) {
                                Text(
                                    text = stringResource(R.string.vcode_git_remote_fetch_all),
                                    style = typography.textButton,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            OutlinedButton(
                                onClick = onReview,
                                enabled = !isBusy,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(40.dp),
                                shape = CircleShape,
                                contentPadding = SecondaryPillPadding,
                                border = BorderStroke(1.dp, colors.outline),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.textPrimary)
                            ) {
                                Text(
                                    text = stringResource(R.string.vcode_git_review_changes_short),
                                    style = typography.textButton,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        HorizontalDivider(thickness = 1.dp, color = colors.divider)

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .clickable(enabled = !isBusy, role = Role.Button, onClick = onForcePushLease)
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                painter = painterResource(id = EditorUiR.drawable.ic_triangle_exclamation),
                                contentDescription = null,
                                tint = if (isBusy) colors.accentError.copy(alpha = 0.4f) else colors.accentError,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.vcode_git_remote_force_push_lease),
                                    style = typography.rowTitle.copy(fontWeight = FontWeight.Medium),
                                    color = if (isBusy) colors.accentError.copy(alpha = 0.4f) else colors.accentError,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = stringResource(R.string.vcode_git_force_push_subtitle),
                                    style = typography.badge,
                                    color = colors.textHint,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            if (isSyncing || statusText.isNotBlank()) {
                HorizontalDivider(thickness = 1.dp, color = colors.divider)
                if (isSyncing) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp),
                        color = colors.accentPrimary,
                        trackColor = colors.divider
                    )
                }
                if (statusText.isNotBlank()) {
                    val statusColor = when (statusTone) {
                        RemoteStatusTone.IDLE -> colors.textSecondary
                        RemoteStatusTone.INFO -> colors.accentPrimary
                        RemoteStatusTone.WARNING -> colors.accentWarning
                        RemoteStatusTone.ERROR -> colors.accentError
                    }
                    Text(
                        text = statusText,
                        style = typography.codeSmall,
                        color = statusColor,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun CompactTonalPillButton(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier
) {
    val colors = VCodeTheme.colors
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(40.dp),
        shape = CircleShape,
        contentPadding = CompactPillPadding,
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = colors.bgElevated,
            contentColor = colors.textPrimary
        )
    ) {
        Text(
            text = text,
            style = VCodeTheme.typography.button,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun CompactOutlinedPillButton(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier
) {
    val colors = VCodeTheme.colors
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(40.dp),
        shape = CircleShape,
        contentPadding = CompactPillPadding,
        border = BorderStroke(1.dp, colors.outline),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.textPrimary)
    ) {
        Text(
            text = text,
            style = VCodeTheme.typography.button,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SwitchOptionRow(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val colors = VCodeTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clickable(enabled = enabled, role = Role.Switch) { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = VCodeTheme.typography.body,
            color = if (enabled) colors.textPrimary else colors.textHint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(modifier = Modifier.width(8.dp))
        VCodeSwitch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange
        )
    }
}
