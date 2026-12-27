package com.cocode.vcode.ide.ui.diff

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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.git.core.GitRepository
import com.cocode.vcode.ide.git.model.GitFileItem
import com.cocode.vcode.ide.ui.base.BaseActivity
import com.cocode.vcode.ide.ui.dialogs.ConfirmDialogConfig
import com.cocode.vcode.ide.ui.dialogs.UnifiedConfirmDialog
import com.cocode.vcode.ide.ui.editor.EditorActivity
import com.cocode.vcode.ide.ui.git.GitBlameActivity
import com.cocode.vcode.ide.ui.git.compose.GitUiLogic
import com.cocode.vcode.ide.ui.git.compose.observeAsComposeState
import com.cocode.vcode.ide.ui.settings.components.VCodeEmptyState
import com.cocode.vcode.ide.ui.sheets.git.FileHistoryBottomSheet
import com.cocode.vcode.ide.utils.ExecutorProvider
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import kotlinx.coroutines.launch
import java.io.File

private const val MAX_DISPLAY_LINE_CHARS = 4096

/**
 * Zero-XML Jetpack Compose diff viewer using a virtualized `LazyColumn`, bounded word-level
 * LCS highlights, hunk navigation, binary detection, and tap-to-jump into `EditorActivity`.
 */
class DiffViewerActivity : BaseActivity() {

    private lateinit var viewModel: DiffViewerViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val projectPath = intent.getStringExtra(EXTRA_PROJECT_PATH)
        val filePath = intent.getStringExtra(EXTRA_FILE_PATH)
        val fileName = intent.getStringExtra(EXTRA_FILE_NAME)
        val isStaged = intent.getBooleanExtra(EXTRA_IS_STAGED, false)
        val commitSha = intent.getStringExtra(EXTRA_COMMIT_SHA)
        val oldRef = intent.getStringExtra(EXTRA_OLD_REF)
        val newRef = intent.getStringExtra(EXTRA_NEW_REF)
        val stashIndex = intent.getIntExtra(EXTRA_STASH_INDEX, -1)
        val rawDiff = intent.getStringExtra(EXTRA_RAW_DIFF)
        val rawSubtitle = intent.getStringExtra(EXTRA_SUBTITLE)

        viewModel = ViewModelProvider(this)[DiffViewerViewModel::class.java]
        viewModel.errorMessage.observe(this) { err ->
            if (!err.isNullOrBlank()) {
                Toast.makeText(this, err, Toast.LENGTH_SHORT).show()
            }
        }
        viewModel.hunkMutated.observe(this) { mutated ->
            if (mutated == true) {
                setResult(RESULT_OK)
            }
        }

        val isRawDiffMode = rawDiff != null
        val isWorkingTreeDiff = !isRawDiffMode && stashIndex < 0 && commitSha.isNullOrBlank() && oldRef.isNullOrBlank() && newRef.isNullOrBlank() && !projectPath.isNullOrBlank() && !filePath.isNullOrBlank()
        val canInspectFileHistory = !isRawDiffMode && stashIndex < 0 && !projectPath.isNullOrBlank() && !filePath.isNullOrBlank()

        if (savedInstanceState == null) {
            when {
                isRawDiffMode -> viewModel.loadRawDiff(rawDiff)
                stashIndex >= 0 -> viewModel.loadStashDiff(projectPath, stashIndex)
                else -> viewModel.loadDiff(projectPath, filePath, isStaged, commitSha, oldRef, newRef)
            }
        }

        val targetFile = if (!isRawDiffMode && stashIndex < 0 && !projectPath.isNullOrBlank() && !filePath.isNullOrBlank()) {
            File(projectPath, filePath)
        } else null
        val canOpenInEditor = targetFile != null && targetFile.exists()

        val displayName = when {
            stashIndex >= 0 -> "stash@{$stashIndex}"
            !fileName.isNullOrBlank() -> fileName
            else -> filePath.orEmpty()
        }
        val subtitle = when {
            !rawSubtitle.isNullOrBlank() -> rawSubtitle
            stashIndex >= 0 -> getString(R.string.vcode_git_stash_preview_diff)
            !oldRef.isNullOrBlank() && !newRef.isNullOrBlank() -> {
                val shortOld = oldRef.removePrefix("refs/heads/")
                val shortNew = newRef.removePrefix("refs/remotes/")
                "$shortOld \u2192 $shortNew \u2022 ${filePath.orEmpty()}"
            }
            !commitSha.isNullOrBlank() -> {
                "${commitSha.take(7)} \u2022 ${filePath.orEmpty()}"
            }
            else -> filePath.orEmpty()
        }

        setContent {
            VCodeTheme {
                var showFileHistory by remember { mutableStateOf(false) }
                var githubFileUrl by remember { mutableStateOf<String?>(null) }

                LaunchedEffect(projectPath, filePath, commitSha) {
                    if (stashIndex >= 0 || projectPath.isNullOrBlank() || filePath.isNullOrBlank()) return@LaunchedEffect
                    ExecutorProvider.getInstance().runOnIo {
                        val repo = GitRepository()
                        val url = try {
                            repo.openRepository(File(projectPath))
                            val ref = if (!commitSha.isNullOrBlank()) commitSha else repo.currentBranchName
                            GitUiLogic.buildGitHubFileUrl(repo.remoteUrl, ref, filePath)
                        } catch (_: Exception) {
                            null
                        } finally {
                            repo.close()
                        }
                        ExecutorProvider.getInstance().runOnMain { githubFileUrl = url }
                    }
                }

                DiffViewerRoot(
                    viewModel = viewModel,
                    title = displayName,
                    subtitle = subtitle,
                    canOpenInEditor = canOpenInEditor,
                    isWorkingTreeDiff = isWorkingTreeDiff,
                    isStagedDiff = isStaged,
                    canInspectFile = canInspectFileHistory,
                    githubFileUrl = githubFileUrl,
                    onBackClick = { finish() },
                    onOpenOnGitHub = {
                        val url = githubFileUrl
                        if (!url.isNullOrBlank()) {
                            runCatching {
                                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                            }.onFailure {
                                Toast.makeText(this, R.string.vcode_could_not_open_url, Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    onOpenFileHistory = { showFileHistory = true },
                    onOpenBlame = {
                        if (!projectPath.isNullOrBlank() && !filePath.isNullOrBlank()) {
                            startActivity(GitBlameActivity.newIntent(this, projectPath, filePath))
                        }
                    },
                    onStageHunk = { hunkIdx ->
                        viewModel.stageHunk(projectPath, filePath, hunkIdx, isStaged)
                    },
                    onUnstageHunk = { hunkIdx ->
                        viewModel.unstageHunk(projectPath, filePath, hunkIdx, isStaged)
                    },
                    onDiscardHunk = { hunkIdx ->
                        val confirm = ConfirmDialogConfig(
                            "discard_hunk_confirm",
                            getString(R.string.vcode_git_hunk_discard_title),
                            getString(R.string.vcode_git_hunk_discard_desc),
                            getString(R.string.vcode_git_hunk_discard),
                            getString(EditorUiR.string.vcode_action_cancel),
                            true,
                            EditorUiR.drawable.ic_triangle_exclamation
                        )
                        UnifiedConfirmDialog.newInstance(confirm)
                            .setOnConfirmListener {
                                viewModel.discardHunk(projectPath, filePath, hunkIdx, isStaged)
                            }
                            .show(supportFragmentManager, "UnifiedConfirmDialog")
                    },
                    onOpenLineInEditor = { lineNumber ->
                        if (targetFile != null && targetFile.exists()) {
                            val editorIntent = Intent(this, EditorActivity::class.java).apply {
                                putExtra(EditorActivity.EXTRA_OPEN_FILE_PATH, targetFile.absolutePath)
                                if (lineNumber > 0) {
                                    putExtra(EditorActivity.EXTRA_LINE_NUMBER, lineNumber)
                                }
                                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                            }
                            startActivity(editorIntent)
                            finish()
                        }
                    }
                )

                if (showFileHistory && !projectPath.isNullOrBlank() && !filePath.isNullOrBlank()) {
                    FileHistoryBottomSheet(
                        projectPath = projectPath,
                        relPath = filePath,
                        onDismiss = { showFileHistory = false }
                    )
                }
            }
        }
    }

    companion object {
        const val EXTRA_PROJECT_PATH = "extra_project_path"
        const val EXTRA_FILE_PATH = "extra_file_path"
        const val EXTRA_FILE_NAME = "extra_file_name"
        const val EXTRA_IS_STAGED = "extra_is_staged"
        const val EXTRA_COMMIT_SHA = "extra_commit_sha"
        const val EXTRA_OLD_REF = "extra_old_ref"
        const val EXTRA_NEW_REF = "extra_new_ref"
        const val EXTRA_STASH_INDEX = "extra_stash_index"
        const val EXTRA_RAW_DIFF = "extra_raw_diff"
        const val EXTRA_SUBTITLE = "extra_subtitle"

        @JvmStatic
        fun newRawDiffIntent(
            context: Context,
            filePath: String,
            subtitle: String,
            rawPatch: String
        ): Intent {
            return Intent(context, DiffViewerActivity::class.java).apply {
                putExtra(EXTRA_FILE_PATH, filePath)
                putExtra(EXTRA_FILE_NAME, File(filePath).name)
                putExtra(EXTRA_SUBTITLE, subtitle)
                putExtra(EXTRA_RAW_DIFF, rawPatch)
            }
        }

        @JvmStatic
        fun newStashIntent(context: Context, projectPath: String?, stashIndex: Int): Intent {
            return Intent(context, DiffViewerActivity::class.java).apply {
                putExtra(EXTRA_PROJECT_PATH, projectPath)
                putExtra(EXTRA_STASH_INDEX, stashIndex)
            }
        }

        @JvmStatic
        fun newIntent(context: Context, projectPath: String?, item: GitFileItem): Intent {
            return Intent(context, DiffViewerActivity::class.java).apply {
                putExtra(EXTRA_PROJECT_PATH, projectPath)
                putExtra(EXTRA_FILE_PATH, item.path)
                putExtra(EXTRA_FILE_NAME, item.fileName)
                putExtra(EXTRA_IS_STAGED, item.isStaged)
            }
        }

        @JvmStatic
        fun newIntent(context: Context, projectPath: String?, commitSha: String?, item: GitFileItem): Intent {
            return Intent(context, DiffViewerActivity::class.java).apply {
                putExtra(EXTRA_PROJECT_PATH, projectPath)
                putExtra(EXTRA_COMMIT_SHA, commitSha)
                putExtra(EXTRA_FILE_PATH, item.path)
                putExtra(EXTRA_FILE_NAME, item.fileName)
                putExtra(EXTRA_IS_STAGED, item.isStaged)
            }
        }

        @JvmStatic
        fun newIntent(
            context: Context,
            projectPath: String?,
            oldRef: String?,
            newRef: String?,
            item: GitFileItem
        ): Intent {
            return Intent(context, DiffViewerActivity::class.java).apply {
                putExtra(EXTRA_PROJECT_PATH, projectPath)
                putExtra(EXTRA_OLD_REF, oldRef)
                putExtra(EXTRA_NEW_REF, newRef)
                putExtra(EXTRA_FILE_PATH, item.path)
                putExtra(EXTRA_FILE_NAME, item.fileName)
                putExtra(EXTRA_IS_STAGED, item.isStaged)
            }
        }
    }
}

@Composable
private fun DiffViewerRoot(
    viewModel: DiffViewerViewModel,
    title: String,
    subtitle: String,
    canOpenInEditor: Boolean,
    isWorkingTreeDiff: Boolean,
    isStagedDiff: Boolean,
    canInspectFile: Boolean,
    githubFileUrl: String?,
    onBackClick: () -> Unit,
    onOpenOnGitHub: () -> Unit,
    onOpenFileHistory: () -> Unit,
    onOpenBlame: () -> Unit,
    onStageHunk: (Int) -> Unit,
    onUnstageHunk: (Int) -> Unit,
    onDiscardHunk: (Int) -> Unit,
    onOpenLineInEditor: (Int) -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    val isLoading by viewModel.isLoading.observeAsComposeState(false)
    val renderData by viewModel.diffRenderData.observeAsComposeState(null)
    val isBinary by viewModel.isBinaryFile.observeAsComposeState(false)
    val isTruncated by viewModel.isTruncated.observeAsComposeState(false)
    val additions by viewModel.addedLineCount.observeAsComposeState(0)
    val deletions by viewModel.deletedLineCount.observeAsComposeState(0)

    val listState = rememberLazyListState()
    val horizontalScrollState = rememberScrollState()
    val scope = rememberCoroutineScope()
    var currentHunkPointer by remember(renderData) { mutableIntStateOf(0) }
    val hunkIndices = renderData?.hunkIndices.orEmpty()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bgDeep)
            .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
    ) {
        // Header bar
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

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = typography.rowTitle.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (subtitle.isNotBlank()) {
                        Text(
                            text = subtitle,
                            style = typography.codeSmall,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (additions > 0 || deletions > 0) {
                    Spacer(modifier = Modifier.width(6.dp))
                    DiffStatsPill(additions = additions, deletions = deletions)
                }

                if (hunkIndices.size > 1) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button) {
                                currentHunkPointer = (currentHunkPointer - 1 + hunkIndices.size) % hunkIndices.size
                                scope.launch { listState.animateScrollToItem(hunkIndices[currentHunkPointer]) }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(id = EditorUiR.drawable.ic_chevron_down),
                            contentDescription = stringResource(R.string.vcode_diff_prev_hunk),
                            tint = colors.textSecondary,
                            modifier = Modifier
                                .size(16.dp)
                                .rotate(180f)
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button) {
                                currentHunkPointer = (currentHunkPointer + 1) % hunkIndices.size
                                scope.launch { listState.animateScrollToItem(hunkIndices[currentHunkPointer]) }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(id = EditorUiR.drawable.ic_chevron_down),
                            contentDescription = stringResource(R.string.vcode_diff_next_hunk),
                            tint = colors.textSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                if (canInspectFile) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button, onClick = onOpenFileHistory),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(id = EditorUiR.drawable.ic_clock_rotate),
                            contentDescription = stringResource(R.string.vcode_git_file_history),
                            tint = colors.textSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button, onClick = onOpenBlame),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_user_pen),
                            contentDescription = stringResource(R.string.vcode_git_blame),
                            tint = colors.textSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                if (!githubFileUrl.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button, onClick = onOpenOnGitHub),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_arrow_up_right_from_square),
                            contentDescription = stringResource(R.string.vcode_git_open_on_github),
                            tint = colors.accentPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                if (canOpenInEditor) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button) { onOpenLineInEditor(-1) },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(id = EditorUiR.drawable.ic_pen),
                            contentDescription = stringResource(R.string.vcode_diff_open_in_editor),
                            tint = colors.accentPrimary,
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

        if (isTruncated) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                shape = RoundedCornerShape(10.dp),
                color = colors.accentWarning.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, colors.accentWarning.copy(alpha = 0.35f)),
                tonalElevation = 0.dp
            ) {
                Text(
                    text = stringResource(R.string.vcode_diff_truncated_banner),
                    style = typography.description,
                    color = colors.accentWarning,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        }

        when {
            isBinary -> {
                Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    VCodeEmptyState(
                        iconRes = EditorUiR.drawable.ic_file_lines,
                        title = stringResource(R.string.vcode_diff_binary_title),
                        description = stringResource(R.string.vcode_diff_binary_desc)
                    )
                }
            }
            renderData == null || renderData?.lines.isNullOrEmpty() -> {
                if (!isLoading) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        VCodeEmptyState(
                            iconRes = EditorUiR.drawable.ic_file_lines,
                            title = stringResource(R.string.vcode_diff_no_changes_title),
                            description = stringResource(R.string.vcode_diff_no_changes_desc)
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
            else -> {
                val lines = renderData?.lines.orEmpty()
                val addedBg = colorResource(EditorUiR.color.vcode_diff_added_bg)
                val addedWordBg = colorResource(EditorUiR.color.vcode_diff_added_word_bg)
                val addedText = colorResource(EditorUiR.color.vcode_diff_added_text)
                val removedBg = colorResource(EditorUiR.color.vcode_diff_removed_bg)
                val removedWordBg = colorResource(EditorUiR.color.vcode_diff_removed_word_bg)
                val removedText = colorResource(EditorUiR.color.vcode_diff_removed_text)
                val hunkBg = colorResource(EditorUiR.color.vcode_diff_hunk_bg)

                val hunkIndexByLine = remember(hunkIndices) {
                    hunkIndices.withIndex().associate { (hunkIdx, lineIdx) -> lineIdx to hunkIdx }
                }
                val showHunkActions = isWorkingTreeDiff && !isBinary && !isTruncated

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .horizontalScroll(horizontalScrollState)
                ) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.width(maxOf(420.dp, 960.dp)),
                        contentPadding = PaddingValues(vertical = 6.dp)
                    ) {
                        itemsIndexed(
                            items = lines,
                            key = { index, _ -> index }
                        ) { index, item ->
                            val hunkIdx = if (showHunkActions && item.type == DiffViewerViewModel.DiffLineType.HUNK_HEADER) {
                                hunkIndexByLine[index] ?: -1
                            } else {
                                -1
                            }
                            DiffLineRow(
                                item = item,
                                addedBg = addedBg,
                                addedWordBg = addedWordBg,
                                addedText = addedText,
                                removedBg = removedBg,
                                removedWordBg = removedWordBg,
                                removedText = removedText,
                                hunkBg = hunkBg,
                                canOpenInEditor = canOpenInEditor,
                                hunkIndex = hunkIdx,
                                isStagedDiff = isStagedDiff,
                                onStageHunk = onStageHunk,
                                onUnstageHunk = onUnstageHunk,
                                onDiscardHunk = onDiscardHunk,
                                onClick = {
                                    if (canOpenInEditor && item.newLineNumber > 0) {
                                        onOpenLineInEditor(item.newLineNumber)
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiffStatsPill(additions: Int, deletions: Int) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = colors.bgElevated,
        border = BorderStroke(1.dp, colors.divider),
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (additions > 0) {
                Text(
                    text = "+$additions",
                    style = typography.codeBadge,
                    color = colorResource(EditorUiR.color.vcode_diff_added_text),
                    maxLines = 1
                )
            }
            if (deletions > 0) {
                Text(
                    text = "-$deletions",
                    style = typography.codeBadge,
                    color = colorResource(EditorUiR.color.vcode_diff_removed_text),
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun DiffLineRow(
    item: DiffViewerViewModel.DiffLineItem,
    addedBg: Color,
    addedWordBg: Color,
    addedText: Color,
    removedBg: Color,
    removedWordBg: Color,
    removedText: Color,
    hunkBg: Color,
    canOpenInEditor: Boolean,
    hunkIndex: Int,
    isStagedDiff: Boolean,
    onStageHunk: (Int) -> Unit,
    onUnstageHunk: (Int) -> Unit,
    onDiscardHunk: (Int) -> Unit,
    onClick: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    val rowBg = when (item.type) {
        DiffViewerViewModel.DiffLineType.ADDED -> addedBg
        DiffViewerViewModel.DiffLineType.REMOVED -> removedBg
        DiffViewerViewModel.DiffLineType.HUNK_HEADER -> hunkBg
        else -> Color.Transparent
    }
    val textColor = when (item.type) {
        DiffViewerViewModel.DiffLineType.ADDED -> addedText
        DiffViewerViewModel.DiffLineType.REMOVED -> removedText
        DiffViewerViewModel.DiffLineType.HUNK_HEADER -> colors.accentPrimary
        else -> colors.textSecondary
    }
    val wordBg = when (item.type) {
        DiffViewerViewModel.DiffLineType.ADDED -> addedWordBg
        DiffViewerViewModel.DiffLineType.REMOVED -> removedWordBg
        else -> Color.Transparent
    }

    val truncatedSuffix = if (item.rawLine.length > MAX_DISPLAY_LINE_CHARS) {
        stringResource(R.string.vcode_diff_line_truncated, item.rawLine.length)
    } else ""

    val annotatedText = remember(item, wordBg, truncatedSuffix) {
        buildAnnotatedDiffLine(item, wordBg, truncatedSuffix)
    }

    val clickableModifier = if (canOpenInEditor && item.newLineNumber > 0) {
        Modifier.clickable(onClick = onClick)
    } else {
        Modifier
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(rowBg)
            .then(clickableModifier)
            .padding(horizontal = 8.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (item.type == DiffViewerViewModel.DiffLineType.HUNK_HEADER) {
            Text(
                text = annotatedText,
                style = typography.codeSmall.copy(fontWeight = FontWeight.SemiBold),
                color = textColor,
                maxLines = 1,
                modifier = Modifier.padding(vertical = 4.dp)
            )
            if (hunkIndex >= 0) {
                Spacer(modifier = Modifier.width(12.dp))
                if (isStagedDiff) {
                    HunkActionPill(
                        text = stringResource(R.string.vcode_git_hunk_unstage),
                        color = colors.accentPrimary,
                        onClick = { onUnstageHunk(hunkIndex) }
                    )
                } else {
                    HunkActionPill(
                        text = stringResource(R.string.vcode_git_hunk_stage),
                        color = colors.accentSuccess,
                        onClick = { onStageHunk(hunkIndex) }
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    HunkActionPill(
                        text = stringResource(R.string.vcode_git_hunk_discard),
                        color = colors.accentError,
                        onClick = { onDiscardHunk(hunkIndex) }
                    )
                }
            }
        } else {
            Text(
                text = if (item.oldLineNumber > 0) item.oldLineNumber.toString() else "",
                style = typography.codeSmall,
                color = colors.textHint,
                textAlign = TextAlign.End,
                maxLines = 1,
                modifier = Modifier.width(38.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = if (item.newLineNumber > 0) item.newLineNumber.toString() else "",
                style = typography.codeSmall,
                color = colors.textHint,
                textAlign = TextAlign.End,
                maxLines = 1,
                modifier = Modifier.width(38.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = annotatedText,
                style = typography.codeSmall,
                color = textColor,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun HunkActionPill(
    text: String,
    color: Color,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(role = Role.Button, onClick = onClick),
        shape = RoundedCornerShape(6.dp),
        color = color.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.4f)),
        tonalElevation = 0.dp
    ) {
        Text(
            text = text,
            style = VCodeTheme.typography.codeBadge.copy(fontWeight = FontWeight.SemiBold),
            color = color,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

private fun buildAnnotatedDiffLine(
    item: DiffViewerViewModel.DiffLineItem,
    wordBgColor: Color,
    truncatedSuffix: String
): AnnotatedString {
    val raw = item.rawLine
    val display = if (raw.length > MAX_DISPLAY_LINE_CHARS) {
        raw.substring(0, MAX_DISPLAY_LINE_CHARS) + truncatedSuffix
    } else {
        raw
    }
    if (item.wordHighlights.isEmpty() || wordBgColor == Color.Transparent) {
        return AnnotatedString(display)
    }
    val bodyLimit = minOf(raw.length, MAX_DISPLAY_LINE_CHARS) - 1
    return buildAnnotatedString {
        append(display)
        for (range in item.wordHighlights) {
            val start = (range.start.coerceIn(0, bodyLimit)) + 1
            val end = (range.end.coerceIn(0, bodyLimit)) + 1
            if (end > start && end <= display.length) {
                addStyle(SpanStyle(background = wordBgColor), start, end)
            }
        }
    }
}
