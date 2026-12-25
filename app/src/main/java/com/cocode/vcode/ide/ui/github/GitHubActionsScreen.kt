package com.cocode.vcode.ide.ui.github

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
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
import com.cocode.vcode.ide.git.github.GitHubActionsService
import com.cocode.vcode.ide.git.github.GitHubWorkflowItem
import com.cocode.vcode.ide.git.github.GitHubWorkflowJobItem
import com.cocode.vcode.ide.git.github.GitHubWorkflowRunItem
import com.cocode.vcode.ide.ui.settings.components.VCodeEmptyState
import com.cocode.vcode.ide.ui.settings.components.VCodeOutlinedButton
import com.cocode.vcode.ide.ui.settings.components.VCodePrimaryButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextField
import com.cocode.vcode.ide.ui.settings.components.VCodeTonalButton
import com.cocode.vcode.ide.utils.ExecutorProvider
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme

/**
 * GitHub Actions CI/CD runs list, manual workflow dispatch sheet, run detail with job steps,
 * and virtualized ANSI-stripped job log viewer.
 */
@Composable
fun GitHubActionsScreen(
    owner: String,
    repo: String,
    currentBranch: String
) {
    val context = LocalContext.current
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    var statusFilter by remember { mutableStateOf<String?>(null) }
    var runs by remember { mutableStateOf<List<GitHubWorkflowRunItem>>(emptyList()) }
    var nextPage by remember { mutableStateOf<Int?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var isLoadingMore by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var selectedRun by remember { mutableStateOf<GitHubWorkflowRunItem?>(null) }
    var showDispatchSheet by remember { mutableStateOf(false) }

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
                val res = GitHubActionsService().listWorkflowRuns(token, owner, repo, statusFilter, page)
                ExecutorProvider.getInstance().runOnMain {
                    runs = if (page == 1) res.items else runs + res.items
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

    LaunchedEffect(owner, repo, statusFilter) {
        loadPage(1)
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
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(
                    null to R.string.vcode_github_state_all,
                    "in_progress" to R.string.vcode_github_actions_filter_in_progress,
                    "failure" to R.string.vcode_github_actions_filter_failed,
                    "success" to R.string.vcode_github_actions_filter_success
                ).forEach { (value, labelRes) ->
                    val selected = statusFilter == value
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { statusFilter = value },
                        shape = RoundedCornerShape(8.dp),
                        color = if (selected) colors.primaryContainer else colors.bgCard,
                        border = BorderStroke(1.dp, if (selected) colors.accentPrimary.copy(alpha = 0.45f) else colors.divider),
                        shadowElevation = 0.dp
                    ) {
                        Text(
                            text = stringResource(labelRes),
                            style = typography.badge.copy(fontWeight = FontWeight.Medium),
                            color = if (selected) colors.onPrimaryContainer else colors.textSecondary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            VCodePrimaryButton(
                text = stringResource(R.string.vcode_github_actions_run_workflow),
                onClick = { showDispatchSheet = true },
                useTextButtonTypography = true
            )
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
            runs.isEmpty() -> {
                Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    VCodeEmptyState(
                        iconRes = EditorUiR.drawable.ic_clock_rotate,
                        title = stringResource(R.string.vcode_github_actions_empty)
                    )
                }
            }
            else -> {
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 16.dp)
                ) {
                    items(runs, key = { it.id }) { run ->
                        val badgeColor = when (run.conclusion.ifBlank { run.status }) {
                            "success" -> colors.accentSuccess
                            "failure", "timed_out" -> colors.accentError
                            "in_progress", "queued" -> colors.accentWarning
                            else -> colors.textHint
                        }
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { selectedRun = run },
                            shape = RoundedCornerShape(12.dp),
                            color = colors.bgCard,
                            border = BorderStroke(1.dp, colors.divider),
                            shadowElevation = 0.dp
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(badgeColor.copy(alpha = 0.14f))
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            text = run.conclusion.ifBlank { run.status },
                                            style = typography.badge.copy(fontWeight = FontWeight.SemiBold),
                                            color = badgeColor
                                        )
                                    }
                                    Text(text = "#${run.runNumber}", style = typography.codeBadge, color = colors.textHint)
                                    Spacer(modifier = Modifier.weight(1f))
                                    Text(text = run.headBranch, style = typography.codeSmall, color = colors.accentPrimary, maxLines = 1)
                                }
                                Text(
                                    text = run.displayTitle.ifBlank { run.name },
                                    style = typography.rowTitle.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.textPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${run.event} • ${run.actorLogin}",
                                    style = typography.description,
                                    color = colors.textSecondary,
                                    maxLines = 1
                                )
                            }
                        }
                    }

                    val next = nextPage
                    if (next != null) {
                        item(key = "load_more_runs") {
                            Box(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                                if (isLoadingMore) {
                                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = colors.accentPrimary)
                                } else {
                                    VCodeTonalButton(text = stringResource(R.string.vcode_github_load_more), onClick = { loadPage(next) }, useTextButtonTypography = true)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val activeRun = selectedRun
    if (activeRun != null) {
        WorkflowRunDetailSheet(
            run = activeRun,
            owner = owner,
            repo = repo,
            onRefresh = { loadPage(1) },
            onDismiss = { selectedRun = null }
        )
    }

    if (showDispatchSheet) {
        DispatchWorkflowSheet(
            owner = owner,
            repo = repo,
            defaultBranch = currentBranch,
            onDispatched = {
                showDispatchSheet = false
                loadPage(1)
            },
            onDismiss = { showDispatchSheet = false }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WorkflowRunDetailSheet(
    run: GitHubWorkflowRunItem,
    owner: String,
    repo: String,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var jobs by remember { mutableStateOf<List<GitHubWorkflowJobItem>>(emptyList()) }
    var activeLogJob by remember { mutableStateOf<GitHubWorkflowJobItem?>(null) }
    var isBusy by remember { mutableStateOf(false) }

    LaunchedEffect(run.id) {
        val appCtx = context.applicationContext
        ExecutorProvider.getInstance().runOnIo {
            val loaded = runCatching {
                val token = GitCredentialStore().getToken(appCtx).orEmpty()
                GitHubActionsService().listRunJobs(token, owner, repo, run.id)
            }.getOrDefault(emptyList())
            ExecutorProvider.getInstance().runOnMain { jobs = loaded }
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
                .heightIn(min = 260.dp, max = 600.dp)
                .padding(horizontal = 16.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "#${run.runNumber} ${run.displayTitle.ifBlank { run.name }}",
                    style = typography.dialogTitle,
                    color = colors.textPrimary,
                    maxLines = 2,
                    modifier = Modifier.weight(1f)
                )
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button) {
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(run.htmlUrl))) }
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

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                VCodeTonalButton(
                    text = stringResource(R.string.vcode_github_actions_rerun_all),
                    enabled = !isBusy,
                    useTextButtonTypography = true,
                    onClick = {
                        isBusy = true
                        val appCtx = context.applicationContext
                        ExecutorProvider.getInstance().runOnIo {
                            runCatching {
                                GitHubActionsService().rerunWorkflow(GitCredentialStore().getToken(appCtx).orEmpty(), owner, repo, run.id)
                            }.onSuccess {
                                ExecutorProvider.getInstance().runOnMain {
                                    isBusy = false
                                    Toast.makeText(appCtx, R.string.vcode_github_actions_rerun_queued, Toast.LENGTH_SHORT).show()
                                    onRefresh()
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
                if (run.conclusion == "failure") {
                    VCodeOutlinedButton(
                        text = stringResource(R.string.vcode_github_actions_rerun_failed),
                        enabled = !isBusy,
                        useTextButtonTypography = true,
                        onClick = {
                            isBusy = true
                            val appCtx = context.applicationContext
                            ExecutorProvider.getInstance().runOnIo {
                                runCatching {
                                    GitHubActionsService().rerunFailedJobs(GitCredentialStore().getToken(appCtx).orEmpty(), owner, repo, run.id)
                                }.onSuccess {
                                    ExecutorProvider.getInstance().runOnMain {
                                        isBusy = false
                                        Toast.makeText(appCtx, R.string.vcode_github_actions_rerun_queued, Toast.LENGTH_SHORT).show()
                                        onRefresh()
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
                if (run.status == "queued" || run.status == "in_progress") {
                    VCodeOutlinedButton(
                        text = stringResource(R.string.vcode_github_actions_cancel),
                        enabled = !isBusy,
                        useTextButtonTypography = true,
                        onClick = {
                            isBusy = true
                            val appCtx = context.applicationContext
                            ExecutorProvider.getInstance().runOnIo {
                                runCatching {
                                    GitHubActionsService().cancelWorkflowRun(GitCredentialStore().getToken(appCtx).orEmpty(), owner, repo, run.id)
                                }.onSuccess {
                                    ExecutorProvider.getInstance().runOnMain {
                                        isBusy = false
                                        Toast.makeText(appCtx, R.string.vcode_github_actions_cancelled, Toast.LENGTH_SHORT).show()
                                        onRefresh()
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

            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(jobs, key = { it.id }) { job ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.bgCard,
                        border = BorderStroke(1.dp, colors.divider),
                        shadowElevation = 0.dp,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(text = job.name, style = typography.rowTitle.copy(fontWeight = FontWeight.SemiBold), color = colors.textPrimary, modifier = Modifier.weight(1f))
                                VCodeTextButton(
                                    text = stringResource(R.string.vcode_github_actions_view_logs),
                                    onClick = { activeLogJob = job }
                                )
                            }
                            job.steps.forEach { step ->
                                val col = when (step.conclusion) {
                                    "success" -> colors.accentSuccess
                                    "failure" -> colors.accentError
                                    else -> colors.textSecondary
                                }
                                Text(
                                    text = "${step.number}. ${step.name} (${step.conclusion.ifBlank { step.status }})",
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
        }
    }

    val logJob = activeLogJob
    if (logJob != null) {
        JobLogViewerSheet(
            owner = owner,
            repo = repo,
            job = logJob,
            onDismiss = { activeLogJob = null }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun JobLogViewerSheet(
    owner: String,
    repo: String,
    job: GitHubWorkflowJobItem,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var logLines by remember { mutableStateOf<List<String>>(emptyList()) }
    var rawText by remember { mutableStateOf("") }
    var truncated by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(true) }

    LaunchedEffect(job.id) {
        val appCtx = context.applicationContext
        ExecutorProvider.getInstance().runOnIo {
            val res = runCatching {
                GitHubActionsService().fetchJobLog(GitCredentialStore().getToken(appCtx).orEmpty(), owner, repo, job.id)
            }.getOrNull()
            ExecutorProvider.getInstance().runOnMain {
                if (res != null) {
                    rawText = res.text
                    logLines = res.text.lines()
                    truncated = res.truncated
                }
                isLoading = false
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
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(text = job.name, style = typography.dialogTitle, color = colors.textPrimary, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                VCodeTextButton(
                    text = stringResource(EditorUiR.string.vcode_action_copy),
                    onClick = {
                        val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cb?.setPrimaryClip(ClipData.newPlainText("Job Logs", rawText))
                        Toast.makeText(context, R.string.vcode_copied, Toast.LENGTH_SHORT).show()
                    }
                )
            }
            if (truncated) {
                Text(text = stringResource(R.string.vcode_github_actions_logs_truncated), style = typography.description, color = colors.accentWarning)
            }
            if (isLoading) {
                Box(modifier = Modifier.fillMaxWidth().height(180.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp, color = colors.accentPrimary)
                }
            } else {
                Box(modifier = Modifier.weight(1f).fillMaxWidth().horizontalScroll(rememberScrollState())) {
                    LazyColumn(modifier = Modifier.width(maxOf(420.dp, 980.dp))) {
                        items(logLines.size) { idx ->
                            Text(
                                text = logLines[idx],
                                style = typography.codeSmall,
                                color = colors.textPrimary,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DispatchWorkflowSheet(
    owner: String,
    repo: String,
    defaultBranch: String,
    onDispatched: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var workflows by remember { mutableStateOf<List<GitHubWorkflowItem>>(emptyList()) }
    var selectedWorkflow by remember { mutableStateOf<GitHubWorkflowItem?>(null) }
    var ref by remember { mutableStateOf(defaultBranch) }
    var isBusy by remember { mutableStateOf(false) }

    LaunchedEffect(owner, repo) {
        val appCtx = context.applicationContext
        ExecutorProvider.getInstance().runOnIo {
            val loaded = runCatching {
                GitHubActionsService().listWorkflows(GitCredentialStore().getToken(appCtx).orEmpty(), owner, repo)
            }.getOrDefault(emptyList())
            ExecutorProvider.getInstance().runOnMain {
                workflows = loaded
                selectedWorkflow = loaded.firstOrNull()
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
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(text = stringResource(R.string.vcode_github_actions_run_workflow), style = typography.modalTitle, color = colors.textPrimary)
            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                workflows.forEach { wf ->
                    val selected = selectedWorkflow?.id == wf.id
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { selectedWorkflow = wf },
                        shape = RoundedCornerShape(8.dp),
                        color = if (selected) colors.primaryContainer else colors.bgCard,
                        border = BorderStroke(1.dp, if (selected) colors.accentPrimary else colors.divider),
                        shadowElevation = 0.dp
                    ) {
                        Text(
                            text = wf.name,
                            style = typography.badge,
                            color = if (selected) colors.onPrimaryContainer else colors.textSecondary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }
            }
            VCodeTextField(
                value = ref,
                onValueChange = { ref = it },
                placeholder = stringResource(R.string.vcode_github_releases_target_hint),
                singleLine = true,
                containerColor = colors.bgCard
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                VCodeTextButton(text = stringResource(EditorUiR.string.vcode_action_cancel), onClick = onDismiss)
                Spacer(modifier = Modifier.width(8.dp))
                VCodePrimaryButton(
                    text = stringResource(R.string.vcode_github_actions_run_workflow),
                    enabled = !isBusy && selectedWorkflow != null && ref.isNotBlank(),
                    useTextButtonTypography = true,
                    onClick = {
                        val wf = selectedWorkflow ?: return@VCodePrimaryButton
                        isBusy = true
                        val appCtx = context.applicationContext
                        ExecutorProvider.getInstance().runOnIo {
                            runCatching {
                                GitHubActionsService().dispatchWorkflow(GitCredentialStore().getToken(appCtx).orEmpty(), owner, repo, wf.id, ref)
                            }.onSuccess {
                                ExecutorProvider.getInstance().runOnMain {
                                    isBusy = false
                                    Toast.makeText(appCtx, R.string.vcode_github_actions_dispatched, Toast.LENGTH_SHORT).show()
                                    onDispatched()
                                }
                            }.onFailure { err ->
                                ExecutorProvider.getInstance().runOnMain {
                                    isBusy = false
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
