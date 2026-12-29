package com.cocode.vcode.ide.ui.preview

import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.ui.settings.components.VCodeOutlinedButton
import com.cocode.vcode.ide.ui.tour.ComposeTourAnchorRegistry
import com.cocode.vcode.ide.ui.tour.tourAnchor
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import kotlin.math.roundToInt
import com.cocode.vcode.ide.editor.ui.R as EditorUiR

/**
 * Responsive WebView viewport host with scale-to-fit emulation frame, floating preset bar,
 * circular console toggle FAB with live error/warning badge, and stacked error/crash overlay.
 */
@Composable
fun PreviewViewportFrame(
    state: PreviewUiState,
    webViewProvider: () -> WebView,
    onSelectViewport: (ViewportPreset) -> Unit,
    onToggleOrientation: () -> Unit,
    onToggleConsole: () -> Unit,
    onRetry: () -> Unit,
    onRecreateAfterCrash: () -> Unit,
    tourAnchorRegistry: ComposeTourAnchorRegistry? = null,
    modifier: Modifier = Modifier
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val density = LocalDensity.current

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bgDeep),
        contentAlignment = Alignment.Center
    ) {
        val containerWidthPx = with(density) { maxWidth.toPx().roundToInt() }
        val containerHeightPx = with(density) { maxHeight.toPx().roundToInt() }
        val metrics = remember(
            state.viewportPreset,
            state.isLandscape,
            containerWidthPx,
            containerHeightPx,
            density.density
        ) {
            computeViewportMetrics(
                preset = state.viewportPreset,
                isLandscape = state.isLandscape,
                containerWidthPx = containerWidthPx,
                containerHeightPx = containerHeightPx,
                density = density.density
            )
        }

        val showError = state.errorState != PreviewErrorState.None

        if (state.errorState !is PreviewErrorState.RendererCrashed) {
            val frameModifier = if (metrics.isEmulated) {
                val targetW = with(density) { metrics.targetWidthPx.toDp() }
                val targetH = with(density) { metrics.targetHeightPx.toDp() }
                Modifier
                    .size(width = targetW, height = targetH)
                    .graphicsLayer {
                        scaleX = metrics.scale
                        scaleY = metrics.scale
                        transformOrigin = TransformOrigin(0.5f, 0.5f)
                    }
                    .border(1.dp, colors.outlineVariant)
            } else {
                Modifier.fillMaxSize()
            }

            Box(
                modifier = frameModifier,
                contentAlignment = Alignment.Center
            ) {
                AndroidView(
                    factory = {
                        webViewProvider().also { view ->
                            // Safely detach before reparenting so recomposition never reloads the page.
                            (view.parent as? ViewGroup)?.removeView(view)
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        // Dimension badge & rotate button for emulated viewports
        if (metrics.isEmulated && !showError) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = colors.bgSurface,
                border = BorderStroke(1.dp, colors.divider),
                shadowElevation = 0.dp,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 10.dp)
            ) {
                Row(
                    modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val zoomPct = (metrics.scale * 100f).roundToInt()
                    Text(
                        text = "${metrics.widthDp} × ${metrics.heightDp} • $zoomPct%",
                        style = typography.codeBadge,
                        color = colors.textSecondary
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button, onClick = onToggleOrientation),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_rotate_right),
                            contentDescription = stringResource(R.string.vcode_preview_rotate_viewport),
                            tint = colors.accentPrimary,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }
        }

        // Error / SSL / Renderer crash overlay stacked directly inside the same Box (fixes L-8).
        if (showError) {
            PreviewErrorOverlay(
                errorState = state.errorState,
                onRetry = onRetry,
                onRecreateAfterCrash = onRecreateAfterCrash,
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.bgSurface)
            )
        }

        // Floating viewport preset pill bar
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = colors.bgSurface,
            border = BorderStroke(1.dp, colors.divider),
            shadowElevation = 0.dp,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 16.dp)
                .then(
                    if (tourAnchorRegistry != null) {
                        Modifier.tourAnchor(tourAnchorRegistry, "preview_viewport")
                    } else {
                        Modifier
                    }
                )
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ViewportPresetButton(
                    label = stringResource(R.string.vcode_preview_vp_full),
                    iconRes = null,
                    selected = state.viewportPreset == ViewportPreset.FULL,
                    onClick = { onSelectViewport(ViewportPreset.FULL) }
                )
                ViewportPresetButton(
                    label = stringResource(R.string.vcode_preview_vp_mobile),
                    iconRes = R.drawable.ic_mobile,
                    selected = state.viewportPreset == ViewportPreset.MOBILE,
                    onClick = { onSelectViewport(ViewportPreset.MOBILE) }
                )
                ViewportPresetButton(
                    label = stringResource(R.string.vcode_preview_vp_tablet),
                    iconRes = R.drawable.ic_tablet_screen,
                    selected = state.viewportPreset == ViewportPreset.TABLET,
                    onClick = { onSelectViewport(ViewportPreset.TABLET) }
                )
                ViewportPresetButton(
                    label = stringResource(R.string.vcode_preview_vp_desktop),
                    iconRes = R.drawable.ic_monitor,
                    selected = state.viewportPreset == ViewportPreset.DESKTOP,
                    onClick = { onSelectViewport(ViewportPreset.DESKTOP) }
                )
            }
        }

        // Circular console toggle FAB with live error / warning badge
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 16.dp, bottom = 16.dp)
        ) {
            val fabBg = if (state.isConsoleOpen) colors.accentPrimary else colors.bgElevated
            val fabBorder = if (state.isConsoleOpen) colors.accentPrimary else colors.outlineVariant
            val fabTint = if (state.isConsoleOpen) colors.onPrimary else colors.textPrimary

            Box(
                modifier = Modifier
                    .size(50.dp)
                    .then(
                        if (tourAnchorRegistry != null) {
                            Modifier.tourAnchor(tourAnchorRegistry, "preview_console")
                        } else {
                            Modifier
                        }
                    )
                    .clip(CircleShape)
                    .background(fabBg)
                    .border(1.dp, fabBorder, CircleShape)
                    .clickable(role = Role.Button, onClick = onToggleConsole),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(id = EditorUiR.drawable.ic_terminal),
                    contentDescription = stringResource(R.string.vcode_preview_toggle_console),
                    tint = fabTint,
                    modifier = Modifier.size(20.dp)
                )
            }

            val badgeCount = if (state.errorCount > 0) state.errorCount else state.warnCount
            if (badgeCount > 0 && !state.isConsoleOpen) {
                val badgeColor = if (state.errorCount > 0) colors.accentError else colors.accentWarning
                val badgeTextColor = if (state.errorCount > 0) colors.onError else colors.bgSurface
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .clip(CircleShape)
                        .background(badgeColor)
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (badgeCount > 99) "99+" else badgeCount.toString(),
                        style = typography.badge,
                        color = badgeTextColor
                    )
                }
            }
        }
    }
}

@Composable
private fun ViewportPresetButton(
    label: String,
    iconRes: Int?,
    selected: Boolean,
    onClick: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val bg = if (selected) colors.primaryContainer else colors.bgSurface
    val fg = if (selected) colors.accentPrimary else colors.textSecondary

    Box(
        modifier = Modifier
            .height(36.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = if (iconRes == null) 12.dp else 10.dp),
        contentAlignment = Alignment.Center
    ) {
        if (iconRes != null) {
            Icon(
                painter = painterResource(id = iconRes),
                contentDescription = label,
                tint = fg,
                modifier = Modifier.size(16.dp)
            )
        } else {
            Text(
                text = label,
                style = typography.badge,
                color = fg
            )
        }
    }
}

@Composable
private fun PreviewErrorOverlay(
    errorState: PreviewErrorState,
    onRetry: () -> Unit,
    onRecreateAfterCrash: () -> Unit,
    tourAnchorRegistry: ComposeTourAnchorRegistry? = null,
    modifier: Modifier = Modifier
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    val (title, description, ctaLabel, onAction) = when (errorState) {
        is PreviewErrorState.LoadError -> Quadruple(
            stringResource(R.string.vcode_page_could_not_load),
            listOf(errorState.description, errorState.failingUrl).filter { it.isNotBlank() }.joinToString("\n"),
            stringResource(R.string.vcode_try_again_btn),
            onRetry
        )
        is PreviewErrorState.SslError -> Quadruple(
            stringResource(R.string.vcode_preview_ssl_error_title),
            listOf(errorState.primaryError, errorState.url).filter { it.isNotBlank() }.joinToString("\n"),
            stringResource(R.string.vcode_try_again_btn),
            onRetry
        )
        is PreviewErrorState.RendererCrashed -> Quadruple(
            stringResource(R.string.vcode_preview_renderer_crashed_title),
            stringResource(R.string.vcode_preview_renderer_crashed_desc),
            stringResource(R.string.vcode_preview_reload_preview),
            onRecreateAfterCrash
        )
        PreviewErrorState.None -> return
    }

    Column(
        modifier = modifier.padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            painter = painterResource(id = EditorUiR.drawable.ic_triangle_exclamation),
            contentDescription = null,
            tint = colors.accentError,
            modifier = Modifier.size(52.dp)
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = title,
            style = typography.dialogTitle,
            color = colors.textPrimary,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = description,
            style = typography.emptyDescription,
            color = colors.textSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(20.dp))
        VCodeOutlinedButton(
            text = ctaLabel,
            onClick = onAction
        )
    }
}

private data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
