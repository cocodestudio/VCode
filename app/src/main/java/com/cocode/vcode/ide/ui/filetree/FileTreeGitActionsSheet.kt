package com.cocode.vcode.ide.ui.filetree

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.git.core.GitRepository
import com.cocode.vcode.ide.git.model.FileStatus
import com.cocode.vcode.ide.ui.git.compose.GitUiLogic
import com.cocode.vcode.ide.ui.util.FileIconHelper
import com.cocode.vcode.ide.utils.ExecutorProvider
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import java.io.File
import com.cocode.vcode.ide.editor.ui.R as EditorUiR

/**
 * Callback interface invoked when the user chooses an action from [FileTreeGitActionsDialogFragment].
 */
interface FileTreeGitActionsListener {
    fun onViewDiff()
    fun onStage()
    fun onUnstage()
    fun onDiscardChanges()
    fun onAddToGitIgnore()
    fun onViewHistory()
    fun onViewBlame()
    fun onOpenOnGitHub(resolvedUrl: String)
    fun onShareAsGist()
}

/**
 * DialogFragment bridge so Java `FileTreeFragment` can present [FileTreeGitActionsSheet]
 * without embedding Compose into its XML layout.
 */
class FileTreeGitActionsDialogFragment : DialogFragment() {

    private var listener: FileTreeGitActionsListener? = null

    fun setListener(listener: FileTreeGitActionsListener?) {
        this.listener = listener
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val args = requireArguments()
        val projectPath = args.getString(ARG_PROJECT_PATH).orEmpty()
        val fileName = args.getString(ARG_FILE_NAME).orEmpty()
        val relPath = args.getString(ARG_REL_PATH).orEmpty()
        val isDirectory = args.getBoolean(ARG_IS_DIRECTORY, false)
        val isGitRepo = args.getBoolean(ARG_IS_GIT_REPO, false)
        val isIgnored = args.getBoolean(ARG_IS_IGNORED, false)
        val isSignedInToGitHub = args.getBoolean(ARG_SIGNED_IN_GITHUB, false)
        val statusName = args.getString(ARG_STATUS)
        val status = statusName?.let { runCatching { FileStatus.Type.valueOf(it) }.getOrNull() }

        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VCodeTheme {
                    FileTreeGitActionsSheet(
                        projectPath = projectPath,
                        fileName = fileName,
                        relPath = relPath,
                        isDirectory = isDirectory,
                        isGitRepo = isGitRepo,
                        status = status,
                        isIgnored = isIgnored,
                        isSignedInToGitHub = isSignedInToGitHub,
                        onAction = { action ->
                            dismissAllowingStateLoss()
                            action()
                        },
                        listener = listener,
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
        private const val TAG = "FileTreeGitActionsDialog"
        private const val ARG_PROJECT_PATH = "project_path"
        private const val ARG_FILE_NAME = "file_name"
        private const val ARG_REL_PATH = "rel_path"
        private const val ARG_IS_DIRECTORY = "is_directory"
        private const val ARG_IS_GIT_REPO = "is_git_repo"
        private const val ARG_IS_IGNORED = "is_ignored"
        private const val ARG_SIGNED_IN_GITHUB = "signed_in_github"
        private const val ARG_STATUS = "status"

        @JvmStatic
        fun show(
            fragmentManager: FragmentManager,
            projectPath: String,
            fileName: String,
            relPath: String,
            isDirectory: Boolean,
            isGitRepo: Boolean,
            status: FileStatus.Type?,
            isIgnored: Boolean,
            isSignedInToGitHub: Boolean,
            listener: FileTreeGitActionsListener
        ) {
            if (fragmentManager.findFragmentByTag(TAG) != null) return
            FileTreeGitActionsDialogFragment().apply {
                setListener(listener)
                arguments = Bundle().apply {
                    putString(ARG_PROJECT_PATH, projectPath)
                    putString(ARG_FILE_NAME, fileName)
                    putString(ARG_REL_PATH, relPath)
                    putBoolean(ARG_IS_DIRECTORY, isDirectory)
                    putBoolean(ARG_IS_GIT_REPO, isGitRepo)
                    putBoolean(ARG_IS_IGNORED, isIgnored)
                    putBoolean(ARG_SIGNED_IN_GITHUB, isSignedInToGitHub)
                    putString(ARG_STATUS, status?.name)
                }
            }.show(fragmentManager, TAG)
        }
    }
}

private val SheetTopShape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
private val IconTileShape = RoundedCornerShape(10.dp)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FileTreeGitActionsSheet(
    projectPath: String,
    fileName: String,
    relPath: String,
    isDirectory: Boolean,
    isGitRepo: Boolean,
    status: FileStatus.Type?,
    isIgnored: Boolean,
    isSignedInToGitHub: Boolean,
    onAction: (() -> Unit) -> Unit,
    listener: FileTreeGitActionsListener?,
    onDismiss: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val sheetMaxWidth = dimensionResource(id = EditorUiR.dimen.bottom_sheet_max_width).let {
        if (it > 0.dp) it else BottomSheetDefaults.SheetMaxWidth
    }

    val knownTracked = status != null && status != FileStatus.Type.UNTRACKED
    var isTrackedInGit by remember(relPath, status) { mutableStateOf(knownTracked) }
    var gitHubUrl by remember(projectPath, relPath) { mutableStateOf<String?>(null) }

    // Resolve clean-file tracking and GitHub URL off the main thread so opening the sheet never blocks.
    LaunchedEffect(projectPath, relPath, isGitRepo, isIgnored) {
        if (!isGitRepo || relPath.isBlank() || projectPath.isBlank()) return@LaunchedEffect
        ExecutorProvider.getInstance().runOnIo {
            val repo = GitRepository()
            try {
                repo.openRepository(File(projectPath))
                val tracked = if (knownTracked) true
                else if (!isIgnored) repo.isPathTracked(relPath)
                else false
                val remoteUrl = repo.remoteUrl
                val branch = repo.currentBranchName
                val resolvedUrl = if (tracked && !isIgnored) {
                    if (isDirectory) GitUiLogic.buildGitHubTreeUrl(remoteUrl, branch, relPath)
                    else GitUiLogic.buildGitHubFileUrl(remoteUrl, branch, relPath)
                } else {
                    null
                }
                ExecutorProvider.getInstance().runOnMain {
                    isTrackedInGit = tracked
                    gitHubUrl = resolvedUrl
                }
            } catch (_: Exception) {
                // Leave immediate known actions available even if repo inspection fails.
            } finally {
                repo.close()
            }
        }
    }

    val flags = GitUiLogic.resolveFileTreeGitActions(
        isGitRepo = isGitRepo,
        isDirectory = isDirectory,
        status = status,
        isIgnored = isIgnored,
        isTrackedInGit = isTrackedInGit,
        hasGitHubRemote = !gitHubUrl.isNullOrBlank(),
        isSignedInToGitHub = isSignedInToGitHub
    )

    val (statusLabelRes, statusColor) = when {
        status == FileStatus.Type.CONFLICTED -> R.string.vcode_git_status_conflicted to colors.accentError
        flags.isStaged -> R.string.vcode_git_status_staged to colors.accentSuccess
        status == FileStatus.Type.UNSTAGED_MODIFIED || status == FileStatus.Type.UNSTAGED_DELETED ->
            R.string.vcode_git_status_modified to colors.accentWarning
        status == FileStatus.Type.UNTRACKED -> R.string.vcode_git_status_untracked to colors.accentPrimary
        isIgnored -> R.string.vcode_git_status_ignored to colors.textHint
        isTrackedInGit -> R.string.vcode_git_status_clean to colors.accentSuccess
        else -> null to colors.textSecondary
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = SheetTopShape,
        containerColor = colors.bgSurface,
        sheetMaxWidth = sheetMaxWidth,
        tonalElevation = 0.dp,
        dragHandle = {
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
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 16.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val context = LocalContext.current
                val iconSpec = remember(fileName, isDirectory) {
                    FileIconHelper.resolveFileIconSpec(context, fileName, isDirectory)
                }
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(IconTileShape)
                        .background(colors.bgElevated),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(id = iconSpec.iconResId),
                        contentDescription = null,
                        tint = iconSpec.tintColorInt?.let { Color(it) } ?: Color.Unspecified,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = fileName,
                        style = typography.modalTitle,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (relPath.isNotBlank()) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = relPath,
                            style = typography.codeSmall,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (statusLabelRes != null) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        shape = CircleShape,
                        color = statusColor.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, statusColor.copy(alpha = 0.35f)),
                        tonalElevation = 0.dp
                    ) {
                        Text(
                            text = stringResource(statusLabelRes),
                            style = typography.badge.copy(fontWeight = FontWeight.SemiBold),
                            color = statusColor,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (flags.hasWorkingTreeGroup) {
                HorizontalDivider(thickness = 1.dp, color = colors.divider)
                SectionLabel(text = stringResource(R.string.vcode_git_section_working_tree))
                if (flags.canViewDiff) {
                    SheetActionRow(
                        iconRes = R.drawable.ic_code_compare,
                        label = stringResource(R.string.vcode_git_action_view_diff),
                        onClick = { onAction { listener?.onViewDiff() } }
                    )
                }
                if (flags.canUnstage) {
                    SheetActionRow(
                        iconRes = R.drawable.ic_minus,
                        label = stringResource(R.string.vcode_git_action_unstage),
                        onClick = { onAction { listener?.onUnstage() } }
                    )
                }
                if (flags.canStage) {
                    SheetActionRow(
                        iconRes = R.drawable.ic_plus,
                        label = stringResource(R.string.vcode_git_action_stage),
                        onClick = { onAction { listener?.onStage() } }
                    )
                }
                if (flags.canAddToGitIgnore) {
                    SheetActionRow(
                        iconRes = R.drawable.ic_ban,
                        label = stringResource(R.string.vcode_git_action_add_to_gitignore),
                        onClick = { onAction { listener?.onAddToGitIgnore() } }
                    )
                }
                if (flags.canDiscard) {
                    SheetActionRow(
                        iconRes = R.drawable.ic_trash,
                        label = stringResource(R.string.vcode_git_action_discard_changes),
                        tint = colors.accentError,
                        onClick = { onAction { listener?.onDiscardChanges() } }
                    )
                }
            }

            if (flags.hasHistoryGroup) {
                HorizontalDivider(thickness = 1.dp, color = colors.divider)
                SectionLabel(text = stringResource(R.string.vcode_git_section_history_inspect))
                if (flags.canViewHistory) {
                    SheetActionRow(
                        iconRes = EditorUiR.drawable.ic_clock_rotate,
                        label = stringResource(R.string.vcode_git_file_history),
                        onClick = { onAction { listener?.onViewHistory() } }
                    )
                }
                if (flags.canViewBlame) {
                    SheetActionRow(
                        iconRes = R.drawable.ic_user_pen,
                        label = stringResource(R.string.vcode_git_blame),
                        onClick = { onAction { listener?.onViewBlame() } }
                    )
                }
            }

            if (flags.hasGitHubGroup) {
                HorizontalDivider(thickness = 1.dp, color = colors.divider)
                SectionLabel(text = stringResource(R.string.vcode_github_account))
                val resolvedUrl = gitHubUrl
                if (flags.canOpenOnGitHub && !resolvedUrl.isNullOrBlank()) {
                    SheetActionRow(
                        iconRes = R.drawable.ic_arrow_up_right_from_square,
                        label = stringResource(R.string.vcode_git_open_on_github),
                        tint = colors.accentPrimary,
                        onClick = { onAction { listener?.onOpenOnGitHub(resolvedUrl) } }
                    )
                }
                if (flags.canShareAsGist) {
                    SheetActionRow(
                        iconRes = R.drawable.ic_note_sticky,
                        label = stringResource(R.string.vcode_github_gists_new),
                        onClick = { onAction { listener?.onShareAsGist() } }
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = VCodeTheme.typography.sectionHeader,
        color = VCodeTheme.colors.textSecondary,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 4.dp)
    )
}

@Composable
private fun SheetActionRow(
    @DrawableRes iconRes: Int,
    label: String,
    tint: Color? = null,
    onClick: () -> Unit
) {
    val colors = VCodeTheme.colors
    val resolvedIconColor = tint ?: colors.textSecondary
    val resolvedTextColor = tint ?: colors.textPrimary

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painter = painterResource(id = iconRes),
            contentDescription = null,
            tint = resolvedIconColor,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(14.dp))
        Text(
            text = label,
            style = VCodeTheme.typography.rowTitle,
            color = resolvedTextColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}
