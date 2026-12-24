package com.cocode.vcode.ide.ui.sheets.git

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.git.core.GitRepository
import com.cocode.vcode.ide.git.model.CommitItem
import com.cocode.vcode.ide.git.model.GitFileItem
import com.cocode.vcode.ide.ui.diff.DiffViewerActivity
import com.cocode.vcode.ide.ui.settings.components.VCodeEmptyState
import com.cocode.vcode.ide.ui.settings.components.VCodeTonalButton
import com.cocode.vcode.ide.utils.ExecutorProvider
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import java.io.File

private const val FILE_HISTORY_PAGE_SIZE = 30

/**
 * DialogFragment bridge so Java fragments (such as `FileTreeFragment`) can present
 * [FileHistoryBottomSheet] without embedding Compose inside their layout XML.
 */
class FileHistoryDialogFragment : DialogFragment() {

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val projectPath = arguments?.getString(ARG_PROJECT_PATH).orEmpty()
        val relPath = arguments?.getString(ARG_REL_PATH).orEmpty()
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VCodeTheme {
                    FileHistoryBottomSheet(
                        projectPath = projectPath,
                        relPath = relPath,
                        onDismiss = { dismissAllowingStateLoss() }
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.setBackgroundDrawableResource(android.R.color.transparent)
    }

    companion object {
        private const val ARG_PROJECT_PATH = "project_path"
        private const val ARG_REL_PATH = "rel_path"

        @JvmStatic
        fun show(fragmentManager: FragmentManager, projectPath: String, relPath: String) {
            val existing = fragmentManager.findFragmentByTag("FileHistoryDialog")
            if (existing != null) return
            FileHistoryDialogFragment().apply {
                arguments = Bundle().apply {
                    putString(ARG_PROJECT_PATH, projectPath)
                    putString(ARG_REL_PATH, relPath)
                }
            }.show(fragmentManager, "FileHistoryDialog")
        }
    }
}

/**
 * Zero-XML Compose modal bottom sheet showing paginated single-file commit history
 * and opening the commit's file diff when a row is tapped.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileHistoryBottomSheet(
    projectPath: String,
    relPath: String,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var commits by remember { mutableStateOf<List<CommitItem>>(emptyList()) }
    var hasMore by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(true) }
    var isLoadingMore by remember { mutableStateOf(false) }

    val loadPage: (Int) -> Unit = { skip ->
        if (skip == 0) isLoading = true else isLoadingMore = true
        ExecutorProvider.getInstance().runOnIo {
            val repo = GitRepository()
            try {
                repo.openRepository(File(projectPath))
                val page = repo.getFileHistoryPage(relPath, FILE_HISTORY_PAGE_SIZE, skip)
                ExecutorProvider.getInstance().runOnMain {
                    commits = if (skip == 0) page.commits else commits + page.commits
                    hasMore = page.hasMore()
                    isLoading = false
                    isLoadingMore = false
                }
            } catch (_: Exception) {
                ExecutorProvider.getInstance().runOnMain {
                    isLoading = false
                    isLoadingMore = false
                }
            } finally {
                repo.close()
            }
        }
    }

    LaunchedEffect(projectPath, relPath) {
        loadPage(0)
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
                .heightIn(min = 240.dp, max = 560.dp)
                .padding(horizontal = 16.dp)
                .padding(bottom = 20.dp)
        ) {
            Text(
                text = stringResource(R.string.vcode_git_file_history),
                style = typography.modalTitle,
                color = colors.textPrimary,
                maxLines = 1
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = relPath,
                style = typography.codeSmall,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(12.dp))

            when {
                isLoading -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(160.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(28.dp),
                            strokeWidth = 2.dp,
                            color = colors.accentPrimary
                        )
                    }
                }
                commits.isEmpty() -> {
                    VCodeEmptyState(
                        iconRes = EditorUiR.drawable.ic_clock_rotate,
                        title = stringResource(R.string.vcode_git_file_history_empty),
                        description = stringResource(R.string.vcode_git_file_history_empty_desc)
                    )
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(commits, key = { it.sha }) { item ->
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        val fileItem = GitFileItem(relPath, File(relPath).name, "M", false)
                                        context.startActivity(
                                            DiffViewerActivity.newIntent(context, projectPath, item.sha, fileItem)
                                        )
                                        onDismiss()
                                    },
                                shape = RoundedCornerShape(12.dp),
                                color = colors.bgCard,
                                border = BorderStroke(1.dp, colors.divider),
                                tonalElevation = 0.dp
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(colors.bgElevated)
                                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                text = item.shortSha.orEmpty(),
                                                style = typography.codeBadge,
                                                color = colors.accentPrimary
                                            )
                                        }
                                        Text(
                                            text = item.timestamp.orEmpty(),
                                            style = typography.badge,
                                            color = colors.textHint,
                                            maxLines = 1
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = item.message.orEmpty().lineSequence().firstOrNull().orEmpty(),
                                        style = typography.rowTitle.copy(fontWeight = FontWeight.Medium),
                                        color = colors.textPrimary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = item.author.orEmpty(),
                                        style = typography.description,
                                        color = colors.textSecondary,
                                        maxLines = 1
                                    )
                                }
                            }
                        }

                        if (hasMore) {
                            item(key = "load_more") {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (isLoadingMore) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            strokeWidth = 2.dp,
                                            color = colors.accentPrimary
                                        )
                                    } else {
                                        VCodeTonalButton(
                                            text = stringResource(R.string.vcode_git_load_older_commits),
                                            onClick = { loadPage(commits.size) },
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
    }
}
