package com.cocode.vcode.ide.ui.settings

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.core.view.OneShotPreDrawListener
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.data.model.AppSettings
import com.cocode.vcode.ide.ui.settings.components.SettingsScreenScaffold
import com.cocode.vcode.ide.ui.settings.components.SettingsSection
import com.cocode.vcode.ide.ui.settings.components.SettingsStepperRow
import com.cocode.vcode.ide.ui.settings.components.SettingsToggleRow
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import java.util.concurrent.TimeUnit

/**
 * General application preferences: auto-save, auto-save delay, tab close confirmation,
 * and in-app web preview.
 */
class GeneralSettingsFragment : Fragment() {

    private lateinit var viewModel: SettingsViewModel
    private val settingsState = mutableStateOf(AppSettings())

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
                val settings = settingsState.value
                val darkTheme = when (settings.theme) {
                    AppSettings.Theme.DARK -> true
                    AppSettings.Theme.LIGHT -> false
                    else -> isSystemInDarkTheme()
                }
                val delaySeconds = settings.autoSaveDelay.coerceIn(1, 30)

                VCodeTheme(darkTheme = darkTheme) {
                    SettingsScreenScaffold(
                        title = stringResource(R.string.vcode_settings_category_general),
                        onNavigateBack = { requireActivity().onBackPressedDispatcher.onBackPressed() }
                    ) {
                        SettingsSection(title = stringResource(R.string.vcode_general_section_files)) {
                            SettingsToggleRow(
                                title = stringResource(R.string.auto_save),
                                description = stringResource(R.string.automatically_save_file),
                                checked = settings.autoSave,
                                onCheckedChange = { viewModel.updateAutoSave(it) }
                            )
                            SettingsStepperRow(
                                title = stringResource(R.string.vcode_setting_auto_save_delay),
                                description = stringResource(R.string.vcode_setting_auto_save_delay_desc),
                                valueLabel = "${delaySeconds}s",
                                canDecrease = delaySeconds > 1,
                                canIncrease = delaySeconds < 30,
                                enabled = settings.autoSave,
                                onDecrease = {
                                    if (delaySeconds > 1) {
                                        viewModel.updateAutoSaveDelay(delaySeconds - 1)
                                    }
                                },
                                onIncrease = {
                                    if (delaySeconds < 30) {
                                        viewModel.updateAutoSaveDelay(delaySeconds + 1)
                                    }
                                }
                            )
                            SettingsToggleRow(
                                title = stringResource(R.string.vcode_setting_confirm_tab_close),
                                description = stringResource(R.string.vcode_setting_confirm_tab_close_desc),
                                checked = settings.confirmOnTabClose,
                                onCheckedChange = { viewModel.updateConfirmOnTabClose(it) }
                            )
                        }

                        SettingsSection(title = stringResource(R.string.vcode_general_section_preview)) {
                            SettingsToggleRow(
                                title = stringResource(R.string.in_app_preview),
                                description = stringResource(R.string.show_in_app_preview_directly_in_the_app),
                                checked = settings.openPreviewInApp,
                                onCheckedChange = { viewModel.updateOpenPreviewInApp(it) }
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

    companion object {
        @JvmStatic
        fun newInstance(): GeneralSettingsFragment = GeneralSettingsFragment()
    }
}
