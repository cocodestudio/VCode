package com.cocode.vcode.ide.ui.sheets.git

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.rememberNestedScrollInteropConnection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentManager
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.git.core.GitRepository
import com.cocode.vcode.ide.git.model.CommitItem
import com.cocode.vcode.ide.git.model.GitFileItem
import com.cocode.vcode.ide.ui.commitdetails.CommitDetailsActivity
import com.cocode.vcode.ide.ui.diff.DiffViewerActivity
import com.cocode.vcode.ide.ui.settings.components.VCodeEmptyState
import com.cocode.vcode.ide.ui.settings.components.VCodePrimaryButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextButton
import com.cocode.vcode.ide.ui.sheets.BaseBottomSheetDialogFragment
import com.cocode.vcode.ide.utils.ExecutorProvider
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import com.google.android.material.bottomsheet.BottomSheetDialog

/**
 * Bottom sheet displaying incoming commits and file differences after a git fetch.
 */
class GitFetchReviewBottomSheet : BaseBottomSheetDialogFragment() {

    private var repository: GitRepository? = null
    private var localBranch: String = "main"
    private var remoteBranch: String = "origin/main"
    private var onPullRequested: Runnable? = null

    private val isLoadingState = mutableStateOf(true)
    private val statusBadgeState = mutableStateOf<String?>(null)
    private val commitsState = mutableStateOf<List<CommitItem>>(emptyList())
    private val changedFilesState = mutableStateOf<List<GitFileItem>>(emptyList())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        arguments?.let { args ->
            args.getString(KEY_LOCAL_BRANCH)?.takeIf { it.isNotEmpty() }?.let { localBranch = it }
            args.getString(KEY_REMOTE_BRANCH)?.takeIf { it.isNotEmpty() }?.let { remoteBranch = it }
        }
    }

    override fun onStart() {
        super.onStart()
        val bottomSheetDialog = dialog as? BottomSheetDialog ?: return
        val bottomSheet = bottomSheetDialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
        bottomSheet?.setBackgroundColor(Color.TRANSPARENT)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        loadComparisonData()

        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VCodeTheme {
                    GitFetchReviewSheetContent(
                        localBranch = localBranch,
                        remoteBranch = remoteBranch,
                        isLoading = isLoadingState.value,
                        statusBadge = statusBadgeState.value,
                        commits = commitsState.value,
                        changedFiles = changedFilesState.value,
                        onCommitClick = { openCommitDetails(it) },
                        onCommitLongClick = { copySha(it) },
                        onFileClick = { openFileDiff(it) },
                        onClose = { dismiss() },
                        onPullAndMerge = {
                            dismiss()
                            onPullRequested?.run()
                        }
                    )
                }
            }
        }
    }

    private fun loadComparisonData() {
        val repo = repository ?: run {
            isLoadingState.value = false
            return
        }
        isLoadingState.value = true
        ExecutorProvider.getInstance().runOnIo {
            try {
                val comparison = repo.getBranchComparison(localBranch, remoteBranch)
                val incomingCommits = repo.getIncomingCommits(localBranch, remoteBranch)
                val oldRef = "refs/heads/$localBranch"
                val newRef = if (remoteBranch.startsWith("refs/")) remoteBranch else "refs/remotes/$remoteBranch"
                val changedFiles = repo.getChangedFilesBetweenRefs(oldRef, newRef)

                ExecutorProvider.getInstance().runOnMain {
                    if (!isAdded) return@runOnMain
                    isLoadingState.value = false
                    statusBadgeState.value = when {
                        comparison.behindCount > 0 ->
                            getString(R.string.vcode_incoming_commits_badge, comparison.behindCount)
                        comparison.isUpToDate ->
                            getString(R.string.vcode_sync_up_to_date)
                        else -> null
                    }
                    commitsState.value = incomingCommits
                    changedFilesState.value = changedFiles
                }
            } catch (e: Exception) {
                ExecutorProvider.getInstance().runOnMain {
                    if (!isAdded) return@runOnMain
                    isLoadingState.value = false
                    Toast.makeText(
                        requireContext(),
                        getString(R.string.vcode_failed_to_compare_branch, e.message.orEmpty()),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun openCommitDetails(item: CommitItem) {
        val repoDir = repository?.repoDir ?: return
        val inspectIntent = Intent(requireContext(), CommitDetailsActivity::class.java).apply {
            putExtra("project_path", repoDir.absolutePath)
            putExtra("commit_sha", item.sha)
            putExtra("commit_msg", item.message)
            putExtra("commit_author", item.author)
            putExtra("commit_time", item.timestamp)
            putExtra(CommitDetailsActivity.EXTRA_READ_ONLY, true)
        }
        startActivity(inspectIntent)
    }

    private fun copySha(item: CommitItem) {
        val cb = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cb.setPrimaryClip(ClipData.newPlainText("SHA", item.sha))
        Toast.makeText(requireContext(), R.string.vcode_commit_sha_copied, Toast.LENGTH_SHORT).show()
    }

    private fun openFileDiff(item: GitFileItem) {
        val repoDir = repository?.repoDir ?: return
        val oldRef = "refs/heads/$localBranch"
        val newRef = if (remoteBranch.startsWith("refs/")) remoteBranch else "refs/remotes/$remoteBranch"
        startActivity(
            DiffViewerActivity.newIntent(
                requireContext(),
                repoDir.absolutePath,
                oldRef,
                newRef,
                item
            )
        )
    }

    companion object {
        private const val TAG = "GitFetchReviewBottomSheet"
        private const val KEY_LOCAL_BRANCH = "local_branch"
        private const val KEY_REMOTE_BRANCH = "remote_branch"

        @JvmStatic
        fun show(
            fm: FragmentManager,
            repository: GitRepository?,
            localBranch: String?,
            remoteBranch: String?,
            onPullRequested: Runnable?
        ) {
            val sheet = GitFetchReviewBottomSheet().apply {
                arguments = Bundle().apply {
                    putString(KEY_LOCAL_BRANCH, localBranch.orEmpty())
                    putString(KEY_REMOTE_BRANCH, remoteBranch.orEmpty())
                }
                this.repository = repository
                this.onPullRequested = onPullRequested
            }
            sheet.show(fm, TAG)
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun GitFetchReviewSheetContent(
    localBranch: String,
    remoteBranch: String,
    isLoading: Boolean,
    statusBadge: String?,
    commits: List<CommitItem>,
    changedFiles: List<GitFileItem>,
    onCommitClick: (CommitItem) -> Unit,
    onCommitLongClick: (CommitItem) -> Unit,
    onFileClick: (GitFileItem) -> Unit,
    onClose: () -> Unit,
    onPullAndMerge: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    var activeTab by rememberSaveable { mutableIntStateOf(0) }

    val nestedScrollInterop = rememberNestedScrollInteropConnection()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .nestedScroll(nestedScrollInterop)
            .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
            .background(colors.bgSurface)
            .padding(horizontal = 20.dp)
            .padding(bottom = 20.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
        ) {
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
                        .background(colors.outlineVariant)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_code_branch),
                    contentDescription = null,
                    tint = colors.accentPrimary,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.vcode_review_remote_changes),
                        style = typography.modalTitle,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "$remoteBranch \u2192 $localBranch",
                        style = typography.codeSmall,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (!statusBadge.isNullOrBlank()) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(colors.primaryContainer)
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = statusBadge,
                            style = typography.codeBadge,
                            color = colors.onPrimaryContainer
                        )
                    }
                }
            }
        }

        if (isLoading) {
            Spacer(modifier = Modifier.height(10.dp))
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = colors.accentPrimary,
                trackColor = colors.divider
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        // 2-segment pill track
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(colors.bgCard)
                .border(1.dp, colors.divider, RoundedCornerShape(999.dp))
                .padding(3.dp)
        ) {
            SegmentPillTab(
                label = stringResource(R.string.vcode_tab_commits_count, commits.size),
                selected = activeTab == 0,
                modifier = Modifier.weight(1f),
                onClick = { activeTab = 0 }
            )
            SegmentPillTab(
                label = stringResource(R.string.vcode_tab_diff_count, changedFiles.size),
                selected = activeTab == 1,
                modifier = Modifier.weight(1f),
                onClick = { activeTab = 1 }
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        Surface(
            shape = RoundedCornerShape(16.dp),
            color = colors.bgCard,
            border = BorderStroke(1.dp, colors.divider),
            shadowElevation = 0.dp,
            modifier = Modifier
                .fillMaxWidth()
                .height(240.dp)
        ) {
            if (activeTab == 0) {
                if (commits.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxWidth().height(240.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        VCodeEmptyState(
                            iconRes = R.drawable.ic_code_branch,
                            title = stringResource(R.string.vcode_no_incoming_commits_desc, remoteBranch)
                        )
                    }
                } else {
                    LazyColumn(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                        items(commits, key = { it.sha.orEmpty() }) { commit ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .combinedClickable(
                                        onClick = { onCommitClick(commit) },
                                        onLongClick = { onCommitLongClick(commit) }
                                    )
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(colors.bgElevated)
                                        .padding(horizontal = 6.dp, vertical = 3.dp)
                                ) {
                                    Text(
                                        text = commit.shortSha.orEmpty(),
                                        style = typography.codeBadge,
                                        color = colors.accentPrimary
                                    )
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = commit.message.orEmpty(),
                                        style = typography.rowTitle,
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val meta = listOfNotNull(
                                        commit.author?.takeIf { it.isNotBlank() },
                                        commit.timestamp?.takeIf { it.isNotBlank() }
                                    ).joinToString(" • ")
                                    if (meta.isNotEmpty()) {
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = meta,
                                            style = typography.description,
                                            color = colors.textSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                if (changedFiles.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxWidth().height(240.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        VCodeEmptyState(
                            iconRes = EditorUiR.drawable.ic_file_lines,
                            title = stringResource(R.string.vcode_no_diff_files),
                            description = stringResource(R.string.vcode_no_diff_files_desc)
                        )
                    }
                } else {
                    LazyColumn(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                        items(changedFiles, key = { it.path.orEmpty() }) { file ->
                            val statusText = file.status.orEmpty()
                            val statusColor = when {
                                statusText.startsWith("A", ignoreCase = true) -> colors.accentSuccess
                                statusText.startsWith("D", ignoreCase = true) -> colors.accentError
                                else -> colors.accentWarning
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 44.dp)
                                    .clickable(role = Role.Button) { onFileClick(file) }
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(statusColor.copy(alpha = 0.14f))
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = statusText.take(1).uppercase(),
                                        style = typography.codeBadge,
                                        color = statusColor
                                    )
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = file.path.orEmpty(),
                                    style = typography.codeSmall,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            VCodeTextButton(
                text = stringResource(R.string.vcode_btn_close),
                onClick = onClose,
                contentColor = colors.textSecondary
            )
            Spacer(modifier = Modifier.width(8.dp))
            VCodePrimaryButton(
                text = stringResource(R.string.vcode_btn_pull_and_merge),
                onClick = onPullAndMerge,
                enabled = !isLoading,
                useTextButtonTypography = true
            )
        }
    }
}

@Composable
private fun SegmentPillTab(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    Box(
        modifier = modifier
            .height(30.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) colors.primaryContainer else ComposeColor.Transparent)
            .clickable(role = Role.Tab, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = typography.textButton,
            color = if (selected) colors.accentPrimary else colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
