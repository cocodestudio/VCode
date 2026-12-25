package com.cocode.vcode.ide.ui.dialogs

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.DialogFragment
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.data.git.GitHubAuthSessionManager
import com.cocode.vcode.ide.data.git.GitHubAuthState
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.git.core.GitCredentialStore
import com.cocode.vcode.ide.git.core.SshKeyManager
import com.cocode.vcode.ide.git.github.GitHubRepoService
import com.cocode.vcode.ide.ui.settings.components.VCodePrimaryButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextField
import com.cocode.vcode.ide.utils.ExecutorProvider
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme

/**
 * 20dp `bgElevated` dialog for viewing, generating, copying, and regenerating the device SSH key.
 */
class SshKeyDialog : DialogFragment() {

    private var reloadTrigger by mutableIntStateOf(0)

    override fun onStart() {
        super.onStart()
        val window = dialog?.window ?: return
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        val screenWidth = resources.displayMetrics.widthPixels
        val maxWidth = resources.getDimensionPixelSize(EditorUiR.dimen.dialog_max_width)
        val targetWidth = minOf((screenWidth * 0.88f).toInt(), maxWidth)
        window.setLayout(targetWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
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
                    SshKeyDialogContent(
                        reloadTrigger = reloadTrigger,
                        onDismiss = { dismiss() },
                        onRegenerateRequested = { confirmRegenerateKey() },
                        onCopyKey = { key ->
                            val clipboard = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            if (clipboard != null) {
                                clipboard.setPrimaryClip(ClipData.newPlainText("SSH Public Key", key))
                                Toast.makeText(
                                    requireContext(),
                                    R.string.vcode_ssh_key_copied_to_clipboard,
                                    Toast.LENGTH_SHORT
                                ).show()
                                dismiss()
                            }
                        }
                    )
                }
            }
        }
    }

    private fun confirmRegenerateKey() {
        val config = ConfirmDialogConfig(
            requestKey = "ssh_regenerate_confirm",
            title = getString(R.string.vcode_ssh_key_regenerate_title),
            message = getString(R.string.vcode_ssh_key_regenerate_desc),
            positiveLabel = getString(R.string.vcode_ssh_key_regenerate),
            negativeLabel = getString(EditorUiR.string.vcode_action_cancel),
            isDestructive = true,
            iconRes = R.drawable.ic_lock
        )
        UnifiedConfirmDialog.newInstance(config)
            .setOnConfirmListener {
                val filesDir = requireContext().applicationContext.filesDir
                ExecutorProvider.getInstance().runOnIo {
                    runCatching { SshKeyManager.regenerateKeyPair(filesDir) }
                    ExecutorProvider.getInstance().runOnMain {
                        if (isAdded) reloadTrigger++
                    }
                }
            }
            .show(childFragmentManager, "UnifiedConfirmDialog")
    }

    companion object {
        @JvmStatic
        fun newInstance(): SshKeyDialog = SshKeyDialog()
    }
}

@Composable
private fun SshKeyDialogContent(
    reloadTrigger: Int,
    onDismiss: () -> Unit,
    onRegenerateRequested: () -> Unit,
    onCopyKey: (String) -> Unit
) {
    val context = LocalContext.current
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    var isLoading by remember { mutableStateOf(true) }
    var isUploading by remember { mutableStateOf(false) }
    var publicKey by remember { mutableStateOf<String?>(null) }
    var algorithm by remember { mutableStateOf("") }
    var fingerprint by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var uploadStatus by remember { mutableStateOf<String?>(null) }
    var uploadIsError by remember { mutableStateOf(false) }
    val defaultTitle = remember { "VCode (${Build.MODEL ?: "Android"})" }
    var keyTitle by remember { mutableStateOf(defaultTitle) }
    val isGitHubSignedIn = remember {
        GitHubAuthSessionManager.state.value is GitHubAuthState.LoggedIn ||
            GitCredentialStore().hasCredentials(context)
    }

    LaunchedEffect(reloadTrigger) {
        isLoading = true
        errorMessage = null
        val appContext = context.applicationContext
        val filesDir = appContext.filesDir
        ExecutorProvider.getInstance().runOnIo {
            try {
                if (!SshKeyManager.hasKeys(filesDir)) {
                    SshKeyManager.generateKeys(filesDir)
                }
                val loaded = SshKeyManager.readPublicKey(filesDir)
                val algo = SshKeyManager.getKeyAlgorithm(filesDir)
                val fp = SshKeyManager.getKeyFingerprintSha256(filesDir)
                ExecutorProvider.getInstance().runOnMain {
                    publicKey = loaded
                    algorithm = algo
                    fingerprint = fp
                    isLoading = false
                }
            } catch (e: Exception) {
                val msg = appContext.getString(
                    R.string.vcode_ssh_key_load_failed,
                    e.message.orEmpty()
                )
                ExecutorProvider.getInstance().runOnMain {
                    errorMessage = msg
                    isLoading = false
                }
            }
        }
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = colors.bgElevated,
        border = BorderStroke(1.dp, colors.divider),
        shadowElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.vcode_ssh_public_key),
                    style = typography.dialogTitle,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f)
                )
                if (algorithm.isNotEmpty() && !isLoading) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(colors.primaryContainer)
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = algorithm,
                            style = typography.codeBadge.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.onPrimaryContainer,
                            maxLines = 1
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = stringResource(R.string.vcode_ssh_key_desc),
                style = typography.description,
                color = colors.textSecondary
            )

            if (fingerprint.isNotEmpty() && !isLoading && errorMessage == null) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = stringResource(R.string.vcode_ssh_key_fingerprint_label),
                    style = typography.fieldLabel,
                    color = colors.textSecondary
                )
                Spacer(modifier = Modifier.height(2.dp))
                SelectionContainer {
                    Text(
                        text = fingerprint,
                        style = typography.codeSmall,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.bgCard,
                border = BorderStroke(1.dp, colors.divider),
                shadowElevation = 0.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                when {
                    isLoading -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = colors.accentPrimary
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = stringResource(R.string.vcode_generating),
                                style = typography.codeSmall,
                                color = colors.textSecondary
                            )
                        }
                    }
                    errorMessage != null -> {
                        Text(
                            text = errorMessage.orEmpty(),
                            style = typography.description,
                            color = colors.accentError,
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                    else -> {
                        SelectionContainer {
                            Text(
                                text = publicKey.orEmpty(),
                                style = typography.codeSmall,
                                color = colors.textPrimary,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 180.dp)
                                    .verticalScroll(rememberScrollState())
                                    .padding(12.dp)
                            )
                        }
                    }
                }
            }

            if (isGitHubSignedIn && !isLoading && !publicKey.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(12.dp))
                VCodeTextField(
                    value = keyTitle,
                    onValueChange = { if (!isUploading) keyTitle = it },
                    placeholder = stringResource(R.string.vcode_ssh_key_title_label),
                    singleLine = true,
                    containerColor = colors.bgCard
                )
                if (uploadStatus != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = uploadStatus.orEmpty(),
                        style = typography.description,
                        color = if (uploadIsError) colors.accentError else colors.accentSuccess
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (!isLoading) {
                    VCodeTextButton(
                        text = stringResource(R.string.vcode_ssh_key_regenerate),
                        onClick = onRegenerateRequested,
                        contentColor = colors.accentError
                    )
                }
                if (isGitHubSignedIn && !isLoading && !publicKey.isNullOrBlank()) {
                    VCodeTextButton(
                        text = if (isUploading) stringResource(R.string.vcode_working)
                        else stringResource(R.string.vcode_ssh_key_upload_github),
                        onClick = {
                            if (isUploading) return@VCodeTextButton
                            val pub = publicKey.orEmpty()
                            val title = keyTitle.trim().ifBlank { defaultTitle }
                            isUploading = true
                            uploadStatus = null
                            val appCtx = context.applicationContext
                            ExecutorProvider.getInstance().runOnIo {
                                try {
                                    val token = GitCredentialStore().getToken(appCtx).orEmpty()
                                    GitHubRepoService().uploadSshKey(token, title, pub)
                                    ExecutorProvider.getInstance().runOnMain {
                                        isUploading = false
                                        uploadIsError = false
                                        uploadStatus = appCtx.getString(R.string.vcode_ssh_key_uploaded)
                                    }
                                } catch (e: Exception) {
                                    ExecutorProvider.getInstance().runOnMain {
                                        isUploading = false
                                        uploadIsError = true
                                        uploadStatus = e.message
                                    }
                                }
                            }
                        },
                        contentColor = colors.accentPrimary
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                VCodeTextButton(
                    text = stringResource(EditorUiR.string.vcode_action_cancel),
                    onClick = onDismiss,
                    contentColor = colors.textSecondary
                )
                VCodePrimaryButton(
                    text = stringResource(EditorUiR.string.vcode_action_copy),
                    onClick = { publicKey?.let(onCopyKey) },
                    enabled = !isLoading && !publicKey.isNullOrBlank(),
                    useTextButtonTypography = true
                )
            }
        }
    }
}
