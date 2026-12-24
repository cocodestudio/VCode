package com.cocode.vcode.ide.ui.git

import android.os.Bundle
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults.SecondaryIndicator
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.ViewModelProvider
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.ui.base.BaseActivity
import com.cocode.vcode.ide.ui.dialogs.ConfirmDialogConfig
import com.cocode.vcode.ide.ui.dialogs.GitErrorDialog
import com.cocode.vcode.ide.ui.dialogs.UnifiedConfirmDialog
import com.cocode.vcode.ide.git.model.RepoStateInfo
import com.cocode.vcode.ide.ui.git.compose.GitBranchScreen
import com.cocode.vcode.ide.ui.git.compose.GitChangesScreen
import com.cocode.vcode.ide.ui.git.compose.GitConflictBanner
import com.cocode.vcode.ide.ui.git.compose.GitHistoryScreen
import com.cocode.vcode.ide.ui.git.compose.GitRemoteScreen
import com.cocode.vcode.ide.ui.git.compose.GitRepoStateBanner
import com.cocode.vcode.ide.ui.git.compose.GitStashScreen
import com.cocode.vcode.ide.ui.git.compose.GitUiLogic
import com.cocode.vcode.ide.ui.git.compose.observeAsComposeState
import com.cocode.vcode.ide.ui.settings.components.VCodeEmptyState
import com.cocode.vcode.ide.ui.sheets.git.GitConflictBottomSheet
import com.cocode.vcode.ide.ui.sheets.git.NewBranchBottomSheet
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File
import com.cocode.vcode.ide.editor.ui.R as EditorUiR

private const val TAB_CHANGES = 0
private const val TAB_HISTORY = 1
private const val TAB_BRANCHES = 2
private const val TAB_REMOTE = 3
private const val TAB_STASH = 4
private const val TAB_COUNT = 5

private val TabBadgeShape = RoundedCornerShape(6.dp)

/**
 * Unified Compose shell for VCode's Git workspace hosting Changes, History, Branches,
 * Remote, and Stash tabs inside a `HorizontalPager` with global conflict and error handling.
 */
class GitActivity : BaseActivity() {

    private lateinit var viewModel: GitViewModel
    private lateinit var projectDirectory: File
    private var initialTab: Int = TAB_CHANGES
    private var skipNextResumeRefresh: Boolean = true
    private val pendingTabSelection = MutableStateFlow<Int?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val projectPath = intent.getStringExtra("project_path")
        if (projectPath.isNullOrBlank()) {
            finish()
            return
        }
        val defaultBranch = intent.getStringExtra("default_branch")
        val projectName = intent.getStringExtra("project_name").orEmpty()
        initialTab = intent.getIntExtra("initial_tab", TAB_CHANGES).coerceIn(0, TAB_COUNT - 1)
        projectDirectory = File(projectPath)

        viewModel = ViewModelProvider(this)[GitViewModel::class.java]
        setupGlobalObservers()
        viewModel.initRepo(projectDirectory, defaultBranch)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleExitVerificationSequence()
            }
        })

        setContent {
            VCodeTheme {
                GitWorkspaceRoot(
                    viewModel = viewModel,
                    projectDirectory = projectDirectory,
                    projectName = projectName,
                    initialTab = initialTab,
                    pendingTabSelection = pendingTabSelection,
                    fragmentManager = supportFragmentManager,
                    onBackClick = { onBackPressedDispatcher.onBackPressed() },
                    onTabSelectionHandled = { pendingTabSelection.value = null }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (skipNextResumeRefresh) {
            skipNextResumeRefresh = false
            return
        }
        if (::viewModel.isInitialized) {
            viewModel.refreshAll()
        }
    }

    /**
     * Programmatically selects a tab (e.g. `0` for Changes, `2` for Branches, `3` for Remote).
     */
    fun selectTab(position: Int) {
        pendingTabSelection.value = position.coerceIn(0, TAB_COUNT - 1)
    }

    private fun setupGlobalObservers() {
        viewModel.errorMessage.observe(this) { errorText ->
            if (!errorText.isNullOrBlank()) {
                viewModel.clearErrorMessage()
                GitErrorDialog.showOperationalError(
                    supportFragmentManager,
                    this,
                    "git",
                    Exception(errorText)
                ) { selectTab(TAB_CHANGES) }
            }
        }

        // Observe conflict events once at the Activity root so every tab handles them cleanly.
        viewModel.conflictEvent.observe(this) { conflict ->
            if (conflict != null) {
                viewModel.clearConflictEvent()
                GitConflictBottomSheet.show(
                    supportFragmentManager,
                    viewModel.repository,
                    conflict.conflictingFiles
                ) { viewModel.refreshAll() }
            }
        }
    }

    private fun handleExitVerificationSequence() {
        val hasStagedChanges = !viewModel.stagedFiles.value.isNullOrEmpty()
        val hasCommitMessage = viewModel.draftCommitMessage.trim().isNotEmpty()
        if (hasStagedChanges && hasCommitMessage) {
            showUncommittedChangesDialog()
        } else {
            finish()
        }
    }

    private fun showUncommittedChangesDialog() {
        val config = ConfirmDialogConfig(
            "uncommitted_changes_confirm",
            getString(R.string.vcode_uncommitted_changes),
            getString(R.string.vcode_you_have_uncommitted_modifications_inside),
            getString(R.string.vcode_leave),
            getString(R.string.vcode_stay),
            true,
            EditorUiR.drawable.ic_triangle_exclamation
        )
        UnifiedConfirmDialog.newInstance(config)
            .setOnConfirmListener { finish() }
            .show(supportFragmentManager, "UnifiedConfirmDialog")
    }
}

@Composable
private fun GitWorkspaceRoot(
    viewModel: GitViewModel,
    projectDirectory: File,
    projectName: String,
    initialTab: Int,
    pendingTabSelection: MutableStateFlow<Int?>,
    fragmentManager: FragmentManager,
    onBackClick: () -> Unit,
    onTabSelectionHandled: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    val isNotRepo by viewModel.isNotRepository.observeAsComposeState(false)
    val isLoading by viewModel.isLoading.observeAsComposeState(false)
    val stagedFiles by viewModel.stagedFiles.observeAsComposeState(emptyList())
    val unstagedFiles by viewModel.unstagedFiles.observeAsComposeState(emptyList())
    val stashes by viewModel.stashes.observeAsComposeState(emptyList())
    val repoState by viewModel.repoState.observeAsComposeState(RepoStateInfo.SAFE)
    val requestedTab by pendingTabSelection.collectAsState()

    val pagerState = rememberPagerState(initialPage = initialTab, pageCount = { TAB_COUNT })
    val scope = rememberCoroutineScope()

    LaunchedEffect(requestedTab) {
        val target = requestedTab
        if (target != null) {
            pagerState.animateScrollToPage(target)
            onTabSelectionHandled()
        }
    }

    val changesCount = GitUiLogic.computeChangesBadgeCount(stagedFiles.size, unstagedFiles.size)
    val conflictPaths = remember(unstagedFiles) {
        unstagedFiles
            .filter { GitUiLogic.isConflictStatus(it.status) }
            .mapNotNull { it.path }
    }

    val tabTitles = listOf(
        stringResource(R.string.vcode_git_tab_changes),
        stringResource(R.string.vcode_git_tab_history),
        stringResource(R.string.vcode_git_tab_branches),
        stringResource(R.string.vcode_git_tab_remote),
        stringResource(R.string.vcode_git_tab_stash)
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bgDeep)
            .windowInsetsPadding(
                WindowInsets.systemBars
                    .union(WindowInsets.displayCutout)
                    .union(WindowInsets.ime)
            )
    ) {
        // Unified top app bar
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.bgSurface)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = onBackClick),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_arrow_left),
                        contentDescription = stringResource(R.string.vcode_git_back),
                        tint = colors.textPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }

                Spacer(modifier = Modifier.width(6.dp))

                Text(
                    text = projectName.ifBlank { stringResource(R.string.vcode_git_workspace) },
                    style = typography.modalTitle,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                if (!isNotRepo) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button) { viewModel.refreshAll() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_arrows_rotate),
                            contentDescription = stringResource(R.string.vcode_git_refresh),
                            tint = colors.textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            if (isLoading) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp),
                    color = colors.accentPrimary,
                    trackColor = colors.divider
                )
            } else {
                HorizontalDivider(thickness = 1.dp, color = colors.divider)
            }
        }

        if (isNotRepo) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                VCodeEmptyState(
                    iconRes = EditorUiR.drawable.ic_git,
                    title = stringResource(R.string.vcode_not_a_git_repository),
                    description = stringResource(R.string.vcode_initialize_git_desc),
                    actionLabel = stringResource(R.string.vcode_initialize_btn),
                    onActionClick = { viewModel.executeExplicitRepoInitialization(projectDirectory) }
                )
            }
            return@Column
        }

        if (repoState.state != RepoStateInfo.RepoState.SAFE || repoState.isDetachedHead || repoState.hasIndexLock()) {
            GitRepoStateBanner(
                state = repoState,
                onContinueRebase = { viewModel.rebaseContinue() },
                onSkipRebase = { viewModel.rebaseSkip() },
                onAbortState = {
                    if (repoState.state == RepoStateInfo.RepoState.REBASING) {
                        viewModel.rebaseAbort()
                    } else {
                        viewModel.abortConflictState()
                    }
                },
                onOpenConflicts = {
                    if (conflictPaths.isNotEmpty() && viewModel.repository != null) {
                        GitConflictBottomSheet.show(
                            fragmentManager,
                            viewModel.repository,
                            ArrayList(conflictPaths)
                        ) { viewModel.refreshAll() }
                    } else {
                        scope.launch { pagerState.animateScrollToPage(TAB_CHANGES) }
                    }
                },
                onCreateBranch = {
                    NewBranchBottomSheet().show(fragmentManager, "new_branch_detached")
                },
                onUnlockIndex = {
                    val config = ConfirmDialogConfig(
                        "unlock_index_lock_confirm",
                        fragmentManager.fragments.firstOrNull()?.context?.getString(R.string.vcode_git_index_lock_warning)
                            ?: "Stale .git/index.lock detected",
                        fragmentManager.fragments.firstOrNull()?.context?.getString(R.string.vcode_git_index_lock_confirm_desc)
                            ?: "Delete .git/index.lock? Only do this if no other Git process is running.",
                        fragmentManager.fragments.firstOrNull()?.context?.getString(R.string.vcode_git_index_lock_unlock)
                            ?: "Unlock",
                        fragmentManager.fragments.firstOrNull()?.context?.getString(EditorUiR.string.vcode_action_cancel)
                            ?: "Cancel",
                        true,
                        EditorUiR.drawable.ic_triangle_exclamation
                    )
                    UnifiedConfirmDialog.newInstance(config)
                        .setOnConfirmListener { viewModel.removeStaleIndexLock() }
                        .show(fragmentManager, "UnifiedConfirmDialog")
                },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
            )
        } else if (conflictPaths.isNotEmpty()) {
            GitConflictBanner(
                conflictCount = conflictPaths.size,
                onResolveClick = {
                    if (viewModel.repository != null) {
                        GitConflictBottomSheet.show(
                            fragmentManager,
                            viewModel.repository,
                            ArrayList(conflictPaths)
                        ) { viewModel.refreshAll() }
                    }
                },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
            )
        }

        ScrollableTabRow(
            selectedTabIndex = pagerState.currentPage,
            containerColor = colors.bgSurface,
            contentColor = colors.accentPrimary,
            edgePadding = 12.dp,
            indicator = { tabPositions ->
                if (pagerState.currentPage < tabPositions.size) {
                    SecondaryIndicator(
                        modifier = Modifier.tabIndicatorOffset(tabPositions[pagerState.currentPage]),
                        height = 2.dp,
                        color = colors.accentPrimary
                    )
                }
            },
            divider = { HorizontalDivider(thickness = 1.dp, color = colors.divider) }
        ) {
            tabTitles.forEachIndexed { index, title ->
                val selected = pagerState.currentPage == index
                val badgeCount = when (index) {
                    TAB_CHANGES -> changesCount
                    TAB_STASH -> stashes.size
                    else -> 0
                }
                Tab(
                    selected = selected,
                    onClick = { scope.launch { pagerState.animateScrollToPage(index) } },
                    text = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = title,
                                style = typography.button.copy(
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                                ),
                                color = if (selected) colors.accentPrimary else colors.textSecondary,
                                maxLines = 1
                            )
                            if (badgeCount > 0) {
                                Box(
                                    modifier = Modifier
                                        .clip(TabBadgeShape)
                                        .background(
                                            if (selected) colors.primaryContainer
                                            else colors.bgElevated
                                        )
                                        .padding(horizontal = 5.dp, vertical = 1.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = badgeCount.toString(),
                                        style = typography.codeBadge,
                                        color = if (selected) colors.onPrimaryContainer
                                        else colors.textSecondary,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                )
            }
        }

        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) { page ->
            when (page) {
                TAB_CHANGES -> GitChangesScreen(
                    viewModel = viewModel,
                    projectPath = projectDirectory.absolutePath,
                    projectName = projectName,
                    fragmentManager = fragmentManager
                )
                TAB_HISTORY -> GitHistoryScreen(
                    viewModel = viewModel,
                    projectPath = projectDirectory.absolutePath,
                    fragmentManager = fragmentManager
                )
                TAB_BRANCHES -> GitBranchScreen(
                    viewModel = viewModel,
                    fragmentManager = fragmentManager
                )
                TAB_REMOTE -> GitRemoteScreen(
                    viewModel = viewModel,
                    projectPath = projectDirectory.absolutePath,
                    fragmentManager = fragmentManager
                )
                else -> GitStashScreen(
                    viewModel = viewModel,
                    fragmentManager = fragmentManager
                )
            }
        }
    }
}
