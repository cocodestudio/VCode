package com.cocode.vcode.ide.ui.sheets.settings

import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.rememberNestedScrollInteropConnection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.core.template.FileTemplate
import com.cocode.vcode.ide.core.template.FileTemplateManager
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.ui.dialogs.ConfirmDialogConfig
import com.cocode.vcode.ide.ui.dialogs.UnifiedConfirmDialog
import com.cocode.vcode.ide.ui.settings.components.VCodePrimaryButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextField
import com.cocode.vcode.ide.ui.sheets.BaseBottomSheetDialogFragment
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import com.google.android.material.bottomsheet.BottomSheetDialog
import java.util.Locale

private val INVALID_EXTENSION_CHARS = setOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')

/**
 * Bottom sheet for creating or editing file template metadata, validating extension rules,
 * deleting templates via [UnifiedConfirmDialog], and opening template code in the editor.
 */
class EditTemplateBottomSheet : BaseBottomSheetDialogFragment() {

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
        val templateManager = FileTemplateManager.getInstance(requireContext())
        val existingExtension = arguments?.getString(ARG_EXISTING_EXTENSION)
        val template = existingExtension?.let { templateManager.getTemplateForExtension(it) }

        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VCodeTheme {
                    EditTemplateSheetContent(
                        template = template,
                        templateManager = templateManager,
                        onSaved = {
                            val result = Bundle().apply {
                                putString(RESULT_ACTION, ACTION_SAVED)
                            }
                            parentFragmentManager.setFragmentResult(REQUEST_KEY, result)
                            dismissAllowingStateLoss()
                        },
                        onOpenInEditor = { saved ->
                            val result = Bundle().apply {
                                putString(RESULT_ACTION, ACTION_OPEN_IN_EDITOR)
                                putString(RESULT_TEMPLATE_ID, saved.id)
                                putString(RESULT_TEMPLATE_EXTENSION, saved.extension)
                            }
                            parentFragmentManager.setFragmentResult(REQUEST_KEY, result)
                            dismissAllowingStateLoss()
                        },
                        onRequestDelete = { target ->
                            showDeleteConfirmation(target)
                        },
                        onDismiss = { dismissAllowingStateLoss() }
                    )
                }
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        childFragmentManager.setFragmentResultListener(REQUEST_KEY_DELETE, viewLifecycleOwner) { _, bundle ->
            if (!bundle.getBoolean(UnifiedConfirmDialog.RESULT_CONFIRMED, false)) return@setFragmentResultListener
            val templateManager = FileTemplateManager.getInstance(requireContext())
            val existingExtension = arguments?.getString(ARG_EXISTING_EXTENSION)
            val target = existingExtension?.let { templateManager.getTemplateForExtension(it) }
            if (target != null) {
                templateManager.deleteTemplate(target.id)
                val result = Bundle().apply {
                    putString(RESULT_ACTION, ACTION_DELETED)
                }
                parentFragmentManager.setFragmentResult(REQUEST_KEY, result)
            }
            dismissAllowingStateLoss()
        }
    }

    private fun showDeleteConfirmation(template: FileTemplate) {
        if (childFragmentManager.findFragmentByTag(TAG_DELETE_CONFIRM) != null) return
        val config = ConfirmDialogConfig(
            requestKey = REQUEST_KEY_DELETE,
            title = getString(R.string.vcode_delete_template),
            message = getString(R.string.vcode_delete_template_confirm, template.name),
            positiveLabel = getString(R.string.vcode_delete_template),
            negativeLabel = getString(EditorUiR.string.vcode_action_cancel),
            isDestructive = true,
            iconRes = R.drawable.ic_trash
        )
        UnifiedConfirmDialog.newInstance(config)
            .show(childFragmentManager, TAG_DELETE_CONFIRM)
    }

    companion object {
        const val REQUEST_KEY = "edit_template_sheet_result"
        const val RESULT_ACTION = "result_action"
        const val RESULT_TEMPLATE_ID = "result_template_id"
        const val RESULT_TEMPLATE_EXTENSION = "result_template_extension"
        const val ACTION_SAVED = "saved"
        const val ACTION_DELETED = "deleted"
        const val ACTION_OPEN_IN_EDITOR = "open_in_editor"

        private const val ARG_EXISTING_EXTENSION = "arg_existing_extension"
        private const val REQUEST_KEY_DELETE = "edit_template_delete_confirm"
        private const val TAG_DELETE_CONFIRM = "DeleteTemplateConfirmDialog"

        @JvmStatic
        @JvmOverloads
        fun newInstance(existingExtension: String? = null): EditTemplateBottomSheet {
            return EditTemplateBottomSheet().apply {
                arguments = Bundle().apply {
                    if (!existingExtension.isNullOrBlank()) {
                        putString(ARG_EXISTING_EXTENSION, existingExtension)
                    }
                }
            }
        }
    }
}

@Composable
private fun EditTemplateSheetContent(
    template: FileTemplate?,
    templateManager: FileTemplateManager,
    onSaved: () -> Unit,
    onOpenInEditor: (FileTemplate) -> Unit,
    onRequestDelete: (FileTemplate) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val isEditMode = template != null

    var nameInput by rememberSaveable(template?.id) {
        mutableStateOf(template?.name.orEmpty())
    }
    var extInput by rememberSaveable(template?.id) {
        mutableStateOf(template?.extension.orEmpty())
    }
    var nameError by remember(template?.id) { mutableStateOf<String?>(null) }
    var extError by remember(template?.id) { mutableStateOf<String?>(null) }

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
        return built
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
                    style = typography.modalTitle,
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
                    style = typography.description,
                    color = colors.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (template != null) {
                Spacer(modifier = Modifier.width(12.dp))
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.accentError.copy(alpha = 0.10f))
                        .clickable(role = Role.Button) { onRequestDelete(template) },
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
                        onSaved()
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
                            style = typography.codeBadge.copy(fontWeight = FontWeight.SemiBold)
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
                style = typography.badge.copy(fontWeight = FontWeight.Normal)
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
                        style = typography.rowTitle
                    )
                    Text(
                        text = stringResource(R.string.vcode_open_in_editor_desc),
                        color = colors.textSecondary,
                        style = typography.description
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

        Spacer(modifier = Modifier.height(24.dp))

        // Bottom Action Buttons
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
                text = stringResource(R.string.vcode_action_save),
                onClick = {
                    if (validateAndSave() != null) {
                        onSaved()
                    }
                },
                useTextButtonTypography = true
            )
        }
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
            style = typography.codeBadge.copy(fontWeight = FontWeight.Normal)
        )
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
