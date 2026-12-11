package com.cocode.vcode.ide.ui.settings

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.core.template.FileTemplate
import com.cocode.vcode.ide.core.template.FileTemplateManager
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.ui.settings.components.VCodeDangerButton
import com.cocode.vcode.ide.ui.settings.components.VCodePrimaryButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextField
import com.cocode.vcode.ide.ui.settings.components.VCodeTonalButton
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import java.util.Locale

private val INVALID_EXTENSION_CHARS = setOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')

/**
 * Material 3 modal bottom sheet for creating or editing file template metadata,
 * validating extension rules, deleting templates, and opening template code in the editor.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditTemplateBottomSheet(
    template: FileTemplate?,
    templateManager: FileTemplateManager,
    onSaved: () -> Unit,
    onOpenInEditor: (FileTemplate) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val isEditMode = template != null
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var nameInput by rememberSaveable(template?.id) {
        mutableStateOf(template?.name.orEmpty())
    }
    var extInput by rememberSaveable(template?.id) {
        mutableStateOf(template?.extension.orEmpty())
    }
    var nameError by remember(template?.id) { mutableStateOf<String?>(null) }
    var extError by remember(template?.id) { mutableStateOf<String?>(null) }
    var showDeleteConfirm by rememberSaveable(template?.id) { mutableStateOf(false) }

    val extFocusRequester = remember { FocusRequester() }

    val normalizedPreview = remember(extInput) {
        FileTemplate.normalizeExtension(extInput)
    }
    val showExtPreview = normalizedPreview.isNotEmpty() &&
        isValidExtensionFormat(normalizedPreview) &&
        !FileTemplateManager.isBinaryExtension(normalizedPreview)

    fun validateAndSave(): FileTemplate? {
        val trimmedName = nameInput.trim()
        val normalizedExt = FileTemplate.normalizeExtension(extInput)
        var valid = true

        if (trimmedName.isEmpty()) {
            nameError = context.getString(R.string.vcode_template_name_required)
            valid = false
        }

        val extensionError = validateExtension(context, normalizedExt, template?.id, templateManager)
        if (extensionError != null) {
            extError = extensionError
            valid = false
        }

        if (!valid) return null

        val built = FileTemplate(
            template?.id ?: "${normalizedExt}_${System.currentTimeMillis()}",
            trimmedName,
            normalizedExt,
            template?.content.orEmpty(),
            template?.isBuiltIn ?: false
        )

        if (!templateManager.addOrUpdateTemplate(built)) {
            extError = context.getString(R.string.vcode_binary_template_not_supported)
            return null
        }

        templateManager.syncTemplateFileToDisk(built)
        onSaved()
        return built
    }

    val configuredMaxWidth = dimensionResource(EditorUiR.dimen.bottom_sheet_max_width)
    val sheetMaxWidth = if (configuredMaxWidth > 0.dp) configuredMaxWidth else BottomSheetDefaults.SheetMaxWidth

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        sheetMaxWidth = sheetMaxWidth,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = colors.bgSurface,
        scrimColor = Color.Black.copy(alpha = 0.45f),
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
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isEditMode) {
                            stringResource(R.string.vcode_edit_template)
                        } else {
                            stringResource(R.string.vcode_new_template)
                        },
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = if (isEditMode) {
                            stringResource(R.string.vcode_edit_template_desc)
                        } else {
                            stringResource(R.string.vcode_new_template_desc)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (isEditMode) {
                    Spacer(modifier = Modifier.width(12.dp))
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.accentError.copy(alpha = 0.10f))
                            .clickable(role = Role.Button) { showDeleteConfirm = true },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_trash),
                            contentDescription = stringResource(R.string.vcode_delete_template),
                            tint = colors.accentError,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Template Name Field
            VCodeTextField(
                value = nameInput,
                onValueChange = {
                    nameInput = it
                    if (nameError != null) nameError = null
                },
                label = stringResource(R.string.vcode_template_name),
                placeholder = stringResource(R.string.vcode_template_name_hint),
                errorText = nameError,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Words,
                    imeAction = ImeAction.Next
                ),
                keyboardActions = KeyboardActions(
                    onNext = { extFocusRequester.requestFocus() }
                )
            )

            Spacer(modifier = Modifier.height(14.dp))

            // File Extension Field
            VCodeTextField(
                value = extInput,
                onValueChange = {
                    extInput = it
                    if (extError != null) extError = null
                },
                fieldModifier = Modifier.focusRequester(extFocusRequester),
                label = stringResource(R.string.vcode_template_extension),
                placeholder = stringResource(R.string.vcode_template_extension_hint),
                errorText = extError,
                keyboardOptions = KeyboardOptions(
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Done
                ),
                keyboardActions = KeyboardActions(
                    onDone = {
                        if (validateAndSave() != null) {
                            onDismiss()
                        }
                    }
                ),
                leadingContent = {
                    Text(
                        text = ".",
                        color = colors.textSecondary,
                        style = typography.input
                    )
                },
                trailingContent = if (showExtPreview) {
                    {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(colors.primaryContainer)
                                .padding(horizontal = 7.dp, vertical = 3.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = ".${normalizedPreview.uppercase(Locale.ROOT)}",
                                color = colors.onPrimaryContainer,
                                fontFamily = typography.codeFontFamily,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 11.sp
                            )
                        }
                    }
                } else {
                    null
                }
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Variables Reference Strip
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.vcode_template_variables_label),
                    color = colors.textSecondary,
                    fontFamily = typography.uiFontFamily,
                    fontSize = 11.sp
                )
                VariableChip(label = "{fileName}")
                VariableChip(label = "{projectName}")
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Open in Editor Action Row
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.bgCard,
                border = BorderStroke(1.dp, colors.divider),
                shadowElevation = 0.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(role = Role.Button) {
                        val saved = validateAndSave()
                        if (saved != null) {
                            onDismiss()
                            onOpenInEditor(saved)
                        }
                    }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(colors.accentPrimary.copy(alpha = 0.12f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_file_code),
                            contentDescription = null,
                            tint = colors.accentPrimary,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.vcode_open_in_editor),
                            color = colors.textPrimary,
                            fontFamily = typography.uiFontFamily,
                            fontWeight = FontWeight.Medium,
                            fontSize = 14.sp
                        )
                        Text(
                            text = stringResource(R.string.vcode_open_in_editor_desc),
                            color = colors.textSecondary,
                            fontFamily = typography.uiFontFamily,
                            fontSize = 12.sp
                        )
                    }
                    Icon(
                        painter = painterResource(id = EditorUiR.drawable.ic_chevron_right),
                        contentDescription = null,
                        tint = colors.textHint,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Bottom Action Buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                VCodeTonalButton(
                    text = stringResource(EditorUiR.string.vcode_action_cancel),
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                    useTextButtonTypography = true
                )
                VCodePrimaryButton(
                    text = stringResource(R.string.vcode_action_save),
                    onClick = {
                        if (validateAndSave() != null) {
                            onDismiss()
                        }
                    },
                    modifier = Modifier.weight(1f),
                    useTextButtonTypography = true
                )
            }
        }
    }

    if (showDeleteConfirm && template != null) {
        DeleteTemplateConfirmDialog(
            templateName = template.name,
            onConfirm = {
                templateManager.deleteTemplate(template.id)
                onSaved()
                showDeleteConfirm = false
                onDismiss()
            },
            onDismiss = { showDeleteConfirm = false }
        )
    }
}

@Composable
private fun VariableChip(label: String) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(colors.bgElevated)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = colors.textPrimary,
            fontFamily = typography.codeFontFamily,
            fontSize = 11.sp
        )
    }
}

@Composable
private fun DeleteTemplateConfirmDialog(
    templateName: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(0.86f)
                .widthIn(max = dimensionResource(EditorUiR.dimen.dialog_max_width)),
            contentAlignment = Alignment.Center
        ) {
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
                        text = stringResource(R.string.vcode_delete_template),
                        color = colors.textPrimary,
                        fontFamily = typography.uiFontFamily,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 16.sp
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.vcode_delete_template_confirm, templateName),
                        color = colors.textSecondary,
                        fontFamily = typography.uiFontFamily,
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )
                    Spacer(modifier = Modifier.height(12.dp))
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
                        VCodeDangerButton(
                            text = stringResource(R.string.vcode_delete_template),
                            onClick = onConfirm,
                            useTextButtonTypography = true
                        )
                    }
                }
            }
        }
    }
}

private fun isValidExtensionFormat(normalizedExt: String): Boolean {
    if (normalizedExt.isEmpty()) return false
    return normalizedExt.none { it.isWhitespace() || it in INVALID_EXTENSION_CHARS }
}

private fun validateExtension(
    context: Context,
    normalizedExt: String,
    editingTemplateId: String?,
    templateManager: FileTemplateManager
): String? {
    if (normalizedExt.isEmpty()) {
        return context.getString(R.string.vcode_template_extension_required)
    }
    if (!isValidExtensionFormat(normalizedExt)) {
        return context.getString(R.string.vcode_template_extension_invalid)
    }
    if (FileTemplateManager.isBinaryExtension(normalizedExt)) {
        return context.getString(R.string.vcode_binary_template_not_supported)
    }
    if (templateManager.findExtensionConflict(normalizedExt, editingTemplateId) != null) {
        return context.getString(R.string.vcode_template_extension_duplicate, normalizedExt)
    }
    return null
}
