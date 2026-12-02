package com.cocode.vcode.ide.ui.settings

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import com.cocode.vcode.ide.data.settings.SettingsService
import com.cocode.vcode.ide.di.IdeAppGraph
import com.cocode.vcode.ide.utils.FileUtils
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import java.io.File

/**
 * Zero-XML Jetpack Compose screen for configuring global formatter options,
 * previewing live formatted output, and exporting `.formatterrc` to the active project.
 */
class FormatterSettingsActivity : ComponentActivity() {

    private val settingsService: SettingsService by lazy {
        IdeAppGraph.getInstance().settingsService
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val initialSettings = settingsService.loadSettings()
        val extraRoot = intent?.getStringExtra(EXTRA_PROJECT_ROOT)
        val indexRoot = WorkspaceIndex.getInstance().projectRoot
        val projectRoot = when {
            !extraRoot.isNullOrBlank() -> File(extraRoot)
            !indexRoot.isNullOrBlank() -> File(indexRoot)
            else -> null
        }

        setContent {
            VCodeTheme {
                var settingsState by remember { mutableStateOf(AppSettings(initialSettings)) }
                val updateAndSave: (AppSettings) -> Unit = { updated ->
                    val copy = AppSettings(updated)
                    settingsState = copy
                    settingsService.saveSettings(copy)
                }

                FormatterSettingsScreen(
                    settings = settingsState,
                    projectRoot = projectRoot,
                    onUpdateSettings = updateAndSave,
                    onResetDefaults = {
                        val defaults = AppSettings(settingsState).apply {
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
                                this,
                                R.string.vcode_formatter_no_project_open,
                                Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            val opts = settingsState.toGlobalFormatterOverlay().mergeOnto(FormatterOptions.DEFAULT)
                            val yaml = FormatterConfigParser.serializeToYaml(opts)
                            val rcFile = File(projectRoot, ".formatterrc")
                            IdeScheduler.getInstance().runOnIo {
                                FileUtils.writeFile(rcFile, yaml)
                                IdeScheduler.getInstance().runOnUi {
                                    Toast.makeText(
                                        this,
                                        R.string.vcode_formatter_saved_project_rc,
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        }
                    },
                    onBack = { finish() }
                )
            }
        }
    }

    companion object {
        const val EXTRA_PROJECT_ROOT = "extra_project_root"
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
    val hasProjectRc = remember(projectRoot) {
        projectRoot != null && File(projectRoot, ".formatterrc").exists()
    }
    val activeOptions = remember(settings) {
        settings.toGlobalFormatterOverlay().mergeOnto(FormatterOptions.DEFAULT)
    }
    val previewOutput = remember(previewLang, activeOptions) {
        formatPreviewSample(previewLang, activeOptions)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bgDeep)
            .statusBarsPadding()
    ) {
        // Top App Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.bgSurface)
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_arrow_left),
                    contentDescription = null,
                    tint = colors.textPrimary
                )
            }
            Text(
                text = stringResource(R.string.vcode_setting_code_formatter),
                color = colors.textPrimary,
                fontFamily = typography.uiFontFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = 18.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onResetDefaults) {
                Text(
                    text = stringResource(R.string.vcode_formatter_reset_defaults),
                    color = colors.textSecondary,
                    fontFamily = typography.uiFontFamily,
                    fontWeight = FontWeight.Medium,
                    fontSize = 12.sp
                )
            }
            TextButton(onClick = onSaveProjectRc) {
                Text(
                    text = stringResource(R.string.vcode_formatter_save_project_rc),
                    color = colors.accentPrimary,
                    fontFamily = typography.uiFontFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.sp
                )
            }
        }
        HorizontalDivider(color = colors.divider, thickness = 1.dp)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (hasProjectRc) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = colors.primaryContainer,
                    border = BorderStroke(1.dp, colors.outline)
                ) {
                    Text(
                        text = stringResource(R.string.vcode_formatter_project_rc_banner),
                        color = colors.onPrimaryContainer,
                        fontFamily = typography.uiFontFamily,
                        fontWeight = FontWeight.Medium,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            // Live Preview Card
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.bgCard,
                border = BorderStroke(1.dp, colors.outline),
                shadowElevation = 1.dp
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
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
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            PreviewLanguage.entries.forEach { lang ->
                                val selected = lang == previewLang
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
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
                    Spacer(modifier = Modifier.height(10.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(colors.bgDeep)
                            .horizontalScroll(rememberScrollState())
                            .padding(10.dp)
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
            SectionCard(title = stringResource(R.string.vcode_formatter_section_general)) {
                ToggleRow(
                    title = stringResource(R.string.vcode_formatter_opt_format_on_save),
                    checked = settings.formatOnSave
                ) { v -> onUpdateSettings(AppSettings(settings).apply { formatOnSave = v }) }

                StepperRow(
                    title = stringResource(R.string.vcode_formatter_opt_print_width),
                    valueLabel = settings.formatPrintWidth.toString(),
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

                StepperRow(
                    title = stringResource(R.string.vcode_formatter_opt_tab_width),
                    valueLabel = settings.tabSize.toString(),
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

                ToggleRow(
                    title = stringResource(R.string.vcode_formatter_opt_use_tabs),
                    checked = !settings.insertSpaces
                ) { useTabs -> onUpdateSettings(AppSettings(settings).apply { insertSpaces = !useTabs }) }

                CycleOptionRow(
                    title = stringResource(R.string.vcode_formatter_opt_end_of_line),
                    currentLabel = settings.formatEndOfLine.name.lowercase(),
                    onClick = {
                        val values = EndOfLine.entries
                        val next = values[(settings.formatEndOfLine.ordinal + 1) % values.size]
                        onUpdateSettings(AppSettings(settings).apply { formatEndOfLine = next })
                    }
                )

                CycleOptionRow(
                    title = stringResource(R.string.vcode_formatter_opt_embedded),
                    currentLabel = settings.formatEmbeddedLanguageFormatting.name.lowercase(),
                    onClick = {
                        val next = if (settings.formatEmbeddedLanguageFormatting == EmbeddedLanguageFormatting.AUTO) {
                            EmbeddedLanguageFormatting.OFF
                        } else {
                            EmbeddedLanguageFormatting.AUTO
                        }
                        onUpdateSettings(AppSettings(settings).apply { formatEmbeddedLanguageFormatting = next })
                    }
                )
            }

            // Section 2: JS / TS
            SectionCard(title = stringResource(R.string.vcode_formatter_section_js_ts)) {
                ToggleRow(
                    title = stringResource(R.string.vcode_formatter_opt_semi),
                    checked = settings.formatSemi
                ) { v -> onUpdateSettings(AppSettings(settings).apply { formatSemi = v }) }

                ToggleRow(
                    title = stringResource(R.string.vcode_formatter_opt_single_quote),
                    checked = settings.formatSingleQuote
                ) { v -> onUpdateSettings(AppSettings(settings).apply { formatSingleQuote = v }) }

                CycleOptionRow(
                    title = stringResource(R.string.vcode_formatter_opt_quote_props),
                    currentLabel = settings.formatQuoteProps.name.lowercase().replace('_', '-'),
                    onClick = {
                        val values = QuoteProps.entries
                        val next = values[(settings.formatQuoteProps.ordinal + 1) % values.size]
                        onUpdateSettings(AppSettings(settings).apply { formatQuoteProps = next })
                    }
                )

                CycleOptionRow(
                    title = stringResource(R.string.vcode_formatter_opt_trailing_comma),
                    currentLabel = settings.formatTrailingComma.name.lowercase(),
                    onClick = {
                        val values = TrailingComma.entries
                        val next = values[(settings.formatTrailingComma.ordinal + 1) % values.size]
                        onUpdateSettings(AppSettings(settings).apply { formatTrailingComma = next })
                    }
                )

                ToggleRow(
                    title = stringResource(R.string.vcode_formatter_opt_bracket_spacing),
                    checked = settings.formatBracketSpacing
                ) { v -> onUpdateSettings(AppSettings(settings).apply { formatBracketSpacing = v }) }

                CycleOptionRow(
                    title = stringResource(R.string.vcode_formatter_opt_arrow_parens),
                    currentLabel = settings.formatArrowParens.name.lowercase(),
                    onClick = {
                        val next = if (settings.formatArrowParens == ArrowParens.ALWAYS) {
                            ArrowParens.AVOID
                        } else {
                            ArrowParens.ALWAYS
                        }
                        onUpdateSettings(AppSettings(settings).apply { formatArrowParens = next })
                    }
                )
            }

            // Section 3: HTML / JSX
            SectionCard(title = stringResource(R.string.vcode_formatter_section_html_jsx)) {
                ToggleRow(
                    title = stringResource(R.string.vcode_formatter_opt_jsx_single_quote),
                    checked = settings.formatJsxSingleQuote
                ) { v -> onUpdateSettings(AppSettings(settings).apply { formatJsxSingleQuote = v }) }

                ToggleRow(
                    title = stringResource(R.string.vcode_formatter_opt_bracket_same_line),
                    checked = settings.formatBracketSameLine
                ) { v -> onUpdateSettings(AppSettings(settings).apply { formatBracketSameLine = v }) }

                ToggleRow(
                    title = stringResource(R.string.vcode_formatter_opt_single_attr_per_line),
                    checked = settings.formatSingleAttributePerLine
                ) { v -> onUpdateSettings(AppSettings(settings).apply { formatSingleAttributePerLine = v }) }

                CycleOptionRow(
                    title = stringResource(R.string.vcode_formatter_opt_html_ws),
                    currentLabel = settings.formatHtmlWhitespaceSensitivity.name.lowercase(),
                    onClick = {
                        val values = HtmlWhitespaceSensitivity.entries
                        val next = values[(settings.formatHtmlWhitespaceSensitivity.ordinal + 1) % values.size]
                        onUpdateSettings(AppSettings(settings).apply { formatHtmlWhitespaceSensitivity = next })
                    }
                )

                ToggleRow(
                    title = stringResource(R.string.vcode_formatter_opt_vue_indent),
                    checked = settings.formatVueIndentScriptAndStyle
                ) { v -> onUpdateSettings(AppSettings(settings).apply { formatVueIndentScriptAndStyle = v }) }
            }

            // Section 4: Markdown & Pragma
            SectionCard(title = stringResource(R.string.vcode_formatter_section_md_pragma)) {
                CycleOptionRow(
                    title = stringResource(R.string.vcode_formatter_opt_prose_wrap),
                    currentLabel = settings.formatProseWrap.name.lowercase(),
                    onClick = {
                        val values = ProseWrap.entries
                        val next = values[(settings.formatProseWrap.ordinal + 1) % values.size]
                        onUpdateSettings(AppSettings(settings).apply { formatProseWrap = next })
                    }
                )

                ToggleRow(
                    title = stringResource(R.string.vcode_formatter_opt_require_pragma),
                    checked = settings.formatRequirePragma
                ) { v -> onUpdateSettings(AppSettings(settings).apply { formatRequirePragma = v }) }

                ToggleRow(
                    title = stringResource(R.string.vcode_formatter_opt_insert_pragma),
                    checked = settings.formatInsertPragma
                ) { v -> onUpdateSettings(AppSettings(settings).apply { formatInsertPragma = v }) }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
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

@Composable
private fun SectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.bgCard,
        border = BorderStroke(1.dp, colors.outline),
        shadowElevation = 1.dp
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = title,
                color = colors.accentPrimary,
                fontFamily = typography.uiFontFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = 12.sp,
                modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp)
            )
            content()
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            color = colors.textPrimary,
            fontFamily = typography.uiFontFamily,
            fontWeight = FontWeight.Medium,
            fontSize = 14.sp,
            modifier = Modifier.weight(1f)
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = colors.onPrimary,
                checkedTrackColor = colors.accentPrimary
            )
        )
    }
}

@Composable
private fun StepperRow(
    title: String,
    valueLabel: String,
    canDecrease: Boolean,
    canIncrease: Boolean,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            color = colors.textPrimary,
            fontFamily = typography.uiFontFamily,
            fontWeight = FontWeight.Medium,
            fontSize = 14.sp,
            modifier = Modifier.weight(1f)
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(colors.bgElevated)
                    .clickable(enabled = canDecrease, onClick = onDecrease)
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "-",
                    color = if (canDecrease) colors.textPrimary else colors.textHint,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = valueLabel,
                color = colors.textPrimary,
                fontFamily = typography.codeFontFamily,
                fontSize = 13.sp
            )
            Spacer(modifier = Modifier.width(12.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(colors.bgElevated)
                    .clickable(enabled = canIncrease, onClick = onIncrease)
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "+",
                    color = if (canIncrease) colors.textPrimary else colors.textHint,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
            }
        }
    }
}

@Composable
private fun CycleOptionRow(
    title: String,
    currentLabel: String,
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
        Text(
            text = title,
            color = colors.textPrimary,
            fontFamily = typography.uiFontFamily,
            fontWeight = FontWeight.Medium,
            fontSize = 14.sp,
            modifier = Modifier.weight(1f)
        )
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(colors.bgElevated)
                .padding(horizontal = 10.dp, vertical = 4.dp)
        ) {
            Text(
                text = currentLabel,
                color = colors.accentPrimary,
                fontFamily = typography.codeFontFamily,
                fontSize = 12.sp
            )
        }
    }
}
