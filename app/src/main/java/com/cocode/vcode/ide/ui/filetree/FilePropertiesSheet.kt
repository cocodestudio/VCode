package com.cocode.vcode.ide.ui.filetree

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.data.filetree.FilePropertiesCalculator
import com.cocode.vcode.ide.git.model.FileStatus
import com.cocode.vcode.ide.ui.settings.components.VCodeOutlinedButton
import com.cocode.vcode.ide.ui.util.FileIconHelper
import com.cocode.vcode.ide.utils.ExecutorProvider
import com.cocode.vcode.ide.utils.FileUtils
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import java.io.File
import java.text.DateFormat
import java.util.Date
import com.cocode.vcode.ide.editor.ui.R as EditorUiR

/**
 * DialogFragment bridge displaying [FilePropertiesSheet] computed off the main thread.
 */
class FilePropertiesDialogFragment : DialogFragment() {

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val args = requireArguments()
        val projectRoot = args.getString(ARG_PROJECT_ROOT)?.let { File(it) }
        val targetFile = File(args.getString(ARG_TARGET_PATH).orEmpty())
        val status = args.getString(ARG_GIT_STATUS)?.let { runCatching { FileStatus.Type.valueOf(it) }.getOrNull() }

        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VCodeTheme {
                    FilePropertiesSheet(
                        projectRoot = projectRoot,
                        targetFile = targetFile,
                        gitStatus = status,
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
        private const val TAG = "FilePropertiesDialog"
        private const val ARG_PROJECT_ROOT = "project_root"
        private const val ARG_TARGET_PATH = "target_path"
        private const val ARG_GIT_STATUS = "git_status"

        @JvmStatic
        fun show(
            fragmentManager: FragmentManager,
            projectRoot: File?,
            targetFile: File,
            gitStatus: FileStatus.Type?
        ) {
            if (fragmentManager.findFragmentByTag(TAG) != null) return
            FilePropertiesDialogFragment().apply {
                arguments = Bundle().apply {
                    putString(ARG_PROJECT_ROOT, projectRoot?.absolutePath)
                    putString(ARG_TARGET_PATH, targetFile.absolutePath)
                    putString(ARG_GIT_STATUS, gitStatus?.name)
                }
            }.show(fragmentManager, TAG)
        }
    }
}

private val PropsSheetTopShape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
private val PropsIconTileShape = RoundedCornerShape(10.dp)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FilePropertiesSheet(
    projectRoot: File?,
    targetFile: File,
    gitStatus: FileStatus.Type?,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val sheetMaxWidth = dimensionResource(id = EditorUiR.dimen.bottom_sheet_max_width).let {
        if (it > 0.dp) it else BottomSheetDefaults.SheetMaxWidth
    }

    var summary by remember(targetFile.absolutePath) {
        mutableStateOf<FilePropertiesCalculator.FilePropertiesSummary?>(null)
    }

    LaunchedEffect(targetFile.absolutePath) {
        ExecutorProvider.getInstance().runOnIo {
            val computed = FilePropertiesCalculator.calculate(projectRoot, targetFile)
            ExecutorProvider.getInstance().runOnMain {
                summary = computed
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = PropsSheetTopShape,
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
                .padding(bottom = 20.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val iconSpec = remember(targetFile.name, targetFile.isDirectory) {
                    FileIconHelper.resolveFileIconSpec(context, targetFile.name, targetFile.isDirectory)
                }
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(PropsIconTileShape)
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
                        text = targetFile.name,
                        style = typography.modalTitle,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = stringResource(R.string.vcode_explorer_properties),
                        style = typography.description,
                        color = colors.textSecondary
                    )
                }
                if (gitStatus != null) {
                    val (labelRes, badgeColor) = when (gitStatus) {
                        FileStatus.Type.CONFLICTED -> R.string.vcode_git_status_conflicted to colors.accentError
                        FileStatus.Type.STAGED_ADDED,
                        FileStatus.Type.STAGED_MODIFIED,
                        FileStatus.Type.STAGED_DELETED -> R.string.vcode_git_status_staged to colors.accentSuccess
                        FileStatus.Type.UNSTAGED_MODIFIED,
                        FileStatus.Type.UNSTAGED_DELETED -> R.string.vcode_git_status_modified to colors.accentWarning
                        FileStatus.Type.UNTRACKED -> R.string.vcode_git_status_untracked to colors.accentPrimary
                        else -> R.string.vcode_git_status_clean to colors.accentSuccess
                    }
                    Surface(
                        shape = CircleShape,
                        color = badgeColor.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.35f)),
                        tonalElevation = 0.dp
                    ) {
                        Text(
                            text = stringResource(labelRes),
                            style = typography.badge.copy(fontWeight = FontWeight.SemiBold),
                            color = badgeColor,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(thickness = 1.dp, color = colors.divider)
            Spacer(modifier = Modifier.height(8.dp))

            val currentSummary = summary
            if (currentSummary == null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        color = colors.accentPrimary,
                        modifier = Modifier.size(28.dp)
                    )
                }
            } else {
                if (currentSummary.relativePath.isNotEmpty()) {
                    PropertyRow(
                        label = stringResource(R.string.vcode_explorer_props_path),
                        value = currentSummary.relativePath,
                        mono = true
                    )
                }
                PropertyRow(
                    label = stringResource(R.string.vcode_explorer_props_full_path),
                    value = currentSummary.absolutePath,
                    mono = true
                )
                PropertyRow(
                    label = stringResource(R.string.vcode_explorer_props_size),
                    value = stringResource(
                        R.string.vcode_explorer_props_size_bytes,
                        FileUtils.formatSize(currentSummary.sizeBytes),
                        currentSummary.sizeBytes
                    )
                )
                if (currentSummary.isDirectory) {
                    PropertyRow(
                        label = stringResource(R.string.vcode_explorer_props_contents),
                        value = stringResource(
                            R.string.vcode_explorer_props_contents_value,
                            currentSummary.childFileCount,
                            currentSummary.childDirCount
                        )
                    )
                    if (currentSummary.isScanTruncated) {
                        Text(
                            text = stringResource(R.string.vcode_explorer_props_truncated),
                            style = typography.badge,
                            color = colors.accentWarning,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
                        )
                    }
                } else if (currentSummary.lineCount >= 0) {
                    PropertyRow(
                        label = stringResource(R.string.vcode_explorer_props_lines),
                        value = currentSummary.lineCount.toString()
                    )
                }
                PropertyRow(
                    label = stringResource(R.string.vcode_explorer_props_modified),
                    value = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                        .format(Date(currentSummary.lastModifiedMillis))
                )
                PropertyRow(
                    label = stringResource(R.string.vcode_explorer_props_permissions),
                    value = currentSummary.permissionsString,
                    mono = true
                )

                Spacer(modifier = Modifier.height(12.dp))
                Box(modifier = Modifier.padding(horizontal = 20.dp)) {
                    VCodeOutlinedButton(
                        text = stringResource(R.string.vcode_explorer_props_copy),
                        onClick = {
                            val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cb?.setPrimaryClip(ClipData.newPlainText("Path", currentSummary.absolutePath))
                            Toast.makeText(context, R.string.vcode_path_copied_to_clipboard, Toast.LENGTH_SHORT).show()
                        },
                        useTextButtonTypography = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

@Composable
private fun PropertyRow(label: String, value: String, mono: Boolean = false) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 6.dp)
    ) {
        Text(
            text = label,
            style = typography.fieldLabel,
            color = colors.textSecondary
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = value,
            style = if (mono) typography.codeSmall else typography.body,
            color = colors.textPrimary
        )
    }
}
