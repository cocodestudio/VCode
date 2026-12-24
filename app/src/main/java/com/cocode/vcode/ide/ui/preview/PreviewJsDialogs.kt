package com.cocode.vcode.ide.ui.preview

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.ui.settings.components.VCodeOutlinedButton
import com.cocode.vcode.ide.ui.settings.components.VCodePrimaryButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextField
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme

/**
 * VCode-styled 20dp dialog host for JavaScript alert(), confirm(), and prompt().
 * Always resolves the underlying JsResult when dismissed so the WebView JS thread cannot stall.
 */
@Composable
fun PreviewJsDialogHost(
    dialog: PendingJsDialog,
    onConfirm: (String?) -> Unit,
    onCancel: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    var promptValue by remember(dialog) {
        mutableStateOf(if (dialog is PendingJsDialog.Prompt) dialog.defaultValue else "")
    }

    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = true)
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = colors.bgElevated,
            border = BorderStroke(1.dp, colors.divider),
            shadowElevation = 0.dp,
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp)
            ) {
                Text(
                    text = dialog.message.ifBlank { stringResource(R.string.vcode_preview_js_ok) },
                    style = typography.description,
                    color = colors.textPrimary
                )

                if (dialog is PendingJsDialog.Prompt) {
                    Spacer(modifier = Modifier.height(14.dp))
                    VCodeTextField(
                        value = promptValue,
                        onValueChange = { promptValue = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (dialog !is PendingJsDialog.Alert) {
                        VCodeOutlinedButton(
                            text = stringResource(R.string.vcode_preview_js_cancel),
                            onClick = onCancel,
                            useTextButtonTypography = true
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    VCodePrimaryButton(
                        text = stringResource(R.string.vcode_preview_js_ok),
                        onClick = {
                            if (dialog is PendingJsDialog.Prompt) {
                                onConfirm(promptValue)
                            } else {
                                onConfirm(null)
                            }
                        },
                        useTextButtonTypography = true
                    )
                }
            }
        }
    }
}

/**
 * Confirmation dialog for camera, microphone, or geolocation requests from trusted preview origins.
 */
@Composable
fun PreviewPermissionDialog(
    description: String,
    onAllow: () -> Unit,
    onDeny: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    Dialog(
        onDismissRequest = onDeny,
        properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = true)
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = colors.bgElevated,
            border = BorderStroke(1.dp, colors.divider),
            shadowElevation = 0.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.bgElevated)
                    .padding(20.dp)
            ) {
                Text(
                    text = stringResource(R.string.vcode_preview_permission_title),
                    style = typography.dialogTitle,
                    color = colors.textPrimary
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = description,
                    style = typography.description,
                    color = colors.textSecondary
                )
                Spacer(modifier = Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    VCodeOutlinedButton(
                        text = stringResource(R.string.vcode_preview_permission_deny),
                        onClick = onDeny,
                        useTextButtonTypography = true
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    VCodePrimaryButton(
                        text = stringResource(R.string.vcode_preview_permission_allow),
                        onClick = onAllow,
                        useTextButtonTypography = true
                    )
                }
            }
        }
    }
}
