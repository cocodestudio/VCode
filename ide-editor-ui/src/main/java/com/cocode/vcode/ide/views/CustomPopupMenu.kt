package com.cocode.vcode.ide.views

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.PopupWindow
import androidx.annotation.ColorInt
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.cocode.vcode.ide.editor.ui.R
import com.cocode.vcode.ide.views.compose.menu.CustomPopupMenuContent
import com.cocode.vcode.ide.views.compose.menu.CustomPopupMenuState
import com.cocode.vcode.ide.views.compose.menu.PopupMenuEntry
import com.cocode.vcode.ide.views.compose.menu.QuickActionItem
import com.cocode.vcode.ide.views.compose.popup.ComposePopupViewTreeOwner
import com.cocode.vcode.ide.views.compose.popup.PopupAnimationPolicy
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import com.cocode.vcode.ide.views.util.ViewDisplayUtils

/**
 * Floating Jetpack Compose popup menu hosted inside [BouncyPopupSurface] and a focusable
 * [PopupWindow], supporting action items, reactive toggle switches, dividers, and
 * boundary-safe placement relative to a View or screen-coordinate anchor rectangle.
 */
class CustomPopupMenu(
    private val context: Context,
    private val anchor: View
) {

    /**
     * Callback invoked when a [PopupMenuEntry.ToggleItem] is toggled by the user.
     */
    fun interface OnToggleListener {
        fun onToggle(checked: Boolean)
    }

    private val viewTreeOwner = ComposePopupViewTreeOwner()
    private val composeView: ComposeView
    private val hostContainer: ViewGroup
    private val popupWindow: PopupWindow
    private val mainHandler = Handler(Looper.getMainLooper())

    private val entries = mutableListOf<PopupMenuEntry>()
    private var nextEntryId = 1

    private var tokenView: View? = null
    private var customCardBackgroundColor: Int? = null
    private var customTextColor: Int? = null
    private var customWidthPx: Int = -1
    private var alignRight: Boolean = false
    private var userDismissListener: PopupWindow.OnDismissListener? = null

    private var menuState by mutableStateOf(CustomPopupMenuState())
    private var contentInitialized = false
    private var logicallyVisible = false
    private var allowWindowDismiss = false

    private var lastAnchorRect = Rect()
    private var lastVisibleFrame = Rect()
    private var lastParentView: View? = null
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

    init {
        composeView = ComposeView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        hostContainer = viewTreeOwner.createPopupHostContainer(
            context = context,
            composeView = composeView,
            matchParentWidth = false,
            onDismissKey = { dismiss() }
        )

        popupWindow = object : PopupWindow(
            hostContainer,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            true
        ) {
            override fun dismiss() {
                if (allowWindowDismiss) {
                    super.dismiss()
                } else {
                    // Intercept PopupDecorView's direct dismiss() (phone Back, swipe-back, outside tap)
                    // so BouncyPopupSurface plays its 110ms exit animation before window removal.
                    this@CustomPopupMenu.dismiss()
                }
            }
        }.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            isOutsideTouchable = true
            isFocusable = true
            isClippingEnabled = false
            elevation = 0f
            // Instant window dismissal avoids Android 15 HWUI/Vulkan transition races; Compose handles motion.
            animationStyle = 0
            inputMethodMode = PopupWindow.INPUT_METHOD_NEEDED
            setTouchInterceptor { v, event ->
                val isOutside = event.action == MotionEvent.ACTION_OUTSIDE ||
                    (event.action == MotionEvent.ACTION_DOWN &&
                        (event.x < 0f || event.x >= v.width || event.y < 0f || event.y >= v.height))
                if (isOutside) {
                    this@CustomPopupMenu.dismiss()
                    true
                } else {
                    false
                }
            }
            setOnDismissListener {
                mainHandler.removeCallbacks(forcedExitDismissRunnable)
                logicallyVisible = false
                composeContentWidth = 0
                composeContentHeight = 0
                lastPlacedWidth = 0
                lastPlacedHeight = 0
                menuState = menuState.copy(isVisible = false)
                viewTreeOwner.onDismiss()
                userDismissListener?.onDismiss()
            }
        }
    }

    fun setCardBackgroundColor(colorStateList: ColorStateList?): CustomPopupMenu {
        if (colorStateList != null) {
            customCardBackgroundColor = colorStateList.defaultColor
            menuState = menuState.copy(customCardBackgroundColor = customCardBackgroundColor)
        }
        return this
    }

    fun setCardBackgroundColor(@ColorInt colorInt: Int): CustomPopupMenu {
        customCardBackgroundColor = colorInt
        menuState = menuState.copy(customCardBackgroundColor = colorInt)
        return this
    }

    fun setWidth(widthPx: Int): CustomPopupMenu {
        this.customWidthPx = widthPx
        return this
    }

    fun setAlignRight(alignRight: Boolean): CustomPopupMenu {
        this.alignRight = alignRight
        return this
    }

    fun setTokenView(tokenView: View?): CustomPopupMenu {
        this.tokenView = tokenView
        return this
    }

    fun setTextColor(@ColorInt colorInt: Int): CustomPopupMenu {
        this.customTextColor = colorInt
        menuState = menuState.copy(customTextColor = colorInt)
        return this
    }

    fun setTextColorRes(@ColorRes colorRes: Int): CustomPopupMenu {
        val color = ContextCompat.getColor(context, colorRes)
        this.customTextColor = color
        menuState = menuState.copy(customTextColor = color)
        return this
    }

    fun setOnDismissListener(listener: PopupWindow.OnDismissListener?): CustomPopupMenu {
        this.userDismissListener = listener
        return this
    }

    fun addItem(@DrawableRes iconRes: Int, title: CharSequence?, action: Runnable?): CustomPopupMenu {
        return addItem(iconRes, null, 0f, title, action)
    }

    fun addItem(
        @DrawableRes iconRes: Int,
        @ColorRes iconTintRes: Int,
        title: CharSequence?,
        action: Runnable?
    ): CustomPopupMenu {
        val tint = if (iconTintRes != 0) ContextCompat.getColor(context, iconTintRes) else null
        return addItem(iconRes, tint, 0f, title, action)
    }

    fun addItem(
        @DrawableRes iconRes: Int,
        @ColorRes iconTintRes: Int,
        @ColorRes textColorRes: Int,
        title: CharSequence?,
        action: Runnable?
    ): CustomPopupMenu {
        val iconTint = if (iconTintRes != 0) ContextCompat.getColor(context, iconTintRes) else null
        val textColor = if (textColorRes != 0) ContextCompat.getColor(context, textColorRes) else null
        entries.add(
            PopupMenuEntry.ActionItem(
                id = nextEntryId++,
                iconRes = iconRes,
                iconTintColor = iconTint,
                textColor = textColor,
                rotationDegrees = 0f,
                title = title?.toString().orEmpty(),
                onClick = action?.let { runnable -> { runnable.run() } }
            )
        )
        syncEntriesState()
        return this
    }

    fun addItem(
        @DrawableRes iconRes: Int,
        iconTintColor: Int?,
        rotationDegrees: Float,
        title: CharSequence?,
        action: Runnable?
    ): CustomPopupMenu {
        entries.add(
            PopupMenuEntry.ActionItem(
                id = nextEntryId++,
                iconRes = iconRes,
                iconTintColor = iconTintColor,
                rotationDegrees = rotationDegrees,
                title = title?.toString().orEmpty(),
                onClick = action?.let { runnable -> { runnable.run() } }
            )
        )
        syncEntriesState()
        return this
    }

    @JvmOverloads
    fun addToggleItem(
        @DrawableRes iconRes: Int,
        title: CharSequence?,
        checked: Boolean,
        keepOpenOnToggle: Boolean = true,
        listener: OnToggleListener? = null
    ): CustomPopupMenu {
        return addToggleInternal(iconRes, null, title, checked, keepOpenOnToggle, listener)
    }

    @JvmOverloads
    fun addToggleItem(
        @DrawableRes iconRes: Int,
        @ColorRes iconTintRes: Int,
        title: CharSequence?,
        checked: Boolean,
        keepOpenOnToggle: Boolean = true,
        listener: OnToggleListener? = null
    ): CustomPopupMenu {
        val tint = if (iconTintRes != 0) ContextCompat.getColor(context, iconTintRes) else null
        return addToggleInternal(iconRes, tint, title, checked, keepOpenOnToggle, listener)
    }

    private fun addToggleInternal(
        @DrawableRes iconRes: Int,
        iconTintColor: Int?,
        title: CharSequence?,
        checked: Boolean,
        keepOpenOnToggle: Boolean,
        listener: OnToggleListener?
    ): CustomPopupMenu {
        entries.add(
            PopupMenuEntry.ToggleItem(
                id = nextEntryId++,
                iconRes = iconRes,
                iconTintColor = iconTintColor,
                title = title?.toString().orEmpty(),
                checked = checked,
                keepOpenOnToggle = keepOpenOnToggle,
                onToggle = listener?.let { l -> { newChecked -> l.onToggle(newChecked) } }
            )
        )
        syncEntriesState()
        return this
    }

    fun addDivider(): CustomPopupMenu {
        entries.add(PopupMenuEntry.Divider)
        syncEntriesState()
        return this
    }

    /**
     * Adds a horizontal strip of compact icon-above-label tiles (e.g. Rename, Copy, Cut, Delete).
     */
    fun addQuickActionRow(actions: List<QuickActionItem>): CustomPopupMenu {
        if (actions.isEmpty()) return this
        entries.add(PopupMenuEntry.QuickActionRow(actions))
        syncEntriesState()
        return this
    }

    /**
     * Adds a horizontally scrollable segment switcher chip row (used for compact folder chains)
     * that updates selection in place without dismissing the popup.
     */
    fun addSegmentSwitcherRow(
        segments: List<String>,
        initialSelectedIndex: Int,
        onSegmentSelected: (Int) -> Unit
    ): CustomPopupMenu {
        if (segments.isEmpty()) return this
        val clamped = initialSelectedIndex.coerceIn(0, segments.lastIndex)
        entries.add(PopupMenuEntry.SegmentSwitcherRow(segments, clamped, onSegmentSelected))
        syncEntriesState()
        return this
    }

    /**
     * Adds a Java-friendly single quick-action tile entry helper by wrapping an action callback.
     */
    @JvmOverloads
    fun createQuickAction(
        title: String,
        @DrawableRes iconRes: Int,
        isDestructive: Boolean = false,
        enabled: Boolean = true,
        action: Runnable
    ): QuickActionItem {
        return QuickActionItem(
            id = nextEntryId++,
            title = title,
            iconRes = iconRes,
            isDestructive = isDestructive,
            enabled = enabled,
            onClick = { action.run() }
        )
    }

    /**
     * Adds a row displaying a trailing chevron (and optional status dot) for submenu/sheet navigation.
     */
    @JvmOverloads
    fun addSubmenuItem(
        @DrawableRes iconRes: Int,
        title: CharSequence?,
        @ColorInt statusDotColor: Int? = null,
        action: Runnable?
    ): CustomPopupMenu {
        entries.add(
            PopupMenuEntry.ActionItem(
                id = nextEntryId++,
                iconRes = iconRes,
                title = title?.toString().orEmpty(),
                hasSubmenu = true,
                statusDotColor = statusDotColor,
                onClick = action?.let { runnable -> { runnable.run() } }
            )
        )
        syncEntriesState()
        return this
    }

    fun show() {
        show(anchor)
    }

    fun show(targetAnchor: View) {
        val parentView = resolveParentView(targetAnchor) ?: return
        val anchorLoc = IntArray(2)
        targetAnchor.getLocationOnScreen(anchorLoc)
        val anchorLeft = anchorLoc[0]
        val anchorTop = anchorLoc[1]
        val anchorRight = anchorLeft + targetAnchor.width
        val anchorBottom = anchorTop + targetAnchor.height
        showInternal(parentView, targetAnchor, anchorLeft, anchorTop, anchorRight, anchorBottom)
    }

    /**
     * Shows the popup anchored to an explicit screen-coordinate rectangle using [tokenView]
     * for window token and ViewTree owner resolution (suitable for Compose-rendered anchors).
     */
    fun showAtAnchorRect(
        tokenView: View,
        anchorLeft: Int,
        anchorTop: Int,
        anchorRight: Int,
        anchorBottom: Int
    ) {
        val parentView = resolveParentView(tokenView) ?: return
        showInternal(parentView, tokenView, anchorLeft, anchorTop, anchorRight, anchorBottom)
    }

    private fun showInternal(
        parentView: View,
        fallbackFrameView: View,
        anchorLeft: Int,
        anchorTop: Int,
        anchorRight: Int,
        anchorBottom: Int
    ) {
        val visibleFrame = Rect()
        parentView.getWindowVisibleDisplayFrame(visibleFrame)
        if (visibleFrame.isEmpty || visibleFrame.width() <= 0 || visibleFrame.height() <= 0) {
            fallbackFrameView.getWindowVisibleDisplayFrame(visibleFrame)
        }
        if (visibleFrame.isEmpty || visibleFrame.width() <= 0 || visibleFrame.height() <= 0) {
            val dm = context.resources.displayMetrics
            visibleFrame.set(0, 0, dm.widthPixels, dm.heightPixels)
        }

        val density = context.resources.displayMetrics.density
        val availableWidth = visibleFrame.width()
        val maxWidth = context.resources.getDimensionPixelSize(R.dimen.dialog_max_width)
        val maxAllowedContentWidth = Math.min((availableWidth * 0.92f).toInt(), maxWidth).coerceAtLeast(1)
        val margin = ViewDisplayUtils.dpToPx(context, 4f)
        val maxHeightPx = (visibleFrame.height() - margin * 2).coerceAtLeast(ViewDisplayUtils.dpToPx(context, 120f))

        val exactWidthDp = if (customWidthPx > 0) {
            (Math.min(customWidthPx, maxAllowedContentWidth) / density).dp
        } else {
            null
        }

        lastParentView = parentView
        lastAnchorRect.set(anchorLeft, anchorTop, anchorRight, anchorBottom)
        lastVisibleFrame.set(visibleFrame)

        mainHandler.removeCallbacks(forcedExitDismissRunnable)
        logicallyVisible = true
        menuState = menuState.copy(
            entries = entries.toList(),
            customCardBackgroundColor = customCardBackgroundColor,
            customTextColor = customTextColor,
            minWidthDp = MIN_WIDTH_DP.dp,
            maxWidthDp = (maxAllowedContentWidth / density).dp,
            exactWidthDp = exactWidthDp,
            maxHeightDp = (maxHeightPx / density).dp,
            isVisible = true
        )

        ensureComposeContent(parentView)
        viewTreeOwner.onShow()

        val outerPaddingPx = ViewDisplayUtils.dpToPx(context, PopupAnimationPolicy.OUTER_PADDING_DP.value)
        val initialWidth = if (popupWindow.isShowing && composeContentWidth > 0) {
            composeContentWidth
        } else {
            val contentW = if (customWidthPx > 0) {
                Math.min(customWidthPx, maxAllowedContentWidth)
            } else {
                Math.min(ViewDisplayUtils.dpToPx(context, DEFAULT_ESTIMATED_WIDTH_DP), maxAllowedContentWidth)
            }
            contentW + outerPaddingPx * 2
        }
        val initialHeight = if (popupWindow.isShowing && composeContentHeight > 0) {
            composeContentHeight
        } else {
            estimateFallbackHeightPx(maxHeightPx, outerPaddingPx)
        }

        applyWindowPlacement(initialWidth, initialHeight, showIfHidden = true)
    }

    fun dismiss() {
        val wasLogicallyVisible = logicallyVisible
        logicallyVisible = false
        if (!popupWindow.isShowing) {
            menuState = menuState.copy(isVisible = false)
            viewTreeOwner.onDismiss()
            return
        }
        if (!PopupAnimationPolicy.shouldAnimate(context)) {
            finalizePopupWindowDismiss()
            menuState = menuState.copy(isVisible = false)
            return
        }
        if (!wasLogicallyVisible && !menuState.isVisible) {
            return
        }
        menuState = menuState.copy(isVisible = false)
        mainHandler.removeCallbacks(forcedExitDismissRunnable)
        mainHandler.postDelayed(forcedExitDismissRunnable, PopupAnimationPolicy.EXIT_SAFETY_TIMEOUT_MS)
    }

    fun dismissImmediate() {
        mainHandler.removeCallbacks(forcedExitDismissRunnable)
        logicallyVisible = false
        menuState = menuState.copy(isVisible = false)
        finalizePopupWindowDismiss()
    }

    fun isShowing(): Boolean = logicallyVisible && popupWindow.isShowing

    fun getPopupWindow(): PopupWindow = popupWindow

    fun getEntryCount(): Int = entries.size

    fun getActionTitles(): List<String> = entries.mapNotNull { entry ->
        when (entry) {
            is PopupMenuEntry.ActionItem -> entry.title
            is PopupMenuEntry.ToggleItem -> entry.title
            is PopupMenuEntry.QuickActionRow -> null
            is PopupMenuEntry.SegmentSwitcherRow -> null
            PopupMenuEntry.Divider -> null
        }
    }

    fun performItemClick(index: Int): Boolean {
        val entry = entries.getOrNull(index) as? PopupMenuEntry.ActionItem ?: return false
        handleActionItemClick(entry)
        return true
    }

    fun toggleItem(index: Int): Boolean {
        val entry = entries.getOrNull(index) as? PopupMenuEntry.ToggleItem ?: return false
        handleToggleItemClick(entry, !entry.checked)
        return true
    }

    fun getCustomCardBackgroundColor(): Int? = customCardBackgroundColor

    fun getCustomTextColor(): Int? = customTextColor

    fun isAboveAnchor(): Boolean = menuState.isAboveCursor

    fun getLastPopupX(): Int = lastPopupX

    fun getLastPopupY(): Int = lastPopupY

    fun getPopupWindowWidth(): Int =
        if (isShowing()) ComposePopupViewTreeOwner.resolveWindowSize(popupWindow, composeView, hostContainer, horizontal = true) else 0

    fun getPopupWindowHeight(): Int =
        if (isShowing()) ComposePopupViewTreeOwner.resolveWindowSize(popupWindow, composeView, hostContainer, horizontal = false) else 0

    fun getComposeContentWidth(): Int = if (isShowing()) composeContentWidth else 0

    fun getComposeContentHeight(): Int = if (isShowing()) composeContentHeight else 0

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

    private fun syncEntriesState() {
        menuState = menuState.copy(entries = entries.toList())
    }

    private fun handleActionItemClick(item: PopupMenuEntry.ActionItem) {
        dismiss()
        item.onClick?.invoke()
    }

    private fun handleToggleItemClick(item: PopupMenuEntry.ToggleItem, newChecked: Boolean) {
        val idx = entries.indexOfFirst { it is PopupMenuEntry.ToggleItem && it.id == item.id }
        if (idx >= 0) {
            val updated = item.copy(checked = newChecked)
            entries[idx] = updated
            syncEntriesState()
        }
        if (!item.keepOpenOnToggle) {
            dismiss()
        }
        item.onToggle?.invoke(newChecked)
    }

    private fun ensureComposeContent(anchorView: View) {
        viewTreeOwner.attach(composeView, anchorView)
        if (!contentInitialized) {
            contentInitialized = true
            composeView.setContent {
                val animate = PopupAnimationPolicy.shouldAnimate(context)
                VCodeTheme {
                    CustomPopupMenuContent(
                        state = menuState,
                        animationsEnabled = animate,
                        onActionClick = { item -> handleActionItemClick(item) },
                        onQuickActionClick = { item ->
                            if (item.enabled) {
                                dismiss()
                                item.onClick()
                            }
                        },
                        onToggleClick = { item, newChecked -> handleToggleItemClick(item, newChecked) },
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
                    applyWindowPlacement(composeContentWidth, composeContentHeight, showIfHidden = false)
                }
            }
        }
    }

    private fun applyWindowPlacement(popupWidth: Int, popupHeight: Int, showIfHidden: Boolean) {
        val parentView = lastParentView ?: return
        if (!logicallyVisible) return

        val visibleFrame = lastVisibleFrame
        val outerPaddingPx = ViewDisplayUtils.dpToPx(context, PopupAnimationPolicy.OUTER_PADDING_DP.value)
        val margin = ViewDisplayUtils.dpToPx(context, 4f)

        val anchorLeft = lastAnchorRect.left
        val anchorTop = lastAnchorRect.top
        val anchorRight = lastAnchorRect.right
        val anchorBottom = lastAnchorRect.bottom

        // Align surface edges (accounting for transparent outerPaddingPx headroom) with the anchor.
        var x = if (alignRight) {
            anchorRight - popupWidth + outerPaddingPx
        } else {
            anchorLeft - outerPaddingPx
        }
        val minX = visibleFrame.left + margin - outerPaddingPx
        val maxX = visibleFrame.right - popupWidth - margin + outerPaddingPx
        x = if (maxX >= minX) {
            Math.max(minX, Math.min(x, maxX))
        } else {
            minX
        }

        val contentHeight = (popupHeight - outerPaddingPx * 2).coerceAtLeast(0)
        val spaceBelow = visibleFrame.bottom - anchorBottom
        val spaceAbove = anchorTop - visibleFrame.top

        var isAboveAnchor = false
        var y: Int
        if (spaceBelow >= contentHeight + margin) {
            y = anchorBottom + margin - outerPaddingPx
        } else if (spaceAbove >= contentHeight + margin) {
            isAboveAnchor = true
            y = anchorTop - popupHeight - margin + outerPaddingPx
        } else if (spaceAbove >= spaceBelow) {
            isAboveAnchor = true
            y = Math.max(visibleFrame.top + margin - outerPaddingPx, anchorTop - popupHeight - margin + outerPaddingPx)
        } else {
            y = anchorBottom + margin - outerPaddingPx
        }

        val minY = visibleFrame.top + margin - outerPaddingPx
        val maxY = visibleFrame.bottom - popupHeight - margin + outerPaddingPx
        y = if (maxY >= minY) {
            Math.max(minY, Math.min(y, maxY))
        } else {
            minY
        }

        if (menuState.isAboveCursor != isAboveAnchor) {
            menuState = menuState.copy(isAboveCursor = isAboveAnchor)
        }

        lastPopupX = x
        lastPopupY = y
        lastPlacedWidth = popupWidth
        lastPlacedHeight = popupHeight

        if (popupWindow.isShowing) {
            val targetW = if (composeContentWidth > 0) composeContentWidth else popupWidth
            val targetH = if (composeContentHeight > 0) composeContentHeight else popupHeight
            popupWindow.update(x, y, targetW, targetH)
        } else if (showIfHidden) {
            // Start in WRAP_CONTENT on initial showAtLocation; handleComposeSizeChanged locks exact px next.
            popupWindow.width = ViewGroup.LayoutParams.WRAP_CONTENT
            popupWindow.height = ViewGroup.LayoutParams.WRAP_CONTENT
            try {
                popupWindow.showAtLocation(parentView, Gravity.NO_GRAVITY, x, y)
            } catch (e: WindowManager.BadTokenException) {
                Log.e(TAG, "Failed to show popup window: invalid window token", e)
            }
        }
    }

    private fun finalizePopupWindowDismiss() {
        mainHandler.removeCallbacks(forcedExitDismissRunnable)
        composeContentWidth = 0
        composeContentHeight = 0
        lastPlacedWidth = 0
        lastPlacedHeight = 0
        if (popupWindow.isShowing) {
            allowWindowDismiss = true
            try {
                popupWindow.dismiss()
            } finally {
                allowWindowDismiss = false
            }
        }
        viewTreeOwner.onDismiss()
    }

    private fun estimateFallbackHeightPx(maxHeightPx: Int, outerPaddingPx: Int): Int {
        var contentH = ViewDisplayUtils.dpToPx(context, 16f) // vertical container padding (8dp x 2)
        for (entry in entries) {
            contentH += when (entry) {
                is PopupMenuEntry.ActionItem,
                is PopupMenuEntry.ToggleItem -> ViewDisplayUtils.dpToPx(context, 42f)
                is PopupMenuEntry.QuickActionRow -> ViewDisplayUtils.dpToPx(context, 60f)
                is PopupMenuEntry.SegmentSwitcherRow -> ViewDisplayUtils.dpToPx(context, 44f)
                PopupMenuEntry.Divider -> ViewDisplayUtils.dpToPx(context, 9f)
            }
        }
        return contentH.coerceAtMost(maxHeightPx) + outerPaddingPx * 2
    }

    private fun resolveParentView(targetAnchor: View): View? {
        var parentView: View? = tokenView
        if (parentView == null || parentView.windowToken == null) {
            val activity = findActivity(targetAnchor.context) ?: findActivity(context)
            if (activity != null) {
                if (activity.isFinishing || activity.isDestroyed) {
                    return null
                }
                val decor = activity.window?.decorView
                if (decor != null && decor.windowToken != null) {
                    parentView = decor
                }
            }
        }
        if (parentView == null || parentView.windowToken == null) {
            parentView = targetAnchor.rootView ?: targetAnchor
        }
        return if (parentView.windowToken != null) parentView else null
    }

    companion object {
        private const val TAG = "CustomPopupMenu"
        private const val MIN_WIDTH_DP = 160f
        private const val DEFAULT_ESTIMATED_WIDTH_DP = 200f

        private fun findActivity(context: Context?): Activity? {
            var current = context
            while (current is ContextWrapper) {
                if (current is Activity) {
                    return current
                }
                current = current.baseContext
            }
            return null
        }
    }
}
