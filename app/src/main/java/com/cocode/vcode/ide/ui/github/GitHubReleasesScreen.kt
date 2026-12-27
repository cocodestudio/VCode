package com.cocode.vcode.ide.ui.github

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.fragment.app.FragmentManager
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.git.core.GitCredentialStore
import com.cocode.vcode.ide.git.core.GitRepository
import com.cocode.vcode.ide.git.github.GitHubReleaseItem
import com.cocode.vcode.ide.git.github.GitHubReleaseService
import com.cocode.vcode.ide.ui.dialogs.ConfirmDialogConfig
import com.cocode.vcode.ide.ui.dialogs.UnifiedConfirmDialog
import com.cocode.vcode.ide.ui.settings.components.VCodeEmptyState
import com.cocode.vcode.ide.ui.settings.components.VCodePrimaryButton
import com.cocode.vcode.ide.ui.settings.components.VCodeSwitch
import com.cocode.vcode.ide.ui.settings.components.VCodeTextButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextField
import com.cocode.vcode.ide.ui.settings.components.VCodeTonalButton
import com.cocode.vcode.ide.utils.ExecutorProvider
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import java.io.File

/**
 * GitHub Releases list, creation sheet (with local Git tag quick-picks and auto-generated
 * release notes), and confirmed deletion.
 */
@Composable
fun GitHubReleasesScreen(
    projectPath: String,
    owner: String,
    repo: String,
    currentBranch: String,
    fragmentManager: FragmentManager,
    refreshTick: Int = 0
) {
    val context = LocalContext.current
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    var releases by remember { mutableStateOf<List<GitHubReleaseItem>>(emptyList()) }
    var nextPage by remember { mutableStateOf<Int?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var isLoadingMore by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var showCreateSheet by remember { mutableStateOf(false) }
    var deletingReleaseId by remember { mutableStateOf<Long?>(null) }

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
                val res = GitHubReleaseService().listReleases(GitCredentialStore().getToken(appCtx).orEmpty(), owner, repo, page)
                ExecutorProvider.getInstance().runOnMain {
                    releases = if (page == 1) res.items else releases + res.items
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

    LaunchedEffect(owner, repo, refreshTick) {
        loadPage(1)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bgDeep)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.vcode_github_tab_releases),
                style = typography.sectionHeader,
                color = colors.textSecondary,
                modifier = Modifier.weight(1f)
            )
            VCodePrimaryButton(
                text = stringResource(R.string.vcode_github_releases_new),
                onClick = { showCreateSheet = true },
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
            releases.isEmpty() -> {
                Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    VCodeEmptyState(
                        iconRes = R.drawable.ic_rocket,
                        title = stringResource(R.string.vcode_github_releases_empty)
                    )
                }
            }
            else -> {
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 16.dp)
                ) {
                    items(releases, key = { it.id }) { release ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = colors.bgCard,
                            border = BorderStroke(1.dp, colors.divider),
                            shadowElevation = 0.dp,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(colors.primaryContainer)
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    ) {
                                        Text(text = release.tagName, style = typography.codeBadge, color = colors.onPrimaryContainer)
                                    }
                                    if (release.isDraft) {
                                        Text(text = stringResource(R.string.vcode_github_state_draft), style = typography.badge, color = colors.textSecondary)
                                    }
                                    if (release.isPrerelease) {
                                        Text(text = stringResource(R.string.vcode_github_releases_prerelease), style = typography.badge, color = colors.accentWarning)
                                    }
                                    Spacer(modifier = Modifier.weight(1f))
                                    Box(
                                        modifier = Modifier
                                            .size(40.dp)
                                            .clip(CircleShape)
                                            .clickable(role = Role.Button) {
                                                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.htmlUrl))) }
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            painter = painterResource(id = R.drawable.ic_arrow_up_right_from_square),
                                            contentDescription = stringResource(R.string.vcode_git_open_on_github),
                                            tint = colors.accentPrimary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    val isDeleting = deletingReleaseId == release.id
                                    Box(
                                        modifier = Modifier
                                            .size(40.dp)
                                            .clip(CircleShape)
                                            .clickable(enabled = !isDeleting, role = Role.Button) {
                                                val confirm = ConfirmDialogConfig(
                                                    "delete_release_confirm",
                                                    context.getString(R.string.vcode_github_releases_delete_title),
                                                    context.getString(R.string.vcode_github_releases_delete_desc, release.tagName),
                                                    context.getString(R.string.vcode_action_delete),
                                                    context.getString(EditorUiR.string.vcode_action_cancel),
                                                    true,
                                                    R.drawable.ic_trash
                                                )
                                                UnifiedConfirmDialog.newInstance(confirm)
                                                    .setOnConfirmListener {
                                                        deletingReleaseId = release.id
                                                        val appCtx = context.applicationContext
                                                        ExecutorProvider.getInstance().runOnIo {
                                                            runCatching {
                                                                GitHubReleaseService().deleteRelease(GitCredentialStore().getToken(appCtx).orEmpty(), owner, repo, release.id)
                                                            }.onSuccess {
                                                                ExecutorProvider.getInstance().runOnMain {
                                                                    deletingReleaseId = null
                                                                    loadPage(1)
                                                                }
                                                            }.onFailure { err ->
                                                                ExecutorProvider.getInstance().runOnMain {
                                                                    deletingReleaseId = null
                                                                    Toast.makeText(appCtx, err.message.orEmpty(), Toast.LENGTH_SHORT).show()
                                                                }
                                                            }
                                                        }
                                                    }
                                                    .show(fragmentManager, "UnifiedConfirmDialog")
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            painter = painterResource(id = R.drawable.ic_trash),
                                            contentDescription = stringResource(R.string.vcode_action_delete),
                                            tint = if (isDeleting) colors.textHint else colors.accentError,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                                Text(
                                    text = release.name.ifBlank { release.tagName },
                                    style = typography.rowTitle.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (release.body.isNotBlank()) {
                                    Text(
                                        text = release.body,
                                        style = typography.description,
                                        color = colors.textSecondary,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (release.assets.isNotEmpty()) {
                                    Text(
                                        text = stringResource(R.string.vcode_github_releases_assets_count, release.assets.size),
                                        style = typography.codeSmall,
                                        color = colors.textHint
                                    )
                                }
                            }
                        }
                    }
                    val next = nextPage
                    if (next != null) {
                        item(key = "load_more_releases") {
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

    if (showCreateSheet) {
        CreateReleaseSheet(
            projectPath = projectPath,
            owner = owner,
            repo = repo,
            defaultTarget = currentBranch,
            onCreated = {
                showCreateSheet = false
                loadPage(1)
            },
            onDismiss = { showCreateSheet = false }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun CreateReleaseSheet(
    projectPath: String,
    owner: String,
    repo: String,
    defaultTarget: String,
    onCreated: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var localTags by remember { mutableStateOf<List<String>>(emptyList()) }
    var tagName by remember { mutableStateOf("") }
    var target by remember { mutableStateOf(defaultTarget) }
    var title by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    var autoGenerateNotes by remember { mutableStateOf(true) }
    var isDraft by remember { mutableStateOf(false) }
    var isPrerelease by remember { mutableStateOf(false) }
    var isSubmitting by remember { mutableStateOf(false) }

    LaunchedEffect(projectPath) {
        if (projectPath.isBlank()) return@LaunchedEffect
        ExecutorProvider.getInstance().runOnIo {
            val gitRepo = GitRepository()
            val tags = try {
                gitRepo.openRepository(File(projectPath))
                gitRepo.listTags().map { it.name }
            } catch (_: Exception) {
                emptyList()
            } finally {
                gitRepo.close()
            }
            ExecutorProvider.getInstance().runOnMain { localTags = tags }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = colors.bgSurface,
        sheetMaxWidth = resolveGitHubSheetMaxWidth(),
        tonalElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(text = stringResource(R.string.vcode_github_releases_new), style = typography.modalTitle, color = colors.textPrimary)
            if (localTags.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    localTags.take(10).forEach { tag ->
                        GitHubFilterChip(
                            label = tag,
                            selected = tagName == tag,
                            onClick = {
                                tagName = tag
                                if (title.isBlank()) title = tag
                            },
                            role = Role.RadioButton,
                            enabled = !isSubmitting
                        )
                    }
                }
            }
            VCodeTextField(value = tagName, onValueChange = { tagName = it }, placeholder = stringResource(R.string.vcode_github_releases_tag_hint), singleLine = true, containerColor = colors.bgCard)
            VCodeTextField(value = target, onValueChange = { target = it }, placeholder = stringResource(R.string.vcode_github_releases_target_hint), singleLine = true, containerColor = colors.bgCard)
            VCodeTextField(value = title, onValueChange = { title = it }, placeholder = stringResource(R.string.vcode_github_title_hint), singleLine = true, containerColor = colors.bgCard)
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.bgCard,
                border = BorderStroke(1.dp, colors.outline),
                shadowElevation = 0.dp,
                modifier = Modifier.fillMaxWidth().heightIn(min = 84.dp)
            ) {
                Box(modifier = Modifier.padding(12.dp)) {
                    if (body.isEmpty()) Text(text = stringResource(R.string.vcode_github_body_hint), style = typography.description, color = colors.textHint)
                    BasicTextField(value = body, onValueChange = { body = it }, textStyle = typography.description.copy(color = colors.textPrimary), cursorBrush = SolidColor(colors.accentPrimary), modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp))
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .clickable(enabled = !isSubmitting, role = Role.Switch) { autoGenerateNotes = !autoGenerateNotes },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = stringResource(R.string.vcode_github_releases_generate_notes), style = typography.description, color = colors.textPrimary, modifier = Modifier.weight(1f))
                VCodeSwitch(checked = autoGenerateNotes, enabled = !isSubmitting, onCheckedChange = { autoGenerateNotes = it })
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .clickable(enabled = !isSubmitting, role = Role.Switch) { isDraft = !isDraft },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = stringResource(R.string.vcode_github_state_draft), style = typography.description, color = colors.textPrimary, modifier = Modifier.weight(1f))
                VCodeSwitch(checked = isDraft, enabled = !isSubmitting, onCheckedChange = { isDraft = it })
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .clickable(enabled = !isSubmitting, role = Role.Switch) { isPrerelease = !isPrerelease },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = stringResource(R.string.vcode_github_releases_prerelease), style = typography.description, color = colors.textPrimary, modifier = Modifier.weight(1f))
                VCodeSwitch(checked = isPrerelease, enabled = !isSubmitting, onCheckedChange = { isPrerelease = it })
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                VCodeTextButton(text = stringResource(EditorUiR.string.vcode_action_cancel), onClick = onDismiss)
                Spacer(modifier = Modifier.width(8.dp))
                VCodePrimaryButton(
                    text = stringResource(R.string.vcode_github_create_btn),
                    enabled = !isSubmitting && tagName.isNotBlank(),
                    useTextButtonTypography = true,
                    onClick = {
                        isSubmitting = true
                        val appCtx = context.applicationContext
                        ExecutorProvider.getInstance().runOnIo {
                            runCatching {
                                GitHubReleaseService().createRelease(
                                    GitCredentialStore().getToken(appCtx).orEmpty(),
                                    owner, repo, tagName, target, title, body, isDraft, isPrerelease, autoGenerateNotes
                                )
                            }.onSuccess {
                                ExecutorProvider.getInstance().runOnMain {
                                    isSubmitting = false
                                    onCreated()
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
