package com.cocode.vcode.ide.views

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.PopupWindow
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cocode.vcode.ide.core.language.api.CompletionRanker
import com.cocode.vcode.ide.core.lsp.model.CompletionItem
import com.cocode.vcode.ide.editor.ui.R
import com.cocode.vcode.ide.views.compose.autocomplete.AutoCompletePopupContent
import com.cocode.vcode.ide.views.compose.autocomplete.AutoCompletePopupState
import com.cocode.vcode.ide.views.compose.popup.ComposePopupViewTreeOwner
import com.cocode.vcode.ide.views.compose.popup.PopupAnimationPolicy
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import com.cocode.vcode.ide.views.util.ViewDisplayUtils
import java.util.Collections
import java.util.Locale

/**
 * Custom completion suggestion overlay for the editor view powered by Jetpack Compose.
 * Uses a lightweight, non-focusable [PopupWindow] hosting a [ComposeView] with bouncy
 * cursor-anchored spring animations, unified code and path rows, CSS color swatches, and
 * zero XML layout inflation or live documentation strips.
 *
 * Supports hardware keyboard navigation via [moveSelection] and [getSelectedItem].
 */
open class AutoCompletePopup {

    fun interface OnItemSelectedListener {
        fun onItemSelected(item: CompletionItem)
    }

    private val context: Context?
    private val popupWindow: PopupWindow?
    private val composeView: ComposeView?
    private val hostContainer: ViewGroup?
    private val viewTreeOwner: ComposePopupViewTreeOwner?
    private val dismissListener: PopupWindow.OnDismissListener
    private val mainHandler = Handler(Looper.getMainLooper())

    private var popupState by mutableStateOf(AutoCompletePopupState())
    private var visibleItems: MutableList<CompletionItem> = ArrayList()
    private var baseItems: MutableList<CompletionItem> = ArrayList()
    private var listener: OnItemSelectedListener? = null
    private var contentInitialized = false

    private var selectedIndex = 0
    private var activeEditorView: View? = null
    private var activeCursorOffset = 0
    private var lastPopupX = 0
    private var lastPopupY = 0
    private var composeContentWidth = 0
    private var composeContentHeight = 0
    private var lastAnchorYTop = 0
    private var lastAnchorYBottom = 0
    private var lastPlacedWidth = 0
    private var lastPlacedHeight = 0
    private var initialShowCursorOffset = 0
    private var initialPrefix = ""
    private var logicallyShowing = false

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
        this.dismissListener = PopupWindow.OnDismissListener {}
    }

    constructor(context: Context) {
        this.context = context
        val owner = ComposePopupViewTreeOwner()
        this.viewTreeOwner = owner

        val cv = ComposeView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        this.composeView = cv

        this.dismissListener = PopupWindow.OnDismissListener {
            mainHandler.removeCallbacks(forcedExitDismissRunnable)
            logicallyShowing = false
            activeEditorView = null
            selectedIndex = 0
            composeContentWidth = 0
            composeContentHeight = 0
            lastPlacedWidth = 0
            lastPlacedHeight = 0
            popupState = popupState.copy(isVisible = false)
            owner.onDismiss()
        }

        val container = owner.createPopupHostContainer(context, cv)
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
        pw.setOnDismissListener(dismissListener)
        this.popupWindow = pw
    }

    open fun getDismissListener(): PopupWindow.OnDismissListener = dismissListener

    open fun getActiveEditorView(): View? = activeEditorView

    open fun getPopupWindow(): PopupWindow? = popupWindow

    open fun show(
        items: List<CompletionItem>?,
        editorView: View?,
        cursorOffset: Int
    ) {
        mainHandler.removeCallbacks(forcedExitDismissRunnable)
        this.activeEditorView = editorView
        this.activeCursorOffset = cursorOffset
        this.initialShowCursorOffset = cursorOffset
        this.initialPrefix = if (editorView is CodeEditText) {
            editorView.getWordBeforeCursor()
        } else {
            ""
        }

        if (items == null || items.isEmpty()) {
            this.baseItems = ArrayList()
            dismiss()
            return
        }

        val normalizedItems = ArrayList<CompletionItem>(items.size)
        for (item in items) {
            if (item.initialReplaceLength < 0 && item.replaceLength >= 0) {
                item.initialReplaceLength = item.replaceLength
            }
            if (item.initialSortScore < 0 && item.sortScore >= 0) {
                item.initialSortScore = item.sortScore
            }
            normalizedItems.add(item)
        }
        if (normalizedItems.isEmpty()) {
            this.baseItems = ArrayList()
            dismiss()
            return
        }

        this.baseItems = ArrayList(normalizedItems)
        this.visibleItems = ArrayList(normalizedItems)
        this.selectedIndex = 0
        this.logicallyShowing = true

        repositionPopup(editorView, cursorOffset, activePrefixOverride = initialPrefix)
    }

    open fun show(
        items: List<CompletionItem>?,
        editorView: View?,
        cursorOffset: Int,
        prefix: String?
    ) {
        show(items, editorView, cursorOffset)
        if (prefix != null) {
            this.initialPrefix = prefix
            if (isShowing()) {
                popupState = popupState.copy(activePrefix = prefix)
            }
        }
    }

    /**
     * Appends deferred (Tier 2) project completion items to the active popup
     * without resetting the user's scroll position or selected index.
     */
    open fun appendItems(newItems: List<CompletionItem>?) {
        if (newItems == null || newItems.isEmpty() || !isShowing()) {
            return
        }

        val existingBaseLabels = HashSet<String>(baseItems.size * 2)
        for (existing in baseItems) {
            existingBaseLabels.add(existing.label)
        }
        val existingVisibleLabels = HashSet<String>(visibleItems.size * 2)
        for (existing in visibleItems) {
            existingVisibleLabels.add(existing.label)
        }

        var visibleChanged = false
        for (item in newItems) {
            if (item.initialReplaceLength < 0 && item.replaceLength >= 0) {
                item.initialReplaceLength = item.replaceLength
            }
            if (item.initialSortScore < 0 && item.sortScore >= 0) {
                item.initialSortScore = item.sortScore
            }
            if (existingBaseLabels.add(item.label)) {
                baseItems.add(item)
            }
            if (existingVisibleLabels.add(item.label)) {
                visibleItems.add(item)
                visibleChanged = true
            }
        }

        if (visibleChanged && activeEditorView != null) {
            repositionPopup(activeEditorView, activeCursorOffset)
        }
    }

    open fun filterAndRank(currentPrefix: String?): Boolean {
        return filterAndRank(currentPrefix, activeCursorOffset)
    }

    open fun filterAndRank(currentPrefix: String?, cursorOffset: Int): Boolean {
        if (!isShowing() || baseItems.isEmpty()) {
            return false
        }
        this.activeCursorOffset = cursorOffset
        val filtered = filterAndRankItems(
            baseItems,
            currentPrefix,
            initialPrefix,
            cursorOffset,
            initialShowCursorOffset
        )

        if (filtered.isEmpty()) {
            // Case B: Keep the popup open while authoritative async results resolve.
            return false
        }

        selectedIndex = 0
        visibleItems = ArrayList(filtered)
        repositionPopup(activeEditorView, activeCursorOffset, activePrefixOverride = currentPrefix ?: "")
        return true
    }

    open fun getBaseItems(): List<CompletionItem> = Collections.unmodifiableList(baseItems)

    open fun getBaseItemCount(): Int = baseItems.size

    open fun getVisibleItems(): List<CompletionItem> = Collections.unmodifiableList(visibleItems)

    open fun getVisibleItemCount(): Int = visibleItems.size

    open fun getSelectedIndex(): Int = selectedIndex

    open fun setSelectedIndex(index: Int) {
        if (visibleItems.isEmpty()) return
        val clamped = index.coerceIn(0, visibleItems.lastIndex)
        if (clamped != selectedIndex) {
            selectedIndex = clamped
            popupState = popupState.copy(selectedIndex = clamped)
        }
    }

    open fun getInitialPrefix(): String = initialPrefix

    open fun getInitialShowCursorOffset(): Int = initialShowCursorOffset

    open fun getLastPopupX(): Int = lastPopupX

    open fun getLastPopupY(): Int = lastPopupY

    open fun isShowing(): Boolean = logicallyShowing && (popupWindow?.isShowing == true)

    open fun dismiss() {
        logicallyShowing = false
        activeEditorView = null
        selectedIndex = 0
        initialPrefix = ""
        initialShowCursorOffset = 0
        baseItems.clear()

        val pw = popupWindow ?: return
        if (!pw.isShowing) {
            visibleItems.clear()
            popupState = AutoCompletePopupState(isVisible = false)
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
        logicallyShowing = false
        activeEditorView = null
        selectedIndex = 0
        initialPrefix = ""
        initialShowCursorOffset = 0
        baseItems.clear()
        visibleItems.clear()
        popupState = AutoCompletePopupState(isVisible = false)
        finalizePopupWindowDismiss()
    }

    open fun updatePosition() {
        val editor = activeEditorView
        if (!isShowing() || editor == null) {
            return
        }
        var offset = activeCursorOffset
        if (editor is CodeEditText) {
            val docLen = editor.getContent().totalLength()
            offset = offset.coerceIn(0, docLen)
        }
        repositionPopup(editor, offset)
    }

    /**
     * Moves the keyboard selection highlight up or down.
     *
     * @param direction +1 for down, -1 for up
     */
    open fun moveSelection(direction: Int) {
        val count = visibleItems.size
        if (count == 0) return
        val newIndex = (selectedIndex + direction).coerceIn(0, count - 1)
        if (newIndex != selectedIndex) {
            selectedIndex = newIndex
            popupState = popupState.copy(selectedIndex = newIndex)
        }
    }

    open fun getSelectedItem(): CompletionItem? {
        if (selectedIndex in visibleItems.indices) {
            return visibleItems[selectedIndex]
        }
        return visibleItems.firstOrNull()
    }

    open fun setOnItemSelectedListener(listener: OnItemSelectedListener?) {
        this.listener = listener
    }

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
        visibleItems.clear()
        viewTreeOwner?.onDismiss()
    }

    private fun ensureComposeContent(ctx: Context, editorView: View?) {
        val cv = composeView ?: return
        viewTreeOwner?.attach(cv, editorView)
        if (!contentInitialized) {
            contentInitialized = true
            cv.setContent {
                val animate = PopupAnimationPolicy.shouldAnimate(ctx)
                VCodeTheme {
                    AutoCompletePopupContent(
                        state = popupState,
                        animationsEnabled = animate,
                        onItemSelected = { item ->
                            val callback = listener
                            dismiss()
                            callback?.onItemSelected(item)
                        },
                        onExitAnimationComplete = {
                            if (!logicallyShowing) {
                                finalizePopupWindowDismiss()
                            }
                        },
                        onContentSizeChanged = { widthPx, heightPx ->
                            handleComposeSizeChanged(widthPx, heightPx)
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
        if (Math.abs(heightPx - lastPlacedHeight) > 2 ||
            Math.abs(widthPx - lastPlacedWidth) > 2 ||
            (curWinW > 0 && Math.abs(widthPx - curWinW) > 1) ||
            (curWinH > 0 && Math.abs(heightPx - curWinH) > 1)
        ) {
            mainHandler.post {
                val editor = activeEditorView ?: return@post
                if (!isShowing()) return@post
                val ctx = context ?: return@post
                val pw = popupWindow ?: return@post
                val outerPaddingPx = ViewDisplayUtils.dpToPx(ctx, PopupAnimationPolicy.OUTER_PADDING_DP.value)
                val visibleFrame = Rect()
                editor.getWindowVisibleDisplayFrame(visibleFrame)
                val frameTop = if (visibleFrame.height() > 0) visibleFrame.top else 0
                val frameBottom = if (visibleFrame.height() > 0) visibleFrame.bottom else ctx.resources.displayMetrics.heightPixels
                val gapPx = ViewDisplayUtils.dpToPx(ctx, 4f)

                var y = if (popupState.isAboveCursor) {
                    Math.max(frameTop - outerPaddingPx, lastAnchorYTop - heightPx - gapPx + outerPaddingPx)
                } else {
                    lastAnchorYBottom + gapPx - outerPaddingPx
                }
                if (y + heightPx - outerPaddingPx > frameBottom) {
                    y = Math.max(frameTop - outerPaddingPx, frameBottom - heightPx + outerPaddingPx)
                }
                val targetW = if (lastPlacedWidth > 0) lastPlacedWidth else widthPx
                lastPopupY = y
                lastPlacedWidth = targetW
                lastPlacedHeight = heightPx
                pw.update(lastPopupX, y, targetW, heightPx)
            }
        }
    }

    private fun repositionPopup(
        editorView: View?,
        cursorOffset: Int,
        activePrefixOverride: String? = null
    ) {
        val ctx = context ?: return
        val pw = popupWindow ?: return
        if (visibleItems.isEmpty() || editorView == null) {
            return
        }

        val isPathMode = visibleItems.all {
            it.type == CompletionItem.Type.FILE || it.type == CompletionItem.Type.FOLDER
        }
        val rowHeightDp = if (isPathMode) PATH_ROW_HEIGHT_DP else CODE_ROW_HEIGHT_DP

        val density = ctx.resources.displayMetrics.density
        val outerPaddingDp = PopupAnimationPolicy.OUTER_PADDING_DP.value
        val outerPaddingPx = ViewDisplayUtils.dpToPx(ctx, outerPaddingDp)
        val screenWidth = ctx.resources.displayMetrics.widthPixels
        val maxWidth = ctx.resources.getDimensionPixelSize(R.dimen.dialog_max_width)
        val targetMaxWidth = Math.min((screenWidth * 0.92f).toInt(), maxWidth)
        val desiredWidthPx = ViewDisplayUtils.dpToPx(ctx, WIDTH_DP + outerPaddingDp * 2)
        val popupWidth = Math.min(desiredWidthPx, targetMaxWidth)
        pw.width = popupWidth

        val visibleRows = Math.min(visibleItems.size, MAX_VISIBLE_ITEMS)
        val listHeight = visibleRows * ViewDisplayUtils.dpToPx(ctx, rowHeightDp.toFloat())
        var estimatedHeight = listHeight + ViewDisplayUtils.dpToPx(ctx, outerPaddingDp * 2 + BORDER_ALLOWANCE_DP)

        var windowX = 0
        var windowYTop = 0
        var windowYBottom = 0

        if (editorView is CodeEditText) {
            val coords = editorView.getCursorScreenCoords(cursorOffset)
            windowX = coords[0]
            windowYTop = coords[1]
            windowYBottom = coords[2]
        }
        lastAnchorYTop = windowYTop
        lastAnchorYBottom = windowYBottom

        // Offset by outerPaddingPx so the visible Surface aligns with the cursor edge while preserving
        // a 6dp transparent border around the card for shadow blur and spring overshoot headroom.
        var x = windowX - outerPaddingPx
        val visibleFrame = Rect()
        editorView.getWindowVisibleDisplayFrame(visibleFrame)
        val frameTop = if (visibleFrame.height() > 0) visibleFrame.top else 0
        val frameBottom = if (visibleFrame.height() > 0) visibleFrame.bottom else ctx.resources.displayMetrics.heightPixels

        val gapPx = ViewDisplayUtils.dpToPx(ctx, 4f)
        val yBelow = windowYBottom + gapPx - outerPaddingPx
        val yAbove = windowYTop - estimatedHeight - gapPx + outerPaddingPx

        var isAboveCursor = false
        val y: Int
        if (yBelow + estimatedHeight - outerPaddingPx > frameBottom) {
            isAboveCursor = true
            if (yAbove < frameTop - outerPaddingPx) {
                y = frameTop - outerPaddingPx
                estimatedHeight = Math.max(
                    ViewDisplayUtils.dpToPx(ctx, MIN_HEIGHT_DP.toFloat()),
                    windowYTop - frameTop - gapPx + outerPaddingPx * 2
                )
            } else {
                y = yAbove
            }
        } else {
            y = yBelow
            if (y + estimatedHeight - outerPaddingPx > frameBottom) {
                estimatedHeight = Math.max(
                    ViewDisplayUtils.dpToPx(ctx, MIN_HEIGHT_DP.toFloat()),
                    frameBottom - y + outerPaddingPx
                )
            }
        }

        if (x + popupWidth > screenWidth) {
            x = screenWidth - popupWidth
        }
        x = Math.max(0, x)

        val borderPx = ViewDisplayUtils.dpToPx(ctx, BORDER_ALLOWANCE_DP.toFloat())
        val maxListHeightPx = (estimatedHeight - outerPaddingPx * 2 - borderPx).coerceAtLeast(
            ViewDisplayUtils.dpToPx(ctx, rowHeightDp.toFloat())
        )
        val maxListHeightDp = (maxListHeightPx / density).dp

        lastPopupX = x
        lastPopupY = y
        lastPlacedWidth = popupWidth
        lastPlacedHeight = estimatedHeight
        pw.height = ViewGroup.LayoutParams.WRAP_CONTENT

        val resolvedPrefix = activePrefixOverride ?: popupState.activePrefix
        popupState = AutoCompletePopupState(
            items = visibleItems.toList(),
            selectedIndex = selectedIndex.coerceIn(0, visibleItems.lastIndex),
            activePrefix = resolvedPrefix,
            isPathMode = isPathMode,
            isAboveCursor = isAboveCursor,
            isVisible = true,
            maxListHeightDp = maxListHeightDp
        )

        ensureComposeContent(ctx, editorView)
        viewTreeOwner?.onShow()

        if (pw.isShowing) {
            val targetH = if (composeContentHeight > 0) composeContentHeight else estimatedHeight
            pw.update(x, y, popupWidth, targetH)
        } else {
            pw.height = ViewGroup.LayoutParams.WRAP_CONTENT
            pw.showAtLocation(editorView, Gravity.NO_GRAVITY, x, y)
        }
    }

    companion object {
        private const val WIDTH_DP = 292
        private const val MAX_VISIBLE_ITEMS = 5
        private const val CODE_ROW_HEIGHT_DP = 36
        private const val PATH_ROW_HEIGHT_DP = 38
        private const val BORDER_ALLOWANCE_DP = 2
        private const val MIN_HEIGHT_DP = 80

        @JvmStatic
        fun filterAndRankItems(
            sourceItems: List<CompletionItem>,
            currentPrefix: String?,
            currentCursorOffset: Int,
            initialShowCursorOffset: Int
        ): List<CompletionItem> {
            return filterAndRankItems(
                sourceItems,
                currentPrefix,
                null,
                currentCursorOffset,
                initialShowCursorOffset
            )
        }

        @JvmStatic
        fun filterAndRankItems(
            sourceItems: List<CompletionItem>,
            currentPrefix: String?,
            initialPrefix: String?,
            currentCursorOffset: Int,
            initialShowCursorOffset: Int
        ): List<CompletionItem> {
            if (sourceItems.isEmpty()) {
                return emptyList()
            }
            for (item in sourceItems) {
                if (item.initialReplaceLength < 0 && item.replaceLength >= 0) {
                    item.initialReplaceLength = item.replaceLength
                }
                if (item.initialSortScore < 0 && item.sortScore >= 0) {
                    item.initialSortScore = item.sortScore
                }
            }

            val prefixLen = currentPrefix?.length ?: 0
            val delta = if (initialPrefix != null) {
                prefixLen - initialPrefix.length
            } else {
                currentCursorOffset - initialShowCursorOffset
            }

            var filtered: MutableList<CompletionItem>
            if (currentPrefix.isNullOrEmpty()) {
                filtered = ArrayList(sourceItems.size)
                for (item in sourceItems) {
                    updateItemReplaceLength(item, 0, delta)
                    val baseScore = if (item.initialSortScore >= 0) item.initialSortScore else 0
                    item.sortScore = baseScore + item.proximityBoost
                    filtered.add(item)
                }
                CompletionRanker.sortByRank(filtered)
                if (filtered.size > CompletionRanker.DEFAULT_MAX_SUGGESTIONS) {
                    filtered = ArrayList(filtered.subList(0, CompletionRanker.DEFAULT_MAX_SUGGESTIONS))
                }
            } else {
                val lowerPrefix = currentPrefix.lowercase(Locale.ROOT)
                filtered = ArrayList()
                for (item in sourceItems) {
                    val score = CompletionRanker.scoreCandidate(item, currentPrefix, lowerPrefix, true)
                    if (score > 0) {
                        updateItemReplaceLength(item, prefixLen, delta)
                        item.sortScore = score + item.proximityBoost
                        filtered.add(item)
                    }
                }
                CompletionRanker.sortByRank(filtered)
                if (filtered.size > CompletionRanker.DEFAULT_MAX_SUGGESTIONS) {
                    filtered = ArrayList(filtered.subList(0, CompletionRanker.DEFAULT_MAX_SUGGESTIONS))
                }
            }
            return filtered
        }

        private fun updateItemReplaceLength(item: CompletionItem, prefixLen: Int, delta: Int) {
            if (item.isSnippetChoice) {
                // REGRESSION GUARD: Do NOT overwrite replaceLength on snippet choice items.
                return
            }
            val extraEdits = item.additionalTextEdits
            if (item.replaceAfterLength > 0 || extraEdits.isNotEmpty()) {
                val initLen = Math.max(0, item.initialReplaceLength)
                item.replaceLength = Math.max(0, initLen + delta)
            } else if (item.insertText != null && item.insertText.startsWith("<") && item.initialReplaceLength > 0) {
                val initLen = Math.max(0, item.initialReplaceLength)
                item.replaceLength = Math.max(0, initLen + delta)
            } else if (hasLeadingDelimiterReplace(item, prefixLen)) {
                val initLen = Math.max(0, item.initialReplaceLength)
                item.replaceLength = Math.max(0, initLen + delta)
            } else {
                item.replaceLength = prefixLen
            }
        }

        private fun hasLeadingDelimiterReplace(item: CompletionItem, prefixLen: Int): Boolean {
            if (item.initialReplaceLength <= prefixLen) {
                return false
            }
            val insert = item.effectiveInsertText ?: return false
            if (insert.isEmpty()) {
                return false
            }
            val first = insert[0]
            return first == '.' || first == '#' || first == '@' || first == '&' || first == '<'
        }
    }
}
