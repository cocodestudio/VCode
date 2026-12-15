package com.cocode.vcode.ide.ui.settings

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.OneShotPreDrawListener
import androidx.fragment.app.Fragment
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.core.keybinding.KeyCommand
import com.cocode.vcode.ide.core.keybinding.KeyStroke
import com.cocode.vcode.ide.core.keybinding.KeybindingManager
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
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Keyboard shortcuts settings screen with live search, grouped keybinding cards,
 * monospace keycap pills, and import/export/reset actions.
 */
class KeyboardSettingsFragment : Fragment() {

    private lateinit var keybindingManager: KeybindingManager
    private val refreshTick = mutableIntStateOf(0)

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        postponeEnterTransition(300, TimeUnit.MILLISECONDS)
        keybindingManager = KeybindingManager.getInstance()

        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VCodeTheme {
                    KeyboardSettingsScreen(
                        keybindingManager = keybindingManager,
                        refreshTick = refreshTick.intValue,
                        onBack = { requireActivity().onBackPressedDispatcher.onBackPressed() },
                        onOpenMenu = { showOverflowMenu() },
                        onCommandClick = { cmd -> showEditKeybindingDialog(cmd) }
                    )
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        childFragmentManager.setFragmentResultListener(EditKeybindingDialog.REQUEST_KEY, this) { _, bundle ->
            if (bundle.getBoolean(EditKeybindingDialog.RESULT_UPDATED, false)) {
                refreshTick.intValue++
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        OneShotPreDrawListener.add(view) { startPostponedEnterTransition() }
    }

    private fun showEditKeybindingDialog(command: KeyCommand) {
        EditKeybindingDialog.newInstance(command.commandId)
            .show(childFragmentManager, "EditKeybindingDialog")
    }

    private fun showOverflowMenu() {
        val items = listOf(
            ActionItem(
                id = "reset",
                title = getString(R.string.vcode_formatter_reset_defaults),
                subtitle = getString(R.string.vcode_reset_keybindings_desc),
                iconRes = R.drawable.ic_rotate_left,
                isDestructive = true
            ),
            ActionItem(
                id = "export",
                title = getString(R.string.vcode_export_keybindings),
                subtitle = getString(R.string.vcode_export_keybindings_desc),
                iconRes = R.drawable.ic_floppy_disk
            ),
            ActionItem(
                id = "import",
                title = getString(R.string.vcode_import_keybindings),
                subtitle = getString(R.string.vcode_import_keybindings_desc),
                iconRes = R.drawable.ic_folder_open
            ),
            ActionItem(
                id = "edit",
                title = getString(R.string.vcode_edit_keybindings_json),
                subtitle = getString(R.string.vcode_edit_keybindings_json_desc),
                iconRes = com.cocode.vcode.ide.editor.ui.R.drawable.ic_code
            )
        )
        val config = OptionsSheetConfig(
            requestKey = "keyboard_options",
            title = getString(R.string.vcode_settings_actions),
            layoutStyle = OptionsLayoutStyle.LIST,
            items = items
        )
        UnifiedOptionsBottomSheet.newInstance(config)
            .setOnOptionSelectedListener { id ->
                when (id) {
                    "reset" -> resetAllToDefaults()
                    "export" -> exportKeybindings()
                    "import" -> importKeybindings()
                    "edit" -> openKeybindingsInEditor()
                }
            }
            .show(childFragmentManager, "KeyboardOptionsBottomSheet")
    }

    private fun resetAllToDefaults() {
        keybindingManager.resetToDefaults()
        refreshTick.intValue++
        Toast.makeText(
            requireContext(),
            R.string.vcode_keybindings_reset_success,
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun exportKeybindings() {
        val projectsDir = FileUtils.getProjectsDirectory()
        if (!projectsDir.exists()) projectsDir.mkdirs()
        val targetFile = File(projectsDir, "keybindings.json")
        if (keybindingManager.exportToFile(targetFile)) {
            Toast.makeText(
                requireContext(),
                getString(R.string.vcode_keybindings_export_success, targetFile.absolutePath),
                Toast.LENGTH_SHORT
            ).show()
        } else {
            Toast.makeText(
                requireContext(),
                R.string.vcode_keybindings_export_error,
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun importKeybindings() {
        val projectsDir = FileUtils.getProjectsDirectory()
        val sourceFile = File(projectsDir, "keybindings.json")
        if (!sourceFile.exists()) {
            Toast.makeText(
                requireContext(),
                R.string.vcode_keybindings_file_not_found,
                Toast.LENGTH_LONG
            ).show()
            return
        }

        val result = keybindingManager.importFromFile(sourceFile)
        if (result.isSuccess) {
            refreshTick.intValue++
            if (result.conflictCount > 0) {
                Toast.makeText(
                    requireContext(),
                    getString(R.string.vcode_keybindings_import_success_conflicts, result.conflictCount),
                    Toast.LENGTH_LONG
                ).show()
            } else {
                Toast.makeText(
                    requireContext(),
                    R.string.vcode_keybindings_import_success,
                    Toast.LENGTH_SHORT
                ).show()
            }
        } else {
            Toast.makeText(
                requireContext(),
                R.string.vcode_keybindings_import_error,
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun openKeybindingsInEditor() {
        val projectsDir = FileUtils.getProjectsDirectory()
        if (!projectsDir.exists()) projectsDir.mkdirs()
        val keybindingsFile = File(projectsDir, "keybindings.json")
        if (!keybindingsFile.exists()) {
            keybindingManager.exportToFile(keybindingsFile)
        }
        val intent = Intent(requireContext(), EditorActivity::class.java).apply {
            putExtra(EditorActivity.EXTRA_PROJECT_PATH, projectsDir.absolutePath)
            putExtra(EditorActivity.EXTRA_PROJECT_NAME, "VCodeProjects")
            putExtra(EditorActivity.EXTRA_OPEN_FILE_PATH, keybindingsFile.absolutePath)
        }
        startActivity(intent)
    }

    companion object {
        @JvmStatic
        fun newInstance(): KeyboardSettingsFragment = KeyboardSettingsFragment()
    }
}

private data class KeybindingEntry(
    val command: KeyCommand,
    val title: String,
    val category: String,
    val stroke: KeyStroke?
)

@Composable
private fun KeyboardSettingsScreen(
    keybindingManager: KeybindingManager,
    refreshTick: Int,
    onBack: () -> Unit,
    onOpenMenu: () -> Unit,
    onCommandClick: (KeyCommand) -> Unit
) {
    val context = LocalContext.current
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    var query by remember { mutableStateOf("") }

    val entries = remember(refreshTick) {
        keybindingManager.allCommands.map { cmd ->
            val title = context.getString(KeyCommandUiMapper.getTitleResId(cmd))
            val category = cmd.commandId.substringBefore('.').replaceFirstChar {
                if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString()
            }
            KeybindingEntry(
                command = cmd,
                title = title,
                category = category,
                stroke = keybindingManager.getKeyStroke(cmd)
            )
        }
    }

    val filtered = remember(entries, query) {
        val q = query.trim().lowercase(Locale.getDefault())
        if (q.isEmpty()) entries
        else entries.filter { entry ->
            val keyText = entry.stroke?.toDisplayString()?.lowercase(Locale.getDefault()).orEmpty()
            entry.title.lowercase(Locale.getDefault()).contains(q) ||
                entry.command.commandId.lowercase(Locale.getDefault()).contains(q) ||
                keyText.contains(q)
        }
    }

    val grouped = remember(filtered) {
        filtered.groupBy { it.category }.toList()
    }

    SettingsScreenScaffold(
        title = stringResource(R.string.vcode_keyboard_shortcuts_title),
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
        }
    ) {
        SettingsSearchBar(
            query = query,
            placeholder = stringResource(R.string.vcode_search_shortcuts_hint),
            onQueryChange = { query = it },
            onClear = { query = "" },
            modifier = Modifier.padding(top = 4.dp)
        )

        if (grouped.isEmpty()) {
            VCodeEmptyState(
                iconRes = EditorUiR.drawable.ic_magnifying_glass,
                title = stringResource(R.string.vcode_no_matching_shortcuts)
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                grouped.forEach { (category, groupItems) ->
                    item(key = "header_$category") {
                        Text(
                            text = category.uppercase(),
                            color = colors.textSecondary,
                            style = typography.sectionHeader,
                            modifier = Modifier.padding(start = 4.dp, bottom = 6.dp)
                        )
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = colors.bgCard,
                            border = BorderStroke(1.dp, colors.divider),
                            shadowElevation = 0.dp
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                groupItems.forEachIndexed { idx, entry ->
                                    KeybindingRow(
                                        entry = entry,
                                        onClick = { onCommandClick(entry.command) }
                                    )
                                    if (idx < groupItems.lastIndex) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 16.dp)
                                                .height(1.dp)
                                                .background(colors.divider)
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
}

@Composable
private fun KeybindingRow(
    entry: KeybindingEntry,
    onClick: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        ) {
            Text(
                text = entry.title,
                color = colors.textPrimary,
                style = typography.rowTitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = entry.command.commandId,
                color = colors.textSecondary,
                style = typography.codeBadge.copy(fontWeight = FontWeight.Normal),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        val stroke = entry.stroke
        if (stroke == null) {
            Text(
                text = stringResource(R.string.vcode_key_unassigned),
                color = colors.textHint,
                style = typography.description.copy(fontStyle = FontStyle.Italic)
            )
        } else {
            val parts = stroke.toDisplayParts()
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                parts.forEach { part ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(colors.bgElevated)
                            .border(1.dp, colors.outlineVariant, RoundedCornerShape(6.dp))
                            .padding(horizontal = 7.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = part,
                            color = colors.textPrimary,
                            style = typography.codeBadge
                        )
                    }
                }
            }
        }
    }
}
