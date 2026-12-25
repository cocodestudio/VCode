package com.cocode.vcode.ide.ui.github

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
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
import com.cocode.vcode.ide.git.core.GitCredentialStore
import com.cocode.vcode.ide.git.core.GitRepository
import com.cocode.vcode.ide.git.core.GitWorkspaceSyncHelper
import com.cocode.vcode.ide.git.github.GitHubCheckRunItem
import com.cocode.vcode.ide.git.github.GitHubCommentItem
import com.cocode.vcode.ide.git.github.GitHubPrCommitItem
import com.cocode.vcode.ide.git.github.GitHubPrFileItem
import com.cocode.vcode.ide.git.github.GitHubPullRequestItem
import com.cocode.vcode.ide.git.github.GitHubPullRequestService
import com.cocode.vcode.ide.git.github.PrMergeMethod
import com.cocode.vcode.ide.git.github.PrReviewEvent
import com.cocode.vcode.ide.ui.dialogs.ConfirmDialogConfig
import com.cocode.vcode.ide.ui.dialogs.UnifiedConfirmDialog
import com.cocode.vcode.ide.ui.diff.DiffViewerActivity
import com.cocode.vcode.ide.ui.settings.components.VCodeEmptyState
import com.cocode.vcode.ide.ui.settings.components.VCodeOutlinedButton
import com.cocode.vcode.ide.ui.settings.components.VCodePrimaryButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextField
import com.cocode.vcode.ide.ui.settings.components.VCodeTonalButton
import com.cocode.vcode.ide.ui.sheets.common.ActionItem
import com.cocode.vcode.ide.ui.sheets.common.IconTintMode
import com.cocode.vcode.ide.ui.sheets.common.OptionsLayoutStyle
import com.cocode.vcode.ide.ui.sheets.common.OptionsSheetConfig
import com.cocode.vcode.ide.ui.sheets.common.UnifiedOptionsBottomSheet
import com.cocode.vcode.ide.utils.ExecutorProvider
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import java.io.File

/**
 * Pull Requests list, creation sheet, and rich detail sheet with local checkout,
 * review submission, merge strategy picker, checks, commits, and raw patch diff viewing.
 */
@Composable
fun GitHubPullRequestsScreen(
    projectPath: String,
    owner: String,
    repo: String,
    remoteName: String,
    currentBranch: String,
    fragmentManager: FragmentManager
) {
    val context = LocalContext.current
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    var stateFilter by remember { mutableStateOf("open") }
    var searchQuery by remember { mutableStateOf("") }
    var prs by remember { mutableStateOf<List<GitHubPullRequestItem>>(emptyList()) }
    var nextPage by remember { mutableStateOf<Int?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var isLoadingMore by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var selectedPr by remember { mutableStateOf<GitHubPullRequestItem?>(null) }
    var showCreateSheet by remember { mutableStateOf(false) }

    val loadPage: (Int) -> Unit = { page ->
        if (page == 1) {
            isLoading = true
            errorText = null
        } else {
            isLoadingMore = true
        }
        val appCtx = context.applicationContext
        ExecutorProvider.getInstance().runOnIo {
            try {
                val token = GitCredentialStore().getToken(appCtx).orEmpty()
                val res = GitHubPullRequestService().listPullRequests(token, owner, repo, stateFilter, page)
                ExecutorProvider.getInstance().runOnMain {
                    prs = if (page == 1) res.items else prs + res.items
                    nextPage = res.nextPage
                    isLoading = false
                    isLoadingMore = false
                }
            } catch (e: Exception) {
                ExecutorProvider.getInstance().runOnMain {
                    errorText = e.message
                    isLoading = false
                    isLoadingMore = false
                }
            }
        }
    }

    LaunchedEffect(owner, repo, stateFilter) {
        loadPage(1)
    }

    val filtered = remember(prs, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) prs
        else prs.filter {
            it.title.lowercase().contains(q) ||
                it.authorLogin.lowercase().contains(q) ||
                it.number.toString().contains(q) ||
                it.headRef.lowercase().contains(q)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bgDeep)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            VCodeTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = stringResource(R.string.vcode_github_search_repos_hint),
                singleLine = true,
                containerColor = colors.bgCard,
                modifier = Modifier.weight(1f)
            )
            VCodePrimaryButton(
                text = stringResource(R.string.vcode_github_new_pr),
                onClick = { showCreateSheet = true },
                useTextButtonTypography = true
            )
        }

        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf(
                "open" to R.string.vcode_github_state_open,
                "closed" to R.string.vcode_github_state_closed,
                "all" to R.string.vcode_github_state_all
            ).forEach { (value, labelRes) ->
                val selected = stateFilter == value
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { stateFilter = value },
                    shape = RoundedCornerShape(8.dp),
                    color = if (selected) colors.primaryContainer else colors.bgCard,
                    border = BorderStroke(1.dp, if (selected) colors.accentPrimary.copy(alpha = 0.45f) else colors.divider),
                    shadowElevation = 0.dp
                ) {
                    Text(
                        text = stringResource(labelRes),
                        style = typography.badge.copy(fontWeight = FontWeight.Medium),
                        color = if (selected) colors.onPrimaryContainer else colors.textSecondary,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }
        }

        when {
            isLoading -> {
                Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.dp, color = colors.accentPrimary)
                }
            }
            errorText != null -> {
                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(text = errorText.orEmpty(), style = typography.description, color = colors.accentError)
                    Spacer(modifier = Modifier.height(10.dp))
                    VCodeTonalButton(text = stringResource(R.string.vcode_github_retry), onClick = { loadPage(1) })
                }
            }
            filtered.isEmpty() -> {
                Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    VCodeEmptyState(
                        iconRes = R.drawable.ic_code_merge,
                        title = stringResource(R.string.vcode_github_prs_empty)
                    )
                }
            }
            else -> {
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 16.dp)
                ) {
                    items(filtered, key = { it.number }) { pr ->
                        PrCard(pr = pr, onClick = { selectedPr = pr })
                    }
                    val next = nextPage
                    if (next != null) {
                        item(key = "load_more_prs") {
                            Box(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                                if (isLoadingMore) {
                                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = colors.accentPrimary)
                                } else {
                                    VCodeTonalButton(
                                        text = stringResource(R.string.vcode_github_load_more),
                                        onClick = { loadPage(next) },
                                        useTextButtonTypography = true
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val pr = selectedPr
    if (pr != null) {
        PullRequestDetailSheet(
            pr = pr,
            projectPath = projectPath,
            owner = owner,
            repo = repo,
            remoteName = remoteName,
            fragmentManager = fragmentManager,
            onRefreshList = { loadPage(1) },
            onDismiss = { selectedPr = null }
        )
    }

    if (showCreateSheet) {
        CreatePullRequestSheet(
            owner = owner,
            repo = repo,
            defaultHead = currentBranch,
            defaultBase = "main",
            onCreated = { created ->
                showCreateSheet = false
                selectedPr = created
                loadPage(1)
            },
            onDismiss = { showCreateSheet = false }
        )
    }
}

@Composable
private fun PrCard(pr: GitHubPullRequestItem, onClick: () -> Unit) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val (badgeLabelRes, badgeColor) = when {
        pr.isMerged -> R.string.vcode_github_state_merged to colors.accentPrimary
        pr.isDraft -> R.string.vcode_github_state_draft to colors.textSecondary
        pr.state == "closed" -> R.string.vcode_github_state_closed to colors.accentError
        else -> R.string.vcode_github_state_open to colors.accentSuccess
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = colors.bgCard,
        border = BorderStroke(1.dp, colors.divider),
        shadowElevation = 0.dp
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "#${pr.number}",
                    style = typography.codeBadge,
                    color = colors.textHint
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(badgeColor.copy(alpha = 0.14f))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = stringResource(badgeLabelRes),
                        style = typography.badge.copy(fontWeight = FontWeight.SemiBold),
                        color = badgeColor
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = pr.authorLogin,
                    style = typography.description,
                    color = colors.textSecondary,
                    maxLines = 1
                )
            }
            Text(
                text = pr.title,
                style = typography.rowTitle.copy(fontWeight = FontWeight.SemiBold),
                color = colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${pr.headRef} \u2192 ${pr.baseRef}",
                style = typography.codeSmall,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PullRequestDetailSheet(
    pr: GitHubPullRequestItem,
    projectPath: String,
    owner: String,
    repo: String,
    remoteName: String,
    fragmentManager: FragmentManager,
    onRefreshList: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var detailTab by remember { mutableIntStateOf(0) } // 0=Conversation, 1=Commits, 2=Files
    var comments by remember { mutableStateOf<List<GitHubCommentItem>>(emptyList()) }
    var commits by remember { mutableStateOf<List<GitHubPrCommitItem>>(emptyList()) }
    var files by remember { mutableStateOf<List<GitHubPrFileItem>>(emptyList()) }
    var checks by remember { mutableStateOf<List<GitHubCheckRunItem>>(emptyList()) }
    var commentText by remember { mutableStateOf("") }
    var isBusy by remember { mutableStateOf(false) }

    LaunchedEffect(pr.number) {
        val appCtx = context.applicationContext
        ExecutorProvider.getInstance().runOnIo {
            val token = runCatching { GitCredentialStore().getToken(appCtx).orEmpty() }.getOrDefault("")
            val svc = GitHubPullRequestService()
            val loadedComments = runCatching { svc.listComments(token, owner, repo, pr.number).items }.getOrDefault(emptyList())
            val loadedCommits = runCatching { svc.listPullRequestCommits(token, owner, repo, pr.number) }.getOrDefault(emptyList())
            val loadedFiles = runCatching { svc.listPullRequestFiles(token, owner, repo, pr.number).items }.getOrDefault(emptyList())
            val loadedChecks = runCatching { svc.listCheckRuns(token, owner, repo, pr.headSha) }.getOrDefault(emptyList())
            ExecutorProvider.getInstance().runOnMain {
                comments = loadedComments
                commits = loadedCommits
                files = loadedFiles
                checks = loadedChecks
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = colors.bgSurface,
        tonalElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 320.dp, max = 640.dp)
                .padding(horizontal = 16.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "#${pr.number} ${pr.title}",
                        style = typography.dialogTitle,
                        color = colors.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${pr.headRef} \u2192 ${pr.baseRef}",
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
                        .clickable(role = Role.Button) {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(pr.htmlUrl)))
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(id = EditorUiR.drawable.ic_globe),
                        contentDescription = stringResource(R.string.vcode_git_open_on_github),
                        tint = colors.accentPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            // Action row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (projectPath.isNotBlank()) {
                    VCodeTonalButton(
                        text = stringResource(R.string.vcode_github_pr_checkout_local),
                        enabled = !isBusy,
                        useTextButtonTypography = true,
                        onClick = {
                            isBusy = true
                            val appCtx = context.applicationContext
                            ExecutorProvider.getInstance().runOnIo {
                                val gitRepo = GitRepository()
                                try {
                                    val projectDir = File(projectPath)
                                    gitRepo.openRepository(projectDir)
                                    val store = GitCredentialStore()
                                    val token = if (store.hasCredentials(appCtx)) store.getToken(appCtx) else null
                                    val user = if (store.hasCredentials(appCtx)) store.getUsername(appCtx) else null
                                    val pre = GitWorkspaceSyncHelper.capturePreState(gitRepo)
                                    val branch = gitRepo.checkoutPullRequest(remoteName, pr.number, null, token, user)
                                    GitWorkspaceSyncHelper.syncAfterGitMutation(gitRepo, projectDir, pre, null, true)
                                    ExecutorProvider.getInstance().runOnMain {
                                        isBusy = false
                                        Toast.makeText(appCtx, appCtx.getString(R.string.vcode_github_pr_checked_out, branch), Toast.LENGTH_SHORT).show()
                                    }
                                } catch (e: Exception) {
                                    ExecutorProvider.getInstance().runOnMain {
                                        isBusy = false
                                        Toast.makeText(appCtx, e.message.orEmpty(), Toast.LENGTH_LONG).show()
                                    }
                                } finally {
                                    gitRepo.close()
                                }
                            }
                        }
                    )
                }

                VCodeOutlinedButton(
                    text = stringResource(R.string.vcode_github_pr_review),
                    enabled = !isBusy,
                    useTextButtonTypography = true,
                    onClick = {
                        val items = listOf(
                            ActionItem("approve", context.getString(R.string.vcode_github_pr_review_approve), null, R.drawable.ic_check, IconTintMode.DEFAULT),
                            ActionItem("request", context.getString(R.string.vcode_github_pr_review_request_changes), null, EditorUiR.drawable.ic_triangle_exclamation, IconTintMode.ERROR),
                            ActionItem("comment", context.getString(R.string.vcode_github_pr_review_comment), null, EditorUiR.drawable.ic_file_lines, IconTintMode.DEFAULT)
                        )
                        val cfg = OptionsSheetConfig("pr_review", context.getString(R.string.vcode_github_pr_review), null, OptionsLayoutStyle.LIST, items)
                        UnifiedOptionsBottomSheet.newInstance(cfg)
                            .setOnOptionSelectedListener { id ->
                                val event = when (id) {
                                    "approve" -> PrReviewEvent.APPROVE
                                    "request" -> PrReviewEvent.REQUEST_CHANGES
                                    else -> PrReviewEvent.COMMENT
                                }
                                isBusy = true
                                val appCtx = context.applicationContext
                                ExecutorProvider.getInstance().runOnIo {
                                    runCatching {
                                        val token = GitCredentialStore().getToken(appCtx).orEmpty()
                                        GitHubPullRequestService().submitReview(token, owner, repo, pr.number, event, commentText.ifBlank { event.name })
                                    }.onSuccess {
                                        ExecutorProvider.getInstance().runOnMain {
                                            isBusy = false
                                            Toast.makeText(appCtx, R.string.vcode_github_pr_review_submitted, Toast.LENGTH_SHORT).show()
                                        }
                                    }.onFailure { err ->
                                        ExecutorProvider.getInstance().runOnMain {
                                            isBusy = false
                                            Toast.makeText(appCtx, err.message.orEmpty(), Toast.LENGTH_LONG).show()
                                        }
                                    }
                                }
                            }
                            .show(fragmentManager, "PrReviewSheet")
                    }
                )

                if (pr.state == "open" && !pr.isMerged) {
                    VCodePrimaryButton(
                        text = stringResource(R.string.vcode_github_pr_merge),
                        enabled = !isBusy,
                        useTextButtonTypography = true,
                        onClick = {
                            val items = listOf(
                                ActionItem("merge", "Merge commit", null, R.drawable.ic_code_merge, IconTintMode.DEFAULT),
                                ActionItem("squash", "Squash and merge", null, R.drawable.ic_code_merge, IconTintMode.DEFAULT),
                                ActionItem("rebase", "Rebase and merge", null, R.drawable.ic_code_branch, IconTintMode.DEFAULT)
                            )
                            val cfg = OptionsSheetConfig("pr_merge", context.getString(R.string.vcode_github_pr_merge), null, OptionsLayoutStyle.LIST, items)
                            UnifiedOptionsBottomSheet.newInstance(cfg)
                                .setOnOptionSelectedListener { id ->
                                    val method = when (id) {
                                        "squash" -> PrMergeMethod.SQUASH
                                        "rebase" -> PrMergeMethod.REBASE
                                        else -> PrMergeMethod.MERGE
                                    }
                                    val confirm = ConfirmDialogConfig(
                                        "merge_pr_confirm",
                                        context.getString(R.string.vcode_github_pr_merge_confirm_title),
                                        context.getString(R.string.vcode_github_pr_merge_confirm_desc, pr.number, method.apiValue),
                                        context.getString(R.string.vcode_github_pr_merge),
                                        context.getString(EditorUiR.string.vcode_action_cancel),
                                        false,
                                        R.drawable.ic_code_merge
                                    )
                                    UnifiedConfirmDialog.newInstance(confirm)
                                        .setOnConfirmListener {
                                            isBusy = true
                                            val appCtx = context.applicationContext
                                            ExecutorProvider.getInstance().runOnIo {
                                                runCatching {
                                                    val token = GitCredentialStore().getToken(appCtx).orEmpty()
                                                    GitHubPullRequestService().mergePullRequest(token, owner, repo, pr.number, method)
                                                }.onSuccess {
                                                    ExecutorProvider.getInstance().runOnMain {
                                                        isBusy = false
                                                        Toast.makeText(appCtx, R.string.vcode_github_pr_merged_success, Toast.LENGTH_SHORT).show()
                                                        onRefreshList()
                                                        onDismiss()
                                                    }
                                                }.onFailure { err ->
                                                    ExecutorProvider.getInstance().runOnMain {
                                                        isBusy = false
                                                        Toast.makeText(appCtx, err.message.orEmpty(), Toast.LENGTH_LONG).show()
                                                    }
                                                }
                                            }
                                        }
                                        .show(fragmentManager, "UnifiedConfirmDialog")
                                }
                                .show(fragmentManager, "PrMergeSheet")
                        }
                    )
                }
            }

            // Sub-tabs
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(
                    R.string.vcode_github_pr_tab_conversation,
                    R.string.vcode_github_pr_tab_commits,
                    R.string.vcode_github_pr_tab_files
                ).forEachIndexed { idx, labelRes ->
                    val selected = detailTab == idx
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { detailTab = idx },
                        shape = RoundedCornerShape(8.dp),
                        color = if (selected) colors.primaryContainer else colors.bgCard,
                        border = BorderStroke(1.dp, if (selected) colors.accentPrimary.copy(alpha = 0.45f) else colors.divider),
                        shadowElevation = 0.dp
                    ) {
                        Text(
                            text = stringResource(labelRes),
                            style = typography.badge.copy(fontWeight = FontWeight.Medium),
                            color = if (selected) colors.onPrimaryContainer else colors.textSecondary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
            }

            when (detailTab) {
                0 -> {
                    LazyColumn(
                        modifier = Modifier.weight(1f, fill = false).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (checks.isNotEmpty()) {
                            item(key = "checks") {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = colors.bgCard,
                                    border = BorderStroke(1.dp, colors.divider),
                                    shadowElevation = 0.dp,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        checks.forEach { run ->
                                            val col = when (run.conclusion) {
                                                "success" -> colors.accentSuccess
                                                "failure" -> colors.accentError
                                                else -> colors.accentWarning
                                            }
                                            Text(
                                                text = "${run.name} • ${run.conclusion.ifBlank { run.status }}",
                                                style = typography.codeSmall,
                                                color = col,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        if (pr.body.isNotBlank()) {
                            item(key = "body") {
                                Text(text = pr.body, style = typography.description, color = colors.textPrimary)
                            }
                        }
                        items(comments, key = { it.id }) { comment ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = colors.bgCard,
                                border = BorderStroke(1.dp, colors.divider),
                                shadowElevation = 0.dp,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(text = comment.authorLogin, style = typography.badge.copy(fontWeight = FontWeight.SemiBold), color = colors.accentPrimary)
                                    Text(text = comment.body, style = typography.description, color = colors.textPrimary)
                                }
                            }
                        }
                    }
                    HorizontalDivider(thickness = 1.dp, color = colors.divider)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        VCodeTextField(
                            value = commentText,
                            onValueChange = { commentText = it },
                            placeholder = stringResource(R.string.vcode_github_comment_hint),
                            singleLine = true,
                            containerColor = colors.bgCard,
                            modifier = Modifier.weight(1f)
                        )
                        VCodePrimaryButton(
                            text = stringResource(R.string.vcode_github_comment_send),
                            enabled = !isBusy && commentText.isNotBlank(),
                            useTextButtonTypography = true,
                            onClick = {
                                val text = commentText.trim()
                                isBusy = true
                                val appCtx = context.applicationContext
                                ExecutorProvider.getInstance().runOnIo {
                                    runCatching {
                                        val token = GitCredentialStore().getToken(appCtx).orEmpty()
                                        GitHubPullRequestService().createComment(token, owner, repo, pr.number, text)
                                    }.onSuccess { added ->
                                        ExecutorProvider.getInstance().runOnMain {
                                            comments = comments + added
                                            commentText = ""
                                            isBusy = false
                                        }
                                    }.onFailure { err ->
                                        ExecutorProvider.getInstance().runOnMain {
                                            isBusy = false
                                            Toast.makeText(appCtx, err.message.orEmpty(), Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                            }
                        )
                    }
                }
                1 -> {
                    LazyColumn(
                        modifier = Modifier.weight(1f, fill = false).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(commits, key = { it.sha }) { c ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = colors.bgCard,
                                border = BorderStroke(1.dp, colors.divider),
                                shadowElevation = 0.dp,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text(text = c.shortSha, style = typography.codeBadge, color = colors.accentPrimary)
                                    Text(text = c.message.lineSequence().firstOrNull().orEmpty(), style = typography.rowTitle, color = colors.textPrimary, maxLines = 2)
                                    Text(text = c.authorName, style = typography.description, color = colors.textSecondary)
                                }
                            }
                        }
                    }
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier.weight(1f, fill = false).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(files, key = { it.filename }) { f ->
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        val patch = f.patch
                                        if (!patch.isNullOrBlank()) {
                                            context.startActivity(
                                                DiffViewerActivity.newRawDiffIntent(context, f.filename, "PR #${pr.number}", patch)
                                            )
                                        } else {
                                            Toast.makeText(context, R.string.vcode_github_no_patch_available, Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                shape = RoundedCornerShape(10.dp),
                                color = colors.bgCard,
                                border = BorderStroke(1.dp, colors.divider),
                                shadowElevation = 0.dp
                            ) {
                                Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = f.filename,
                                        style = typography.codeSmall,
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(text = "+${f.additions} ", style = typography.codeBadge, color = colors.accentSuccess)
                                    Text(text = "-${f.deletions}", style = typography.codeBadge, color = colors.accentError)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CreatePullRequestSheet(
    owner: String,
    repo: String,
    defaultHead: String,
    defaultBase: String,
    onCreated: (GitHubPullRequestItem) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var head by remember { mutableStateOf(defaultHead) }
    var base by remember { mutableStateOf(defaultBase) }
    var title by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    var isDraft by remember { mutableStateOf(false) }
    var isSubmitting by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = colors.bgSurface,
        tonalElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(text = stringResource(R.string.vcode_github_new_pr), style = typography.modalTitle, color = colors.textPrimary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                VCodeTextField(
                    value = head,
                    onValueChange = { head = it },
                    label = stringResource(R.string.vcode_github_pr_head_branch),
                    singleLine = true,
                    containerColor = colors.bgCard,
                    modifier = Modifier.weight(1f)
                )
                VCodeTextField(
                    value = base,
                    onValueChange = { base = it },
                    label = stringResource(R.string.vcode_github_pr_base_branch),
                    singleLine = true,
                    containerColor = colors.bgCard,
                    modifier = Modifier.weight(1f)
                )
            }
            VCodeTextField(
                value = title,
                onValueChange = { title = it },
                placeholder = stringResource(R.string.vcode_github_title_hint),
                singleLine = true,
                containerColor = colors.bgCard
            )
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.bgCard,
                border = BorderStroke(1.dp, colors.outline),
                shadowElevation = 0.dp,
                modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp)
            ) {
                Box(modifier = Modifier.padding(12.dp)) {
                    if (body.isEmpty()) {
                        Text(text = stringResource(R.string.vcode_github_body_hint), style = typography.description, color = colors.textHint)
                    }
                    BasicTextField(
                        value = body,
                        onValueChange = { body = it },
                        textStyle = typography.description.copy(color = colors.textPrimary),
                        cursorBrush = SolidColor(colors.accentPrimary),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp)
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(text = stringResource(R.string.vcode_github_state_draft), style = typography.rowTitle, color = colors.textPrimary, modifier = Modifier.weight(1f))
                Switch(checked = isDraft, onCheckedChange = { isDraft = it })
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                VCodeTextButton(text = stringResource(EditorUiR.string.vcode_action_cancel), onClick = onDismiss)
                Spacer(modifier = Modifier.width(8.dp))
                VCodePrimaryButton(
                    text = stringResource(R.string.vcode_github_create_btn),
                    enabled = !isSubmitting && title.isNotBlank() && head.isNotBlank() && base.isNotBlank(),
                    useTextButtonTypography = true,
                    onClick = {
                        isSubmitting = true
                        val appCtx = context.applicationContext
                        ExecutorProvider.getInstance().runOnIo {
                            runCatching {
                                val token = GitCredentialStore().getToken(appCtx).orEmpty()
                                GitHubPullRequestService().createPullRequest(token, owner, repo, title, body, head, base, isDraft)
                            }.onSuccess { created ->
                                ExecutorProvider.getInstance().runOnMain {
                                    isSubmitting = false
                                    onCreated(created)
                                }
                            }.onFailure { err ->
                                ExecutorProvider.getInstance().runOnMain {
                                    isSubmitting = false
                                    Toast.makeText(appCtx, err.message.orEmpty(), Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    }
                )
            }
        }
    }
}
