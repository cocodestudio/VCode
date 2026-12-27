package com.cocode.vcode.ide.ui.commitdetails

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
import androidx.lifecycle.ViewModelProvider
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.git.model.GitFileItem
import com.cocode.vcode.ide.ui.base.BaseActivity
import com.cocode.vcode.ide.ui.dialogs.ConfirmDialogConfig
import com.cocode.vcode.ide.ui.dialogs.ResetCommitDialog
import com.cocode.vcode.ide.ui.dialogs.UnifiedConfirmDialog
import com.cocode.vcode.ide.ui.diff.DiffViewerActivity
import com.cocode.vcode.ide.ui.git.compose.GitStatusBadge
import com.cocode.vcode.ide.ui.git.compose.GitUiLogic
import com.cocode.vcode.ide.ui.git.compose.observeAsComposeState
import com.cocode.vcode.ide.ui.settings.components.VCodeEmptyState
import com.cocode.vcode.ide.ui.settings.components.VCodeOutlinedButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTonalButton
import com.cocode.vcode.ide.utils.ExecutorProvider
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

private val TabletBreakpoint = 600.dp
private val CardShape = RoundedCornerShape(16.dp)
private val PillShape = RoundedCornerShape(6.dp)

/**
 * Zero-XML Jetpack Compose screen displaying commit metadata, actions (revert/reset),
 * and the list of changed files with adaptive two-pane layout on tablets.
 */
class CommitDetailsActivity : BaseActivity() {

    private lateinit var viewModel: CommitDetailsViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val projectPath = intent.getStringExtra("project_path")
        val isReadOnly = intent.getBooleanExtra(EXTRA_READ_ONLY, false)

        viewModel = ViewModelProvider(this)[CommitDetailsViewModel::class.java]
        setupObservers()

        if (savedInstanceState == null) {
            viewModel.initialize(
                projectPath,
                intent.getStringExtra("commit_sha"),
                intent.getStringExtra("commit_msg"),
                intent.getStringExtra("commit_author"),
                intent.getStringExtra("commit_time")
            )
        }

        setContent {
            VCodeTheme {
                CommitDetailsRoot(
                    viewModel = viewModel,
                    isReadOnly = isReadOnly,
                    onBackClick = { finish() },
                    onFileClick = { item ->
                        val resolvedPath = projectPath
                            ?: viewModel.repository?.repoDir?.absolutePath
                        startActivity(
                            DiffViewerActivity.newIntent(
                                this,
                                resolvedPath,
                                viewModel.commitSha.value,
                                item
                            )
                        )
                    },
                    onRevertClick = { viewModel.revertCommit() },
                    onCherryPickClick = { viewModel.cherryPick() },
                    onCheckoutDetachedClick = {
                        val sha = viewModel.commitSha.value.orEmpty()
                        if (sha.isNotBlank()) {
                            val confirm = ConfirmDialogConfig(
                                "checkout_detached_confirm",
                                getString(R.string.vcode_git_action_checkout_detached),
                                getString(R.string.vcode_git_checkout_detached_confirm_desc, sha.take(7)),
                                getString(R.string.vcode_checkout_branch),
                                getString(EditorUiR.string.vcode_action_cancel),
                                false,
                                R.drawable.ic_code_commit
                            )
                            UnifiedConfirmDialog.newInstance(confirm)
                                .setOnConfirmListener { viewModel.checkoutDetached() }
                                .show(supportFragmentManager, "UnifiedConfirmDialog")
                        }
                    },
                    onResetClick = {
                        val sha = viewModel.commitSha.value
                        val msg = viewModel.commitMessage.value.orEmpty()
                        if (!sha.isNullOrBlank()) {
                            ResetCommitDialog.newInstance(sha, sha.take(7), msg)
                                .show(supportFragmentManager, "ResetCommitDialog")
                        }
                    }
                )
            }
        }
    }

    private fun setupObservers() {
        viewModel.commitChangesLoadError.observe(this) { failed ->
            if (failed == true) {
                Toast.makeText(this, R.string.vcode_failed_to_load_commit_changes, Toast.LENGTH_SHORT).show()
            }
        }
        viewModel.errorMessage.observe(this) { error ->
            if (!error.isNullOrBlank()) {
                Toast.makeText(this, error, Toast.LENGTH_LONG).show()
            }
        }
        viewModel.actionCompleted.observe(this) { completed ->
            if (completed == true) {
                finish()
            }
        }
    }

    companion object {
        const val EXTRA_READ_ONLY = "is_read_only"
    }
}

@Composable
private fun CommitDetailsRoot(
    viewModel: CommitDetailsViewModel,
    isReadOnly: Boolean,
    onBackClick: () -> Unit,
    onFileClick: (GitFileItem) -> Unit,
    onRevertClick: () -> Unit,
    onCherryPickClick: () -> Unit,
    onCheckoutDetachedClick: () -> Unit,
    onResetClick: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    val sha by viewModel.commitSha.observeAsComposeState("")
    val message by viewModel.commitMessage.observeAsComposeState("")
    val author by viewModel.commitAuthor.observeAsComposeState("")
    val timestamp by viewModel.commitTimestamp.observeAsComposeState("")
    val changedFiles by viewModel.commitChanges.observeAsComposeState(emptyList())
    val context = LocalContext.current
    var githubCommitUrl by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(sha) {
        if (sha.isNullOrBlank()) return@LaunchedEffect
        ExecutorProvider.getInstance().runOnIo {
            val remoteUrl = runCatching { viewModel.repository?.remoteUrl }.getOrNull()
            val url = GitUiLogic.buildGitHubCommitUrl(remoteUrl, sha)
            ExecutorProvider.getInstance().runOnMain { githubCommitUrl = url }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bgDeep)
            .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
    ) {
        // Header bar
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
                text = stringResource(R.string.vcode_commit_details_title),
                style = typography.modalTitle,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            val openUrl = githubCommitUrl
            if (!openUrl.isNullOrBlank()) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button) {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(openUrl)))
                            }.onFailure {
                                Toast.makeText(context, R.string.vcode_could_not_open_url, Toast.LENGTH_SHORT).show()
                            }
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
            }
        }
        HorizontalDivider(thickness = 1.dp, color = colors.divider)

        BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
            val isTwoPane = maxWidth >= TabletBreakpoint

            if (isTwoPane) {
                Row(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier
                            .weight(0.42f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CommitMetadataCard(
                            sha = sha.orEmpty(),
                            message = message.orEmpty(),
                            author = author.orEmpty(),
                            timestamp = timestamp.orEmpty()
                        )
                        if (!isReadOnly) {
                            CommitActionsCard(
                                onRevertClick = onRevertClick,
                                onCherryPickClick = onCherryPickClick,
                                onCheckoutDetachedClick = onCheckoutDetachedClick,
                                onResetClick = onResetClick
                            )
                        }
                    }

                    VerticalDivider(thickness = 1.dp, color = colors.divider)

                    ChangedFilesPane(
                        files = changedFiles.orEmpty(),
                        onFileClick = onFileClick,
                        modifier = Modifier
                            .weight(0.58f)
                            .fillMaxHeight()
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item(key = "metadata") {
                        CommitMetadataCard(
                            sha = sha.orEmpty(),
                            message = message.orEmpty(),
                            author = author.orEmpty(),
                            timestamp = timestamp.orEmpty()
                        )
                    }
                    if (!isReadOnly) {
                        item(key = "actions") {
                            CommitActionsCard(
                                onRevertClick = onRevertClick,
                                onCherryPickClick = onCherryPickClick,
                                onCheckoutDetachedClick = onCheckoutDetachedClick,
                                onResetClick = onResetClick
                            )
                        }
                    }
                    item(key = "files_header") {
                        Text(
                            text = stringResource(
                                R.string.vcode_commit_details_changed_files_count,
                                changedFiles.orEmpty().size
                            ),
                            style = typography.sectionHeader,
                            color = colors.textSecondary,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                    val list = changedFiles.orEmpty()
                    if (list.isEmpty()) {
                        item(key = "empty_files") {
                            VCodeEmptyState(
                                iconRes = EditorUiR.drawable.ic_file_lines,
                                title = stringResource(R.string.vcode_commit_details_no_files)
                            )
                        }
                    } else {
                        item(key = "files_card") {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = CardShape,
                                color = colors.bgCard,
                                border = BorderStroke(1.dp, colors.divider),
                                tonalElevation = 0.dp
                            ) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    list.forEachIndexed { index, file ->
                                        if (index > 0) {
                                            HorizontalDivider(
                                                thickness = 1.dp,
                                                color = colors.divider,
                                                modifier = Modifier.padding(start = 50.dp)
                                            )
                                        }
                                        CommitChangedFileRow(
                                            item = file,
                                            onClick = { onFileClick(file) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CommitMetadataCard(
    sha: String,
    message: String,
    author: String,
    timestamp: String
) {
    val context = LocalContext.current
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    val (subject, body) = remember(message) {
        val trimmed = message.trim()
        val newlineIdx = trimmed.indexOf('\n')
        if (newlineIdx >= 0) {
            trimmed.substring(0, newlineIdx).trim() to trimmed.substring(newlineIdx + 1).trim()
        } else {
            trimmed to ""
        }
    }

    val monogram = remember(author) {
        author.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = CardShape,
        color = colors.bgCard,
        border = BorderStroke(1.dp, colors.divider),
        tonalElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (sha.isNotBlank()) {
                Row(
                    modifier = Modifier
                        .clip(PillShape)
                        .background(colors.bgElevated)
                        .clickable(role = Role.Button) {
                            val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cb?.setPrimaryClip(ClipData.newPlainText("Commit SHA", sha))
                            Toast.makeText(context, R.string.vcode_commit_sha_copied, Toast.LENGTH_SHORT).show()
                        }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = sha.take(7),
                        style = typography.codeBadge,
                        color = colors.accentPrimary,
                        maxLines = 1
                    )
                    Icon(
                        painter = painterResource(id = EditorUiR.drawable.ic_copy),
                        contentDescription = stringResource(R.string.vcode_git_action_copy_sha),
                        tint = colors.textSecondary,
                        modifier = Modifier.size(12.dp)
                    )
                }
            }

            Text(
                text = subject,
                style = typography.dialogTitle,
                color = colors.textPrimary
            )

            if (body.isNotEmpty()) {
                Text(
                    text = body,
                    style = typography.body,
                    color = colors.textSecondary
                )
            }

            HorizontalDivider(thickness = 1.dp, color = colors.divider)

            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(colors.primaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = monogram,
                        style = typography.button.copy(fontWeight = FontWeight.Bold),
                        color = colors.onPrimaryContainer
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = author,
                        style = typography.rowTitle,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (timestamp.isNotBlank()) {
                        Text(
                            text = timestamp,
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

@Composable
private fun CommitActionsCard(
    onRevertClick: () -> Unit,
    onCherryPickClick: () -> Unit,
    onCheckoutDetachedClick: () -> Unit,
    onResetClick: () -> Unit
) {
    val colors = VCodeTheme.colors
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = CardShape,
        color = colors.bgCard,
        border = BorderStroke(1.dp, colors.divider),
        tonalElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                VCodeTonalButton(
                    text = stringResource(R.string.vcode_git_action_revert),
                    onClick = onRevertClick,
                    modifier = Modifier.weight(1f)
                )
                VCodeOutlinedButton(
                    text = stringResource(R.string.vcode_git_action_reset_to_here),
                    onClick = onResetClick,
                    modifier = Modifier.weight(1f)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                VCodeTonalButton(
                    text = stringResource(R.string.vcode_git_action_cherry_pick),
                    onClick = onCherryPickClick,
                    modifier = Modifier.weight(1f)
                )
                VCodeOutlinedButton(
                    text = stringResource(R.string.vcode_git_action_checkout_detached),
                    onClick = onCheckoutDetachedClick,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun ChangedFilesPane(
    files: List<GitFileItem>,
    onFileClick: (GitFileItem) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    Column(modifier = modifier.padding(16.dp)) {
        Text(
            text = stringResource(R.string.vcode_commit_details_changed_files_count, files.size),
            style = typography.sectionHeader,
            color = colors.textSecondary
        )
        Spacer(modifier = Modifier.height(10.dp))
        if (files.isEmpty()) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                VCodeEmptyState(
                    iconRes = EditorUiR.drawable.ic_file_lines,
                    title = stringResource(R.string.vcode_commit_details_no_files)
                )
            }
        } else {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = CardShape,
                color = colors.bgCard,
                border = BorderStroke(1.dp, colors.divider),
                tonalElevation = 0.dp
            ) {
                LazyColumn(modifier = Modifier.fillMaxWidth()) {
                    itemsIndexed(files, key = { _, item -> "${item.status}_${item.path}" }) { index, file ->
                        if (index > 0) {
                            HorizontalDivider(
                                thickness = 1.dp,
                                color = colors.divider,
                                modifier = Modifier.padding(start = 50.dp)
                            )
                        }
                        CommitChangedFileRow(
                            item = file,
                            onClick = { onFileClick(file) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CommitChangedFileRow(
    item: GitFileItem,
    onClick: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val parentPath = remember(item.path) {
        val raw = item.path.orEmpty()
        val slash = raw.lastIndexOf('/')
        if (slash > 0) raw.substring(0, slash) else ""
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 52.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        GitStatusBadge(statusCode = item.status.orEmpty(), isStaged = false)
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.fileName.orEmpty(),
                style = typography.rowTitle,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (parentPath.isNotEmpty()) {
                Spacer(modifier = Modifier.height(1.dp))
                Text(
                    text = parentPath,
                    style = typography.codeSmall,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
