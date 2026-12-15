package com.cocode.vcode.ide.ui.sheets.git

import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.rememberNestedScrollInteropConnection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentManager
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.git.core.GitRepository
import com.cocode.vcode.ide.git.core.GitWorkspaceSyncHelper
import com.cocode.vcode.ide.ui.sheets.BaseBottomSheetDialogFragment
import com.cocode.vcode.ide.utils.ExecutorProvider
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import com.google.android.material.bottomsheet.BottomSheetDialog

/**
 * Bottom sheet dialog for resolving merge, rebase, and stash-pop conflicts, syncing resolved
 * content straight into open editor buffers so conflict markers disappear without manual reloads.
 */
class GitConflictBottomSheet : BaseBottomSheetDialogFragment() {

    private var conflictingFiles: List<String> = emptyList()
    private var repository: GitRepository? = null
    private var onResolved: Runnable? = null
    private val isBusyState = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        conflictingFiles = arguments?.getStringArrayList(KEY_FILES).orEmpty()
    }

    override fun onStart() {
        super.onStart()
        val bottomSheetDialog = dialog as? BottomSheetDialog ?: return
        val bottomSheet = bottomSheetDialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
        bottomSheet?.setBackgroundColor(Color.TRANSPARENT)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VCodeTheme {
                    GitConflictSheetContent(
                        files = conflictingFiles,
                        isBusy = isBusyState.value,
                        onResolveStrategy = { strategy -> resolveWith(strategy) },
                        onAbortMerge = { abortMerge() }
                    )
                }
            }
        }
    }

    @VisibleForTesting
    fun resolveWithForTest(strategy: GitRepository.ConflictStrategy) {
        resolveWith(strategy)
    }

    private fun resolveWith(strategy: GitRepository.ConflictStrategy) {
        val repo = repository
        if (repo == null) {
            dismissAllowingStateLoss()
            return
        }
        isBusyState.value = true
        ExecutorProvider.getInstance().runOnIo {
            try {
                resolveConflictsSync(repo, conflictingFiles, strategy)
                ExecutorProvider.getInstance().runOnMain {
                    if (isAdded) {
                        val versionRes = when (strategy) {
                            GitRepository.ConflictStrategy.OURS -> R.string.vcode_version_local
                            GitRepository.ConflictStrategy.THEIRS -> R.string.vcode_version_remote
                            GitRepository.ConflictStrategy.BOTH -> R.string.vcode_version_both
                        }
                        val version = getString(versionRes)
                        Toast.makeText(
                            requireContext(),
                            getString(R.string.vcode_conflicts_resolved, version),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    onResolved?.run()
                    dismissAllowingStateLoss()
                }
            } catch (e: Exception) {
                ExecutorProvider.getInstance().runOnMain {
                    isBusyState.value = false
                    if (isAdded) {
                        Toast.makeText(
                            requireContext(),
                            getString(R.string.vcode_failed_to_resolve, e.message.orEmpty()),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }
    }

    private fun abortMerge() {
        val repo = repository
        if (repo == null) {
            dismissAllowingStateLoss()
            return
        }
        isBusyState.value = true
        ExecutorProvider.getInstance().runOnIo {
            try {
                abortMergeSync(repo, conflictingFiles)
                ExecutorProvider.getInstance().runOnMain {
                    if (isAdded) {
                        Toast.makeText(
                            requireContext(),
                            R.string.vcode_merge_aborted_repository_restored_to,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    onResolved?.run()
                    dismissAllowingStateLoss()
                }
            } catch (e: Exception) {
                ExecutorProvider.getInstance().runOnMain {
                    isBusyState.value = false
                    if (isAdded) {
                        Toast.makeText(
                            requireContext(),
                            getString(R.string.vcode_failed_to_abort, e.message.orEmpty()),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }
    }

    companion object {
        private const val TAG = "GitConflictBottomSheet"
        private const val KEY_FILES = "conflict_files"

        @JvmStatic
        fun show(
            fm: FragmentManager,
            repository: GitRepository?,
            conflictingFiles: List<String>?,
            onResolved: Runnable?
        ) {
            val sheet = GitConflictBottomSheet().apply {
                arguments = Bundle().apply {
                    putStringArrayList(
                        KEY_FILES,
                        if (conflictingFiles != null) ArrayList(conflictingFiles) else ArrayList()
                    )
                }
                this.repository = repository
                this.onResolved = onResolved
            }
            sheet.show(fm, TAG)
        }

        @JvmStatic
        @Throws(Exception::class)
        fun resolveConflictsSync(
            repository: GitRepository,
            conflictingFiles: List<String>,
            strategy: GitRepository.ConflictStrategy
        ) {
            for (path in conflictingFiles) {
                if (path.isEmpty()) continue
                repository.resolveConflictFile(path, strategy)
            }
            GitWorkspaceSyncHelper.syncResolvedFiles(repository, conflictingFiles)
        }

        @JvmStatic
        @Throws(Exception::class)
        fun abortMergeSync(
            repository: GitRepository,
            conflictingFiles: List<String>?
        ) {
            val pre = GitWorkspaceSyncHelper.capturePreState(repository)
            repository.abortConflictState()
            GitWorkspaceSyncHelper.syncAfterGitMutation(
                repository,
                repository.repoDir,
                pre,
                conflictingFiles,
                true
            )
        }
    }
}

@Composable
private fun GitConflictSheetContent(
    files: List<String>,
    isBusy: Boolean,
    onResolveStrategy: (GitRepository.ConflictStrategy) -> Unit,
    onAbortMerge: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    val nestedScrollInterop = rememberNestedScrollInteropConnection()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .nestedScroll(nestedScrollInterop)
            .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
            .background(colors.bgSurface)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 20.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 22.dp),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(width = 36.dp, height = 4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(colors.outlineVariant)
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                painter = painterResource(id = EditorUiR.drawable.ic_triangle_exclamation),
                contentDescription = null,
                tint = colors.accentWarning,
                modifier = Modifier.size(24.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = stringResource(R.string.vcode_merge_conflicts),
                style = typography.modalTitle,
                color = colors.textPrimary,
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = stringResource(R.string.vcode_merge_conflict_desc),
            style = typography.description,
            color = colors.textSecondary
        )

        if (isBusy) {
            Spacer(modifier = Modifier.height(10.dp))
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = colors.accentPrimary,
                trackColor = colors.divider
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        Text(
            text = stringResource(R.string.vcode_conflicting_files),
            style = typography.sectionHeader,
            color = colors.textSecondary,
            modifier = Modifier.padding(bottom = 6.dp)
        )

        Surface(
            shape = RoundedCornerShape(16.dp),
            color = colors.bgCard,
            border = BorderStroke(1.dp, colors.divider),
            shadowElevation = 0.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 180.dp)
                    .padding(vertical = 6.dp)
            ) {
                items(files) { filePath ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            painter = painterResource(id = EditorUiR.drawable.ic_triangle_exclamation),
                            contentDescription = null,
                            tint = colors.accentWarning,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = filePath,
                            style = typography.codeSmall,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        Text(
            text = stringResource(R.string.vcode_resolution_options),
            style = typography.sectionHeader,
            color = colors.textSecondary,
            modifier = Modifier.padding(bottom = 6.dp)
        )

        Surface(
            shape = RoundedCornerShape(16.dp),
            color = colors.bgCard,
            border = BorderStroke(1.dp, colors.divider),
            shadowElevation = 0.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                ConflictOptionRow(
                    title = stringResource(R.string.vcode_accept_ours),
                    description = stringResource(R.string.vcode_accept_ours_desc),
                    isDestructive = false,
                    enabled = !isBusy,
                    onClick = { onResolveStrategy(GitRepository.ConflictStrategy.OURS) }
                )
                HorizontalDivider(thickness = 1.dp, color = colors.divider)
                ConflictOptionRow(
                    title = stringResource(R.string.vcode_accept_theirs),
                    description = stringResource(R.string.vcode_accept_theirs_desc),
                    isDestructive = false,
                    enabled = !isBusy,
                    onClick = { onResolveStrategy(GitRepository.ConflictStrategy.THEIRS) }
                )
                HorizontalDivider(thickness = 1.dp, color = colors.divider)
                ConflictOptionRow(
                    title = stringResource(R.string.vcode_accept_both),
                    description = stringResource(R.string.vcode_accept_both_desc),
                    isDestructive = false,
                    enabled = !isBusy,
                    onClick = { onResolveStrategy(GitRepository.ConflictStrategy.BOTH) }
                )
                HorizontalDivider(thickness = 1.dp, color = colors.divider)
                ConflictOptionRow(
                    title = stringResource(R.string.vcode_abort_merge),
                    description = stringResource(R.string.vcode_abort_merge_desc),
                    isDestructive = true,
                    enabled = !isBusy,
                    onClick = onAbortMerge
                )
            }
        }
    }
}

@Composable
private fun ConflictOptionRow(
    title: String,
    description: String,
    isDestructive: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 52.dp)
            .alpha(if (enabled) 1f else 0.5f)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Text(
            text = title,
            style = typography.rowTitle,
            color = if (isDestructive) colors.accentError else colors.textPrimary
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = description,
            style = typography.description,
            color = colors.textSecondary
        )
    }
}
