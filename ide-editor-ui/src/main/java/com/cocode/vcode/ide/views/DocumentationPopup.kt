package com.cocode.vcode.ide.views

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.PopupWindow
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import com.cocode.vcode.ide.core.lsp.model.Hover
import com.cocode.vcode.ide.core.lsp.model.SignatureHelp
import com.cocode.vcode.ide.core.lsp.model.SignatureInformation
import com.cocode.vcode.ide.views.compose.doc.DeclarationSyntaxHighlighter
import com.cocode.vcode.ide.views.compose.doc.DocMarkdownParser
import com.cocode.vcode.ide.views.compose.doc.DocumentationPopupContent
import com.cocode.vcode.ide.views.compose.doc.DocumentationPopupState
import com.cocode.vcode.ide.views.compose.popup.ComposePopupViewTreeOwner
import com.cocode.vcode.ide.views.compose.popup.PopupAnimationPolicy
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import com.cocode.vcode.ide.views.util.ViewDisplayUtils

/**
 * Floating Compose-backed popup window for signature hints and hover documentation.
 * Preserves a single non-focusable [PopupWindow] shared across [SignatureHintPopup] and
 * [HoverDocPopup], with syntax-highlighted headers, native markdown cards, and overload cycling.
 */
open class DocumentationPopup {

    enum class PopupMode {
        NONE,
        SIGNATURE,
        HOVER
    }

    private val context: Context?
    private val popupWindow: PopupWindow?
    private val composeView: ComposeView?
    private val hostContainer: ViewGroup?
    private val viewTreeOwner: ComposePopupViewTreeOwner?
    private val intPalette: DeclarationSyntaxHighlighter.IntPalette
    private val mainHandler = Handler(Looper.getMainLooper())

    private var popupState by mutableStateOf(DocumentationPopupState())
    private var contentInitialized = false

    private var currentMode = PopupMode.NONE
    private var logicallyShowing = false
    private var activeAnchorView: View? = null
    private var activeCursorOffset = -1
    private var lastScreenX = 0
    private var lastScreenY = 0
    private var lastPopupX = 0
    private var lastPopupY = 0
    private var composeContentWidth = 0
    private var composeContentHeight = 0
    private var lastPlacedWidth = 0
    private var lastPlacedHeight = 0

    private var activeSignatureHelp: SignatureHelp? = null
    private var activeSignatureIndex = 0
    private var activeParameterIndex = -1
    private var activeHoverOverloads: List<com.cocode.vcode.ide.core.lsp.model.MarkupContent> = emptyList()
    private var activeHoverOverloadIndex = 0
    private var lastHeaderText = ""
    private var lastHeaderSpanned: SpannableStringBuilder = SpannableStringBuilder()
    private var paramDocName = ""
    private var paramDocText = ""
    private var bodyMarkdown = ""

    private val forcedExitDismissRunnable = Runnable {
        if (!logicallyShowing) {
            finalizePopupWindowDismiss()
        }
    }

    @VisibleForTesting
    protected constructor() {
        this.context = null
        this.popupWindow = null
        this.composeView = null
        this.hostContainer = null
        this.viewTreeOwner = null
        this.intPalette = DeclarationSyntaxHighlighter.IntPalette.fromContext(null)
    }

    constructor(context: Context) {
        this.context = context
        this.intPalette = DeclarationSyntaxHighlighter.IntPalette.fromContext(context)
        val owner = ComposePopupViewTreeOwner()
        this.viewTreeOwner = owner

        val cv = ComposeView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        this.composeView = cv

        val container = owner.createPopupHostContainer(context, cv, matchParentWidth = false)
        this.hostContainer = container

        val pw = PopupWindow(
            container,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            false
        )
        pw.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        pw.isOutsideTouchable = false
        pw.isFocusable = false
        pw.isClippingEnabled = false
        pw.elevation = 0f
        // Instant window dismissal avoids Android 15 HWUI/Vulkan transition races; Compose handles motion.
        pw.animationStyle = 0
        pw.setOnDismissListener {
            mainHandler.removeCallbacks(forcedExitDismissRunnable)
            logicallyShowing = false
            currentMode = PopupMode.NONE
            activeAnchorView = null
            activeCursorOffset = -1
            composeContentWidth = 0
            composeContentHeight = 0
            lastPlacedWidth = 0
            lastPlacedHeight = 0
            popupState = popupState.copy(isVisible = false)
            owner.onDismiss()
        }
        this.popupWindow = pw
    }

    open fun showSignature(help: SignatureHelp?, editorView: View?, cursorOffset: Int) {
        if (help == null || help.signatures == null || help.signatures.isEmpty()) {
            dismiss()
            return
        }

        if (editorView is CodeEditText && editorView.isAutoCompleteVisible()) {
            dismiss()
            return
        }

        mainHandler.removeCallbacks(forcedExitDismissRunnable)
        val clampedIdx = help.activeSignature.coerceIn(0, help.signatures.lastIndex)
        if (!bindSignatureState(help, clampedIdx)) {
            dismiss()
            return
        }

        updatePositionForEditor(editorView, cursorOffset)
    }

    open fun showHover(info: Hover?, anchor: View?, screenX: Int, screenY: Int) {
        if (!bindHoverState(info)) {
            return
        }
        updatePositionForCoordinates(anchor, screenX, screenY)
    }

    open fun showHover(info: Hover?, editorView: View?, cursorOffset: Int) {
        if (!bindHoverState(info)) {
            return
        }
        if (editorView is CodeEditText) {
            updatePositionForEditor(editorView, cursorOffset)
        } else {
            updatePositionForCoordinates(editorView, 0, 0)
        }
    }

    open fun formatTypeSnippet(sb: SpannableStringBuilder?, typeStr: String?) {
        DeclarationSyntaxHighlighter.formatTypeSnippetSpannable(sb, typeStr, intPalette)
    }

    open fun highlightDeclarationCode(text: String?): SpannableStringBuilder {
        return DeclarationSyntaxHighlighter.highlightDeclarationSpannable(text, intPalette)
    }

    open fun updatePosition() {
        if (!isShowing() || activeAnchorView == null) {
            return
        }
        val anchor = activeAnchorView ?: return
        if (activeCursorOffset >= 0 && anchor is CodeEditText) {
            val safeOffset = activeCursorOffset.coerceIn(0, anchor.getContent().totalLength())
            updatePositionForEditor(anchor, safeOffset)
        } else {
            updatePositionForCoordinates(anchor, lastScreenX, lastScreenY)
        }
    }

    open fun getLastPopupX(): Int = lastPopupX

    open fun getLastPopupY(): Int = lastPopupY

    open fun getPopupWindowWidth(): Int =
        if (isShowing()) ComposePopupViewTreeOwner.resolveWindowSize(popupWindow, composeView, hostContainer, horizontal = true) else 0

    open fun getPopupWindowHeight(): Int =
        if (isShowing()) ComposePopupViewTreeOwner.resolveWindowSize(popupWindow, composeView, hostContainer, horizontal = false) else 0

    open fun getComposeContentWidth(): Int = if (isShowing()) composeContentWidth else 0

    open fun getComposeContentHeight(): Int = if (isShowing()) composeContentHeight else 0

    open fun isClippedRight(): Boolean {
        val cw = getComposeContentWidth()
        val pwW = getPopupWindowWidth()
        return cw > 0 && pwW > 0 && cw > pwW
    }

    open fun isClippedBottom(): Boolean {
        val ch = getComposeContentHeight()
        val pwH = getPopupWindowHeight()
        return ch > 0 && pwH > 0 && ch > pwH
    }

    open fun dismiss() {
        currentMode = PopupMode.NONE
        logicallyShowing = false
        activeAnchorView = null
        activeCursorOffset = -1

        val pw = popupWindow ?: return
        if (!pw.isShowing) {
            popupState = DocumentationPopupState(isVisible = false)
            viewTreeOwner?.onDismiss()
            return
        }

        if (!PopupAnimationPolicy.shouldAnimate(context)) {
            dismissImmediate()
            return
        }

        popupState = popupState.copy(isVisible = false)
        mainHandler.removeCallbacks(forcedExitDismissRunnable)
        mainHandler.postDelayed(forcedExitDismissRunnable, PopupAnimationPolicy.EXIT_SAFETY_TIMEOUT_MS)
    }

    open fun dismissImmediate() {
        mainHandler.removeCallbacks(forcedExitDismissRunnable)
        currentMode = PopupMode.NONE
        logicallyShowing = false
        activeAnchorView = null
        activeCursorOffset = -1
        popupState = DocumentationPopupState(isVisible = false)
        finalizePopupWindowDismiss()
    }

    open fun isShowing(): Boolean = logicallyShowing && (popupWindow?.isShowing == true)

    open fun isSignatureMode(): Boolean = isShowing() && currentMode == PopupMode.SIGNATURE

    open fun isHoverMode(): Boolean = isShowing() && currentMode == PopupMode.HOVER

    open fun getCurrentMode(): PopupMode = currentMode

    open fun getHeaderText(): CharSequence = lastHeaderSpanned

    open fun getParamDocText(): String {
        if (paramDocText.isEmpty()) return ""
        return if (paramDocName.isNotEmpty()) "$paramDocName: $paramDocText" else paramDocText
    }

    open fun getBodyDocText(): String = DocMarkdownParser.toPlainBodyText(bodyMarkdown)

    open fun getActiveParameterIndex(): Int = if (isSignatureMode()) activeParameterIndex else -1

    open fun getActiveSignatureIndex(): Int = if (isSignatureMode()) activeSignatureIndex else -1

    open fun getSignatureCount(): Int {
        return if (isSignatureMode()) activeSignatureHelp?.signatures?.size ?: 0 else 0
    }

    open fun getHoverOverloadCount(): Int {
        return if (isHoverMode()) activeHoverOverloads.size else 0
    }

    open fun getActiveHoverOverloadIndex(): Int = if (isHoverMode()) activeHoverOverloadIndex else -1

    open fun cycleHoverOverload(delta: Int) {
        if (!isHoverMode() || activeHoverOverloads.size <= 1) return
        val count = activeHoverOverloads.size
        val nextIdx = ((activeHoverOverloadIndex + delta) % count + count) % count
        activeHoverOverloadIndex = nextIdx
        val rawMarkdown = activeHoverOverloads[nextIdx].value?.trim().orEmpty()
        val (headerText, docMarkdown) = DocMarkdownParser.extractHoverHeaderAndBody(rawMarkdown)
        lastHeaderText = headerText.orEmpty()
        lastHeaderSpanned = if (!headerText.isNullOrEmpty()) {
            highlightDeclarationCode(headerText)
        } else {
            SpannableStringBuilder()
        }
        bodyMarkdown = docMarkdown
        updatePosition()
    }

    open fun cycleSignatureOverload(delta: Int) {
        val help = activeSignatureHelp ?: return
        if (!isSignatureMode() || help.signatures.size <= 1) return
        val count = help.signatures.size
        val nextIdx = ((activeSignatureIndex + delta) % count + count) % count
        if (bindSignatureState(help, nextIdx)) {
            updatePosition()
        }
    }

    private fun bindSignatureState(help: SignatureHelp, sigIndex: Int): Boolean {
        val activeSig: SignatureInformation = help.signatures[sigIndex]
        val resolvedActiveParam = if (activeSig.activeParameter >= 0) {
            activeSig.activeParameter
        } else {
            help.activeParameter
        }

        currentMode = PopupMode.SIGNATURE
        logicallyShowing = true
        activeSignatureHelp = help
        activeSignatureIndex = sigIndex

        val params = activeSig.parameters
        val effectiveParamIdx = when {
            params.isEmpty() || resolvedActiveParam < 0 -> -1
            resolvedActiveParam < params.size -> resolvedActiveParam
            params.last().label.trim().startsWith("...") -> params.lastIndex
            else -> -1
        }
        activeParameterIndex = effectiveParamIdx

        lastHeaderSpanned = DeclarationSyntaxHighlighter.formatSignatureHeaderSpannable(
            activeSig,
            resolvedActiveParam,
            intPalette
        )
        lastHeaderText = lastHeaderSpanned.toString()

        var resolvedParamName = ""
        var resolvedParamDoc = ""
        if (effectiveParamIdx in params.indices) {
            val activeParam = params[effectiveParamIdx]
            val docText = activeParam.getDocumentationText()
            if (!docText.isNullOrBlank()) {
                var pName = activeParam.label.trim()
                val colonIdx = pName.indexOf(':')
                if (colonIdx >= 0) pName = pName.substring(0, colonIdx).trim()
                resolvedParamName = pName
                resolvedParamDoc = docText.trim()
            }
        }
        paramDocName = resolvedParamName
        paramDocText = resolvedParamDoc
        bodyMarkdown = activeSig.getDocumentationText()?.trim().orEmpty()
        return true
    }

    private fun bindHoverState(info: Hover?): Boolean {
        val overloads = info?.overloadContents ?: emptyList()
        val rawMarkdown = overloads.firstOrNull()?.value?.trim() ?: info?.markdownContent?.trim()
        if (rawMarkdown.isNullOrEmpty()) {
            dismiss()
            return false
        }

        mainHandler.removeCallbacks(forcedExitDismissRunnable)
        currentMode = PopupMode.HOVER
        logicallyShowing = true
        activeSignatureHelp = null
        activeSignatureIndex = 0
        activeParameterIndex = -1
        activeHoverOverloads = overloads
        activeHoverOverloadIndex = 0
        paramDocName = ""
        paramDocText = ""

        val (headerText, docMarkdown) = DocMarkdownParser.extractHoverHeaderAndBody(rawMarkdown)
        lastHeaderText = headerText.orEmpty()
        lastHeaderSpanned = if (!headerText.isNullOrEmpty()) {
            highlightDeclarationCode(headerText)
        } else {
            SpannableStringBuilder()
        }
        bodyMarkdown = docMarkdown
        return true
    }

    private fun ensureComposeContent(editorView: View?) {
        val cv = composeView ?: return
        viewTreeOwner?.attach(cv, editorView)
        if (!contentInitialized) {
            contentInitialized = true
            cv.setContent {
                val animate = PopupAnimationPolicy.shouldAnimate(context)
                VCodeTheme {
                    DocumentationPopupContent(
                        state = popupState,
                        animationsEnabled = animate,
                        onCycleOverload = { delta ->
                            if (currentMode == PopupMode.HOVER) {
                                cycleHoverOverload(delta)
                            } else {
                                cycleSignatureOverload(delta)
                            }
                        },
                        onContentSizeChanged = { widthPx, heightPx ->
                            handleComposeSizeChanged(widthPx, heightPx)
                        },
                        onExitAnimationComplete = {
                            if (!logicallyShowing) {
                                finalizePopupWindowDismiss()
                            }
                        }
                    )
                }
            }
        }
    }

    private fun handleComposeSizeChanged(widthPx: Int, heightPx: Int) {
        if (widthPx <= 0 || heightPx <= 0) return
        composeContentWidth = widthPx
        composeContentHeight = heightPx
        if (!isShowing()) return
        val curWinW = getPopupWindowWidth()
        val curWinH = getPopupWindowHeight()
        if (Math.abs(widthPx - lastPlacedWidth) > 1 ||
            Math.abs(heightPx - lastPlacedHeight) > 1 ||
            (curWinW > 0 && Math.abs(widthPx - curWinW) > 1) ||
            (curWinH > 0 && Math.abs(heightPx - curWinH) > 1)
        ) {
            mainHandler.post {
                if (isShowing()) {
                    repositionWithMeasuredSize(composeContentWidth, composeContentHeight)
                }
            }
        }
    }

    private fun finalizePopupWindowDismiss() {
        mainHandler.removeCallbacks(forcedExitDismissRunnable)
        composeContentWidth = 0
        composeContentHeight = 0
        lastPlacedWidth = 0
        lastPlacedHeight = 0
        val pw = popupWindow
        if (pw != null && pw.isShowing) {
            pw.dismiss()
        }
        viewTreeOwner?.onDismiss()
    }

    private fun updatePositionForEditor(editorView: View?, cursorOffset: Int) {
        val anchor = editorView ?: return
        this.activeAnchorView = anchor
        this.activeCursorOffset = cursorOffset

        var windowX = 0
        var windowYTop = 0
        var windowYBottom = 0
        if (anchor is CodeEditText) {
            val coords = anchor.getCursorScreenCoords(cursorOffset)
            windowX = coords[0]
            windowYTop = coords[1]
            windowYBottom = coords[2]
        }

        positionPopup(
            anchor = anchor,
            anchorX = windowX,
            anchorYTop = windowYTop,
            anchorYBottom = windowYBottom,
            spacingDp = EDITOR_SPACING_DP,
            belowExtraDp = 0f
        )
    }

    private fun updatePositionForCoordinates(anchor: View?, screenX: Int, screenY: Int) {
        val targetAnchor = anchor ?: return
        this.activeAnchorView = targetAnchor
        this.activeCursorOffset = -1
        this.lastScreenX = screenX
        this.lastScreenY = screenY

        positionPopup(
            anchor = targetAnchor,
            anchorX = screenX,
            anchorYTop = screenY,
            anchorYBottom = screenY,
            spacingDp = COORD_SPACING_DP,
            belowExtraDp = COORD_BELOW_OFFSET_DP
        )
    }

    private var lastSpacingDp = EDITOR_SPACING_DP
    private var lastBelowExtraDp = 0f
    private var lastAnchorX = 0
    private var lastAnchorYTop = 0
    private var lastAnchorYBottom = 0

    private fun positionPopup(
        anchor: View,
        anchorX: Int,
        anchorYTop: Int,
        anchorYBottom: Int,
        spacingDp: Float,
        belowExtraDp: Float
    ) {
        val ctx = context ?: return
        val pw = popupWindow ?: return

        this.lastAnchorX = anchorX
        this.lastAnchorYTop = anchorYTop
        this.lastAnchorYBottom = anchorYBottom
        this.lastSpacingDp = spacingDp
        this.lastBelowExtraDp = belowExtraDp

        val screenWidth = ctx.resources.displayMetrics.widthPixels
        val density = ctx.resources.displayMetrics.density
        val outerPaddingDp = PopupAnimationPolicy.OUTER_PADDING_DP.value
        val outerPaddingPx = ViewDisplayUtils.dpToPx(ctx, outerPaddingDp)

        val visibleFrame = Rect()
        anchor.getWindowVisibleDisplayFrame(visibleFrame)
        val availableFrameH = if (visibleFrame.height() > 0) visibleFrame.height() else ctx.resources.displayMetrics.heightPixels

        val maxContentWidthPx = Math.min(
            ViewDisplayUtils.dpToPx(ctx, MAX_CONTENT_WIDTH_DP),
            (screenWidth * 0.90f).toInt()
        )
        val minContentWidthPx = Math.min(
            ViewDisplayUtils.dpToPx(ctx, MIN_CONTENT_WIDTH_DP),
            maxContentWidthPx
        )
        val maxContentWidthDp = (maxContentWidthPx / density).dp
        val maxScrollDp = MAX_SCROLL_HEIGHT_DP.coerceAtMost(
            ((availableFrameH - outerPaddingPx * 2) / density - 64f).coerceAtLeast(72f)
        ).dp

        val sigList = activeSignatureHelp?.signatures ?: emptyList()
        popupState = DocumentationPopupState(
            mode = currentMode,
            signatures = sigList,
            activeSignatureIndex = activeSignatureIndex,
            activeParameterIndex = activeParameterIndex.coerceAtLeast(0),
            hoverOverloads = activeHoverOverloads,
            activeHoverOverloadIndex = activeHoverOverloadIndex,
            headerText = lastHeaderText,
            paramDocName = paramDocName,
            paramDocText = paramDocText,
            bodyMarkdown = bodyMarkdown,
            isAboveCursor = true,
            isVisible = true,
            maxWidthDp = maxContentWidthDp,
            maxScrollHeightDp = maxScrollDp
        )

        ensureComposeContent(anchor)
        viewTreeOwner?.onShow()

        val maxPopupWidthPx = maxContentWidthPx + outerPaddingPx * 2
        val minPopupWidthPx = minContentWidthPx + outerPaddingPx * 2

        val initialWidth = if (pw.isShowing && composeContentWidth > 0) {
            composeContentWidth
        } else {
            estimateFallbackWidthPx(ctx, minPopupWidthPx, maxPopupWidthPx)
        }
        val initialHeight = if (pw.isShowing && composeContentHeight > 0) {
            composeContentHeight
        } else {
            estimateFallbackHeightPx(ctx, outerPaddingPx)
        }

        applyWindowPlacement(
            anchor = anchor,
            anchorX = anchorX,
            anchorYTop = anchorYTop,
            anchorYBottom = anchorYBottom,
            spacingDp = spacingDp,
            belowExtraDp = belowExtraDp,
            popupWidth = initialWidth,
            popupHeight = initialHeight,
            showIfHidden = true
        )
    }

    private fun repositionWithMeasuredSize(widthPx: Int, heightPx: Int) {
        val anchor = activeAnchorView ?: return
        if (!isShowing() || widthPx <= 0 || heightPx <= 0) return
        applyWindowPlacement(
            anchor = anchor,
            anchorX = lastAnchorX,
            anchorYTop = lastAnchorYTop,
            anchorYBottom = lastAnchorYBottom,
            spacingDp = lastSpacingDp,
            belowExtraDp = lastBelowExtraDp,
            popupWidth = widthPx,
            popupHeight = heightPx,
            showIfHidden = false
        )
    }

    private fun applyWindowPlacement(
        anchor: View,
        anchorX: Int,
        anchorYTop: Int,
        anchorYBottom: Int,
        spacingDp: Float,
        belowExtraDp: Float,
        popupWidth: Int,
        popupHeight: Int,
        showIfHidden: Boolean
    ) {
        val ctx = context ?: return
        val pw = popupWindow ?: return
        val screenWidth = ctx.resources.displayMetrics.widthPixels
        val outerPaddingPx = ViewDisplayUtils.dpToPx(ctx, PopupAnimationPolicy.OUTER_PADDING_DP.value)

        val visibleFrame = Rect()
        anchor.getWindowVisibleDisplayFrame(visibleFrame)
        val frameTop = if (visibleFrame.height() > 0) visibleFrame.top else 0
        val frameBottom = if (visibleFrame.height() > 0) visibleFrame.bottom else ctx.resources.displayMetrics.heightPixels

        val spacingPx = ViewDisplayUtils.dpToPx(ctx, spacingDp)
        val belowGapPx = if (belowExtraDp > 0f) ViewDisplayUtils.dpToPx(ctx, belowExtraDp) else spacingPx
        val yAbove = anchorYTop - popupHeight - spacingPx + outerPaddingPx
        val yBelow = anchorYBottom + belowGapPx - outerPaddingPx

        var isAboveCursor = true
        var y: Int
        if (yAbove + outerPaddingPx >= frameTop) {
            y = yAbove
        } else if (yBelow + popupHeight - outerPaddingPx <= frameBottom) {
            isAboveCursor = false
            y = yBelow
        } else {
            y = Math.max(frameTop - outerPaddingPx, yAbove)
        }

        if (y + popupHeight - outerPaddingPx > frameBottom) {
            y = Math.max(frameTop - outerPaddingPx, frameBottom - popupHeight + outerPaddingPx)
        }
        if (y + outerPaddingPx < frameTop) {
            y = frameTop - outerPaddingPx
        }

        val marginPx = ViewDisplayUtils.dpToPx(ctx, SCREEN_EDGE_MARGIN_DP)
        var x = anchorX - outerPaddingPx
        if (x + popupWidth - outerPaddingPx > screenWidth - marginPx) {
            x = screenWidth - popupWidth - marginPx + outerPaddingPx
        }
        if (x + outerPaddingPx < marginPx) {
            x = marginPx - outerPaddingPx
        }

        if (popupState.isAboveCursor != isAboveCursor) {
            popupState = popupState.copy(isAboveCursor = isAboveCursor)
        }

        lastPopupX = x
        lastPopupY = y
        lastPlacedWidth = popupWidth
        lastPlacedHeight = popupHeight

        if (pw.isShowing) {
            val targetW = if (composeContentWidth > 0) composeContentWidth else popupWidth
            val targetH = if (composeContentHeight > 0) composeContentHeight else popupHeight
            pw.update(x, y, targetW, targetH)
        } else if (showIfHidden) {
            // Start in WRAP_CONTENT on initial showAtLocation; handleComposeSizeChanged locks exact px next.
            pw.width = ViewGroup.LayoutParams.WRAP_CONTENT
            pw.height = ViewGroup.LayoutParams.WRAP_CONTENT
            pw.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y)
        }
    }

    private fun estimateFallbackWidthPx(ctx: Context, minW: Int, maxW: Int): Int {
        val charCount = maxOf(lastHeaderText.length, paramDocText.length, bodyMarkdown.length.coerceAtMost(60))
        val estimatedContentDp = (charCount * 7.5f + 24f).coerceIn(MIN_CONTENT_WIDTH_DP, MAX_CONTENT_WIDTH_DP)
        val outerDp = PopupAnimationPolicy.OUTER_PADDING_DP.value * 2f
        return ViewDisplayUtils.dpToPx(ctx, estimatedContentDp + outerDp).coerceIn(minW, maxW)
    }

    private fun estimateFallbackHeightPx(ctx: Context, outerPaddingPx: Int): Int {
        var contentDp = 0f
        if (lastHeaderText.isNotEmpty()) {
            contentDp += 36f
        }
        val hasBody = paramDocText.isNotEmpty() || bodyMarkdown.isNotEmpty()
        if (hasBody) {
            contentDp += 1f
            val bodyLines = (if (paramDocText.isNotEmpty()) 2 else 0) +
                bodyMarkdown.lines().size.coerceAtLeast(if (bodyMarkdown.isNotEmpty()) 1 else 0)
            contentDp += (bodyLines * 18f + 16f).coerceAtMost(MAX_SCROLL_HEIGHT_DP)
        }
        return ViewDisplayUtils.dpToPx(ctx, contentDp.coerceAtLeast(36f)) + outerPaddingPx * 2
    }

    companion object {
        private const val MIN_CONTENT_WIDTH_DP = 100f
        private const val MAX_CONTENT_WIDTH_DP = 360f
        private const val MAX_SCROLL_HEIGHT_DP = 160f
        private const val EDITOR_SPACING_DP = 4f
        private const val COORD_SPACING_DP = 8f
        private const val COORD_BELOW_OFFSET_DP = 24f
        private const val SCREEN_EDGE_MARGIN_DP = 8f

        /**
         * Extracts only the simple method or function name from a signature prefix string,
         * stripping receiver objects, chaining dots, `new` keywords, and generic arguments.
         */
        @JvmStatic
        fun extractMethodName(prefix: String?): String =
            DeclarationSyntaxHighlighter.extractMethodName(prefix)
    }
}
