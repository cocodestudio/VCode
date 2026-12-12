package com.cocode.vcode.ide.ui.settings

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.OneShotPreDrawListener
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.data.model.AppSettings
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.ui.settings.components.SettingsSection
import com.cocode.vcode.ide.ui.settings.components.VCodeAlertDialog
import com.cocode.vcode.ide.ui.settings.components.VCodeEmptyState
import com.cocode.vcode.ide.ui.settings.components.VCodePrimaryButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextField
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import java.util.concurrent.TimeUnit

private const val MAX_SYMBOL_LENGTH = 12

private val SUGGESTED_QUICK_SYMBOLS = listOf(
    "+", "-", "*", "&", "|", "$", "?", "%", "#", "@", "_", "~", "^", "\\", "`", ".", "===", "!==", "&&", "||", "??"
)

/**
 * Full-screen Compose settings fragment hosted by [SettingsActivity] for customizing,
 * reordering, and resetting the symbols shown in the editor's QuickSymbolBar.
 */
class QuickSymbolsSettingsFragment : Fragment() {

    private lateinit var viewModel: SettingsViewModel
    private val settingsState = mutableStateOf(AppSettings())
    private val activeSymbolsState = mutableStateOf<List<String>>(AppSettings.DEFAULT_QUICK_SYMBOLS)

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        postponeEnterTransition(300, TimeUnit.MILLISECONDS)
        viewModel = ViewModelProvider(requireActivity())[SettingsViewModel::class.java]
        viewModel.settingsLiveData.value?.let { current ->
            settingsState.value = AppSettings(current)
            activeSymbolsState.value = current.getQuickSymbolsList()
        }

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
                    QuickSymbolsSettingsScreen(
                        activeSymbols = activeSymbolsState.value,
                        onUpdateSymbols = { updated ->
                            val copy = updated.toList()
                            activeSymbolsState.value = copy
                            viewModel.updateQuickSymbols(copy)
                        },
                        onBack = { requireActivity().onBackPressedDispatcher.onBackPressed() }
                    )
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
                // Preserve an intentionally emptied list while editing so the empty state stays visible.
                val persisted = updated.quickSymbols
                if (persisted != null && persisted.isNotEmpty()) {
                    activeSymbolsState.value = persisted.toList()
                }
            }
        }
    }

    companion object {
        @JvmStatic
        fun newInstance(): QuickSymbolsSettingsFragment = QuickSymbolsSettingsFragment()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun QuickSymbolsSettingsScreen(
    activeSymbols: List<String>,
    onUpdateSymbols: (List<String>) -> Unit,
    onBack: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val toolbarHeight = dimensionResource(EditorUiR.dimen.vcode_app_toolbar_height)
    val horizontalGap = dimensionResource(EditorUiR.dimen.vcode_app_gap_horizontal)

    var selectedIndex by remember { mutableStateOf<Int?>(null) }
    var customInput by remember { mutableStateOf("") }
    var inputError by remember { mutableStateOf<String?>(null) }
    var showResetDialog by remember { mutableStateOf(false) }

    val isAtDefaults = remember(activeSymbols) {
        activeSymbols == AppSettings.DEFAULT_QUICK_SYMBOLS
    }

    val emptyErrorText = stringResource(R.string.vcode_customize_symbols_empty_error)
    val maxLenErrorText = stringResource(R.string.vcode_customize_symbols_max_length_error)
    val existsErrorText = stringResource(R.string.vcode_customize_symbols_exists_error)

    val handleAddSymbol = {
        val sym = customInput.trim()
        when {
            sym.isEmpty() -> inputError = emptyErrorText
            sym.length > MAX_SYMBOL_LENGTH -> inputError = maxLenErrorText
            activeSymbols.contains(sym) -> inputError = existsErrorText
            else -> {
                inputError = null
                customInput = ""
                onUpdateSymbols(activeSymbols + sym)
            }
        }
    }

    val removeAt: (Int) -> Unit = { idx ->
        if (idx in activeSymbols.indices) {
            val next = activeSymbols.toMutableList().apply { removeAt(idx) }
            selectedIndex = when (val current = selectedIndex) {
                null -> null
                idx -> null
                in (idx + 1)..activeSymbols.lastIndex -> current - 1
                else -> current
            }
            onUpdateSymbols(next)
        }
    }

    val moveSelected: (Int) -> Unit = { delta ->
        val idx = selectedIndex
        if (idx != null) {
            val target = idx + delta
            if (idx in activeSymbols.indices && target in activeSymbols.indices) {
                val next = activeSymbols.toMutableList()
                val item = next.removeAt(idx)
                next.add(target, item)
                selectedIndex = target
                onUpdateSymbols(next)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bgDeep)
    ) {
        // Sticky top bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(toolbarHeight)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    painter = painterResource(id = EditorUiR.drawable.ic_chevron_left),
                    contentDescription = null,
                    tint = colors.textPrimary,
                    modifier = Modifier.size(24.dp)
                )
            }
            Text(
                text = stringResource(R.string.vcode_customize_symbols_title),
                color = colors.textPrimary,
                style = typography.screenTitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 4.dp)
            )
            IconButton(
                onClick = { showResetDialog = true },
                enabled = !isAtDefaults,
                modifier = Modifier.size(40.dp)
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_rotate_left),
                    contentDescription = stringResource(R.string.vcode_customize_symbols_reset_defaults),
                    tint = if (isAtDefaults) colors.textHint.copy(alpha = 0.45f) else colors.textSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = horizontalGap)
                .padding(top = 8.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Section 1: Live Preview
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.vcode_customize_symbols_preview).uppercase(),
                    color = colors.textSecondary,
                    style = typography.sectionHeader,
                    modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)
                )

                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = colors.bgCard,
                    border = BorderStroke(1.dp, colors.divider),
                    shadowElevation = 0.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (activeSymbols.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 14.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = stringResource(R.string.vcode_customize_symbols_preview_empty),
                                color = colors.textHint,
                                style = typography.description
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 10.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            activeSymbols.forEach { sym ->
                                val isTextLabel = sym == "Tab"
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = colors.bgElevated,
                                    border = BorderStroke(1.dp, colors.divider),
                                    shadowElevation = 0.dp,
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = if (isTextLabel) 42.dp else 32.dp)
                                        .height(28.dp)
                                ) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier.padding(horizontal = 6.dp)
                                    ) {
                                        Text(
                                            text = sym,
                                            color = colors.textPrimary,
                                            style = if (isTextLabel) typography.badge else typography.code,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Section 2: Active Symbols
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.vcode_customize_symbols_active_title).uppercase(),
                    color = colors.textSecondary,
                    style = typography.sectionHeader,
                    modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)
                )

                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = colors.bgCard,
                    border = BorderStroke(1.dp, colors.divider),
                    shadowElevation = 0.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (activeSymbols.isEmpty()) {
                        VCodeEmptyState(
                            iconRes = R.drawable.ic_keyboard,
                            title = stringResource(R.string.vcode_customize_symbols_empty_title),
                            description = stringResource(R.string.vcode_customize_symbols_empty_desc),
                            actionLabel = stringResource(R.string.vcode_customize_symbols_reset_defaults_cta),
                            onActionClick = {
                                selectedIndex = null
                                inputError = null
                                onUpdateSymbols(AppSettings.DEFAULT_QUICK_SYMBOLS)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 24.dp)
                        )
                    } else {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            val currentSelection = selectedIndex
                            if (currentSelection != null && currentSelection in activeSymbols.indices) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(colors.bgSurface)
                                        .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = stringResource(
                                            R.string.vcode_customize_symbols_selected_label,
                                            activeSymbols[currentSelection]
                                        ),
                                        color = colors.textPrimary,
                                        style = typography.codeSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(
                                        onClick = { moveSelected(-1) },
                                        enabled = currentSelection > 0,
                                        modifier = Modifier.size(40.dp)
                                    ) {
                                        Icon(
                                            painter = painterResource(id = EditorUiR.drawable.ic_chevron_left),
                                            contentDescription = stringResource(R.string.vcode_customize_symbols_move_left_cd),
                                            tint = if (currentSelection > 0) colors.textPrimary else colors.textHint.copy(alpha = 0.45f),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    IconButton(
                                        onClick = { moveSelected(1) },
                                        enabled = currentSelection < activeSymbols.lastIndex,
                                        modifier = Modifier.size(40.dp)
                                    ) {
                                        Icon(
                                            painter = painterResource(id = EditorUiR.drawable.ic_chevron_right),
                                            contentDescription = stringResource(R.string.vcode_customize_symbols_move_right_cd),
                                            tint = if (currentSelection < activeSymbols.lastIndex) colors.textPrimary else colors.textHint.copy(alpha = 0.45f),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    IconButton(
                                        onClick = { removeAt(currentSelection) },
                                        modifier = Modifier.size(40.dp)
                                    ) {
                                        Icon(
                                            painter = painterResource(id = R.drawable.ic_trash),
                                            contentDescription = stringResource(
                                                R.string.vcode_customize_symbols_remove_cd,
                                                activeSymbols[currentSelection]
                                            ),
                                            tint = colors.accentError,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(1.dp)
                                        .background(colors.divider)
                                )
                            }

                            FlowRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                activeSymbols.forEachIndexed { index, sym ->
                                    val isSelected = index == selectedIndex
                                    val isTextLabel = sym == "Tab"
                                    val chipShape = RoundedCornerShape(8.dp)
                                    Surface(
                                        shape = chipShape,
                                        color = if (isSelected) colors.primaryContainer else colors.bgElevated,
                                        border = BorderStroke(
                                            1.dp,
                                            if (isSelected) colors.accentPrimary else colors.divider
                                        ),
                                        shadowElevation = 0.dp,
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 36.dp)
                                            .clip(chipShape)
                                            .clickable {
                                                selectedIndex = if (isSelected) null else index
                                            }
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(
                                                start = 10.dp,
                                                end = 6.dp,
                                                top = 6.dp,
                                                bottom = 6.dp
                                            ),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = sym,
                                                color = if (isSelected) colors.onPrimaryContainer else colors.textPrimary,
                                                style = if (isTextLabel) typography.badge else typography.code,
                                                maxLines = 1
                                            )
                                            Box(
                                                modifier = Modifier
                                                    .size(22.dp)
                                                    .clip(CircleShape)
                                                    .clickable { removeAt(index) },
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    painter = painterResource(id = EditorUiR.drawable.ic_xmark),
                                                    contentDescription = stringResource(
                                                        R.string.vcode_customize_symbols_remove_cd,
                                                        sym
                                                    ),
                                                    tint = if (isSelected) colors.onPrimaryContainer else colors.textSecondary,
                                                    modifier = Modifier.size(12.dp)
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

            // Section 3: Add Custom Symbol
            SettingsSection(title = stringResource(R.string.vcode_customize_symbols_add_title)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    VCodeTextField(
                        value = customInput,
                        onValueChange = {
                            customInput = it
                            if (inputError != null) inputError = null
                        },
                        modifier = Modifier.weight(1f),
                        placeholder = stringResource(R.string.vcode_customize_symbols_add_hint),
                        errorText = inputError,
                        monospace = true,
                        singleLine = true,
                        containerColor = colors.bgElevated,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { handleAddSymbol() })
                    )
                    VCodePrimaryButton(
                        text = stringResource(R.string.vcode_customize_symbols_add_button),
                        onClick = handleAddSymbol,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }

            // Section 4: Suggested Symbols
            SettingsSection(title = stringResource(R.string.vcode_customize_symbols_suggestions_title)) {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SUGGESTED_QUICK_SYMBOLS.forEach { sym ->
                        val activeIdx = activeSymbols.indexOf(sym)
                        val isActive = activeIdx >= 0
                        val chipShape = RoundedCornerShape(8.dp)
                        Surface(
                            shape = chipShape,
                            color = if (isActive) colors.primaryContainer else colors.bgElevated,
                            border = BorderStroke(
                                1.dp,
                                if (isActive) colors.accentPrimary else colors.divider
                            ),
                            shadowElevation = 0.dp,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 36.dp)
                                .clip(chipShape)
                                .clickable {
                                    if (isActive) {
                                        removeAt(activeIdx)
                                    } else {
                                        inputError = null
                                        onUpdateSymbols(activeSymbols + sym)
                                    }
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    painter = painterResource(
                                        id = if (isActive) R.drawable.ic_check else R.drawable.ic_plus
                                    ),
                                    contentDescription = null,
                                    tint = if (isActive) colors.onPrimaryContainer else colors.textSecondary,
                                    modifier = Modifier.size(12.dp)
                                )
                                Text(
                                    text = sym,
                                    color = if (isActive) colors.onPrimaryContainer else colors.textPrimary,
                                    style = typography.code,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showResetDialog) {
        VCodeAlertDialog(
            title = stringResource(R.string.vcode_customize_symbols_reset_title),
            message = stringResource(R.string.vcode_customize_symbols_reset_message),
            confirmLabel = stringResource(R.string.vcode_customize_symbols_reset_defaults),
            dismissLabel = stringResource(R.string.vcode_customize_symbols_cancel),
            isDestructive = true,
            onConfirm = {
                showResetDialog = false
                selectedIndex = null
                inputError = null
                onUpdateSymbols(AppSettings.DEFAULT_QUICK_SYMBOLS)
            },
            onDismiss = { showResetDialog = false }
        )
    }
}
