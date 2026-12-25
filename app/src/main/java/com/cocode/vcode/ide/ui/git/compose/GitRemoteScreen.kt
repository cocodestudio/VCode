package com.cocode.vcode.ide.ui.git.compose

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.data.git.GitHubAuthSessionManager
import com.cocode.vcode.ide.data.repository.ProjectRepository
import com.cocode.vcode.ide.git.core.GitCredentialStore
import com.cocode.vcode.ide.git.core.GitRepository
import com.cocode.vcode.ide.git.github.GitHubApiClient
import com.cocode.vcode.ide.git.github.GitHubProfile
import com.cocode.vcode.ide.git.github.GitHubRepoService
import com.cocode.vcode.ide.git.model.RemoteItem
import com.cocode.vcode.ide.ui.dialogs.ConfirmDialogConfig
import com.cocode.vcode.ide.ui.dialogs.GitErrorDialog
import com.cocode.vcode.ide.ui.dialogs.UnifiedConfirmDialog
import com.cocode.vcode.ide.ui.git.GitActivity
import com.cocode.vcode.ide.ui.git.GitViewModel
import com.cocode.vcode.ide.ui.github.GitHubGistsSheet
import com.cocode.vcode.ide.ui.github.GitHubWorkspaceActivity
import com.cocode.vcode.ide.ui.settings.components.VCodeOutlinedButton
import com.cocode.vcode.ide.ui.settings.components.VCodePrimaryButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextField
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
import com.cocode.vcode.ide.ui.sheets.git.CreateGitHubRepoBottomSheet
import com.cocode.vcode.ide.ui.sheets.git.GitConflictBottomSheet
import com.cocode.vcode.ide.ui.sheets.git.GitFetchReviewBottomSheet
import com.cocode.vcode.ide.ui.sheets.git.GitHubLoginBottomSheet
import com.cocode.vcode.ide.utils.ExecutorProvider
import com.cocode.vcode.ide.utils.FileUtils
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.io.File
import com.cocode.vcode.ide.editor.ui.R as EditorUiR

private const val REMOTE_PREFS_NAME = "vcode_git_remote_credentials"
private val SectionCardShape = RoundedCornerShape(16.dp)
private val SelectorShape = RoundedCornerShape(12.dp)
private val TabletBreakpoint = 600.dp

private enum class RemoteStatusTone {
    IDLE, INFO, WARNING, ERROR
}

/**
 * Redesigned Remote screen keeping GitHub OAuth, custom HTTPS/SSH URLs unblocked,
 * debounced remote URL persistence, confirmed disconnect, and inline sync status.
 */
@Composable
fun GitRemoteScreen(
    viewModel: GitViewModel,
    projectPath: String,
    fragmentManager: FragmentManager,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val credentialStore = remember { GitCredentialStore() }
    val prefs = remember(context) {
        context.getSharedPreferences(REMOTE_PREFS_NAME, Context.MODE_PRIVATE)
    }

    val localBranches by viewModel.localBranches.observeAsComposeState(emptyList())
    val currentBranch by viewModel.currentBranch.observeAsComposeState("")
    val aheadBehind by viewModel.aheadBehind.observeAsComposeState(null)
    val remotes by viewModel.remotes.observeAsComposeState(emptyList())
    var selectedRemoteName by rememberSaveable { mutableStateOf("origin") }
    var pullWithRebase by rememberSaveable { mutableStateOf(false) }
    var pullWithAutostash by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(remotes) {
        if (remotes.isNotEmpty() && remotes.none { it.name == selectedRemoteName }) {
            selectedRemoteName = remotes.first().name
        }
    }

    var hasGitHubAuth by remember { mutableStateOf(credentialStore.hasCredentials(context)) }
    var githubUsername by remember {
        mutableStateOf(
            if (hasGitHubAuth) credentialStore.getUsername(context).orEmpty() else ""
        )
    }
    var githubProfile by remember { mutableStateOf<GitHubProfile?>(null) }
    var isRepoStarred by remember { mutableStateOf<Boolean?>(null) }
    var isRepoActionBusy by remember { mutableStateOf(false) }
    var showGistsSheet by remember { mutableStateOf(false) }

    val refreshAuthState: () -> Unit = {
        val authed = credentialStore.hasCredentials(context)
        hasGitHubAuth = authed
        githubUsername = if (authed) credentialStore.getUsername(context).orEmpty() else ""
        if (!authed) {
            githubProfile = null
            isRepoStarred = null
        }
    }

    LaunchedEffect(hasGitHubAuth) {
        if (!hasGitHubAuth) return@LaunchedEffect
        val appCtx = context.applicationContext
        ExecutorProvider.getInstance().runOnIo {
            runCatching {
                val token = credentialStore.getToken(appCtx).orEmpty()
                if (token.isNotBlank()) GitHubRepoService().fetchProfile(token) else null
            }.onSuccess { loaded ->
                if (loaded != null) {
                    GitHubAuthSessionManager.updateCachedProfile(loaded)
                    ExecutorProvider.getInstance().runOnMain { githubProfile = loaded }
                }
            }
        }
    }

    DisposableEffect(lifecycleOwner, context) {
        val authListener = object : GitHubAuthSessionManager.AuthCompletionListener {
            override fun onAuthCompleted(username: String, token: String) {
                viewModel.syncAuthorConfig()
                refreshAuthState()
                Toast.makeText(
                    context,
                    context.getString(R.string.vcode_signed_in_as, username),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    GitHubAuthSessionManager.addAuthCompletionListener(authListener)
                    GitHubAuthSessionManager.resumePendingAuthIfNeeded(context)
                    refreshAuthState()
                }
                Lifecycle.Event.ON_PAUSE -> {
                    GitHubAuthSessionManager.removeAuthCompletionListener(authListener)
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)
        onDispose {
            GitHubAuthSessionManager.removeAuthCompletionListener(authListener)
            lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
        }
    }

    val initialUrl = remember(projectPath) {
        val repoUrl = viewModel.repository?.remoteUrl.orEmpty()
        if (repoUrl.isNotEmpty()) {
            prefs.edit().putString("${projectPath}_url", repoUrl).apply()
            repoUrl
        } else {
            prefs.getString("${projectPath}_url", "").orEmpty()
        }
    }
    var remoteUrl by rememberSaveable { mutableStateOf(initialUrl) }
    var lastPersistedUrl by remember { mutableStateOf(initialUrl) }
    var urlError by remember { mutableStateOf<String?>(null) }

    val persistRemoteUrl: (String) -> Unit = { raw ->
        val trimmed = raw.trim()
        if (trimmed != lastPersistedUrl) {
            lastPersistedUrl = trimmed
            prefs.edit().putString("${projectPath}_url", trimmed).apply()
            viewModel.updateRemoteUrl(trimmed)
        }
    }

    // Debounce saves so typing a URL never fires an I/O write per keystroke.
    LaunchedEffect(remoteUrl) {
        delay(350L)
        persistRemoteUrl(remoteUrl)
    }

    var targetBranch by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(localBranches, currentBranch) {
        if (targetBranch.isBlank()) {
            val active = localBranches.firstOrNull { it.isActive }?.name
                ?: currentBranch.ifBlank { "" }
            if (active.isNotBlank()) {
                targetBranch = active
            }
        }
    }

    var isSyncing by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf(context.getString(R.string.vcode_ready_for_report)) }
    var statusTone by remember { mutableStateOf(RemoteStatusTone.IDLE) }
    var incomingReviewCount by remember { mutableStateOf(0) }

    val openGitHubLogin: () -> Unit = {
        GitHubLoginBottomSheet.show(fragmentManager) { isConnected, _ ->
            if (!isConnected) refreshAuthState()
        }
    }

    val confirmDisconnectGitHub: () -> Unit = {
        val config = ConfirmDialogConfig(
            "disconnect_github_confirm",
            context.getString(R.string.vcode_git_disconnect_github_title),
            context.getString(R.string.vcode_git_disconnect_github_desc),
            context.getString(R.string.vcode_git_disconnect_btn),
            context.getString(EditorUiR.string.vcode_action_cancel),
            true,
            R.drawable.ic_right_from_bracket
        )
        UnifiedConfirmDialog.newInstance(config)
            .setOnConfirmListener {
                val disconnected = GitHubAuthSessionManager.disconnect(context)
                if (disconnected) {
                    Toast.makeText(context, R.string.vcode_github_disconnected, Toast.LENGTH_SHORT).show()
                    refreshAuthState()
                } else {
                    Toast.makeText(context, R.string.vcode_github_disconnect_failed, Toast.LENGTH_SHORT).show()
                }
            }
            .show(fragmentManager, "UnifiedConfirmDialog")
    }

    lateinit var runRemoteOp: (String) -> Unit
    val showFetchReview: (String, String) -> Unit = { local, remote ->
        GitFetchReviewBottomSheet.show(
            fragmentManager,
            viewModel.repository,
            local,
            remote
        ) { runRemoteOp("pull") }
    }

    runRemoteOp = { operation ->
        val trimmedUrl = remoteUrl.trim()
        persistRemoteUrl(trimmedUrl)

        if (trimmedUrl.isEmpty()) {
            urlError = context.getString(R.string.vcode_git_remote_url_empty_error)
        } else if (targetBranch.isBlank()) {
            statusText = context.getString(R.string.vcode_git_branch_required_error)
            statusTone = RemoteStatusTone.ERROR
        } else if (operation == "pull" && viewModel.shouldPromptForAuthor()) {
            UnifiedInputPresets.showGitAuthorInfo(
                fragmentManager,
                context,
                "",
                "",
                context.getString(R.string.vcode_btn_save_and_continue)
            ) { name, email ->
                viewModel.saveLocalAuthor(name, email)
                runRemoteOp("pull")
            }
        } else {
            urlError = null
            val pat = runCatching {
                if (credentialStore.hasCredentials(context)) credentialStore.getToken(context).orEmpty()
                else ""
            }.getOrDefault("")
            val branch = targetBranch.trim()

            isSyncing = true
            statusText = context.getString(R.string.vcode_git_sync_running, operation)
            statusTone = RemoteStatusTone.INFO

            if (operation == "push") {
                viewModel.push(
                    trimmedUrl,
                    pat,
                    branch,
                    {
                        isSyncing = false
                        incomingReviewCount = 0
                        statusText = context.getString(R.string.vcode_git_push_success)
                        statusTone = RemoteStatusTone.INFO
                    },
                    { error ->
                        isSyncing = false
                        val msg = error.message ?: context.getString(R.string.vcode_git_unknown_error)
                        statusText = context.getString(R.string.vcode_git_operation_error_status, msg)
                        statusTone = RemoteStatusTone.ERROR
                        GitErrorDialog.showOperationalError(fragmentManager, context, operation, error) {
                            (context as? GitActivity)?.selectTab(0)
                        }
                    }
                )
            } else {
                ExecutorProvider.getInstance().runOnIo {
                    try {
                        if (operation == "pull") {
                            val summary = viewModel.pullSync(trimmedUrl, pat, branch)
                            ExecutorProvider.getInstance().runOnMain {
                                isSyncing = false
                                incomingReviewCount = 0
                                statusText = summary
                                statusTone = RemoteStatusTone.INFO
                                viewModel.refreshAll()
                            }
                        } else {
                            val fetchSummary = viewModel.repository.fetch(trimmedUrl, pat)
                            val cmp = viewModel.repository.getBranchComparison(branch, "origin/$branch")
                            ExecutorProvider.getInstance().runOnMain {
                                isSyncing = false
                                if (cmp != null) {
                                    viewModel.updateAheadBehind(cmp.aheadCount, cmp.behindCount)
                                    val syncLine = when {
                                        cmp.behindCount > 0 && cmp.aheadCount > 0 ->
                                            context.getString(R.string.vcode_sync_status_diverged, cmp.behindCount, cmp.aheadCount)
                                        cmp.behindCount > 0 ->
                                            context.getString(R.string.vcode_sync_behind_pull_needed, cmp.behindCount)
                                        cmp.aheadCount > 0 ->
                                            context.getString(R.string.vcode_sync_ahead_push_needed, cmp.aheadCount)
                                        else ->
                                            context.getString(R.string.vcode_sync_up_to_date)
                                    }
                                    statusText = "$fetchSummary\n$syncLine"
                                    incomingReviewCount = cmp.behindCount
                                    if (cmp.behindCount > 0) {
                                        showFetchReview(branch, "origin/$branch")
                                    }
                                } else {
                                    statusText = fetchSummary
                                    incomingReviewCount = 0
                                }
                                statusTone = RemoteStatusTone.INFO
                                viewModel.refreshAll()
                            }
                        }
                    } catch (e: GitRepository.GitConflictException) {
                        ExecutorProvider.getInstance().runOnMain {
                            isSyncing = false
                            statusText = context.getString(R.string.vcode_git_pull_conflicts_status)
                            statusTone = RemoteStatusTone.WARNING
                            GitConflictBottomSheet.show(
                                fragmentManager,
                                viewModel.repository,
                                e.conflictingFiles
                            ) {
                                statusText = context.getString(R.string.vcode_git_conflicts_resolved_status)
                                statusTone = RemoteStatusTone.INFO
                                viewModel.refreshAll()
                            }
                        }
                    } catch (e: Exception) {
                        val msg = e.message ?: context.getString(R.string.vcode_git_unknown_error)
                        ExecutorProvider.getInstance().runOnMain {
                            isSyncing = false
                            statusText = context.getString(R.string.vcode_git_operation_error_status, msg)
                            statusTone = RemoteStatusTone.ERROR
                            GitErrorDialog.showOperationalError(fragmentManager, context, operation, e) {
                                (context as? GitActivity)?.selectTab(0)
                            }
                        }
                    }
                }
            }
        }
    }

    val openCreateGitHubRepo: () -> Unit = {
        val suggestedName = suggestRepoName(projectPath)
        CreateGitHubRepoBottomSheet.show(fragmentManager, suggestedName) { repoName, desc, isPrivate ->
            val token = runCatching { credentialStore.getToken(context) }.getOrNull()
            if (token.isNullOrEmpty()) {
                openGitHubLogin()
            } else {
                isSyncing = true
                statusText = context.getString(R.string.vcode_git_creating_github_repo)
                statusTone = RemoteStatusTone.INFO
                ExecutorProvider.getInstance().runOnIo {
                    try {
                        val client = GitHubApiClient(token)
                        val result = client.createRepository(repoName, desc, isPrivate)
                        val cloneUrl = result.cloneUrl
                        ExecutorProvider.getInstance().runOnMain {
                            isSyncing = false
                            remoteUrl = cloneUrl
                            persistRemoteUrl(cloneUrl)
                            runRemoteOp("push")
                        }
                    } catch (e: Exception) {
                        val msg = e.message ?: context.getString(R.string.vcode_git_unknown_error)
                        ExecutorProvider.getInstance().runOnMain {
                            isSyncing = false
                            statusText = context.getString(R.string.vcode_git_create_repo_failed, msg)
                            statusTone = RemoteStatusTone.ERROR
                        }
                    }
                }
            }
        }
    }

    val openInBrowser: () -> Unit = {
        val trimmed = remoteUrl.trim()
        if (trimmed.isEmpty()) {
            Toast.makeText(context, R.string.vcode_no_remote_url_configured, Toast.LENGTH_SHORT).show()
        } else {
            val browserUrl = GitUiLogic.normalizeBrowserUrl(trimmed)
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(browserUrl)))
            }.onFailure {
                Toast.makeText(context, R.string.vcode_could_not_open_url, Toast.LENGTH_SHORT).show()
            }
        }
    }

    val pickTargetBranch: () -> Unit = {
        val names = localBranches.mapNotNull { it.name }
        if (names.isNotEmpty()) {
            UnifiedOptionsBottomSheet.showStringPicker(
                fragmentManager,
                "remote_target_branch_picker",
                context.getString(R.string.vcode_select_target_branch),
                names,
                targetBranch
            ) { selected ->
                targetBranch = selected
            }
        }
    }

    val canOpenBrowser = remember(remoteUrl) {
        GitUiLogic.isOpenableRemoteUrl(remoteUrl)
    }

    val githubSlug = remember(remoteUrl) { GitUiLogic.parseGitHubRepoSlug(remoteUrl) }

    LaunchedEffect(hasGitHubAuth, githubSlug) {
        if (!hasGitHubAuth || githubSlug == null) {
            isRepoStarred = null
            return@LaunchedEffect
        }
        val appCtx = context.applicationContext
        ExecutorProvider.getInstance().runOnIo {
            val starred = runCatching {
                val token = credentialStore.getToken(appCtx).orEmpty()
                if (token.isNotBlank()) {
                    GitHubRepoService().isRepositoryStarred(token, githubSlug.owner, githubSlug.repo)
                } else null
            }.getOrNull()
            ExecutorProvider.getInstance().runOnMain { isRepoStarred = starred }
        }
    }

    val accountAndConfig: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            GitHubAccountCard(
                isLinked = hasGitHubAuth,
                username = githubUsername,
                profile = githubProfile,
                githubSlug = githubSlug,
                isStarred = isRepoStarred,
                repoActionBusy = isRepoActionBusy,
                enabled = !isSyncing,
                onLinkClick = openGitHubLogin,
                onDisconnectClick = confirmDisconnectGitHub,
                onOpenGists = { showGistsSheet = true },
                onCopyHttps = {
                    if (githubSlug != null) {
                        val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cb?.setPrimaryClip(ClipData.newPlainText("HTTPS URL", "https://github.com/${githubSlug.owner}/${githubSlug.repo}.git"))
                        Toast.makeText(context, R.string.vcode_github_url_copied, Toast.LENGTH_SHORT).show()
                    }
                },
                onCopySsh = {
                    if (githubSlug != null) {
                        val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cb?.setPrimaryClip(ClipData.newPlainText("SSH URL", "git@github.com:${githubSlug.owner}/${githubSlug.repo}.git"))
                        Toast.makeText(context, R.string.vcode_github_url_copied, Toast.LENGTH_SHORT).show()
                    }
                },
                onOpenCollaboration = {
                    if (githubSlug != null) {
                        context.startActivity(
                            GitHubWorkspaceActivity.newIntent(
                                context = context,
                                projectPath = projectPath,
                                owner = githubSlug.owner,
                                repo = githubSlug.repo,
                                remoteName = selectedRemoteName,
                                currentBranch = targetBranch.ifBlank { currentBranch.ifBlank { "main" } }
                            )
                        )
                    }
                },
                onToggleStar = {
                    if (githubSlug != null && !isRepoActionBusy) {
                        val targetStar = !(isRepoStarred ?: false)
                        isRepoActionBusy = true
                        val appCtx = context.applicationContext
                        ExecutorProvider.getInstance().runOnIo {
                            runCatching {
                                val token = credentialStore.getToken(appCtx).orEmpty()
                                GitHubRepoService().setRepositoryStarred(token, githubSlug.owner, githubSlug.repo, targetStar)
                            }.onSuccess {
                                ExecutorProvider.getInstance().runOnMain {
                                    isRepoStarred = targetStar
                                    isRepoActionBusy = false
                                }
                            }.onFailure { err ->
                                ExecutorProvider.getInstance().runOnMain {
                                    isRepoActionBusy = false
                                    Toast.makeText(appCtx, err.message.orEmpty(), Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                },
                onForkRepo = {
                    if (githubSlug != null && !isRepoActionBusy) {
                        val confirm = ConfirmDialogConfig(
                            "fork_github_repo_confirm",
                            context.getString(R.string.vcode_github_fork_confirm_title),
                            context.getString(R.string.vcode_github_fork_confirm_desc, "${githubSlug.owner}/${githubSlug.repo}"),
                            context.getString(R.string.vcode_github_fork),
                            context.getString(EditorUiR.string.vcode_action_cancel),
                            false,
                            R.drawable.ic_code_branch
                        )
                        UnifiedConfirmDialog.newInstance(confirm)
                            .setOnConfirmListener {
                                isRepoActionBusy = true
                                val appCtx = context.applicationContext
                                ExecutorProvider.getInstance().runOnIo {
                                    runCatching {
                                        val token = credentialStore.getToken(appCtx).orEmpty()
                                        GitHubRepoService().forkRepository(token, githubSlug.owner, githubSlug.repo)
                                    }.onSuccess { forked ->
                                        ExecutorProvider.getInstance().runOnMain {
                                            isRepoActionBusy = false
                                            Toast.makeText(
                                                appCtx,
                                                appCtx.getString(R.string.vcode_github_forked_success, forked.fullName),
                                                Toast.LENGTH_LONG
                                            ).show()
                                        }
                                    }.onFailure { err ->
                                        ExecutorProvider.getInstance().runOnMain {
                                            isRepoActionBusy = false
                                            Toast.makeText(appCtx, err.message.orEmpty(), Toast.LENGTH_LONG).show()
                                        }
                                    }
                                }
                            }
                            .show(fragmentManager, "UnifiedConfirmDialog")
                    }
                }
            )
            RemotesCrudCard(
                remotes = remotes,
                selectedRemoteName = selectedRemoteName,
                onSelectRemote = { remote ->
                    selectedRemoteName = remote.name
                    remoteUrl = remote.fetchUrl
                    lastPersistedUrl = remote.fetchUrl
                },
                onAddRemote = {
                    val addCfg = InputSheetConfig(
                        requestKey = "add_remote",
                        title = context.getString(R.string.vcode_git_remote_add),
                        fields = listOf(
                            InputFieldSpec(
                                key = "name",
                                label = context.getString(R.string.vcode_git_remotes_section_title),
                                hint = context.getString(R.string.vcode_git_remote_name_hint),
                                validator = ValidationRule.nonEmpty(R.string.vcode_name_required)
                            ),
                            InputFieldSpec(
                                key = "url",
                                label = context.getString(R.string.vcode_remote_url_label),
                                hint = context.getString(R.string.vcode_git_remote_url_hint),
                                validator = ValidationRule.nonEmpty(R.string.vcode_url_cannot_be_empty)
                            )
                        ),
                        positiveLabel = context.getString(R.string.vcode_git_remote_add)
                    )
                    UnifiedInputBottomSheet.newInstance(addCfg)
                        .setOnSubmitListener { values ->
                            val cleanName = values["name"].orEmpty().trim()
                            val cleanUrl = values["url"].orEmpty().trim()
                            if (cleanName.isNotEmpty() && cleanUrl.isNotEmpty()) {
                                viewModel.addRemote(cleanName, cleanUrl)
                                selectedRemoteName = cleanName
                                remoteUrl = cleanUrl
                                lastPersistedUrl = cleanUrl
                            }
                        }
                        .show(fragmentManager, "AddRemoteSheet")
                },
                onRemoteOverflow = { remote ->
                    val items = listOf(
                        ActionItem("edit_url", context.getString(R.string.vcode_git_remote_edit), null, EditorUiR.drawable.ic_pen, IconTintMode.DEFAULT),
                        ActionItem("rename", context.getString(R.string.vcode_git_remote_rename), null, EditorUiR.drawable.ic_pen, IconTintMode.DEFAULT),
                        ActionItem("remove", context.getString(R.string.vcode_git_remote_remove), null, R.drawable.ic_trash, IconTintMode.ERROR, true)
                    )
                    val cfg = OptionsSheetConfig("remote_options", remote.name, null, OptionsLayoutStyle.LIST, items)
                    UnifiedOptionsBottomSheet.newInstance(cfg)
                        .setOnOptionSelectedListener { id ->
                            when (id) {
                                "edit_url" -> {
                                    val urlCfg = InputSheetConfig(
                                        requestKey = "edit_remote_url",
                                        title = context.getString(R.string.vcode_git_remote_edit),
                                        fields = listOf(
                                            InputFieldSpec(
                                                key = "url",
                                                label = context.getString(R.string.vcode_remote_url_label),
                                                hint = context.getString(R.string.vcode_git_remote_url_hint),
                                                initialValue = remote.fetchUrl,
                                                validator = ValidationRule.nonEmpty(R.string.vcode_url_cannot_be_empty)
                                            )
                                        ),
                                        positiveLabel = context.getString(R.string.vcode_btn_save_and_continue)
                                    )
                                    UnifiedInputBottomSheet.newInstance(urlCfg)
                                        .setOnSubmitListener { values ->
                                            val clean = values["url"].orEmpty().trim()
                                            if (clean.isNotEmpty()) {
                                                viewModel.setRemoteUrl(remote.name, clean)
                                                if (remote.name == selectedRemoteName) {
                                                    remoteUrl = clean
                                                    lastPersistedUrl = clean
                                                }
                                            }
                                        }
                                        .show(fragmentManager, "EditRemoteUrlSheet")
                                }
                                "rename" -> {
                                    val renameCfg = InputSheetConfig(
                                        requestKey = "rename_remote",
                                        title = context.getString(R.string.vcode_git_remote_rename),
                                        fields = listOf(
                                            InputFieldSpec(
                                                key = "name",
                                                label = context.getString(R.string.vcode_git_remotes_section_title),
                                                hint = context.getString(R.string.vcode_git_remote_name_hint),
                                                initialValue = remote.name,
                                                validator = ValidationRule.nonEmpty(R.string.vcode_name_required)
                                            )
                                        ),
                                        positiveLabel = context.getString(R.string.vcode_btn_save_and_continue)
                                    )
                                    UnifiedInputBottomSheet.newInstance(renameCfg)
                                        .setOnSubmitListener { values ->
                                            val clean = values["name"].orEmpty().trim()
                                            if (clean.isNotEmpty() && clean != remote.name) {
                                                viewModel.renameRemote(remote.name, clean)
                                                if (selectedRemoteName == remote.name) selectedRemoteName = clean
                                            }
                                        }
                                        .show(fragmentManager, "RenameRemoteSheet")
                                }
                                "remove" -> {
                                    val confirm = ConfirmDialogConfig(
                                        "remove_remote_confirm",
                                        context.getString(R.string.vcode_git_remote_remove),
                                        context.getString(R.string.vcode_git_remote_remove_confirm_desc, remote.name),
                                        context.getString(R.string.vcode_git_remote_remove),
                                        context.getString(EditorUiR.string.vcode_action_cancel),
                                        true,
                                        R.drawable.ic_trash
                                    )
                                    UnifiedConfirmDialog.newInstance(confirm)
                                        .setOnConfirmListener { viewModel.removeRemote(remote.name) }
                                        .show(fragmentManager, "UnifiedConfirmDialog")
                                }
                            }
                        }
                        .show(fragmentManager, "RemoteOptionsSheet")
                }
            )
            RemoteConfigCard(
                remoteUrl = remoteUrl,
                onUrlChange = { updated ->
                    remoteUrl = updated
                    if (urlError != null && updated.isNotBlank()) urlError = null
                },
                onCommitUrl = { persistRemoteUrl(remoteUrl) },
                urlError = urlError,
                canOpenBrowser = canOpenBrowser,
                onOpenBrowser = openInBrowser,
                showCreateOnGitHub = hasGitHubAuth && remoteUrl.isBlank(),
                onCreateOnGitHub = openCreateGitHubRepo,
                targetBranch = targetBranch,
                onPickBranch = pickTargetBranch,
                enabled = !isSyncing
            )
        }
    }

    val syncAndStatus: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SyncActionsCard(
                enabled = !isSyncing,
                aheadBehind = aheadBehind,
                pullWithRebase = pullWithRebase,
                onToggleRebase = { pullWithRebase = !pullWithRebase },
                pullWithAutostash = pullWithAutostash,
                onToggleAutostash = { pullWithAutostash = !pullWithAutostash },
                onFetch = { runRemoteOp("fetch") },
                onFetchAll = {
                    val pat = runCatching { if (credentialStore.hasCredentials(context)) credentialStore.getToken(context) else null }.getOrNull()
                    val user = runCatching { if (credentialStore.hasCredentials(context)) credentialStore.getUsername(context) else null }.getOrNull()
                    isSyncing = true
                    viewModel.fetchAll(pat, user) { summary ->
                        isSyncing = false
                        statusText = summary
                        statusTone = RemoteStatusTone.INFO
                    }
                },
                onPull = {
                    if (remotes.isNotEmpty()) {
                        val pat = runCatching { if (credentialStore.hasCredentials(context)) credentialStore.getToken(context) else null }.getOrNull()
                        val user = runCatching { if (credentialStore.hasCredentials(context)) credentialStore.getUsername(context) else null }.getOrNull()
                        val branch = targetBranch.ifBlank { currentBranch.ifBlank { "main" } }
                        isSyncing = true
                        statusText = context.getString(R.string.vcode_git_sync_running, "pull")
                        statusTone = RemoteStatusTone.INFO
                        ExecutorProvider.getInstance().runOnIo {
                            try {
                                val summary = viewModel.pullFromRemoteSync(selectedRemoteName, pat, user, branch, pullWithRebase, pullWithAutostash)
                                ExecutorProvider.getInstance().runOnMain {
                                    isSyncing = false
                                    statusText = summary
                                    statusTone = RemoteStatusTone.INFO
                                    viewModel.refreshAll()
                                }
                            } catch (e: Exception) {
                                val msg = e.message ?: context.getString(R.string.vcode_git_unknown_error)
                                ExecutorProvider.getInstance().runOnMain {
                                    isSyncing = false
                                    statusText = context.getString(R.string.vcode_git_operation_error_status, msg)
                                    statusTone = RemoteStatusTone.ERROR
                                }
                            }
                        }
                    } else {
                        runRemoteOp("pull")
                    }
                },
                onPush = { runRemoteOp("push") },
                onSync = {
                    val pat = runCatching { if (credentialStore.hasCredentials(context)) credentialStore.getToken(context) else null }.getOrNull()
                    val user = runCatching { if (credentialStore.hasCredentials(context)) credentialStore.getUsername(context) else null }.getOrNull()
                    val branch = targetBranch.ifBlank { currentBranch.ifBlank { "main" } }
                    isSyncing = true
                    statusText = context.getString(R.string.vcode_git_sync_running, "sync")
                    statusTone = RemoteStatusTone.INFO
                    ExecutorProvider.getInstance().runOnIo {
                        try {
                            val summary = viewModel.syncWithRemoteSync(selectedRemoteName, pat, user, branch, pullWithRebase, pullWithAutostash)
                            ExecutorProvider.getInstance().runOnMain {
                                isSyncing = false
                                statusText = summary
                                statusTone = RemoteStatusTone.INFO
                                viewModel.refreshAll()
                            }
                        } catch (e: Exception) {
                            val msg = e.message ?: context.getString(R.string.vcode_git_unknown_error)
                            ExecutorProvider.getInstance().runOnMain {
                                isSyncing = false
                                statusText = context.getString(R.string.vcode_git_operation_error_status, msg)
                                statusTone = RemoteStatusTone.ERROR
                            }
                        }
                    }
                },
                onForcePushLease = {
                    val branch = targetBranch.ifBlank { currentBranch.ifBlank { "main" } }
                    val confirm = ConfirmDialogConfig(
                        "force_push_lease_confirm",
                        context.getString(R.string.vcode_git_remote_force_push_lease),
                        context.getString(R.string.vcode_git_remote_force_push_confirm_desc, branch, selectedRemoteName),
                        context.getString(R.string.vcode_git_remote_force_push_lease),
                        context.getString(EditorUiR.string.vcode_action_cancel),
                        true,
                        EditorUiR.drawable.ic_triangle_exclamation
                    )
                    UnifiedConfirmDialog.newInstance(confirm)
                        .setOnConfirmListener {
                            val pat = runCatching { if (credentialStore.hasCredentials(context)) credentialStore.getToken(context) else null }.getOrNull()
                            val user = runCatching { if (credentialStore.hasCredentials(context)) credentialStore.getUsername(context) else null }.getOrNull()
                            isSyncing = true
                            viewModel.pushToRemote(
                                selectedRemoteName, pat, user, branch, true,
                                { summary ->
                                    isSyncing = false
                                    statusText = summary
                                    statusTone = RemoteStatusTone.INFO
                                },
                                { error ->
                                    isSyncing = false
                                    val msg = error.message ?: context.getString(R.string.vcode_git_unknown_error)
                                    statusText = context.getString(R.string.vcode_git_operation_error_status, msg)
                                    statusTone = RemoteStatusTone.ERROR
                                }
                            )
                        }
                        .show(fragmentManager, "UnifiedConfirmDialog")
                },
                onReview = {
                    val branch = targetBranch.ifBlank { currentBranch.ifBlank { "main" } }
                    showFetchReview(branch, "$selectedRemoteName/$branch")
                }
            )
            SyncStatusCard(
                isSyncing = isSyncing,
                statusText = statusText,
                statusTone = statusTone,
                aheadBehind = aheadBehind,
                incomingReviewCount = incomingReviewCount,
                onReviewIncoming = {
                    val branch = targetBranch.ifBlank { currentBranch.ifBlank { "main" } }
                    showFetchReview(branch, "origin/$branch")
                }
            )
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(VCodeTheme.colors.bgDeep)
    ) {
        val isTwoPane = maxWidth >= TabletBreakpoint
        if (isTwoPane) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Box(modifier = Modifier.weight(1f)) { accountAndConfig() }
                Box(modifier = Modifier.weight(1f)) { syncAndStatus() }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                accountAndConfig()
                syncAndStatus()
            }
        }
    }

    if (showGistsSheet) {
        GitHubGistsSheet(
            projectPath = projectPath,
            onDismiss = { showGistsSheet = false }
        )
    }
}

@Composable
private fun GitHubAccountCard(
    isLinked: Boolean,
    username: String,
    profile: GitHubProfile?,
    githubSlug: GitHubRepoSlug?,
    isStarred: Boolean?,
    repoActionBusy: Boolean,
    enabled: Boolean,
    onLinkClick: () -> Unit,
    onDisconnectClick: () -> Unit,
    onOpenGists: () -> Unit,
    onCopyHttps: () -> Unit,
    onCopySsh: () -> Unit,
    onOpenCollaboration: () -> Unit,
    onToggleStar: () -> Unit,
    onForkRepo: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val displayName = profile?.login?.ifBlank { username } ?: username

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = SectionCardShape,
        color = colors.bgCard,
        border = BorderStroke(1.dp, colors.divider),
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
                if (isLinked && displayName.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(colors.primaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = displayName.first().uppercaseChar().toString(),
                            style = typography.button.copy(fontWeight = FontWeight.Bold),
                            color = colors.onPrimaryContainer
                        )
                    }
                } else {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_github),
                        contentDescription = null,
                        tint = colors.textPrimary,
                        modifier = Modifier.size(28.dp)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isLinked && displayName.isNotBlank()) "@$displayName"
                        else stringResource(R.string.vcode_github_account),
                        style = typography.rowTitle.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = when {
                            isLinked && profile != null -> stringResource(
                                R.string.vcode_github_repo_counts,
                                profile.publicRepos,
                                profile.totalPrivateRepos
                            )
                            isLinked -> stringResource(R.string.vcode_git_connected_badge)
                            else -> stringResource(R.string.vcode_git_not_connected)
                        },
                        style = typography.description,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                if (isLinked) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .clickable(enabled = enabled, role = Role.Button, onClick = onDisconnectClick),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_right_from_bracket),
                            contentDescription = stringResource(R.string.vcode_git_disconnect_account),
                            tint = colors.textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                } else {
                    VCodeTonalButton(
                        text = stringResource(R.string.vcode_git_link_github_cta),
                        onClick = onLinkClick,
                        enabled = enabled,
                        useTextButtonTypography = true
                    )
                }
            }

            if (isLinked && profile != null && (profile.scopes.isNotEmpty() || (profile.rateLimitRemaining != null && profile.rateLimitLimit != null))) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    profile.scopes.take(3).forEach { scope ->
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(colors.bgElevated)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = scope,
                                style = typography.codeBadge,
                                color = colors.textSecondary,
                                maxLines = 1
                            )
                        }
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    if (profile.rateLimitRemaining != null && profile.rateLimitLimit != null) {
                        Text(
                            text = stringResource(
                                R.string.vcode_github_rate_limit,
                                profile.rateLimitRemaining,
                                profile.rateLimitLimit
                            ),
                            style = typography.codeSmall,
                            color = colors.textHint,
                            maxLines = 1
                        )
                    }
                }
            }

            if (githubSlug != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    GitHeaderTextAction(
                        text = stringResource(R.string.vcode_github_copy_https),
                        onClick = onCopyHttps,
                        contentColor = colors.textSecondary
                    )
                    GitHeaderTextAction(
                        text = stringResource(R.string.vcode_github_copy_ssh),
                        onClick = onCopySsh,
                        contentColor = colors.textSecondary
                    )
                    if (isLinked) {
                        Spacer(modifier = Modifier.weight(1f))
                        GitHeaderTextAction(
                            text = stringResource(
                                if (isStarred == true) R.string.vcode_github_unstar
                                else R.string.vcode_github_star
                            ),
                            onClick = { if (!repoActionBusy) onToggleStar() },
                            contentColor = colors.accentWarning
                        )
                        GitHeaderTextAction(
                            text = stringResource(R.string.vcode_github_fork),
                            onClick = { if (!repoActionBusy) onForkRepo() },
                            contentColor = colors.accentPrimary
                        )
                    }
                }
                if (isLinked) {
                    VCodeTonalButton(
                        text = stringResource(R.string.vcode_github_hub_btn),
                        onClick = onOpenCollaboration,
                        enabled = enabled,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            if (isLinked) {
                VCodeOutlinedButton(
                    text = stringResource(R.string.vcode_github_gists_btn),
                    onClick = onOpenGists,
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun RemoteConfigCard(
    remoteUrl: String,
    onUrlChange: (String) -> Unit,
    onCommitUrl: () -> Unit,
    urlError: String?,
    canOpenBrowser: Boolean,
    onOpenBrowser: () -> Unit,
    showCreateOnGitHub: Boolean,
    onCreateOnGitHub: () -> Unit,
    targetBranch: String,
    onPickBranch: () -> Unit,
    enabled: Boolean
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = SectionCardShape,
        color = colors.bgCard,
        border = BorderStroke(1.dp, colors.divider),
        tonalElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Text(
                text = stringResource(R.string.vcode_git_remote_config_label),
                style = typography.sectionHeader,
                color = colors.textSecondary
            )
            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = stringResource(R.string.vcode_remote_url_label),
                style = typography.fieldLabel,
                color = colors.textSecondary
            )
            Spacer(modifier = Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top
            ) {
                VCodeTextField(
                    value = remoteUrl,
                    onValueChange = { if (enabled) onUrlChange(it) },
                    placeholder = stringResource(R.string.vcode_remote_url_hint),
                    errorText = urlError,
                    monospace = true,
                    singleLine = true,
                    containerColor = colors.bgElevated,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(onDone = { onCommitUrl() }),
                    fieldModifier = Modifier.onFocusChanged { if (!it.isFocused) onCommitUrl() },
                    modifier = Modifier.weight(1f)
                )
                if (canOpenBrowser) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button, onClick = onOpenBrowser),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(id = EditorUiR.drawable.ic_globe),
                            contentDescription = stringResource(R.string.vcode_git_open_in_browser),
                            tint = colors.accentPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            if (showCreateOnGitHub) {
                Spacer(modifier = Modifier.height(12.dp))
                VCodeTonalButton(
                    text = stringResource(R.string.vcode_create_github_repo),
                    onClick = onCreateOnGitHub,
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = stringResource(R.string.vcode_target_branch_label),
                style = typography.fieldLabel,
                color = colors.textSecondary
            )
            Spacer(modifier = Modifier.height(6.dp))

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .clip(SelectorShape)
                    .clickable(enabled = enabled, role = Role.Button, onClick = onPickBranch),
                shape = SelectorShape,
                color = colors.bgElevated,
                border = BorderStroke(1.dp, colors.outline),
                tonalElevation = 0.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_code_branch),
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = targetBranch.ifBlank {
                            stringResource(R.string.vcode_select_target_branch_hint)
                        },
                        style = typography.code,
                        color = if (targetBranch.isNotBlank()) colors.textPrimary else colors.textHint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        painter = painterResource(id = EditorUiR.drawable.ic_chevron_down),
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun RemotesCrudCard(
    remotes: List<RemoteItem>,
    selectedRemoteName: String,
    onSelectRemote: (RemoteItem) -> Unit,
    onAddRemote: () -> Unit,
    onRemoteOverflow: (RemoteItem) -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = SectionCardShape,
        color = colors.bgCard,
        border = BorderStroke(1.dp, colors.divider),
        tonalElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.vcode_git_remotes_section_title),
                    style = typography.sectionHeader,
                    color = colors.textSecondary,
                    modifier = Modifier.weight(1f)
                )
                GitHeaderTextAction(
                    text = stringResource(R.string.vcode_git_remote_add),
                    onClick = onAddRemote,
                    contentColor = colors.accentPrimary
                )
            }

            remotes.forEach { remote ->
                val isSelected = remote.name == selectedRemoteName
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(SelectorShape)
                        .clickable { onSelectRemote(remote) },
                    shape = SelectorShape,
                    color = if (isSelected) colors.primaryContainer.copy(alpha = 0.3f) else colors.bgElevated,
                    border = BorderStroke(1.dp, if (isSelected) colors.accentPrimary.copy(alpha = 0.5f) else colors.divider),
                    tonalElevation = 0.dp
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = remote.name,
                                style = typography.rowTitle.copy(fontWeight = FontWeight.SemiBold),
                                color = if (isSelected) colors.accentPrimary else colors.textPrimary,
                                maxLines = 1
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
                                .size(36.dp)
                                .clip(CircleShape)
                                .clickable(role = Role.Button) { onRemoteOverflow(remote) },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                painter = painterResource(id = EditorUiR.drawable.ic_ellipsis_vertical),
                                contentDescription = stringResource(R.string.vcode_git_more_options),
                                tint = colors.textSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SyncActionsCard(
    enabled: Boolean,
    aheadBehind: GitViewModel.AheadBehindInfo?,
    pullWithRebase: Boolean,
    onToggleRebase: () -> Unit,
    pullWithAutostash: Boolean,
    onToggleAutostash: () -> Unit,
    onFetch: () -> Unit,
    onFetchAll: () -> Unit,
    onPull: () -> Unit,
    onPush: () -> Unit,
    onSync: () -> Unit,
    onForcePushLease: () -> Unit,
    onReview: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = SectionCardShape,
        color = colors.bgCard,
        border = BorderStroke(1.dp, colors.divider),
        tonalElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.vcode_git_sync_actions_label),
                    style = typography.sectionHeader,
                    color = colors.textSecondary,
                    modifier = Modifier.weight(1f)
                )
                if (aheadBehind != null) {
                    GitAheadBehindPill(ahead = aheadBehind.ahead, behind = aheadBehind.behind)
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            VCodePrimaryButton(
                text = stringResource(R.string.vcode_git_remote_sync),
                onClick = onSync,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                VCodeTonalButton(
                    text = stringResource(R.string.vcode_action_fetch),
                    onClick = onFetch,
                    enabled = enabled,
                    modifier = Modifier.weight(1f)
                )
                VCodeOutlinedButton(
                    text = stringResource(R.string.vcode_action_pull),
                    onClick = onPull,
                    enabled = enabled,
                    modifier = Modifier.weight(1f)
                )
                VCodeTonalButton(
                    text = stringResource(R.string.vcode_action_push),
                    onClick = onPush,
                    enabled = enabled,
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = enabled, role = Role.Checkbox, onClick = onToggleRebase),
                    shape = RoundedCornerShape(8.dp),
                    color = if (pullWithRebase) colors.primaryContainer.copy(alpha = 0.65f) else colors.bgElevated,
                    border = BorderStroke(1.dp, if (pullWithRebase) colors.accentPrimary else colors.divider),
                    tonalElevation = 0.dp
                ) {
                    Text(
                        text = stringResource(R.string.vcode_git_remote_pull_rebase),
                        style = typography.badge.copy(fontWeight = FontWeight.Medium),
                        color = if (pullWithRebase) colors.accentPrimary else colors.textSecondary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = enabled, role = Role.Checkbox, onClick = onToggleAutostash),
                    shape = RoundedCornerShape(8.dp),
                    color = if (pullWithAutostash) colors.primaryContainer.copy(alpha = 0.65f) else colors.bgElevated,
                    border = BorderStroke(1.dp, if (pullWithAutostash) colors.accentPrimary else colors.divider),
                    tonalElevation = 0.dp
                ) {
                    Text(
                        text = stringResource(R.string.vcode_git_remote_pull_autostash),
                        style = typography.badge.copy(fontWeight = FontWeight.Medium),
                        color = if (pullWithAutostash) colors.accentPrimary else colors.textSecondary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                VCodeOutlinedButton(
                    text = stringResource(R.string.vcode_git_remote_fetch_all),
                    onClick = onFetchAll,
                    enabled = enabled,
                    modifier = Modifier.weight(1f)
                )
                VCodeOutlinedButton(
                    text = stringResource(R.string.vcode_review_remote_changes),
                    onClick = onReview,
                    enabled = enabled,
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            GitHeaderTextAction(
                text = stringResource(R.string.vcode_git_remote_force_push_lease),
                onClick = onForcePushLease,
                contentColor = colors.accentError
            )
        }
    }
}

@Composable
private fun SyncStatusCard(
    isSyncing: Boolean,
    statusText: String,
    statusTone: RemoteStatusTone,
    aheadBehind: GitViewModel.AheadBehindInfo?,
    incomingReviewCount: Int,
    onReviewIncoming: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val textColor: Color = when (statusTone) {
        RemoteStatusTone.IDLE -> colors.textSecondary
        RemoteStatusTone.INFO -> colors.accentPrimary
        RemoteStatusTone.WARNING -> colors.accentWarning
        RemoteStatusTone.ERROR -> colors.accentError
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = SectionCardShape,
        color = colors.bgCard,
        border = BorderStroke(
            1.dp,
            if (statusTone == RemoteStatusTone.ERROR) colors.accentError.copy(alpha = 0.4f)
            else colors.divider
        ),
        tonalElevation = 0.dp
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (isSyncing) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp),
                    color = colors.accentPrimary,
                    trackColor = colors.divider
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = statusText,
                    style = typography.codeSmall,
                    color = textColor,
                    modifier = Modifier.weight(1f)
                )
                if (incomingReviewCount > 0) {
                    Spacer(modifier = Modifier.width(8.dp))
                    VCodeTextButton(
                        text = stringResource(R.string.vcode_git_review_short),
                        onClick = onReviewIncoming
                    )
                } else if (aheadBehind != null && (aheadBehind.ahead > 0 || aheadBehind.behind > 0)) {
                    Spacer(modifier = Modifier.width(8.dp))
                    GitAheadBehindPill(ahead = aheadBehind.ahead, behind = aheadBehind.behind)
                }
            }
        }
    }
}

private fun suggestRepoName(projectPath: String): String {
    if (projectPath.isBlank()) return "new-repo"
    val projectDir = File(projectPath)
    val metaFile = ProjectRepository.getProjectMetaFile(projectDir)
    val rawName = if (metaFile.exists()) {
        runCatching {
            JSONObject(FileUtils.readFile(metaFile)).optString("name", projectDir.name)
        }.getOrDefault(projectDir.name)
    } else {
        projectDir.name
    }
    return rawName.trim().replace(" ", "-").ifBlank { "new-repo" }
}
