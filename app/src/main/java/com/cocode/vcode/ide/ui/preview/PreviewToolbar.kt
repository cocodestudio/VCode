package com.cocode.vcode.ide.ui.preview

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.ui.tour.ComposeTourAnchorRegistry
import com.cocode.vcode.ide.ui.tour.tourAnchor
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import com.cocode.vcode.ide.editor.ui.R as EditorUiR

/**
 * Compact top navigation bar for PreviewActivity with back/forward history controls,
 * dynamic scheme URL pill, reload/stop toggle, overflow menu, and determinate progress bar.
 */
@Composable
fun PreviewToolbar(
    state: PreviewUiState,
    onClose: () -> Unit,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onReload: () -> Unit,
    onHardReload: () -> Unit,
    onStop: () -> Unit,
    onCopyUrl: () -> Unit,
    onToggleDesktopUa: () -> Unit,
    onClearCache: () -> Unit,
    onOpenInBrowser: () -> Unit,
    onShareUrl: () -> Unit,
    tourAnchorRegistry: ComposeTourAnchorRegistry? = null,
    modifier: Modifier = Modifier
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    var menuExpanded by remember { mutableStateOf(false) }

    val schemeKind = remember(state.currentUrl) { classifyUrlScheme(state.currentUrl) }
    val (schemeIcon, schemeTint) = when (schemeKind) {
        UrlSchemeKind.HTTPS -> R.drawable.ic_lock to colors.accentSuccess
        UrlSchemeKind.LOCALHOST -> EditorUiR.drawable.ic_terminal to colors.accentPrimary
        UrlSchemeKind.FILE -> EditorUiR.drawable.ic_code to colors.textSecondary
        UrlSchemeKind.HTTP_EXTERNAL -> EditorUiR.drawable.ic_globe to colors.accentWarning
        UrlSchemeKind.OTHER -> EditorUiR.drawable.ic_globe to colors.textHint
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.bgSurface)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ToolbarIconButton(
                iconRes = R.drawable.ic_arrow_left,
                contentDescription = stringResource(R.string.vcode_preview_close),
                tint = colors.accentPrimary,
                onClick = onClose
            )
            ToolbarIconButton(
                iconRes = EditorUiR.drawable.ic_chevron_left,
                contentDescription = stringResource(R.string.vcode_preview_back),
                tint = colors.textSecondary,
                enabled = state.canGoBack,
                sizeDp = 34,
                onClick = onBack
            )
            ToolbarIconButton(
                iconRes = EditorUiR.drawable.ic_chevron_right,
                contentDescription = stringResource(R.string.vcode_preview_forward),
                tint = colors.textSecondary,
                enabled = state.canGoForward,
                sizeDp = 34,
                onClick = onForward
            )

            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(36.dp)
                    .padding(horizontal = 4.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.bgCard)
                    .border(1.dp, colors.divider, RoundedCornerShape(12.dp))
                    .clickable(role = Role.Button, onClick = onCopyUrl)
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    painter = painterResource(id = schemeIcon),
                    contentDescription = null,
                    tint = schemeTint,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = state.currentUrl.ifBlank { state.pageTitle },
                    style = typography.codeSmall,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }

            if (state.isLoading) {
                ToolbarIconButton(
                    iconRes = EditorUiR.drawable.ic_xmark,
                    contentDescription = stringResource(R.string.vcode_preview_stop),
                    tint = colors.textSecondary,
                    sizeDp = 36,
                    onClick = onStop
                )
            } else {
                ToolbarIconButton(
                    iconRes = R.drawable.ic_arrows_rotate,
                    contentDescription = stringResource(R.string.vcode_preview_reload),
                    tint = colors.textSecondary,
                    sizeDp = 36,
                    onClick = onReload
                )
            }

            Box(
                modifier = if (tourAnchorRegistry != null) {
                    Modifier.tourAnchor(tourAnchorRegistry, "preview_more")
                } else {
                    Modifier
                }
            ) {
                ToolbarIconButton(
                    iconRes = EditorUiR.drawable.ic_ellipsis_vertical,
                    contentDescription = stringResource(R.string.vcode_preview_more_options),
                    tint = colors.textSecondary,
                    sizeDp = 36,
                    onClick = { menuExpanded = true }
                )
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    containerColor = colors.bgElevated,
                    border = BorderStroke(1.dp, colors.divider),
                    shadowElevation = 0.dp
                ) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = stringResource(R.string.vcode_preview_hard_reload),
                                style = typography.rowTitle,
                                color = colors.textPrimary
                            )
                        },
                        leadingIcon = {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_arrows_rotate),
                                contentDescription = null,
                                tint = colors.textSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onHardReload()
                        }
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = stringResource(R.string.vcode_preview_desktop_ua),
                                style = typography.rowTitle,
                                color = colors.textPrimary
                            )
                        },
                        leadingIcon = {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_monitor),
                                contentDescription = null,
                                tint = if (state.isDesktopUa) colors.accentPrimary else colors.textSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        trailingIcon = if (state.isDesktopUa) {
                            {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_check),
                                    contentDescription = null,
                                    tint = colors.accentPrimary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        } else null,
                        onClick = {
                            menuExpanded = false
                            onToggleDesktopUa()
                        }
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = stringResource(R.string.vcode_preview_clear_cache),
                                style = typography.rowTitle,
                                color = colors.textPrimary
                            )
                        },
                        leadingIcon = {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_broom),
                                contentDescription = null,
                                tint = colors.textSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onClearCache()
                        }
                    )
                    HorizontalDivider(color = colors.divider, thickness = 1.dp)
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = stringResource(R.string.vcode_preview_open_browser),
                                style = typography.rowTitle,
                                color = colors.textPrimary
                            )
                        },
                        leadingIcon = {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_arrow_up_right_from_square),
                                contentDescription = null,
                                tint = colors.textSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onOpenInBrowser()
                        }
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = stringResource(R.string.vcode_preview_share_url),
                                style = typography.rowTitle,
                                color = colors.textPrimary
                            )
                        },
                        leadingIcon = {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_share_nodes),
                                contentDescription = null,
                                tint = colors.textSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onShareUrl()
                        }
                    )
                }
            }
        }

        if (state.isLoading && state.loadProgress in 1..99) {
            LinearProgressIndicator(
                progress = { state.loadProgress / 100f },
                color = colors.accentPrimary,
                trackColor = colors.divider,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp)
            )
        } else {
            HorizontalDivider(color = colors.divider, thickness = 1.dp)
        }
    }
}

@Composable
private fun ToolbarIconButton(
    iconRes: Int,
    contentDescription: String,
    tint: androidx.compose.ui.graphics.Color,
    enabled: Boolean = true,
    sizeDp: Int = 40,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(sizeDp.dp)
            .clip(RoundedCornerShape(10.dp))
            .alpha(if (enabled) 1f else 0.35f)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            painter = painterResource(id = iconRes),
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(18.dp)
        )
    }
}
