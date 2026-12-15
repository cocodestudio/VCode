package com.cocode.vcode.ide.ui.dialogs

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.ViewModelProvider
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.data.repository.SettingsRepository
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.git.model.CommitItem
import com.cocode.vcode.ide.ui.commitdetails.CommitDetailsActivity
import com.cocode.vcode.ide.ui.commitdetails.CommitDetailsViewModel
import com.cocode.vcode.ide.ui.git.GitViewModel
import com.cocode.vcode.ide.ui.settings.components.VCodeDangerButton
import com.cocode.vcode.ide.ui.settings.components.VCodePrimaryButton
import com.cocode.vcode.ide.ui.settings.components.VCodeRadioButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextButton
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme

/**
 * 20dp `bgElevated` dialog for resetting HEAD to a target commit (Soft, Mixed, or Hard).
 * Stores commit metadata in [Bundle] arguments so configuration changes never drop state.
 */
class ResetCommitDialog : DialogFragment() {

    enum class ResetMode {
        SOFT,
        MIXED,
        HARD
    }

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
        val commitHash = arguments?.getString(ARG_COMMIT_HASH).orEmpty()
        val commitShortHash = arguments?.getString(ARG_COMMIT_SHORT_HASH).orEmpty()
            .ifEmpty { commitHash.take(7) }
        val commitMessage = arguments?.getString(ARG_COMMIT_MESSAGE).orEmpty()

        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VCodeTheme {
                    ResetCommitDialogContent(
                        shortHash = commitShortHash,
                        message = commitMessage,
                        onDismiss = { dismiss() },
                        onConfirmReset = { mode ->
                            handleResetConfirmed(commitHash, mode)
                        }
                    )
                }
            }
        }
    }

    private fun handleResetConfirmed(commitHash: String, mode: ResetMode) {
        if (commitHash.isEmpty()) {
            dismiss()
            return
        }
        when (mode) {
            ResetMode.SOFT -> {
                executeReset(commitHash, ResetMode.SOFT)
                dismiss()
            }
            ResetMode.MIXED -> {
                executeReset(commitHash, ResetMode.MIXED)
                dismiss()
            }
            ResetMode.HARD -> {
                val settings = SettingsRepository(requireContext()).loadSettings()
                if (settings != null && settings.gitConfirmHardReset) {
                    val config = ConfirmDialogConfig(
                        requestKey = "hard_reset_confirm",
                        title = getString(R.string.vcode_confirm_hard_reset),
                        message = getString(R.string.vcode_confirm_hard_reset_desc),
                        positiveLabel = getString(R.string.vcode_reset_anyway_btn),
                        negativeLabel = getString(EditorUiR.string.vcode_action_cancel),
                        isDestructive = true,
                        iconRes = EditorUiR.drawable.ic_git
                    )
                    UnifiedConfirmDialog.newInstance(config)
                        .setOnConfirmListener {
                            executeReset(commitHash, ResetMode.HARD)
                            dismissAllowingStateLoss()
                        }
                        .show(childFragmentManager, "UnifiedConfirmDialog")
                } else {
                    executeReset(commitHash, ResetMode.HARD)
                    dismiss()
                }
            }
        }
    }

    private fun executeReset(commitHash: String, mode: ResetMode) {
        val activity = activity ?: return
        if (activity is CommitDetailsActivity) {
            val vm = ViewModelProvider(activity)[CommitDetailsViewModel::class.java]
            when (mode) {
                ResetMode.SOFT -> vm.softReset(commitHash)
                ResetMode.MIXED -> vm.mixedReset(commitHash)
                ResetMode.HARD -> vm.hardReset(commitHash)
            }
        } else {
            val vm = ViewModelProvider(activity)[GitViewModel::class.java]
            when (mode) {
                ResetMode.SOFT -> vm.softReset(commitHash)
                ResetMode.MIXED -> vm.mixedReset(commitHash)
                ResetMode.HARD -> vm.hardReset(commitHash)
            }
        }
    }

    companion object {
        private const val ARG_COMMIT_HASH = "arg_commit_hash"
        private const val ARG_COMMIT_SHORT_HASH = "arg_commit_short_hash"
        private const val ARG_COMMIT_MESSAGE = "arg_commit_message"

        @JvmStatic
        fun newInstance(item: CommitItem): ResetCommitDialog {
            val sha = item.sha.orEmpty()
            val shortSha = item.shortSha?.takeIf { it.isNotEmpty() } ?: sha.take(7)
            return newInstance(sha, shortSha, item.message.orEmpty())
        }

        @JvmStatic
        fun newInstance(
            commitHash: String,
            commitShortHash: String,
            commitMessage: String
        ): ResetCommitDialog {
            return ResetCommitDialog().apply {
                arguments = Bundle().apply {
                    putString(ARG_COMMIT_HASH, commitHash)
                    putString(ARG_COMMIT_SHORT_HASH, commitShortHash)
                    putString(ARG_COMMIT_MESSAGE, commitMessage)
                }
            }
        }
    }
}

@Composable
private fun ResetCommitDialogContent(
    shortHash: String,
    message: String,
    onDismiss: () -> Unit,
    onConfirmReset: (ResetCommitDialog.ResetMode) -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    var selectedMode by rememberSaveable { mutableStateOf(ResetCommitDialog.ResetMode.MIXED) }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = colors.bgElevated,
        border = BorderStroke(1.dp, colors.divider),
        shadowElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(20.dp)
        ) {
            Text(
                text = stringResource(R.string.vcode_reset_to_commit),
                style = typography.dialogTitle,
                color = colors.textPrimary
            )

            Spacer(modifier = Modifier.height(16.dp))

            // Commit preview card
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.bgCard,
                border = BorderStroke(1.dp, colors.divider),
                shadowElevation = 0.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        text = shortHash,
                        style = typography.codeSmall,
                        color = colors.accentPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (message.isNotBlank()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = message,
                            style = typography.description,
                            color = colors.textPrimary,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            ResetModeRadioRow(
                label = stringResource(R.string.vcode_soft_reset),
                selected = selectedMode == ResetCommitDialog.ResetMode.SOFT,
                onClick = { selectedMode = ResetCommitDialog.ResetMode.SOFT }
            )
            ResetModeRadioRow(
                label = stringResource(R.string.vcode_mixed_reset),
                selected = selectedMode == ResetCommitDialog.ResetMode.MIXED,
                onClick = { selectedMode = ResetCommitDialog.ResetMode.MIXED }
            )
            ResetModeRadioRow(
                label = stringResource(R.string.vcode_hard_reset),
                selected = selectedMode == ResetCommitDialog.ResetMode.HARD,
                onClick = { selectedMode = ResetCommitDialog.ResetMode.HARD }
            )

            if (selectedMode == ResetCommitDialog.ResetMode.HARD) {
                Spacer(modifier = Modifier.height(10.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.accentError.copy(alpha = 0.12f))
                        .border(1.dp, colors.accentError.copy(alpha = 0.25f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Text(
                        text = stringResource(R.string.vcode_hard_reset_warning),
                        style = typography.fieldLabel,
                        color = colors.accentError
                    )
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
                if (selectedMode == ResetCommitDialog.ResetMode.HARD) {
                    VCodeDangerButton(
                        text = stringResource(R.string.vcode_confirm_reset_btn),
                        onClick = { onConfirmReset(selectedMode) },
                        useTextButtonTypography = true
                    )
                } else {
                    VCodePrimaryButton(
                        text = stringResource(R.string.vcode_confirm_reset_btn),
                        onClick = { onConfirmReset(selectedMode) },
                        useTextButtonTypography = true
                    )
                }
            }
        }
    }
}

@Composable
private fun ResetModeRadioRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 44.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        VCodeRadioButton(selected = selected)
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = label,
            style = typography.body,
            color = colors.textPrimary
        )
    }
}
