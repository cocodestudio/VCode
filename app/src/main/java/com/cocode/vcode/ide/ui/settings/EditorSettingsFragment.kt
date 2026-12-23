package com.cocode.vcode.ide.ui.settings

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.core.view.OneShotPreDrawListener
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.core.terminal.userland.UserlandBootstrapManager
import com.cocode.vcode.ide.data.model.AppSettings
import com.cocode.vcode.ide.ui.dialogs.ConfirmDialogConfig
import com.cocode.vcode.ide.ui.dialogs.UnifiedConfirmDialog
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.ui.settings.components.SettingsNavigationRow
import com.cocode.vcode.ide.ui.settings.components.SettingsScreenScaffold
import com.cocode.vcode.ide.ui.settings.components.SettingsSection
import com.cocode.vcode.ide.ui.settings.components.SettingsStepperRow
import com.cocode.vcode.ide.ui.settings.components.SettingsToggleRow
import com.cocode.vcode.ide.ui.sheets.settings.DesktopTerminalInstallBottomSheet
import com.cocode.vcode.ide.utils.ExecutorProvider
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import java.util.concurrent.TimeUnit

/**
 * Code editor preferences organized into Typography & Indentation, Typing & Assistance,
 * Highlighting & Diagnostics, and Tools & Environment.
 */
class EditorSettingsFragment : Fragment() {

    private lateinit var viewModel: SettingsViewModel
    private val settingsState = mutableStateOf(AppSettings())
    private val desktopTerminalInstalledState = mutableStateOf(false)

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        postponeEnterTransition(300, TimeUnit.MILLISECONDS)
        viewModel = ViewModelProvider(requireActivity())[SettingsViewModel::class.java]
        viewModel.settingsLiveData.value?.let { settingsState.value = AppSettings(it) }
        desktopTerminalInstalledState.value =
            UserlandBootstrapManager.getInstance().isInstalled(requireContext())

        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                val settings = settingsState.value
                val darkTheme = when (settings.theme) {
                    AppSettings.Theme.DARK -> true
                    AppSettings.Theme.LIGHT -> false
                    else -> isSystemInDarkTheme()
                }
                VCodeTheme(darkTheme = darkTheme) {
                    SettingsScreenScaffold(
                        title = stringResource(R.string.vcode_settings_category_editor),
                        onNavigateBack = { requireActivity().onBackPressedDispatcher.onBackPressed() }
                    ) {
                        SettingsSection(title = stringResource(R.string.vcode_editor_section_typography)) {
                            SettingsStepperRow(
                                title = stringResource(R.string.vcode_setting_font_size),
                                description = stringResource(R.string.vcode_setting_font_size_desc),
                                valueLabel = "${settings.fontSize}px",
                                canDecrease = settings.fontSize > 8,
                                canIncrease = settings.fontSize < 32,
                                onDecrease = {
                                    if (settings.fontSize > 8) {
                                        viewModel.updateFontSize(settings.fontSize - 1)
                                    }
                                },
                                onIncrease = {
                                    if (settings.fontSize < 32) {
                                        viewModel.updateFontSize(settings.fontSize + 1)
                                    }
                                }
                            )
                            SettingsStepperRow(
                                title = stringResource(R.string.vcode_formatter_opt_tab_width),
                                description = stringResource(R.string.vcode_formatter_opt_tab_width_desc),
                                valueLabel = "${settings.tabSize}",
                                canDecrease = settings.tabSize > 1,
                                canIncrease = settings.tabSize < 16,
                                onDecrease = {
                                    if (settings.tabSize > 1) {
                                        viewModel.updateTabSize(settings.tabSize - 1)
                                    }
                                },
                                onIncrease = {
                                    if (settings.tabSize < 16) {
                                        viewModel.updateTabSize(settings.tabSize + 1)
                                    }
                                }
                            )
                            SettingsToggleRow(
                                title = stringResource(R.string.vcode_formatter_opt_use_tabs),
                                description = stringResource(R.string.vcode_formatter_opt_use_tabs_desc),
                                checked = !settings.insertSpaces,
                                onCheckedChange = { useTabs -> viewModel.updateInsertSpaces(!useTabs) }
                            )
                            SettingsToggleRow(
                                title = stringResource(R.string.word_wrap),
                                description = stringResource(R.string.word_wrap_desc),
                                checked = settings.wordWrap,
                                onCheckedChange = { viewModel.updateWordWrap(it) }
                            )
                            SettingsToggleRow(
                                title = stringResource(R.string.show_line_numbers),
                                description = stringResource(R.string.gutter_display_for_indices),
                                checked = settings.showLineNumbers,
                                onCheckedChange = { viewModel.updateLineNumbers(it) }
                            )
                        }

                        SettingsSection(title = stringResource(R.string.vcode_editor_section_typing)) {
                            SettingsToggleRow(
                                title = stringResource(R.string.auto_indent),
                                description = stringResource(R.string.automatically_handle_indentation),
                                checked = settings.autoIndent,
                                onCheckedChange = { viewModel.updateAutoIndent(it) }
                            )
                            SettingsToggleRow(
                                title = stringResource(R.string.auto_close_brackets),
                                description = stringResource(R.string.automatically_insert_matching_closing_symbols),
                                checked = settings.autoCloseBrackets,
                                onCheckedChange = { viewModel.updateAutoCloseBrackets(it) }
                            )
                            SettingsToggleRow(
                                title = stringResource(R.string.auto_close_quotes),
                                description = stringResource(R.string.auto_close_quotes_desc),
                                checked = settings.autoCloseQuotes,
                                onCheckedChange = { viewModel.updateAutoCloseQuotes(it) }
                            )
                            SettingsToggleRow(
                                title = stringResource(R.string.auto_close_tags),
                                description = stringResource(R.string.auto_close_tags_desc),
                                checked = settings.autoCloseHtmlTags,
                                onCheckedChange = { viewModel.updateAutoCloseHtmlTags(it) }
                            )
                            SettingsToggleRow(
                                title = stringResource(R.string.vcode_setting_delete_matching_pairs),
                                description = stringResource(R.string.vcode_setting_delete_matching_pairs_desc),
                                checked = settings.deleteMatchingPairs,
                                onCheckedChange = { viewModel.updateDeleteMatchingPairs(it) }
                            )
                            SettingsToggleRow(
                                title = stringResource(R.string.vcode_setting_accept_completion_on_enter),
                                description = stringResource(R.string.vcode_setting_accept_completion_on_enter_desc),
                                checked = settings.acceptCompletionOnEnter,
                                onCheckedChange = { viewModel.updateAcceptCompletionOnEnter(it) }
                            )
                        }

                        SettingsSection(title = stringResource(R.string.vcode_editor_section_highlighting)) {
                            SettingsToggleRow(
                                title = stringResource(R.string.vcode_setting_bracket_highlighting),
                                description = stringResource(R.string.vcode_setting_bracket_highlighting_desc),
                                checked = settings.bracketHighlighting,
                                onCheckedChange = { viewModel.updateBracketHighlighting(it) }
                            )
                            SettingsToggleRow(
                                title = stringResource(R.string.vcode_setting_rainbow_brackets),
                                description = stringResource(R.string.vcode_setting_rainbow_brackets_desc),
                                checked = settings.rainbowBrackets,
                                onCheckedChange = { viewModel.updateRainbowBrackets(it) }
                            )
                            SettingsToggleRow(
                                title = stringResource(R.string.vcode_setting_code_diagnostics),
                                description = stringResource(R.string.vcode_setting_code_diagnostics_desc),
                                checked = settings.enableDiagnostics,
                                onCheckedChange = { viewModel.updateEnableDiagnostics(it) }
                            )
                            SettingsToggleRow(
                                title = stringResource(R.string.vcode_setting_squiggly_lines),
                                description = stringResource(R.string.vcode_setting_squiggly_lines_desc),
                                checked = settings.enableDiagnostics && settings.showSquigglyLines,
                                enabled = settings.enableDiagnostics,
                                onCheckedChange = { viewModel.updateShowSquigglyLines(it) }
                            )
                            SettingsToggleRow(
                                title = stringResource(R.string.vcode_setting_force_large_file_highlighting),
                                description = stringResource(R.string.vcode_setting_force_large_file_highlighting_desc),
                                checked = settings.forceLargeFileHighlighting,
                                onCheckedChange = { viewModel.updateForceLargeFileHighlighting(it) }
                            )
                        }

                        SettingsSection(title = stringResource(R.string.vcode_editor_section_tools)) {
                            SettingsToggleRow(
                                title = stringResource(R.string.vcode_setting_quick_symbol_bar),
                                description = stringResource(R.string.vcode_setting_quick_symbol_bar_desc),
                                checked = settings.showQuickSymbolBar,
                                onCheckedChange = { viewModel.updateShowQuickSymbolBar(it) }
                            )
                            SettingsNavigationRow(
                                title = stringResource(R.string.vcode_setting_customize_quick_symbols),
                                description = stringResource(R.string.vcode_setting_customize_quick_symbols_desc),
                                enabled = settings.showQuickSymbolBar,
                                onClick = {
                                    (activity as? SettingsActivity)?.navigateToCategory(
                                        QuickSymbolsSettingsFragment.newInstance()
                                    )
                                }
                            )
                            SettingsNavigationRow(
                                title = stringResource(R.string.vcode_setting_code_formatter),
                                description = stringResource(R.string.vcode_setting_code_formatter_desc),
                                onClick = {
                                    (activity as? SettingsActivity)?.navigateToCategory(
                                        FormatterSettingsFragment.newInstance()
                                    )
                                }
                            )
                            SettingsToggleRow(
                                title = stringResource(R.string.vcode_setting_desktop_terminal),
                                description = stringResource(R.string.vcode_setting_desktop_terminal_desc),
                                checked = desktopTerminalInstalledState.value,
                                onCheckedChange = { enable ->
                                    if (enable) handleEnableDesktopTerminal()
                                    else handleDisableDesktopTerminal()
                                }
                            )
                        }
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

    override fun onResume() {
        super.onResume()
        desktopTerminalInstalledState.value =
            UserlandBootstrapManager.getInstance().isInstalled(requireContext())
    }

    private fun handleEnableDesktopTerminal() {
        val manager = UserlandBootstrapManager.getInstance()
        if (manager.isInstalled(requireContext())) {
            desktopTerminalInstalledState.value = true
            return
        }

        DesktopTerminalInstallBottomSheet.show(
            parentFragmentManager,
            object : DesktopTerminalInstallBottomSheet.InstallListener {
                override fun onInstallSuccess() {
                    if (isAdded) {
                        desktopTerminalInstalledState.value =
                            manager.isInstalled(requireContext())
                    }
                }

                override fun onInstallCancelled() {
                    if (isAdded) {
                        desktopTerminalInstalledState.value =
                            manager.isInstalled(requireContext())
                    }
                }
            }
        )
    }

    private fun handleDisableDesktopTerminal() {
        val manager = UserlandBootstrapManager.getInstance()
        if (!manager.isInstalled(requireContext())) {
            desktopTerminalInstalledState.value = false
            return
        }

        val config = ConfirmDialogConfig(
            requestKey = "remove_bootstrap_confirm",
            title = getString(R.string.vcode_remove_desktop_terminal_title),
            message = getString(R.string.vcode_remove_desktop_terminal_desc),
            positiveLabel = getString(R.string.vcode_remove_desktop_terminal_confirm),
            negativeLabel = getString(EditorUiR.string.vcode_action_cancel),
            isDestructive = true,
            iconRes = R.drawable.ic_trash
        )
        UnifiedConfirmDialog.newInstance(config)
            .setOnConfirmListener {
                val appContext = requireContext().applicationContext
                ExecutorProvider.getInstance().runOnIo {
                    manager.uninstallBootstrap(appContext)
                    ExecutorProvider.getInstance().runOnMain {
                        if (isAdded) {
                            desktopTerminalInstalledState.value =
                                manager.isInstalled(requireContext())
                            Toast.makeText(
                                requireContext(),
                                R.string.vcode_desktop_terminal_removed,
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            }
            .setOnCancelListener {
                if (isAdded) {
                    desktopTerminalInstalledState.value =
                        manager.isInstalled(requireContext())
                }
            }
            .show(childFragmentManager, "UnifiedConfirmDialog")
    }

    companion object {
        @JvmStatic
        fun newInstance(): EditorSettingsFragment = EditorSettingsFragment()
    }
}
