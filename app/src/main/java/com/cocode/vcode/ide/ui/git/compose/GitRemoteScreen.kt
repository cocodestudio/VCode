package com.cocode.vcode.ide.ui.git.compose

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.data.git.GitHubAuthSessionManager
import com.cocode.vcode.ide.data.git.GitHubAuthState
import com.cocode.vcode.ide.data.repository.ProjectRepository
import com.cocode.vcode.ide.git.core.GitCredentialStore
import com.cocode.vcode.ide.git.core.GitRepository
import com.cocode.vcode.ide.git.github.GitHubApiClient
import com.cocode.vcode.ide.git.github.GitHubRepoService
import com.cocode.vcode.ide.git.model.RemoteItem
import com.cocode.vcode.ide.ui.dialogs.ConfirmDialogConfig
import com.cocode.vcode.ide.ui.dialogs.GitErrorDialog
import com.cocode.vcode.ide.ui.dialogs.UnifiedConfirmDialog
import com.cocode.vcode.ide.ui.git.GitActivity
import com.cocode.vcode.ide.ui.git.GitViewModel
import com.cocode.vcode.ide.ui.github.GitHubGistsSheet
import com.cocode.vcode.ide.ui.github.GitHubWorkspaceActivity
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
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import com.cocode.vcode.ide.editor.ui.R as EditorUiR

private val TabletBreakpoint = 600.dp
private val SectionCardShape = RoundedCornerShape(16.dp)

// Cached across tab swipes inside GitActivity's HorizontalPager to avoid redundant GitHub API calls.
private val starredSlugCache = ConcurrentHashMap<String, Boolean>()

/**
 * Remote tab screen hosting the above-the-fold [GitRemoteHeroCard], compact [GitRemoteGitHubCard],
 * and dedicated bottom sheets for managing remotes and GitHub account details.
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

    val localBranches by viewModel.localBranches.observeAsComposeState(emptyList())
    val currentBranch by viewModel.currentBranch.observeAsComposeState("")
    val aheadBehind by viewModel.aheadBehind.observeAsComposeState(null)
    val remotes by viewModel.remotes.observeAsComposeState(emptyList())
    val isViewModelLoading by viewModel.isLoading.observeAsComposeState(false)
    val authState by GitHubAuthSessionManager.state.collectAsState()

    var selectedRemoteName by rememberSaveable { mutableStateOf("origin") }
    val activeRemote = remember(remotes, selectedRemoteName) {
        GitUiLogic.resolveSelectedRemote(remotes, selectedRemoteName)
    }
    LaunchedEffect(activeRemote) {
        if (activeRemote != null && activeRemote.name != selectedRemoteName) {
            selectedRemoteName = activeRemote.name
        }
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

    var pullWithRebase by rememberSaveable { mutableStateOf(false) }
    var pullWithAutostash by rememberSaveable { mutableStateOf(false) }
    var isSyncing by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("") }
    var statusTone by remember { mutableStateOf(RemoteStatusTone.IDLE) }
    var incomingReviewCount by remember { mutableStateOf(0) }
    var isRepoActionBusy by remember { mutableStateOf(false) }
    var showManageRemotesSheet by remember { mutableStateOf(false) }
    var showAccountSheet by remember { mutableStateOf(false) }
    var showGistsSheet by remember { mutableStateOf(false) }

    val isBusy = isSyncing || isViewModelLoading || isRepoActionBusy

    val loggedInState = authState as? GitHubAuthState.LoggedIn
    val hasGitHubAuth = loggedInState != null || credentialStore.hasCredentials(context)
    val githubUsername = loggedInState?.username
        ?: if (hasGitHubAuth) credentialStore.getUsername(context).orEmpty() else ""
    val cachedProfile = loggedInState?.profile

    val fetchGitHubProfile: (Boolean) -> Unit = { force ->
        if (hasGitHubAuth && (force || cachedProfile == null)) {
            val appCtx = context.applicationContext
            ExecutorProvider.getInstance().runOnIo {
                runCatching {
                    val token = credentialStore.getToken(appCtx).orEmpty()
                    if (token.isNotBlank()) GitHubRepoService().fetchProfile(token) else null
                }.onSuccess { loaded ->
                    if (loaded != null) {
                        GitHubAuthSessionManager.updateCachedProfile(loaded)
                    }
                }
            }
        }
    }

    LaunchedEffect(hasGitHubAuth, cachedProfile == null) {
        if (hasGitHubAuth && cachedProfile == null) {
            fetchGitHubProfile(false)
        } else if (!hasGitHubAuth) {
            starredSlugCache.clear()
        }
    }

    DisposableEffect(lifecycleOwner, context) {
        val authListener = object : GitHubAuthSessionManager.AuthCompletionListener {
            override fun onAuthCompleted(username: String, token: String) {
                viewModel.syncAuthorConfig()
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

    val activeUrl = activeRemote?.fetchUrl.orEmpty()
    val githubSlug = remember(activeUrl) { GitUiLogic.parseGitHubRepoSlug(activeUrl) }
    val slugKey = githubSlug?.let { "${it.owner}/${it.repo}" }
    var isRepoStarred by remember(slugKey) {
        mutableStateOf(slugKey?.let { starredSlugCache[it] })
    }
    val canOpenBrowser = remember(activeUrl) { GitUiLogic.isOpenableRemoteUrl(activeUrl) }

    LaunchedEffect(hasGitHubAuth, slugKey) {
        if (!hasGitHubAuth || githubSlug == null || slugKey == null) {
            isRepoStarred = null
            return@LaunchedEffect
        }
        val cached = starredSlugCache[slugKey]
        if (cached != null) {
            isRepoStarred = cached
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
            if (starred != null) {
                starredSlugCache[slugKey] = starred
            }
            ExecutorProvider.getInstance().runOnMain { isRepoStarred = starred }
        }
    }

    // Keep ahead/behind synchronized with whichever remote is currently selected.
    LaunchedEffect(activeRemote?.name, targetBranch) {
        val remoteName = activeRemote?.name ?: return@LaunchedEffect
        val branch = targetBranch.ifBlank { currentBranch }.trim()
        if (branch.isEmpty()) return@LaunchedEffect
        ExecutorProvider.getInstance().runOnIo {
            val cmp = runCatching {
                viewModel.repository?.getBranchComparison(branch, "$remoteName/$branch")
            }.getOrNull()
            if (cmp != null) {
                viewModel.updateAheadBehind(cmp.aheadCount, cmp.behindCount)
            }
        }
    }

    val openGitHubLogin: () -> Unit = {
        GitHubLoginBottomSheet.show(fragmentManager) { isConnected, _ ->
            if (!isConnected) {
                starredSlugCache.clear()
                isRepoStarred = null
            }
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
                    starredSlugCache.clear()
                    isRepoStarred = null
                    showAccountSheet = false
                    Toast.makeText(context, R.string.vcode_github_disconnected, Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(context, R.string.vcode_github_disconnect_failed, Toast.LENGTH_SHORT).show()
                }
            }
            .show(fragmentManager, "UnifiedConfirmDialog")
    }

    val readAuth: () -> Pair<String?, String?> = {
        runCatching {
            if (credentialStore.hasCredentials(context)) {
                credentialStore.getToken(context) to credentialStore.getUsername(context)
            } else {
                null to null
            }
        }.getOrDefault(null to null)
    }

    lateinit var runPull: () -> Unit
    val showFetchReview: (String, String) -> Unit = { local, remoteRef ->
        GitFetchReviewBottomSheet.show(
            fragmentManager,
            viewModel.repository,
            local,
            remoteRef
        ) { runPull() }
    }

    val handleOpError: (String, Exception) -> Unit = { operation, error ->
        val msg = error.message ?: context.getString(R.string.vcode_git_unknown_error)
        statusText = context.getString(R.string.vcode_git_operation_error_status, msg)
        statusTone = RemoteStatusTone.ERROR
        GitErrorDialog.showOperationalError(fragmentManager, context, operation, error) {
            (context as? GitActivity)?.selectTab(0)
        }
    }

    val handleConflict: (GitRepository.GitConflictException) -> Unit = { conflict ->
        statusText = context.getString(R.string.vcode_git_pull_conflicts_status)
        statusTone = RemoteStatusTone.WARNING
        GitConflictBottomSheet.show(
            fragmentManager,
            viewModel.repository,
            conflict.conflictingFiles
        ) {
            statusText = context.getString(R.string.vcode_git_conflicts_resolved_status)
            statusTone = RemoteStatusTone.INFO
            viewModel.refreshAll()
        }
    }

    val resolveBranchOrReport: () -> String? = {
        val branch = targetBranch.ifBlank { currentBranch }.trim()
        if (branch.isEmpty()) {
            statusText = context.getString(R.string.vcode_git_branch_required_error)
            statusTone = RemoteStatusTone.ERROR
            null
        } else {
            branch
        }
    }

    val runFetch: () -> Unit = {
        val remote = activeRemote
        val branch = resolveBranchOrReport()
        if (remote != null && branch != null) {
            val (pat, user) = readAuth()
            isSyncing = true
            statusText = context.getString(R.string.vcode_git_sync_running, "fetch")
            statusTone = RemoteStatusTone.INFO
            ExecutorProvider.getInstance().runOnIo {
                try {
                    val fetchSummary = viewModel.repository.fetchFromRemote(remote.name, pat, user)
                    val cmp = viewModel.repository.getBranchComparison(branch, "${remote.name}/$branch")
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
                                showFetchReview(branch, "${remote.name}/$branch")
                            }
                        } else {
                            statusText = fetchSummary
                            incomingReviewCount = 0
                        }
                        statusTone = RemoteStatusTone.INFO
                        viewModel.refreshAll()
                    }
                } catch (e: Exception) {
                    ExecutorProvider.getInstance().runOnMain {
                        isSyncing = false
                        handleOpError("fetch", e)
                    }
                }
            }
        }
    }

    runPull = {
        val remote = activeRemote
        val branch = resolveBranchOrReport()
        if (remote != null && branch != null) {
            if (viewModel.shouldPromptForAuthor()) {
                UnifiedInputPresets.showGitAuthorInfo(
                    fragmentManager,
                    context,
                    "",
                    "",
                    context.getString(R.string.vcode_btn_save_and_continue)
                ) { name, email ->
                    viewModel.saveLocalAuthor(name, email)
                    runPull()
                }
            } else {
                val (pat, user) = readAuth()
                isSyncing = true
                statusText = context.getString(R.string.vcode_git_sync_running, "pull")
                statusTone = RemoteStatusTone.INFO
                ExecutorProvider.getInstance().runOnIo {
                    try {
                        val summary = viewModel.pullFromRemoteSync(
                            remote.name, pat, user, branch, pullWithRebase, pullWithAutostash
                        )
                        ExecutorProvider.getInstance().runOnMain {
                            isSyncing = false
                            incomingReviewCount = 0
                            statusText = summary
                            statusTone = RemoteStatusTone.INFO
                            viewModel.refreshAll()
                        }
                    } catch (e: GitRepository.GitConflictException) {
                        ExecutorProvider.getInstance().runOnMain {
                            isSyncing = false
                            handleConflict(e)
                        }
                    } catch (e: Exception) {
                        ExecutorProvider.getInstance().runOnMain {
                            isSyncing = false
                            handleOpError("pull", e)
                        }
                    }
                }
            }
        }
    }

    val runPush: () -> Unit = {
        val remote = activeRemote
        val branch = resolveBranchOrReport()
        if (remote != null && branch != null) {
            val (pat, user) = readAuth()
            isSyncing = true
            statusText = context.getString(R.string.vcode_git_sync_running, "push")
            statusTone = RemoteStatusTone.INFO
            viewModel.pushToRemote(
                remote.name, pat, user, branch, false,
                { summary ->
                    isSyncing = false
                    incomingReviewCount = 0
                    statusText = summary.ifBlank { context.getString(R.string.vcode_git_push_success) }
                    statusTone = RemoteStatusTone.INFO
                },
                { error ->
                    isSyncing = false
                    handleOpError("push", error)
                }
            )
        }
    }

    lateinit var runSync: () -> Unit
    runSync = {
        val remote = activeRemote
        val branch = resolveBranchOrReport()
        if (remote != null && branch != null) {
            if (viewModel.shouldPromptForAuthor()) {
                UnifiedInputPresets.showGitAuthorInfo(
                    fragmentManager,
                    context,
                    "",
                    "",
                    context.getString(R.string.vcode_btn_save_and_continue)
                ) { name, email ->
                    viewModel.saveLocalAuthor(name, email)
                    runSync()
                }
            } else {
                val (pat, user) = readAuth()
                isSyncing = true
                statusText = context.getString(R.string.vcode_git_sync_running, "sync")
                statusTone = RemoteStatusTone.INFO
                ExecutorProvider.getInstance().runOnIo {
                    try {
                        val summary = viewModel.syncWithRemoteSync(
                            remote.name, pat, user, branch, pullWithRebase, pullWithAutostash
                        )
                        ExecutorProvider.getInstance().runOnMain {
                            isSyncing = false
                            incomingReviewCount = 0
                            statusText = summary
                            statusTone = RemoteStatusTone.INFO
                            viewModel.refreshAll()
                        }
                    } catch (e: GitRepository.GitConflictException) {
                        ExecutorProvider.getInstance().runOnMain {
                            isSyncing = false
                            handleConflict(e)
                        }
                    } catch (e: Exception) {
                        ExecutorProvider.getInstance().runOnMain {
                            isSyncing = false
                            handleOpError("sync", e)
                        }
                    }
                }
            }
        }
    }

    val openForcePushLease: () -> Unit = {
        val remote = activeRemote
        val branch = resolveBranchOrReport()
        if (remote != null && branch != null) {
            val confirm = ConfirmDialogConfig(
                "force_push_lease_confirm",
                context.getString(R.string.vcode_git_remote_force_push_lease),
                context.getString(R.string.vcode_git_remote_force_push_confirm_desc, branch, remote.name),
                context.getString(R.string.vcode_git_remote_force_push_lease),
                context.getString(EditorUiR.string.vcode_action_cancel),
                true,
                EditorUiR.drawable.ic_triangle_exclamation
            )
            UnifiedConfirmDialog.newInstance(confirm)
                .setOnConfirmListener {
                    val (pat, user) = readAuth()
                    isSyncing = true
                    statusText = context.getString(R.string.vcode_git_sync_running, "push")
                    statusTone = RemoteStatusTone.INFO
                    viewModel.pushToRemote(
                        remote.name, pat, user, branch, true,
                        { summary ->
                            isSyncing = false
                            statusText = summary
                            statusTone = RemoteStatusTone.INFO
                        },
                        { error ->
                            isSyncing = false
                            handleOpError("push", error)
                        }
                    )
                }
                .show(fragmentManager, "UnifiedConfirmDialog")
        }
    }

    val openAddRemoteSheet: () -> Unit = {
        val defaultName = if (remotes.isEmpty()) "origin" else ""
        val addCfg = InputSheetConfig(
            requestKey = "add_remote",
            title = context.getString(R.string.vcode_git_remote_add),
            fields = listOf(
                InputFieldSpec(
                    key = "name",
                    label = context.getString(R.string.vcode_git_remotes_section_title),
                    hint = context.getString(R.string.vcode_git_remote_name_hint),
                    initialValue = defaultName,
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
                }
            }
            .show(fragmentManager, "AddRemoteSheet")
    }

    val openRemoteOverflow: (RemoteItem) -> Unit = { remote ->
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
                        val result = GitHubApiClient(token).createRepository(repoName, desc, isPrivate)
                        val cloneUrl = result.cloneUrl
                        val remoteName = activeRemote?.name ?: "origin"
                        viewModel.repository.addRemote(remoteName, cloneUrl)
                        ExecutorProvider.getInstance().runOnMain {
                            selectedRemoteName = remoteName
                            viewModel.refreshAll()
                            val branch = targetBranch.ifBlank { currentBranch.ifBlank { "main" } }
                            val (_, user) = readAuth()
                            viewModel.pushToRemote(
                                remoteName, token, user, branch, false,
                                {
                                    isSyncing = false
                                    statusText = context.getString(R.string.vcode_git_push_success)
                                    statusTone = RemoteStatusTone.INFO
                                },
                                { error ->
                                    isSyncing = false
                                    handleOpError("push", error)
                                }
                            )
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

    val copyToClipboard: (String, String) -> Unit = { label, value ->
        val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cb?.setPrimaryClip(ClipData.newPlainText(label, value))
        Toast.makeText(context, R.string.vcode_github_url_copied, Toast.LENGTH_SHORT).show()
    }

    val openInBrowser: () -> Unit = {
        val trimmed = activeUrl.trim()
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

    val openRepoActions: () -> Unit = {
        val remote = activeRemote
        if (remote != null) {
            showRepoActionsSheet(
                fragmentManager = fragmentManager,
                context = context,
                remoteName = remote.name,
                isGitHubRepo = githubSlug != null,
                isGitHubLinked = hasGitHubAuth,
                isStarred = isRepoStarred,
                canOpenBrowser = canOpenBrowser,
                onToggleStar = {
                    if (githubSlug != null && slugKey != null && !isRepoActionBusy) {
                        val targetStar = !(isRepoStarred ?: false)
                        isRepoActionBusy = true
                        val appCtx = context.applicationContext
                        ExecutorProvider.getInstance().runOnIo {
                            runCatching {
                                val token = credentialStore.getToken(appCtx).orEmpty()
                                GitHubRepoService().setRepositoryStarred(token, githubSlug.owner, githubSlug.repo, targetStar)
                            }.onSuccess {
                                starredSlugCache[slugKey] = targetStar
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
                },
                onCopyHttps = {
                    if (githubSlug != null) {
                        copyToClipboard("HTTPS URL", "https://github.com/${githubSlug.owner}/${githubSlug.repo}.git")
                    }
                },
                onCopySsh = {
                    if (githubSlug != null) {
                        copyToClipboard("SSH URL", "git@github.com:${githubSlug.owner}/${githubSlug.repo}.git")
                    }
                },
                onCopyRemoteUrl = { copyToClipboard("Remote URL", remote.fetchUrl) },
                onOpenInBrowser = openInBrowser
            )
        }
    }

    val openGitHubHub: () -> Unit = {
        if (githubSlug != null) {
            context.startActivity(
                GitHubWorkspaceActivity.newIntent(
                    context = context,
                    projectPath = projectPath,
                    owner = githubSlug.owner,
                    repo = githubSlug.repo,
                    remoteName = activeRemote?.name ?: "origin",
                    currentBranch = targetBranch.ifBlank { currentBranch.ifBlank { "main" } }
                )
            )
        }
    }

    val runFetchAll: () -> Unit = {
        val (pat, user) = readAuth()
        isSyncing = true
        statusText = context.getString(R.string.vcode_git_sync_running, "fetch")
        statusTone = RemoteStatusTone.INFO
        viewModel.fetchAll(pat, user) { summary ->
            isSyncing = false
            statusText = summary
            statusTone = RemoteStatusTone.INFO
        }
    }

    val openReview: () -> Unit = {
        val remoteName = activeRemote?.name ?: "origin"
        val branch = targetBranch.ifBlank { currentBranch.ifBlank { "main" } }
        showFetchReview(branch, "$remoteName/$branch")
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(VCodeTheme.colors.bgDeep)
    ) {
        val isTwoPane = maxWidth >= TabletBreakpoint
        var showSyncOptions by rememberSaveable(isTwoPane) { mutableStateOf(isTwoPane) }

        val heroCard: @Composable () -> Unit = {
            GitRemoteHeroCard(
                activeRemote = activeRemote,
                targetBranch = targetBranch,
                aheadBehind = aheadBehind,
                incomingReviewCount = incomingReviewCount,
                hasGitHubAuth = hasGitHubAuth,
                isBusy = isBusy,
                isSyncing = isSyncing,
                statusText = statusText,
                statusTone = statusTone,
                pullWithRebase = pullWithRebase,
                pullWithAutostash = pullWithAutostash,
                showSyncOptions = showSyncOptions,
                onToggleSyncOptions = { showSyncOptions = !showSyncOptions },
                onOpenManageRemotes = { showManageRemotesSheet = true },
                onPickBranch = pickTargetBranch,
                onOpenRepoActions = openRepoActions,
                onPublishToGitHub = openCreateGitHubRepo,
                onAddRemote = openAddRemoteSheet,
                onSync = runSync,
                onFetch = runFetch,
                onPull = runPull,
                onPush = runPush,
                onFetchAll = runFetchAll,
                onReview = openReview,
                onToggleRebase = { pullWithRebase = it },
                onToggleAutostash = { pullWithAutostash = it },
                onForcePushLease = openForcePushLease
            )
        }

        val gitHubCard: @Composable () -> Unit = {
            GitRemoteGitHubCard(
                isLinked = hasGitHubAuth,
                username = githubUsername,
                profile = cachedProfile,
                hasGitHubRemote = githubSlug != null,
                enabled = !isBusy,
                onLinkClick = openGitHubLogin,
                onOpenAccountSheet = { showAccountSheet = true },
                onOpenHub = openGitHubHub,
                onOpenGists = { showGistsSheet = true }
            )
        }

        if (isTwoPane) {
            Row(modifier = Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier
                        .weight(0.54f)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp)
                ) {
                    heroCard()
                }

                VerticalDivider(thickness = 1.dp, color = VCodeTheme.colors.divider)

                Column(
                    modifier = Modifier
                        .weight(0.46f)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    gitHubCard()
                    if (remotes.isNotEmpty()) {
                        ConfiguredRemotesCard(
                            remotes = remotes,
                            selectedRemoteName = activeRemote?.name.orEmpty(),
                            enabled = !isBusy,
                            onSelectRemote = { remote -> selectedRemoteName = remote.name },
                            onAddRemote = openAddRemoteSheet,
                            onRemoteOverflow = openRemoteOverflow
                        )
                    }
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                heroCard()
                gitHubCard()
            }
        }
    }

    if (showManageRemotesSheet) {
        ManageRemotesSheet(
            remotes = remotes,
            selectedRemoteName = activeRemote?.name.orEmpty(),
            enabled = !isBusy,
            onSelectRemote = { remote ->
                selectedRemoteName = remote.name
                showManageRemotesSheet = false
            },
            onAddRemote = {
                showManageRemotesSheet = false
                openAddRemoteSheet()
            },
            onRemoteOverflow = { remote ->
                showManageRemotesSheet = false
                openRemoteOverflow(remote)
            },
            onDismiss = { showManageRemotesSheet = false }
        )
    }

    if (showAccountSheet) {
        GitHubAccountSheet(
            username = githubUsername,
            profile = cachedProfile,
            enabled = !isBusy,
            onRefreshProfile = { fetchGitHubProfile(true) },
            onDisconnect = confirmDisconnectGitHub,
            onDismiss = { showAccountSheet = false }
        )
    }

    if (showGistsSheet) {
        GitHubGistsSheet(
            projectPath = projectPath,
            onDismiss = { showGistsSheet = false }
        )
    }
}

@Composable
private fun ConfiguredRemotesCard(
    remotes: List<RemoteItem>,
    selectedRemoteName: String,
    enabled: Boolean,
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
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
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
                    contentColor = colors.accentPrimary,
                    enabled = enabled
                )
            }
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
