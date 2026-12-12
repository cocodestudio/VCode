package com.cocode.vcode.ide.ui.settings

import android.content.Intent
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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.OneShotPreDrawListener
import androidx.fragment.app.Fragment
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.core.template.FileTemplate
import com.cocode.vcode.ide.core.template.FileTemplateManager
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.ui.editor.EditorActivity
import com.cocode.vcode.ide.ui.settings.components.SettingsScreenScaffold
import com.cocode.vcode.ide.ui.settings.components.SettingsSearchBar
import com.cocode.vcode.ide.ui.settings.components.VCodeEmptyState
import com.cocode.vcode.ide.ui.sheets.common.ActionItem
import com.cocode.vcode.ide.ui.sheets.common.OptionsLayoutStyle
import com.cocode.vcode.ide.ui.sheets.common.OptionsSheetConfig
import com.cocode.vcode.ide.ui.sheets.common.UnifiedOptionsBottomSheet
import com.cocode.vcode.ide.utils.FileUtils
import com.cocode.vcode.ide.ui.settings.components.VCodeFab
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * File templates settings screen with live search, template cards, FAB creation,
 * and import/export/reset actions.
 */
class TemplatesSettingsFragment : Fragment(), FileTemplateManager.OnTemplatesChangedListener {

    private var templateManager: FileTemplateManager? = null
    private val templatesState = mutableStateOf<List<FileTemplate>>(emptyList())
    private val isEditDialogOpen = mutableStateOf(false)
    private val editingTemplateId = mutableStateOf<String?>(null)

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        postponeEnterTransition(300, TimeUnit.MILLISECONDS)
        if (savedInstanceState != null) {
            isEditDialogOpen.value = savedInstanceState.getBoolean(STATE_DIALOG_OPEN, false)
            editingTemplateId.value = savedInstanceState.getString(STATE_EDITING_TEMPLATE_ID)
        }
        val manager = FileTemplateManager.getInstance(requireContext()).also {
            templateManager = it
            it.addListener(this)
            templatesState.value = it.allTemplates
        }

        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VCodeTheme {
                    TemplatesSettingsScreen(
                        templates = templatesState.value,
                        onBack = { requireActivity().onBackPressedDispatcher.onBackPressed() },
                        onOpenMenu = { showOverflowMenu() },
                        onAddTemplate = { showEditTemplateDialog(null) },
                        onTemplateClick = { template -> showEditTemplateDialog(template) }
                    )

                    if (isEditDialogOpen.value) {
                        val targetTemplate = editingTemplateId.value?.let { id ->
                            templatesState.value.find { it.id == id }
                        }
                        EditTemplateBottomSheet(
                            template = targetTemplate,
                            templateManager = manager,
                            onSaved = { updateList() },
                            onOpenInEditor = { saved -> openTemplateInEditor(saved) },
                            onDismiss = {
                                isEditDialogOpen.value = false
                                editingTemplateId.value = null
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_DIALOG_OPEN, isEditDialogOpen.value)
        outState.putString(STATE_EDITING_TEMPLATE_ID, editingTemplateId.value)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        OneShotPreDrawListener.add(view) { startPostponedEnterTransition() }
    }

    override fun onResume() {
        super.onResume()
        templateManager?.let {
            it.syncAllTemplatesFromDisk()
            templatesState.value = it.allTemplates
        }
    }

    override fun onTemplatesChanged() {
        if (isAdded) {
            activity?.runOnUiThread { updateList() }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        templateManager?.removeListener(this)
    }

    private fun updateList() {
        templateManager?.let {
            templatesState.value = it.allTemplates
        }
    }

    private fun showEditTemplateDialog(template: FileTemplate?) {
        editingTemplateId.value = template?.id
        isEditDialogOpen.value = true
    }

    private fun openTemplateInEditor(template: FileTemplate) {
        val manager = templateManager ?: return
        val templateFile = manager.syncTemplateFileToDisk(template)
        val templatesDir = manager.templatesDirectory

        val intent = Intent(requireContext(), EditorActivity::class.java).apply {
            putExtra(EditorActivity.EXTRA_PROJECT_PATH, templatesDir.absolutePath)
            putExtra(EditorActivity.EXTRA_PROJECT_ID, "templates")
            putExtra(EditorActivity.EXTRA_PROJECT_NAME, "templates")
            putExtra(EditorActivity.EXTRA_OPEN_FILE_PATH, templateFile.absolutePath)
        }
        startActivity(intent)
    }

    private fun showOverflowMenu() {
        val items = listOf(
            ActionItem(
                id = "new",
                title = getString(R.string.vcode_new_template),
                subtitle = getString(R.string.vcode_new_template_desc),
                iconRes = R.drawable.ic_plus
            ),
            ActionItem(
                id = "reset",
                title = getString(R.string.vcode_formatter_reset_defaults),
                subtitle = getString(R.string.vcode_reset_templates_desc),
                iconRes = R.drawable.ic_rotate_left,
                isDestructive = true
            ),
            ActionItem(
                id = "export",
                title = getString(R.string.vcode_export_templates),
                subtitle = getString(R.string.vcode_export_templates_desc),
                iconRes = R.drawable.ic_floppy_disk
            ),
            ActionItem(
                id = "import",
                title = getString(R.string.vcode_import_templates),
                subtitle = getString(R.string.vcode_import_templates_desc),
                iconRes = R.drawable.ic_file_plus
            ),
            ActionItem(
                id = "edit",
                title = getString(R.string.vcode_edit_templates_json),
                subtitle = getString(R.string.vcode_edit_templates_json_desc),
                iconRes = com.cocode.vcode.ide.editor.ui.R.drawable.ic_code
            )
        )
        val config = OptionsSheetConfig(
            requestKey = "template_options",
            title = getString(R.string.vcode_settings_actions),
            layoutStyle = OptionsLayoutStyle.LIST,
            items = items
        )
        UnifiedOptionsBottomSheet.newInstance(config)
            .setOnOptionSelectedListener { id ->
                when (id) {
                    "new" -> showEditTemplateDialog(null)
                    "reset" -> resetAllToDefaults()
                    "export" -> exportTemplates()
                    "import" -> importTemplates()
                    "edit" -> openTemplatesJsonInEditor()
                }
            }
            .show(childFragmentManager, "TemplateOptionsBottomSheet")
    }

    private fun resetAllToDefaults() {
        templateManager?.resetToDefaults()
        updateList()
        Toast.makeText(
            requireContext(),
            R.string.vcode_templates_reset_success,
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun exportTemplates() {
        val manager = templateManager ?: return
        val projectsDir = FileUtils.getProjectsDirectory()
        if (!projectsDir.exists()) projectsDir.mkdirs()
        val targetFile = File(projectsDir, FileTemplateManager.TEMPLATES_FILE_NAME)
        if (manager.exportToFile(targetFile)) {
            Toast.makeText(
                requireContext(),
                getString(R.string.vcode_templates_export_success, targetFile.absolutePath),
                Toast.LENGTH_SHORT
            ).show()
        } else {
            Toast.makeText(
                requireContext(),
                R.string.vcode_templates_export_error,
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun importTemplates() {
        val manager = templateManager ?: return
        val projectsDir = FileUtils.getProjectsDirectory()
        val sourceFile = File(projectsDir, FileTemplateManager.TEMPLATES_FILE_NAME)
        if (!sourceFile.exists()) {
            Toast.makeText(
                requireContext(),
                R.string.vcode_templates_file_not_found,
                Toast.LENGTH_LONG
            ).show()
            return
        }
        if (manager.importFromFile(sourceFile)) {
            updateList()
            Toast.makeText(
                requireContext(),
                R.string.vcode_templates_import_success,
                Toast.LENGTH_SHORT
            ).show()
        } else {
            Toast.makeText(
                requireContext(),
                R.string.vcode_templates_import_error,
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun openTemplatesJsonInEditor() {
        val manager = templateManager ?: return
        val projectsDir = FileUtils.getProjectsDirectory()
        if (!projectsDir.exists()) projectsDir.mkdirs()
        val templatesFile = File(projectsDir, FileTemplateManager.TEMPLATES_FILE_NAME)
        if (!templatesFile.exists()) {
            manager.exportToFile(templatesFile)
        }
        val intent = Intent(requireContext(), EditorActivity::class.java).apply {
            putExtra(EditorActivity.EXTRA_PROJECT_PATH, projectsDir.absolutePath)
            putExtra(EditorActivity.EXTRA_PROJECT_NAME, "VCodeProjects")
            putExtra(EditorActivity.EXTRA_OPEN_FILE_PATH, templatesFile.absolutePath)
        }
        startActivity(intent)
    }

    companion object {
        private const val STATE_DIALOG_OPEN = "state_edit_template_dialog_open"
        private const val STATE_EDITING_TEMPLATE_ID = "state_editing_template_id"

        @JvmStatic
        fun newInstance(): TemplatesSettingsFragment = TemplatesSettingsFragment()
    }
}

@Composable
private fun TemplatesSettingsScreen(
    templates: List<FileTemplate>,
    onBack: () -> Unit,
    onOpenMenu: () -> Unit,
    onAddTemplate: () -> Unit,
    onTemplateClick: (FileTemplate) -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    var query by rememberSaveable { mutableStateOf("") }

    val filtered = remember(templates, query) {
        val q = query.trim().lowercase(Locale.getDefault())
        if (q.isEmpty()) templates
        else templates.filter { t ->
            t.name.lowercase(Locale.getDefault()).contains(q) ||
                t.extension.lowercase(Locale.getDefault()).contains(q) ||
                t.content.lowercase(Locale.getDefault()).contains(q)
        }
    }

    SettingsScreenScaffold(
        title = stringResource(R.string.vcode_settings_category_templates),
        onNavigateBack = onBack,
        scrollable = false,
        actions = {
            IconButton(
                onClick = onOpenMenu,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    painter = painterResource(id = EditorUiR.drawable.ic_ellipsis_vertical),
                    contentDescription = stringResource(com.cocode.vcode.ide.editor.ui.R.string.vcode_action_more_options),
                    tint = colors.textPrimary,
                    modifier = Modifier.size(20.dp)
                )
            }
        },
        floatingActionButton = {
            VCodeFab(
                iconRes = R.drawable.ic_plus,
                contentDescription = null,
                onClick = onAddTemplate
            )
        }
    ) {
        SettingsSearchBar(
            query = query,
            placeholder = stringResource(R.string.vcode_search_templates_hint),
            onQueryChange = { query = it },
            onClear = { query = "" },
            modifier = Modifier.padding(top = 4.dp)
        )

        if (filtered.isEmpty()) {
            VCodeEmptyState(
                iconRes = EditorUiR.drawable.ic_file_lines,
                title = stringResource(R.string.vcode_no_templates_found)
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 88.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(filtered, key = { it.id }) { template ->
                    TemplateCard(
                        template = template,
                        onClick = { onTemplateClick(template) }
                    )
                }
            }
        }
    }
}

@Composable
private fun TemplateCard(
    template: FileTemplate,
    onClick: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val extLabel = template.extension.trimStart('.').uppercase(Locale.getDefault()).ifBlank { "TXT" }
    val previewLine = template.content.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.bgCard,
        border = BorderStroke(1.dp, colors.divider),
        shadowElevation = 0.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(colors.primaryContainer)
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = ".$extLabel",
                    color = colors.onPrimaryContainer,
                    style = typography.codeBadge.copy(fontWeight = FontWeight.SemiBold)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = template.name,
                    color = colors.textPrimary,
                    style = typography.rowTitle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (previewLine.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = previewLine,
                        color = colors.textSecondary,
                        style = typography.codeBadge.copy(fontWeight = FontWeight.Normal),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
