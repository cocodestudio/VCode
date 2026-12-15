package com.cocode.vcode.ide.ui.sheets.settings

import android.content.DialogInterface
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.rememberNestedScrollInteropConnection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentManager
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.core.terminal.userland.HardwareCapabilityChecker
import com.cocode.vcode.ide.core.terminal.userland.UserlandBootstrapManager
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.ui.settings.components.VCodePrimaryButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextButton
import com.cocode.vcode.ide.ui.sheets.BaseBottomSheetDialogFragment
import com.cocode.vcode.ide.utils.ExecutorProvider
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import com.google.android.material.bottomsheet.BottomSheetDialog
import java.util.Locale

/**
 * Modal bottom sheet displaying device hardware capabilities and real-time installation
 * progress for the rootless Linux environment.
 */
class DesktopTerminalInstallBottomSheet : BaseBottomSheetDialogFragment() {

    interface InstallListener {
        fun onInstallSuccess()
        fun onInstallCancelled()
    }

    private var installListener: InstallListener? = null
    private val isInstallingState = mutableStateOf(false)
    private val progressPercentState = mutableIntStateOf(0)
    private val progressStageState = mutableStateOf("")
    private val progressDetailState = mutableStateOf("")
    private val errorMessageState = mutableStateOf<String?>(null)

    fun setInstallListener(listener: InstallListener?) {
        this.installListener = listener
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
        val ctx = requireContext()
        val diag = HardwareCapabilityChecker.checkDevice(ctx)
        val arch = UserlandBootstrapManager.getInstance().normalizedArch

        return ComposeView(ctx).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VCodeTheme {
                    DesktopTerminalInstallContent(
                        ramValue = diag.formattedRam,
                        storageValue = diag.formattedStorage,
                        archValue = arch,
                        isLowRam = diag.isLowRam,
                        isStorageLow = diag.isStorageLow,
                        isInstalling = isInstallingState.value,
                        progressPercent = progressPercentState.intValue,
                        progressStage = progressStageState.value,
                        progressDetail = progressDetailState.value,
                        errorMessage = errorMessageState.value,
                        onDismiss = { dismiss() },
                        onStartInstall = { startInstallation() },
                        onCancelInstall = { cancelInstallation() }
                    )
                }
            }
        }
    }

    private fun startInstallation() {
        errorMessageState.value = null
        isInstallingState.value = true
        isCancelable = false
        progressPercentState.intValue = 0
        progressStageState.value = getString(R.string.vcode_desktop_terminal_installing)
        progressDetailState.value = ""

        val appContext = requireContext().applicationContext
        UserlandBootstrapManager.getInstance().installBootstrap(
            appContext,
            null,
            object : UserlandBootstrapManager.BootstrapCallback {
                override fun onProgress(
                    stage: Int,
                    totalStages: Int,
                    stageName: String,
                    percent: Int,
                    detail: String?
                ) {
                    ExecutorProvider.getInstance().runOnMain {
                        if (!isAdded) return@runOnMain
                        progressStageState.value = String.format(Locale.US, "[%d/%d] %s", stage, totalStages, stageName)
                        progressPercentState.intValue = percent
                        if (!detail.isNullOrEmpty()) {
                            progressDetailState.value = detail
                        }
                    }
                }

                override fun onSuccess() {
                    ExecutorProvider.getInstance().runOnMain {
                        isInstallingState.value = false
                        isCancelable = true
                        if (isAdded) {
                            Toast.makeText(requireContext(), R.string.vcode_desktop_terminal_installed, Toast.LENGTH_SHORT).show()
                            emitResult(true)
                        }
                        installListener?.onInstallSuccess()
                        dismissAllowingStateLoss()
                    }
                }

                override fun onError(error: String) {
                    ExecutorProvider.getInstance().runOnMain {
                        isInstallingState.value = false
                        isCancelable = true
                        errorMessageState.value = error
                        if (isAdded) {
                            Toast.makeText(requireContext(), error, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        )
    }

    private fun cancelInstallation() {
        if (!isInstallingState.value) {
            dismiss()
            return
        }
        isInstallingState.value = false
        isCancelable = true
        val appContext = requireContext().applicationContext
        UserlandBootstrapManager.getInstance().cancelInstall()
        UserlandBootstrapManager.getInstance().uninstallBootstrap(appContext)
        Toast.makeText(appContext, R.string.vcode_desktop_terminal_cancelled, Toast.LENGTH_SHORT).show()
        if (isAdded) emitResult(false)
        installListener?.onInstallCancelled()
        dismissAllowingStateLoss()
    }

    private fun emitResult(success: Boolean) {
        if (!isAdded) return
        val result = Bundle().apply { putBoolean(RESULT_SUCCESS, success) }
        parentFragmentManager.setFragmentResult(REQUEST_KEY, result)
    }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        abortIfStillInstalling()
    }

    override fun onDestroyView() {
        abortIfStillInstalling()
        super.onDestroyView()
    }

    private fun abortIfStillInstalling() {
        if (!isInstallingState.value) return
        isInstallingState.value = false
        context?.applicationContext?.let { appContext ->
            UserlandBootstrapManager.getInstance().cancelInstall()
            UserlandBootstrapManager.getInstance().uninstallBootstrap(appContext)
        }
        installListener?.onInstallCancelled()
    }

    companion object {
        private const val TAG = "DesktopTerminalInstallBottomSheet"
        const val REQUEST_KEY = "desktop_terminal_install_request"
        const val RESULT_SUCCESS = "result_success"

        @JvmStatic
        fun show(manager: FragmentManager, listener: InstallListener?): DesktopTerminalInstallBottomSheet {
            return DesktopTerminalInstallBottomSheet().apply {
                setInstallListener(listener)
                show(manager, TAG)
            }
        }
    }
}

@Composable
private fun DesktopTerminalInstallContent(
    ramValue: String,
    storageValue: String,
    archValue: String,
    isLowRam: Boolean,
    isStorageLow: Boolean,
    isInstalling: Boolean,
    progressPercent: Int,
    progressStage: String,
    progressDetail: String,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onStartInstall: () -> Unit,
    onCancelInstall: () -> Unit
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
        if (!isInstalling) {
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
        } else {
            Spacer(modifier = Modifier.height(24.dp))
        }

        AnimatedContent(
            targetState = isInstalling,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "desktop_terminal_install_step"
        ) { installing ->
            if (!installing) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(R.string.vcode_setting_desktop_terminal),
                        style = typography.dialogTitle,
                        color = colors.textPrimary
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.vcode_setting_desktop_terminal_desc),
                        style = typography.description,
                        color = colors.textSecondary
                    )

                    Spacer(modifier = Modifier.height(16.dp))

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
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            DiagnosticRow(
                                label = stringResource(R.string.vcode_desktop_terminal_device_ram),
                                value = ramValue
                            )
                            HorizontalDivider(thickness = 1.dp, color = colors.divider)
                            DiagnosticRow(
                                label = stringResource(R.string.vcode_desktop_terminal_available_storage),
                                value = storageValue
                            )
                            HorizontalDivider(thickness = 1.dp, color = colors.divider)
                            DiagnosticRow(
                                label = stringResource(R.string.vcode_desktop_terminal_architecture),
                                value = archValue
                            )
                            HorizontalDivider(thickness = 1.dp, color = colors.divider)
                            DiagnosticRow(
                                label = stringResource(R.string.vcode_desktop_terminal_package_size),
                                value = ""
                            )
                        }
                    }

                    if (isLowRam) {
                        Spacer(modifier = Modifier.height(12.dp))
                        StatusWarningBanner(
                            text = stringResource(R.string.vcode_desktop_terminal_low_ram_warning, ramValue),
                            isError = false
                        )
                    }

                    if (isStorageLow) {
                        Spacer(modifier = Modifier.height(10.dp))
                        StatusWarningBanner(
                            text = stringResource(R.string.vcode_desktop_terminal_low_storage_warning),
                            isError = true
                        )
                    }

                    if (!errorMessage.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        StatusWarningBanner(
                            text = errorMessage,
                            isError = true
                        )
                    }

                    Spacer(modifier = Modifier.height(20.dp))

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
                            text = stringResource(R.string.vcode_desktop_terminal_install_action),
                            onClick = onStartInstall,
                            useTextButtonTypography = true
                        )
                    }
                }
            } else {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(R.string.vcode_desktop_terminal_installing),
                        style = typography.dialogTitle,
                        color = colors.textPrimary
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.vcode_setting_desktop_terminal_desc),
                        style = typography.description,
                        color = colors.textSecondary
                    )

                    Spacer(modifier = Modifier.height(16.dp))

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
                                modifier = Modifier.size(68.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                if (progressPercent <= 0) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(68.dp),
                                        strokeWidth = 4.dp,
                                        color = colors.accentPrimary,
                                        trackColor = colors.divider
                                    )
                                } else {
                                    CircularProgressIndicator(
                                        progress = { (progressPercent.coerceIn(0, 100)) / 100f },
                                        modifier = Modifier.size(68.dp),
                                        strokeWidth = 4.dp,
                                        color = colors.accentPrimary,
                                        trackColor = colors.divider
                                    )
                                    Text(
                                        text = "$progressPercent%",
                                        style = typography.code,
                                        color = colors.textPrimary
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(14.dp))
                            Text(
                                text = progressStage,
                                style = typography.rowTitle,
                                color = colors.textPrimary,
                                textAlign = TextAlign.Center
                            )
                            if (progressDetail.isNotBlank()) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = progressDetail,
                                    style = typography.codeSmall,
                                    color = colors.textSecondary,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(20.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        VCodeTextButton(
                            text = stringResource(R.string.vcode_desktop_terminal_abort_action),
                            onClick = onCancelInstall,
                            contentColor = colors.accentError
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DiagnosticRow(
    label: String,
    value: String
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = typography.description,
            color = colors.textSecondary,
            modifier = Modifier.weight(1f)
        )
        if (value.isNotEmpty()) {
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = value,
                style = typography.codeSmall,
                color = colors.textPrimary
            )
        }
    }
}

@Composable
private fun StatusWarningBanner(
    text: String,
    isError: Boolean
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val tint = if (isError) colors.accentError else colors.accentWarning

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(tint.copy(alpha = 0.12f))
            .border(1.dp, tint.copy(alpha = 0.25f), RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painter = painterResource(id = EditorUiR.drawable.ic_triangle_exclamation),
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = text,
            style = typography.description,
            color = tint,
            modifier = Modifier.weight(1f)
        )
    }
}
