package com.cocode.vcode.ide.ui.github

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.core.event.WorkspaceEventManager
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.git.core.GitCredentialStore
import com.cocode.vcode.ide.git.github.GitHubGistItem
import com.cocode.vcode.ide.git.github.GitHubGistService
import com.cocode.vcode.ide.ui.settings.components.VCodeEmptyState
import com.cocode.vcode.ide.ui.settings.components.VCodeOutlinedButton
import com.cocode.vcode.ide.ui.settings.components.VCodePrimaryButton
import com.cocode.vcode.ide.ui.settings.components.VCodeSwitch
import com.cocode.vcode.ide.ui.settings.components.VCodeTextButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextField
import com.cocode.vcode.ide.ui.settings.components.VCodeTonalButton
import com.cocode.vcode.ide.utils.ExecutorProvider
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import java.io.File

/**
 * DialogFragment bridge so Java callers (`FileTreeFragment`) can open the Create Gist sheet
 * pre-filled with a file's name and content.
 */
class ShareGistDialogFragment : DialogFragment() {

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val filename = arguments?.getString(ARG_FILENAME).orEmpty()
        val content = arguments?.getString(ARG_CONTENT).orEmpty()
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VCodeTheme {
                    CreateGistSheet(
                        initialFilename = filename,
                        initialContent = content,
                        onCreated = { created ->
                            val cb = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cb?.setPrimaryClip(ClipData.newPlainText("Gist URL", created.htmlUrl))
                            Toast.makeText(requireContext(), R.string.vcode_github_gists_created, Toast.LENGTH_SHORT).show()
                            dismissAllowingStateLoss()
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
        private const val ARG_FILENAME = "filename"
        private const val ARG_CONTENT = "content"

        @JvmStatic
        fun show(fragmentManager: FragmentManager, filename: String, content: String) {
            if (fragmentManager.findFragmentByTag("ShareGistDialog") != null) return
            ShareGistDialogFragment().apply {
                arguments = Bundle().apply {
                    putString(ARG_FILENAME, filename)
                    putString(ARG_CONTENT, content)
                }
            }.show(fragmentManager, "ShareGistDialog")
        }
    }
}

/**
 * Zero-XML Compose modal bottom sheet for browsing, creating, previewing, importing,
 * and deleting GitHub Gists.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun GitHubGistsSheet(
    projectPath: String,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var gists by remember { mutableStateOf<List<GitHubGistItem>>(emptyList()) }
    var nextPage by remember { mutableStateOf<Int?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var selectedGist by remember { mutableStateOf<GitHubGistItem?>(null) }
    var showCreate by remember { mutableStateOf(false) }
    var isActionBusy by remember { mutableStateOf(false) }

    val loadPage: (Int) -> Unit = { page ->
        if (page == 1) isLoading = true
        val appCtx = context.applicationContext
        ExecutorProvider.getInstance().runOnIo {
            val res = runCatching {
                GitHubGistService().listGists(GitCredentialStore().getToken(appCtx).orEmpty(), page)
            }.getOrNull()
            ExecutorProvider.getInstance().runOnMain {
                if (res != null) {
                    gists = if (page == 1) res.items else gists + res.items
                    nextPage = res.nextPage
                }
                isLoading = false
            }
        }
    }

    LaunchedEffect(Unit) {
        loadPage(1)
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
                .heightIn(min = 260.dp, max = 560.dp)
                .padding(horizontal = 16.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(text = stringResource(R.string.vcode_github_gists_title), style = typography.modalTitle, color = colors.textPrimary, modifier = Modifier.weight(1f))
                VCodePrimaryButton(
                    text = stringResource(R.string.vcode_github_gists_new),
                    onClick = { showCreate = true },
                    useTextButtonTypography = true
                )
            }
            when {
                isLoading -> {
                    Box(modifier = Modifier.fillMaxWidth().height(140.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp, color = colors.accentPrimary)
                    }
                }
                gists.isEmpty() -> {
                    VCodeEmptyState(
                        iconRes = EditorUiR.drawable.ic_file_lines,
                        title = stringResource(R.string.vcode_github_gists_empty)
                    )
                }
                else -> {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(gists, key = { it.id }) { gist ->
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        val appCtx = context.applicationContext
                                        ExecutorProvider.getInstance().runOnIo {
                                            val detailed = runCatching {
                                                GitHubGistService().getGist(GitCredentialStore().getToken(appCtx).orEmpty(), gist.id)
                                            }.getOrDefault(gist)
                                            ExecutorProvider.getInstance().runOnMain { selectedGist = detailed }
                                        }
                                    },
                                shape = RoundedCornerShape(12.dp),
                                color = colors.bgCard,
                                border = BorderStroke(1.dp, colors.divider),
                                shadowElevation = 0.dp
                            ) {
                                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(
                                            text = gist.files.firstOrNull()?.filename ?: gist.id,
                                            style = typography.rowTitle.copy(fontWeight = FontWeight.SemiBold),
                                            color = colors.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(colors.bgElevated)
                                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                text = stringResource(if (gist.isPublic) R.string.vcode_github_gists_public else R.string.vcode_github_gists_secret),
                                                style = typography.badge,
                                                color = colors.textSecondary
                                            )
                                        }
                                    }
                                    if (gist.description.isNotBlank()) {
                                        Text(text = gist.description, style = typography.description, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                        val next = nextPage
                        if (next != null) {
                            item(key = "load_more_gists") {
                                Box(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                                    VCodeTonalButton(text = stringResource(R.string.vcode_github_load_more), onClick = { loadPage(next) }, useTextButtonTypography = true)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val active = selectedGist
    if (active != null) {
        ModalBottomSheet(
            onDismissRequest = { selectedGist = null },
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
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = active.files.firstOrNull()?.filename ?: active.id,
                    style = typography.dialogTitle,
                    color = colors.textPrimary
                )
                if (active.description.isNotBlank()) {
                    Text(text = active.description, style = typography.description, color = colors.textSecondary)
                }
                active.files.firstOrNull()?.content?.let { code ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.bgCard,
                        border = BorderStroke(1.dp, colors.divider),
                        shadowElevation = 0.dp,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp)
                    ) {
                        Text(
                            text = code,
                            style = typography.codeSmall,
                            color = colors.textPrimary,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (projectPath.isNotBlank()) {
                        VCodePrimaryButton(
                            text = stringResource(R.string.vcode_github_gists_import),
                            enabled = !isActionBusy,
                            useTextButtonTypography = true,
                            onClick = {
                                isActionBusy = true
                                val appCtx = context.applicationContext
                                ExecutorProvider.getInstance().runOnIo {
                                    runCatching {
                                        val dir = File(projectPath)
                                        val written = GitHubGistService.importGistFilesToDirectory(dir, active.files)
                                        WorkspaceEventManager.getInstance().notifyWorkspaceFilesChanged(dir)
                                        written.size
                                    }.onSuccess { count ->
                                        ExecutorProvider.getInstance().runOnMain {
                                            isActionBusy = false
                                            Toast.makeText(appCtx, appCtx.getString(R.string.vcode_github_gists_imported, count), Toast.LENGTH_SHORT).show()
                                            selectedGist = null
                                        }
                                    }.onFailure { err ->
                                        ExecutorProvider.getInstance().runOnMain {
                                            isActionBusy = false
                                            Toast.makeText(appCtx, err.message.orEmpty(), Toast.LENGTH_LONG).show()
                                        }
                                    }
                                }
                            }
                        )
                    }
                    VCodeOutlinedButton(
                        text = stringResource(R.string.vcode_git_open_on_github),
                        enabled = !isActionBusy,
                        useTextButtonTypography = true,
                        onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(active.htmlUrl))) } }
                    )
                    VCodeTextButton(
                        text = stringResource(R.string.vcode_action_delete),
                        enabled = !isActionBusy,
                        contentColor = colors.accentError,
                        onClick = {
                            isActionBusy = true
                            val appCtx = context.applicationContext
                            ExecutorProvider.getInstance().runOnIo {
                                runCatching {
                                    GitHubGistService().deleteGist(GitCredentialStore().getToken(appCtx).orEmpty(), active.id)
                                }.onSuccess {
                                    ExecutorProvider.getInstance().runOnMain {
                                        isActionBusy = false
                                        selectedGist = null
                                        loadPage(1)
                                    }
                                }.onFailure { err ->
                                    ExecutorProvider.getInstance().runOnMain {
                                        isActionBusy = false
                                        Toast.makeText(appCtx, err.message.orEmpty(), Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        }
                    )
                }
            }
        }
    }

    if (showCreate) {
        CreateGistSheet(
            initialFilename = "",
            initialContent = "",
            onCreated = {
                showCreate = false
                loadPage(1)
            },
            onDismiss = { showCreate = false }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateGistSheet(
    initialFilename: String,
    initialContent: String,
    onCreated: (GitHubGistItem) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var filename by remember { mutableStateOf(initialFilename) }
    var description by remember { mutableStateOf("") }
    var content by remember { mutableStateOf(initialContent) }
    var isPublic by remember { mutableStateOf(false) }
    var isBusy by remember { mutableStateOf(false) }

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
            Text(text = stringResource(R.string.vcode_github_gists_new), style = typography.modalTitle, color = colors.textPrimary)
            VCodeTextField(value = filename, onValueChange = { filename = it }, placeholder = stringResource(R.string.vcode_github_gists_filename_hint), singleLine = true, containerColor = colors.bgCard)
            VCodeTextField(value = description, onValueChange = { description = it }, placeholder = stringResource(R.string.vcode_github_title_hint), singleLine = true, containerColor = colors.bgCard)
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.bgCard,
                border = BorderStroke(1.dp, colors.outline),
                shadowElevation = 0.dp,
                modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp)
            ) {
                Box(modifier = Modifier.padding(12.dp)) {
                    if (content.isEmpty()) Text(text = stringResource(R.string.vcode_github_gists_content_hint), style = typography.codeSmall, color = colors.textHint)
                    BasicTextField(value = content, onValueChange = { content = it }, textStyle = typography.codeSmall.copy(color = colors.textPrimary), cursorBrush = SolidColor(colors.accentPrimary), modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp))
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .clickable(enabled = !isBusy, role = Role.Switch) { isPublic = !isPublic },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = stringResource(R.string.vcode_github_gists_public), style = typography.description, color = colors.textPrimary, modifier = Modifier.weight(1f))
                VCodeSwitch(checked = isPublic, enabled = !isBusy, onCheckedChange = { isPublic = it })
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                VCodeTextButton(text = stringResource(EditorUiR.string.vcode_action_cancel), onClick = onDismiss)
                Spacer(modifier = Modifier.width(8.dp))
                VCodePrimaryButton(
                    text = stringResource(R.string.vcode_github_create_btn),
                    enabled = !isBusy && filename.isNotBlank() && content.isNotBlank(),
                    useTextButtonTypography = true,
                    onClick = {
                        isBusy = true
                        val appCtx = context.applicationContext
                        ExecutorProvider.getInstance().runOnIo {
                            runCatching {
                                GitHubGistService().createGist(
                                    GitCredentialStore().getToken(appCtx).orEmpty(),
                                    description,
                                    mapOf(filename to content),
                                    isPublic
                                )
                            }.onSuccess { created ->
                                ExecutorProvider.getInstance().runOnMain {
                                    isBusy = false
                                    onCreated(created)
                                }
                            }.onFailure { err ->
                                ExecutorProvider.getInstance().runOnMain {
                                    isBusy = false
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
