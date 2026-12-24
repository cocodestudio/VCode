package com.cocode.vcode.ide.ui.preview

import com.cocode.vcode.ide.core.console.ConsoleLogEntry
import com.cocode.vcode.ide.core.console.LiveConsoleManager
import com.cocode.vcode.ide.core.console.VCodeConsoleBridge
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PreviewSecurityAndStateTest {

    @Before
    fun setUp() {
        LiveConsoleManager.resetForTest()
    }

    @After
    fun tearDown() {
        LiveConsoleManager.resetForTest()
    }

    @Test
    fun trustedOriginCheckAcceptsLocalAndRejectsSpoofedOrigins() {
        val trusted = listOf(
            "http://localhost:8080/index.html",
            "http://127.0.0.1:5173/app",
            "http://[::1]:3000/",
            "https://localhost/test",
            "file:///data/user/0/app/index.html",
            "https://appassets.androidplatform.net/index.html",
            "about:blank"
        )
        for (url in trusted) {
            assertTrue("Expected trusted origin: $url", isTrustedPreviewOrigin(url))
        }

        val untrusted = listOf(
            "https://localhost.evil.com/",
            "http://127.0.0.1.evil.com/",
            "https://evil.com/?next=http://localhost",
            "https://evil.com/#localhost",
            "https://example.com",
            "data:text/html,<script>alert(1)</script>",
            "javascript:alert(1)",
            "",
            null
        )
        for (url in untrusted) {
            assertFalse("Expected untrusted origin: $url", isTrustedPreviewOrigin(url))
        }
    }

    @Test
    fun classifyNavigationActionEnforcesAllowlist() {
        assertEquals(NavigationDecision.ALLOW_IN_WEBVIEW, classifyNavigationAction("http://localhost:8080"))
        assertEquals(NavigationDecision.ALLOW_IN_WEBVIEW, classifyNavigationAction("https://example.com"))
        assertEquals(NavigationDecision.ALLOW_IN_WEBVIEW, classifyNavigationAction("file:///a/b.html"))
        assertEquals(NavigationDecision.ALLOW_IN_WEBVIEW, classifyNavigationAction("about:blank"))
        assertEquals(NavigationDecision.ALLOW_IN_WEBVIEW, classifyNavigationAction("blob:http://localhost:8080/uuid"))

        assertEquals(NavigationDecision.OPEN_EXTERNAL, classifyNavigationAction("mailto:test@example.com"))
        assertEquals(NavigationDecision.OPEN_EXTERNAL, classifyNavigationAction("tel:+15551234567"))

        assertEquals(NavigationDecision.BLOCK, classifyNavigationAction("intent://scan/#Intent;end"))
        assertEquals(NavigationDecision.BLOCK, classifyNavigationAction("javascript:alert(1)"))
        assertEquals(NavigationDecision.BLOCK, classifyNavigationAction("content://com.other.provider/secret"))
        assertEquals(NavigationDecision.BLOCK, classifyNavigationAction("file-evil://x"))
        assertEquals(NavigationDecision.BLOCK, classifyNavigationAction(""))
    }

    @Test
    fun consoleBridgeDropsUntrustedOriginAndForwardsTrustedWithSource() {
        val manager = LiveConsoleManager.getInstance()
        val localEvents = mutableListOf<ConsoleLogEntry>()

        val untrustedBridge = VCodeConsoleBridge({ false }) { entry -> localEvents.add(entry) }
        untrustedBridge.postMessage("""{"level":"ERROR","msg":"spoofed","time":100,"source":"evil.js:1:1"}""")
        assertTrue(manager.snapshot.isEmpty())
        assertTrue(localEvents.isEmpty())

        val trustedBridge = VCodeConsoleBridge({ true }) { entry -> localEvents.add(entry) }
        trustedBridge.postMessage("""{"level":"WARN","msg":"careful","time":200,"source":"app.js:12:4"}""")

        assertEquals(1, manager.snapshot.size)
        assertEquals(1, localEvents.size)
        val entry = localEvents.first()
        assertEquals(ConsoleLogEntry.Level.WARN, entry.level)
        assertEquals("careful", entry.message)
        assertEquals("app.js:12:4", entry.source)
    }

    @Test
    fun urlSchemeClassificationAndLocalFilePathDecoding() {
        assertEquals(UrlSchemeKind.HTTPS, classifyUrlScheme("https://example.com"))
        assertEquals(UrlSchemeKind.LOCALHOST, classifyUrlScheme("http://localhost:8080"))
        assertEquals(UrlSchemeKind.LOCALHOST, classifyUrlScheme("http://127.0.0.1:8080"))
        assertEquals(UrlSchemeKind.FILE, classifyUrlScheme("file:///a/b.html"))
        assertEquals(UrlSchemeKind.HTTP_EXTERNAL, classifyUrlScheme("http://example.com"))

        assertEquals(
            "/storage/emulated/0/My Project/index.html",
            resolveLocalFilePath("file:///storage/emulated/0/My%20Project/index.html?v=1#section")
        )
        assertNull(resolveLocalFilePath("http://localhost:8080/index.html"))
    }

    @Test
    fun bridgeScriptsSafelyQuoteFilenamesAndWrapReplEval() {
        val tricky = "a'b\"\\n;alert(1)//.css"
        val cssScript = PreviewBridgeScripts.buildCssHotSwapScript(tricky)
        // Android org.json.JSONObject.quote escapes quotes, backslashes, and slashes (`\/`) safely.
        assertTrue(cssScript.contains("var target = ${org.json.JSONObject.quote(tricky)};"))

        val evalSimple = PreviewBridgeScripts.buildReplEvalScript("1 + 1")
        val evalObj = PreviewBridgeScripts.buildReplEvalScript("({a: 'x'})")
        assertNotNull(evalSimple)
        assertTrue(evalSimple.contains("JSON.stringify({ ok: true"))
        assertTrue(evalSimple.contains("catch (err)"))
        assertTrue(evalObj.contains("({a: 'x'})"))
    }

    @Test
    fun computeViewportMetricsHandlesFullLandscapeScalingAndZeroBounds() {
        val full = computeViewportMetrics(ViewportPreset.FULL, false, 1080, 1920, 2.5f)
        assertFalse(full.isEmulated)
        assertEquals(1.0f, full.scale, 0.0001f)

        val mobileLandscape = computeViewportMetrics(ViewportPreset.MOBILE, true, 1200, 1800, 1.0f)
        assertTrue(mobileLandscape.isEmulated)
        assertEquals(844, mobileLandscape.widthDp)
        assertEquals(390, mobileLandscape.heightDp)

        val desktopScaled = computeViewportMetrics(ViewportPreset.DESKTOP, false, 400, 700, 1.0f)
        assertTrue(desktopScaled.isEmulated)
        assertTrue(desktopScaled.scale > 0f && desktopScaled.scale < 1f)
        assertTrue(desktopScaled.targetWidthPx * desktopScaled.scale <= 400.01f)
        assertTrue(desktopScaled.targetHeightPx * desktopScaled.scale <= 700.01f)

        val zeroBounds = computeViewportMetrics(ViewportPreset.MOBILE, false, 0, -100, 2.0f)
        assertFalse(zeroBounds.scale.isNaN())
        assertFalse(zeroBounds.scale.isInfinite())
        assertTrue(zeroBounds.scale > 0f)
    }
}
