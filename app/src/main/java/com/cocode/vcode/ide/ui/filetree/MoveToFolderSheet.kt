package com.cocode.vcode.ide.ui.filetree

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.data.filetree.FilePathValidator
import com.cocode.vcode.ide.ui.settings.components.VCodePrimaryButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextField
import com.cocode.vcode.ide.utils.ExecutorProvider
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import java.io.File
import java.nio.file.Files
import java.util.Locale
import com.cocode.vcode.ide.editor.ui.R as EditorUiR

/**
 * DialogFragment bridge presenting [MoveToFolderSheet] for moving one or more files/folders.
 */
class MoveToFolderDialogFragment : DialogFragment() {

    private var onDestinationChosen: ((File) -> Unit)? = null

    fun setOnDestinationChosen(listener: ((File) -> Unit)?) {
        onDestinationChosen = listener
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val args = requireArguments()
        val projectRoot = File(args.getString(ARG_PROJECT_ROOT).orEmpty())
        val sourcePaths = args.getStringArrayList(ARG_SOURCE_PATHS).orEmpty()
        val sources = sourcePaths.map { File(it) }

        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VCodeTheme {
                    MoveToFolderSheet(
                        projectRoot = projectRoot,
                        sources = sources,
                        onMoveHere = { targetDir ->
                            dismissAllowingStateLoss()
                            onDestinationChosen?.invoke(targetDir)
                        },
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
        private const val TAG = "MoveToFolderDialog"
        private const val ARG_PROJECT_ROOT = "project_root"
        private const val ARG_SOURCE_PATHS = "source_paths"

        @JvmStatic
        fun show(
            fragmentManager: FragmentManager,
            projectRoot: File,
            sources: List<File>,
            onDestinationChosen: (File) -> Unit
        ) {
            if (fragmentManager.findFragmentByTag(TAG) != null || sources.isEmpty()) return
            MoveToFolderDialogFragment().apply {
                setOnDestinationChosen(onDestinationChosen)
                arguments = Bundle().apply {
                    putString(ARG_PROJECT_ROOT, projectRoot.absolutePath)
                    putStringArrayList(ARG_SOURCE_PATHS, ArrayList(sources.map { it.absolutePath }))
                }
            }.show(fragmentManager, TAG)
        }
    }
}

private data class FolderCandidate(
    val dir: File,
    val relativePath: String,
    val isRoot: Boolean,
    val isCurrentParent: Boolean
)

private val MoveSheetTopShape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
private val CurrentBadgeShape = RoundedCornerShape(6.dp)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MoveToFolderSheet(
    projectRoot: File,
    sources: List<File>,
    onMoveHere: (File) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val sheetMaxWidth = dimensionResource(id = EditorUiR.dimen.bottom_sheet_max_width).let {
        if (it > 0.dp) it else BottomSheetDefaults.SheetMaxWidth
    }

    var query by remember { mutableStateOf("") }
    var allFolders by remember { mutableStateOf<List<FolderCandidate>>(emptyList()) }
    var selectedDir by remember { mutableStateOf<File?>(null) }

    LaunchedEffect(projectRoot.absolutePath, sources.size) {
        ExecutorProvider.getInstance().runOnIo {
            val currentParents = sources.mapNotNull { it.parentFile?.canonicalPathOrAbs() }.toSet()
            val scanned = collectValidDestinationFolders(projectRoot, sources, currentParents)
            ExecutorProvider.getInstance().runOnMain {
                allFolders = scanned
                selectedDir = scanned.firstOrNull { !it.isCurrentParent }?.dir ?: scanned.firstOrNull()?.dir
            }
        }
    }

    val filteredFolders = remember(allFolders, query) {
        val trimmed = query.trim().lowercase(Locale.ROOT)
        if (trimmed.isEmpty()) allFolders
        else allFolders.filter { it.relativePath.lowercase(Locale.ROOT).contains(trimmed) || it.isRoot && "root".contains(trimmed) }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = MoveSheetTopShape,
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
                .imePadding()
                .padding(bottom = 16.dp)
        ) {
            Text(
                text = stringResource(R.string.vcode_explorer_move_to),
                style = typography.modalTitle,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 20.dp)
            )
            Spacer(modifier = Modifier.height(12.dp))

            Box(modifier = Modifier.padding(horizontal = 20.dp)) {
                VCodeTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = stringResource(R.string.vcode_explorer_move_filter_hint),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider(thickness = 1.dp, color = colors.divider)

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp, max = 320.dp)
            ) {
                items(filteredFolders, key = { it.dir.absolutePath }) { candidate ->
                    val isSelected = selectedDir?.absolutePath == candidate.dir.absolutePath
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .background(if (isSelected) colors.primaryContainer.copy(alpha = 0.35f) else colors.bgSurface)
                            .clickable(role = Role.Button) { selectedDir = candidate.dir }
                            .padding(horizontal = 20.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            painter = painterResource(
                                id = if (isSelected) R.drawable.ic_folder_open else EditorUiR.drawable.ic_folder
                            ),
                            contentDescription = null,
                            tint = if (isSelected) colors.accentPrimary else colors.textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = if (candidate.isRoot) stringResource(R.string.vcode_explorer_move_root) else candidate.relativePath,
                            style = if (candidate.isRoot) typography.rowTitle else typography.codeSmall,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (candidate.isCurrentParent) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Surface(
                                shape = CurrentBadgeShape,
                                color = colors.bgElevated,
                                tonalElevation = 0.dp
                            ) {
                                Text(
                                    text = stringResource(R.string.vcode_explorer_current_folder),
                                    style = typography.badge,
                                    color = colors.textSecondary,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = colors.divider)
            Spacer(modifier = Modifier.height(12.dp))

            Box(modifier = Modifier.padding(horizontal = 20.dp)) {
                VCodePrimaryButton(
                    text = stringResource(R.string.vcode_explorer_move_here),
                    onClick = { selectedDir?.let(onMoveHere) },
                    enabled = selectedDir != null,
                    useTextButtonTypography = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

private val SKIP_MOVE_DIRS = setOf(".git", ".vcode", ".nomedia", "node_modules", "build", ".gradle")

private fun collectValidDestinationFolders(
    projectRoot: File,
    sources: List<File>,
    currentParents: Set<String>
): List<FolderCandidate> {
    val result = ArrayList<FolderCandidate>()
    val visited = HashSet<String>()
    val rootNorm = projectRoot.absolutePath.replace('\\', '/').trimEnd('/')
    val rootPrefix = "$rootNorm/"

    fun visit(dir: File, isRoot: Boolean) {
        if (result.size >= 500) return
        if (!isRoot && runCatching { Files.isSymbolicLink(dir.toPath()) }.getOrDefault(false)) return
        val canon = dir.canonicalPathOrAbs()
        if (!visited.add(canon)) return

        val blockedBySelf = sources.any { src ->
            src.isDirectory && FilePathValidator.isSameOrDescendant(src, dir)
        }
        if (blockedBySelf) return

        val absNorm = dir.absolutePath.replace('\\', '/').trimEnd('/')
        val rel = if (isRoot) "" else absNorm.removePrefix(rootPrefix)
        result.add(
            FolderCandidate(
                dir = dir,
                relativePath = rel,
                isRoot = isRoot,
                isCurrentParent = currentParents.contains(canon)
            )
        )

        val children = dir.listFiles() ?: return
        children
            .filter { it.isDirectory && !SKIP_MOVE_DIRS.contains(it.name) }
            .sortedBy { it.name.lowercase(Locale.ROOT) }
            .forEach { visit(it, isRoot = false) }
    }

    visit(projectRoot, isRoot = true)
    return result
}

private fun File.canonicalPathOrAbs(): String =
    runCatching { canonicalPath }.getOrDefault(absolutePath)
