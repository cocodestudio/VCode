package com.cocode.vcode.ide.ui.preview

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.GeolocationPermissions
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.cocode.vcode.ide.core.console.ConsoleLogEntry
import com.cocode.vcode.ide.core.console.ConsoleScript
import com.cocode.vcode.ide.core.console.LiveConsoleManager
import com.cocode.vcode.ide.core.console.VCodeConsoleBridge
import com.cocode.vcode.ide.core.preview.PreviewServer
import java.io.File
import java.net.URI
import java.util.Locale

/**
 * Policy decision for top-level navigation inside the preview WebView.
 */
enum class NavigationDecision {
    ALLOW_IN_WEBVIEW,
    OPEN_EXTERNAL,
    BLOCK
}

/**
 * Pure URL navigation classifier used by `shouldOverrideUrlLoading` (and directly JVM-testable).
 */
fun classifyNavigationAction(url: String?): NavigationDecision {
    if (url.isNullOrBlank()) return NavigationDecision.BLOCK
    val trimmed = url.trim()
    val lower = trimmed.lowercase(Locale.ROOT)
    if (lower == "about:blank") return NavigationDecision.ALLOW_IN_WEBVIEW
    val scheme = runCatching { URI(trimmed).scheme?.lowercase(Locale.ROOT) }.getOrNull()
        ?: lower.substringBefore(':', missingDelimiterValue = "")
    return when (scheme) {
        "http", "https", "file", "blob" -> NavigationDecision.ALLOW_IN_WEBVIEW
        "mailto", "tel" -> NavigationDecision.OPEN_EXTERNAL
        "intent", "javascript", "vbscript", "market", "sms", "content", "data" -> NavigationDecision.BLOCK
        else -> NavigationDecision.BLOCK
    }
}

/**
 * Host callbacks implemented by the preview screen (Activity/Compose state holder).
 */
interface PreviewWebViewCallbacks {
    fun onPageStarted(url: String, canGoBack: Boolean, canGoForward: Boolean) {}
    fun onPageFinished(url: String, title: String, canGoBack: Boolean, canGoForward: Boolean) {}
    fun onHistoryUpdated(url: String, canGoBack: Boolean, canGoForward: Boolean) {}
    fun onProgressChanged(progress: Int) {}
    fun onConsoleEntry(entry: ConsoleLogEntry) {}
    fun onLoadError(title: String, description: String, failingUrl: String) {}
    fun onSslError(url: String, primaryError: String) {}
    fun onRendererCrashed(didCrash: Boolean) {}
    fun onOpenExternalUrl(url: String) {}
    fun onDownloadRequested(url: String, userAgent: String, contentDisposition: String, mimeType: String, contentLength: Long) {}
    fun onJsDialog(dialog: PendingJsDialog, onConfirm: (String?) -> Unit, onCancel: () -> Unit) { onCancel() }
    fun onShowFileChooser(filePathCallback: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams): Boolean = false
    fun onShowCustomView(view: View, callback: WebChromeClient.CustomViewCallback) { callback.onCustomViewHidden() }
    fun onHideCustomView() {}
    fun onPermissionRequested(request: PermissionRequest) { request.deny() }
    fun onGeolocationRequested(origin: String, callback: GeolocationPermissions.Callback) { callback.invoke(origin, false, false) }
}

/**
 * Single authoritative owner of the preview WebView: hardened WebSettings, origin-scoped
 * `VCodeConsoleBridge`, deduplicated console logging, `PreviewRequestHandler` SPI routing,
 * render-crash recovery, and leak-free teardown.
 */
class PreviewWebViewController(
    private val projectRoot: File?,
    private val callbacks: PreviewWebViewCallbacks
) {
    private var webView: WebView? = null
    private var isDestroyed = false
    private var desktopUserAgentEnabled = false
    private var pendingJsResult: JsResult? = null
    private var pendingFileCallback: ValueCallback<Array<Uri>>? = null
    private var pendingCustomViewCallback: WebChromeClient.CustomViewCallback? = null

    // Updated strictly on the main thread; read safely from the @JavascriptInterface Binder thread.
    @Volatile
    private var trustedOriginActive = false

    @Volatile
    private var consoleScriptInjectedForPage = false

    companion object {
        const val DESKTOP_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        private fun ensureNodeModulesHandlerRegistered() {
            val hasNodeHandler = PreviewRequestHandler.getHandlers()
                .any { it is PreviewRequestHandler.NodeModulesRequestHandler }
            if (!hasNodeHandler) {
                PreviewRequestHandler.registerHandler(PreviewRequestHandler.NodeModulesRequestHandler())
            }
        }
    }

    init {
        ensureNodeModulesHandlerRegistered()
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun attach(target: WebView, initialUrl: String?) {
        if (webView === target && !isDestroyed) return
        if (webView != null) {
            destroy()
        }
        isDestroyed = false
        webView = target

        val isInitialFileUrl = initialUrl?.trim()?.lowercase(Locale.ROOT)?.startsWith("file://") == true
        trustedOriginActive = isTrustedPreviewOrigin(initialUrl)

        target.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            cacheMode = WebSettings.LOAD_DEFAULT

            // Keep file-to-file access scoped to explicit file:// previews; never enable universal access.
            allowFileAccess = true
            allowContentAccess = true
            allowFileAccessFromFileURLs = isInitialFileUrl
            allowUniversalAccessFromFileURLs = false

            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                safeBrowsingEnabled = true
            }

            builtInZoomControls = true
            displayZoomControls = false
            loadWithOverviewMode = true
            useWideViewPort = true
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            mediaPlaybackRequiresUserGesture = false
            userAgentString = if (desktopUserAgentEnabled) DESKTOP_USER_AGENT else null
        }

        target.addJavascriptInterface(
            VCodeConsoleBridge(
                { trustedOriginActive },
                { entry -> callbacks.onConsoleEntry(entry) }
            ),
            VCodeConsoleBridge.JS_INTERFACE_NAME
        )

        target.webChromeClient = createWebChromeClient()
        target.webViewClient = createWebViewClient()
        target.setDownloadListener { url, userAgent, contentDisposition, mimeType, contentLength ->
            callbacks.onDownloadRequested(
                url.orEmpty(),
                userAgent.orEmpty(),
                contentDisposition.orEmpty(),
                mimeType.orEmpty(),
                contentLength
            )
        }
    }

    fun getWebView(): WebView? = webView

    fun loadUrl(url: String) {
        val view = webView ?: return
        trustedOriginActive = isTrustedPreviewOrigin(url)
        consoleScriptInjectedForPage = false
        view.settings.allowFileAccessFromFileURLs =
            url.trim().lowercase(Locale.ROOT).startsWith("file://")
        view.loadUrl(url)
    }

    fun reload(hard: Boolean = false) {
        val view = webView ?: return
        consoleScriptInjectedForPage = false
        if (hard) {
            val prevMode = view.settings.cacheMode
            view.settings.cacheMode = WebSettings.LOAD_NO_CACHE
            view.reload()
            view.settings.cacheMode = prevMode
        } else {
            view.reload()
        }
    }

    fun stopLoading() {
        webView?.stopLoading()
    }

    fun goBack(): Boolean {
        val view = webView ?: return false
        return if (view.canGoBack()) {
            view.goBack()
            true
        } else {
            false
        }
    }

    fun goForward(): Boolean {
        val view = webView ?: return false
        return if (view.canGoForward()) {
            view.goForward()
            true
        } else {
            false
        }
    }

    fun setDesktopUserAgent(enabled: Boolean) {
        desktopUserAgentEnabled = enabled
        webView?.settings?.userAgentString = if (enabled) DESKTOP_USER_AGENT else null
    }

    fun clearCacheAndStorage() {
        webView?.clearCache(true)
        webView?.clearFormData()
    }

    fun evaluateJavascript(script: String, resultCallback: ValueCallback<String>? = null) {
        webView?.evaluateJavascript(script, resultCallback)
    }

    fun onPause() {
        // Per-instance pause only — never call global pauseTimers(), which freezes EditorActivity's preview.
        webView?.onPause()
    }

    fun onResume() {
        webView?.onResume()
    }

    fun destroy() {
        if (isDestroyed && webView == null) return
        isDestroyed = true
        trustedOriginActive = false
        consoleScriptInjectedForPage = false

        pendingJsResult?.cancel()
        pendingJsResult = null
        pendingFileCallback?.onReceiveValue(null)
        pendingFileCallback = null
        pendingCustomViewCallback?.onCustomViewHidden()
        pendingCustomViewCallback = null

        val view = webView ?: return
        webView = null
        view.stopLoading()
        view.removeJavascriptInterface(VCodeConsoleBridge.JS_INTERFACE_NAME)
        view.webChromeClient = null
        view.webViewClient = WebViewClient()
        view.setDownloadListener(null)
        view.loadUrl("about:blank")
        view.clearHistory()
        view.removeAllViews()
        (view.parent as? ViewGroup)?.removeView(view)
        view.destroy()
    }

    private fun createWebViewClient(): WebViewClient = object : WebViewClient() {
        override fun shouldInterceptRequest(
            view: WebView,
            request: WebResourceRequest
        ): WebResourceResponse? {
            val devServerUrl = PreviewServer.getInstance().getDevServerUrl(projectRoot)
            if (!devServerUrl.isNullOrEmpty()) {
                val proxied = PreviewServer.getInstance().proxyRequest(request, devServerUrl)
                if (proxied != null) return proxied
            }
            return PreviewRequestHandler.dispatch(request, projectRoot)
                ?: super.shouldInterceptRequest(view, request)
        }

        override fun shouldOverrideUrlLoading(
            view: WebView,
            request: WebResourceRequest
        ): Boolean {
            val url = request.url?.toString().orEmpty()
            return when (classifyNavigationAction(url)) {
                NavigationDecision.ALLOW_IN_WEBVIEW -> false
                NavigationDecision.OPEN_EXTERNAL -> {
                    callbacks.onOpenExternalUrl(url)
                    true
                }
                NavigationDecision.BLOCK -> true
            }
        }

        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
            super.onPageStarted(view, url, favicon)
            val safeUrl = url.orEmpty()
            trustedOriginActive = isTrustedPreviewOrigin(safeUrl)
            consoleScriptInjectedForPage = false
            callbacks.onPageStarted(safeUrl, view.canGoBack(), view.canGoForward())
        }

        override fun onPageFinished(view: WebView, url: String?) {
            super.onPageFinished(view, url)
            val safeUrl = url.orEmpty()
            trustedOriginActive = isTrustedPreviewOrigin(safeUrl)
            if (trustedOriginActive && !consoleScriptInjectedForPage) {
                consoleScriptInjectedForPage = true
                view.evaluateJavascript(ConsoleScript.INJECTION_SCRIPT, null)
            }
            callbacks.onPageFinished(
                safeUrl,
                view.title.orEmpty(),
                view.canGoBack(),
                view.canGoForward()
            )
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
            super.doUpdateVisitedHistory(view, url, isReload)
            val safeUrl = url.orEmpty()
            trustedOriginActive = isTrustedPreviewOrigin(safeUrl)
            callbacks.onHistoryUpdated(safeUrl, view.canGoBack(), view.canGoForward())
        }

        override fun onReceivedError(
            view: WebView,
            request: WebResourceRequest,
            error: WebResourceError
        ) {
            super.onReceivedError(view, request, error)
            val desc = error.description?.toString().orEmpty()
            val failingUrl = request.url?.toString().orEmpty()
            if (request.isForMainFrame) {
                callbacks.onLoadError("Page couldn't load", desc, failingUrl)
            } else if (trustedOriginActive) {
                val entry = ConsoleLogEntry(
                    ConsoleLogEntry.Level.ERROR,
                    "Failed to load resource: $failingUrl ($desc)",
                    System.currentTimeMillis(),
                    failingUrl
                )
                LiveConsoleManager.getInstance().addLog(entry)
                callbacks.onConsoleEntry(entry)
            }
        }

        override fun onReceivedHttpError(
            view: WebView,
            request: WebResourceRequest,
            errorResponse: WebResourceResponse
        ) {
            super.onReceivedHttpError(view, request, errorResponse)
            val status = errorResponse.statusCode
            if (status >= 400 && trustedOriginActive) {
                val level = if (status >= 500) ConsoleLogEntry.Level.ERROR else ConsoleLogEntry.Level.WARN
                val url = request.url?.toString().orEmpty()
                val entry = ConsoleLogEntry(
                    level,
                    "HTTP $status — $url",
                    System.currentTimeMillis(),
                    url
                )
                LiveConsoleManager.getInstance().addLog(entry)
                callbacks.onConsoleEntry(entry)
            }
        }

        override fun onReceivedSslError(
            view: WebView,
            handler: SslErrorHandler,
            error: SslError
        ) {
            // Never call handler.proceed() — always reject invalid TLS certificates.
            handler.cancel()
            callbacks.onSslError(error.url.orEmpty(), describeSslError(error.primaryError))
        }

        override fun onRenderProcessGone(
            view: WebView,
            detail: RenderProcessGoneDetail
        ): Boolean {
            val didCrash = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                detail.didCrash()
            } else {
                true
            }
            if (webView === view) {
                webView = null
            }
            (view.parent as? ViewGroup)?.removeView(view)
            view.destroy()
            callbacks.onRendererCrashed(didCrash)
            return true
        }
    }

    private fun createWebChromeClient(): WebChromeClient = object : WebChromeClient() {
        override fun onProgressChanged(view: WebView, newProgress: Int) {
            callbacks.onProgressChanged(newProgress)
        }

        override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
            // Untrusted external pages never push into VCode's console buffer.
            if (!trustedOriginActive) return true
            // When ConsoleScript is already injected, skip standard console.* levels to avoid duplicates.
            // Native syntax/CSP/resource errors still come through here on ERROR level.
            if (consoleScriptInjectedForPage && consoleMessage.messageLevel() != ConsoleMessage.MessageLevel.ERROR) {
                return true
            }
            val msg = consoleMessage.message().orEmpty()
            // Skip errors that ConsoleScript already emitted with a stack or unhandled rejection prefix.
            if (consoleScriptInjectedForPage && (msg.contains("Unhandled Promise Rejection:") || msg.contains("\n    at "))) {
                return true
            }
            val level = when (consoleMessage.messageLevel()) {
                ConsoleMessage.MessageLevel.ERROR -> ConsoleLogEntry.Level.ERROR
                ConsoleMessage.MessageLevel.WARNING -> ConsoleLogEntry.Level.WARN
                ConsoleMessage.MessageLevel.TIP -> ConsoleLogEntry.Level.INFO
                else -> ConsoleLogEntry.Level.LOG
            }
            val source = buildString {
                val srcId = consoleMessage.sourceId().orEmpty()
                if (srcId.isNotEmpty()) {
                    append(srcId)
                    append(':')
                    append(consoleMessage.lineNumber())
                }
            }
            val entry = ConsoleLogEntry(level, msg, System.currentTimeMillis(), source)
            LiveConsoleManager.getInstance().addLog(entry)
            callbacks.onConsoleEntry(entry)
            return true
        }

        override fun onJsAlert(
            view: WebView,
            url: String?,
            message: String?,
            result: JsResult
        ): Boolean {
            pendingJsResult?.cancel()
            pendingJsResult = result
            callbacks.onJsDialog(
                dialog = PendingJsDialog.Alert(message.orEmpty()),
                onConfirm = {
                    if (pendingJsResult === result) pendingJsResult = null
                    result.confirm()
                },
                onCancel = {
                    if (pendingJsResult === result) pendingJsResult = null
                    result.cancel()
                }
            )
            return true
        }

        override fun onJsConfirm(
            view: WebView,
            url: String?,
            message: String?,
            result: JsResult
        ): Boolean {
            pendingJsResult?.cancel()
            pendingJsResult = result
            callbacks.onJsDialog(
                dialog = PendingJsDialog.Confirm(message.orEmpty()),
                onConfirm = {
                    if (pendingJsResult === result) pendingJsResult = null
                    result.confirm()
                },
                onCancel = {
                    if (pendingJsResult === result) pendingJsResult = null
                    result.cancel()
                }
            )
            return true
        }

        override fun onJsPrompt(
            view: WebView,
            url: String?,
            message: String?,
            defaultValue: String?,
            result: JsPromptResult
        ): Boolean {
            pendingJsResult?.cancel()
            pendingJsResult = result
            callbacks.onJsDialog(
                dialog = PendingJsDialog.Prompt(message.orEmpty(), defaultValue.orEmpty()),
                onConfirm = { input ->
                    if (pendingJsResult === result) pendingJsResult = null
                    result.confirm(input.orEmpty())
                },
                onCancel = {
                    if (pendingJsResult === result) pendingJsResult = null
                    result.cancel()
                }
            )
            return true
        }

        override fun onShowFileChooser(
            webView: WebView,
            filePathCallback: ValueCallback<Array<Uri>>,
            fileChooserParams: FileChooserParams
        ): Boolean {
            pendingFileCallback?.onReceiveValue(null)
            pendingFileCallback = filePathCallback
            val handled = callbacks.onShowFileChooser(filePathCallback, fileChooserParams)
            if (!handled) {
                pendingFileCallback = null
                filePathCallback.onReceiveValue(null)
            }
            return handled
        }

        override fun onPermissionRequest(request: PermissionRequest) {
            if (!trustedOriginActive) {
                request.deny()
                return
            }
            callbacks.onPermissionRequested(request)
        }

        override fun onGeolocationPermissionsShowPrompt(
            origin: String,
            callback: GeolocationPermissions.Callback
        ) {
            if (!trustedOriginActive) {
                callback.invoke(origin, false, false)
                return
            }
            callbacks.onGeolocationRequested(origin, callback)
        }

        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
            pendingCustomViewCallback = callback
            callbacks.onShowCustomView(view, callback)
        }

        override fun onHideCustomView() {
            pendingCustomViewCallback = null
            callbacks.onHideCustomView()
        }
    }

    private fun describeSslError(primaryError: Int): String = when (primaryError) {
        SslError.SSL_EXPIRED -> "Certificate expired"
        SslError.SSL_IDMISMATCH -> "Hostname mismatch"
        SslError.SSL_NOTYETVALID -> "Certificate not yet valid"
        SslError.SSL_UNTRUSTED -> "Untrusted certificate authority"
        SslError.SSL_DATE_INVALID -> "Invalid certificate date"
        else -> "SSL connection error ($primaryError)"
    }
}
