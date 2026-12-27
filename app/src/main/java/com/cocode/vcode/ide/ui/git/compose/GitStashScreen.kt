package com.cocode.vcode.ide.ui.git.compose

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentManager
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.git.model.StashItem
import com.cocode.vcode.ide.ui.dialogs.ConfirmDialogConfig
import com.cocode.vcode.ide.ui.dialogs.UnifiedConfirmDialog
import com.cocode.vcode.ide.ui.diff.DiffViewerActivity
import com.cocode.vcode.ide.ui.git.GitViewModel
import com.cocode.vcode.ide.ui.settings.components.VCodeEmptyState
import com.cocode.vcode.ide.ui.settings.components.VCodePrimaryButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextButton
import com.cocode.vcode.ide.ui.sheets.common.InputFieldSpec
import com.cocode.vcode.ide.ui.sheets.common.InputSheetConfig
import com.cocode.vcode.ide.ui.sheets.common.UnifiedInputBottomSheet
import com.cocode.vcode.ide.ui.sheets.common.UnifiedInputPresets
import com.cocode.vcode.ide.ui.sheets.common.ValidationRule
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme

private val StashCardShape = RoundedCornerShape(12.dp)
private val StashBadgeShape = RoundedCornerShape(6.dp)
private val ChipShape = RoundedCornerShape(8.dp)

/**
 * Stash screen with create-stash card (`-u` untracked toggle), clear-all control,
 * and Preview Diff / Branch from Stash / Pop / Apply / Drop actions per stash card.
 */
@Composable
fun GitStashScreen(
    viewModel: GitViewModel,
    fragmentManager: FragmentManager,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val stashes by viewModel.stashes.observeAsComposeState(emptyList())
    var includeUntracked by rememberSaveable { mutableStateOf(false) }

    val openCreateStash: () -> Unit = {
        UnifiedInputPresets.showStashMessage(fragmentManager, context) { message ->
            viewModel.stashCreate(message, includeUntracked)
        }
    }

    val confirmDropStash: (StashItem) -> Unit = { item ->
        UnifiedConfirmDialog.showDelete(
            fragmentManager,
            context,
            UnifiedConfirmDialog.DeleteType.STASH,
            item.name,
            null
        ) { viewModel.stashDrop(item.id) }
    }

    val confirmClearAll: () -> Unit = {
        val config = ConfirmDialogConfig(
            "clear_all_stashes_confirm",
            context.getString(R.string.vcode_git_stash_clear_all),
            context.getString(R.string.vcode_git_stash_clear_all_confirm_desc, stashes.size),
            context.getString(R.string.vcode_git_stash_clear_all),
            context.getString(EditorUiR.string.vcode_action_cancel),
            true,
            EditorUiR.drawable.ic_triangle_exclamation
        )
        UnifiedConfirmDialog.newInstance(config)
            .setOnConfirmListener { viewModel.clearStashes() }
            .show(fragmentManager, "UnifiedConfirmDialog")
    }

    val openBranchFromStash: (StashItem) -> Unit = { item ->
        val config = InputSheetConfig(
            requestKey = "branch_from_stash",
            title = context.getString(R.string.vcode_git_stash_branch_from),
            fields = listOf(
                InputFieldSpec(
                    key = "branch_name",
                    label = context.getString(R.string.vcode_branch_name),
                    hint = context.getString(R.string.vcode_git_stash_branch_hint),
                    validator = ValidationRule.nonEmpty(R.string.vcode_name_required)
                )
            ),
            positiveLabel = context.getString(R.string.vcode_git_state_create_branch)
        )
        UnifiedInputBottomSheet.newInstance(config)
            .setOnSubmitListener { values ->
                val name = values["branch_name"].orEmpty().trim()
                if (name.isNotEmpty()) {
                    viewModel.createBranchFromStash(item.id, name)
                }
            }
            .show(fragmentManager, "BranchFromStashSheet")
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(VCodeTheme.colors.bgDeep)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            shape = RoundedCornerShape(16.dp),
            color = VCodeTheme.colors.bgCard,
            border = BorderStroke(1.dp, VCodeTheme.colors.divider),
            tonalElevation = 0.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.vcode_stash_changes),
                            style = VCodeTheme.typography.dialogTitle,
                            color = VCodeTheme.colors.textPrimary,
                            maxLines = 1
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = stringResource(R.string.vcode_stash_subtitle),
                            style = VCodeTheme.typography.description,
                            color = VCodeTheme.colors.textSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    VCodePrimaryButton(
                        text = stringResource(R.string.vcode_action_stash),
                        onClick = openCreateStash
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        modifier = Modifier
                            .clip(ChipShape)
                            .clickable(role = Role.Checkbox) { includeUntracked = !includeUntracked },
                        shape = ChipShape,
                        color = if (includeUntracked) {
                            VCodeTheme.colors.primaryContainer.copy(alpha = 0.65f)
                        } else {
                            VCodeTheme.colors.bgElevated
                        },
                        border = BorderStroke(
                            1.dp,
                            if (includeUntracked) VCodeTheme.colors.accentPrimary else VCodeTheme.colors.divider
                        ),
                        tonalElevation = 0.dp
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (includeUntracked) {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_check),
                                    contentDescription = null,
                                    tint = VCodeTheme.colors.accentPrimary,
                                    modifier = Modifier.size(13.dp)
                                )
                            }
                            Text(
                                text = stringResource(R.string.vcode_git_stash_include_untracked),
                                style = VCodeTheme.typography.badge.copy(fontWeight = FontWeight.Medium),
                                color = if (includeUntracked) VCodeTheme.colors.accentPrimary else VCodeTheme.colors.textSecondary,
                                maxLines = 1
                            )
                        }
                    }

                    Spacer(modifier = Modifier.weight(1f))

                    if (stashes.isNotEmpty()) {
                        GitHeaderTextAction(
                            text = stringResource(R.string.vcode_git_stash_clear_all),
                            onClick = confirmClearAll,
                            contentColor = VCodeTheme.colors.accentError
                        )
                    }
                }
            }
        }

        if (stashes.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                VCodeEmptyState(
                    iconRes = R.drawable.ic_box_archive,
                    title = stringResource(R.string.vcode_no_stashes_yet),
                    description = stringResource(R.string.vcode_stash_saves_changes_desc)
                )
            }
            return@Column
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(
                items = stashes,
                key = { "${it.id}_${it.name}" }
            ) { item ->
                StashCard(
                    item = item,
                    onPop = { viewModel.stashPop(item.id) },
                    onApply = { viewModel.stashApply(item.id) },
                    onPreviewDiff = {
                        val repoPath = viewModel.repository?.repoDir?.absolutePath
                        context.startActivity(DiffViewerActivity.newStashIntent(context, repoPath, item.id))
                    },
                    onBranchFromStash = { openBranchFromStash(item) },
                    onDrop = { confirmDropStash(item) }
                )
            }
        }
    }
}

@Composable
private fun StashCard(
    item: StashItem,
    onPop: () -> Unit,
    onApply: () -> Unit,
    onPreviewDiff: () -> Unit,
    onBranchFromStash: () -> Unit,
    onDrop: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = StashCardShape,
        color = colors.bgCard,
        border = BorderStroke(1.dp, colors.divider),
        tonalElevation = 0.dp
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.Top
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.primaryContainer.copy(alpha = 0.55f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_box_archive),
                        contentDescription = null,
                        tint = colors.accentPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(StashBadgeShape)
                                .background(colors.bgElevated)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = item.name.orEmpty(),
                                style = typography.codeBadge,
                                color = colors.accentPrimary,
                                maxLines = 1
                            )
                        }
                        if (!item.timestamp.isNullOrBlank()) {
                            Text(
                                text = item.timestamp,
                                style = typography.badge,
                                color = colors.textHint,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Text(
                        text = item.message.orEmpty(),
                        style = typography.rowTitle.copy(fontWeight = FontWeight.Medium),
                        color = colors.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            HorizontalDivider(thickness = 1.dp, color = colors.divider)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                VCodeTextButton(
                    text = stringResource(R.string.vcode_git_action_pop),
                    onClick = onPop
                )
                VCodeTextButton(
                    text = stringResource(R.string.vcode_git_action_apply),
                    onClick = onApply,
                    contentColor = colors.textPrimary
                )
                VCodeTextButton(
                    text = stringResource(R.string.vcode_git_stash_preview_diff),
                    onClick = onPreviewDiff,
                    contentColor = colors.textSecondary
                )
                Spacer(modifier = Modifier.weight(1f))
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = onBranchFromStash),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_code_branch),
                        contentDescription = stringResource(R.string.vcode_git_stash_branch_from),
                        tint = colors.accentPrimary,
                        modifier = Modifier.size(17.dp)
                    )
                }
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = onDrop),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_trash),
                        contentDescription = stringResource(R.string.vcode_git_action_drop),
                        tint = colors.accentError,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}
