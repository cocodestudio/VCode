package com.cocode.vcode.ide.ui.settings

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.view.OneShotPreDrawListener
import androidx.fragment.app.Fragment
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.data.preferences.ConfigurationItem
import com.cocode.vcode.ide.data.preferences.ConfigurationRegistry
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.ui.settings.components.SettingsScreenScaffold
import com.cocode.vcode.ide.ui.settings.components.SettingsSection
import com.cocode.vcode.ide.ui.settings.components.SettingsSelectionRow
import com.cocode.vcode.ide.ui.settings.components.SettingsToggleRow
import com.cocode.vcode.ide.ui.settings.components.VCodeEmptyState
import com.cocode.vcode.ide.ui.settings.components.VCodeTextButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextField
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
                        onBack = { requireActivity().onBackPressedDispatcher.onBackPressed() }
                    )
                }
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        OneShotPreDrawListener.add(view) { startPostponedEnterTransition() }
    }

    companion object {
        @JvmStatic
        fun newInstance(): ExtensionSettingsFragment = ExtensionSettingsFragment()
    }
}

@Composable
private fun ExtensionSettingsScreen(onBack: () -> Unit) {
    val registry = remember { ConfigurationRegistry.getInstance() }
    val items = remember { registry.allItems }
    val values = remember(items) {
        mutableStateMapOf<String, Any?>().apply {
            items.forEach { item ->
                put(item.key, registry.get(item.key) ?: item.defaultValue)
            }
        }
    }
    var editingItem by remember { mutableStateOf<ConfigurationItem?>(null) }

    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    SettingsScreenScaffold(
        title = stringResource(R.string.vcode_settings_category_extensions),
        onNavigateBack = onBack,
        scrollable = items.isNotEmpty()
    ) {
        if (items.isEmpty()) {
            VCodeEmptyState(
                iconRes = R.drawable.ic_box,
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
                                onClick = { editingItem = item }
                            )
                        }
                    }
                }
            }
        }
    }

    editingItem?.let { item ->
        val currentText = values[item.key]?.toString().orEmpty()
        ExtensionValueEditDialog(
            item = item,
            initialValue = currentText,
            onSave = { raw ->
                val text = raw.trim()
                val parsed: Any? = when (item.type) {
                    Integer::class.java, java.lang.Integer::class.java -> text.toIntOrNull()
                    Long::class.java, java.lang.Long::class.java -> text.toLongOrNull()
                    else -> text
                }
                if (parsed != null) {
                    registry.set(item.key, parsed)
                    values[item.key] = parsed
                }
                editingItem = null
            },
            onDismiss = { editingItem = null }
        )
    }
}

@Composable
private fun ExtensionValueEditDialog(
    item: ConfigurationItem,
    initialValue: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    var text by remember(item.key) { mutableStateOf(initialValue) }
    val isNumeric = item.type == Integer::class.java ||
        item.type == java.lang.Integer::class.java ||
        item.type == Long::class.java ||
        item.type == java.lang.Long::class.java

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(0.86f)
                .widthIn(max = dimensionResource(EditorUiR.dimen.dialog_max_width))
                .imePadding(),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = colors.bgElevated,
                border = BorderStroke(1.dp, colors.divider),
                shadowElevation = 0.dp
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(20.dp)
                ) {
                Text(
                    text = item.title,
                    color = colors.textPrimary,
                    style = typography.dialogTitle
                )
                if (item.description.isNotBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = item.description,
                        color = colors.textSecondary,
                        style = typography.description
                    )
                }
                Spacer(modifier = Modifier.height(16.dp))
                VCodeTextField(
                    value = text,
                    onValueChange = { text = it },
                    monospace = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (isNumeric) KeyboardType.Number else KeyboardType.Text
                    )
                )
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    VCodeTextButton(
                        text = stringResource(EditorUiR.string.vcode_action_cancel),
                        onClick = onDismiss,
                        contentColor = colors.textSecondary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    VCodeTextButton(
                        text = stringResource(android.R.string.ok),
                        onClick = { onSave(text) },
                        contentColor = colors.accentPrimary
                    )
                }
            }
        }
        }
    }
}
