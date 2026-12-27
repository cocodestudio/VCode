package com.cocode.vcode.ide.ui.settings

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.core.view.OneShotPreDrawListener
import androidx.fragment.app.Fragment
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.data.preferences.ConfigurationItem
import com.cocode.vcode.ide.data.preferences.ConfigurationRegistry
import com.cocode.vcode.ide.ui.settings.components.SettingsScreenScaffold
import com.cocode.vcode.ide.ui.settings.components.SettingsSection
import com.cocode.vcode.ide.ui.settings.components.SettingsSelectionRow
import com.cocode.vcode.ide.ui.settings.components.SettingsToggleRow
import com.cocode.vcode.ide.ui.settings.components.VCodeEmptyState
import com.cocode.vcode.ide.ui.sheets.common.InputFieldSpec
import com.cocode.vcode.ide.ui.sheets.common.InputKind
import com.cocode.vcode.ide.ui.sheets.common.InputSheetConfig
import com.cocode.vcode.ide.ui.sheets.common.UnifiedInputBottomSheet
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import java.util.concurrent.TimeUnit

/**
 * Dynamically renders configurable preferences registered by plugins and extensions
 * via [ConfigurationRegistry].
 */
class ExtensionSettingsFragment : Fragment() {

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        postponeEnterTransition(300, TimeUnit.MILLISECONDS)
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VCodeTheme {
                    ExtensionSettingsScreen(
                        onBack = { requireActivity().onBackPressedDispatcher.onBackPressed() },
                        onEditItem = { item, initialValue, onUpdated ->
                            showEditSheet(item, initialValue, onUpdated)
                        }
                    )
                }
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        OneShotPreDrawListener.add(view) { startPostponedEnterTransition() }
    }

    private fun showEditSheet(
        item: ConfigurationItem,
        initialValue: String,
        onUpdated: (Any) -> Unit
    ) {
        val isNumeric = item.type == Integer::class.java ||
            item.type == java.lang.Integer::class.java ||
            item.type == Long::class.java ||
            item.type == java.lang.Long::class.java

        val field = InputFieldSpec(
            key = item.key,
            label = item.title,
            initialValue = initialValue,
            inputType = if (isNumeric) InputKind.NUMBER else InputKind.TEXT,
            monospace = true
        )
        val config = InputSheetConfig(
            requestKey = "extension_setting_${item.key}",
            title = item.title,
            subtitle = item.description.takeIf { it.isNotBlank() },
            fields = listOf(field),
            positiveLabel = getString(R.string.vcode_action_save)
        )
        UnifiedInputBottomSheet.newInstance(config)
            .setOnSubmitListener { values ->
                val text = values[item.key].orEmpty().trim()
                val parsed: Any? = when (item.type) {
                    Integer::class.java, java.lang.Integer::class.java -> text.toIntOrNull()
                    Long::class.java, java.lang.Long::class.java -> text.toLongOrNull()
                    else -> text
                }
                if (parsed != null) {
                    ConfigurationRegistry.getInstance().set(item.key, parsed)
                    onUpdated(parsed)
                }
            }
            .show(childFragmentManager, "UnifiedInputBottomSheet")
    }

    companion object {
        @JvmStatic
        fun newInstance(): ExtensionSettingsFragment = ExtensionSettingsFragment()
    }
}

@Composable
private fun ExtensionSettingsScreen(
    onBack: () -> Unit,
    onEditItem: (ConfigurationItem, String, (Any) -> Unit) -> Unit
) {
    val registry = remember { ConfigurationRegistry.getInstance() }
    val items = remember { registry.allItems }
    val values = remember(items) {
        mutableStateMapOf<String, Any?>().apply {
            items.forEach { item ->
                put(item.key, registry.get(item.key) ?: item.defaultValue)
            }
        }
    }

    SettingsScreenScaffold(
        title = stringResource(R.string.vcode_settings_category_extensions),
        onNavigateBack = onBack,
        scrollable = items.isNotEmpty()
    ) {
        if (items.isEmpty()) {
            VCodeEmptyState(
                iconRes = R.drawable.ic_puzzle_piece,
                title = stringResource(R.string.vcode_no_extension_settings)
            )
        } else {
            val grouped = remember(items) {
                items.groupBy { it.category.ifBlank { "general" } }
            }
            grouped.forEach { (category, catItems) ->
                SettingsSection(title = category) {
                    catItems.forEach { item ->
                        val currentVal = values[item.key]
                        if (item.type == Boolean::class.java || item.type == java.lang.Boolean::class.java) {
                            val checked = (currentVal as? Boolean) ?: false
                            SettingsToggleRow(
                                title = item.title,
                                description = item.description,
                                checked = checked,
                                onCheckedChange = { newVal ->
                                    registry.set(item.key, newVal)
                                    values[item.key] = newVal
                                }
                            )
                        } else {
                            SettingsSelectionRow(
                                title = item.title,
                                description = item.description,
                                valueLabel = currentVal?.toString().orEmpty(),
                                onClick = {
                                    onEditItem(item, currentVal?.toString().orEmpty()) { updated ->
                                        values[item.key] = updated
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}
