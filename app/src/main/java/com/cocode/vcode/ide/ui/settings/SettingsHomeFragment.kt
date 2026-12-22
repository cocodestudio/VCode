package com.cocode.vcode.ide.ui.settings

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.view.OneShotPreDrawListener
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import com.cocode.vcode.ide.FeatureFlags
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.data.model.AppSettings
import com.cocode.vcode.ide.data.settings.SettingsJsonSerializer
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.ui.editor.EditorActivity
import com.cocode.vcode.ide.ui.settings.components.SettingsInfoTipCard
import com.cocode.vcode.ide.ui.settings.components.SettingsNavigationRow
import com.cocode.vcode.ide.ui.settings.components.SettingsScreenScaffold
import com.cocode.vcode.ide.ui.settings.components.SettingsSection
import com.cocode.vcode.ide.ui.settings.components.VCodeAlertDialog
import com.cocode.vcode.ide.ui.settings.components.openExternalUrl
import com.cocode.vcode.ide.ui.settings.components.openPlayStoreListing
import com.cocode.vcode.ide.ui.settings.components.shareAppLink
import com.cocode.vcode.ide.ui.sheets.common.ActionItem
import com.cocode.vcode.ide.ui.sheets.common.OptionsLayoutStyle
import com.cocode.vcode.ide.ui.sheets.common.OptionsSheetConfig
import com.cocode.vcode.ide.ui.sheets.common.UnifiedOptionsBottomSheet
import com.cocode.vcode.ide.utils.FileUtils
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Top-level settings hub displaying grouped category cards and JSON import/export actions.
 */
class SettingsHomeFragment : Fragment() {

    private lateinit var viewModel: SettingsViewModel
    private val settingsState = mutableStateOf(AppSettings())
    private val importErrorMessageState = mutableStateOf<String?>(null)
    private val pendingPermissionCallbackState = mutableStateOf<(() -> Unit)?>(null)

    private val pickSettingsFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            handleImportSettings(uri)
        }
    }

    private var pendingStorageAction: (() -> Unit)? = null

    private val requestStoragePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val action = pendingStorageAction
        pendingStorageAction = null
        if (granted && action != null) {
            action()
        } else if (!granted && isAdded) {
            Toast.makeText(
                requireContext(),
                R.string.vcode_settings_export_permission_required,
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        postponeEnterTransition(300, TimeUnit.MILLISECONDS)
        viewModel = ViewModelProvider(requireActivity())[SettingsViewModel::class.java]
        viewModel.settingsLiveData.value?.let { settingsState.value = AppSettings(it) }

        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                val current = settingsState.value
                val darkTheme = when (current.theme) {
                    AppSettings.Theme.DARK -> true
                    AppSettings.Theme.LIGHT -> false
                    else -> isSystemInDarkTheme()
                }
                VCodeTheme(darkTheme = darkTheme) {
                    val colors = VCodeTheme.colors
                    val context = LocalContext.current
                    SettingsScreenScaffold(
                        title = stringResource(R.string.settings),
                        onNavigateBack = { requireActivity().finish() },
                        actions = {
                            IconButton(
                                onClick = { showSettingsOptionsMenu() },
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
                        SettingsSection(title = stringResource(R.string.vcode_settings_section_workspace)) {
                            SettingsNavigationRow(
                                title = stringResource(R.string.vcode_settings_category_editor),
                                description = stringResource(R.string.vcode_settings_category_editor_desc),
                                iconRes = EditorUiR.drawable.ic_code,
                                onClick = { navigateTo(EditorSettingsFragment.newInstance()) }
                            )
                            SettingsNavigationRow(
                                title = stringResource(R.string.vcode_settings_category_appearance),
                                description = stringResource(R.string.vcode_settings_category_appearance_desc),
                                iconRes = R.drawable.ic_wand_magic,
                                onClick = { navigateTo(AppearanceSettingsFragment.newInstance()) }
                            )
                            SettingsNavigationRow(
                                title = stringResource(R.string.vcode_keyboard_shortcuts_title),
                                description = stringResource(R.string.vcode_settings_category_keyboard_desc),
                                iconRes = R.drawable.ic_keyboard,
                                onClick = { navigateTo(KeyboardSettingsFragment.newInstance()) }
                            )
                            SettingsNavigationRow(
                                title = stringResource(R.string.vcode_settings_category_templates),
                                description = stringResource(R.string.vcode_settings_category_templates_desc),
                                iconRes = EditorUiR.drawable.ic_file_lines,
                                onClick = { navigateTo(TemplatesSettingsFragment.newInstance()) }
                            )
                        }

                        SettingsSection(title = stringResource(R.string.vcode_settings_section_integrations)) {
                            SettingsNavigationRow(
                                title = stringResource(R.string.vcode_settings_category_git),
                                description = stringResource(R.string.vcode_settings_category_git_desc),
                                iconRes = EditorUiR.drawable.ic_git,
                                onClick = { navigateTo(GitSettingsFragment.newInstance()) }
                            )
                            SettingsNavigationRow(
                                title = stringResource(R.string.vcode_settings_category_general),
                                description = stringResource(R.string.vcode_settings_category_general_desc),
                                iconRes = EditorUiR.drawable.ic_gear,
                                onClick = { navigateTo(GeneralSettingsFragment.newInstance()) }
                            )
                            if (FeatureFlags.ENABLE_EXTENSIONS_SETTINGS) {
                                SettingsNavigationRow(
                                    title = stringResource(R.string.vcode_settings_category_extensions),
                                    description = stringResource(R.string.vcode_settings_category_extensions_desc),
                                    iconRes = R.drawable.ic_box,
                                    onClick = { navigateTo(ExtensionSettingsFragment.newInstance()) }
                                )
                            }
                        }

                        SettingsSection(title = stringResource(R.string.vcode_settings_section_community)) {
                            SettingsNavigationRow(
                                title = stringResource(R.string.vcode_settings_telegram_title),
                                description = stringResource(R.string.vcode_settings_telegram_subtitle),
                                iconRes = R.drawable.ic_telegram,
                                onClick = {
                                    openExternalUrl(
                                        context,
                                        TELEGRAM_COMMUNITY_URL
                                    )
                                }
                            )
                            SettingsNavigationRow(
                                title = stringResource(R.string.vcode_settings_github_repo_title),
                                description = stringResource(R.string.vcode_settings_github_repo_subtitle),
                                iconRes = R.drawable.ic_github,
                                onClick = {
                                    openExternalUrl(
                                        context,
                                        GITHUB_REPOSITORY_URL
                                    )
                                }
                            )
                            SettingsNavigationRow(
                                title = stringResource(R.string.vcode_settings_rate_title),
                                description = stringResource(R.string.vcode_settings_rate_subtitle),
                                iconRes = R.drawable.ic_star,
                                onClick = { openPlayStoreListing(context) }
                            )
                            SettingsNavigationRow(
                                title = stringResource(R.string.vcode_settings_share_title),
                                description = stringResource(R.string.vcode_settings_share_subtitle),
                                iconRes = R.drawable.ic_link,
                                onClick = { shareAppLink(context) }
                            )
                        }

                        SettingsInfoTipCard(
                            title = stringResource(R.string.vcode_settings_override_tip_title),
                            description = stringResource(R.string.vcode_settings_override_tip_desc),
                            actionLabel = stringResource(R.string.vcode_settings_override_tip_action),
                            onActionClick = {
                                openExternalUrl(
                                    context,
                                    PROJECT_SETTINGS_OVERRIDES_URL
                                )
                            }
                        )
                    }
                    importErrorMessageState.value?.let { errorMsg ->
                        VCodeAlertDialog(
                            title = stringResource(R.string.vcode_settings_import_error_title),
                            message = errorMsg,
                            confirmLabel = stringResource(android.R.string.ok),
                            onConfirm = { importErrorMessageState.value = null },
                            onDismiss = { importErrorMessageState.value = null }
                        )
                    }
                    pendingPermissionCallbackState.value?.let { retryAction ->
                        VCodeAlertDialog(
                            title = stringResource(R.string.vcode_settings_export_permission_title),
                            message = stringResource(R.string.vcode_settings_export_permission_required),
                            confirmLabel = stringResource(R.string.vcode_grant_permission),
                            dismissLabel = stringResource(android.R.string.cancel),
                            onConfirm = {
                                pendingPermissionCallbackState.value = null
                                launchStoragePermissionFlow(retryAction)
                            },
                            onDismiss = { pendingPermissionCallbackState.value = null }
                        )
                    }
                }
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        OneShotPreDrawListener.add(view) { startPostponedEnterTransition() }
        viewModel.settingsLiveData.observe(viewLifecycleOwner) { updated ->
            if (updated != null) {
                settingsState.value = AppSettings(updated)
            }
        }
    }

    private fun showSettingsOptionsMenu() {
        val items = listOf(
            ActionItem(
                id = "import",
                title = getString(R.string.vcode_settings_import),
                subtitle = getString(R.string.vcode_settings_import_desc),
                iconRes = R.drawable.ic_folder_open
            ),
            ActionItem(
                id = "export",
                title = getString(R.string.vcode_settings_export),
                subtitle = getString(R.string.vcode_settings_export_desc),
                iconRes = R.drawable.ic_floppy_disk
            ),
            ActionItem(
                id = "edit",
                title = getString(R.string.vcode_edit_settings_json),
                subtitle = getString(R.string.vcode_edit_settings_json_desc),
                iconRes = com.cocode.vcode.ide.editor.ui.R.drawable.ic_code
            )
        )
        val config = OptionsSheetConfig(
            requestKey = "settings_options",
            title = getString(R.string.vcode_settings_actions),
            layoutStyle = OptionsLayoutStyle.LIST,
            items = items
        )
        UnifiedOptionsBottomSheet.newInstance(config)
            .setOnOptionSelectedListener { id ->
                when (id) {
                    "import" -> pickSettingsFileLauncher.launch(arrayOf("application/json", "text/*", "*/*"))
                    "export" -> handleExportSettings()
                    "edit" -> openSettingsInEditor()
                }
            }
            .show(childFragmentManager, "SettingsOptionsBottomSheet")
    }

    private fun handleImportSettings(uri: Uri) {
        viewModel.importSettings(uri) { result ->
            if (!isAdded) return@importSettings
            if (result.isValid && result.settings != null) {
                when (result.settings.theme) {
                    AppSettings.Theme.LIGHT ->
                        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
                    AppSettings.Theme.DARK ->
                        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
                    else ->
                        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
                }
                Toast.makeText(
                    requireContext(),
                    R.string.vcode_settings_import_success,
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                showImportErrorDialog(result.errorMessage)
            }
        }
    }

    private fun showImportErrorDialog(errorMessage: String?) {
        if (!isAdded) return
        importErrorMessageState.value = errorMessage?.takeIf { it.isNotBlank() }
            ?: getString(R.string.vcode_settings_import_error_msg)
    }

    private fun handleExportSettings() {
        if (!FileUtils.hasExternalStorageWriteAccess(requireContext())) {
            showStoragePermissionRequiredDialog { handleExportSettings() }
            return
        }
        viewModel.exportSettings(object : SettingsViewModel.ExportCallback {
            override fun onSuccess(exportedFile: File) {
                if (!isAdded) return
                val message = getString(R.string.vcode_settings_export_success, exportedFile.absolutePath)
                Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show()
            }

            override fun onError(error: Exception?) {
                if (!isAdded) return
                val detail = error?.localizedMessage ?: getString(R.string.vcode_unknown_error)
                Toast.makeText(
                    requireContext(),
                    getString(R.string.vcode_settings_export_error, detail),
                    Toast.LENGTH_SHORT
                ).show()
            }
        })
    }

    private fun openSettingsInEditor() {
        if (!FileUtils.hasExternalStorageWriteAccess(requireContext())) {
            showStoragePermissionRequiredDialog { openSettingsInEditor() }
            return
        }
        val projectsDir = FileUtils.getProjectsDirectory()
        if (!projectsDir.exists()) {
            projectsDir.mkdirs()
        }
        val settingsFile = SettingsJsonSerializer.getProjectsExportFile()
        if (!settingsFile.exists()) {
            viewModel.exportSettings(object : SettingsViewModel.ExportCallback {
                override fun onSuccess(exportedFile: File) {
                    launchEditorWithFile(projectsDir, exportedFile)
                }

                override fun onError(error: Exception?) {
                    if (!isAdded) return
                    val detail = error?.localizedMessage ?: getString(R.string.vcode_unknown_error)
                    Toast.makeText(
                        requireContext(),
                        getString(R.string.vcode_settings_export_error, detail),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            })
            return
        }
        launchEditorWithFile(projectsDir, settingsFile)
    }

    private fun showStoragePermissionRequiredDialog(onRetryAfterGrant: () -> Unit) {
        if (!isAdded) return
        pendingPermissionCallbackState.value = onRetryAfterGrant
    }

    private fun launchStoragePermissionFlow(onRetryAfterGrant: () -> Unit) {
        if (!isAdded) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                    data = Uri.fromParts("package", requireContext().packageName, null)
                }
                startActivity(intent)
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            pendingStorageAction = onRetryAfterGrant
            requestStoragePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }

    private fun launchEditorWithFile(projectsDir: File, file: File) {
        if (!isAdded) return
        val intent = Intent(requireContext(), EditorActivity::class.java).apply {
            putExtra(EditorActivity.EXTRA_PROJECT_PATH, projectsDir.absolutePath)
            putExtra(EditorActivity.EXTRA_PROJECT_NAME, "VCodeProjects")
            putExtra(EditorActivity.EXTRA_OPEN_FILE_PATH, file.absolutePath)
        }
        startActivity(intent)
    }

    private fun navigateTo(fragment: Fragment) {
        (activity as? SettingsActivity)?.navigateToCategory(fragment)
    }

    companion object {
        private const val PROJECT_SETTINGS_OVERRIDES_URL =
            "https://github.com/cocodestudio/VCode/blob/master/docs/PROJECT_SETTINGS_OVERRIDES.md"
        private const val TELEGRAM_COMMUNITY_URL =
            "https://t.me/vcode_ide_community"
        private const val GITHUB_REPOSITORY_URL =
            "https://github.com/cocodestudio/VCode"

        @JvmStatic
        fun newInstance(): SettingsHomeFragment = SettingsHomeFragment()
    }
}
