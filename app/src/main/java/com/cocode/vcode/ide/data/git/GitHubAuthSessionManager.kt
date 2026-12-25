package com.cocode.vcode.ide.data.git

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.net.Uri
import android.widget.Toast
import androidx.browser.customtabs.CustomTabsIntent
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler
import com.cocode.vcode.ide.git.core.GitCredentialStore
import com.cocode.vcode.ide.git.github.GitHubApiClient
import com.cocode.vcode.ide.git.github.GitHubDeviceFlowClient
import com.cocode.vcode.ide.git.github.GitHubProfile
import com.cocode.vcode.ide.git.github.GitHubRepoService
import com.cocode.vcode.ide.ui.git.GitHubAuthNotificationHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

sealed interface GitHubAuthState {
    data class LoggedOut(val errorMessage: String? = null) : GitHubAuthState
    data object RequestingCode : GitHubAuthState
    data class WaitingForAuthorization(
        val userCode: String,
        val verificationUri: String,
        val expiresAtEpochMs: Long,
        val statusMessage: String,
        val isCheckingNow: Boolean = false
    ) : GitHubAuthState

    data class LoggedIn(
        val username: String,
        val profile: GitHubProfile? = null
    ) : GitHubAuthState
}

/**
 * Process-wide singleton managing GitHub OAuth Device Flow state, persistence across
 * Android process death, wakeable token polling, and Chrome Custom Tabs launch.
 */
object GitHubAuthSessionManager {

    private const val PREFS_NAME = "vcode_github_pending_auth"
    private const val KEY_DEVICE_CODE = "device_code"
    private const val KEY_USER_CODE = "user_code"
    private const val KEY_VERIFICATION_URI = "verification_uri"
    private const val KEY_EXPIRES_AT_MS = "expires_at_ms"
    private const val KEY_POLL_INTERVAL_SEC = "poll_interval_sec"

    private const val TOKEN_URL = "https://github.com/login/oauth/access_token"
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 15_000

    interface AuthCompletionListener {
        fun onAuthCompleted(username: String, token: String)
    }

    private data class PendingSession(
        val deviceCode: String,
        val userCode: String,
        val verificationUri: String,
        val expiresAtEpochMs: Long,
        val pollIntervalSeconds: Int
    )

    private val _state = MutableStateFlow<GitHubAuthState>(GitHubAuthState.LoggedOut())
    @JvmStatic
    val state: StateFlow<GitHubAuthState> = _state.asStateFlow()

    private val completionListeners = CopyOnWriteArraySet<AuthCompletionListener>()
    private val sessionGeneration = AtomicLong(0L)
    private val isPollingActive = AtomicBoolean(false)
    private val wakeNowRequested = AtomicBoolean(false)
    private val wakeLock = Object()
    private val deviceFlowClient = GitHubDeviceFlowClient()

    @Volatile
    private var hasInitialized = false

    @JvmStatic
    fun addAuthCompletionListener(listener: AuthCompletionListener) {
        completionListeners.add(listener)
    }

    @JvmStatic
    fun removeAuthCompletionListener(listener: AuthCompletionListener) {
        completionListeners.remove(listener)
    }

    /**
     * Restores any persisted GitHub credentials or unexpired Device Flow session on an IO
     * thread, and immediately polls if a pending session is active. Safe to call from
     * Activity/Fragment onResume() without blocking the main thread.
     */
    @JvmStatic
    fun resumePendingAuthIfNeeded(context: Context) {
        val appContext = context.applicationContext
        IdeScheduler.getInstance().runOnIo {
            val currentState = _state.value
            if (currentState is GitHubAuthState.LoggedIn) {
                hasInitialized = true
                return@runOnIo
            }

            val store = GitCredentialStore()
            if (store.hasCredentials(appContext)) {
                val username = store.getUsername(appContext)
                    ?: appContext.getString(R.string.vcode_github_connected)
                clearPendingSession(appContext)
                _state.value = GitHubAuthState.LoggedIn(username)
                hasInitialized = true
                return@runOnIo
            }

            val pending = loadPendingSession(appContext)
            if (pending == null) {
                if (!hasInitialized && currentState !is GitHubAuthState.RequestingCode) {
                    _state.value = GitHubAuthState.LoggedOut()
                }
                hasInitialized = true
                return@runOnIo
            }

            if (System.currentTimeMillis() >= pending.expiresAtEpochMs) {
                clearPendingSession(appContext)
                GitHubAuthNotificationHelper.showStatusNotification(
                    appContext,
                    appContext.getString(R.string.vcode_github_auth_expired_title),
                    appContext.getString(R.string.vcode_github_auth_expired_content)
                )
                _state.value = GitHubAuthState.LoggedOut(
                    appContext.getString(R.string.vcode_github_auth_expired_content)
                )
                hasInitialized = true
                return@runOnIo
            }

            hasInitialized = true
            if (_state.value !is GitHubAuthState.WaitingForAuthorization) {
                _state.value = GitHubAuthState.WaitingForAuthorization(
                    userCode = pending.userCode,
                    verificationUri = pending.verificationUri,
                    expiresAtEpochMs = pending.expiresAtEpochMs,
                    statusMessage = appContext.getString(R.string.vcode_github_waiting_auth),
                    isCheckingNow = true
                )
            }

            if (isPollingActive.get()) {
                // Wake the sleeping poll thread so returning from Chrome checks immediately.
                wakeNowRequested.set(true)
                synchronized(wakeLock) {
                    wakeLock.notifyAll()
                }
            } else {
                val generation = sessionGeneration.incrementAndGet()
                startPollingLoop(appContext, pending, generation, immediateFirstPoll = true)
            }
        }
    }

    @JvmStatic
    fun startAuthorization(context: Context) {
        val appContext = context.applicationContext
        val generation = sessionGeneration.incrementAndGet()
        isPollingActive.set(false)
        synchronized(wakeLock) {
            wakeLock.notifyAll()
        }
        _state.value = GitHubAuthState.RequestingCode

        deviceFlowClient.requestDeviceCode(object : GitHubDeviceFlowClient.DeviceCodeCallback {
            override fun onSuccess(response: GitHubDeviceFlowClient.DeviceCodeResponse) {
                if (sessionGeneration.get() != generation) return

                val expiresAtMs = System.currentTimeMillis() + (response.expiresInSeconds * 1000L)
                val pending = PendingSession(
                    deviceCode = response.deviceCode,
                    userCode = response.userCode,
                    verificationUri = response.verificationUriComplete,
                    expiresAtEpochMs = expiresAtMs,
                    pollIntervalSeconds = response.intervalSeconds.coerceAtLeast(1)
                )
                savePendingSession(appContext, pending)

                GitHubAuthNotificationHelper.showDeviceCodeNotification(
                    appContext,
                    pending.userCode,
                    pending.verificationUri
                )

                _state.value = GitHubAuthState.WaitingForAuthorization(
                    userCode = pending.userCode,
                    verificationUri = pending.verificationUri,
                    expiresAtEpochMs = pending.expiresAtEpochMs,
                    statusMessage = appContext.getString(R.string.vcode_github_waiting_auth),
                    isCheckingNow = false
                )

                startPollingLoop(appContext, pending, generation, immediateFirstPoll = false)
            }

            override fun onError(error: String?) {
                if (sessionGeneration.get() != generation) return
                val message = mapDeviceCodeError(appContext, error)
                GitHubAuthNotificationHelper.showStatusNotification(
                    appContext,
                    appContext.getString(R.string.vcode_github_auth_error_title),
                    message
                )
                _state.value = GitHubAuthState.LoggedOut(message)
            }
        })
    }

    /**
     * Explicitly cancels an in-progress Device Flow authorization and clears the persisted session.
     * Should only be called on user Cancel, never on Fragment/Activity lifecycle teardown.
     */
    @JvmStatic
    fun cancelAuthorization(context: Context) {
        val appContext = context.applicationContext
        sessionGeneration.incrementAndGet()
        isPollingActive.set(false)
        synchronized(wakeLock) {
            wakeLock.notifyAll()
        }
        clearPendingSession(appContext)
        GitHubAuthNotificationHelper.cancelNotification(appContext)
        _state.value = GitHubAuthState.LoggedOut()
    }

    @JvmStatic
    fun signInWithPat(
        context: Context,
        rawToken: String,
        onResult: (success: Boolean, errorMessage: String?) -> Unit
    ) {
        val appContext = context.applicationContext
        val token = rawToken.trim()
        if (token.isEmpty()) {
            onResult(false, appContext.getString(R.string.vcode_github_pat_empty_error))
            return
        }
        IdeScheduler.getInstance().runOnIo {
            try {
                val profile = GitHubRepoService().fetchProfile(token)
                val username = profile.login.ifBlank { "GitHub User" }
                val store = GitCredentialStore()
                store.saveToken(appContext, token)
                store.saveUsername(appContext, username)
                clearPendingSession(appContext)
                GitHubAuthNotificationHelper.cancelNotification(appContext)
                _state.value = GitHubAuthState.LoggedIn(username, profile)
                completionListeners.forEach { listener ->
                    listener.onAuthCompleted(username, token)
                }
                IdeScheduler.getInstance().runOnUi {
                    onResult(true, null)
                }
            } catch (e: Exception) {
                val safeMessage = e.message
                    ?.replace(token, "[redacted]")
                    ?.takeIf { it.isNotBlank() }
                    ?: appContext.getString(R.string.vcode_github_auth_error_title)
                IdeScheduler.getInstance().runOnUi {
                    onResult(false, safeMessage)
                }
            }
        }
    }

    @JvmStatic
    fun updateCachedProfile(profile: GitHubProfile) {
        val current = _state.value
        if (current is GitHubAuthState.LoggedIn) {
            _state.value = current.copy(username = profile.login.ifBlank { current.username }, profile = profile)
        }
    }

    @JvmStatic
    fun disconnect(context: Context): Boolean {
        val appContext = context.applicationContext
        sessionGeneration.incrementAndGet()
        isPollingActive.set(false)
        synchronized(wakeLock) {
            wakeLock.notifyAll()
        }
        clearPendingSession(appContext)
        GitHubAuthNotificationHelper.cancelNotification(appContext)
        return try {
            GitCredentialStore().clearCredentials(appContext)
            _state.value = GitHubAuthState.LoggedOut()
            true
        } catch (_: Exception) {
            false
        }
    }

    @JvmStatic
    fun openVerificationUrl(context: Context, uri: String) {
        val parsedUri = Uri.parse(uri)
        try {
            val isNightMode = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            val colorScheme = if (isNightMode) {
                CustomTabsIntent.COLOR_SCHEME_DARK
            } else {
                CustomTabsIntent.COLOR_SCHEME_LIGHT
            }
            val customTabsIntent = CustomTabsIntent.Builder()
                .setShowTitle(true)
                .setColorScheme(colorScheme)
                .build()
            if (context !is Activity) {
                customTabsIntent.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            customTabsIntent.launchUrl(context, parsedUri)
        } catch (_: Exception) {
            try {
                val fallbackIntent = Intent(Intent.ACTION_VIEW, parsedUri)
                if (context !is Activity) {
                    fallbackIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(fallbackIntent)
            } catch (_: Exception) {
                Toast.makeText(
                    context,
                    R.string.vcode_no_browser_app_found_to,
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun startPollingLoop(
        appContext: Context,
        initialPending: PendingSession,
        generation: Long,
        immediateFirstPoll: Boolean
    ) {
        if (!isPollingActive.compareAndSet(false, true)) {
            return
        }

        IdeScheduler.getInstance().runOnNetwork {
            var currentSession = initialPending
            var isFirstPoll = immediateFirstPoll

            try {
                while (sessionGeneration.get() == generation) {
                    if (System.currentTimeMillis() >= currentSession.expiresAtEpochMs) {
                        handleTerminalExpiration(appContext, generation)
                        return@runOnNetwork
                    }

                    if (!isFirstPoll && !wakeNowRequested.getAndSet(false)) {
                        synchronized(wakeLock) {
                            if (sessionGeneration.get() != generation) return@runOnNetwork
                            if (!wakeNowRequested.getAndSet(false)) {
                                try {
                                    wakeLock.wait(currentSession.pollIntervalSeconds * 1000L)
                                } catch (_: InterruptedException) {
                                    return@runOnNetwork
                                }
                            }
                        }
                    } else {
                        wakeNowRequested.set(false)
                    }
                    isFirstPoll = false

                    if (sessionGeneration.get() != generation) return@runOnNetwork
                    if (System.currentTimeMillis() >= currentSession.expiresAtEpochMs) {
                        handleTerminalExpiration(appContext, generation)
                        return@runOnNetwork
                    }

                    updateCheckingStatus(
                        currentSession,
                        appContext.getString(R.string.vcode_github_waiting_auth),
                        isCheckingNow = true
                    )

                    try {
                        val responseJson = postTokenPoll(currentSession.deviceCode)

                        if (sessionGeneration.get() != generation) return@runOnNetwork

                        if (responseJson.has("access_token")) {
                            val token = responseJson.getString("access_token")
                            completeAuthorization(appContext, currentSession, token, generation)
                            return@runOnNetwork
                        }

                        if (responseJson.has("error")) {
                            when (val error = responseJson.getString("error")) {
                                "authorization_pending" -> {
                                    updateCheckingStatus(
                                        currentSession,
                                        appContext.getString(R.string.vcode_github_waiting_auth),
                                        isCheckingNow = false
                                    )
                                }

                                "slow_down" -> {
                                    currentSession = currentSession.copy(
                                        pollIntervalSeconds = currentSession.pollIntervalSeconds + 5
                                    )
                                    savePendingSession(appContext, currentSession)
                                    updateCheckingStatus(
                                        currentSession,
                                        appContext.getString(R.string.vcode_github_waiting_auth),
                                        isCheckingNow = false
                                    )
                                }

                                "expired_token" -> {
                                    handleTerminalExpiration(appContext, generation)
                                    return@runOnNetwork
                                }

                                "access_denied" -> {
                                    clearPendingSession(appContext)
                                    GitHubAuthNotificationHelper.showStatusNotification(
                                        appContext,
                                        appContext.getString(R.string.vcode_github_auth_denied_title),
                                        appContext.getString(R.string.vcode_github_auth_denied_content)
                                    )
                                    if (sessionGeneration.get() == generation) {
                                        _state.value = GitHubAuthState.LoggedOut(
                                            appContext.getString(R.string.vcode_github_auth_cancelled)
                                        )
                                    }
                                    return@runOnNetwork
                                }

                                else -> {
                                    clearPendingSession(appContext)
                                    val errorMsg = appContext.getString(R.string.vcode_github_auth_failed)
                                    GitHubAuthNotificationHelper.showStatusNotification(
                                        appContext,
                                        appContext.getString(R.string.vcode_github_auth_error_title),
                                        errorMsg
                                    )
                                    if (sessionGeneration.get() == generation) {
                                        _state.value = GitHubAuthState.LoggedOut(errorMsg)
                                    }
                                    return@runOnNetwork
                                }
                            }
                        }
                    } catch (_: IOException) {
                        // Android/OEM power savers often block sockets while the browser is in the
                        // foreground; keep waiting silently until the user returns or the code expires.
                        updateCheckingStatus(
                            currentSession,
                            appContext.getString(R.string.vcode_github_waiting_auth),
                            isCheckingNow = false
                        )
                    } catch (_: Exception) {
                        clearPendingSession(appContext)
                        val errorMsg = appContext.getString(R.string.vcode_github_auth_failed)
                        GitHubAuthNotificationHelper.showStatusNotification(
                            appContext,
                            appContext.getString(R.string.vcode_github_auth_error_title),
                            errorMsg
                        )
                        if (sessionGeneration.get() == generation) {
                            _state.value = GitHubAuthState.LoggedOut(errorMsg)
                        }
                        return@runOnNetwork
                    }
                }
            } finally {
                isPollingActive.set(false)
            }
        }
    }

    private fun completeAuthorization(
        appContext: Context,
        session: PendingSession,
        token: String,
        generation: Long
    ) {
        updateCheckingStatus(
            session,
            appContext.getString(R.string.vcode_github_fetching_profile),
            isCheckingNow = true
        )

        try {
            val user = GitHubApiClient(token).validateToken()
            val username = user.login.ifBlank {
                appContext.getString(R.string.vcode_github_connected)
            }

            val store = GitCredentialStore()
            store.saveToken(appContext, token)
            store.saveUsername(appContext, username)

            clearPendingSession(appContext)
            GitHubAuthNotificationHelper.cancelNotification(appContext)
            GitHubAuthNotificationHelper.showSuccessNotification(appContext, username)

            if (sessionGeneration.get() != generation) return
            _state.value = GitHubAuthState.LoggedIn(username)

            IdeScheduler.getInstance().runOnUi {
                completionListeners.forEach { listener ->
                    listener.onAuthCompleted(username, token)
                }
            }
        } catch (_: Exception) {
            clearPendingSession(appContext)
            GitHubAuthNotificationHelper.showStatusNotification(
                appContext,
                appContext.getString(R.string.vcode_github_auth_error_title),
                appContext.getString(R.string.vcode_github_fetch_profile_failed)
            )
            if (sessionGeneration.get() == generation) {
                _state.value = GitHubAuthState.LoggedOut(
                    appContext.getString(R.string.vcode_github_fetch_profile_failed)
                )
            }
        }
    }

    private fun handleTerminalExpiration(appContext: Context, generation: Long) {
        clearPendingSession(appContext)
        GitHubAuthNotificationHelper.showStatusNotification(
            appContext,
            appContext.getString(R.string.vcode_github_auth_expired_title),
            appContext.getString(R.string.vcode_github_auth_expired_content)
        )
        if (sessionGeneration.get() == generation) {
            _state.value = GitHubAuthState.LoggedOut(
                appContext.getString(R.string.vcode_github_auth_expired_content)
            )
        }
    }

    private fun updateCheckingStatus(
        session: PendingSession,
        statusMessage: String,
        isCheckingNow: Boolean
    ) {
        val current = _state.value
        if (current is GitHubAuthState.WaitingForAuthorization) {
            _state.value = current.copy(
                statusMessage = statusMessage,
                isCheckingNow = isCheckingNow
            )
        } else {
            _state.value = GitHubAuthState.WaitingForAuthorization(
                userCode = session.userCode,
                verificationUri = session.verificationUri,
                expiresAtEpochMs = session.expiresAtEpochMs,
                statusMessage = statusMessage,
                isCheckingNow = isCheckingNow
            )
        }
    }

    private fun mapDeviceCodeError(appContext: Context, errorCode: String?): String = when (errorCode) {
        GitHubDeviceFlowClient.ERROR_RATE_LIMITED ->
            appContext.getString(R.string.vcode_github_rate_limited)

        GitHubDeviceFlowClient.ERROR_SERVER_UNAVAILABLE ->
            appContext.getString(R.string.vcode_github_server_unavailable)

        GitHubDeviceFlowClient.ERROR_NETWORK ->
            appContext.getString(R.string.vcode_github_network_error)

        else ->
            appContext.getString(R.string.vcode_github_auth_failed)
    }

    private fun postTokenPoll(deviceCode: String): JSONObject {
        val conn = (URL(TOKEN_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            setRequestProperty("User-Agent", "VCode-IDE")
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doOutput = true
        }
        try {
            val encodedDeviceCode = URLEncoder.encode(deviceCode, StandardCharsets.UTF_8.name())
            val bodyBytes = ("client_id=${GitHubDeviceFlowClient.CLIENT_ID}" +
                "&device_code=$encodedDeviceCode" +
                "&grant_type=urn:ietf:params:oauth:grant-type:device_code")
                .toByteArray(StandardCharsets.UTF_8)
            conn.setFixedLengthStreamingMode(bodyBytes.size)
            conn.outputStream.use { os ->
                os.write(bodyBytes)
            }

            val statusCode = conn.responseCode
            val stream = if (statusCode in 200..299) conn.inputStream else conn.errorStream
            val text = if (stream == null) {
                "{}"
            } else {
                BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { reader ->
                    reader.readText()
                }
            }.trim()
            if (statusCode == 429 || statusCode >= 500 || !text.startsWith("{")) {
                throw IOException("Transient GitHub response ($statusCode)")
            }
            return JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }

    private fun getPrefs(appContext: Context): SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun savePendingSession(appContext: Context, session: PendingSession) {
        getPrefs(appContext).edit()
            .putString(KEY_DEVICE_CODE, session.deviceCode)
            .putString(KEY_USER_CODE, session.userCode)
            .putString(KEY_VERIFICATION_URI, session.verificationUri)
            .putLong(KEY_EXPIRES_AT_MS, session.expiresAtEpochMs)
            .putInt(KEY_POLL_INTERVAL_SEC, session.pollIntervalSeconds)
            .apply()
    }

    private fun loadPendingSession(appContext: Context): PendingSession? {
        val prefs = getPrefs(appContext)
        val deviceCode = prefs.getString(KEY_DEVICE_CODE, null)
        val userCode = prefs.getString(KEY_USER_CODE, null)
        val verificationUri = prefs.getString(KEY_VERIFICATION_URI, null)
        val expiresAtMs = prefs.getLong(KEY_EXPIRES_AT_MS, 0L)
        val pollInterval = prefs.getInt(KEY_POLL_INTERVAL_SEC, 5)
        if (deviceCode.isNullOrBlank() || userCode.isNullOrBlank() || verificationUri.isNullOrBlank() || expiresAtMs <= 0L) {
            return null
        }
        return PendingSession(
            deviceCode = deviceCode,
            userCode = userCode,
            verificationUri = verificationUri,
            expiresAtEpochMs = expiresAtMs,
            pollIntervalSeconds = pollInterval.coerceAtLeast(1)
        )
    }

    private fun clearPendingSession(appContext: Context) {
        getPrefs(appContext).edit()
            .remove(KEY_DEVICE_CODE)
            .remove(KEY_USER_CODE)
            .remove(KEY_VERIFICATION_URI)
            .remove(KEY_EXPIRES_AT_MS)
            .remove(KEY_POLL_INTERVAL_SEC)
            .apply()
    }
}
