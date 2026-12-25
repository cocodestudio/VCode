package com.cocode.vcode.ide.git.github

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

data class RawTextResponse(
    val text: String,
    val truncated: Boolean
)

/**
 * Response envelope returned by [GitHubHttpClient], including parsed pagination,
 * OAuth scopes, and API rate-limit headers.
 */
data class GitHubHttpResponse(
    val statusCode: Int,
    val body: String,
    val nextPage: Int?,
    val scopes: List<String>,
    val rateLimitRemaining: Int?,
    val rateLimitLimit: Int?,
    val rateLimitResetEpochSec: Long?
)

/**
 * Typed GitHub REST API exception whose message never contains authentication tokens.
 */
class GitHubApiException(
    val statusCode: Int,
    val userMessage: String,
    val rateLimitResetEpochSec: Long? = null,
    val isMissingScope: Boolean = false
) : IOException(userMessage)

/**
 * Lightweight, zero-dependency HTTP client for GitHub's REST API built on [HttpURLConnection].
 * Accepts a configurable [baseUrl] so unit tests can run deterministically against a local
 * loopback `HttpServer`.
 */
class GitHubHttpClient(
    private val baseUrl: String = DEFAULT_BASE_URL
) {

    fun get(path: String, token: String?): GitHubHttpResponse =
        execute("GET", path, token, null)

    fun post(path: String, token: String?, body: JSONObject?): GitHubHttpResponse =
        execute("POST", path, token, body?.toString())

    fun put(path: String, token: String?, body: JSONObject? = null): GitHubHttpResponse =
        execute("PUT", path, token, body?.toString())

    fun patch(path: String, token: String?, body: JSONObject?): GitHubHttpResponse =
        execute("PATCH", path, token, body?.toString())

    fun delete(path: String, token: String?): GitHubHttpResponse =
        execute("DELETE", path, token, null)

    /**
     * Fetches raw text content while disabling automatic redirects. When GitHub responds with
     * a redirect (e.g. pre-signed job log storage), the target URL is fetched on a fresh
     * connection with NO Authorization header to prevent cross-host token leakage.
     */
    fun getRawTextFollowRedirect(
        path: String,
        token: String?,
        maxBytes: Int = DEFAULT_MAX_LOG_BYTES
    ): RawTextResponse {
        val normalizedBase = baseUrl.trimEnd('/')
        val normalizedPath = if (path.startsWith("/")) path else "/$path"
        val conn = (URL(normalizedBase + normalizedPath).openConnection() as HttpURLConnection)
        try {
            conn.requestMethod = "GET"
            conn.instanceFollowRedirects = false
            if (!token.isNullOrBlank()) {
                conn.setRequestProperty("Authorization", "Bearer $token")
            }
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("X-GitHub-Api-Version", API_VERSION)
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS

            val code = conn.responseCode
            if (code in setOf(301, 302, 303, 307, 308)) {
                val location = conn.getHeaderField("Location").orEmpty().trim()
                if (!location.startsWith("http://", ignoreCase = true) &&
                    !location.startsWith("https://", ignoreCase = true)
                ) {
                    throw GitHubApiException(code, "Unsupported redirect location for log download.")
                }
                val redirectConn = (URL(location).openConnection() as HttpURLConnection)
                try {
                    redirectConn.requestMethod = "GET"
                    redirectConn.instanceFollowRedirects = false
                    // Intentionally omit Authorization header on cross-host storage redirect.
                    redirectConn.setRequestProperty("User-Agent", USER_AGENT)
                    redirectConn.connectTimeout = CONNECT_TIMEOUT_MS
                    redirectConn.readTimeout = READ_TIMEOUT_MS
                    val redirectCode = redirectConn.responseCode
                    if (redirectCode >= 400) {
                        val err = readBounded(redirectConn.errorStream)
                        throw GitHubApiException(redirectCode, extractErrorMessage(redirectCode, err, token))
                    }
                    return readBoundedRaw(redirectConn.inputStream, maxBytes)
                } finally {
                    redirectConn.disconnect()
                }
            }

            if (code >= 400) {
                val err = readBounded(conn.errorStream)
                throw GitHubApiException(code, extractErrorMessage(code, err, token))
            }
            return readBoundedRaw(conn.inputStream, maxBytes)
        } finally {
            conn.disconnect()
        }
    }

    private fun execute(
        method: String,
        path: String,
        token: String?,
        jsonBody: String?
    ): GitHubHttpResponse {
        val normalizedBase = baseUrl.trimEnd('/')
        val normalizedPath = if (path.startsWith("/")) path else "/$path"
        val conn = (URL(normalizedBase + normalizedPath).openConnection() as HttpURLConnection)
        try {
            if (method == "PATCH") {
                // JDK/Android HttpURLConnection rejects PATCH; GitHub honors X-HTTP-Method-Override.
                conn.requestMethod = "POST"
                conn.setRequestProperty("X-HTTP-Method-Override", "PATCH")
            } else {
                conn.requestMethod = method
            }
            if (!token.isNullOrBlank()) {
                conn.setRequestProperty("Authorization", "Bearer $token")
            }
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("X-GitHub-Api-Version", API_VERSION)
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS

            if (jsonBody != null) {
                conn.setRequestProperty("Content-Type", "application/json")
                conn.doOutput = true
                val bytes = jsonBody.toByteArray(StandardCharsets.UTF_8)
                conn.setFixedLengthStreamingMode(bytes.size)
                conn.outputStream.use { os: OutputStream ->
                    os.write(bytes)
                }
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = readBounded(stream)

            val linkHeader = conn.getHeaderField("Link")
            val scopesHeader = conn.getHeaderField("X-OAuth-Scopes")
            val remaining = conn.getHeaderField("X-RateLimit-Remaining")?.trim()?.toIntOrNull()
            val limit = conn.getHeaderField("X-RateLimit-Limit")?.trim()?.toIntOrNull()
            val reset = conn.getHeaderField("X-RateLimit-Reset")?.trim()?.toLongOrNull()

            val response = GitHubHttpResponse(
                statusCode = code,
                body = body,
                nextPage = parseNextPageFromLinkHeader(linkHeader),
                scopes = parseScopes(scopesHeader),
                rateLimitRemaining = remaining,
                rateLimitLimit = limit,
                rateLimitResetEpochSec = reset
            )

            if (code >= 400) {
                val message = extractErrorMessage(code, body, token)
                val missingScope = (code == 403 || code == 404) &&
                    (body.contains("scope", ignoreCase = true) ||
                        body.contains("Resource not accessible", ignoreCase = true) ||
                        body.contains("Must have admin rights", ignoreCase = true))
                throw GitHubApiException(
                    statusCode = code,
                    userMessage = message,
                    rateLimitResetEpochSec = reset,
                    isMissingScope = missingScope
                )
            }
            return response
        } finally {
            conn.disconnect()
        }
    }

    private fun readBoundedRaw(inputStream: InputStream?, maxBytes: Int): RawTextResponse {
        if (inputStream == null) return RawTextResponse("", false)
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        var truncated = false
        inputStream.use { stream ->
            while (total < maxBytes) {
                val remaining = maxBytes - total
                val read = stream.read(buf, 0, minOf(buf.size, remaining))
                if (read <= 0) break
                out.write(buf, 0, read)
                total += read
            }
            if (total >= maxBytes && stream.read() != -1) {
                truncated = true
            }
        }
        return RawTextResponse(String(out.toByteArray(), StandardCharsets.UTF_8), truncated)
    }

    private fun readBounded(inputStream: InputStream?): String {
        if (inputStream == null) return ""
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        inputStream.use { stream ->
            while (total < MAX_RESPONSE_BYTES) {
                val remaining = MAX_RESPONSE_BYTES - total
                val read = stream.read(buf, 0, minOf(buf.size, remaining))
                if (read <= 0) break
                out.write(buf, 0, read)
                total += read
            }
        }
        return String(out.toByteArray(), StandardCharsets.UTF_8)
    }

    private fun extractErrorMessage(statusCode: Int, rawBody: String, secretToken: String?): String {
        val parsed = runCatching {
            val obj = JSONObject(rawBody)
            val base = obj.optString("message", "").trim()
            val errors: JSONArray? = obj.optJSONArray("errors")
            val detail = if (errors != null && errors.length() > 0) {
                val first = errors.optJSONObject(0)
                first?.optString("message", "").orEmpty().trim()
            } else ""
            when {
                base.isNotEmpty() && detail.isNotEmpty() && !base.contains(detail, ignoreCase = true) ->
                    "$base: $detail"
                base.isNotEmpty() -> base
                detail.isNotEmpty() -> detail
                else -> ""
            }
        }.getOrDefault("")

        val fallback = when (statusCode) {
            401 -> "Authentication failed. Check your GitHub token."
            403 -> "Access forbidden. Your token may lack required scopes or rate limit was reached."
            404 -> "Resource not found on GitHub."
            422 -> "Request rejected by GitHub validation."
            else -> "GitHub API error ($statusCode)."
        }

        val message = parsed.ifBlank { fallback }
        // Scrub token defensively in case an upstream error echoes request contents.
        return if (!secretToken.isNullOrBlank()) message.replace(secretToken, "[redacted]") else message
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.github.com"
        private const val API_VERSION = "2022-11-28"
        private const val USER_AGENT = "VCode-Android-IDE"
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 20_000
        private const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024
        const val DEFAULT_MAX_LOG_BYTES = 512 * 1024

        private val NEXT_PAGE_REGEX = Regex("""<[^>]*[?&]page=(\d+)[^>]*>;\s*rel="next"""")
        private val ANSI_ESCAPE_REGEX = Regex("""\u001B\[[0-9;]*[A-Za-z]""")

        fun stripAnsiEscapeCodes(raw: String): String = ANSI_ESCAPE_REGEX.replace(raw, "")

        fun parseNextPageFromLinkHeader(linkHeader: String?): Int? {
            if (linkHeader.isNullOrBlank()) return null
            val match = NEXT_PAGE_REGEX.find(linkHeader) ?: return null
            return match.groupValues.getOrNull(1)?.toIntOrNull()
        }

        fun parseScopes(scopesHeader: String?): List<String> {
            if (scopesHeader.isNullOrBlank()) return emptyList()
            return scopesHeader.split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        }
    }
}
