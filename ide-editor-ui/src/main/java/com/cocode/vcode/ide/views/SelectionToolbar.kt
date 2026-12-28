package com.cocode.vcode.ide.views

import android.content.ClipboardManager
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import com.cocode.vcode.ide.editor.ui.R
import com.cocode.vcode.ide.views.compose.popup.ComposePopupViewTreeOwner
import com.cocode.vcode.ide.views.compose.popup.PopupAnimationPolicy
import com.cocode.vcode.ide.views.compose.selection.SelectionToolbarContent
import com.cocode.vcode.ide.views.compose.selection.SelectionToolbarState
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import com.cocode.vcode.ide.views.util.ViewDisplayUtils

/**
 * Floating Jetpack Compose selection pill toolbar hosted inside [BouncyPopupSurface]
 * and a non-focusable [PopupWindow]. Follows text selections and cursor long-presses,
 * and anchors its overflow [CustomPopupMenu] to the `More` trigger bounds.
 */
class SelectionToolbar(private val context: Context) {

    private var viewTreeOwner: ComposePopupViewTreeOwner? = null
    private var composeView: ComposeView? = null
    private var hostContainer: ViewGroup? = null
    private var popupWindow: PopupWindow? = null
    private val clipboardManager: ClipboardManager? =
        context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var toolbarState by mutableStateOf(SelectionToolbarState())
    private var contentInitialized = false
    private var editor: CodeEditText? = null

    private var moreMenuPopup: PopupWindow? = null
    private var moreMenu: CustomPopupMenu? = null
    private val moreAnchorRect = Rect()
    private var onTourAvailabilityChanged: ((Boolean) -> Unit)? = null
    private var tourSuspended = false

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

    private fun ensurePopupInitialized(): PopupWindow {
        popupWindow?.let { return it }
        val owner = ComposePopupViewTreeOwner()
        val cv = ComposeView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val container = owner.createPopupHostContainer(context, cv, matchParentWidth = false)
        val pw = PopupWindow(
            container,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            false
        ).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            isOutsideTouchable = false
            isFocusable = false
            isClippingEnabled = false
            elevation = 0f
            // Instant window dismissal avoids Android 15 HWUI/Vulkan transition races; Compose handles motion.
            animationStyle = 0
            setOnDismissListener {
                mainHandler.removeCallbacks(forcedExitDismissRunnable)
                logicallyVisible = false
                composeContentWidth = 0
                composeContentHeight = 0
                lastPlacedWidth = 0
                lastPlacedHeight = 0
                if (!tourSuspended) {
                    moreAnchorRect.setEmpty()
                }
                toolbarState = toolbarState.copy(isVisible = false)
                owner.onDismiss()
                if (!tourSuspended) {
                    onTourAvailabilityChanged?.invoke(false)
                }
            }
        }
        viewTreeOwner = owner
        composeView = cv
        hostContainer = container
        popupWindow = pw
        return pw
    }

    fun getPopupWindow(): PopupWindow = ensurePopupInitialized()

    /**
     * Binds this toolbar to an editor. Must be called before [show].
     */
    fun bindEditor(editor: CodeEditText?) {
        this.editor = editor
    }

    private fun checkHasPasteData(): Boolean {
        val cm = clipboardManager ?: return false
        return try {
            if (!cm.hasPrimaryClip()) return false
            val clip = cm.primaryClip
            if (clip == null || clip.itemCount == 0) return false
            val text = clip.getItemAt(0).coerceToText(context)
            text != null && text.isNotEmpty()
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Shows or repositions the floating toolbar. Safe to call repeatedly.
     */
    fun show() {
        val ed = editor ?: return
        if (ed.isSnippetSessionActive) {
            hide()
            return
        }

        val hasPasteData = checkHasPasteData()
        val hasSelection = ed.hasSelection()
        val isAllSelected = ed.isAllSelected
        val docLength = ed.length()
        val readOnly = ed.isReadOnly

        val showCut = hasSelection && !readOnly
        val showCopy = hasSelection
        val showPaste = hasPasteData && !readOnly
        val showSelectAll = if (hasSelection) !isAllSelected else docLength > 0
        val showMore = !readOnly && (hasSelection || docLength > 0)

        if (!showCut && !showCopy && !showPaste && !showSelectAll && !showMore) {
            hide()
            return
        }

        mainHandler.removeCallbacks(forcedExitDismissRunnable)
        logicallyVisible = true
        toolbarState = toolbarState.copy(
            showCut = showCut,
            showCopy = showCopy,
            showPaste = showPaste,
            showSelectAll = showSelectAll,
            showMore = showMore,
            isVisible = true
        )

        updatePosition()
        onTourAvailabilityChanged?.invoke(showMore)
    }

    fun hide() {
        if (tourSuspended) {
            return
        }
        onTourAvailabilityChanged?.invoke(false)
        dismissMoreMenu(immediate = false)
        logicallyVisible = false
        val pw = popupWindow
        if (pw == null || !pw.isShowing) {
            toolbarState = toolbarState.copy(isVisible = false)
            viewTreeOwner?.onDismiss()
            return
        }
        if (!PopupAnimationPolicy.shouldAnimate(context)) {
            finalizePopupWindowDismiss()
            toolbarState = toolbarState.copy(isVisible = false)
            return
        }
        toolbarState = toolbarState.copy(isVisible = false)
        mainHandler.removeCallbacks(forcedExitDismissRunnable)
        mainHandler.postDelayed(forcedExitDismissRunnable, PopupAnimationPolicy.EXIT_SAFETY_TIMEOUT_MS)
    }

    /**
     * Synchronously dismisses the toolbar and overflow menu without exit animation.
     */
    fun hideImmediate() {
        tourSuspended = false
        onTourAvailabilityChanged?.invoke(false)
        dismissMoreMenu(immediate = true)
        mainHandler.removeCallbacks(forcedExitDismissRunnable)
        logicallyVisible = false
        toolbarState = SelectionToolbarState(isVisible = false)
        finalizePopupWindowDismiss()
    }

    @JvmOverloads
    fun dismissMoreMenu(immediate: Boolean = false) {
        moreMenu?.let {
            if (immediate) {
                it.dismissImmediate()
            } else {
                it.dismiss()
            }
            moreMenu = null
        }
        if (immediate) {
            moreMenuPopup?.let {
                if (it.isShowing) {
                    it.dismiss()
                }
            }
        }
        moreMenuPopup = null
    }

    fun isMoreMenuShowing(): Boolean {
        return (moreMenu?.isShowing() == true) || (moreMenuPopup?.isShowing == true)
    }

    fun getMoreMenuPopup(): PopupWindow? = moreMenuPopup

    fun getMoreMenu(): CustomPopupMenu? = moreMenu

    fun setOnTourAvailabilityChangedListener(listener: ((Boolean) -> Unit)?) {
        onTourAvailabilityChanged = listener
    }

    fun getMoreAnchorBounds(): RectF? {
        if (!isVisible() || !toolbarState.showMore || moreAnchorRect.isEmpty) {
            return null
        }
        return RectF(moreAnchorRect)
    }

    fun getPopupContentViewForTour(): View? {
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
     * Dismisses the real [PopupWindow] while an in-window mirror bitmap represents the toolbar
     * underneath Focora's spotlight overlay, keeping selection state intact.
     */
    fun suspendForTour() {
        tourSuspended = true
        dismissMoreMenu(immediate = true)
        mainHandler.removeCallbacks(forcedExitDismissRunnable)
        val pw = popupWindow
        if (pw != null && pw.isShowing) {
            pw.dismiss()
        }
        viewTreeOwner?.onDismiss()
    }

    /**
     * Clears suspended state and re-shows the interactive [PopupWindow] if the editor still has
     * an active writable selection.
     */
    fun resumeAfterTour() {
        if (!tourSuspended) {
            return
        }
        tourSuspended = false
        val ed = editor ?: return
        if (ed.isAttachedToWindow && ed.hasSelection() && !ed.isReadOnly) {
            show()
        }
    }

    /**
     * Clears suspended state without re-showing (used during tab switch or Activity teardown).
     */
    fun clearTourSuspend() {
        tourSuspended = false
    }

    fun isVisible(): Boolean = logicallyVisible && (popupWindow?.isShowing == true)

    fun isActionVisible(action: String?): Boolean {
        if (!isVisible() || action == null) return false
        return when (action.lowercase()) {
            "cut" -> toolbarState.showCut
            "copy" -> toolbarState.showCopy
            "paste" -> toolbarState.showPaste
            "selectall" -> toolbarState.showSelectAll
            "more" -> toolbarState.showMore
            else -> false
        }
    }

    fun performAction(action: String?): Boolean {
        if (!isActionVisible(action) || action == null) return false
        val ed = editor ?: return false
        return when (action.lowercase()) {
            "cut" -> {
                if (ed.isReadOnly) return false
                ed.cutSelection()
                hide()
                true
            }
            "copy" -> {
                ed.copySelection()
                hide()
                true
            }
            "paste" -> {
                if (ed.isReadOnly) return false
                ed.paste()
                hide()
                true
            }
            "selectall" -> {
                ed.selectAll()
                show()
                true
            }
            "more" -> {
                if (ed.isReadOnly) return false
                toggleMoreMenu()
                true
            }
            else -> false
        }
    }

    fun getLastPopupX(): Int = lastPopupX

    fun getLastPopupY(): Int = lastPopupY

    fun isAboveCursor(): Boolean = toolbarState.isAboveCursor

    fun getPopupWindowWidth(): Int =
        if (isVisible()) ComposePopupViewTreeOwner.resolveWindowSize(popupWindow, composeView, hostContainer, horizontal = true) else 0

    fun getPopupWindowHeight(): Int =
        if (isVisible()) ComposePopupViewTreeOwner.resolveWindowSize(popupWindow, composeView, hostContainer, horizontal = false) else 0

    fun getComposeContentWidth(): Int = if (isVisible()) composeContentWidth else 0

    fun getComposeContentHeight(): Int = if (isVisible()) composeContentHeight else 0

    fun isClippedRight(): Boolean {
        val cw = getComposeContentWidth()
        val pwW = getPopupWindowWidth()
        return cw > 0 && pwW > 0 && cw > pwW
    }

    fun isClippedBottom(): Boolean {
        val ch = getComposeContentHeight()
        val pwH = getPopupWindowHeight()
        return ch > 0 && pwH > 0 && ch > pwH
    }

    private fun ensureComposeContent(anchor: View) {
        ensurePopupInitialized()
        val cv = composeView ?: return
        viewTreeOwner?.attach(cv, anchor)
        if (!contentInitialized) {
            contentInitialized = true
            cv.setContent {
                val animate = PopupAnimationPolicy.shouldAnimate(context)
                VCodeTheme {
                    SelectionToolbarContent(
                        state = toolbarState,
                        animationsEnabled = animate,
                        onActionClick = { action -> performAction(action) },
                        onMoreAnchorBoundsChanged = { left, top, right, bottom ->
                            moreAnchorRect.set(left, top, right, bottom)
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
        moreAnchorRect.setEmpty()
        val pw = popupWindow
        if (pw != null && pw.isShowing) {
            pw.dismiss()
        }
        viewTreeOwner?.onDismiss()
    }

    private fun updatePosition() {
        val ed = editor ?: return
        if (!logicallyVisible) return

        val selStart = ed.selectionStart
        val selEnd = ed.selectionEnd
        if (selStart == -1 || selEnd == -1) {
            hide()
            return
        }

        dismissMoreMenu()

        val density = context.resources.displayMetrics.density
        val screenW = context.resources.displayMetrics.widthPixels
        val outerPaddingPx = ViewDisplayUtils.dpToPx(context, PopupAnimationPolicy.OUTER_PADDING_DP.value)
        val maxWidth = context.resources.getDimensionPixelSize(R.dimen.dialog_max_width)
        val maxAllowedContentWidth = Math.min((screenW * 0.92f).toInt(), maxWidth)
        val maxAllowedPopupWidth = maxAllowedContentWidth + outerPaddingPx * 2
        val maxWidthDp = (maxAllowedContentWidth / density).dp

        if (toolbarState.maxWidthDp != maxWidthDp) {
            toolbarState = toolbarState.copy(maxWidthDp = maxWidthDp)
        }

        ensureComposeContent(ed)
        viewTreeOwner?.onShow()
        val pw = popupWindow ?: return

        val initialWidth = if (pw.isShowing && composeContentWidth > 0) {
            composeContentWidth
        } else {
            estimateFallbackWidthPx(outerPaddingPx, maxAllowedPopupWidth)
        }
        val initialHeight = if (pw.isShowing && composeContentHeight > 0) {
            composeContentHeight
        } else {
            ViewDisplayUtils.dpToPx(context, PILL_HEIGHT_DP + SURFACE_BORDER_TOTAL_DP) + outerPaddingPx * 2
        }

        applyWindowPlacement(initialWidth, initialHeight, showIfHidden = true)
    }

    private fun applyWindowPlacement(popupWidth: Int, popupHeight: Int, showIfHidden: Boolean) {
        val ed = editor ?: return
        if (!logicallyVisible) return

        val selStart = ed.selectionStart
        val selEnd = ed.selectionEnd
        if (selStart == -1 || selEnd == -1) {
            hide()
            return
        }

        val density = context.resources.displayMetrics.density
        val screenW = context.resources.displayMetrics.widthPixels
        val screenH = context.resources.displayMetrics.heightPixels
        val outerPaddingPx = ViewDisplayUtils.dpToPx(context, PopupAnimationPolicy.OUTER_PADDING_DP.value)
        val margin = ViewDisplayUtils.dpToPx(context, 8f)
        val graceH = ViewDisplayUtils.dpToPx(context, 24f)
        val graceV = ViewDisplayUtils.dpToPx(context, 16f)

        val editorLoc = IntArray(2)
        ed.getLocationInWindow(editorLoc)
        val editorTop = editorLoc[1]
        val editorBottom = editorTop + ed.height

        val firstOffset = Math.min(selStart, selEnd)
        val coords = ed.getCursorScreenCoords(firstOffset)
        var anchorX = coords[0]
        var anchorYTop = coords[1]
        var anchorYBot = coords[2]

        // If the selection start is scrolled off-screen above (e.g. after selectAll()),
        // anchor within the visible editor viewport so the toolbar does not leap off-screen.
        if (ed.isAllSelected || anchorYTop < editorTop) {
            anchorX = screenW / 2
            anchorYTop = Math.max(editorTop, graceV) + (12f * density).toInt()
            anchorYBot = anchorYTop + ed.editorLineHeight
        }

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
        if (yAbove + outerPaddingPx >= Math.max(editorTop, graceV)) {
            y = yAbove
        } else if (yBelow + popupHeight - outerPaddingPx <= Math.min(editorBottom, screenH - graceV)) {
            isAboveCursor = false
            y = yBelow
        } else {
            y = Math.max(yAbove, Math.max(editorTop, graceV) - outerPaddingPx)
        }

        if (y + outerPaddingPx < graceV) {
            y = graceV - outerPaddingPx
        }
        if (y + popupHeight - outerPaddingPx > screenH - graceV) {
            y = Math.max(graceV - outerPaddingPx, screenH - popupHeight - graceV + outerPaddingPx)
        }

        if (toolbarState.isAboveCursor != isAboveCursor) {
            toolbarState = toolbarState.copy(isAboveCursor = isAboveCursor)
        }

        lastPopupX = x
        lastPopupY = y
        lastPlacedWidth = popupWidth
        lastPlacedHeight = popupHeight

        val pw = popupWindow ?: return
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

    private fun toggleMoreMenu() {
        if (isMoreMenuShowing()) {
            dismissMoreMenu()
            return
        }
        onTourAvailabilityChanged?.invoke(false)
        val ed = editor ?: return

        val popup = CustomPopupMenu(context, ed)
        popup.setTokenView(ed)
        popup.setAlignRight(true)
        popup.setOnDismissListener {
            moreMenuPopup = null
            moreMenu = null
        }

        popup.addItem(R.drawable.ic_copy, context.getString(R.string.vcode_cmd_copy_line_up)) {
            editor?.copyLine(true)
            hide()
        }
        popup.addItem(R.drawable.ic_copy, context.getString(R.string.vcode_cmd_copy_line_down)) {
            editor?.copyLine(false)
            hide()
        }

        popup.addDivider()

        popup.addItem(R.drawable.ic_chevron_down, null, 180f, context.getString(R.string.vcode_cmd_move_line_up)) {
            editor?.moveLine(true)
            hide()
        }
        popup.addItem(R.drawable.ic_chevron_down, context.getString(R.string.vcode_cmd_move_line_down)) {
            editor?.moveLine(false)
            hide()
        }

        popup.addDivider()

        popup.addItem(R.drawable.ic_code, context.getString(R.string.vcode_action_comment_uncomment)) {
            editor?.toggleComment()
            hide()
        }
        if (ed.hasSelection()) {
            popup.addItem(R.drawable.ic_wand_magic, context.getString(R.string.vcode_action_format_selection)) {
                editor?.formatSelection()
                hide()
            }
        }

        val outerPaddingPx = ViewDisplayUtils.dpToPx(context, PopupAnimationPolicy.OUTER_PADDING_DP.value)
        val anchorLeft: Int
        val anchorTop: Int
        val anchorRight: Int
        val anchorBottom: Int
        if (!moreAnchorRect.isEmpty) {
            anchorLeft = moreAnchorRect.left
            anchorTop = moreAnchorRect.top
            anchorRight = moreAnchorRect.right
            anchorBottom = moreAnchorRect.bottom
        } else {
            val pillW = if (lastPlacedWidth > 0) lastPlacedWidth else ViewDisplayUtils.dpToPx(context, 220f)
            val pillH = if (lastPlacedHeight > 0) lastPlacedHeight else ViewDisplayUtils.dpToPx(context, PILL_HEIGHT_DP)
            val moreW = ViewDisplayUtils.dpToPx(context, 42f)
            anchorRight = lastPopupX + pillW - outerPaddingPx
            anchorLeft = anchorRight - moreW
            anchorTop = lastPopupY + outerPaddingPx
            anchorBottom = lastPopupY + pillH - outerPaddingPx
        }

        this.moreMenu = popup
        this.moreMenuPopup = popup.getPopupWindow()
        popup.showAtAnchorRect(ed, anchorLeft, anchorTop, anchorRight, anchorBottom)
    }

    private fun estimateFallbackWidthPx(outerPaddingPx: Int, maxPopupW: Int): Int {
        var textCount = 0
        if (toolbarState.showCut) textCount++
        if (toolbarState.showCopy) textCount++
        if (toolbarState.showPaste) textCount++
        if (toolbarState.showSelectAll) textCount++
        val moreWidth = if (toolbarState.showMore) 42f else 0f
        val totalActions = textCount + if (toolbarState.showMore) 1 else 0
        val dividersDp = (totalActions - 1).coerceAtLeast(0) * 1f
        val contentW = ViewDisplayUtils.dpToPx(
            context,
            textCount * ESTIMATED_TEXT_BUTTON_WIDTH_DP + moreWidth + dividersDp + SURFACE_BORDER_TOTAL_DP
        )
        return (contentW + outerPaddingPx * 2).coerceAtMost(maxPopupW)
    }

    companion object {
        private const val ESTIMATED_TEXT_BUTTON_WIDTH_DP = 64f
        private const val PILL_HEIGHT_DP = 38f
        private const val SURFACE_BORDER_TOTAL_DP = 2f
    }
}
