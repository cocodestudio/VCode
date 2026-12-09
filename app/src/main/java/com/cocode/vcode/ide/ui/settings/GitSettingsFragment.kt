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
import com.cocode.vcode.ide.ui.settings.components.SettingsNavigationRow
import com.cocode.vcode.ide.ui.settings.components.SettingsScreenScaffold
import com.cocode.vcode.ide.ui.settings.components.SettingsSection
import com.cocode.vcode.ide.ui.settings.components.SettingsTextInputRow
import com.cocode.vcode.ide.ui.settings.components.SettingsToggleRow
import com.cocode.vcode.ide.ui.sheets.git.GitAuthorInfoBottomSheet
import com.cocode.vcode.ide.ui.sheets.git.SshKeyBottomSheet
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import java.util.concurrent.TimeUnit

/**
 * Git settings screen managing repository defaults, file tree status badges,
 * author credentials, and SSH keys.
 */
class GitSettingsFragment : Fragment() {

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
                VCodeTheme(darkTheme = darkTheme) {
                    SettingsScreenScaffold(
                        title = stringResource(R.string.vcode_settings_category_git),
                        onNavigateBack = { requireActivity().onBackPressedDispatcher.onBackPressed() }
                    ) {
                        SettingsSection(title = stringResource(R.string.vcode_git_section_repository)) {
                            SettingsTextInputRow(
                                title = stringResource(R.string.vcode_setting_default_branch),
                                description = stringResource(R.string.vcode_setting_default_branch_desc),
                                value = settings.gitDefaultBranch ?: "",
                                placeholder = stringResource(R.string.main),
                                onValueChange = { branch ->
                                    val updated = branch.trim()
                                    settingsState.value = AppSettings(settings).apply {
                                        gitDefaultBranch = updated
                                    }
                                    viewModel.updateDefaultBranch(updated)
                                }
                            )
                            SettingsToggleRow(
                                title = stringResource(R.string.vcode_setting_git_file_tree_status),
                                description = stringResource(R.string.vcode_setting_git_file_tree_status_desc),
                                checked = settings.gitShowFileTreeStatus,
                                onCheckedChange = { viewModel.updateGitShowFileTreeStatus(it) }
                            )
                            SettingsToggleRow(
                                title = stringResource(R.string.vcode_confirm_hard_reset),
                                description = stringResource(R.string.extra_safety_step_for_destructive_actions),
                                checked = settings.gitConfirmHardReset,
                                onCheckedChange = { viewModel.updateConfirmHardReset(it) }
                            )
                        }

                        SettingsSection(title = stringResource(R.string.vcode_git_section_identity)) {
                            val authorName = settings.gitAuthorName?.trim().orEmpty()
                            val authorEmail = settings.gitAuthorEmail?.trim().orEmpty()
                            val credentialsDesc = if (authorName.isNotEmpty()) {
                                "$authorName <$authorEmail>"
                            } else {
                                stringResource(R.string.vcode_not_configured)
                            }
                            SettingsNavigationRow(
                                title = stringResource(R.string.vcode_git_credentials),
                                description = credentialsDesc,
                                onClick = {
                                    val buttonText = if (authorName.isEmpty() && authorEmail.isEmpty()) {
                                        getString(R.string.vcode_action_save)
                                    } else {
                                        getString(R.string.vcode_action_edit)
                                    }
                                    val sheet = GitAuthorInfoBottomSheet.newInstance(
                                        authorName,
                                        authorEmail,
                                        buttonText
                                    )
                                    sheet.setListener { n, e -> viewModel.updateGitCredentials(n, e) }
                                    sheet.show(childFragmentManager, "GitAuthorInfoBottomSheet")
                                }
                            )
                            SettingsNavigationRow(
                                title = stringResource(R.string.vcode_ssh_key),
                                description = stringResource(R.string.vcode_generate_ssh_key_desc),
                                onClick = {
                                    SshKeyBottomSheet.newInstance()
                                        .show(childFragmentManager, "SshKeyBottomSheet")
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

    companion object {
        @JvmStatic
        fun newInstance(): GitSettingsFragment = GitSettingsFragment()
    }
}
