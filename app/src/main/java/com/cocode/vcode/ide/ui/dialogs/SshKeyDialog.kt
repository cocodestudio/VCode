package com.cocode.vcode.ide.ui.dialogs

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.fragment.app.DialogFragment
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.git.core.SshKeyManager
import com.cocode.vcode.ide.ui.settings.components.VCodePrimaryButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextButton
import com.cocode.vcode.ide.utils.ExecutorProvider
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme

/**
 * 20dp `bgElevated` dialog for viewing, generating, and copying the device SSH public key.
 */
class SshKeyDialog : DialogFragment() {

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
                        onDismiss = { dismiss() },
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

    companion object {
        @JvmStatic
        fun newInstance(): SshKeyDialog = SshKeyDialog()
    }
}

@Composable
private fun SshKeyDialogContent(
    onDismiss: () -> Unit,
    onCopyKey: (String) -> Unit
) {
    val context = LocalContext.current
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    var isLoading by remember { mutableStateOf(true) }
    var publicKey by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        val appContext = context.applicationContext
        ExecutorProvider.getInstance().runOnIo {
            try {
                if (!SshKeyManager.hasKeys(appContext)) {
                    SshKeyManager.generateKeys(appContext)
                }
                val loaded = SshKeyManager.readPublicKey(appContext)
                ExecutorProvider.getInstance().runOnMain {
                    publicKey = loaded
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
            Text(
                text = stringResource(R.string.vcode_ssh_public_key),
                style = typography.dialogTitle,
                color = colors.textPrimary
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = stringResource(R.string.vcode_ssh_key_desc),
                style = typography.description,
                color = colors.textSecondary
            )

            Spacer(modifier = Modifier.height(16.dp))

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

            Spacer(modifier = Modifier.height(16.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                VCodeTextButton(
                    text = stringResource(EditorUiR.string.vcode_action_cancel),
                    onClick = onDismiss,
                    contentColor = colors.textSecondary
                )
                Spacer(modifier = Modifier.width(8.dp))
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
