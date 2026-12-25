package com.cocode.vcode.ide.ui.git.compose

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentManager
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.git.core.GitCredentialStore
import com.cocode.vcode.ide.git.model.GitFileItem
import com.cocode.vcode.ide.ui.dialogs.UnifiedConfirmDialog
import com.cocode.vcode.ide.ui.diff.DiffViewerActivity
import com.cocode.vcode.ide.ui.git.GitViewModel
import com.cocode.vcode.ide.ui.github.IssueLinkPickerSheet
import com.cocode.vcode.ide.ui.settings.components.VCodeCheckbox
import com.cocode.vcode.ide.ui.settings.components.VCodeEmptyState
import com.cocode.vcode.ide.ui.settings.components.VCodePrimaryButton
import com.cocode.vcode.ide.ui.sheets.common.UnifiedInputPresets
import com.cocode.vcode.ide.ui.sheets.git.GitConflictBottomSheet
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import com.cocode.vcode.ide.editor.ui.R as EditorUiR

private val ComposerInputShape = RoundedCornerShape(12.dp)
private val TabletBreakpoint = 600.dp

/**
 * Redesigned Changes / Commit tab screen with 4-way file grouping (Conflicted, Staged,
 * Tracked Changes, Untracked), sticky commit composer, and adaptive sw600dp two-pane layout.
 */
@Composable
fun GitChangesScreen(
    viewModel: GitViewModel,
    projectPath: String?,
    projectName: String,
    fragmentManager: FragmentManager,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val stagedFiles by viewModel.stagedFiles.observeAsComposeState(emptyList())
    val unstagedFiles by viewModel.unstagedFiles.observeAsComposeState(emptyList())

    val partition = remember(unstagedFiles) {
        GitUiLogic.partitionUnstagedFiles(unstagedFiles)
    }
    val conflictedFiles = partition.conflicted
    val trackedChanges = partition.trackedChanges
    val untrackedFiles = partition.untracked

    var isConflictedExpanded by rememberSaveable { mutableStateOf(true) }
    var isStagedExpanded by rememberSaveable { mutableStateOf(true) }
    var isChangesExpanded by rememberSaveable { mutableStateOf(true) }
    var isUntrackedExpanded by rememberSaveable { mutableStateOf(true) }

    var commitMessage by remember { mutableStateOf(viewModel.draftCommitMessage) }
    var isAmend by rememberSaveable { mutableStateOf(false) }

    val openDiff: (GitFileItem) -> Unit = { item ->
        val resolvedPath = viewModel.repository?.repoDir?.absolutePath ?: projectPath
        if (resolvedPath != null) {
            context.startActivity(DiffViewerActivity.newIntent(context, resolvedPath, item))
        }
    }

    val confirmDiscardFile: (GitFileItem) -> Unit = { item ->
        UnifiedConfirmDialog.showDelete(
            fragmentManager,
            context,
            UnifiedConfirmDialog.DeleteType.DISCARD,
            item.fileName.orEmpty(),
            null
        ) {
            viewModel.discardFile(item.path)
        }
    }

    val confirmDiscardAll: () -> Unit = {
        UnifiedConfirmDialog.showDelete(
            fragmentManager,
            context,
            UnifiedConfirmDialog.DeleteType.DISCARD,
            "",
            null
        ) {
            viewModel.discardAll()
        }
    }

    val openConflictSheet: () -> Unit = {
        val paths = conflictedFiles.mapNotNull { it.path }
        if (paths.isNotEmpty() && viewModel.repository != null) {
            GitConflictBottomSheet.show(
                fragmentManager,
                viewModel.repository,
                ArrayList(paths)
            ) {
                viewModel.refreshAll()
            }
        }
    }

    val submitCommit: () -> Unit = {
        val trimmed = commitMessage.trim()
        if (trimmed.isNotEmpty()) {
            val executeAndClear = {
                if (isAmend) {
                    viewModel.amendCommit(trimmed)
                } else {
                    viewModel.commit(trimmed)
                }
                // Only clear input after author validation passes so cancelling preserves the draft.
                commitMessage = ""
                isAmend = false
                viewModel.clearDraftCommitMessage()
            }

            if (viewModel.shouldPromptForAuthor()) {
                UnifiedInputPresets.showGitAuthorInfo(
                    fragmentManager,
                    context,
                    "",
                    "",
                    null
                ) { name, email ->
                    viewModel.saveLocalAuthor(name, email)
                    executeAndClear()
                }
            } else {
                executeAndClear()
            }
        }
    }

    val hasAnyFiles = stagedFiles.isNotEmpty() || unstagedFiles.isNotEmpty()
    val canCommit = GitUiLogic.canSubmitCommit(commitMessage, stagedFiles.size, isAmend)
    var showIssuePicker by remember { mutableStateOf(false) }
    val githubSlug = remember(projectPath) {
        val remoteUrl = runCatching { viewModel.repository?.remoteUrl }.getOrNull()
        GitUiLogic.parseGitHubRepoSlug(remoteUrl)
    }
    val canLinkIssue = remember(context, githubSlug) {
        githubSlug != null && GitCredentialStore().hasCredentials(context)
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(VCodeTheme.colors.bgDeep)
    ) {
        val isTwoPane = maxWidth >= TabletBreakpoint

        if (isTwoPane) {
            Row(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .weight(0.56f)
                        .fillMaxHeight()
                ) {
                    ChangesFileList(
                        hasAnyFiles = hasAnyFiles,
                        conflictedFiles = conflictedFiles,
                        stagedFiles = stagedFiles,
                        trackedChanges = trackedChanges,
                        untrackedFiles = untrackedFiles,
                        projectName = projectName,
                        isConflictedExpanded = isConflictedExpanded,
                        onToggleConflicted = { isConflictedExpanded = !isConflictedExpanded },
                        isStagedExpanded = isStagedExpanded,
                        onToggleStaged = { isStagedExpanded = !isStagedExpanded },
                        isChangesExpanded = isChangesExpanded,
                        onToggleChanges = { isChangesExpanded = !isChangesExpanded },
                        isUntrackedExpanded = isUntrackedExpanded,
                        onToggleUntracked = { isUntrackedExpanded = !isUntrackedExpanded },
                        onFileClick = openDiff,
                        onStageToggle = { item ->
                            if (item.isStaged) viewModel.unstageFile(item.path)
                            else viewModel.stageFile(item.path)
                        },
                        onDiscardFile = confirmDiscardFile,
                        onStageAll = {
                            val paths = trackedChanges.mapNotNull { it.path }.filter { it.isNotEmpty() }
                            if (paths.isNotEmpty()) viewModel.stageFiles(paths)
                        },
                        onStageAllUntracked = {
                            val paths = untrackedFiles.mapNotNull { it.path }.filter { it.isNotEmpty() }
                            if (paths.isNotEmpty()) viewModel.stageFiles(paths)
                        },
                        onUnstageAll = { viewModel.unstageAll() },
                        onDiscardAll = confirmDiscardAll,
                        onResolveConflicts = openConflictSheet
                    )
                }

                VerticalDivider(thickness = 1.dp, color = VCodeTheme.colors.divider)

                CommitComposerDock(
                    commitMessage = commitMessage,
                    onMessageChange = { updated ->
                        commitMessage = updated
                        viewModel.setDraftCommitMessage(updated)
                    },
                    isAmend = isAmend,
                    onAmendChange = { isAmend = it },
                    canCommit = canCommit,
                    onCommitClick = submitCommit,
                    isTwoPane = true,
                    onLinkIssueClick = if (canLinkIssue) ({ showIssuePicker = true }) else null,
                    modifier = Modifier
                        .weight(0.44f)
                        .fillMaxHeight()
                )
            }
        } else {
            Column(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    ChangesFileList(
                        hasAnyFiles = hasAnyFiles,
                        conflictedFiles = conflictedFiles,
                        stagedFiles = stagedFiles,
                        trackedChanges = trackedChanges,
                        untrackedFiles = untrackedFiles,
                        projectName = projectName,
                        isConflictedExpanded = isConflictedExpanded,
                        onToggleConflicted = { isConflictedExpanded = !isConflictedExpanded },
                        isStagedExpanded = isStagedExpanded,
                        onToggleStaged = { isStagedExpanded = !isStagedExpanded },
                        isChangesExpanded = isChangesExpanded,
                        onToggleChanges = { isChangesExpanded = !isChangesExpanded },
                        isUntrackedExpanded = isUntrackedExpanded,
                        onToggleUntracked = { isUntrackedExpanded = !isUntrackedExpanded },
                        onFileClick = openDiff,
                        onStageToggle = { item ->
                            if (item.isStaged) viewModel.unstageFile(item.path)
                            else viewModel.stageFile(item.path)
                        },
                        onDiscardFile = confirmDiscardFile,
                        onStageAll = {
                            val paths = trackedChanges.mapNotNull { it.path }.filter { it.isNotEmpty() }
                            if (paths.isNotEmpty()) viewModel.stageFiles(paths)
                        },
                        onStageAllUntracked = {
                            val paths = untrackedFiles.mapNotNull { it.path }.filter { it.isNotEmpty() }
                            if (paths.isNotEmpty()) viewModel.stageFiles(paths)
                        },
                        onUnstageAll = { viewModel.unstageAll() },
                        onDiscardAll = confirmDiscardAll,
                        onResolveConflicts = openConflictSheet
                    )
                }

                HorizontalDivider(thickness = 1.dp, color = VCodeTheme.colors.divider)

                CommitComposerDock(
                    commitMessage = commitMessage,
                    onMessageChange = { updated ->
                        commitMessage = updated
                        viewModel.setDraftCommitMessage(updated)
                    },
                    isAmend = isAmend,
                    onAmendChange = { isAmend = it },
                    canCommit = canCommit,
                    onCommitClick = submitCommit,
                    isTwoPane = false,
                    onLinkIssueClick = if (canLinkIssue) ({ showIssuePicker = true }) else null,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        if (showIssuePicker && githubSlug != null) {
            IssueLinkPickerSheet(
                owner = githubSlug.owner,
                repo = githubSlug.repo,
                onSelectIssue = { issue ->
                    val prefix = if (commitMessage.isBlank() || commitMessage.endsWith(" ") || commitMessage.endsWith("\n")) "" else " "
                    val updated = "${commitMessage}${prefix}Fixes #${issue.number}"
                    commitMessage = updated
                    viewModel.setDraftCommitMessage(updated)
                },
                onDismiss = { showIssuePicker = false }
            )
        }
    }
}

@Composable
private fun ChangesFileList(
    hasAnyFiles: Boolean,
    conflictedFiles: List<GitFileItem>,
    stagedFiles: List<GitFileItem>,
    trackedChanges: List<GitFileItem>,
    untrackedFiles: List<GitFileItem>,
    projectName: String,
    isConflictedExpanded: Boolean,
    onToggleConflicted: () -> Unit,
    isStagedExpanded: Boolean,
    onToggleStaged: () -> Unit,
    isChangesExpanded: Boolean,
    onToggleChanges: () -> Unit,
    isUntrackedExpanded: Boolean,
    onToggleUntracked: () -> Unit,
    onFileClick: (GitFileItem) -> Unit,
    onStageToggle: (GitFileItem) -> Unit,
    onDiscardFile: (GitFileItem) -> Unit,
    onStageAll: () -> Unit,
    onStageAllUntracked: () -> Unit,
    onUnstageAll: () -> Unit,
    onDiscardAll: () -> Unit,
    onResolveConflicts: () -> Unit
) {
    val colors = VCodeTheme.colors

    if (!hasAnyFiles) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            VCodeEmptyState(
                iconRes = EditorUiR.drawable.ic_circle_check,
                title = stringResource(R.string.vcode_working_tree_clean),
                description = stringResource(R.string.vcode_working_tree_clean_desc)
            )
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (conflictedFiles.isNotEmpty()) {
            item(key = "section_conflicted") {
                GitSectionCard(
                    title = stringResource(R.string.vcode_git_conflicted_label),
                    count = conflictedFiles.size,
                    expanded = isConflictedExpanded,
                    onToggleExpanded = onToggleConflicted,
                    accentColor = colors.accentError,
                    headerActions = {
                        GitHeaderTextAction(
                            text = stringResource(R.string.vcode_git_action_resolve),
                            onClick = onResolveConflicts,
                            contentColor = colors.accentError
                        )
                    }
                ) {
                    conflictedFiles.forEachIndexed { index, file ->
                        if (index > 0) {
                            HorizontalDivider(
                                thickness = 1.dp,
                                color = colors.divider,
                                modifier = Modifier.padding(start = 50.dp)
                            )
                        }
                        GitFileRow(
                            item = file,
                            projectName = projectName,
                            onFileClick = { onFileClick(file) },
                            onStageToggle = { onStageToggle(file) },
                            onDiscardClick = { onDiscardFile(file) }
                        )
                    }
                }
            }
        }

        if (stagedFiles.isNotEmpty()) {
            item(key = "section_staged") {
                GitSectionCard(
                    title = stringResource(R.string.vcode_staged_changes_label),
                    count = stagedFiles.size,
                    expanded = isStagedExpanded,
                    onToggleExpanded = onToggleStaged,
                    headerActions = {
                        GitHeaderTextAction(
                            text = stringResource(R.string.vcode_btn_unstage_all),
                            onClick = onUnstageAll
                        )
                    }
                ) {
                    stagedFiles.forEachIndexed { index, file ->
                        if (index > 0) {
                            HorizontalDivider(
                                thickness = 1.dp,
                                color = colors.divider,
                                modifier = Modifier.padding(start = 50.dp)
                            )
                        }
                        GitFileRow(
                            item = file,
                            projectName = projectName,
                            onFileClick = { onFileClick(file) },
                            onStageToggle = { onStageToggle(file) }
                        )
                    }
                }
            }
        }

        if (trackedChanges.isNotEmpty()) {
            item(key = "section_changes") {
                GitSectionCard(
                    title = stringResource(R.string.vcode_git_changes_tracked_label),
                    count = trackedChanges.size,
                    expanded = isChangesExpanded,
                    onToggleExpanded = onToggleChanges,
                    headerActions = {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .clickable(role = Role.Button, onClick = onDiscardAll),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_trash),
                                contentDescription = stringResource(R.string.vcode_git_action_discard_all),
                                tint = colors.accentError,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        GitHeaderTextAction(
                            text = stringResource(R.string.vcode_btn_stage_all),
                            onClick = onStageAll
                        )
                    }
                ) {
                    trackedChanges.forEachIndexed { index, file ->
                        if (index > 0) {
                            HorizontalDivider(
                                thickness = 1.dp,
                                color = colors.divider,
                                modifier = Modifier.padding(start = 50.dp)
                            )
                        }
                        GitFileRow(
                            item = file,
                            projectName = projectName,
                            onFileClick = { onFileClick(file) },
                            onStageToggle = { onStageToggle(file) },
                            onDiscardClick = { onDiscardFile(file) }
                        )
                    }
                }
            }
        }

        if (untrackedFiles.isNotEmpty()) {
            item(key = "section_untracked") {
                GitSectionCard(
                    title = stringResource(R.string.vcode_git_untracked_label),
                    count = untrackedFiles.size,
                    expanded = isUntrackedExpanded,
                    onToggleExpanded = onToggleUntracked,
                    headerActions = {
                        GitHeaderTextAction(
                            text = stringResource(R.string.vcode_btn_stage_all),
                            onClick = onStageAllUntracked
                        )
                    }
                ) {
                    untrackedFiles.forEachIndexed { index, file ->
                        if (index > 0) {
                            HorizontalDivider(
                                thickness = 1.dp,
                                color = colors.divider,
                                modifier = Modifier.padding(start = 50.dp)
                            )
                        }
                        GitFileRow(
                            item = file,
                            projectName = projectName,
                            onFileClick = { onFileClick(file) },
                            onStageToggle = { onStageToggle(file) },
                            onDiscardClick = { onDiscardFile(file) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CommitComposerDock(
    commitMessage: String,
    onMessageChange: (String) -> Unit,
    isAmend: Boolean,
    onAmendChange: (Boolean) -> Unit,
    canCommit: Boolean,
    onCommitClick: () -> Unit,
    isTwoPane: Boolean,
    onLinkIssueClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    var isFocused by remember { mutableStateOf(false) }

    val borderColor = if (isFocused) colors.accentPrimary else colors.outline

    Column(
        modifier = modifier
            .background(colors.bgSurface)
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (isTwoPane) Modifier.weight(1f) else Modifier.defaultMinSize(minHeight = 68.dp))
                .clip(ComposerInputShape)
                .background(colors.bgCard)
                .border(1.dp, borderColor, ComposerInputShape)
                .padding(horizontal = 14.dp, vertical = 12.dp)
        ) {
            if (commitMessage.isEmpty()) {
                Text(
                    text = stringResource(R.string.vcode_hint_commit_message_description),
                    style = typography.code.copy(color = colors.textHint)
                )
            }
            BasicTextField(
                value = commitMessage,
                onValueChange = onMessageChange,
                singleLine = false,
                minLines = if (isTwoPane) 5 else 2,
                maxLines = if (isTwoPane) Int.MAX_VALUE else 5,
                textStyle = typography.code.copy(color = colors.textPrimary),
                cursorBrush = SolidColor(colors.accentPrimary),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { isFocused = it.isFocused }
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 40.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(role = Role.Checkbox) { onAmendChange(!isAmend) },
                verticalAlignment = Alignment.CenterVertically
            ) {
                VCodeCheckbox(
                    checked = isAmend,
                    onCheckedChange = onAmendChange
                )
                Spacer(modifier = Modifier.width(2.dp))
                Text(
                    text = stringResource(R.string.vcode_amend_last_commit),
                    style = typography.description,
                    color = colors.textSecondary,
                    maxLines = 1
                )
            }
            if (onLinkIssueClick != null) {
                GitHeaderTextAction(
                    text = stringResource(R.string.vcode_github_issue_ref_btn),
                    onClick = onLinkIssueClick,
                    contentColor = colors.accentPrimary
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        VCodePrimaryButton(
            text = stringResource(
                if (isAmend) R.string.vcode_action_amend else R.string.vcode_action_commit
            ),
            onClick = onCommitClick,
            enabled = canCommit,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
