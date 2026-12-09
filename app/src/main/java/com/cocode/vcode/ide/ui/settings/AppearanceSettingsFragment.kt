package com.cocode.vcode.ide.ui.settings

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.OneShotPreDrawListener
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.data.model.AppSettings
import com.cocode.vcode.ide.ui.settings.components.SettingsScreenScaffold
import com.cocode.vcode.ide.ui.settings.components.SettingsSection
import com.cocode.vcode.ide.views.compose.theme.DarkVCodeColors
import com.cocode.vcode.ide.views.compose.theme.LightVCodeColors
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import java.util.concurrent.TimeUnit

/**
 * Theme & Appearance settings screen with visual theme swatches for System, Dark, and Light modes.
 */
class AppearanceSettingsFragment : Fragment() {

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
                val current = settingsState.value
                val systemDark = isSystemInDarkTheme()
                val darkTheme = when (current.theme) {
                    AppSettings.Theme.DARK -> true
                    AppSettings.Theme.LIGHT -> false
                    else -> systemDark
                }
                VCodeTheme(darkTheme = darkTheme) {
                    SettingsScreenScaffold(
                        title = stringResource(R.string.vcode_settings_category_appearance),
                        onNavigateBack = { requireActivity().onBackPressedDispatcher.onBackPressed() }
                    ) {
                        SettingsSection(title = stringResource(R.string.vcode_settings_category_appearance)) {
                            ThemeOptionRow(
                                title = stringResource(R.string.use_system_theme),
                                description = stringResource(R.string.vcode_theme_system_desc),
                                selected = current.theme == AppSettings.Theme.SYSTEM,
                                swatchBg = if (systemDark) DarkVCodeColors.bgDeep else LightVCodeColors.bgDeep,
                                swatchCard = if (systemDark) DarkVCodeColors.bgCard else LightVCodeColors.bgCard,
                                swatchAccent = if (systemDark) DarkVCodeColors.accentPrimary else LightVCodeColors.accentPrimary,
                                onClick = { selectTheme(AppSettings.Theme.SYSTEM) }
                            )
                            ThemeOptionRow(
                                title = stringResource(R.string.dark_theme),
                                description = stringResource(R.string.vcode_theme_dark_desc),
                                selected = current.theme == AppSettings.Theme.DARK,
                                swatchBg = DarkVCodeColors.bgDeep,
                                swatchCard = DarkVCodeColors.bgCard,
                                swatchAccent = DarkVCodeColors.accentPrimary,
                                onClick = { selectTheme(AppSettings.Theme.DARK) }
                            )
                            ThemeOptionRow(
                                title = stringResource(R.string.light_theme),
                                description = stringResource(R.string.vcode_theme_light_desc),
                                selected = current.theme == AppSettings.Theme.LIGHT,
                                swatchBg = LightVCodeColors.bgDeep,
                                swatchCard = LightVCodeColors.bgCard,
                                swatchAccent = LightVCodeColors.accentPrimary,
                                onClick = { selectTheme(AppSettings.Theme.LIGHT) }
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

    private fun selectTheme(theme: AppSettings.Theme) {
        viewModel.updateTheme(theme)
        val mode = when (theme) {
            AppSettings.Theme.DARK -> AppCompatDelegate.MODE_NIGHT_YES
            AppSettings.Theme.LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
            AppSettings.Theme.SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        AppCompatDelegate.setDefaultNightMode(mode)
    }

    companion object {
        @JvmStatic
        fun newInstance(): AppearanceSettingsFragment = AppearanceSettingsFragment()
    }
}

@Composable
private fun ThemeOptionRow(
    title: String,
    description: String,
    selected: Boolean,
    swatchBg: Color,
    swatchCard: Color,
    swatchAccent: Color,
    onClick: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = swatchBg,
            border = BorderStroke(1.dp, if (selected) colors.accentPrimary else colors.divider),
            shadowElevation = 0.dp,
            modifier = Modifier.size(width = 48.dp, height = 36.dp)
        ) {
            Column(
                modifier = Modifier.padding(6.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.65f)
                        .height(5.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(swatchAccent)
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(10.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(swatchCard)
                )
            }
        }
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = colors.textPrimary,
                fontFamily = typography.uiFontFamily,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                fontSize = 14.sp
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = description,
                color = colors.textSecondary,
                fontFamily = typography.uiFontFamily,
                fontSize = 12.sp,
                lineHeight = 16.sp
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        if (selected) {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(colors.accentPrimary),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_check),
                    contentDescription = null,
                    tint = colors.onPrimary,
                    modifier = Modifier.size(13.dp)
                )
            }
        } else {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .border(2.dp, colors.outlineVariant, CircleShape)
            )
        }
    }
}
