package com.cocode.vcode.ide.ui.git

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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.git.core.GitRepository
import com.cocode.vcode.ide.git.model.BlameLine
import com.cocode.vcode.ide.git.model.BlameResult
import com.cocode.vcode.ide.ui.base.BaseActivity
import com.cocode.vcode.ide.ui.commitdetails.CommitDetailsActivity
import com.cocode.vcode.ide.ui.editor.EditorActivity
import com.cocode.vcode.ide.ui.git.compose.GitUiLogic
import com.cocode.vcode.ide.ui.settings.components.VCodeEmptyState
import com.cocode.vcode.ide.utils.DateUtils
import com.cocode.vcode.ide.utils.ExecutorProvider
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import java.io.File
import java.util.Date

/**
 * Zero-XML Jetpack Compose screen rendering bounded line-by-line Git blame attribution
 * with commit-group continuation bars and tap-through to commit details or the editor line.
 */
class GitBlameActivity : BaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val projectPath = intent.getStringExtra(EXTRA_PROJECT_PATH).orEmpty()
        val relPath = intent.getStringExtra(EXTRA_FILE_PATH).orEmpty()
        if (projectPath.isBlank() || relPath.isBlank()) {
            finish()
            return
        }

        val targetFile = File(projectPath, relPath)
        val fileName = targetFile.name

        setContent {
            VCodeTheme {
                GitBlameRoot(
                    projectPath = projectPath,
                    relPath = relPath,
                    fileName = fileName,
                    onBackClick = { finish() },
                    onCommitClick = { line ->
                        if (line.commitSha.isNotBlank()) {
                            val detailsIntent = Intent(this, CommitDetailsActivity::class.java).apply {
                                putExtra("project_path", projectPath)
                                putExtra("commit_sha", line.commitSha)
                                putExtra("commit_msg", line.shortSha)
                                putExtra("commit_author", line.authorName)
                                putExtra(
                                    "commit_time",
                                    if (line.timestampMillis > 0L) DateUtils.formatDate(Date(line.timestampMillis)) else ""
                                )
                            }
                            startActivity(detailsIntent)
                        }
                    },
                    onOpenLineInEditor = { lineNumber ->
                        if (targetFile.exists()) {
                            val editorIntent = Intent(this, EditorActivity::class.java).apply {
                                putExtra(EditorActivity.EXTRA_OPEN_FILE_PATH, targetFile.absolutePath)
                                putExtra(EditorActivity.EXTRA_LINE_NUMBER, lineNumber)
                                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                            }
                            startActivity(editorIntent)
                            finish()
                        }
                    }
                )
            }
        }
    }

    companion object {
        const val EXTRA_PROJECT_PATH = "extra_project_path"
        const val EXTRA_FILE_PATH = "extra_file_path"

        @JvmStatic
        fun newIntent(context: Context, projectPath: String, relPath: String): Intent {
            return Intent(context, GitBlameActivity::class.java).apply {
                putExtra(EXTRA_PROJECT_PATH, projectPath)
                putExtra(EXTRA_FILE_PATH, relPath)
            }
        }
    }
}

@Composable
private fun GitBlameRoot(
    projectPath: String,
    relPath: String,
    fileName: String,
    onBackClick: () -> Unit,
    onCommitClick: (BlameLine) -> Unit,
    onOpenLineInEditor: (Int) -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    var isLoading by remember { mutableStateOf(true) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var blameResult by remember { mutableStateOf<BlameResult?>(null) }
    var githubFileUrl by remember { mutableStateOf<String?>(null) }
    val horizontalScrollState = rememberScrollState()
    val context = androidx.compose.ui.platform.LocalContext.current

    LaunchedEffect(projectPath, relPath) {
        isLoading = true
        errorText = null
        ExecutorProvider.getInstance().runOnIo {
            val repo = GitRepository()
            try {
                repo.openRepository(File(projectPath))
                val res = repo.getFileBlame(relPath)
                val url = GitUiLogic.buildGitHubFileUrl(repo.remoteUrl, repo.currentBranchName, relPath)
                ExecutorProvider.getInstance().runOnMain {
                    blameResult = res
                    githubFileUrl = url
                    isLoading = false
                }
            } catch (e: Exception) {
                ExecutorProvider.getInstance().runOnMain {
                    errorText = e.message
                    isLoading = false
                }
            } finally {
                repo.close()
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bgDeep)
            .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
    ) {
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
                        text = stringResource(R.string.vcode_git_blame),
                        style = typography.rowTitle.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = relPath.ifBlank { fileName },
                        style = typography.codeSmall,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                val url = githubFileUrl
                if (!url.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button) {
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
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

        val result = blameResult
        if (result?.isTruncated == true) {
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
                    text = stringResource(R.string.vcode_git_blame_truncated),
                    style = typography.description,
                    color = colors.accentWarning,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        }

        when {
            errorText != null -> {
                Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    VCodeEmptyState(
                        iconRes = EditorUiR.drawable.ic_triangle_exclamation,
                        title = stringResource(R.string.vcode_git_blame_failed),
                        description = errorText.orEmpty()
                    )
                }
            }
            result?.isBinary == true -> {
                Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    VCodeEmptyState(
                        iconRes = EditorUiR.drawable.ic_file_lines,
                        title = stringResource(R.string.vcode_git_blame_binary_title),
                        description = stringResource(R.string.vcode_git_blame_binary_desc)
                    )
                }
            }
            result == null || result.lines.isEmpty() -> {
                if (!isLoading) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        VCodeEmptyState(
                            iconRes = EditorUiR.drawable.ic_clock_rotate,
                            title = stringResource(R.string.vcode_git_blame_empty)
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
            else -> {
                val lines = result.lines
                val notCommittedLabel = stringResource(R.string.vcode_git_blame_not_committed)

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .horizontalScroll(horizontalScrollState)
                ) {
                    LazyColumn(
                        modifier = Modifier.width(maxOf(420.dp, 980.dp)),
                        contentPadding = PaddingValues(vertical = 6.dp)
                    ) {
                        itemsIndexed(lines, key = { _, line -> line.lineNumber }) { index, line ->
                            val prevSha = if (index > 0) lines[index - 1].commitSha else null
                            val isSameCommitGroup = prevSha != null && prevSha == line.commitSha
                            val tintRow = if (index > 0 && !isSameCommitGroup) {
                                colors.bgCard
                            } else {
                                Color.Transparent
                            }
                            val accentBar = if (line.commitSha.isBlank()) {
                                colors.accentWarning
                            } else if ((line.commitSha.hashCode() and 1) == 0) {
                                colors.accentPrimary
                            } else {
                                colors.accentSuccess
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(if (isSameCommitGroup) Color.Transparent else tintRow.copy(alpha = 0.35f))
                                    .padding(horizontal = 8.dp, vertical = 1.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                // Blame gutter
                                Row(
                                    modifier = Modifier
                                        .width(152.dp)
                                        .clickable(enabled = line.commitSha.isNotBlank()) { onCommitClick(line) }
                                        .padding(end = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .width(3.dp)
                                            .height(18.dp)
                                            .background(accentBar.copy(alpha = if (isSameCommitGroup) 0.35f else 0.9f))
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    if (!isSameCommitGroup) {
                                        val label = if (line.commitSha.isBlank()) {
                                            notCommittedLabel
                                        } else {
                                            val authorShort = line.authorName.take(10)
                                            "${line.shortSha} $authorShort"
                                        }
                                        Text(
                                            text = label,
                                            style = typography.codeSmall,
                                            color = if (line.commitSha.isBlank()) colors.accentWarning else colors.textSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                    } else {
                                        Spacer(modifier = Modifier.weight(1f))
                                    }
                                }

                                Text(
                                    text = line.lineNumber.toString(),
                                    style = typography.codeSmall,
                                    color = colors.textHint,
                                    textAlign = TextAlign.End,
                                    maxLines = 1,
                                    modifier = Modifier
                                        .width(38.dp)
                                        .clickable { onOpenLineInEditor(line.lineNumber) }
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = line.lineContent,
                                    style = typography.codeSmall,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    modifier = Modifier.clickable { onOpenLineInEditor(line.lineNumber) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
