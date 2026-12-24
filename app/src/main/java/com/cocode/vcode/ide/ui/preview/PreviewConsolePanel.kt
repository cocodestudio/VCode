package com.cocode.vcode.ide.ui.preview

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.core.console.ConsoleLogEntry
import com.cocode.vcode.ide.ui.settings.components.VCodeEmptyState
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.cocode.vcode.ide.editor.ui.R as EditorUiR

/**
 * Virtualized DevTools console panel backed by LazyColumn with level/search filtering,
 * live error/warning counts, copy/clear controls, and an interactive JavaScript REPL input.
 */
@Composable
fun PreviewConsolePanel(
    state: PreviewUiState,
    isTabletSidePane: Boolean,
    isExpandedTall: Boolean,
    onToggleExpand: () -> Unit,
    onFilterChange: (ConsoleFilter) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onCopySingle: (ConsoleItem) -> Unit,
    onCopyAll: () -> Unit,
    onClear: () -> Unit,
    onClose: () -> Unit,
    onSubmitRepl: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val timeFormat = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

    val filtered = remember(state.consoleEntries, state.consoleFilter, state.consoleSearchQuery) {
        ConsoleLogBuffer.filter(state.consoleEntries, state.consoleFilter, state.consoleSearchQuery)
    }

    val listState = rememberLazyListState()
    val isAtBottom by remember {
        derivedStateOf {
            val layout = listState.layoutInfo
            val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: 0
            layout.totalItemsCount == 0 || lastVisible >= layout.totalItemsCount - 2
        }
    }

    LaunchedEffect(filtered.size) {
        if (filtered.isNotEmpty() && isAtBottom) {
            listState.scrollToItem(filtered.lastIndex)
        }
    }

    var replInput by remember { mutableStateOf("") }
    var historyIndex by remember { mutableIntStateOf(-1) }

    val containerShape = if (isTabletSidePane) {
        RoundedCornerShape(0.dp)
    } else {
        RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    }

    Surface(
        shape = containerShape,
        color = colors.bgSurface,
        border = BorderStroke(1.dp, colors.divider),
        shadowElevation = 0.dp,
        modifier = modifier.fillMaxSize()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Header bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .padding(start = 14.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    painter = painterResource(id = EditorUiR.drawable.ic_terminal),
                    contentDescription = null,
                    tint = colors.accentPrimary,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.vcode_console_logs),
                    style = typography.sectionHeader,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (state.errorCount > 0) {
                    Spacer(modifier = Modifier.width(6.dp))
                    CountBadge(text = state.errorCount.toString(), color = colors.accentError)
                }
                if (state.warnCount > 0) {
                    Spacer(modifier = Modifier.width(4.dp))
                    CountBadge(text = state.warnCount.toString(), color = colors.accentWarning)
                }
                Spacer(modifier = Modifier.weight(1f))
                PanelIconButton(
                    iconRes = EditorUiR.drawable.ic_copy,
                    contentDescription = stringResource(R.string.vcode_preview_console_copy_all),
                    tint = colors.textSecondary,
                    enabled = filtered.isNotEmpty(),
                    onClick = onCopyAll
                )
                PanelIconButton(
                    iconRes = R.drawable.ic_trash,
                    contentDescription = stringResource(R.string.vcode_console_clear),
                    tint = colors.accentError,
                    enabled = state.consoleEntries.isNotEmpty() || state.totalLogCount > 0,
                    onClick = onClear
                )
                if (!isTabletSidePane) {
                    PanelIconButton(
                        iconRes = if (isExpandedTall) EditorUiR.drawable.ic_chevron_down else R.drawable.ic_arrow_right,
                        contentDescription = stringResource(R.string.vcode_preview_console_expand),
                        tint = colors.textSecondary,
                        onClick = onToggleExpand
                    )
                }
                PanelIconButton(
                    iconRes = EditorUiR.drawable.ic_xmark,
                    contentDescription = stringResource(R.string.vcode_preview_console_close),
                    tint = colors.textSecondary,
                    onClick = onClose
                )
            }

            HorizontalDivider(color = colors.divider, thickness = 1.dp)

            // Filter chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ConsoleFilter.entries.forEach { filter ->
                    val selected = state.consoleFilter == filter
                    val label = when (filter) {
                        ConsoleFilter.ALL -> stringResource(R.string.vcode_filter_all)
                        ConsoleFilter.LOG -> stringResource(R.string.vcode_filter_log)
                        ConsoleFilter.INFO -> stringResource(R.string.vcode_filter_info)
                        ConsoleFilter.WARN -> stringResource(R.string.vcode_filter_warn)
                        ConsoleFilter.ERROR -> stringResource(R.string.vcode_filter_error)
                    }
                    val activeColor = when (filter) {
                        ConsoleFilter.ERROR -> colors.accentError
                        ConsoleFilter.WARN -> colors.accentWarning
                        else -> colors.accentPrimary
                    }
                    val bg = if (selected) activeColor.copy(alpha = 0.14f) else colors.bgCard
                    val border = if (selected) activeColor else colors.divider
                    val fg = if (selected) activeColor else colors.textSecondary

                    Box(
                        modifier = Modifier
                            .height(28.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(bg)
                            .border(1.dp, border, RoundedCornerShape(999.dp))
                            .clickable(role = Role.Tab) { onFilterChange(filter) }
                            .padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            style = typography.badge,
                            color = fg
                        )
                    }
                }
            }

            // Search input
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp)
                    .padding(bottom = 6.dp)
                    .height(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.bgCard)
                    .border(1.dp, colors.divider, RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    painter = painterResource(id = EditorUiR.drawable.ic_magnifying_glass),
                    contentDescription = null,
                    tint = colors.textHint,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Box(modifier = Modifier.weight(1f)) {
                    if (state.consoleSearchQuery.isEmpty()) {
                        Text(
                            text = stringResource(R.string.vcode_preview_console_search_hint),
                            style = typography.codeSmall,
                            color = colors.textHint
                        )
                    }
                    BasicTextField(
                        value = state.consoleSearchQuery,
                        onValueChange = onSearchQueryChange,
                        singleLine = true,
                        textStyle = typography.codeSmall.copy(color = colors.textPrimary),
                        cursorBrush = SolidColor(colors.accentPrimary),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (state.consoleSearchQuery.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(role = Role.Button) { onSearchQueryChange("") },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(id = EditorUiR.drawable.ic_xmark),
                            contentDescription = null,
                            tint = colors.textSecondary,
                            modifier = Modifier.size(12.dp)
                        )
                    }
                }
            }

            HorizontalDivider(color = colors.divider, thickness = 1.dp)

            // Virtualized log list
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(colors.bgDeep)
            ) {
                if (filtered.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        VCodeEmptyState(
                            iconRes = EditorUiR.drawable.ic_terminal,
                            title = stringResource(R.string.vcode_console_empty),
                            description = stringResource(R.string.vcode_console_empty_desc)
                        )
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (state.omittedLogCount > 0) {
                            item(key = "omitted_notice") {
                                Text(
                                    text = stringResource(
                                        R.string.vcode_preview_console_omitted,
                                        state.omittedLogCount
                                    ),
                                    style = typography.codeBadge,
                                    color = colors.textHint,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                        items(items = filtered, key = { it.id }) { item ->
                            ConsoleLogRow(
                                item = item,
                                formattedTime = timeFormat.format(Date(item.timestampMs)),
                                onClick = { onCopySingle(item) }
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = colors.divider, thickness = 1.dp)

            // Interactive JS REPL bar (48dp uniform height)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .background(colors.bgSurface)
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = ">",
                    style = typography.codeSmall,
                    color = colors.accentPrimary
                )
                Spacer(modifier = Modifier.width(8.dp))
                Box(modifier = Modifier.weight(1f)) {
                    if (replInput.isEmpty()) {
                        Text(
                            text = stringResource(R.string.vcode_preview_repl_hint),
                            style = typography.codeSmall,
                            color = colors.textHint
                        )
                    }
                    BasicTextField(
                        value = replInput,
                        onValueChange = {
                            replInput = it
                            historyIndex = -1
                        },
                        singleLine = true,
                        textStyle = typography.codeSmall.copy(color = colors.textPrimary),
                        cursorBrush = SolidColor(colors.accentPrimary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = {
                            val trimmed = replInput.trim()
                            if (trimmed.isNotEmpty()) {
                                onSubmitRepl(trimmed)
                                replInput = ""
                                historyIndex = -1
                            }
                        }),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (state.replHistory.isNotEmpty()) {
                    PanelIconButton(
                        iconRes = EditorUiR.drawable.ic_clock_rotate,
                        contentDescription = null,
                        tint = colors.textSecondary,
                        onClick = {
                            val nextIndex = if (historyIndex < 0) {
                                state.replHistory.lastIndex
                            } else {
                                (historyIndex - 1).coerceAtLeast(0)
                            }
                            historyIndex = nextIndex
                            replInput = state.replHistory[nextIndex]
                        }
                    )
                }
                PanelIconButton(
                    iconRes = R.drawable.ic_play,
                    contentDescription = stringResource(R.string.vcode_preview_repl_run),
                    tint = colors.accentPrimary,
                    enabled = replInput.isNotBlank(),
                    onClick = {
                        val trimmed = replInput.trim()
                        if (trimmed.isNotEmpty()) {
                            onSubmitRepl(trimmed)
                            replInput = ""
                            historyIndex = -1
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun ConsoleLogRow(
    item: ConsoleItem,
    formattedTime: String,
    onClick: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    val (label, accent) = when {
        item.isReplInput -> ">" to colors.accentPrimary
        item.isReplResult && item.level != ConsoleLogEntry.Level.ERROR -> "<-" to colors.accentSuccess
        item.level == ConsoleLogEntry.Level.ERROR -> "ERR" to colors.accentError
        item.level == ConsoleLogEntry.Level.WARN -> "WRN" to colors.accentWarning
        item.level == ConsoleLogEntry.Level.INFO -> "INFO" to colors.accentPrimary
        else -> "LOG" to colors.textSecondary
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = colors.bgCard,
        border = BorderStroke(1.dp, colors.divider),
        shadowElevation = 0.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Top
        ) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(16.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(accent)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = label, style = typography.codeBadge, color = accent)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(text = formattedTime, style = typography.codeBadge, color = colors.textHint)
                    if (item.source.isNotEmpty()) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = item.source,
                            style = typography.codeBadge,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = item.message,
                    style = typography.codeSmall,
                    color = if (item.level == ConsoleLogEntry.Level.ERROR) colors.accentError else colors.textPrimary
                )
            }
        }
    }
}

@Composable
private fun CountBadge(text: String, color: androidx.compose.ui.graphics.Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.4f), RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 1.dp)
    ) {
        Text(
            text = text,
            style = VCodeTheme.typography.codeBadge,
            color = color
        )
    }
}

@Composable
private fun PanelIconButton(
    iconRes: Int,
    contentDescription: String?,
    tint: androidx.compose.ui.graphics.Color,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(RoundedCornerShape(8.dp))
            .alpha(if (enabled) 1f else 0.35f)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            painter = painterResource(id = iconRes),
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(16.dp)
        )
    }
}
