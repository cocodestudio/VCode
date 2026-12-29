package com.cocode.vcode.ide.ui.preview

import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebStorage
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.core.view.OneShotPreDrawListener
import com.cocode.focora.FocoraShape
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.core.console.ConsoleLogEntry
import com.cocode.vcode.ide.core.console.LiveConsoleManager
import com.cocode.vcode.ide.data.repository.FileRepository
import com.cocode.vcode.ide.ui.base.BaseActivity
import com.cocode.vcode.ide.ui.tour.ComposeTourAnchorRegistry
import com.cocode.vcode.ide.ui.tour.TourCoordinator
import com.cocode.vcode.ide.ui.tour.TourKeys
import com.cocode.vcode.ide.ui.tour.TourStepSpec
import com.cocode.vcode.ide.ui.tour.TourTarget
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Zero-XML Kotlin Compose shell for VCode's in-app live web preview, backed by a single
 * Activity-owned WebView managed through [PreviewWebViewController].
 */
class PreviewActivity : BaseActivity() {

    companion object {
        const val EXTRA_URL = "extra_preview_url"
        const val EXTRA_PROJECT_PATH = "extra_preview_project_path"

        private const val FALLBACK_URL = "file:///android_asset/sample_error.html"
        private const val STATE_URL = "state_preview_url"
        private const val STATE_VIEWPORT = "state_preview_viewport"
        private const val STATE_LANDSCAPE = "state_preview_landscape"
        private const val STATE_CONSOLE_OPEN = "state_preview_console_open"
        private const val STATE_DESKTOP_UA = "state_preview_desktop_ua"
        private const val MAX_REPL_HISTORY = 30
    }

    private val consoleBuffer = ConsoleLogBuffer()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val flushScheduled = AtomicBoolean(false)
    private val flushLogsRunnable = Runnable { flushConsoleLogs() }

    private var projectPath: String? = null
    private var initialUrl: String = FALLBACK_URL
    private var isActivityDestroyed = false

    private lateinit var controller: PreviewWebViewController
    private var ownedWebView: WebView? = null

    private var uiState by mutableStateOf(PreviewUiState())
    private var isConsoleTall by mutableStateOf(false)

    private var pendingDialogConfirm: ((String?) -> Unit)? = null
    private var pendingDialogCancel: (() -> Unit)? = null
    private var pendingPermissionAllow: (() -> Unit)? = null
    private var pendingPermissionDeny: (() -> Unit)? = null
    private var pendingPermissionDescription by mutableStateOf<String?>(null)

    private var fullscreenCustomView by mutableStateOf<View?>(null)
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private var pendingFileCallback: ValueCallback<Array<Uri>>? = null

    private val tourAnchorRegistry = ComposeTourAnchorRegistry()
    private lateinit var tourCoordinator: TourCoordinator
    private var previewTourTriggered = false
    private var pendingPreviewTourRunnable: Runnable? = null

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = pendingFileCallback
        pendingFileCallback = null
        if (callback == null) return@registerForActivityResult
        val uris = WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
        callback.onReceiveValue(uris)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        tourCoordinator = TourCoordinator(this)

        projectPath = intent.getStringExtra(EXTRA_PROJECT_PATH)
        initialUrl = savedInstanceState?.getString(STATE_URL)
            ?: intent.getStringExtra(EXTRA_URL)
            ?: FALLBACK_URL

        val restoredViewport = savedInstanceState?.getString(STATE_VIEWPORT)
            ?.let { name -> ViewportPreset.entries.firstOrNull { it.name == name } }
            ?: ViewportPreset.FULL

        uiState = PreviewUiState(
            currentUrl = initialUrl,
            viewportPreset = restoredViewport,
            isLandscape = savedInstanceState?.getBoolean(STATE_LANDSCAPE, false) ?: false,
            isConsoleOpen = savedInstanceState?.getBoolean(STATE_CONSOLE_OPEN, false) ?: false,
            isDesktopUa = savedInstanceState?.getBoolean(STATE_DESKTOP_UA, false) ?: false
        )

        val rootFile = projectPath?.let { File(it) }
        controller = PreviewWebViewController(rootFile, createWebViewCallbacks())
        if (uiState.isDesktopUa) {
            controller.setDesktopUserAgent(true)
        }
        val webView = createAndAttachWebView(initialUrl)

        observeHotReload()
        registerBackNavigation()

        setContent {
            VCodeTheme {
                PreviewScreen(
                    state = uiState,
                    isConsoleTall = isConsoleTall,
                    fullscreenView = fullscreenCustomView,
                    permissionDescription = pendingPermissionDescription,
                    webViewProvider = { ensureWebView(uiState.currentUrl) },
                    onClose = { finish() },
                    onBack = { controller.goBack() },
                    onForward = { controller.goForward() },
                    onReload = {
                        uiState = uiState.copy(errorState = PreviewErrorState.None)
                        controller.reload(hard = false)
                    },
                    onHardReload = {
                        uiState = uiState.copy(errorState = PreviewErrorState.None)
                        controller.reload(hard = true)
                    },
                    onStop = { controller.stopLoading() },
                    onCopyUrl = { copyText(uiState.currentUrl, R.string.vcode_preview_url_copied) },
                    onToggleDesktopUa = {
                        val next = !uiState.isDesktopUa
                        uiState = uiState.copy(isDesktopUa = next)
                        controller.setDesktopUserAgent(next)
                        controller.reload(hard = false)
                    },
                    onClearCache = {
                        controller.clearCacheAndStorage()
                        WebStorage.getInstance().deleteAllData()
                        Toast.makeText(this, R.string.vcode_preview_cache_cleared, Toast.LENGTH_SHORT).show()
                    },
                    onOpenInBrowser = { openUrlExternally(uiState.currentUrl) },
                    onShareUrl = { shareUrl(uiState.currentUrl) },
                    onSelectViewport = { preset ->
                        uiState = uiState.copy(viewportPreset = preset)
                        controller.evaluateJavascript(PreviewBridgeScripts.buildResizeDispatchScript())
                    },
                    onToggleOrientation = {
                        uiState = uiState.copy(isLandscape = !uiState.isLandscape)
                        controller.evaluateJavascript(PreviewBridgeScripts.buildResizeDispatchScript())
                    },
                    onToggleConsole = {
                        uiState = uiState.copy(isConsoleOpen = !uiState.isConsoleOpen)
                    },
                    onToggleConsoleExpand = { isConsoleTall = !isConsoleTall },
                    onFilterChange = { filter -> uiState = uiState.copy(consoleFilter = filter) },
                    onSearchQueryChange = { query -> uiState = uiState.copy(consoleSearchQuery = query) },
                    onCopySingleLog = { item -> copyText(item.message, R.string.vcode_copied) },
                    onCopyAllLogs = {
                        val text = ConsoleLogBuffer.filter(
                            uiState.consoleEntries,
                            uiState.consoleFilter,
                            uiState.consoleSearchQuery
                        ).joinToString("\n") { "[${it.level}] ${it.message}" }
                        copyText(text, R.string.vcode_copied)
                    },
                    onClearLogs = {
                        consoleBuffer.clear()
                        LiveConsoleManager.getInstance().clearLogs()
                        uiState = uiState.copy(
                            consoleEntries = emptyList(),
                            omittedLogCount = 0,
                            errorCount = 0,
                            warnCount = 0,
                            totalLogCount = 0
                        )
                    },
                    onSubmitRepl = { expression -> evaluateRepl(expression) },
                    onRetry = {
                        val targetUrl = uiState.currentUrl.ifBlank { initialUrl }
                        uiState = uiState.copy(errorState = PreviewErrorState.None)
                        controller.loadUrl(targetUrl)
                    },
                    onRecreateAfterCrash = { recreateWebViewAfterCrash() },
                    onConfirmJsDialog = { input ->
                        val confirm = pendingDialogConfirm
                        clearPendingJsDialog()
                        confirm?.invoke(input)
                    },
                    onCancelJsDialog = {
                        val cancel = pendingDialogCancel
                        clearPendingJsDialog()
                        cancel?.invoke()
                    },
                    onAllowPermission = {
                        val allow = pendingPermissionAllow
                        clearPendingPermission()
                        allow?.invoke()
                    },
                    onDenyPermission = {
                        val deny = pendingPermissionDeny
                        clearPendingPermission()
                        deny?.invoke()
                    },
                    tourAnchorRegistry = tourAnchorRegistry
                )
            }
        }

        controller.loadUrl(initialUrl)
        ownedWebView = webView
        schedulePreviewTour()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (::tourCoordinator.isInitialized && tourCoordinator.isShowing()) {
            if (super.dispatchKeyEvent(event)) {
                return true
            }
            if (tourCoordinator.handleKeyEvent(event)) {
                return true
            }
            return event.keyCode == KeyEvent.KEYCODE_ESCAPE && event.action == KeyEvent.ACTION_DOWN
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        cancelPendingPreviewTour()
        if (::tourCoordinator.isInitialized) {
            tourCoordinator.dismissActiveTour()
        }
    }

    private fun schedulePreviewTour() {
        val decorView = window?.decorView ?: return
        OneShotPreDrawListener.add(decorView) {
            if (previewTourTriggered || isFinishing || isDestroyed) {
                return@add
            }
            cancelPendingPreviewTour()
            val runnable = Runnable {
                pendingPreviewTourRunnable = null
                if (previewTourTriggered || isFinishing || isDestroyed) {
                    return@Runnable
                }
                if (!::tourCoordinator.isInitialized || tourCoordinator.isShowing()) {
                    return@Runnable
                }
                if (fullscreenCustomView != null
                    || uiState.pendingJsDialog != null
                    || pendingPermissionDescription != null
                    || uiState.isConsoleOpen
                ) {
                    return@Runnable
                }
                val steps = listOf(
                    TourStepSpec(
                        target = TourTarget.WindowRectTarget { tourAnchorRegistry.getWindowBounds("preview_viewport") },
                        title = getString(R.string.vcode_tour_preview_viewport_title),
                        description = getString(R.string.vcode_tour_preview_viewport_desc),
                        shape = FocoraShape.PILL
                    ),
                    TourStepSpec(
                        target = TourTarget.WindowRectTarget { tourAnchorRegistry.getWindowBounds("preview_console") },
                        title = getString(R.string.vcode_tour_preview_console_title),
                        description = getString(R.string.vcode_tour_preview_console_desc),
                        shape = FocoraShape.CIRCLE
                    ),
                    TourStepSpec(
                        target = TourTarget.WindowRectTarget { tourAnchorRegistry.getWindowBounds("preview_more") },
                        title = getString(R.string.vcode_tour_preview_more_title),
                        description = getString(R.string.vcode_tour_preview_more_desc),
                        shape = FocoraShape.CIRCLE
                    )
                )
                val started = tourCoordinator.tryStartTour(
                    tourKey = TourKeys.PREVIEW,
                    steps = steps,
                    showNewStepsOnly = true,
                    allowWhenImeVisible = false
                )
                if (started) {
                    previewTourTriggered = true
                }
            }
            pendingPreviewTourRunnable = runnable
            mainHandler.postDelayed(runnable, 250L)
        }
    }

    private fun cancelPendingPreviewTour() {
        pendingPreviewTourRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingPreviewTourRunnable = null
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_URL, uiState.currentUrl)
        outState.putString(STATE_VIEWPORT, uiState.viewportPreset.name)
        outState.putBoolean(STATE_LANDSCAPE, uiState.isLandscape)
        outState.putBoolean(STATE_CONSOLE_OPEN, uiState.isConsoleOpen)
        outState.putBoolean(STATE_DESKTOP_UA, uiState.isDesktopUa)
    }

    override fun onPause() {
        super.onPause()
        controller.onPause()
    }

    override fun onResume() {
        super.onResume()
        controller.onResume()
    }

    override fun onDestroy() {
        isActivityDestroyed = true
        cancelPendingPreviewTour()
        if (::tourCoordinator.isInitialized) {
            tourCoordinator.dismissActiveTour()
        }
        tourAnchorRegistry.clear()
        mainHandler.removeCallbacks(flushLogsRunnable)
        flushScheduled.set(false)
        clearPendingJsDialog(cancel = true)
        clearPendingPermission(deny = true)
        pendingFileCallback?.onReceiveValue(null)
        pendingFileCallback = null
        exitFullscreenCustomView()
        controller.destroy()
        ownedWebView = null
        super.onDestroy()
    }

    private fun createAndAttachWebView(url: String): WebView {
        val view = WebView(this)
        ownedWebView = view
        controller.attach(view, url)
        return view
    }

    private fun ensureWebView(url: String): WebView {
        val existing = ownedWebView
        if (existing != null && controller.getWebView() === existing) {
            return existing
        }
        return createAndAttachWebView(url)
    }

    private fun recreateWebViewAfterCrash() {
        val targetUrl = uiState.currentUrl.ifBlank { initialUrl }
        val fresh = createAndAttachWebView(targetUrl)
        ownedWebView = fresh
        uiState = uiState.copy(errorState = PreviewErrorState.None)
        controller.loadUrl(targetUrl)
    }

    private fun registerBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    fullscreenCustomView != null -> exitFullscreenCustomView()
                    uiState.pendingJsDialog != null -> {
                        val cancel = pendingDialogCancel
                        clearPendingJsDialog()
                        cancel?.invoke()
                    }
                    uiState.isConsoleOpen -> uiState = uiState.copy(isConsoleOpen = false)
                    controller.goBack() -> Unit
                    else -> finish()
                }
            }
        })
    }

    private fun observeHotReload() {
        FileRepository.getFileSavedEvent().observe(this) { file ->
            if (file == null || isActivityDestroyed) return@observe
            val rootPath = projectPath
            if (rootPath != null) {
                val insideProject = runCatching {
                    file.canonicalPath.startsWith(File(rootPath).canonicalPath)
                }.getOrDefault(false)
                if (!insideProject) return@observe
            }
            val name = file.name
            if (name.endsWith(".css", ignoreCase = true)) {
                controller.evaluateJavascript(PreviewBridgeScripts.buildCssHotSwapScript(name))
            } else if (name.endsWith(".html", ignoreCase = true) ||
                name.endsWith(".js", ignoreCase = true) ||
                name.endsWith(".ts", ignoreCase = true)
            ) {
                controller.reload(hard = false)
            }
        }
    }

    private fun createWebViewCallbacks(): PreviewWebViewCallbacks = object : PreviewWebViewCallbacks {
        override fun onPageStarted(url: String, canGoBack: Boolean, canGoForward: Boolean) {
            if (isActivityDestroyed) return
            uiState = uiState.copy(
                currentUrl = url.ifBlank { uiState.currentUrl },
                isLoading = true,
                loadProgress = 0,
                canGoBack = canGoBack,
                canGoForward = canGoForward,
                errorState = PreviewErrorState.None
            )
        }

        override fun onPageFinished(url: String, title: String, canGoBack: Boolean, canGoForward: Boolean) {
            if (isActivityDestroyed) return
            uiState = uiState.copy(
                currentUrl = url.ifBlank { uiState.currentUrl },
                pageTitle = title,
                isLoading = false,
                loadProgress = 100,
                canGoBack = canGoBack,
                canGoForward = canGoForward
            )
        }

        override fun onHistoryUpdated(url: String, canGoBack: Boolean, canGoForward: Boolean) {
            if (isActivityDestroyed) return
            uiState = uiState.copy(
                currentUrl = url.ifBlank { uiState.currentUrl },
                canGoBack = canGoBack,
                canGoForward = canGoForward
            )
        }

        override fun onProgressChanged(progress: Int) {
            if (isActivityDestroyed) return
            uiState = uiState.copy(
                isLoading = progress in 0..99,
                loadProgress = progress
            )
        }

        override fun onConsoleEntry(entry: ConsoleLogEntry) {
            enqueueConsoleLog(
                level = entry.level,
                message = entry.message,
                timestampMs = entry.timestamp,
                source = entry.source
            )
        }

        override fun onLoadError(title: String, description: String, failingUrl: String) {
            if (isActivityDestroyed) return
            uiState = uiState.copy(
                isLoading = false,
                errorState = PreviewErrorState.LoadError(title, description, failingUrl)
            )
        }

        override fun onSslError(url: String, primaryError: String) {
            if (isActivityDestroyed) return
            uiState = uiState.copy(
                isLoading = false,
                errorState = PreviewErrorState.SslError(url, primaryError)
            )
        }

        override fun onRendererCrashed(didCrash: Boolean) {
            if (isActivityDestroyed) return
            ownedWebView = null
            uiState = uiState.copy(
                isLoading = false,
                errorState = PreviewErrorState.RendererCrashed(didCrash)
            )
        }

        override fun onOpenExternalUrl(url: String) {
            openUrlExternally(url)
        }

        override fun onDownloadRequested(
            url: String,
            userAgent: String,
            contentDisposition: String,
            mimeType: String,
            contentLength: Long
        ) {
            handleDownload(url, userAgent, contentDisposition, mimeType)
        }

        override fun onJsDialog(
            dialog: PendingJsDialog,
            onConfirm: (String?) -> Unit,
            onCancel: () -> Unit
        ) {
            if (isActivityDestroyed) {
                onCancel()
                return
            }
            pendingDialogConfirm = onConfirm
            pendingDialogCancel = onCancel
            uiState = uiState.copy(pendingJsDialog = dialog)
        }

        override fun onShowFileChooser(
            filePathCallback: ValueCallback<Array<Uri>>,
            params: WebChromeClient.FileChooserParams
        ): Boolean {
            return runCatching {
                pendingFileCallback?.onReceiveValue(null)
                pendingFileCallback = filePathCallback
                fileChooserLauncher.launch(params.createIntent())
                true
            }.getOrElse {
                pendingFileCallback = null
                false
            }
        }

        override fun onShowCustomView(view: View, callback: WebChromeClient.CustomViewCallback) {
            fullscreenCustomView = view
            fullscreenCallback = callback
            uiState = uiState.copy(isFullscreenCustomView = true)
        }

        override fun onHideCustomView() {
            exitFullscreenCustomView()
        }

        override fun onPermissionRequested(request: PermissionRequest) {
            if (isActivityDestroyed) {
                request.deny()
                return
            }
            val desc = request.resources.joinToString(", ")
            pendingPermissionAllow = { request.grant(request.resources) }
            pendingPermissionDeny = { request.deny() }
            pendingPermissionDescription = desc
        }

        override fun onGeolocationRequested(
            origin: String,
            callback: GeolocationPermissions.Callback
        ) {
            if (isActivityDestroyed) {
                callback.invoke(origin, false, false)
                return
            }
            pendingPermissionAllow = { callback.invoke(origin, true, false) }
            pendingPermissionDeny = { callback.invoke(origin, false, false) }
            pendingPermissionDescription = origin
        }
    }

    private fun enqueueConsoleLog(
        level: ConsoleLogEntry.Level,
        message: String,
        timestampMs: Long = System.currentTimeMillis(),
        source: String = "",
        isReplInput: Boolean = false,
        isReplResult: Boolean = false
    ) {
        if (isActivityDestroyed || isFinishing) return
        consoleBuffer.enqueue(level, message, timestampMs, source, isReplInput, isReplResult)
        if (flushScheduled.compareAndSet(false, true)) {
            mainHandler.postDelayed(flushLogsRunnable, ConsoleLogBuffer.FLUSH_INTERVAL_MS)
        }
    }

    private fun flushConsoleLogs() {
        flushScheduled.set(false)
        if (isActivityDestroyed || isFinishing) return
        val snapshot = consoleBuffer.drainIntoDisplayed()
        uiState = uiState.copy(
            consoleEntries = snapshot.entries,
            omittedLogCount = snapshot.omittedCount,
            errorCount = snapshot.errorCount,
            warnCount = snapshot.warnCount,
            totalLogCount = snapshot.totalReceived
        )
    }

    private fun evaluateRepl(expression: String) {
        enqueueConsoleLog(ConsoleLogEntry.Level.LOG, expression, isReplInput = true)
        val updatedHistory = (uiState.replHistory.filterNot { it == expression } + expression)
            .takeLast(MAX_REPL_HISTORY)
        uiState = uiState.copy(replHistory = updatedHistory)

        controller.evaluateJavascript(PreviewBridgeScripts.buildReplEvalScript(expression)) { raw ->
            if (isActivityDestroyed || raw.isNullOrBlank() || raw == "null") return@evaluateJavascript
            runCatching {
                val decoded = JSONObject("{\"r\":$raw}").getString("r")
                val payload = JSONObject(decoded)
                val ok = payload.optBoolean("ok", true)
                val value = payload.optString("value", "")
                enqueueConsoleLog(
                    level = if (ok) ConsoleLogEntry.Level.INFO else ConsoleLogEntry.Level.ERROR,
                    message = value,
                    isReplResult = true
                )
            }.onFailure {
                enqueueConsoleLog(
                    level = ConsoleLogEntry.Level.INFO,
                    message = raw,
                    isReplResult = true
                )
            }
        }
    }

    private fun openUrlExternally(url: String) {
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW)
            val localPath = resolveLocalFilePath(url)
            if (localPath != null) {
                val contentUri = FileProvider.getUriForFile(
                    this,
                    "$packageName.fileprovider",
                    File(localPath)
                )
                intent.setDataAndType(contentUri, "text/html")
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } else {
                intent.data = Uri.parse(url)
            }
            startActivity(intent)
        }.onFailure {
            Toast.makeText(this, R.string.vcode_could_not_open_url, Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareUrl(url: String) {
        if (url.isBlank()) return
        runCatching {
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, url)
            }
            startActivity(Intent.createChooser(shareIntent, getString(R.string.vcode_preview_share_url)))
        }.onFailure {
            Toast.makeText(this, R.string.vcode_could_not_open_url, Toast.LENGTH_SHORT).show()
        }
    }

    private fun handleDownload(
        url: String,
        userAgent: String,
        contentDisposition: String,
        mimeType: String
    ) {
        val parsed = runCatching { Uri.parse(url) }.getOrNull()
        val scheme = parsed?.scheme?.lowercase().orEmpty()
        if (scheme != "http" && scheme != "https") {
            Toast.makeText(this, R.string.vcode_preview_download_unsupported, Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            val fileName = URLUtil.guessFileName(url, contentDisposition, mimeType)
            val request = DownloadManager.Request(parsed).apply {
                setMimeType(mimeType.ifBlank { null })
                addRequestHeader("User-Agent", userAgent)
                setTitle(fileName)
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
            }
            val manager = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            manager.enqueue(request)
            Toast.makeText(this, R.string.vcode_preview_download_started, Toast.LENGTH_SHORT).show()
        }.onFailure {
            openUrlExternally(url)
        }
    }

    private fun copyText(text: String, toastRes: Int) {
        if (text.isBlank()) return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("VCode Preview", text))
        Toast.makeText(this, toastRes, Toast.LENGTH_SHORT).show()
    }

    private fun clearPendingJsDialog(cancel: Boolean = false) {
        val pendingCancel = pendingDialogCancel
        pendingDialogConfirm = null
        pendingDialogCancel = null
        uiState = uiState.copy(pendingJsDialog = null)
        if (cancel) pendingCancel?.invoke()
    }

    private fun clearPendingPermission(deny: Boolean = false) {
        val pendingDeny = pendingPermissionDeny
        pendingPermissionAllow = null
        pendingPermissionDeny = null
        pendingPermissionDescription = null
        if (deny) pendingDeny?.invoke()
    }

    private fun exitFullscreenCustomView() {
        val callback = fullscreenCallback
        fullscreenCallback = null
        fullscreenCustomView = null
        uiState = uiState.copy(isFullscreenCustomView = false)
        callback?.onCustomViewHidden()
    }
}

@Composable
private fun PreviewScreen(
    state: PreviewUiState,
    isConsoleTall: Boolean,
    fullscreenView: View?,
    permissionDescription: String?,
    webViewProvider: () -> WebView,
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
    onSelectViewport: (ViewportPreset) -> Unit,
    onToggleOrientation: () -> Unit,
    onToggleConsole: () -> Unit,
    onToggleConsoleExpand: () -> Unit,
    onFilterChange: (ConsoleFilter) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onCopySingleLog: (ConsoleItem) -> Unit,
    onCopyAllLogs: () -> Unit,
    onClearLogs: () -> Unit,
    onSubmitRepl: (String) -> Unit,
    onRetry: () -> Unit,
    onRecreateAfterCrash: () -> Unit,
    onConfirmJsDialog: (String?) -> Unit,
    onCancelJsDialog: () -> Unit,
    onAllowPermission: () -> Unit,
    onDenyPermission: () -> Unit,
    tourAnchorRegistry: ComposeTourAnchorRegistry? = null
) {
    val colors = VCodeTheme.colors
    val insets = WindowInsets.systemBars.union(WindowInsets.displayCutout).union(WindowInsets.ime)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bgSurface)
            .windowInsetsPadding(insets)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            PreviewToolbar(
                state = state,
                onClose = onClose,
                onBack = onBack,
                onForward = onForward,
                onReload = onReload,
                onHardReload = onHardReload,
                onStop = onStop,
                onCopyUrl = onCopyUrl,
                onToggleDesktopUa = onToggleDesktopUa,
                onClearCache = onClearCache,
                onOpenInBrowser = onOpenInBrowser,
                onShareUrl = onShareUrl,
                tourAnchorRegistry = tourAnchorRegistry
            )

            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                val isTablet = maxWidth >= 600.dp
                if (isTablet) {
                    // Dynamic tablet split: WebView fills 100% when console is closed (fixes L-10).
                    Row(modifier = Modifier.fillMaxSize()) {
                        PreviewViewportFrame(
                            state = state,
                            webViewProvider = webViewProvider,
                            onSelectViewport = onSelectViewport,
                            onToggleOrientation = onToggleOrientation,
                            onToggleConsole = onToggleConsole,
                            onRetry = onRetry,
                            onRecreateAfterCrash = onRecreateAfterCrash,
                            tourAnchorRegistry = tourAnchorRegistry,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        )
                        if (state.isConsoleOpen) {
                            PreviewConsolePanel(
                                state = state,
                                isTabletSidePane = true,
                                isExpandedTall = false,
                                onToggleExpand = onToggleConsoleExpand,
                                onFilterChange = onFilterChange,
                                onSearchQueryChange = onSearchQueryChange,
                                onCopySingle = onCopySingleLog,
                                onCopyAll = onCopyAllLogs,
                                onClear = onClearLogs,
                                onClose = onToggleConsole,
                                onSubmitRepl = onSubmitRepl,
                                modifier = Modifier
                                    .width(380.dp)
                                    .fillMaxHeight()
                            )
                        }
                    }
                } else {
                    Column(modifier = Modifier.fillMaxSize()) {
                        PreviewViewportFrame(
                            state = state,
                            webViewProvider = webViewProvider,
                            onSelectViewport = onSelectViewport,
                            onToggleOrientation = onToggleOrientation,
                            onToggleConsole = onToggleConsole,
                            onRetry = onRetry,
                            onRecreateAfterCrash = onRecreateAfterCrash,
                            tourAnchorRegistry = tourAnchorRegistry,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                        )
                        if (state.isConsoleOpen) {
                            val consoleFraction = if (isConsoleTall) 0.65f else 0.42f
                            PreviewConsolePanel(
                                state = state,
                                isTabletSidePane = false,
                                isExpandedTall = isConsoleTall,
                                onToggleExpand = onToggleConsoleExpand,
                                onFilterChange = onFilterChange,
                                onSearchQueryChange = onSearchQueryChange,
                                onCopySingle = onCopySingleLog,
                                onCopyAll = onCopyAllLogs,
                                onClear = onClearLogs,
                                onClose = onToggleConsole,
                                onSubmitRepl = onSubmitRepl,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .fillMaxHeight(consoleFraction)
                            )
                        }
                    }
                }
            }
        }

        if (fullscreenView != null) {
            AndroidView(
                factory = {
                    (fullscreenView.parent as? ViewGroup)?.removeView(fullscreenView)
                    fullscreenView
                },
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.bgDeep)
            )
        }

        val pendingDialog = state.pendingJsDialog
        if (pendingDialog != null) {
            PreviewJsDialogHost(
                dialog = pendingDialog,
                onConfirm = onConfirmJsDialog,
                onCancel = onCancelJsDialog
            )
        }

        if (permissionDescription != null) {
            PreviewPermissionDialog(
                description = permissionDescription,
                onAllow = onAllowPermission,
                onDeny = onDenyPermission
            )
        }
    }
}
