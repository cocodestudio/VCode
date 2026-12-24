package com.cocode.vcode.ide.ui.git.compose

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.cocode.vcode.ide.git.core.GitRepository
import com.cocode.vcode.ide.git.model.BranchItem
import com.cocode.vcode.ide.git.model.TagItem
import com.cocode.vcode.ide.ui.dialogs.ConfirmDialogConfig
import com.cocode.vcode.ide.ui.dialogs.UnifiedConfirmDialog
import com.cocode.vcode.ide.ui.git.GitViewModel
import com.cocode.vcode.ide.ui.settings.components.VCodeEmptyState
import com.cocode.vcode.ide.ui.settings.components.VCodeFab
import com.cocode.vcode.ide.ui.settings.components.VCodeTonalButton
import com.cocode.vcode.ide.ui.sheets.common.ActionItem
import com.cocode.vcode.ide.ui.sheets.common.IconTintMode
import com.cocode.vcode.ide.ui.sheets.common.InputFieldSpec
import com.cocode.vcode.ide.ui.sheets.common.InputSheetConfig
import com.cocode.vcode.ide.ui.sheets.common.OptionsLayoutStyle
import com.cocode.vcode.ide.ui.sheets.common.OptionsSheetConfig
import com.cocode.vcode.ide.ui.sheets.common.UnifiedInputBottomSheet
import com.cocode.vcode.ide.ui.sheets.common.UnifiedInputPresets
import com.cocode.vcode.ide.ui.sheets.common.UnifiedOptionsBottomSheet
import com.cocode.vcode.ide.ui.sheets.common.ValidationRule
import com.cocode.vcode.ide.ui.sheets.git.GitFetchReviewBottomSheet
import com.cocode.vcode.ide.ui.sheets.git.NewBranchBottomSheet
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import com.cocode.vcode.ide.editor.ui.R as EditorUiR

private val ActiveCardShape = RoundedCornerShape(16.dp)
private val TabletBreakpoint = 600.dp

/**
 * Redesigned Branches screen with active branch summary, optional search when total branches > 6,
 * local and collapsible remote branch sections, 40dp overflow menus, and sw600dp split layout.
 */
@Composable
fun GitBranchScreen(
    viewModel: GitViewModel,
    fragmentManager: FragmentManager,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val currentBranch by viewModel.currentBranch.observeAsComposeState("")
    val localBranches by viewModel.localBranches.observeAsComposeState(emptyList())
    val remoteBranches by viewModel.remoteBranches.observeAsComposeState(emptyList())
    val tags by viewModel.tags.observeAsComposeState(emptyList())
    val remotes by viewModel.remotes.observeAsComposeState(emptyList())
    val unmergedBranch by viewModel.branchNotMergedEvent.observeAsComposeState(null)
    val credentialStore = remember { com.cocode.vcode.ide.git.core.GitCredentialStore() }
    var selectedSegment by rememberSaveable { mutableStateOf(0) } // 0 = Branches, 1 = Tags

    LaunchedEffect(unmergedBranch) {
        val branchName = unmergedBranch
        if (!branchName.isNullOrBlank()) {
            viewModel.clearBranchNotMergedEvent()
            val config = ConfirmDialogConfig(
                "force_delete_branch_confirm",
                context.getString(R.string.vcode_git_branch_unmerged_title),
                context.getString(R.string.vcode_git_branch_unmerged_desc, branchName),
                context.getString(R.string.vcode_git_force_delete_btn),
                context.getString(EditorUiR.string.vcode_action_cancel),
                true,
                EditorUiR.drawable.ic_triangle_exclamation
            )
            UnifiedConfirmDialog.newInstance(config)
                .setOnConfirmListener { viewModel.deleteBranch(branchName, true) }
                .show(fragmentManager, "UnifiedConfirmDialog")
        }
    }

    var isLocalExpanded by rememberSaveable { mutableStateOf(true) }
    var isRemoteExpanded by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }

    val showSearch = (localBranches.size + remoteBranches.size) > 6
    val normalizedQuery = searchQuery.trim().lowercase()

    val filteredLocal = remember(localBranches, normalizedQuery) {
        if (normalizedQuery.isEmpty()) localBranches
        else localBranches.filter { it.name.orEmpty().lowercase().contains(normalizedQuery) }
    }
    val filteredRemote = remember(remoteBranches, normalizedQuery) {
        if (normalizedQuery.isEmpty()) remoteBranches
        else remoteBranches.filter { it.name.orEmpty().lowercase().contains(normalizedQuery) }
    }

    val performMerge: (String, GitRepository.MergeMode) -> Unit = { sourceBranch, mode ->
        if (viewModel.shouldPromptForAuthor()) {
            UnifiedInputPresets.showGitAuthorInfo(
                fragmentManager,
                context,
                "",
                "",
                context.getString(R.string.vcode_btn_save_and_continue)
            ) { name, email ->
                viewModel.saveLocalAuthor(name, email)
                viewModel.mergeBranch(sourceBranch, mode)
            }
        } else {
            viewModel.mergeBranch(sourceBranch, mode)
        }
    }

    val showMergeConfirm: (String) -> Unit = { sourceBranch ->
        val modeItems = listOf(
            ActionItem("default", context.getString(R.string.vcode_git_merge_default), null, R.drawable.ic_code_merge, IconTintMode.DEFAULT),
            ActionItem("no_ff", context.getString(R.string.vcode_git_merge_no_ff), null, R.drawable.ic_code_merge, IconTintMode.DEFAULT),
            ActionItem("squash", context.getString(R.string.vcode_git_merge_squash), null, R.drawable.ic_code_merge, IconTintMode.DEFAULT)
        )
        val config = OptionsSheetConfig(
            "merge_mode_picker",
            context.getString(R.string.vcode_git_merge_mode_title, sourceBranch),
            null,
            OptionsLayoutStyle.LIST,
            modeItems
        )
        UnifiedOptionsBottomSheet.newInstance(config)
            .setOnOptionSelectedListener { id ->
                val mode = when (id) {
                    "no_ff" -> GitRepository.MergeMode.NO_FF
                    "squash" -> GitRepository.MergeMode.SQUASH
                    else -> GitRepository.MergeMode.DEFAULT
                }
                performMerge(sourceBranch, mode)
            }
            .show(fragmentManager, "MergeModePickerSheet")
    }

    val showRebaseConfirm: (String) -> Unit = { upstreamBranch ->
        val target = currentBranch.ifBlank { "HEAD" }
        val config = ConfirmDialogConfig(
            "rebase_branch_confirm",
            context.getString(R.string.vcode_git_rebase_onto_branch),
            context.getString(R.string.vcode_git_rebase_confirm_desc, target, upstreamBranch),
            context.getString(R.string.vcode_git_state_continue),
            context.getString(EditorUiR.string.vcode_action_cancel),
            false,
            R.drawable.ic_code_branch
        )
        UnifiedConfirmDialog.newInstance(config)
            .setOnConfirmListener { viewModel.rebase(upstreamBranch) }
            .show(fragmentManager, "UnifiedConfirmDialog")
    }

    val showRemoteReview: (String) -> Unit = { remoteBranchName ->
        val activeLocal = currentBranch.ifBlank { "main" }
        GitFetchReviewBottomSheet.show(
            fragmentManager,
            viewModel.repository,
            activeLocal,
            remoteBranchName
        ) { performMerge(remoteBranchName, GitRepository.MergeMode.DEFAULT) }
    }

    val openBranchOverflow: (BranchItem) -> Unit = { item ->
        val items = mutableListOf<ActionItem>()
        val actions = linkedMapOf<String, () -> Unit>()

        if (item.isRemote) {
            items.add(
                ActionItem(
                    "checkout_remote",
                    context.getString(R.string.vcode_checkout_as_local),
                    null,
                    R.drawable.ic_code_branch,
                    IconTintMode.DEFAULT
                )
            )
            actions["checkout_remote"] = { viewModel.checkoutRemoteAsBranch(item.name) }

            items.add(
                ActionItem(
                    "inspect_commits",
                    context.getString(R.string.vcode_inspect_commits),
                    null,
                    EditorUiR.drawable.ic_clock_rotate,
                    IconTintMode.DEFAULT
                )
            )
            actions["inspect_commits"] = { showRemoteReview(item.name) }

            items.add(
                ActionItem(
                    "merge_remote",
                    context.getString(R.string.vcode_merge_into_current),
                    null,
                    R.drawable.ic_code_merge,
                    IconTintMode.DEFAULT
                )
            )
            actions["merge_remote"] = { showMergeConfirm(item.name) }
        } else {
            if (!item.isActive) {
                items.add(
                    ActionItem(
                        "checkout",
                        context.getString(R.string.vcode_checkout_branch),
                        null,
                        R.drawable.ic_right_from_bracket,
                        IconTintMode.DEFAULT
                    )
                )
                actions["checkout"] = { viewModel.checkoutBranch(item.name) }
            }

            if (!item.isActive && localBranches.size > 1) {
                items.add(
                    ActionItem(
                        "merge_local",
                        context.getString(R.string.vcode_merge_into_current),
                        null,
                        R.drawable.ic_code_merge,
                        IconTintMode.DEFAULT
                    )
                )
                actions["merge_local"] = { showMergeConfirm(item.name) }

                items.add(
                    ActionItem(
                        "rebase_local",
                        context.getString(R.string.vcode_git_rebase_onto_branch),
                        null,
                        R.drawable.ic_code_branch,
                        IconTintMode.DEFAULT
                    )
                )
                actions["rebase_local"] = { showRebaseConfirm(item.name) }
            }

            items.add(
                ActionItem(
                    "rename",
                    context.getString(R.string.vcode_rename_branch),
                    null,
                    EditorUiR.drawable.ic_pen,
                    IconTintMode.DEFAULT
                )
            )
            actions["rename"] = {
                UnifiedInputPresets.showRename(
                    fragmentManager,
                    context,
                    UnifiedInputPresets.RenameType.BRANCH,
                    item.name
                ) { newName -> viewModel.renameBranch(item.name, newName) }
            }

            items.add(
                ActionItem(
                    "copy_name",
                    context.getString(R.string.vcode_git_action_copy_branch_name),
                    null,
                    EditorUiR.drawable.ic_copy,
                    IconTintMode.DEFAULT
                )
            )
            actions["copy_name"] = {
                val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cb?.setPrimaryClip(ClipData.newPlainText("Branch", item.name))
                Toast.makeText(context, R.string.vcode_git_branch_name_copied, Toast.LENGTH_SHORT).show()
            }

            if (!item.isActive) {
                items.add(
                    ActionItem(
                        "delete",
                        context.getString(R.string.vcode_action_delete_branch),
                        null,
                        R.drawable.ic_trash,
                        IconTintMode.ERROR,
                        true
                    )
                )
                actions["delete"] = {
                    UnifiedConfirmDialog.showDelete(
                        fragmentManager,
                        context,
                        UnifiedConfirmDialog.DeleteType.BRANCH,
                        item.name,
                        null
                    ) { viewModel.deleteBranch(item.name) }
                }
            }
        }

        val config = OptionsSheetConfig(
            "branch_options",
            context.getString(R.string.vcode_branch_options_title, item.name),
            null,
            OptionsLayoutStyle.LIST,
            items
        )
        UnifiedOptionsBottomSheet.newInstance(config)
            .setOnOptionSelectedListener { id -> actions[id]?.invoke() }
            .show(fragmentManager, "BranchOptionsSheet")
    }

    val onBranchRowClick: (BranchItem) -> Unit = { item ->
        if (item.isRemote) {
            viewModel.checkoutRemoteAsBranch(item.name)
        } else if (!item.isActive) {
            viewModel.checkoutBranch(item.name)
        }
    }

    val openCreateTagDialog: () -> Unit = {
        val config = InputSheetConfig(
            requestKey = "create_tag",
            title = context.getString(R.string.vcode_git_create_tag),
            fields = listOf(
                InputFieldSpec(
                    key = "tag_name",
                    label = context.getString(R.string.vcode_git_segment_tags),
                    hint = context.getString(R.string.vcode_git_tag_name_hint),
                    validator = ValidationRule.nonEmpty(R.string.vcode_name_required)
                ),
                InputFieldSpec(
                    key = "tag_message",
                    label = context.getString(R.string.vcode_git_tag_annotated),
                    hint = context.getString(R.string.vcode_git_tag_message_hint)
                )
            ),
            positiveLabel = context.getString(R.string.vcode_git_create_tag)
        )
        UnifiedInputBottomSheet.newInstance(config)
            .setOnSubmitListener { values ->
                val cleanName = values["tag_name"].orEmpty().trim()
                val cleanMessage = values["tag_message"].orEmpty().trim()
                if (cleanName.isNotEmpty()) {
                    val annotated = cleanMessage.isNotEmpty()
                    viewModel.createTag(cleanName, null, annotated, if (annotated) cleanMessage else null)
                }
            }
            .show(fragmentManager, "CreateTagSheet")
    }

    val openTagOverflow: (TagItem) -> Unit = { tag ->
        val activeRemote = remotes.firstOrNull()?.name ?: "origin"
        val items = listOf(
            ActionItem("checkout_tag", context.getString(R.string.vcode_git_tag_checkout), null, R.drawable.ic_code_branch, IconTintMode.DEFAULT),
            ActionItem("copy_sha", context.getString(R.string.vcode_git_action_copy_sha), null, EditorUiR.drawable.ic_copy, IconTintMode.DEFAULT),
            ActionItem("delete_local", context.getString(R.string.vcode_git_tag_delete_local), null, R.drawable.ic_trash, IconTintMode.ERROR, true),
            ActionItem("delete_remote", context.getString(R.string.vcode_git_tag_delete_remote), null, R.drawable.ic_trash, IconTintMode.ERROR, true)
        )
        val config = OptionsSheetConfig(
            "tag_options",
            context.getString(R.string.vcode_git_tag_options_title, tag.name),
            null,
            OptionsLayoutStyle.LIST,
            items
        )
        UnifiedOptionsBottomSheet.newInstance(config)
            .setOnOptionSelectedListener { id ->
                when (id) {
                    "checkout_tag" -> {
                        val confirm = ConfirmDialogConfig(
                            "checkout_tag_confirm",
                            context.getString(R.string.vcode_git_tag_checkout),
                            context.getString(R.string.vcode_git_tag_checkout_confirm_desc, tag.name),
                            context.getString(R.string.vcode_checkout_branch),
                            context.getString(EditorUiR.string.vcode_action_cancel),
                            false,
                            R.drawable.ic_code_branch
                        )
                        UnifiedConfirmDialog.newInstance(confirm)
                            .setOnConfirmListener { viewModel.checkoutTag(tag.name) }
                            .show(fragmentManager, "UnifiedConfirmDialog")
                    }
                    "copy_sha" -> {
                        val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cb?.setPrimaryClip(ClipData.newPlainText("Tag SHA", tag.targetSha))
                        Toast.makeText(context, R.string.vcode_commit_sha_copied, Toast.LENGTH_SHORT).show()
                    }
                    "delete_local" -> {
                        val confirm = ConfirmDialogConfig(
                            "delete_local_tag_confirm",
                            context.getString(R.string.vcode_git_tag_delete_local),
                            context.getString(R.string.vcode_git_tag_delete_confirm_desc, tag.name),
                            context.getString(R.string.vcode_git_tag_delete_local),
                            context.getString(EditorUiR.string.vcode_action_cancel),
                            true,
                            R.drawable.ic_trash
                        )
                        UnifiedConfirmDialog.newInstance(confirm)
                            .setOnConfirmListener { viewModel.deleteTag(tag.name) }
                            .show(fragmentManager, "UnifiedConfirmDialog")
                    }
                    "delete_remote" -> {
                        val pat = runCatching { if (credentialStore.hasCredentials(context)) credentialStore.getToken(context) else null }.getOrNull()
                        val user = runCatching { if (credentialStore.hasCredentials(context)) credentialStore.getUsername(context) else null }.getOrNull()
                        viewModel.deleteRemoteTag(activeRemote, tag.name, pat, user) { msg ->
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            .show(fragmentManager, "TagOptionsSheet")
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(VCodeTheme.colors.bgDeep)
    ) {
        val isTwoPane = maxWidth >= TabletBreakpoint

        Column(modifier = Modifier.fillMaxSize()) {
            // Segmented switcher: Branches | Tags
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val segments = listOf(
                    stringResource(R.string.vcode_git_segment_branches),
                    stringResource(R.string.vcode_git_segment_tags) + if (tags.isNotEmpty()) " (${tags.size})" else ""
                )
                segments.forEachIndexed { index, label ->
                    val selected = selectedSegment == index
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(role = Role.Tab) { selectedSegment = index },
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) VCodeTheme.colors.primaryContainer else VCodeTheme.colors.bgCard,
                        border = BorderStroke(
                            1.dp,
                            if (selected) VCodeTheme.colors.accentPrimary.copy(alpha = 0.45f) else VCodeTheme.colors.divider
                        ),
                        tonalElevation = 0.dp
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = label,
                                style = VCodeTheme.typography.button.copy(
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                                ),
                                color = if (selected) VCodeTheme.colors.onPrimaryContainer else VCodeTheme.colors.textSecondary,
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            if (selectedSegment == 1) {
                TagsListPane(
                    tags = tags,
                    onPushTags = {
                        val activeRemote = remotes.firstOrNull()?.name ?: "origin"
                        val pat = runCatching { if (credentialStore.hasCredentials(context)) credentialStore.getToken(context) else null }.getOrNull()
                        val user = runCatching { if (credentialStore.hasCredentials(context)) credentialStore.getUsername(context) else null }.getOrNull()
                        viewModel.pushTags(activeRemote, pat, user) { msg ->
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    },
                    onTagOverflow = openTagOverflow,
                    modifier = Modifier.weight(1f)
                )
            } else if (isTwoPane) {
                Row(modifier = Modifier.weight(1f)) {
                    Column(
                        modifier = Modifier
                            .weight(0.38f)
                            .fillMaxHeight()
                            .padding(16.dp)
                    ) {
                        ActiveBranchCard(branchName = currentBranch)
                    }

                    VerticalDivider(thickness = 1.dp, color = VCodeTheme.colors.divider)

                    BranchListsPane(
                        showSearch = showSearch,
                        searchQuery = searchQuery,
                        onSearchChange = { searchQuery = it },
                        filteredLocal = filteredLocal,
                        filteredRemote = filteredRemote,
                        remoteTotalCount = remoteBranches.size,
                        isLocalExpanded = isLocalExpanded,
                        onToggleLocal = { isLocalExpanded = !isLocalExpanded },
                        isRemoteExpanded = isRemoteExpanded,
                        onToggleRemote = { isRemoteExpanded = !isRemoteExpanded },
                        onBranchClick = onBranchRowClick,
                        onOverflowClick = openBranchOverflow,
                        showActiveHeaderCard = false,
                        currentBranch = currentBranch,
                        modifier = Modifier
                            .weight(0.62f)
                            .fillMaxHeight()
                    )
                }
            } else {
                BranchListsPane(
                    showSearch = showSearch,
                    searchQuery = searchQuery,
                    onSearchChange = { searchQuery = it },
                    filteredLocal = filteredLocal,
                    filteredRemote = filteredRemote,
                    remoteTotalCount = remoteBranches.size,
                    isLocalExpanded = isLocalExpanded,
                    onToggleLocal = { isLocalExpanded = !isLocalExpanded },
                    isRemoteExpanded = isRemoteExpanded,
                    onToggleRemote = { isRemoteExpanded = !isRemoteExpanded },
                    onBranchClick = onBranchRowClick,
                    onOverflowClick = openBranchOverflow,
                    showActiveHeaderCard = true,
                    currentBranch = currentBranch,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                )
            }
        }

        VCodeFab(
            iconRes = R.drawable.ic_plus,
            contentDescription = stringResource(
                if (selectedSegment == 1) R.string.vcode_git_create_tag else R.string.vcode_new_branch
            ),
            onClick = {
                if (selectedSegment == 1) openCreateTagDialog()
                else NewBranchBottomSheet().show(fragmentManager, "new_branch")
            },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp)
        )
    }
}

@Composable
private fun TagsListPane(
    tags: List<TagItem>,
    onPushTags: () -> Unit,
    onTagOverflow: (TagItem) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    Column(modifier = modifier.fillMaxWidth()) {
        if (tags.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.vcode_git_segment_tags),
                    style = typography.sectionHeader,
                    color = colors.textSecondary,
                    modifier = Modifier.weight(1f)
                )
                VCodeTonalButton(
                    text = stringResource(R.string.vcode_git_push_tags),
                    onClick = onPushTags,
                    useTextButtonTypography = true
                )
            }
        }

        if (tags.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                VCodeEmptyState(
                    iconRes = R.drawable.ic_code_branch,
                    title = stringResource(R.string.vcode_git_no_tags_yet),
                    description = stringResource(R.string.vcode_git_no_tags_desc)
                )
            }
            return@Column
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(tags.size, key = { tags[it].name }) { index ->
                val tag = tags[index]
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = colors.bgCard,
                    border = BorderStroke(1.dp, colors.divider),
                    tonalElevation = 0.dp
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = tag.name,
                                    style = typography.rowTitle.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(colors.bgElevated)
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = stringResource(
                                            if (tag.isAnnotated) R.string.vcode_git_tag_annotated
                                            else R.string.vcode_git_tag_lightweight
                                        ),
                                        style = typography.badge,
                                        color = colors.textSecondary
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = tag.targetSha.take(7) + if (tag.message.isNotBlank()) " • ${tag.message}" else "",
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
                                .clickable(role = Role.Button) { onTagOverflow(tag) },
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
    }
}

@Composable
private fun ActiveBranchCard(
    branchName: String,
    modifier: Modifier = Modifier
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = ActiveCardShape,
        color = colors.bgCard,
        border = BorderStroke(1.dp, colors.accentPrimary.copy(alpha = 0.35f)),
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_code_branch),
                    contentDescription = null,
                    tint = colors.onPrimaryContainer,
                    modifier = Modifier.size(18.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.vcode_git_branch_current_title),
                    style = typography.fieldLabel,
                    color = colors.textSecondary,
                    maxLines = 1
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = branchName.ifBlank { "main" },
                    style = typography.dialogTitle,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun BranchListsPane(
    showSearch: Boolean,
    searchQuery: String,
    onSearchChange: (String) -> Unit,
    filteredLocal: List<BranchItem>,
    filteredRemote: List<BranchItem>,
    remoteTotalCount: Int,
    isLocalExpanded: Boolean,
    onToggleLocal: () -> Unit,
    isRemoteExpanded: Boolean,
    onToggleRemote: () -> Unit,
    onBranchClick: (BranchItem) -> Unit,
    onOverflowClick: (BranchItem) -> Unit,
    showActiveHeaderCard: Boolean,
    currentBranch: String,
    modifier: Modifier = Modifier
) {
    val colors = VCodeTheme.colors
    val hasSearchNoMatches =
        searchQuery.isNotBlank() && filteredLocal.isEmpty() && filteredRemote.isEmpty()

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 88.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (showActiveHeaderCard) {
            item(key = "active_branch_card") {
                ActiveBranchCard(branchName = currentBranch)
            }
        }

        if (showSearch) {
            item(key = "branch_search") {
                GitSearchField(
                    query = searchQuery,
                    placeholder = stringResource(R.string.vcode_git_search_branches),
                    onQueryChange = onSearchChange,
                    onClear = { onSearchChange("") }
                )
            }
        }

        if (hasSearchNoMatches) {
            item(key = "branch_empty_search") {
                VCodeEmptyState(
                    iconRes = EditorUiR.drawable.ic_magnifying_glass,
                    title = stringResource(R.string.vcode_git_no_matching_branches),
                    description = stringResource(R.string.vcode_git_no_matching_branches_desc),
                    modifier = Modifier.padding(top = 24.dp)
                )
            }
            return@LazyColumn
        }

        item(key = "local_branches_section") {
            GitSectionCard(
                title = stringResource(R.string.vcode_git_branch_local_label),
                count = filteredLocal.size,
                expanded = isLocalExpanded,
                onToggleExpanded = onToggleLocal
            ) {
                filteredLocal.forEachIndexed { index, branch ->
                    if (index > 0) {
                        HorizontalDivider(
                            thickness = 1.dp,
                            color = colors.divider,
                            modifier = Modifier.padding(start = 48.dp)
                        )
                    }
                    BranchRow(
                        item = branch,
                        onClick = { onBranchClick(branch) },
                        onOverflowClick = { onOverflowClick(branch) }
                    )
                }
            }
        }

        item(key = "remote_branches_section") {
            GitSectionCard(
                title = stringResource(R.string.vcode_remote_branches),
                count = if (searchQuery.isNotBlank()) filteredRemote.size else remoteTotalCount,
                expanded = isRemoteExpanded,
                onToggleExpanded = onToggleRemote
            ) {
                // Only render the fetch hint while expanded so collapsed headers stay clean.
                if (filteredRemote.isEmpty()) {
                    Text(
                        text = stringResource(R.string.vcode_fetch_to_see_remote_branches),
                        style = VCodeTheme.typography.description,
                        color = colors.textSecondary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)
                    )
                } else {
                    filteredRemote.forEachIndexed { index, branch ->
                        if (index > 0) {
                            HorizontalDivider(
                                thickness = 1.dp,
                                color = colors.divider,
                                modifier = Modifier.padding(start = 48.dp)
                            )
                        }
                        BranchRow(
                            item = branch,
                            onClick = { onBranchClick(branch) },
                            onOverflowClick = { onOverflowClick(branch) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BranchRow(
    item: BranchItem,
    onClick: () -> Unit,
    onOverflowClick: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val rowBg = if (item.isActive) colors.primaryContainer.copy(alpha = 0.25f) else colors.bgCard

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 52.dp)
            .background(rowBg)
            .clickable(onClick = onClick)
            .padding(start = 10.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (item.isActive) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(26.dp)
                    .clip(CircleShape)
                    .background(colors.accentPrimary)
            )
            Spacer(modifier = Modifier.width(8.dp))
        } else {
            Spacer(modifier = Modifier.width(11.dp))
        }

        Icon(
            painter = painterResource(
                id = if (item.isActive) R.drawable.ic_check else R.drawable.ic_code_branch
            ),
            contentDescription = null,
            tint = if (item.isActive) colors.accentPrimary else colors.textSecondary,
            modifier = Modifier.size(18.dp)
        )

        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.name.orEmpty(),
                style = typography.rowTitle.copy(
                    fontWeight = if (item.isActive) FontWeight.SemiBold else FontWeight.Medium
                ),
                color = if (item.isActive) colors.accentPrimary else colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val lastCommit = item.lastCommit.orEmpty()
            if (lastCommit.isNotEmpty()) {
                Spacer(modifier = Modifier.height(1.dp))
                Text(
                    text = lastCommit,
                    style = typography.description,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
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
