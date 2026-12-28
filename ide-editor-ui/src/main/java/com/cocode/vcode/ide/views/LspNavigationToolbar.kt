package com.cocode.vcode.ide.views

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.PopupWindow
import android.widget.Toast
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import com.cocode.vcode.ide.core.lsp.LspCallback
import com.cocode.vcode.ide.core.lsp.LspEditorBridge
import com.cocode.vcode.ide.core.lsp.SymbolExtractor
import com.cocode.vcode.ide.core.lsp.model.Hover
import com.cocode.vcode.ide.core.lsp.model.LspLocation
import com.cocode.vcode.ide.editor.ui.R
import com.cocode.vcode.ide.views.compose.popup.ComposePopupViewTreeOwner
import com.cocode.vcode.ide.views.compose.popup.PopupAnimationPolicy
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import com.cocode.vcode.ide.views.compose.toolbar.LspNavigationToolbarContent
import com.cocode.vcode.ide.views.compose.toolbar.LspNavigationToolbarState
import com.cocode.vcode.ide.views.util.ViewDisplayUtils

/**
 * Floating Compose pill toolbar shown when the cursor rests on a navigable symbol.
 * Queries the LSP bridge in parallel for definition, references, rename, and hover
 * actions and hosts [LspNavigationToolbarContent] inside a non-focusable [PopupWindow].
 */
open class LspNavigationToolbar {

    interface NavigationListener {
        fun onNavigate(loc: LspLocation)
        fun onShowReferences(refs: List<@JvmSuppressWildcards LspLocation>)
        fun onRenameSymbol(newName: String, locations: List<@JvmSuppressWildcards LspLocation>)
        fun onRequestSymbolRename(currentName: String, locations: List<@JvmSuppressWildcards LspLocation>) {}
    }

    private val context: Context?
    private var popupWindow: PopupWindow? = null
    private var composeView: ComposeView? = null
    private var hostContainer: ViewGroup? = null
    private var viewTreeOwner: ComposePopupViewTreeOwner? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private var toolbarState by mutableStateOf(LspNavigationToolbarState())
    private var contentInitialized = false

    private var editor: CodeEditText? = null
    private var bridge: LspEditorBridge? = null
    private var navigationListener: NavigationListener? = null

    private var cachedDefinition: LspLocation? = null
    private var cachedReferences: List<LspLocation>? = null
    private var cachedRename: List<LspLocation>? = null
    private var cachedHover: Hover? = null
    private val optionAnchorRects = LinkedHashMap<String, RectF>()
    private var onTourAvailabilityChanged: ((Boolean) -> Unit)? = null
    private var tourSuspended = false
    private var suspendedState: LspNavigationToolbarState? = null
    private var suspendedOffset = -1

    private var probeGeneration = 0
    private var currentOffset = -1
    private var logicallyVisible = false
    private var lastPopupX = 0
    private var lastPopupY = 0
    private var composeContentWidth = 0
    private var composeContentHeight = 0
    private var lastPlacedWidth = 0
    private var lastPlacedHeight = 0

    private val forcedExitDismissRunnable = Runnable {
        if (!logicallyVisible) {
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
    }

    constructor(context: Context) {
        this.context = context
    }

    private fun ensurePopupInitialized(): PopupWindow? {
        popupWindow?.let { return it }
        val ctx = context ?: return null
        val owner = ComposePopupViewTreeOwner()
        this.viewTreeOwner = owner

        val cv = ComposeView(ctx).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        this.composeView = cv

        val container = owner.createPopupHostContainer(ctx, cv, matchParentWidth = false)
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
            logicallyVisible = false
            if (!tourSuspended) {
                currentOffset = -1
                optionAnchorRects.clear()
                clearCachedResults()
            }
            composeContentWidth = 0
            composeContentHeight = 0
            lastPlacedWidth = 0
            lastPlacedHeight = 0
            toolbarState = toolbarState.copy(isVisible = false)
            owner.onDismiss()
            if (!tourSuspended) {
                onTourAvailabilityChanged?.invoke(false)
            }
        }
        this.popupWindow = pw
        return pw
    }

    open fun getPopupWindow(): PopupWindow? = ensurePopupInitialized()

    open fun bindEditor(editor: CodeEditText?) {
        this.editor?.setLspNavigationToolbar(null)
        this.editor = editor
        editor?.setLspNavigationToolbar(this)
    }

    open fun bindBridge(bridge: LspEditorBridge?) {
        this.bridge = bridge
    }

    open fun setNavigationListener(listener: NavigationListener?) {
        this.navigationListener = listener
    }

    /**
     * Called when the cursor has been idle. Triggers parallel LSP checks for navigation actions.
     */
    open fun onCursorIdle(flatOffset: Int) {
        val ed = editor ?: return
        val br = bridge ?: return
        if (!br.isLspActive) {
            hide()
            return
        }
        if (flatOffset < 0 || flatOffset > ed.length() || !ed.hasFocus() ||
            ed.hasSelection() ||
            ed.isSignatureHintVisible ||
            ed.isAutoCompleteVisible ||
            ed.isTypingText
        ) {
            hide()
            return
        }

        val myGeneration = ++probeGeneration

        val defChecked = BooleanArray(1)
        val refChecked = BooleanArray(1)
        val renameChecked = BooleanArray(1)
        val hoverChecked = BooleanArray(1)
        val hasDef = BooleanArray(1)
        val hasRef = BooleanArray(1)
        val hasRename = BooleanArray(1)
        val hasHover = BooleanArray(1)

        fun tryPresent() {
            if (defChecked[0] && refChecked[0] && renameChecked[0] && hoverChecked[0]) {
                showIfAvailable(flatOffset, hasDef[0], hasRef[0], hasRename[0], hasHover[0])
            }
        }

        br.requestDefinition(object : LspCallback<LspLocation> {
            override fun onResult(result: LspLocation?) {
                if (myGeneration != probeGeneration || ed.selectionStart != flatOffset) return
                cachedDefinition = result
                hasDef[0] = result != null
                defChecked[0] = true
                tryPresent()
            }

            override fun onError(errorMessage: String?) {
                if (myGeneration != probeGeneration || ed.selectionStart != flatOffset) return
                cachedDefinition = null
                defChecked[0] = true
                tryPresent()
            }
        })

        br.requestReferences(object : LspCallback<List<LspLocation>> {
            override fun onResult(result: List<LspLocation>?) {
                if (myGeneration != probeGeneration || ed.selectionStart != flatOffset) return
                cachedReferences = result
                hasRef[0] = !result.isNullOrEmpty()
                refChecked[0] = true
                tryPresent()
            }

            override fun onError(errorMessage: String?) {
                if (myGeneration != probeGeneration || ed.selectionStart != flatOffset) return
                cachedReferences = null
                refChecked[0] = true
                tryPresent()
            }
        })

        br.requestRename(object : LspCallback<List<LspLocation>> {
            override fun onResult(result: List<LspLocation>?) {
                if (myGeneration != probeGeneration || ed.selectionStart != flatOffset) return
                cachedRename = result
                hasRename[0] = !result.isNullOrEmpty()
                renameChecked[0] = true
                tryPresent()
            }

            override fun onError(errorMessage: String?) {
                if (myGeneration != probeGeneration || ed.selectionStart != flatOffset) return
                cachedRename = null
                renameChecked[0] = true
                tryPresent()
            }
        })

        br.requestHover(object : LspCallback<Hover> {
            override fun onResult(result: Hover?) {
                if (myGeneration != probeGeneration || ed.selectionStart != flatOffset) return
                cachedHover = result
                hasHover[0] = result != null && result.markdownContent.isNotEmpty()
                hoverChecked[0] = true
                tryPresent()
            }

            override fun onError(errorMessage: String?) {
                if (myGeneration != probeGeneration || ed.selectionStart != flatOffset) return
                cachedHover = null
                hoverChecked[0] = true
                tryPresent()
            }
        })
    }

    private fun showIfAvailable(
        flatOffset: Int,
        hasDef: Boolean,
        hasRef: Boolean,
        hasRename: Boolean,
        hasHover: Boolean
    ) {
        if (!hasDef && !hasRef && !hasRename && !hasHover) {
            dismissAndClear()
            return
        }

        val ed = editor
        if (ed == null || !ed.hasFocus() ||
            ed.selectionStart != flatOffset ||
            ed.hasSelection() ||
            ed.isSignatureHintVisible ||
            ed.isAutoCompleteVisible ||
            ed.isTypingText
        ) {
            dismissAndClear()
            return
        }

        mainHandler.removeCallbacks(forcedExitDismissRunnable)
        currentOffset = flatOffset
        logicallyVisible = true
        toolbarState = LspNavigationToolbarState(
            showDefinition = hasDef,
            showReferences = hasRef,
            showRename = hasRename,
            showHover = hasHover,
            isAboveCursor = true,
            isVisible = true
        )

        updatePosition()
        onTourAvailabilityChanged?.invoke(hasDef || hasRef || hasRename || hasHover)
    }

    private fun dismissAndClear() {
        onTourAvailabilityChanged?.invoke(false)
        optionAnchorRects.clear()
        logicallyVisible = false
        currentOffset = -1
        clearCachedResults()

        val pw = popupWindow ?: return
        if (!pw.isShowing) {
            toolbarState = LspNavigationToolbarState(isVisible = false)
            viewTreeOwner?.onDismiss()
            return
        }

        if (!PopupAnimationPolicy.shouldAnimate(context)) {
            finalizePopupWindowDismiss()
            toolbarState = LspNavigationToolbarState(isVisible = false)
            return
        }

        toolbarState = toolbarState.copy(isVisible = false)
        mainHandler.removeCallbacks(forcedExitDismissRunnable)
        mainHandler.postDelayed(forcedExitDismissRunnable, PopupAnimationPolicy.EXIT_SAFETY_TIMEOUT_MS)
    }

    private fun clearCachedResults() {
        cachedDefinition = null
        cachedReferences = null
        cachedRename = null
        cachedHover = null
    }

    open fun hide() {
        if (tourSuspended) {
            return
        }
        probeGeneration++
        dismissAndClear()
    }

    open fun hideImmediate() {
        tourSuspended = false
        suspendedState = null
        suspendedOffset = -1
        onTourAvailabilityChanged?.invoke(false)
        optionAnchorRects.clear()
        probeGeneration++
        mainHandler.removeCallbacks(forcedExitDismissRunnable)
        logicallyVisible = false
        currentOffset = -1
        clearCachedResults()
        toolbarState = LspNavigationToolbarState(isVisible = false)
        finalizePopupWindowDismiss()
    }

    open fun setOnTourAvailabilityChangedListener(listener: ((Boolean) -> Unit)?) {
        onTourAvailabilityChanged = listener
    }

    open fun getOptionAnchorBounds(): List<Pair<String, RectF>> {
        if (!isVisible()) {
            return emptyList()
        }
        val ordered = ArrayList<Pair<String, RectF>>(4)
        for (key in CANONICAL_ACTION_ORDER) {
            if (!isActionVisible(key)) continue
            val rect = optionAnchorRects[key] ?: continue
            if (!rect.isEmpty) {
                ordered.add(key to RectF(rect))
            }
        }
        return ordered
    }

    open fun getPopupContentViewForTour(): View? {
        if (!isVisible()) {
            return null
        }
        val content = popupWindow?.contentView ?: return null
        if (!content.isAttachedToWindow || content.width <= 0 || content.height <= 0) {
            return null
        }
        return content
    }

    /**
     * Dismisses the real [PopupWindow] while an in-window mirror bitmap represents it beneath
     * Focora's overlay, preserving cached LSP actions and anchor rects for clean restoration.
     */
    open fun suspendForTour() {
        tourSuspended = true
        suspendedState = toolbarState
        suspendedOffset = currentOffset
        mainHandler.removeCallbacks(forcedExitDismissRunnable)
        val pw = popupWindow
        if (pw != null && pw.isShowing) {
            pw.dismiss()
        }
        viewTreeOwner?.onDismiss()
    }

    /**
     * Clears suspended state and re-shows the interactive [PopupWindow] if the editor is still
     * attached with no active selection and matching cached LSP results.
     */
    open fun resumeAfterTour() {
        if (!tourSuspended) {
            return
        }
        val savedState = suspendedState
        val savedOffset = suspendedOffset
        tourSuspended = false
        suspendedState = null
        suspendedOffset = -1
        val ed = editor ?: return
        if (savedState != null && savedOffset >= 0 && ed.isAttachedToWindow && !ed.hasSelection()) {
            currentOffset = savedOffset
            logicallyVisible = true
            toolbarState = savedState.copy(isVisible = true)
            updatePosition()
        } else {
            optionAnchorRects.clear()
            clearCachedResults()
            currentOffset = -1
        }
    }

    /**
     * Clears suspended state without re-showing (used on tab switch or Activity teardown).
     */
    open fun clearTourSuspend() {
        tourSuspended = false
        suspendedState = null
        suspendedOffset = -1
    }

    open fun isVisible(): Boolean = logicallyVisible && (popupWindow?.isShowing == true)

    open fun isActionVisible(action: String?): Boolean {
        if (!isVisible() || action == null) return false
        return when (action.lowercase()) {
            "definition" -> toolbarState.showDefinition
            "references" -> toolbarState.showReferences
            "rename" -> toolbarState.showRename
            "hover" -> toolbarState.showHover
            else -> false
        }
    }

    open fun performAction(action: String?): Boolean {
        if (!isActionVisible(action) || action == null) return false
        return when (action.lowercase()) {
            "definition" -> {
                val def = cachedDefinition
                hide()
                val listener = navigationListener
                if (listener != null) {
                    if (def != null) {
                        listener.onNavigate(def)
                    } else if (context != null) {
                        Toast.makeText(context, R.string.vcode_lsp_no_definition_found, Toast.LENGTH_SHORT).show()
                    }
                }
                true
            }
            "references" -> {
                val refs = cachedReferences
                hide()
                val listener = navigationListener
                if (listener != null) {
                    if (!refs.isNullOrEmpty()) {
                        listener.onShowReferences(refs)
                    } else if (context != null) {
                        Toast.makeText(context, R.string.vcode_no_usages_found, Toast.LENGTH_SHORT).show()
                    }
                }
                true
            }
            "rename" -> {
                // Capture offset and rename targets before hide() resets currentOffset to -1.
                val offsetSnapshot = currentOffset
                val locs = cachedRename
                hide()
                val listener = navigationListener
                if (listener != null && !locs.isNullOrEmpty()) {
                    val text = editor?.text?.toString()
                    val currentWord = if (text != null && offsetSnapshot >= 0) {
                        SymbolExtractor.extractWord(text, offsetSnapshot)
                    } else {
                        ""
                    }
                    listener.onRequestSymbolRename(currentWord, locs)
                }
                true
            }
            "hover" -> {
                val hover = cachedHover
                hide()
                if (hover != null) {
                    editor?.showHoverDoc(hover)
                }
                true
            }
            else -> false
        }
    }

    open fun updatePositionIfVisible() {
        if (isVisible()) {
            updatePosition()
        }
    }

    open fun getLastPopupX(): Int = lastPopupX

    open fun getLastPopupY(): Int = lastPopupY

    open fun getPopupWindowWidth(): Int =
        if (isVisible()) ComposePopupViewTreeOwner.resolveWindowSize(popupWindow, composeView, hostContainer, horizontal = true) else 0

    open fun getPopupWindowHeight(): Int =
        if (isVisible()) ComposePopupViewTreeOwner.resolveWindowSize(popupWindow, composeView, hostContainer, horizontal = false) else 0

    open fun getComposeContentWidth(): Int = if (isVisible()) composeContentWidth else 0

    open fun getComposeContentHeight(): Int = if (isVisible()) composeContentHeight else 0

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

    private fun ensureComposeContent(anchor: View) {
        ensurePopupInitialized() ?: return
        val cv = composeView ?: return
        viewTreeOwner?.attach(cv, anchor)
        if (!contentInitialized) {
            contentInitialized = true
            cv.setContent {
                val animate = PopupAnimationPolicy.shouldAnimate(context)
                VCodeTheme {
                    LspNavigationToolbarContent(
                        state = toolbarState,
                        animationsEnabled = animate,
                        onActionClick = { action -> performAction(action) },
                        onActionBoundsChanged = { action, left, top, right, bottom ->
                            optionAnchorRects[action] = RectF(
                                left.toFloat(),
                                top.toFloat(),
                                right.toFloat(),
                                bottom.toFloat()
                            )
                        },
                        onContentSizeChanged = { widthPx, heightPx ->
                            handleComposeSizeChanged(widthPx, heightPx)
                        },
                        onExitAnimationComplete = {
                            if (!logicallyVisible) {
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
        if (!isVisible()) return
        val curWinW = getPopupWindowWidth()
        val curWinH = getPopupWindowHeight()
        if (Math.abs(widthPx - lastPlacedWidth) > 1 ||
            Math.abs(heightPx - lastPlacedHeight) > 1 ||
            (curWinW > 0 && Math.abs(widthPx - curWinW) > 1) ||
            (curWinH > 0 && Math.abs(heightPx - curWinH) > 1)
        ) {
            mainHandler.post {
                if (isVisible()) {
                    applyWindowPlacement(composeContentWidth, composeContentHeight, showIfHidden = false)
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

    private fun updatePosition() {
        val ctx = context ?: return
        val ed = editor ?: return
        if (!logicallyVisible || currentOffset == -1) return

        if (ed.selectionStart != currentOffset ||
            ed.selectionStart != ed.selectionEnd ||
            ed.hasSelection() ||
            ed.isSignatureHintVisible ||
            ed.isAutoCompleteVisible ||
            ed.isTypingText
        ) {
            hide()
            return
        }

        val density = ctx.resources.displayMetrics.density
        val screenW = ctx.resources.displayMetrics.widthPixels
        val outerPaddingPx = ViewDisplayUtils.dpToPx(ctx, PopupAnimationPolicy.OUTER_PADDING_DP.value)
        val maxWidth = ctx.resources.getDimensionPixelSize(R.dimen.dialog_max_width)
        val maxAllowedContentWidth = Math.min((screenW * 0.92f).toInt(), maxWidth)
        val maxAllowedPopupWidth = maxAllowedContentWidth + outerPaddingPx * 2
        val maxWidthDp = (maxAllowedContentWidth / density).dp

        if (toolbarState.maxWidthDp != maxWidthDp) {
            toolbarState = toolbarState.copy(maxWidthDp = maxWidthDp)
        }

        ensurePopupInitialized() ?: return
        ensureComposeContent(ed)
        viewTreeOwner?.onShow()

        val initialWidth = if (popupWindow?.isShowing == true && composeContentWidth > 0) {
            composeContentWidth
        } else {
            estimateFallbackWidthPx(ctx, outerPaddingPx, maxAllowedPopupWidth)
        }
        val initialHeight = if (popupWindow?.isShowing == true && composeContentHeight > 0) {
            composeContentHeight
        } else {
            ViewDisplayUtils.dpToPx(ctx, BUTTON_HEIGHT_DP + SURFACE_BORDER_TOTAL_DP) + outerPaddingPx * 2
        }

        applyWindowPlacement(initialWidth, initialHeight, showIfHidden = true)
    }

    private fun applyWindowPlacement(popupWidth: Int, popupHeight: Int, showIfHidden: Boolean) {
        val ctx = context ?: return
        val pw = popupWindow ?: return
        val ed = editor ?: return
        if (!logicallyVisible || currentOffset == -1) return

        val density = ctx.resources.displayMetrics.density
        val screenW = ctx.resources.displayMetrics.widthPixels
        val outerPaddingPx = ViewDisplayUtils.dpToPx(ctx, PopupAnimationPolicy.OUTER_PADDING_DP.value)
        val visibleFrame = Rect()
        ed.getWindowVisibleDisplayFrame(visibleFrame)
        val frameTop = if (visibleFrame.height() > 0) visibleFrame.top else 0
        val frameBottom = if (visibleFrame.height() > 0) visibleFrame.bottom else ctx.resources.displayMetrics.heightPixels

        val margin = (0.2f * density).toInt()
        val graceH = (24f * density).toInt()
        val graceV = (8f * density).toInt()

        val coords = ed.getCursorScreenCoords(currentOffset)
        val anchorX = coords[0]
        val anchorYTop = coords[1]
        val anchorYBot = coords[2]

        var x = anchorX - (popupWidth / 2)
        if (x + outerPaddingPx < graceH) {
            x = graceH - outerPaddingPx
        }
        if (x + popupWidth - outerPaddingPx > screenW - graceH) {
            x = Math.max(graceH - outerPaddingPx, screenW - popupWidth - graceH + outerPaddingPx)
        }

        val yAbove = anchorYTop - popupHeight - margin + outerPaddingPx
        val yBelow = anchorYBot + margin - outerPaddingPx

        var isAboveCursor = true
        var y: Int
        if (yAbove + outerPaddingPx >= frameTop + graceV) {
            y = yAbove
        } else if (yBelow + popupHeight - outerPaddingPx <= frameBottom - graceV) {
            isAboveCursor = false
            y = yBelow
        } else {
            y = yAbove
        }

        if (y + outerPaddingPx < frameTop + graceV) {
            y = frameTop + graceV - outerPaddingPx
        }
        if (y + popupHeight - outerPaddingPx > frameBottom - graceV) {
            y = Math.max(frameTop + graceV - outerPaddingPx, frameBottom - popupHeight - graceV + outerPaddingPx)
        }

        if (toolbarState.isAboveCursor != isAboveCursor) {
            toolbarState = toolbarState.copy(isAboveCursor = isAboveCursor)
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
            pw.showAtLocation(ed, Gravity.NO_GRAVITY, x, y)
        }
    }

    private fun estimateFallbackWidthPx(ctx: Context, outerPaddingPx: Int, maxPopupW: Int): Int {
        val visibleCount = listOf(
            toolbarState.showDefinition,
            toolbarState.showReferences,
            toolbarState.showRename,
            toolbarState.showHover
        ).count { it }.coerceAtLeast(1)
        val dividersDp = (visibleCount - 1).coerceAtLeast(0) * 1f
        val contentW = ViewDisplayUtils.dpToPx(ctx, visibleCount * BUTTON_WIDTH_DP + dividersDp + SURFACE_BORDER_TOTAL_DP)
        return (contentW + outerPaddingPx * 2).coerceAtMost(maxPopupW)
    }

    companion object {
        private val CANONICAL_ACTION_ORDER = listOf("definition", "references", "rename", "hover")
        private const val BUTTON_WIDTH_DP = 42f
        private const val BUTTON_HEIGHT_DP = 38f
        private const val SURFACE_BORDER_TOTAL_DP = 2f
    }
}
