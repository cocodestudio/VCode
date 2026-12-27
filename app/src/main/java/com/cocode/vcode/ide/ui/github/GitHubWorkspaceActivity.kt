package com.cocode.vcode.ide.ui.github

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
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
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.ui.base.BaseActivity
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import kotlinx.coroutines.launch

/**
 * Zero-XML Jetpack Compose workspace for GitHub Pull Requests, Issues, Actions, and Releases.
 */
class GitHubWorkspaceActivity : BaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val projectPath = intent.getStringExtra(EXTRA_PROJECT_PATH).orEmpty()
        val owner = intent.getStringExtra(EXTRA_OWNER).orEmpty()
        val repo = intent.getStringExtra(EXTRA_REPO).orEmpty()
        val remoteName = intent.getStringExtra(EXTRA_REMOTE_NAME).orEmpty().ifBlank { "origin" }
        val currentBranch = intent.getStringExtra(EXTRA_CURRENT_BRANCH).orEmpty().ifBlank { "main" }
        val initialTab = intent.getIntExtra(EXTRA_INITIAL_TAB, 0).coerceIn(0, 3)

        if (owner.isBlank() || repo.isBlank()) {
            finish()
            return
        }

        val repoUrl = "https://github.com/$owner/$repo"

        setContent {
            VCodeTheme {
                GitHubWorkspaceRoot(
                    projectPath = projectPath,
                    owner = owner,
                    repo = repo,
                    remoteName = remoteName,
                    currentBranch = currentBranch,
                    initialTab = initialTab,
                    fragmentManager = supportFragmentManager,
                    onBackClick = { finish() },
                    onOpenRepoInBrowser = {
                        runCatching {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(repoUrl)))
                        }.onFailure {
                            Toast.makeText(this, R.string.vcode_could_not_open_url, Toast.LENGTH_SHORT).show()
                        }
                    }
                )
            }
        }
    }

    companion object {
        const val EXTRA_PROJECT_PATH = "extra_project_path"
        const val EXTRA_OWNER = "extra_owner"
        const val EXTRA_REPO = "extra_repo"
        const val EXTRA_REMOTE_NAME = "extra_remote_name"
        const val EXTRA_CURRENT_BRANCH = "extra_current_branch"
        const val EXTRA_INITIAL_TAB = "extra_initial_tab"

        @JvmStatic
        @JvmOverloads
        fun newIntent(
            context: Context,
            projectPath: String,
            owner: String,
            repo: String,
            remoteName: String = "origin",
            currentBranch: String = "main",
            initialTab: Int = 0
        ): Intent {
            return Intent(context, GitHubWorkspaceActivity::class.java).apply {
                putExtra(EXTRA_PROJECT_PATH, projectPath)
                putExtra(EXTRA_OWNER, owner)
                putExtra(EXTRA_REPO, repo)
                putExtra(EXTRA_REMOTE_NAME, remoteName)
                putExtra(EXTRA_CURRENT_BRANCH, currentBranch)
                putExtra(EXTRA_INITIAL_TAB, initialTab)
            }
        }
    }
}

@Composable
private fun GitHubWorkspaceRoot(
    projectPath: String,
    owner: String,
    repo: String,
    remoteName: String,
    currentBranch: String,
    initialTab: Int,
    fragmentManager: FragmentManager,
    onBackClick: () -> Unit,
    onOpenRepoInBrowser: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val pagerState = rememberPagerState(initialPage = initialTab, pageCount = { 4 })
    val scope = rememberCoroutineScope()
    var refreshTick by remember { mutableIntStateOf(0) }

    val tabTitles = listOf(
        stringResource(R.string.vcode_github_tab_prs),
        stringResource(R.string.vcode_github_tab_issues),
        stringResource(R.string.vcode_github_tab_actions),
        stringResource(R.string.vcode_github_tab_releases)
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
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .background(colors.bgSurface)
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
                text = "$owner/$repo",
                style = typography.rowTitle.copy(fontWeight = FontWeight.SemiBold),
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button) { refreshTick++ },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_arrows_rotate),
                    contentDescription = stringResource(R.string.vcode_git_refresh),
                    tint = colors.textSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onOpenRepoInBrowser),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_arrow_up_right_from_square),
                    contentDescription = stringResource(R.string.vcode_git_open_on_github),
                    tint = colors.accentPrimary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        PrimaryScrollableTabRow(
            selectedTabIndex = pagerState.currentPage,
            containerColor = colors.bgSurface,
            contentColor = colors.accentPrimary,
            edgePadding = 12.dp,
            divider = { HorizontalDivider(thickness = 1.dp, color = colors.divider) }
        ) {
            tabTitles.forEachIndexed { index, title ->
                val selected = pagerState.currentPage == index
                Tab(
                    selected = selected,
                    onClick = { scope.launch { pagerState.animateScrollToPage(index) } },
                    text = {
                        Text(
                            text = title,
                            style = typography.button.copy(
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                            ),
                            color = if (selected) colors.accentPrimary else colors.textSecondary,
                            maxLines = 1
                        )
                    }
                )
            }
        }

        HorizontalPager(
            state = pagerState,
            beyondViewportPageCount = 1,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) { page ->
            when (page) {
                0 -> GitHubPullRequestsScreen(
                    projectPath = projectPath,
                    owner = owner,
                    repo = repo,
                    remoteName = remoteName,
                    currentBranch = currentBranch,
                    fragmentManager = fragmentManager,
                    refreshTick = refreshTick
                )
                1 -> GitHubIssuesScreen(
                    owner = owner,
                    repo = repo,
                    refreshTick = refreshTick
                )
                2 -> GitHubActionsScreen(
                    owner = owner,
                    repo = repo,
                    currentBranch = currentBranch,
                    refreshTick = refreshTick
                )
                else -> GitHubReleasesScreen(
                    projectPath = projectPath,
                    owner = owner,
                    repo = repo,
                    currentBranch = currentBranch,
                    fragmentManager = fragmentManager,
                    refreshTick = refreshTick
                )
            }
        }
    }
}
