package com.cocode.vcode.ide.ui.git.compose

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentManager
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.git.github.GitHubProfile
import com.cocode.vcode.ide.git.model.RemoteItem
import com.cocode.vcode.ide.ui.settings.components.VCodeDangerButton
import com.cocode.vcode.ide.ui.sheets.common.ActionItem
import com.cocode.vcode.ide.ui.sheets.common.IconTintMode
import com.cocode.vcode.ide.ui.sheets.common.OptionsLayoutStyle
import com.cocode.vcode.ide.ui.sheets.common.OptionsSheetConfig
import com.cocode.vcode.ide.ui.sheets.common.UnifiedOptionsBottomSheet
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import com.cocode.vcode.ide.editor.ui.R as EditorUiR

private val SheetTopShape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)

/**
 * Shared row used in both [ManageRemotesSheet] and the tablet right-pane Configured Remotes card.
 */
@Composable
internal fun RemoteListRow(
    remote: RemoteItem,
    isSelected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
    onOverflow: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onSelect)
            .padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(24.dp)
                .clip(CircleShape)
                .background(if (isSelected) colors.primaryContainer else colors.bgElevated),
            contentAlignment = Alignment.Center
        ) {
            if (isSelected) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_check),
                    contentDescription = null,
                    tint = colors.onPrimaryContainer,
                    modifier = Modifier.size(13.dp)
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = remote.name,
                style = typography.rowTitle.copy(
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                ),
                color = if (isSelected) colors.accentPrimary else colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = remote.fetchUrl,
                style = typography.codeSmall,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .clickable(enabled = enabled, role = Role.Button, onClick = onOverflow),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(id = EditorUiR.drawable.ic_ellipsis_vertical),
                contentDescription = stringResource(R.string.vcode_git_more_options),
                tint = if (enabled) colors.textSecondary else colors.textHint,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

/**
 * Bottom sheet for selecting, adding, editing URL, renaming, and removing Git remotes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ManageRemotesSheet(
    remotes: List<RemoteItem>,
    selectedRemoteName: String,
    enabled: Boolean,
    onSelectRemote: (RemoteItem) -> Unit,
    onAddRemote: () -> Unit,
    onRemoteOverflow: (RemoteItem) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val sheetMaxWidth = dimensionResource(id = EditorUiR.dimen.bottom_sheet_max_width).let {
        if (it > 0.dp) it else BottomSheetDefaults.SheetMaxWidth
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = SheetTopShape,
        containerColor = colors.bgSurface,
        sheetMaxWidth = sheetMaxWidth,
        dragHandle = { SheetDragHandle() }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 16.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.vcode_git_manage_remotes),
                        style = typography.modalTitle,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = stringResource(R.string.vcode_git_manage_remotes_desc),
                        style = typography.description,
                        color = colors.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                GitHeaderTextAction(
                    text = stringResource(R.string.vcode_git_remote_add),
                    onClick = onAddRemote,
                    contentColor = colors.accentPrimary,
                    enabled = enabled
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (remotes.isEmpty()) {
                Text(
                    text = stringResource(R.string.vcode_git_no_remote_setup_desc),
                    style = typography.description,
                    color = colors.textSecondary,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp)
                )
            } else {
                HorizontalDivider(thickness = 1.dp, color = colors.divider)
                remotes.forEachIndexed { index, remote ->
                    if (index > 0) {
                        HorizontalDivider(
                            thickness = 1.dp,
                            color = colors.divider,
                            modifier = Modifier.padding(start = 52.dp)
                        )
                    }
                    RemoteListRow(
                        remote = remote,
                        isSelected = remote.name == selectedRemoteName,
                        enabled = enabled,
                        onSelect = { onSelectRemote(remote) },
                        onOverflow = { onRemoteOverflow(remote) }
                    )
                }
            }
        }
    }
}

/**
 * Bottom sheet showing full GitHub account details: repo counts, all OAuth scopes,
 * API rate-limit with refresh, and confirmed Disconnect.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun GitHubAccountSheet(
    username: String,
    profile: GitHubProfile?,
    enabled: Boolean,
    onRefreshProfile: () -> Unit,
    onDisconnect: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val displayName = profile?.login?.ifBlank { username } ?: username

    val sheetMaxWidth = dimensionResource(id = EditorUiR.dimen.bottom_sheet_max_width).let {
        if (it > 0.dp) it else BottomSheetDefaults.SheetMaxWidth
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = SheetTopShape,
        containerColor = colors.bgSurface,
        sheetMaxWidth = sheetMaxWidth,
        dragHandle = { SheetDragHandle() }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(colors.primaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = displayName.firstOrNull()?.uppercaseChar()?.toString() ?: "G",
                        style = typography.modalTitle.copy(fontWeight = FontWeight.Bold),
                        color = colors.onPrimaryContainer
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (displayName.isNotBlank()) "@$displayName"
                        else stringResource(R.string.vcode_github_account),
                        style = typography.modalTitle,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = if (profile != null) {
                            stringResource(
                                R.string.vcode_github_repo_counts,
                                profile.publicRepos,
                                profile.totalPrivateRepos
                            )
                        } else {
                            stringResource(R.string.vcode_git_connected_badge)
                        },
                        style = typography.description,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = stringResource(R.string.vcode_git_github_oauth_scopes),
                style = typography.sectionHeader,
                color = colors.textSecondary
            )
            Spacer(modifier = Modifier.height(8.dp))

            val scopes = profile?.scopes.orEmpty()
            if (scopes.isEmpty()) {
                Text(
                    text = stringResource(R.string.vcode_git_github_no_scopes),
                    style = typography.description,
                    color = colors.textHint
                )
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    scopes.forEach { scope ->
                        Surface(
                            shape = CircleShape,
                            color = colors.bgElevated,
                            tonalElevation = 0.dp
                        ) {
                            Text(
                                text = scope,
                                style = typography.codeBadge,
                                color = colors.textSecondary,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
            HorizontalDivider(thickness = 1.dp, color = colors.divider)
            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.vcode_git_github_api_rate_limit),
                        style = typography.fieldLabel,
                        color = colors.textSecondary
                    )
                    val remaining = profile?.rateLimitRemaining
                    val limit = profile?.rateLimitLimit
                    Text(
                        text = if (remaining != null && limit != null) {
                            stringResource(R.string.vcode_github_rate_limit, remaining, limit)
                        } else {
                            stringResource(R.string.vcode_ready_for_report)
                        },
                        style = typography.codeSmall,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable(enabled = enabled, role = Role.Button, onClick = onRefreshProfile),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_arrows_rotate),
                        contentDescription = stringResource(R.string.vcode_git_github_refresh_profile),
                        tint = if (enabled) colors.accentPrimary else colors.textHint,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(thickness = 1.dp, color = colors.divider)
            Spacer(modifier = Modifier.height(16.dp))

            VCodeDangerButton(
                text = stringResource(R.string.vcode_git_disconnect_btn),
                onClick = onDisconnect,
                enabled = enabled,
                useTextButtonTypography = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun SheetDragHandle() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 22.dp),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(width = 36.dp, height = 4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(VCodeTheme.colors.outlineVariant)
        )
    }
}

/**
 * Launches the repository quick-actions overflow menu via [UnifiedOptionsBottomSheet].
 */
internal fun showRepoActionsSheet(
    fragmentManager: FragmentManager,
    context: Context,
    remoteName: String,
    isGitHubRepo: Boolean,
    isGitHubLinked: Boolean,
    isStarred: Boolean?,
    canOpenBrowser: Boolean,
    onToggleStar: () -> Unit,
    onForkRepo: () -> Unit,
    onCopyHttps: () -> Unit,
    onCopySsh: () -> Unit,
    onCopyRemoteUrl: () -> Unit,
    onOpenInBrowser: () -> Unit
) {
    val items = mutableListOf<ActionItem>()
    if (isGitHubLinked && isGitHubRepo) {
        items.add(
            ActionItem(
                "star",
                context.getString(
                    if (isStarred == true) R.string.vcode_git_unstar_repository
                    else R.string.vcode_git_star_repository
                ),
                null,
                R.drawable.ic_star,
                IconTintMode.DEFAULT
            )
        )
        items.add(
            ActionItem(
                "fork",
                context.getString(R.string.vcode_git_fork_repository),
                null,
                R.drawable.ic_code_fork,
                IconTintMode.DEFAULT
            )
        )
    }
    if (isGitHubRepo) {
        items.add(
            ActionItem(
                "copy_https",
                context.getString(R.string.vcode_git_copy_https_url),
                null,
                EditorUiR.drawable.ic_copy,
                IconTintMode.DEFAULT
            )
        )
        items.add(
            ActionItem(
                "copy_ssh",
                context.getString(R.string.vcode_git_copy_ssh_url),
                null,
                EditorUiR.drawable.ic_copy,
                IconTintMode.DEFAULT
            )
        )
    } else {
        items.add(
            ActionItem(
                "copy_url",
                context.getString(R.string.vcode_git_copy_remote_url),
                null,
                EditorUiR.drawable.ic_copy,
                IconTintMode.DEFAULT
            )
        )
    }
    if (canOpenBrowser) {
        items.add(
            ActionItem(
                "open_browser",
                context.getString(R.string.vcode_git_open_in_browser),
                null,
                R.drawable.ic_arrow_up_right_from_square,
                IconTintMode.DEFAULT
            )
        )
    }
    if (items.isEmpty()) return

    val cfg = OptionsSheetConfig(
        requestKey = "repo_actions_options",
        title = remoteName,
        subtitle = null,
        layoutStyle = OptionsLayoutStyle.LIST,
        items = items
    )
    UnifiedOptionsBottomSheet.newInstance(cfg)
        .setOnOptionSelectedListener { id ->
            when (id) {
                "star" -> onToggleStar()
                "fork" -> onForkRepo()
                "copy_https" -> onCopyHttps()
                "copy_ssh" -> onCopySsh()
                "copy_url" -> onCopyRemoteUrl()
                "open_browser" -> onOpenInBrowser()
            }
        }
        .show(fragmentManager, "RepoActionsSheet")
}
