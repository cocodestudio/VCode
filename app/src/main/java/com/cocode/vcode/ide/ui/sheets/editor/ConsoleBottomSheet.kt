package com.cocode.vcode.ide.ui.sheets.editor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.rememberNestedScrollInteropConnection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.core.console.ConsoleLogEntry
import com.cocode.vcode.ide.core.console.LiveConsoleManager
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.ui.settings.components.VCodeEmptyState
import com.cocode.vcode.ide.ui.sheets.BaseBottomSheetDialogFragment
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import com.google.android.material.bottomsheet.BottomSheetDialog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Bottom sheet displaying live console logs and errors from web previews and scripts.
 */
class ConsoleBottomSheet : BaseBottomSheetDialogFragment() {

    private val logsState = mutableStateOf<List<ConsoleLogEntry>>(emptyList())

    override fun onStart() {
        super.onStart()
        val bottomSheetDialog = dialog as? BottomSheetDialog ?: return
        val bottomSheet = bottomSheetDialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
        bottomSheet?.setBackgroundColor(Color.TRANSPARENT)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        LiveConsoleManager.getInstance().logs.observe(viewLifecycleOwner) { entries ->
            logsState.value = entries.orEmpty()
        }

        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VCodeTheme {
                    ConsoleSheetContent(
                        allLogs = logsState.value,
                        onClearLogs = { LiveConsoleManager.getInstance().clearLogs() }
                    )
                }
            }
        }
    }
}

private enum class ConsoleFilter(val labelRes: Int) {
    ALL(R.string.vcode_filter_all),
    LOG(R.string.vcode_filter_log),
    INFO(R.string.vcode_filter_info),
    WARN(R.string.vcode_filter_warn),
    ERROR(R.string.vcode_filter_error)
}

@Composable
private fun ConsoleSheetContent(
    allLogs: List<ConsoleLogEntry>,
    onClearLogs: () -> Unit
) {
    val context = LocalContext.current
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    var filterName by rememberSaveable { mutableStateOf(ConsoleFilter.ALL.name) }
    val activeFilter = remember(filterName) {
        ConsoleFilter.entries.firstOrNull { it.name == filterName } ?: ConsoleFilter.ALL
    }

    val filteredLogs = remember(allLogs, activeFilter) {
        when (activeFilter) {
            ConsoleFilter.ALL -> allLogs
            ConsoleFilter.LOG -> allLogs.filter { it.level == ConsoleLogEntry.Level.LOG }
            ConsoleFilter.INFO -> allLogs.filter { it.level == ConsoleLogEntry.Level.INFO }
            ConsoleFilter.WARN -> allLogs.filter { it.level == ConsoleLogEntry.Level.WARN }
            ConsoleFilter.ERROR -> allLogs.filter { it.level == ConsoleLogEntry.Level.ERROR }
        }
    }

    val listState = rememberLazyListState()
    val dateFormat = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

    LaunchedEffect(filteredLogs.size) {
        if (filteredLogs.isNotEmpty()) {
            listState.scrollToItem(filteredLogs.lastIndex)
        }
    }

    val nestedScrollInterop = rememberNestedScrollInteropConnection()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .nestedScroll(nestedScrollInterop)
            .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
            .background(colors.bgSurface)
            .padding(horizontal = 20.dp)
            .padding(bottom = 20.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 22.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 36.dp, height = 4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(colors.outlineVariant)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    painter = painterResource(id = EditorUiR.drawable.ic_terminal),
                    contentDescription = null,
                    tint = colors.textPrimary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = stringResource(R.string.vcode_web_console),
                    style = typography.dialogTitle,
                    color = colors.textPrimary
                )
                Spacer(modifier = Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(colors.bgCard)
                        .border(1.dp, colors.divider, RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = filteredLogs.size.toString(),
                        style = typography.codeBadge,
                        color = colors.textSecondary
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .alpha(if (allLogs.isNotEmpty()) 1f else 0.4f)
                        .clickable(
                            enabled = allLogs.isNotEmpty(),
                            role = Role.Button,
                            onClick = onClearLogs
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_trash),
                        contentDescription = stringResource(R.string.vcode_console_clear),
                        tint = colors.textSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // 5-segment pill filter track
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(colors.bgCard)
                .border(1.dp, colors.divider, RoundedCornerShape(10.dp))
                .padding(3.dp)
        ) {
            ConsoleFilter.entries.forEach { filter ->
                val isSelected = filter == activeFilter
                val activeBg = when {
                    !isSelected -> ComposeColor.Transparent
                    filter == ConsoleFilter.WARN -> colors.accentWarning.copy(alpha = 0.16f)
                    filter == ConsoleFilter.ERROR -> colors.accentError.copy(alpha = 0.16f)
                    else -> colors.primaryContainer
                }
                val activeTextColor = when {
                    !isSelected -> colors.textSecondary
                    filter == ConsoleFilter.WARN -> colors.accentWarning
                    filter == ConsoleFilter.ERROR -> colors.accentError
                    else -> colors.accentPrimary
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(30.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(activeBg)
                        .clickable(role = Role.Tab) { filterName = filter.name },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(filter.labelRes),
                        style = typography.textButton,
                        color = activeTextColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (filteredLogs.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(240.dp),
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
                    .fillMaxWidth()
                    .heightIn(min = 240.dp, max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filteredLogs) { entry ->
                    val (levelLabel, accentColor) = when (entry.level) {
                        ConsoleLogEntry.Level.ERROR -> "ERR" to colors.accentError
                        ConsoleLogEntry.Level.WARN -> "WRN" to colors.accentWarning
                        ConsoleLogEntry.Level.INFO -> "INFO" to colors.accentPrimary
                        ConsoleLogEntry.Level.LOG -> "LOG" to colors.textSecondary
                    }
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.bgCard,
                        border = BorderStroke(1.dp, colors.divider),
                        shadowElevation = 0.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(role = Role.Button) {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                if (cm != null) {
                                    cm.setPrimaryClip(ClipData.newPlainText("Console Log", entry.message))
                                    Toast.makeText(context, R.string.vcode_copied, Toast.LENGTH_SHORT).show()
                                }
                            }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .height(18.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(accentColor)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = levelLabel,
                                        style = typography.codeBadge,
                                        color = accentColor
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = dateFormat.format(Date(entry.timestamp)),
                                        style = typography.codeBadge,
                                        color = colors.textHint
                                    )
                                    if (entry.source.isNotEmpty()) {
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = entry.source,
                                            style = typography.codeBadge,
                                            color = colors.textSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = entry.message,
                                    style = typography.codeSmall,
                                    color = colors.textPrimary
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
