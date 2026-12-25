package com.cocode.vcode.ide.ui.sheets.git

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.rememberNestedScrollInteropConnection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentManager
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.data.git.GitHubAuthSessionManager
import com.cocode.vcode.ide.data.git.GitHubAuthState
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.git.core.GitCredentialStore
import com.cocode.vcode.ide.git.github.GitHubOrgItem
import com.cocode.vcode.ide.git.github.GitHubRepoItem
import com.cocode.vcode.ide.git.github.GitHubRepoService
import com.cocode.vcode.ide.git.service.GitCloneService
import com.cocode.vcode.ide.ui.git.compose.GitUiLogic
import com.cocode.vcode.ide.ui.git.compose.RepoFilter
import com.cocode.vcode.ide.ui.settings.components.VCodePrimaryButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextField
import com.cocode.vcode.ide.ui.settings.components.VCodeTonalButton
import com.cocode.vcode.ide.ui.sheets.BaseBottomSheetDialogFragment
import com.cocode.vcode.ide.utils.ExecutorProvider
import com.cocode.vcode.ide.utils.FileUtils
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import com.google.android.material.bottomsheet.BottomSheetDialog
import kotlinx.coroutines.delay
import java.io.File
import java.util.UUID

/**
 * Bottom sheet for cloning a Git repository from HTTPS/SSH/Git URLs via [GitCloneService].
 * Reconnects to an active background clone if reopened while [GitCloneService.isCloning] is true.
 */
class CloneRepoBottomSheet : BaseBottomSheetDialogFragment() {

    fun interface OnCloneSuccessListener {
        fun onCloneSuccess()
    }

    private var onCloneSuccessListener: OnCloneSuccessListener? = null

    private var isCloning by mutableStateOf(false)
    private var cloneProjectName by mutableStateOf("")
    private var progressTask by mutableStateOf("")
    private var progressDetails by mutableStateOf("")
    private var progressTotal by mutableIntStateOf(0)
    private var progressPercentage by mutableIntStateOf(0)
    private var cloneError by mutableStateOf<String?>(null)

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Clone proceeds with or without notification permission. */ }

    private val activeCloneListener = object : GitCloneService.CloneListener {
        override fun onProgress(task: String?, done: Int, total: Int, percentage: Int) {
            ExecutorProvider.getInstance().runOnMain {
                if (!isAdded) return@runOnMain
                progressTask = task?.takeIf { it.isNotBlank() }
                    ?: getString(R.string.vcode_cloning_repository)
                progressTotal = total
                progressPercentage = percentage
                progressDetails = if (total > 0) {
                    getString(R.string.vcode_clone_progress_details, done, total)
                } else {
                    getString(R.string.vcode_working)
                }
            }
        }

        override fun onUpdate(completed: Int) {
            ExecutorProvider.getInstance().runOnMain {
                if (!isAdded) return@runOnMain
                progressDetails = getString(R.string.vcode_entities_synchronized, completed)
            }
        }

        override fun onSuccess() {
            ExecutorProvider.getInstance().runOnMain {
                if (!isAdded) return@runOnMain
                parentFragmentManager.setFragmentResult(REQUEST_KEY, Bundle())
                onCloneSuccessListener?.onCloneSuccess()
                dismissAllowingStateLoss()
            }
        }

        override fun onFailure(error: String?) {
            notifyFailure(error.orEmpty())
        }
    }

    fun setOnCloneSuccessListener(listener: OnCloneSuccessListener?): CloneRepoBottomSheet {
        this.onCloneSuccessListener = listener
        return this
    }

    override fun expectsSoftInput(): Boolean = true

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
                    CloneRepoSheetContent(
                        isCloning = isCloning,
                        cloneProjectName = cloneProjectName,
                        progressTask = progressTask,
                        progressDetails = progressDetails,
                        progressTotal = progressTotal,
                        progressPercentage = progressPercentage,
                        cloneError = cloneError,
                        onClearCloneError = { cloneError = null },
                        onStartClone = { url, name -> startCloneWorkflow(url, name) },
                        onCancelClone = { cancelActiveClone() },
                        onDismiss = { dismiss() }
                    )
                }
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                requireContext(),
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        if (GitCloneService.isCloning()) {
            reconnectToActiveClone()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        GitCloneService.setListener(null)
    }

    private fun reconnectToActiveClone() {
        isCloning = true
        isCancelable = false
        cloneProjectName = GitCloneService.getActiveProjectName()
        progressTask = GitCloneService.getLastTask().ifBlank {
            getString(R.string.vcode_cloning_repository)
        }
        val total = GitCloneService.getLastTotal()
        val done = GitCloneService.getLastDone()
        progressTotal = total
        progressPercentage = GitCloneService.getLastPercentage()
        progressDetails = if (total > 0) {
            getString(R.string.vcode_clone_progress_details, done, total)
        } else {
            getString(R.string.vcode_initializing)
        }
        GitCloneService.setListener(activeCloneListener)
    }

    private fun startCloneWorkflow(repoUrl: String, projectName: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            val writeGranted = ContextCompat.checkSelfPermission(
                requireContext(),
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
            if (!writeGranted) {
                cloneError = getString(R.string.vcode_storage_permission_required)
                return
            }
        }

        val appContext = requireContext().applicationContext
        cloneError = null
        cloneProjectName = projectName
        progressTask = getString(R.string.vcode_cloning_repository)
        progressDetails = getString(R.string.vcode_initializing)
        progressTotal = 0
        progressPercentage = 0
        isCloning = true
        isCancelable = false

        val projectId = UUID.randomUUID().toString()
        val rootDir = FileUtils.getProjectsDir(appContext)
        val targetProjectDirectory = File(rootDir, projectId)

        GitCloneService.setListener(activeCloneListener)

        val serviceIntent = Intent(appContext, GitCloneService::class.java).apply {
            action = GitCloneService.ACTION_START_CLONE
            putExtra(GitCloneService.EXTRA_REPO_URL, repoUrl)
            putExtra(GitCloneService.EXTRA_PROJECT_NAME, projectName)
            putExtra(GitCloneService.EXTRA_TARGET_DIR, targetProjectDirectory.absolutePath)
            putExtra(GitCloneService.EXTRA_USE_STORED_AUTH, true)
            putExtra(GitCloneService.EXTRA_PROJECT_ID, projectId)
        }
        ContextCompat.startForegroundService(appContext, serviceIntent)
    }

    private fun cancelActiveClone() {
        val appContext = context?.applicationContext ?: return
        GitCloneService.requestCancel()
        val cancelIntent = Intent(appContext, GitCloneService::class.java).apply {
            action = GitCloneService.ACTION_CANCEL_CLONE
        }
        appContext.startService(cancelIntent)
        isCancelable = true
    }

    private fun notifyFailure(traceMessage: String) {
        ExecutorProvider.getInstance().runOnMain {
            if (!isAdded) return@runOnMain
            isCancelable = true
            isCloning = false
            cloneError = getString(R.string.vcode_clone_failed, traceMessage)
        }
    }

    companion object {
        const val REQUEST_KEY = "clone_repo_result"
        private const val TAG = "CloneRepoBottomSheet"

        @JvmStatic
        fun newInstance(): CloneRepoBottomSheet = CloneRepoBottomSheet()

        @JvmStatic
        fun show(manager: FragmentManager, onCloneSuccess: OnCloneSuccessListener?): CloneRepoBottomSheet {
            val existing = manager.findFragmentByTag(TAG) as? CloneRepoBottomSheet
            if (existing != null) {
                existing.setOnCloneSuccessListener(onCloneSuccess)
                return existing
            }
            return newInstance().apply {
                setOnCloneSuccessListener(onCloneSuccess)
                show(manager, TAG)
            }
        }
    }
}

@Composable
private fun CloneRepoSheetContent(
    isCloning: Boolean,
    cloneProjectName: String,
    progressTask: String,
    progressDetails: String,
    progressTotal: Int,
    progressPercentage: Int,
    cloneError: String?,
    onClearCloneError: () -> Unit,
    onStartClone: (repoUrl: String, projectName: String) -> Unit,
    onCancelClone: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val keyboardController = LocalSoftwareKeyboardController.current

    var selectedTab by remember { mutableIntStateOf(0) } // 0 = URL, 1 = GitHub Repos
    var useSshClone by remember { mutableStateOf(false) }
    val isGitHubSignedIn = remember {
        GitHubAuthSessionManager.state.value is GitHubAuthState.LoggedIn ||
            GitCredentialStore().hasCredentials(context)
    }

    var repoUrl by remember { mutableStateOf("") }
    var projectName by remember { mutableStateOf("") }
    var hasManualProjectNameEdit by remember { mutableStateOf(false) }
    var repoUrlError by remember { mutableStateOf<String?>(null) }
    var projectNameError by remember { mutableStateOf<String?>(null) }

    val urlFocusRequester = remember { FocusRequester() }
    val nameFocusRequester = remember { FocusRequester() }

    LaunchedEffect(isCloning, selectedTab) {
        if (!isCloning && selectedTab == 0) {
            delay(80)
            urlFocusRequester.requestFocus()
            keyboardController?.show()
        }
    }

    fun applyRepoUrlChange(updatedUrl: String) {
        repoUrl = updatedUrl
        if (repoUrlError != null) repoUrlError = null
        if (!cloneError.isNullOrBlank()) onClearCloneError()
        if (!hasManualProjectNameEdit || projectName.isBlank()) {
            val derived = deriveProjectNameFromUrl(updatedUrl)
            if (derived.isNotEmpty()) {
                projectName = derived
                if (projectNameError != null) projectNameError = null
            } else if (!hasManualProjectNameEdit) {
                projectName = ""
            }
        }
    }

    fun submitForm() {
        val trimmedUrl = repoUrl.trim()
        val trimmedName = projectName.trim()

        val urlErr = when {
            trimmedUrl.isEmpty() -> context.getString(R.string.vcode_repo_url_required)
            !isValidGitUrl(trimmedUrl) -> context.getString(R.string.vcode_repo_url_invalid)
            else -> null
        }
        val nameErr = when {
            trimmedName.isEmpty() -> context.getString(R.string.vcode_project_name_required)
            trimmedName.contains('/') || trimmedName.contains('\\') || trimmedName.contains("..") ->
                context.getString(R.string.vcode_project_name_invalid)
            else -> null
        }

        repoUrlError = urlErr
        projectNameError = nameErr

        if (urlErr != null) {
            urlFocusRequester.requestFocus()
            return
        }
        if (nameErr != null) {
            nameFocusRequester.requestFocus()
            return
        }

        keyboardController?.hide()
        onStartClone(trimmedUrl, trimmedName)
    }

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
        // Drag handle matching VCode BottomSheet spec (36dp x 4dp inside 48dp touch area)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 22.dp)
                .alpha(if (isCloning) 0.35f else 1f),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(width = 36.dp, height = 4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(colors.outlineVariant)
            )
        }

        AnimatedContent(
            targetState = isCloning,
            transitionSpec = { fadeIn().togetherWith(fadeOut()) },
            label = "clone_sheet_state"
        ) { cloning ->
            if (!cloning) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(R.string.vcode_clone_title),
                        style = typography.modalTitle,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = stringResource(R.string.vcode_enter_url_to_clone),
                        style = typography.description,
                        color = colors.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    if (isGitHubSignedIn) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(
                                stringResource(R.string.vcode_github_clone_tab_url),
                                stringResource(R.string.vcode_github_clone_tab_repos)
                            ).forEachIndexed { index, label ->
                                val selected = selectedTab == index
                                Surface(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable(role = Role.Tab) { selectedTab = index },
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (selected) colors.primaryContainer else colors.bgCard,
                                    border = BorderStroke(
                                        1.dp,
                                        if (selected) colors.accentPrimary.copy(alpha = 0.45f) else colors.divider
                                    ),
                                    shadowElevation = 0.dp
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 8.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = label,
                                            style = typography.button.copy(
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                                            ),
                                            color = if (selected) colors.onPrimaryContainer else colors.textSecondary,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                    }

                    if (isGitHubSignedIn && selectedTab == 1) {
                        GitHubRepoPickerPane(
                            useSshClone = useSshClone,
                            onToggleSsh = { useSshClone = it },
                            onSelectRepo = { item ->
                                val chosenUrl = if (useSshClone && item.sshUrl.isNotBlank()) item.sshUrl else item.cloneUrl
                                repoUrl = chosenUrl
                                projectName = item.name.ifBlank { deriveProjectNameFromUrl(chosenUrl) }
                                hasManualProjectNameEdit = false
                                repoUrlError = null
                                projectNameError = null
                                onStartClone(chosenUrl, projectName)
                            }
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            VCodeTextButton(
                                text = stringResource(EditorUiR.string.vcode_action_cancel),
                                onClick = onDismiss,
                                contentColor = colors.textSecondary
                            )
                        }
                        return@Column
                    }

                    if (!cloneError.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = colors.accentError.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, colors.accentError.copy(alpha = 0.25f)),
                            shadowElevation = 0.dp,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    painter = painterResource(EditorUiR.drawable.ic_error),
                                    contentDescription = null,
                                    tint = colors.accentError,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = cloneError,
                                    style = typography.description,
                                    color = colors.accentError,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(14.dp))
                    }

                    VCodeTextField(
                        value = repoUrl,
                        onValueChange = ::applyRepoUrlChange,
                        fieldModifier = Modifier.focusRequester(urlFocusRequester),
                        label = stringResource(R.string.vcode_repo_url_label),
                        placeholder = stringResource(R.string.vcode_repo_url_hint),
                        errorText = repoUrlError,
                        monospace = true,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            autoCorrectEnabled = false,
                            imeAction = ImeAction.Next
                        ),
                        keyboardActions = KeyboardActions(
                            onNext = { nameFocusRequester.requestFocus() }
                        )
                    )

                    Spacer(modifier = Modifier.height(14.dp))

                    VCodeTextField(
                        value = projectName,
                        onValueChange = { updated ->
                            projectName = updated
                            hasManualProjectNameEdit = updated.isNotBlank()
                            if (projectNameError != null) projectNameError = null
                        },
                        fieldModifier = Modifier.focusRequester(nameFocusRequester),
                        label = stringResource(R.string.vcode_project_display_name_label),
                        placeholder = stringResource(R.string.vcode_project_display_name_hint),
                        errorText = projectNameError,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Text,
                            autoCorrectEnabled = false,
                            imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = { submitForm() }
                        )
                    )

                    Spacer(modifier = Modifier.height(24.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.End
                    ) {
                        VCodeTextButton(
                            text = stringResource(R.string.vcode_customize_symbols_cancel),
                            onClick = onDismiss
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        VCodePrimaryButton(
                            text = stringResource(R.string.vcode_clone_workspace_btn),
                            onClick = { submitForm() },
                            useTextButtonTypography = true
                        )
                    }
                }
            } else {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(R.string.vcode_cloning_repository),
                        style = typography.modalTitle,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (cloneProjectName.isNotBlank()) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = cloneProjectName,
                            style = typography.codeSmall,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = colors.bgCard,
                        border = BorderStroke(1.dp, colors.divider),
                        shadowElevation = 0.dp,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Box(
                                modifier = Modifier.size(64.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                if (progressTotal > 0) {
                                    CircularProgressIndicator(
                                        progress = { (progressPercentage / 100f).coerceIn(0f, 1f) },
                                        modifier = Modifier.size(64.dp),
                                        strokeWidth = 4.dp,
                                        color = colors.accentPrimary,
                                        trackColor = colors.divider
                                    )
                                    Text(
                                        text = stringResource(R.string.vcode_clone_percentage, progressPercentage),
                                        style = typography.code,
                                        color = colors.textPrimary
                                    )
                                } else {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(64.dp),
                                        strokeWidth = 4.dp,
                                        color = colors.accentPrimary,
                                        trackColor = colors.divider
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(16.dp))

                            Text(
                                text = progressTask.ifBlank { stringResource(R.string.vcode_cloning_repository) },
                                style = typography.rowTitle,
                                color = colors.textPrimary,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )

                            Spacer(modifier = Modifier.height(4.dp))

                            Text(
                                text = progressDetails.ifBlank { stringResource(R.string.vcode_initializing) },
                                style = typography.codeSmall,
                                color = colors.textSecondary,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(20.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.End
                    ) {
                        VCodeTextButton(
                            text = stringResource(R.string.vcode_customize_symbols_cancel),
                            onClick = onCancelClone,
                            contentColor = colors.accentError
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        VCodeTextButton(
                            text = stringResource(R.string.vcode_run_in_background_btn),
                            onClick = onDismiss
                        )
                    }
                }
            }
        }
    }
}

private val STANDARD_GIT_URL_REGEX = Regex("^(https?|ssh|git)://[^\\s/]+(/.*)?$", RegexOption.IGNORE_CASE)
private val SCP_GIT_URL_REGEX = Regex("^[a-zA-Z0-9._-]+@[a-zA-Z0-9.-]+:[^\\s]+$")

private fun isValidGitUrl(url: String): Boolean {
    if (url.any { it.isWhitespace() }) return false
    return STANDARD_GIT_URL_REGEX.matches(url) || SCP_GIT_URL_REGEX.matches(url)
}

@Composable
private fun GitHubRepoPickerPane(
    useSshClone: Boolean,
    onToggleSsh: (Boolean) -> Unit,
    onSelectRepo: (GitHubRepoItem) -> Unit
) {
    val context = LocalContext.current
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    var repos by remember { mutableStateOf<List<GitHubRepoItem>>(emptyList()) }
    var orgs by remember { mutableStateOf<List<GitHubOrgItem>>(emptyList()) }
    var selectedOrg by remember { mutableStateOf<String?>(null) }
    var selectedFilter by remember { mutableStateOf(RepoFilter.ALL) }
    var searchQuery by remember { mutableStateOf("") }
    var nextPage by remember { mutableStateOf<Int?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var isLoadingMore by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }

    val loadRepos: (Int, String?) -> Unit = { page, orgLogin ->
        if (page == 1) {
            isLoading = true
            errorText = null
        } else {
            isLoadingMore = true
        }
        val appCtx = context.applicationContext
        ExecutorProvider.getInstance().runOnIo {
            try {
                val token = GitCredentialStore().getToken(appCtx).orEmpty()
                val service = GitHubRepoService()
                if (page == 1 && orgs.isEmpty()) {
                    runCatching { service.listUserOrganizations(token) }.onSuccess { loadedOrgs ->
                        ExecutorProvider.getInstance().runOnMain { orgs = loadedOrgs }
                    }
                }
                val result = if (orgLogin.isNullOrBlank()) {
                    service.listUserRepositories(token, page = page, perPage = 30)
                } else {
                    service.listOrgRepositories(token, orgLogin, page = page, perPage = 30)
                }
                ExecutorProvider.getInstance().runOnMain {
                    repos = if (page == 1) result.items else repos + result.items
                    nextPage = result.nextPage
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

    LaunchedEffect(selectedOrg) {
        loadRepos(1, selectedOrg)
    }

    val filtered = remember(repos, selectedFilter, searchQuery) {
        GitUiLogic.filterGitHubRepos(repos, selectedFilter, searchQuery)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        VCodeTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = stringResource(R.string.vcode_github_search_repos_hint),
            singleLine = true,
            containerColor = colors.bgCard
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            listOf(
                RepoFilter.ALL to R.string.vcode_github_filter_all,
                RepoFilter.PRIVATE to R.string.vcode_github_filter_private,
                RepoFilter.PUBLIC to R.string.vcode_github_filter_public,
                RepoFilter.FORKS to R.string.vcode_github_filter_forks
            ).forEach { (filter, labelRes) ->
                val selected = selectedFilter == filter && selectedOrg == null
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable {
                            selectedOrg = null
                            selectedFilter = filter
                        },
                    shape = RoundedCornerShape(8.dp),
                    color = if (selected) colors.primaryContainer else colors.bgCard,
                    border = BorderStroke(1.dp, if (selected) colors.accentPrimary.copy(alpha = 0.45f) else colors.divider),
                    shadowElevation = 0.dp
                ) {
                    Text(
                        text = stringResource(labelRes),
                        style = typography.badge.copy(fontWeight = FontWeight.Medium),
                        color = if (selected) colors.onPrimaryContainer else colors.textSecondary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }
            orgs.forEach { org ->
                val selected = selectedOrg == org.login
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { selectedOrg = if (selected) null else org.login },
                    shape = RoundedCornerShape(8.dp),
                    color = if (selected) colors.primaryContainer else colors.bgCard,
                    border = BorderStroke(1.dp, if (selected) colors.accentPrimary.copy(alpha = 0.45f) else colors.divider),
                    shadowElevation = 0.dp
                ) {
                    Text(
                        text = "@${org.login}",
                        style = typography.badge.copy(fontWeight = FontWeight.Medium),
                        color = if (selected) colors.onPrimaryContainer else colors.textSecondary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }
        }

        // Clone protocol selector
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            listOf(
                false to R.string.vcode_github_clone_protocol_https,
                true to R.string.vcode_github_clone_protocol_ssh
            ).forEach { (isSsh, labelRes) ->
                val selected = useSshClone == isSsh
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onToggleSsh(isSsh) },
                    shape = RoundedCornerShape(8.dp),
                    color = if (selected) colors.primaryContainer.copy(alpha = 0.7f) else colors.bgElevated,
                    border = BorderStroke(1.dp, if (selected) colors.accentPrimary else colors.divider),
                    shadowElevation = 0.dp
                ) {
                    Text(
                        text = stringResource(labelRes),
                        style = typography.codeBadge,
                        color = if (selected) colors.accentPrimary else colors.textSecondary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }
        }

        when {
            isLoading -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp),
                        strokeWidth = 2.dp,
                        color = colors.accentPrimary
                    )
                }
            }
            errorText != null -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = errorText.orEmpty(),
                        style = typography.description,
                        color = colors.accentError,
                        textAlign = TextAlign.Center
                    )
                    VCodeTonalButton(
                        text = stringResource(R.string.vcode_github_retry),
                        onClick = { loadRepos(1, selectedOrg) },
                        useTextButtonTypography = true
                    )
                }
            }
            filtered.isEmpty() -> {
                Text(
                    text = stringResource(R.string.vcode_github_repos_empty),
                    style = typography.description,
                    color = colors.textSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 24.dp)
                )
            }
            else -> {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(filtered, key = { it.id }) { item ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onSelectRepo(item) },
                            shape = RoundedCornerShape(12.dp),
                            color = colors.bgCard,
                            border = BorderStroke(1.dp, colors.divider),
                            shadowElevation = 0.dp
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
                                    Text(
                                        text = item.fullName.ifBlank { item.name },
                                        style = typography.rowTitle.copy(fontWeight = FontWeight.SemiBold),
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (item.isPrivate) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(colors.bgElevated)
                                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                text = stringResource(R.string.vcode_github_filter_private),
                                                style = typography.badge,
                                                color = colors.accentWarning
                                            )
                                        }
                                    }
                                    if (item.isFork) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(colors.bgElevated)
                                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                text = stringResource(R.string.vcode_github_filter_forks),
                                                style = typography.badge,
                                                color = colors.textSecondary
                                            )
                                        }
                                    }
                                }
                                if (item.description.isNotBlank()) {
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = item.description,
                                        style = typography.description,
                                        color = colors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                val meta = buildString {
                                    if (item.language.isNotBlank()) append(item.language)
                                    if (item.stargazersCount > 0) {
                                        if (isNotEmpty()) append(" • ")
                                        append("\u2605 ${item.stargazersCount}")
                                    }
                                }
                                if (meta.isNotBlank()) {
                                    Text(
                                        text = meta,
                                        style = typography.codeSmall,
                                        color = colors.textHint,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }

                    val next = nextPage
                    if (next != null) {
                        item(key = "load_more_repos") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                if (isLoadingMore) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = colors.accentPrimary
                                    )
                                } else {
                                    VCodeTonalButton(
                                        text = stringResource(R.string.vcode_github_load_more),
                                        onClick = { loadRepos(next, selectedOrg) },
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

private fun deriveProjectNameFromUrl(rawUrl: String): String {
    var clean = rawUrl.trim()
    if (clean.isEmpty()) return ""

    val queryOrFragment = clean.indexOfAny(charArrayOf('?', '#'))
    if (queryOrFragment >= 0) {
        clean = clean.substring(0, queryOrFragment)
    }

    clean = clean.trimEnd('/')
    if (clean.endsWith(".git", ignoreCase = true)) {
        clean = clean.dropLast(4).trimEnd('/')
    }

    val lastSlash = clean.lastIndexOf('/')
    if (lastSlash >= 0 && lastSlash < clean.length - 1) {
        val segment = clean.substring(lastSlash + 1)
        // Avoid treating the host part of "https://github.com" as the project name.
        val schemeIdx = clean.indexOf("://")
        if (schemeIdx >= 0 && lastSlash <= schemeIdx + 2) {
            return ""
        }
        return segment
    }

    // Handle SCP-style URLs without a slash, e.g., git@host:repo
    val colonIdx = clean.lastIndexOf(':')
    if (colonIdx > 0 && colonIdx < clean.length - 1 && !clean.contains("://")) {
        return clean.substring(colonIdx + 1)
    }

    return ""
}
