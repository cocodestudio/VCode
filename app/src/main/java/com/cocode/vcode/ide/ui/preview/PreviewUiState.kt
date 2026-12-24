package com.cocode.vcode.ide.ui.preview

import android.net.Uri
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Emulated screen presets for responsive web previewing.
 */
enum class ViewportPreset(val widthDp: Int, val heightDp: Int, val label: String) {
    FULL(0, 0, "Full"),
    MOBILE(390, 844, "Mobile"),
    TABLET(768, 1024, "Tablet"),
    DESKTOP(1280, 800, "Desktop")
}

/**
 * Log-level filters available in the preview console toolbar.
 */
enum class ConsoleFilter {
    ALL,
    LOG,
    INFO,
    WARN,
    ERROR
}

/**
 * Classification of the active preview URL scheme for address-bar iconography and trust checks.
 */
enum class UrlSchemeKind {
    HTTPS,
    LOCALHOST,
    FILE,
    HTTP_EXTERNAL,
    OTHER
}

/**
 * Pending JavaScript dialog prompt routed from WebChromeClient to Compose UI.
 */
sealed interface PendingJsDialog {
    val message: String

    data class Alert(override val message: String) : PendingJsDialog
    data class Confirm(override val message: String) : PendingJsDialog
    data class Prompt(override val message: String, val defaultValue: String) : PendingJsDialog
}

/**
 * Explicit error states rendered inside the preview viewport instead of a broken WebView page.
 */
sealed interface PreviewErrorState {
    data object None : PreviewErrorState
    data class LoadError(
        val title: String,
        val description: String,
        val failingUrl: String
    ) : PreviewErrorState
    data class SslError(
        val url: String,
        val primaryError: String
    ) : PreviewErrorState
    data class RendererCrashed(val didCrash: Boolean) : PreviewErrorState
}

/**
 * Computed layout and scale values for rendering an emulated viewport inside a container.
 */
data class ViewportMetrics(
    val targetWidthPx: Int,
    val targetHeightPx: Int,
    val scale: Float,
    val isEmulated: Boolean,
    val widthDp: Int,
    val heightDp: Int
)

/**
 * Immutable UI state backing the zero-XML PreviewActivity screen.
 */
data class PreviewUiState(
    val currentUrl: String = "",
    val pageTitle: String = "",
    val isLoading: Boolean = false,
    val loadProgress: Int = 0,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val isDesktopUa: Boolean = false,
    val viewportPreset: ViewportPreset = ViewportPreset.FULL,
    val isLandscape: Boolean = false,
    val isConsoleOpen: Boolean = false,
    val consoleFilter: ConsoleFilter = ConsoleFilter.ALL,
    val consoleSearchQuery: String = "",
    val consoleEntries: List<ConsoleItem> = emptyList(),
    val omittedLogCount: Int = 0,
    val errorCount: Int = 0,
    val warnCount: Int = 0,
    val totalLogCount: Int = 0,
    val replHistory: List<String> = emptyList(),
    val errorState: PreviewErrorState = PreviewErrorState.None,
    val isFullscreenCustomView: Boolean = false,
    val pendingJsDialog: PendingJsDialog? = null
)

/**
 * Computes scale-to-fit dimensions for the requested viewport preset and orientation.
 */
fun computeViewportMetrics(
    preset: ViewportPreset,
    isLandscape: Boolean,
    containerWidthPx: Int,
    containerHeightPx: Int,
    density: Float
): ViewportMetrics {
    if (preset == ViewportPreset.FULL || containerWidthPx <= 0 || containerHeightPx <= 0 || density <= 0f) {
        return ViewportMetrics(
            targetWidthPx = containerWidthPx.coerceAtLeast(0),
            targetHeightPx = containerHeightPx.coerceAtLeast(0),
            scale = 1f,
            isEmulated = false,
            widthDp = if (density > 0f) (containerWidthPx / density).roundToInt() else 0,
            heightDp = if (density > 0f) (containerHeightPx / density).roundToInt() else 0
        )
    }

    val widthDp = if (isLandscape) preset.heightDp else preset.widthDp
    val heightDp = if (isLandscape) preset.widthDp else preset.heightDp
    val targetWidthPx = (widthDp * density).roundToInt().coerceAtLeast(1)
    val targetHeightPx = (heightDp * density).roundToInt().coerceAtLeast(1)

    val scaleX = containerWidthPx.toFloat() / targetWidthPx.toFloat()
    val scaleY = containerHeightPx.toFloat() / targetHeightPx.toFloat()
    val scale = min(1f, min(scaleX, scaleY))

    return ViewportMetrics(
        targetWidthPx = targetWidthPx,
        targetHeightPx = targetHeightPx,
        scale = scale,
        isEmulated = true,
        widthDp = widthDp,
        heightDp = heightDp
    )
}

/**
 * Classifies a URL for address-bar scheme iconography. Uses java.net.URI so it stays JVM-testable.
 */
fun classifyUrlScheme(url: String?): UrlSchemeKind {
    if (url.isNullOrBlank()) return UrlSchemeKind.OTHER
    val trimmed = url.trim()
    val lower = trimmed.lowercase(Locale.ROOT)
    if (lower.startsWith("file://")) return UrlSchemeKind.FILE
    val parsed = runCatching { URI(trimmed) }.getOrNull() ?: return UrlSchemeKind.OTHER
    val scheme = parsed.scheme?.lowercase(Locale.ROOT) ?: return UrlSchemeKind.OTHER
    val host = parsed.host?.lowercase(Locale.ROOT).orEmpty()
    return when {
        host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "[::1]" ->
            UrlSchemeKind.LOCALHOST
        scheme == "https" -> UrlSchemeKind.HTTPS
        scheme == "http" -> UrlSchemeKind.HTTP_EXTERNAL
        scheme == "file" -> UrlSchemeKind.FILE
        else -> UrlSchemeKind.OTHER
    }
}

/**
 * Returns true only for VCode-owned local/preview origins that may access VCodeConsoleBridge.
 * Arbitrary external http/https sites are always rejected.
 */
fun isTrustedPreviewOrigin(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val trimmed = url.trim()
    val lower = trimmed.lowercase(Locale.ROOT)
    if (lower == "about:blank") return true
    if (lower.startsWith("file://")) return true
    val parsed = runCatching { URI(trimmed) }.getOrNull() ?: return false
    val scheme = parsed.scheme?.lowercase(Locale.ROOT) ?: return false
    if (scheme != "http" && scheme != "https") return false
    val host = parsed.host?.lowercase(Locale.ROOT) ?: return false
    return host == "localhost" ||
        host == "127.0.0.1" ||
        host == "::1" ||
        host == "[::1]" ||
        host == "appassets.androidplatform.net"
}

/**
 * Decodes a `file://` URL into a filesystem path, preserving spaces (`%20`) and ignoring
 * query/fragment suffixes that previously broke naive string replacement.
 */
fun resolveLocalFilePath(url: String?): String? {
    if (url.isNullOrBlank()) return null
    val trimmed = url.trim()
    if (!trimmed.lowercase(Locale.ROOT).startsWith("file://")) return null
    val androidPath = runCatching { Uri.parse(trimmed)?.path }.getOrNull()
    if (!androidPath.isNullOrEmpty()) return androidPath
    // Pure-JVM fallback for unit tests where android.net.Uri is not shadowed.
    val withoutScheme = trimmed.substring("file://".length)
    val stripped = withoutScheme.substringBefore('#').substringBefore('?')
    return runCatching {
        URLDecoder.decode(stripped, StandardCharsets.UTF_8.name())
    }.getOrDefault(stripped)
}
