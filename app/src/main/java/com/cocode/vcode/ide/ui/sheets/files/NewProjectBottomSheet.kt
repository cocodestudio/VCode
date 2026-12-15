package com.cocode.vcode.ide.ui.sheets.files

import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentDialog
import androidx.activity.OnBackPressedCallback
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.rememberNestedScrollInteropConnection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentManager
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.ui.settings.components.VCodeEmptyState
import com.cocode.vcode.ide.ui.settings.components.VCodePrimaryButton
import com.cocode.vcode.ide.ui.settings.components.VCodeSwitch
import com.cocode.vcode.ide.ui.settings.components.VCodeTextButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextField
import com.cocode.vcode.ide.ui.sheets.BaseBottomSheetDialogFragment
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import com.google.android.material.bottomsheet.BottomSheetDialog
import kotlinx.coroutines.delay
import com.cocode.vcode.ide.editor.ui.R as EditorUiR

/**
 * Bottom sheet for creating a new workspace project with a starter template and optional Git init.
 */
class NewProjectBottomSheet : BaseBottomSheetDialogFragment() {

    fun interface NewProjectListener {
        fun onCreateProject(name: String, mainFile: String, templateChoice: String, initGit: Boolean)
    }

    private var listener: NewProjectListener? = null

    fun setListener(listener: NewProjectListener?): NewProjectBottomSheet {
        this.listener = listener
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
                    NewProjectSheetContent(
                        hostDialog = dialog as? ComponentDialog,
                        onCreate = { name, templateId, initGit ->
                            val mainFile = DEFAULT_ENTRY_FILE
                            val result = Bundle().apply {
                                putString(RESULT_PROJECT_NAME, name)
                                putString(RESULT_MAIN_FILE, mainFile)
                                putString(RESULT_TEMPLATE_ID, templateId)
                                putBoolean(RESULT_INIT_GIT, initGit)
                            }
                            parentFragmentManager.setFragmentResult(REQUEST_KEY, result)
                            listener?.onCreateProject(name, mainFile, templateId, initGit)
                            dismiss()
                        },
                        onDismiss = { dismiss() }
                    )
                }
            }
        }
    }

    companion object {
        const val TAG = "NewProjectBottomSheet"
        const val REQUEST_KEY = "new_project_sheet_result"
        const val RESULT_PROJECT_NAME = "project_name"
        const val RESULT_MAIN_FILE = "main_file"
        const val RESULT_TEMPLATE_ID = "template_id"
        const val RESULT_INIT_GIT = "init_git"

        private const val DEFAULT_ENTRY_FILE = "index.html"

        @JvmStatic
        fun newInstance(): NewProjectBottomSheet = NewProjectBottomSheet()

        @JvmStatic
        fun show(manager: FragmentManager): NewProjectBottomSheet = show(manager, null)

        @JvmStatic
        fun show(manager: FragmentManager, listener: NewProjectListener?): NewProjectBottomSheet {
            val existing = manager.findFragmentByTag(TAG) as? NewProjectBottomSheet
            if (existing != null) {
                existing.setListener(listener)
                return existing
            }
            return newInstance().apply {
                setListener(listener)
                show(manager, TAG)
            }
        }
    }
}

data class ProjectTemplateOption(
    val id: String,
    @param:StringRes val titleRes: Int,
    @param:StringRes val descriptionRes: Int,
    @param:DrawableRes val iconRes: Int,
    val starterFiles: List<String>
)

private val PROJECT_TEMPLATES = listOf(
    ProjectTemplateOption(
        id = "Blank",
        titleRes = R.string.vcode_template_blank,
        descriptionRes = R.string.vcode_template_blank_desc,
        iconRes = EditorUiR.drawable.ic_file_lines,
        starterFiles = emptyList()
    ),
    ProjectTemplateOption(
        id = "HTML",
        titleRes = R.string.vcode_template_html,
        descriptionRes = R.string.vcode_template_html_desc,
        iconRes = R.drawable.ic_file_code,
        starterFiles = listOf("index.html")
    ),
    ProjectTemplateOption(
        id = "HTML+CSS+JS",
        titleRes = R.string.vcode_template_web_stack,
        descriptionRes = R.string.vcode_template_web_stack_desc,
        iconRes = EditorUiR.drawable.ic_code,
        starterFiles = listOf("index.html", "style.css", "app.js")
    )
)

@Composable
private fun NewProjectSheetContent(
    hostDialog: ComponentDialog?,
    onCreate: (name: String, templateId: String, initGit: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current

    var projectName by rememberSaveable { mutableStateOf("") }
    var selectedTemplateId by rememberSaveable { mutableStateOf(PROJECT_TEMPLATES.first().id) }
    var initGit by rememberSaveable { mutableStateOf(true) }
    var nameError by rememberSaveable { mutableStateOf<String?>(null) }
    var showTemplatePicker by rememberSaveable { mutableStateOf(false) }
    var templateSearchQuery by rememberSaveable { mutableStateOf("") }

    val selectedTemplate = remember(selectedTemplateId) {
        PROJECT_TEMPLATES.firstOrNull { it.id == selectedTemplateId } ?: PROJECT_TEMPLATES.first()
    }
    val nameFocusRequester = remember { FocusRequester() }

    val backCallback = remember {
        object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                templateSearchQuery = ""
                showTemplatePicker = false
            }
        }
    }

    DisposableEffect(hostDialog) {
        hostDialog?.onBackPressedDispatcher?.addCallback(backCallback)
        onDispose {
            backCallback.remove()
        }
    }

    LaunchedEffect(showTemplatePicker) {
        backCallback.isEnabled = showTemplatePicker
    }

    LaunchedEffect(Unit) {
        if (!showTemplatePicker) {
            delay(80)
            nameFocusRequester.requestFocus()
            keyboardController?.show()
        }
    }

    fun submitForm() {
        val trimmed = projectName.trim()
        val error = when {
            trimmed.isEmpty() -> context.getString(R.string.vcode_project_name_required)
            trimmed.contains('/') || trimmed.contains('\\') || trimmed.contains("..") ->
                context.getString(R.string.vcode_project_name_invalid)
            else -> null
        }
        if (error != null) {
            nameError = error
            nameFocusRequester.requestFocus()
            return
        }
        keyboardController?.hide()
        onCreate(trimmed, selectedTemplate.id, initGit)
    }

    val nestedScrollInterop = rememberNestedScrollInteropConnection()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .nestedScroll(nestedScrollInterop)
            .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
            .background(colors.bgSurface)
            .padding(horizontal = 20.dp)
            .padding(bottom = 20.dp)
    ) {
        // Drag handle matching VCode BottomSheet spec (36dp x 4dp inside 48dp touch area)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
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

        AnimatedContent(
            targetState = showTemplatePicker,
            transitionSpec = {
                if (targetState) {
                    (slideInHorizontally { it / 6 } + fadeIn()).togetherWith(
                        slideOutHorizontally { -it / 6 } + fadeOut()
                    )
                } else {
                    (slideInHorizontally { -it / 6 } + fadeIn()).togetherWith(
                        slideOutHorizontally { it / 6 } + fadeOut()
                    )
                }
            },
            label = "new_project_sheet_step"
        ) { pickingTemplate ->
            if (!pickingTemplate) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(
                        text = stringResource(R.string.vcode_create_new_project),
                        style = typography.modalTitle,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = stringResource(R.string.vcode_configure_workspace_and_building),
                        style = typography.description,
                        color = colors.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    VCodeTextField(
                        value = projectName,
                        onValueChange = { updated ->
                            projectName = updated
                            if (nameError != null) nameError = null
                        },
                        fieldModifier = Modifier.focusRequester(nameFocusRequester),
                        label = stringResource(R.string.project_name),
                        placeholder = stringResource(R.string.e_g_my_awesome_project),
                        errorText = nameError,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Text,
                            imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = { submitForm() }
                        ),
                        trailingContent = if (projectName.isNotEmpty()) {
                            {
                                Box(
                                    modifier = Modifier
                                        .size(20.dp)
                                        .clip(CircleShape)
                                        .clickable {
                                            projectName = ""
                                            nameError = null
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        painter = painterResource(EditorUiR.drawable.ic_xmark),
                                        contentDescription = stringResource(R.string.vcode_clear_input),
                                        tint = colors.textSecondary,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                        } else {
                            null
                        }
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    Text(
                        text = stringResource(R.string.project_template),
                        style = typography.fieldLabel,
                        color = colors.textSecondary
                    )

                    Spacer(modifier = Modifier.height(6.dp))

                    SelectedTemplateRow(
                        template = selectedTemplate,
                        onClick = {
                            focusManager.clearFocus()
                            keyboardController?.hide()
                            showTemplatePicker = true
                        }
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = colors.bgCard,
                        border = BorderStroke(1.dp, colors.divider),
                        shadowElevation = 0.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(role = Role.Switch) { initGit = !initGit }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_code_branch),
                                contentDescription = null,
                                tint = if (initGit) colors.accentPrimary else colors.textSecondary,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.initialize_git_repository),
                                    style = typography.rowTitle,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = stringResource(R.string.automatically_creates_a_git_folder_nand_initial_commit),
                                    style = typography.description,
                                    color = colors.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            VCodeSwitch(
                                checked = initGit,
                                onCheckedChange = null
                            )
                        }
                    }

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
                            text = stringResource(R.string.vcode_action_create_project),
                            onClick = { submitForm() },
                            useTextButtonTypography = true
                        )
                    }
                }
            } else {
                TemplatePickerView(
                    templates = PROJECT_TEMPLATES,
                    selectedTemplateId = selectedTemplate.id,
                    searchQuery = templateSearchQuery,
                    onSearchQueryChange = { templateSearchQuery = it },
                    onSelectTemplate = { option ->
                        selectedTemplateId = option.id
                        templateSearchQuery = ""
                        showTemplatePicker = false
                    },
                    onBack = {
                        templateSearchQuery = ""
                        showTemplatePicker = false
                    }
                )
            }
        }
    }
}

@Composable
private fun SelectedTemplateRow(
    template: ProjectTemplateOption,
    onClick: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val shape = RoundedCornerShape(14.dp)

    Surface(
        shape = shape,
        color = colors.bgCard,
        border = BorderStroke(1.dp, colors.divider),
        shadowElevation = 0.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(role = Role.Button, onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(template.iconRes),
                    contentDescription = null,
                    tint = colors.accentPrimary,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(template.titleRes),
                    style = typography.rowTitle,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                val hasFiles = template.starterFiles.isNotEmpty()
                Text(
                    text = if (hasFiles) template.starterFiles.joinToString(" · ")
                    else stringResource(template.descriptionRes),
                    style = if (hasFiles) typography.codeSmall else typography.description,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                painter = painterResource(EditorUiR.drawable.ic_chevron_right),
                contentDescription = null,
                tint = colors.textSecondary,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TemplatePickerView(
    templates: List<ProjectTemplateOption>,
    selectedTemplateId: String,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onSelectTemplate: (ProjectTemplateOption) -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    val showSearch = templates.size > 6
    val filteredTemplates = remember(templates, searchQuery, showSearch) {
        val query = searchQuery.trim()
        if (!showSearch || query.isEmpty()) {
            templates
        } else {
            templates.filter { option ->
                context.getString(option.titleRes).contains(query, ignoreCase = true) ||
                    context.getString(option.descriptionRes).contains(query, ignoreCase = true) ||
                    option.starterFiles.any { it.contains(query, ignoreCase = true) }
            }
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .offset(x = (-10).dp)
                .size(40.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onBack),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_arrow_left),
                contentDescription = stringResource(R.string.vcode_back),
                tint = colors.textPrimary,
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.vcode_choose_template),
            style = typography.modalTitle,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = stringResource(R.string.vcode_choose_template_desc),
            style = typography.description,
            color = colors.textSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )

        Spacer(modifier = Modifier.height(12.dp))

        if (showSearch) {
            VCodeTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                placeholder = stringResource(R.string.vcode_search_templates),
                singleLine = true,
                trailingContent = if (searchQuery.isNotEmpty()) {
                    {
                        Box(
                            modifier = Modifier
                                .size(20.dp)
                                .clip(CircleShape)
                                .clickable { onSearchQueryChange("") },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                painter = painterResource(EditorUiR.drawable.ic_xmark),
                                contentDescription = stringResource(R.string.vcode_clear_input),
                                tint = colors.textSecondary,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                } else {
                    null
                }
            )
            Spacer(modifier = Modifier.height(12.dp))
        }

        if (filteredTemplates.isEmpty()) {
            VCodeEmptyState(
                iconRes = EditorUiR.drawable.ic_file_lines,
                title = stringResource(R.string.vcode_no_templates_found),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 180.dp)
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filteredTemplates, key = { it.id }) { option ->
                    val selected = option.id == selectedTemplateId
                    val shape = RoundedCornerShape(14.dp)
                    Surface(
                        shape = shape,
                        color = if (selected) colors.primaryContainer else colors.bgCard,
                        border = BorderStroke(
                            width = if (selected) 1.5.dp else 1.dp,
                            color = if (selected) colors.accentPrimary else colors.divider
                        ),
                        shadowElevation = 0.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(shape)
                            .clickable(role = Role.RadioButton) { onSelectTemplate(option) }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (selected) colors.accentPrimary.copy(alpha = 0.14f)
                                        else colors.bgElevated
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    painter = painterResource(option.iconRes),
                                    contentDescription = null,
                                    tint = if (selected) colors.accentPrimary else colors.textSecondary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(option.titleRes),
                                    style = typography.rowTitle,
                                    color = if (selected) colors.onPrimaryContainer else colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = stringResource(option.descriptionRes),
                                    style = typography.description,
                                    color = if (selected) colors.onPrimaryContainer.copy(alpha = 0.8f) else colors.textSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (option.starterFiles.isNotEmpty()) {
                                    Spacer(modifier = Modifier.height(8.dp))
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        option.starterFiles.forEach { fileName ->
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .background(colors.bgSurface)
                                                    .border(
                                                        width = 1.dp,
                                                        color = colors.divider,
                                                        shape = RoundedCornerShape(6.dp)
                                                    )
                                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                                            ) {
                                                Text(
                                                    text = fileName,
                                                    style = typography.codeBadge,
                                                    color = colors.textSecondary,
                                                    maxLines = 1
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            if (selected) {
                                Spacer(modifier = Modifier.width(12.dp))
                                Icon(
                                    painter = painterResource(R.drawable.ic_check),
                                    contentDescription = null,
                                    tint = colors.accentPrimary,
                                    modifier = Modifier
                                        .padding(top = 2.dp)
                                        .size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
