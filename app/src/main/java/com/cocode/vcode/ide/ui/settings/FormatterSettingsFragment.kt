package com.cocode.vcode.ide.ui.settings

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.OneShotPreDrawListener
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.core.formatting.ArrowParens
import com.cocode.vcode.ide.core.formatting.EmbeddedLanguageFormatting
import com.cocode.vcode.ide.core.formatting.EndOfLine
import com.cocode.vcode.ide.core.formatting.FormatterConfigParser
import com.cocode.vcode.ide.core.formatting.FormatterOptions
import com.cocode.vcode.ide.core.formatting.HtmlWhitespaceSensitivity
import com.cocode.vcode.ide.core.formatting.ProseWrap
import com.cocode.vcode.ide.core.formatting.QuoteProps
import com.cocode.vcode.ide.core.formatting.TrailingComma
import com.cocode.vcode.ide.core.language.css.CssFormatter
import com.cocode.vcode.ide.core.language.html.HtmlFormatter
import com.cocode.vcode.ide.core.language.js.JsFormatter
import com.cocode.vcode.ide.core.language.json.JsonFormatter
import com.cocode.vcode.ide.core.language.md.MarkdownFormatter
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler
import com.cocode.vcode.ide.data.model.AppSettings
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.ui.settings.components.SettingsChoiceDialog
import com.cocode.vcode.ide.ui.settings.components.SettingsScreenScaffold
import com.cocode.vcode.ide.ui.settings.components.SettingsSection
import com.cocode.vcode.ide.ui.settings.components.SettingsSelectionRow
import com.cocode.vcode.ide.ui.settings.components.SettingsStepperRow
import com.cocode.vcode.ide.ui.settings.components.SettingsToggleRow
import com.cocode.vcode.ide.utils.FileUtils
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Zero-XML Jetpack Compose fragment hosted inside [SettingsActivity] for configuring
 * global formatter options, sharing [SettingsViewModel] and standard settings transitions.
 */
class FormatterSettingsFragment : Fragment() {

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

        val indexRoot = WorkspaceIndex.getInstance().projectRoot
        val projectRoot = indexRoot?.takeIf { it.isNotBlank() }?.let { File(it) }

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
                    val updateAndSave: (AppSettings) -> Unit = { updated ->
                        val copy = AppSettings(updated)
                        settingsState.value = copy
                        viewModel.saveSettings(copy)
                    }

                    FormatterSettingsScreen(
                        settings = current,
                        projectRoot = projectRoot,
                        onUpdateSettings = updateAndSave,
                        onResetDefaults = {
                            val defaults = AppSettings(current).apply {
                                val fresh = AppSettings()
                                formatOnSave = fresh.formatOnSave
                                formatPrintWidth = fresh.formatPrintWidth
                                tabSize = fresh.tabSize
                                insertSpaces = fresh.insertSpaces
                                formatSemi = fresh.formatSemi
                                formatSingleQuote = fresh.formatSingleQuote
                                formatQuoteProps = fresh.formatQuoteProps
                                formatJsxSingleQuote = fresh.formatJsxSingleQuote
                                formatTrailingComma = fresh.formatTrailingComma
                                formatBracketSpacing = fresh.formatBracketSpacing
                                formatBracketSameLine = fresh.formatBracketSameLine
                                formatArrowParens = fresh.formatArrowParens
                                formatRequirePragma = fresh.formatRequirePragma
                                formatInsertPragma = fresh.formatInsertPragma
                                formatProseWrap = fresh.formatProseWrap
                                formatHtmlWhitespaceSensitivity = fresh.formatHtmlWhitespaceSensitivity
                                formatVueIndentScriptAndStyle = fresh.formatVueIndentScriptAndStyle
                                formatEndOfLine = fresh.formatEndOfLine
                                formatEmbeddedLanguageFormatting = fresh.formatEmbeddedLanguageFormatting
                                formatSingleAttributePerLine = fresh.formatSingleAttributePerLine
                            }
                            updateAndSave(defaults)
                        },
                        onSaveProjectRc = {
                            if (projectRoot == null || !projectRoot.exists()) {
                                Toast.makeText(
                                    requireContext(),
                                    R.string.vcode_formatter_no_project_open,
                                    Toast.LENGTH_SHORT
                                ).show()
                            } else {
                                val opts = current.toGlobalFormatterOverlay().mergeOnto(FormatterOptions.DEFAULT)
                                val yaml = FormatterConfigParser.serializeToYaml(opts)
                                val rcFile = File(projectRoot, ".formatterrc")
                                IdeScheduler.getInstance().runOnIo {
                                    FileUtils.writeFile(rcFile, yaml)
                                    IdeScheduler.getInstance().runOnUi {
                                        if (isAdded) {
                                            Toast.makeText(
                                                requireContext(),
                                                R.string.vcode_formatter_saved_project_rc,
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    }
                                }
                            }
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
            }
        }
    }

    companion object {
        @JvmStatic
        fun newInstance(): FormatterSettingsFragment = FormatterSettingsFragment()
    }
}

enum class PreviewLanguage(val label: String, val sample: String) {
    JS(
        "JS",
        "const greet = (name) => { return { message: \"Hello \" + name, tags: [\"a\", \"b\", \"c\"] }; };"
    ),
    CSS(
        "CSS",
        ".card, .panel { color: #FFFFFF; padding: calc(8px + 4px); background: rgb(10, 20, 30); }"
    ),
    HTML(
        "HTML",
        "<div id=\"app\" class=\"card\" data-mode=\"preview\"><img src=\"logo.png\" alt=\"VCode\"><p>Hello<span>world</span></p></div>"
    ),
    JSON(
        "JSON",
        "{\"name\": \"vcode\", \"version\": 6.0, \"features\": [\"doc-ir\", \"range\"]}"
    ),
    MD(
        "MD",
        "# C#\n* item one\n* item two\n\nThis paragraph demonstrates how proseWrap and printWidth interact when formatting Markdown text."
    )
}

private data class ChoiceDialogState<T>(
    val title: String,
    val options: List<Pair<T, String>>,
    val selected: T,
    val onSelect: (T) -> Unit
)

@Composable
fun FormatterSettingsScreen(
    settings: AppSettings,
    projectRoot: File?,
    onUpdateSettings: (AppSettings) -> Unit,
    onResetDefaults: () -> Unit,
    onSaveProjectRc: () -> Unit,
    onBack: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    var previewLang by remember { mutableStateOf(PreviewLanguage.JS) }
    var activeChoiceDialog by remember { mutableStateOf<ChoiceDialogState<Any>?>(null) }

    val hasProjectRc = remember(projectRoot) {
        projectRoot != null && File(projectRoot, ".formatterrc").exists()
    }
    val activeOptions = remember(settings) {
        settings.toGlobalFormatterOverlay().mergeOnto(FormatterOptions.DEFAULT)
    }
    val previewOutput = remember(previewLang, activeOptions) {
        formatPreviewSample(previewLang, activeOptions)
    }

    SettingsScreenScaffold(
        title = stringResource(R.string.vcode_setting_code_formatter),
        onNavigateBack = onBack,
        actions = {
            IconButton(
                onClick = onResetDefaults,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_rotate_left),
                    contentDescription = stringResource(R.string.vcode_formatter_reset_defaults),
                    tint = colors.textPrimary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    ) {
        if (hasProjectRc) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = colors.primaryContainer,
                shadowElevation = 0.dp
            ) {
                Text(
                    text = stringResource(R.string.vcode_formatter_project_rc_banner),
                    color = colors.onPrimaryContainer,
                    fontFamily = typography.uiFontFamily,
                    fontWeight = FontWeight.Medium,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                )
            }
        }

        // Live Preview Card (16dp radius, 1dp hairline border, pill-track language switcher)
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = colors.bgCard,
            border = BorderStroke(1.dp, colors.divider),
            shadowElevation = 0.dp
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.vcode_formatter_live_preview),
                        color = colors.textPrimary,
                        fontFamily = typography.uiFontFamily,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp
                    )
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.bgElevated)
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        PreviewLanguage.entries.forEach { lang ->
                            val selected = lang == previewLang
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(if (selected) colors.accentPrimary else colors.bgElevated)
                                    .clickable { previewLang = lang }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = lang.label,
                                    color = if (selected) colors.onPrimary else colors.textSecondary,
                                    fontFamily = typography.uiFontFamily,
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.bgDeep)
                        .horizontalScroll(rememberScrollState())
                        .padding(12.dp)
                ) {
                    Text(
                        text = previewOutput.trimEnd(),
                        color = colors.textPrimary,
                        fontFamily = typography.codeFontFamily,
                        fontSize = 12.sp,
                        lineHeight = 18.sp
                    )
                }
            }
        }

        // Section 1: General & Automation
        SettingsSection(title = stringResource(R.string.vcode_formatter_section_general)) {
            SettingsToggleRow(
                title = stringResource(R.string.vcode_formatter_opt_format_on_save),
                description = stringResource(R.string.vcode_formatter_opt_format_on_save_desc),
                checked = settings.formatOnSave
            ) { v -> onUpdateSettings(AppSettings(settings).apply { formatOnSave = v }) }

            SettingsStepperRow(
                title = stringResource(R.string.vcode_formatter_opt_print_width),
                description = stringResource(R.string.vcode_formatter_opt_print_width_desc),
                valueLabel = "${settings.formatPrintWidth}",
                canDecrease = settings.formatPrintWidth > 40,
                canIncrease = settings.formatPrintWidth < 200,
                onDecrease = {
                    onUpdateSettings(AppSettings(settings).apply {
                        formatPrintWidth = FormatterOptions.clampPrintWidth(formatPrintWidth - 10)
                    })
                },
                onIncrease = {
                    onUpdateSettings(AppSettings(settings).apply {
                        formatPrintWidth = FormatterOptions.clampPrintWidth(formatPrintWidth + 10)
                    })
                }
            )

            SettingsStepperRow(
                title = stringResource(R.string.vcode_formatter_opt_tab_width),
                description = stringResource(R.string.vcode_formatter_opt_tab_width_desc),
                valueLabel = "${settings.tabSize}",
                canDecrease = settings.tabSize > 1,
                canIncrease = settings.tabSize < 16,
                onDecrease = {
                    onUpdateSettings(AppSettings(settings).apply {
                        tabSize = FormatterOptions.clampTabWidth(tabSize - 1)
                    })
                },
                onIncrease = {
                    onUpdateSettings(AppSettings(settings).apply {
                        tabSize = FormatterOptions.clampTabWidth(tabSize + 1)
                    })
                }
            )

            SettingsToggleRow(
                title = stringResource(R.string.vcode_formatter_opt_use_tabs),
                description = stringResource(R.string.vcode_formatter_opt_use_tabs_desc),
                checked = !settings.insertSpaces
            ) { useTabs -> onUpdateSettings(AppSettings(settings).apply { insertSpaces = !useTabs }) }

            val eolTitle = stringResource(R.string.vcode_formatter_opt_end_of_line)
            SettingsSelectionRow(
                title = eolTitle,
                description = stringResource(R.string.vcode_formatter_opt_end_of_line_desc),
                valueLabel = settings.formatEndOfLine.name.lowercase(),
                onClick = {
                    @Suppress("UNCHECKED_CAST")
                    activeChoiceDialog = ChoiceDialogState(
                        title = eolTitle,
                        options = EndOfLine.entries.map { it to it.name.lowercase() },
                        selected = settings.formatEndOfLine,
                        onSelect = { chosen ->
                            onUpdateSettings(AppSettings(settings).apply {
                                formatEndOfLine = chosen as EndOfLine
                            })
                        }
                    ) as ChoiceDialogState<Any>
                }
            )

            val embeddedTitle = stringResource(R.string.vcode_formatter_opt_embedded)
            SettingsSelectionRow(
                title = embeddedTitle,
                description = stringResource(R.string.vcode_formatter_opt_embedded_desc),
                valueLabel = settings.formatEmbeddedLanguageFormatting.name.lowercase(),
                onClick = {
                    @Suppress("UNCHECKED_CAST")
                    activeChoiceDialog = ChoiceDialogState(
                        title = embeddedTitle,
                        options = EmbeddedLanguageFormatting.entries.map { it to it.name.lowercase() },
                        selected = settings.formatEmbeddedLanguageFormatting,
                        onSelect = { chosen ->
                            onUpdateSettings(AppSettings(settings).apply {
                                formatEmbeddedLanguageFormatting = chosen as EmbeddedLanguageFormatting
                            })
                        }
                    ) as ChoiceDialogState<Any>
                }
            )
        }

        // Section 2: JS / TS
        SettingsSection(title = stringResource(R.string.vcode_formatter_section_js_ts)) {
            SettingsToggleRow(
                title = stringResource(R.string.vcode_formatter_opt_semi),
                description = stringResource(R.string.vcode_formatter_opt_semi_desc),
                checked = settings.formatSemi
            ) { v -> onUpdateSettings(AppSettings(settings).apply { formatSemi = v }) }

            SettingsToggleRow(
                title = stringResource(R.string.vcode_formatter_opt_single_quote),
                description = stringResource(R.string.vcode_formatter_opt_single_quote_desc),
                checked = settings.formatSingleQuote
            ) { v -> onUpdateSettings(AppSettings(settings).apply { formatSingleQuote = v }) }

            val quotePropsTitle = stringResource(R.string.vcode_formatter_opt_quote_props)
            SettingsSelectionRow(
                title = quotePropsTitle,
                description = stringResource(R.string.vcode_formatter_opt_quote_props_desc),
                valueLabel = settings.formatQuoteProps.name.lowercase().replace('_', '-'),
                onClick = {
                    @Suppress("UNCHECKED_CAST")
                    activeChoiceDialog = ChoiceDialogState(
                        title = quotePropsTitle,
                        options = QuoteProps.entries.map { it to it.name.lowercase().replace('_', '-') },
                        selected = settings.formatQuoteProps,
                        onSelect = { chosen ->
                            onUpdateSettings(AppSettings(settings).apply {
                                formatQuoteProps = chosen as QuoteProps
                            })
                        }
                    ) as ChoiceDialogState<Any>
                }
            )

            val trailingCommaTitle = stringResource(R.string.vcode_formatter_opt_trailing_comma)
            SettingsSelectionRow(
                title = trailingCommaTitle,
                description = stringResource(R.string.vcode_formatter_opt_trailing_comma_desc),
                valueLabel = settings.formatTrailingComma.name.lowercase(),
                onClick = {
                    @Suppress("UNCHECKED_CAST")
                    activeChoiceDialog = ChoiceDialogState(
                        title = trailingCommaTitle,
                        options = TrailingComma.entries.map { it to it.name.lowercase() },
                        selected = settings.formatTrailingComma,
                        onSelect = { chosen ->
                            onUpdateSettings(AppSettings(settings).apply {
                                formatTrailingComma = chosen as TrailingComma
                            })
                        }
                    ) as ChoiceDialogState<Any>
                }
            )

            SettingsToggleRow(
                title = stringResource(R.string.vcode_formatter_opt_bracket_spacing),
                description = stringResource(R.string.vcode_formatter_opt_bracket_spacing_desc),
                checked = settings.formatBracketSpacing
            ) { v -> onUpdateSettings(AppSettings(settings).apply { formatBracketSpacing = v }) }

            val arrowParensTitle = stringResource(R.string.vcode_formatter_opt_arrow_parens)
            SettingsSelectionRow(
                title = arrowParensTitle,
                description = stringResource(R.string.vcode_formatter_opt_arrow_parens_desc),
                valueLabel = settings.formatArrowParens.name.lowercase(),
                onClick = {
                    @Suppress("UNCHECKED_CAST")
                    activeChoiceDialog = ChoiceDialogState(
                        title = arrowParensTitle,
                        options = ArrowParens.entries.map { it to it.name.lowercase() },
                        selected = settings.formatArrowParens,
                        onSelect = { chosen ->
                            onUpdateSettings(AppSettings(settings).apply {
                                formatArrowParens = chosen as ArrowParens
                            })
                        }
                    ) as ChoiceDialogState<Any>
                }
            )
        }

        // Section 3: HTML / JSX
        SettingsSection(title = stringResource(R.string.vcode_formatter_section_html_jsx)) {
            SettingsToggleRow(
                title = stringResource(R.string.vcode_formatter_opt_jsx_single_quote),
                description = stringResource(R.string.vcode_formatter_opt_jsx_single_quote_desc),
                checked = settings.formatJsxSingleQuote
            ) { v -> onUpdateSettings(AppSettings(settings).apply { formatJsxSingleQuote = v }) }

            SettingsToggleRow(
                title = stringResource(R.string.vcode_formatter_opt_bracket_same_line),
                description = stringResource(R.string.vcode_formatter_opt_bracket_same_line_desc),
                checked = settings.formatBracketSameLine
            ) { v -> onUpdateSettings(AppSettings(settings).apply { formatBracketSameLine = v }) }

            SettingsToggleRow(
                title = stringResource(R.string.vcode_formatter_opt_single_attr_per_line),
                description = stringResource(R.string.vcode_formatter_opt_single_attr_per_line_desc),
                checked = settings.formatSingleAttributePerLine
            ) { v -> onUpdateSettings(AppSettings(settings).apply { formatSingleAttributePerLine = v }) }

            val htmlWsTitle = stringResource(R.string.vcode_formatter_opt_html_ws)
            SettingsSelectionRow(
                title = htmlWsTitle,
                description = stringResource(R.string.vcode_formatter_opt_html_ws_desc),
                valueLabel = settings.formatHtmlWhitespaceSensitivity.name.lowercase(),
                onClick = {
                    @Suppress("UNCHECKED_CAST")
                    activeChoiceDialog = ChoiceDialogState(
                        title = htmlWsTitle,
                        options = HtmlWhitespaceSensitivity.entries.map { it to it.name.lowercase() },
                        selected = settings.formatHtmlWhitespaceSensitivity,
                        onSelect = { chosen ->
                            onUpdateSettings(AppSettings(settings).apply {
                                formatHtmlWhitespaceSensitivity = chosen as HtmlWhitespaceSensitivity
                            })
                        }
                    ) as ChoiceDialogState<Any>
                }
            )

            SettingsToggleRow(
                title = stringResource(R.string.vcode_formatter_opt_vue_indent),
                description = stringResource(R.string.vcode_formatter_opt_vue_indent_desc),
                checked = settings.formatVueIndentScriptAndStyle
            ) { v -> onUpdateSettings(AppSettings(settings).apply { formatVueIndentScriptAndStyle = v }) }
        }

        // Section 4: Markdown & Pragma
        SettingsSection(title = stringResource(R.string.vcode_formatter_section_md_pragma)) {
            val proseWrapTitle = stringResource(R.string.vcode_formatter_opt_prose_wrap)
            SettingsSelectionRow(
                title = proseWrapTitle,
                description = stringResource(R.string.vcode_formatter_opt_prose_wrap_desc),
                valueLabel = settings.formatProseWrap.name.lowercase(),
                onClick = {
                    @Suppress("UNCHECKED_CAST")
                    activeChoiceDialog = ChoiceDialogState(
                        title = proseWrapTitle,
                        options = ProseWrap.entries.map { it to it.name.lowercase() },
                        selected = settings.formatProseWrap,
                        onSelect = { chosen ->
                            onUpdateSettings(AppSettings(settings).apply {
                                formatProseWrap = chosen as ProseWrap
                            })
                        }
                    ) as ChoiceDialogState<Any>
                }
            )

            SettingsToggleRow(
                title = stringResource(R.string.vcode_formatter_opt_require_pragma),
                description = stringResource(R.string.vcode_formatter_opt_require_pragma_desc),
                checked = settings.formatRequirePragma
            ) { v -> onUpdateSettings(AppSettings(settings).apply { formatRequirePragma = v }) }

            SettingsToggleRow(
                title = stringResource(R.string.vcode_formatter_opt_insert_pragma),
                description = stringResource(R.string.vcode_formatter_opt_insert_pragma_desc),
                checked = settings.formatInsertPragma
            ) { v -> onUpdateSettings(AppSettings(settings).apply { formatInsertPragma = v }) }
        }

        if (projectRoot != null && projectRoot.exists()) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = colors.bgCard,
                border = BorderStroke(1.dp, colors.divider),
                shadowElevation = 0.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onSaveProjectRc)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.vcode_formatter_save_project_rc),
                        color = colors.accentPrimary,
                        fontFamily = typography.uiFontFamily,
                        fontWeight = FontWeight.Medium,
                        fontSize = 14.sp,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        painter = painterResource(id = EditorUiR.drawable.ic_chevron_right),
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }

    activeChoiceDialog?.let { dialogState ->
        SettingsChoiceDialog(
            title = dialogState.title,
            options = dialogState.options,
            selected = dialogState.selected,
            onSelect = { chosen ->
                dialogState.onSelect(chosen)
                activeChoiceDialog = null
            },
            onDismiss = { activeChoiceDialog = null }
        )
    }
}

private fun formatPreviewSample(lang: PreviewLanguage, options: FormatterOptions): String {
    val safeOpts = options.copy(requirePragma = false, insertPragma = false)
    return when (lang) {
        PreviewLanguage.JS -> JsFormatter().format(lang.sample, safeOpts, 0, null).formattedText
        PreviewLanguage.CSS -> CssFormatter().format(lang.sample, safeOpts, 0, null).formattedText
        PreviewLanguage.HTML -> HtmlFormatter().format(lang.sample, safeOpts, 0, null).formattedText
        PreviewLanguage.JSON -> JsonFormatter().format(lang.sample, safeOpts, 0, null).formattedText
        PreviewLanguage.MD -> MarkdownFormatter().format(lang.sample, safeOpts, 0, null).formattedText
    }
}
