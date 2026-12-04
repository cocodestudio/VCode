package com.cocode.vcode.ide.views.compose

import android.content.Context
import android.provider.Settings
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.cocode.vcode.ide.core.lsp.model.Hover
import com.cocode.vcode.ide.core.lsp.model.ParameterInformation
import com.cocode.vcode.ide.core.lsp.model.SignatureHelp
import com.cocode.vcode.ide.core.lsp.model.SignatureInformation
import com.cocode.vcode.ide.views.DocumentationPopup
import com.cocode.vcode.ide.views.compose.doc.DeclarationSyntaxHighlighter
import com.cocode.vcode.ide.views.compose.doc.DocMarkdownParser
import com.cocode.vcode.ide.views.compose.doc.DocumentationPopupContent
import com.cocode.vcode.ide.views.compose.doc.DocumentationPopupState
import com.cocode.vcode.ide.views.compose.theme.DarkVCodeColors
import com.cocode.vcode.ide.views.compose.theme.LightVCodeColors
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class ComposeDocumentationPopupTest {

    @Test
    fun signatureModeHighlightsActiveAndRestParamsAndCyclesOverloads() {
        val context: Context = RuntimeEnvironment.getApplication()
        val popup = DocumentationPopup(context)
        val anchor = View(context)

        val overload0 = SignatureInformation(
            "log(message: string, ...optionalParams: any[]): void",
            "Logs message to stdout.",
            listOf(
                ParameterInformation("message: string", "Primary text"),
                ParameterInformation("...optionalParams: any[]", "Additional values")
            )
        )
        val overload1 = SignatureInformation(
            "log(data: Record<string, unknown>): void",
            "Logs structured record.",
            listOf(ParameterInformation("data: Record<string, unknown>", "Payload map"))
        )

        // Index 0 active
        val help0 = SignatureHelp(listOf(overload0, overload1), 0, 0)
        popup.showSignature(help0, anchor, 0)
        assertTrue(popup.isShowing())
        assertTrue(popup.isSignatureMode())
        assertEquals(0, popup.getActiveParameterIndex())
        assertEquals(0, popup.getActiveSignatureIndex())
        assertEquals(2, popup.getSignatureCount())
        assertEquals("message: Primary text", popup.getParamDocText())
        assertTrue(popup.getBodyDocText().contains("Logs message to stdout."))

        val header0 = DeclarationSyntaxHighlighter.formatSignatureHeader(overload0, 0, DarkVCodeColors)
        val boldActive0 = header0.spanStyles.filter {
            it.item.color == DarkVCodeColors.accentPrimary && it.item.fontWeight == FontWeight.Bold
        }
        assertEquals(1, boldActive0.size)
        assertEquals("message: string", header0.text.substring(boldActive0[0].start, boldActive0[0].end))

        // Index 1 and ...rest parameter when activeParameter >= lastIndex
        val helpRest = SignatureHelp(listOf(overload0, overload1), 0, 3)
        popup.showSignature(helpRest, anchor, 0)
        assertEquals(1, popup.getActiveParameterIndex())
        val headerRest = DeclarationSyntaxHighlighter.formatSignatureHeader(overload0, 3, DarkVCodeColors)
        val boldActiveRest = headerRest.spanStyles.filter {
            it.item.color == DarkVCodeColors.accentPrimary && it.item.fontWeight == FontWeight.Bold
        }
        assertEquals(1, boldActiveRest.size)
        assertEquals("...optionalParams: any[]", headerRest.text.substring(boldActiveRest[0].start, boldActiveRest[0].end))

        // Overload cycling < 1/2 > -> < 2/2 > -> < 1/2 > at activeParameter = 0
        popup.showSignature(help0, anchor, 0)
        popup.cycleSignatureOverload(1)
        assertEquals(1, popup.getActiveSignatureIndex())
        assertEquals("data: Payload map", popup.getParamDocText())
        assertTrue(popup.getBodyDocText().contains("Logs structured record."))

        popup.cycleSignatureOverload(1)
        assertEquals(0, popup.getActiveSignatureIndex())

        popup.cycleSignatureOverload(-1)
        assertEquals(1, popup.getActiveSignatureIndex())

        // Compose UI renders overload pill & signature cleanly
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val composeView = ComposeView(activity)
        composeView.setContent {
            VCodeTheme(darkTheme = true) {
                DocumentationPopupContent(
                    state = DocumentationPopupState(
                        mode = DocumentationPopup.PopupMode.SIGNATURE,
                        signatures = listOf(overload0, overload1),
                        activeSignatureIndex = 1,
                        activeParameterIndex = 0,
                        paramDocName = "data",
                        paramDocText = "Payload map",
                        bodyMarkdown = "Logs structured record.",
                        isAboveCursor = true,
                        isVisible = true,
                        maxWidthDp = 360.dp
                    ),
                    animationsEnabled = false
                )
            }
        }
        activity.setContentView(composeView)
        composeView.measure(
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.AT_MOST)
        )
        composeView.layout(0, 0, composeView.measuredWidth, composeView.measuredHeight)
        assertTrue(composeView.measuredWidth > 0)
        assertTrue(composeView.measuredHeight > 0)
    }

    @Test
    fun hoverModeExtractsHeaderParsesCodeCardsAndLinksAndPreservesGenerics() {
        val hoverMd = """
            ```typescript
            function parseMap<K, V>(entries: Map<K, V>): Array<K>
            ```

            Parses a `Map<K, V>` into keys with **full** *type* preservation.

            ```javascript
            const keys = parseMap(new Map());
            ```

            @param {Map<K, V>} entries Source map instance
            - Preserves `<div>` and `<K, V>` verbatim

            [MDN Reference](https://developer.mozilla.org/docs/Web/JavaScript/Reference/Global_Objects/Map)
        """.trimIndent()

        val (header, body) = DocMarkdownParser.extractHoverHeaderAndBody(hoverMd)
        assertEquals("function parseMap<K, V>(entries: Map<K, V>): Array<K>", header)
        assertNotNull(body)

        val blocks = DocMarkdownParser.parseBlocks(body)
        assertTrue(blocks.any { it is DocMarkdownParser.Block.CodeBlock })
        assertTrue(blocks.any { it is DocMarkdownParser.Block.JsDocTag && it.tag == "@param" })
        assertTrue(blocks.any { it is DocMarkdownParser.Block.BulletItem })

        val inlineLink = DocMarkdownParser.buildInlineAnnotatedString(
            text = "See `Map<K, V>` on [MDN Reference](https://developer.mozilla.org/docs/Web/JavaScript/Reference/Global_Objects/Map)",
            colors = LightVCodeColors,
            codeFontFamily = FontFamily.Monospace
        )
        assertTrue(inlineLink.text.contains("Map<K, V>"))
        val links = inlineLink.getLinkAnnotations(0, inlineLink.length)
        assertEquals(1, links.size)
        val urlAnnotation = links[0].item as LinkAnnotation.Url
        assertEquals(
            "https://developer.mozilla.org/docs/Web/JavaScript/Reference/Global_Objects/Map",
            urlAnnotation.url
        )

        val context: Context = RuntimeEnvironment.getApplication()
        val popup = DocumentationPopup(context)
        val anchor = View(context)
        popup.showHover(Hover(hoverMd), anchor, 20, 120)
        assertTrue(popup.isShowing())
        assertTrue(popup.isHoverMode())
        assertTrue(popup.getHeaderText().toString().contains("parseMap"))
        assertTrue(popup.getBodyDocText().contains("MDN Reference"))

        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val composeView = ComposeView(activity)
        composeView.setContent {
            VCodeTheme(darkTheme = false) {
                DocumentationPopupContent(
                    state = DocumentationPopupState(
                        mode = DocumentationPopup.PopupMode.HOVER,
                        headerText = header.orEmpty(),
                        bodyMarkdown = body,
                        isAboveCursor = false,
                        isVisible = true,
                        maxWidthDp = 360.dp
                    ),
                    animationsEnabled = false
                )
            }
        }
        activity.setContentView(composeView)
        composeView.measure(
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.AT_MOST)
        )
        composeView.layout(0, 0, composeView.measuredWidth, composeView.measuredHeight)
        assertTrue(composeView.measuredWidth > 0)
        assertTrue(composeView.measuredHeight > 0)
    }

    @Test
    fun hoverModeCyclesMultipleOverloadsAndRendersCounterPill() {
        val context: Context = RuntimeEnvironment.getApplication()
        val popup = DocumentationPopup(context)
        val anchor = View(context)

        val cards = listOf(
            com.cocode.vcode.ide.core.lsp.model.MarkupContent.markdown("```ts\nparse(x: string): number\n```\n\nString overload"),
            com.cocode.vcode.ide.core.lsp.model.MarkupContent.markdown("```ts\nparse(x: string, radix: number): number\n```\n\nRadix overload"),
            com.cocode.vcode.ide.core.lsp.model.MarkupContent.markdown("```ts\nparse(x: number): string\n```\n\nNumber overload")
        )
        val hover = Hover(cards[0], null, cards)
        popup.showHover(hover, anchor, 20, 120)

        assertTrue(popup.isHoverMode())
        assertEquals(3, popup.getHoverOverloadCount())
        assertEquals(0, popup.getActiveHoverOverloadIndex())
        assertTrue(popup.getHeaderText().toString().contains("parse(x: string)"))

        popup.cycleHoverOverload(1)
        assertEquals(1, popup.getActiveHoverOverloadIndex())
        assertTrue(popup.getHeaderText().toString().contains("radix: number"))

        popup.cycleHoverOverload(1)
        assertEquals(2, popup.getActiveHoverloadIndexCompat())
        assertTrue(popup.getHeaderText().toString().contains("parse(x: number)"))

        popup.cycleHoverOverload(1)
        assertEquals(0, popup.getActiveHoverOverloadIndex())
    }

    private fun DocumentationPopup.getActiveHoverloadIndexCompat(): Int = getActiveHoverOverloadIndex()

    @Test
    fun dismissIsLogicallyImmediateReShowWorksAndExitAnimCompletes() {
        val context: Context = RuntimeEnvironment.getApplication()
        Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        val popup = DocumentationPopup(context)
        val anchor = View(context)

        popup.showHover(Hover("### `greet`\n\nHello world"), anchor, 40, 80)
        assertTrue(popup.isShowing())
        assertEquals(DocumentationPopup.PopupMode.HOVER, popup.getCurrentMode())

        // Reduced-motion / Robolectric dismisses synchronously and updates logical state immediately.
        popup.dismiss()
        assertFalse(popup.isShowing())
        assertFalse(popup.isHoverMode())
        assertEquals(DocumentationPopup.PopupMode.NONE, popup.getCurrentMode())

        // Re-show after dismiss restores active state cleanly.
        val sig = SignatureInformation("greet(name: string)", "Greets user", listOf(ParameterInformation("name", "Name")))
        popup.showSignature(SignatureHelp(listOf(sig), 0, 0), anchor, 0)
        assertTrue(popup.isShowing())
        assertTrue(popup.isSignatureMode())

        popup.dismissImmediate()
        assertFalse(popup.isShowing())
        assertEquals(DocumentationPopup.PopupMode.NONE, popup.getCurrentMode())

        // Verify Compose animated exit completion over 110ms.
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val frameClock = BroadcastFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + frameClock)
        val recomposer = Recomposer(scope.coroutineContext)
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            recomposer.runRecomposeAndApplyChanges()
        }
        try {
            var visible by mutableStateOf(true)
            var exitCount = 0
            val composeView = ComposeView(activity)
            composeView.setParentCompositionContext(recomposer)
            composeView.setContent {
                VCodeTheme(darkTheme = true) {
                    DocumentationPopupContent(
                        state = DocumentationPopupState(
                            mode = DocumentationPopup.PopupMode.HOVER,
                            headerText = "const x: number",
                            bodyMarkdown = "Numeric constant",
                            isAboveCursor = true,
                            isVisible = visible
                        ),
                        animationsEnabled = true,
                        onExitAnimationComplete = { exitCount++ }
                    )
                }
            }
            activity.setContentView(composeView)
            composeView.measure(
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.AT_MOST)
            )
            composeView.layout(0, 0, composeView.measuredWidth, composeView.measuredHeight)

            var nanos = 0L
            fun pump(ms: Long = 30L) {
                Snapshot.sendApplyNotifications()
                nanos += ms * 1_000_000L
                frameClock.sendFrame(nanos)
            }

            repeat(15) { pump() }
            assertEquals(0, exitCount)

            visible = false
            pump(16L)
            assertEquals(0, exitCount)
            repeat(6) { pump(30L) }
            assertEquals(1, exitCount)
        } finally {
            recomposer.cancel()
            scope.cancel()
        }
    }
}
