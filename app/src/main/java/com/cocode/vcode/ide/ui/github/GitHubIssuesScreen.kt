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
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.git.core.GitCredentialStore
import com.cocode.vcode.ide.git.github.GitHubCommentItem
import com.cocode.vcode.ide.git.github.GitHubIssueItem
import com.cocode.vcode.ide.git.github.GitHubIssueService
import com.cocode.vcode.ide.git.github.GitHubLabel
import com.cocode.vcode.ide.git.github.GitHubPullRequestService
import com.cocode.vcode.ide.ui.settings.components.VCodeEmptyState
import com.cocode.vcode.ide.ui.settings.components.VCodeOutlinedButton
import com.cocode.vcode.ide.ui.settings.components.VCodePrimaryButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextField
import com.cocode.vcode.ide.ui.settings.components.VCodeTonalButton
import com.cocode.vcode.ide.utils.ExecutorProvider
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme

/**
 * GitHub Issues list, label filtering, creation sheet, detail sheet with close/reopen
 * and comment composer, plus a compact `#issue` picker sheet for commit linking.
 */
@Composable
fun GitHubIssuesScreen(
    owner: String,
    repo: String
) {
    val context = LocalContext.current
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    var stateFilter by remember { mutableStateOf("open") }
    var selectedLabel by remember { mutableStateOf<String?>(null) }
    var labels by remember { mutableStateOf<List<GitHubLabel>>(emptyList()) }
    var searchQuery by remember { mutableStateOf("") }
    var issues by remember { mutableStateOf<List<GitHubIssueItem>>(emptyList()) }
    var nextPage by remember { mutableStateOf<Int?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var isLoadingMore by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var selectedIssue by remember { mutableStateOf<GitHubIssueItem?>(null) }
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
                val svc = GitHubIssueService()
                if (page == 1 && labels.isEmpty()) {
                    runCatching { svc.listLabels(token, owner, repo) }.onSuccess { loaded ->
                        ExecutorProvider.getInstance().runOnMain { labels = loaded }
                    }
                }
                val res = svc.listIssues(token, owner, repo, stateFilter, selectedLabel, page)
                ExecutorProvider.getInstance().runOnMain {
                    issues = if (page == 1) res.items else issues + res.items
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

    LaunchedEffect(owner, repo, stateFilter, selectedLabel) {
        loadPage(1)
    }

    val filtered = remember(issues, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) issues
        else issues.filter {
            it.title.lowercase().contains(q) ||
                it.authorLogin.lowercase().contains(q) ||
                it.number.toString().contains(q)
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
                text = stringResource(R.string.vcode_github_new_issue),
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
            labels.take(12).forEach { lbl ->
                val selected = selectedLabel == lbl.name
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { selectedLabel = if (selected) null else lbl.name },
                    shape = RoundedCornerShape(8.dp),
                    color = if (selected) colors.primaryContainer else colors.bgElevated,
                    border = BorderStroke(1.dp, if (selected) colors.accentPrimary else colors.divider),
                    shadowElevation = 0.dp
                ) {
                    Text(
                        text = lbl.name,
                        style = typography.badge,
                        color = if (selected) colors.onPrimaryContainer else colors.textSecondary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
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
                        iconRes = EditorUiR.drawable.ic_circle_check,
                        title = stringResource(R.string.vcode_github_issues_empty)
                    )
                }
            }
            else -> {
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 16.dp)
                ) {
                    items(filtered, key = { it.number }) { issue ->
                        IssueCard(issue = issue, onClick = { selectedIssue = issue })
                    }
                    val next = nextPage
                    if (next != null) {
                        item(key = "load_more_issues") {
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

    val issue = selectedIssue
    if (issue != null) {
        IssueDetailSheet(
            issue = issue,
            owner = owner,
            repo = repo,
            onStateChanged = {
                selectedIssue = it
                loadPage(1)
            },
            onDismiss = { selectedIssue = null }
        )
    }

    if (showCreateSheet) {
        CreateIssueSheet(
            owner = owner,
            repo = repo,
            availableLabels = labels,
            onCreated = { created ->
                showCreateSheet = false
                selectedIssue = created
                loadPage(1)
            },
            onDismiss = { showCreateSheet = false }
        )
    }
}

@Composable
private fun IssueCard(issue: GitHubIssueItem, onClick: () -> Unit) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val isOpen = issue.state == "open"
    val stateColor = if (isOpen) colors.accentSuccess else colors.accentError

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
                Text(text = "#${issue.number}", style = typography.codeBadge, color = colors.textHint)
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(stateColor.copy(alpha = 0.14f))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = stringResource(if (isOpen) R.string.vcode_github_state_open else R.string.vcode_github_state_closed),
                        style = typography.badge.copy(fontWeight = FontWeight.SemiBold),
                        color = stateColor
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                Text(text = issue.authorLogin, style = typography.description, color = colors.textSecondary, maxLines = 1)
            }
            Text(
                text = issue.title,
                style = typography.rowTitle.copy(fontWeight = FontWeight.SemiBold),
                color = colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (issue.labels.isNotEmpty()) {
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    issue.labels.forEach { lbl ->
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(colors.bgElevated)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(text = lbl.name, style = typography.badge, color = colors.textSecondary)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun IssueDetailSheet(
    issue: GitHubIssueItem,
    owner: String,
    repo: String,
    onStateChanged: (GitHubIssueItem) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var comments by remember { mutableStateOf<List<GitHubCommentItem>>(emptyList()) }
    var commentText by remember { mutableStateOf("") }
    var isBusy by remember { mutableStateOf(false) }

    LaunchedEffect(issue.number) {
        val appCtx = context.applicationContext
        ExecutorProvider.getInstance().runOnIo {
            val loaded = runCatching {
                val token = GitCredentialStore().getToken(appCtx).orEmpty()
                GitHubPullRequestService().listComments(token, owner, repo, issue.number).items
            }.getOrDefault(emptyList())
            ExecutorProvider.getInstance().runOnMain { comments = loaded }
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
                .heightIn(min = 280.dp, max = 600.dp)
                .padding(horizontal = 16.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "#${issue.number} ${issue.title}",
                    style = typography.dialogTitle,
                    color = colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button) {
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(issue.htmlUrl))) }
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

            VCodeOutlinedButton(
                text = stringResource(if (issue.state == "open") R.string.vcode_github_close_issue else R.string.vcode_github_reopen_issue),
                enabled = !isBusy,
                useTextButtonTypography = true,
                onClick = {
                    val nextState = if (issue.state == "open") "closed" else "open"
                    isBusy = true
                    val appCtx = context.applicationContext
                    ExecutorProvider.getInstance().runOnIo {
                        runCatching {
                            val token = GitCredentialStore().getToken(appCtx).orEmpty()
                            GitHubIssueService().updateIssueState(token, owner, repo, issue.number, nextState)
                        }.onSuccess { updated ->
                            ExecutorProvider.getInstance().runOnMain {
                                isBusy = false
                                onStateChanged(updated)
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

            LazyColumn(
                modifier = Modifier.weight(1f, fill = false).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (issue.body.isNotBlank()) {
                    item(key = "body") {
                        Text(text = issue.body, style = typography.description, color = colors.textPrimary)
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
                                GitHubPullRequestService().createComment(token, owner, repo, issue.number, text)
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
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CreateIssueSheet(
    owner: String,
    repo: String,
    availableLabels: List<GitHubLabel>,
    onCreated: (GitHubIssueItem) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var title by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    var chosenLabels by remember { mutableStateOf<Set<String>>(emptySet()) }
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
            Text(text = stringResource(R.string.vcode_github_new_issue), style = typography.modalTitle, color = colors.textPrimary)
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
            if (availableLabels.isNotEmpty()) {
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    availableLabels.take(16).forEach { lbl ->
                        val selected = chosenLabels.contains(lbl.name)
                        Surface(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    chosenLabels = if (selected) chosenLabels - lbl.name else chosenLabels + lbl.name
                                },
                            shape = RoundedCornerShape(8.dp),
                            color = if (selected) colors.primaryContainer else colors.bgElevated,
                            border = BorderStroke(1.dp, if (selected) colors.accentPrimary else colors.divider),
                            shadowElevation = 0.dp
                        ) {
                            Text(
                                text = lbl.name,
                                style = typography.badge,
                                color = if (selected) colors.onPrimaryContainer else colors.textSecondary,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                VCodeTextButton(text = stringResource(EditorUiR.string.vcode_action_cancel), onClick = onDismiss)
                Spacer(modifier = Modifier.width(8.dp))
                VCodePrimaryButton(
                    text = stringResource(R.string.vcode_github_create_btn),
                    enabled = !isSubmitting && title.isNotBlank(),
                    useTextButtonTypography = true,
                    onClick = {
                        isSubmitting = true
                        val appCtx = context.applicationContext
                        ExecutorProvider.getInstance().runOnIo {
                            runCatching {
                                val token = GitCredentialStore().getToken(appCtx).orEmpty()
                                GitHubIssueService().createIssue(token, owner, repo, title, body, chosenLabels.toList())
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

/**
 * Compact issue picker sheet used by the commit composer to insert `Fixes #<number>`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IssueLinkPickerSheet(
    owner: String,
    repo: String,
    onSelectIssue: (GitHubIssueItem) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var issues by remember { mutableStateOf<List<GitHubIssueItem>>(emptyList()) }
    var search by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(true) }

    LaunchedEffect(owner, repo) {
        val appCtx = context.applicationContext
        ExecutorProvider.getInstance().runOnIo {
            val loaded = runCatching {
                val token = GitCredentialStore().getToken(appCtx).orEmpty()
                GitHubIssueService().listIssues(token, owner, repo, state = "open", perPage = 40).items
            }.getOrDefault(emptyList())
            ExecutorProvider.getInstance().runOnMain {
                issues = loaded
                isLoading = false
            }
        }
    }

    val filtered = remember(issues, search) {
        val q = search.trim().lowercase()
        if (q.isEmpty()) issues
        else issues.filter { it.title.lowercase().contains(q) || it.number.toString().contains(q) }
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
                .heightIn(min = 220.dp, max = 460.dp)
                .padding(horizontal = 16.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(text = stringResource(R.string.vcode_github_issue_ref_title), style = typography.modalTitle, color = colors.textPrimary)
            VCodeTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = stringResource(R.string.vcode_github_search_repos_hint),
                singleLine = true,
                containerColor = colors.bgCard
            )
            when {
                isLoading -> {
                    Box(modifier = Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp, color = colors.accentPrimary)
                    }
                }
                filtered.isEmpty() -> {
                    VCodeEmptyState(
                        iconRes = EditorUiR.drawable.ic_circle_check,
                        title = stringResource(R.string.vcode_github_issues_empty)
                    )
                }
                else -> {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(filtered, key = { it.number }) { issue ->
                            IssueCard(issue = issue, onClick = {
                                onSelectIssue(issue)
                                onDismiss()
                            })
                        }
                    }
                }
            }
        }
    }
}
