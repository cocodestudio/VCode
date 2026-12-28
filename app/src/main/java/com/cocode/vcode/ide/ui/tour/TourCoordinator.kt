package com.cocode.vcode.ide.ui.tour

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentActivity
import com.cocode.focora.Focora
import com.cocode.focora.FocoraListener
import com.cocode.focora.FocoraShape
import com.cocode.focora.FocoraStep

/**
 * Describes a spotlight target as either a classic Android [View] or a lazy provider returning
 * window-space coordinates (typically from [ComposeTourAnchorRegistry]).
 */
sealed class TourTarget {
    data class ViewTarget(val view: View) : TourTarget()
    data class WindowRectTarget(val rectProvider: () -> RectF?) : TourTarget()
    data class ScreenRectTarget(val rectProvider: () -> RectF?) : TourTarget()
}

/**
 * Snapshots a floating [PopupWindow]'s content view into an inert in-window [ImageView] inside
 * `android.R.id.content` so Focora `1.0.6`'s scrim, spotlight cutout, and tooltip card always
 * render above the mirrored popup.
 */
data class PopupMirrorSpec(
    val popupContentView: View,
    val onSuspendPopup: Runnable,
    val onRestorePopup: Runnable
)

data class TourStepSpec(
    val target: TourTarget,
    val title: String,
    val description: String,
    val shape: FocoraShape = FocoraShape.ROUNDED_RECT,
    val cornerRadiusDp: Float = 12f,
    val allowTargetClick: Boolean = false,
    val advanceOnTargetTap: Boolean = false,
    val onTargetClicked: (() -> Unit)? = null,
    val customTooltipView: View? = null
) {
    companion object {
        @JvmStatic
        @JvmOverloads
        fun forView(
            view: View,
            title: String,
            description: String,
            shape: FocoraShape = FocoraShape.ROUNDED_RECT,
            cornerRadiusDp: Float = 12f,
            allowTargetClick: Boolean = false
        ): TourStepSpec = TourStepSpec(
            target = TourTarget.ViewTarget(view),
            title = title,
            description = description,
            shape = shape,
            cornerRadiusDp = cornerRadiusDp,
            allowTargetClick = allowTargetClick
        )

        @JvmStatic
        @JvmOverloads
        fun forWindowRect(
            windowRect: RectF,
            title: String,
            description: String,
            shape: FocoraShape = FocoraShape.ROUNDED_RECT,
            cornerRadiusDp: Float = 12f,
            allowTargetClick: Boolean = false
        ): TourStepSpec {
            val snapshot = RectF(windowRect)
            return TourStepSpec(
                target = TourTarget.WindowRectTarget { RectF(snapshot) },
                title = title,
                description = description,
                shape = shape,
                cornerRadiusDp = cornerRadiusDp,
                allowTargetClick = allowTargetClick
            )
        }

        @JvmStatic
        @JvmOverloads
        fun forScreenRect(
            screenRect: RectF,
            title: String,
            description: String,
            shape: FocoraShape = FocoraShape.ROUNDED_RECT,
            cornerRadiusDp: Float = 12f,
            allowTargetClick: Boolean = false
        ): TourStepSpec {
            val snapshot = RectF(screenRect)
            return TourStepSpec(
                target = TourTarget.ScreenRectTarget { RectF(snapshot) },
                title = title,
                description = description,
                shape = shape,
                cornerRadiusDp = cornerRadiusDp,
                allowTargetClick = allowTargetClick
            )
        }
    }
}

/**
 * Per-Activity coordinator wrapping Focora `1.0.6` with VCode safety guards and targeted
 * workarounds for known `1.0.6` quirks (missing `overlayLocation` subtraction on `RectF`
 * targets, missing `KEYCODE_ESCAPE` handling, and safe teardown on configuration changes).
 */
class TourCoordinator @JvmOverloads constructor(
    private val activity: Activity,
    private val isDarkThemeProvider: () -> Boolean = { isNightModeActive(activity) }
) {

    private var activeTour: Focora? = null
    private var activeOnFinished: (() -> Unit)? = null
    private var activeOnConcluded: ((Boolean, Int) -> Unit)? = null
    private var activeMaxShownStepIndex: Int = -1
    private var forcedDismissal: Boolean = false
    private var touchShieldView: View? = null
    private var mirrorImageView: ImageView? = null
    private var mirrorBitmap: Bitmap? = null
    private var activePopupMirror: PopupMirrorSpec? = null
    private var activeStepAllowFlags: List<Boolean> = emptyList()
    private var activeImeWaitCancel: Runnable? = null

    fun isShowing(): Boolean = activeTour?.isRunning == true

    @JvmOverloads
    fun tryStartTour(
        tourKey: String,
        steps: List<TourStepSpec>,
        showNewStepsOnly: Boolean = true,
        allowWhenImeVisible: Boolean = false,
        isExternalSingleFile: Boolean = false,
        onBeforeStart: (() -> Unit)? = null,
        onFinished: (() -> Unit)? = null,
        popupMirror: PopupMirrorSpec? = null,
        forceResetFocoraCount: Boolean = false,
        onTourConcluded: ((completedOrSkipped: Boolean, maxShownStepIndex: Int) -> Unit)? = null
    ): Boolean {
        if (activity.isFinishing || activity.isDestroyed) {
            return false
        }
        if (isExternalSingleFile) {
            return false
        }
        if (isShowing()) {
            return false
        }
        if (hasVisibleDialogFragment()) {
            return false
        }
        if (!allowWhenImeVisible && isImeVisible()) {
            return false
        }

        val resolvedEntries = resolveValidSteps(steps)
        if (resolvedEntries.isEmpty()) {
            return false
        }
        val resolvedSteps = resolvedEntries.map { it.first }
        activeStepAllowFlags = resolvedEntries.map { it.second }

        val alwaysShow = TourDebugConfig.isAlwaysShowEnabled(activity)
        val shouldReset = alwaysShow || forceResetFocoraCount
        if (shouldReset) {
            Focora.reset(activity, tourKey)
        }

        activeMaxShownStepIndex = -1
        forcedDismissal = false

        val builder = Focora.Builder(activity)
            .tutorialKey(tourKey)
            .showNewStepsOnly(showNewStepsOnly)
            .resetOnStart(shouldReset)
            .dismissOnBackPress(true)
            .advanceOnTargetTap(false)
            .theme(TourThemeFactory.create(activity, isDarkThemeProvider()))
            .listener(object : FocoraListener.Adapter() {
                override fun onStepShown(stepIndex: Int, step: FocoraStep) {
                    if (stepIndex > activeMaxShownStepIndex) {
                        activeMaxShownStepIndex = stepIndex
                    }
                    val allowClick = activeStepAllowFlags.getOrNull(stepIndex) ?: false
                    updateTouchShieldBlocking(!allowClick)
                }

                override fun onSkipped(stepIndex: Int) {
                    if (stepIndex > activeMaxShownStepIndex) {
                        activeMaxShownStepIndex = stepIndex
                    }
                }

                override fun onCompleted() {
                    finishActiveTour(completedOrSkipped = !forcedDismissal)
                }
            })

        resolvedSteps.forEach(builder::addStep)

        onBeforeStart?.invoke()
        // Layer order inside android.R.id.content: Activity UI -> popup mirror -> touch shield -> FocoraOverlayView.
        if (popupMirror != null) {
            if (!installPopupMirror(popupMirror)) {
                onFinished?.invoke()
                return false
            }
            activePopupMirror = popupMirror
            popupMirror.onSuspendPopup.run()
        }
        installTouchShield(blockTouches = !activeStepAllowFlags.first())
        val focora = builder.build()
        activeTour = focora
        activeOnFinished = onFinished
        activeOnConcluded = onTourConcluded
        focora.start()

        // Focora returns immediately without running if Smart Step Tracking determines all steps
        // were already seen; roll back mirror, shield, and onBeforeStart state cleanly.
        if (!focora.isRunning) {
            removeTouchShield()
            removePopupMirrorAndRestore()
            activeStepAllowFlags = emptyList()
            activeTour = null
            activeOnConcluded = null
            activeMaxShownStepIndex = -1
            forcedDismissal = false
            val rollback = activeOnFinished
            activeOnFinished = null
            rollback?.invoke()
            return false
        }
        return true
    }

    /**
     * Dismisses an active tour when the user presses hardware Escape. Focora `1.0.6` intercepts
     * `KEYCODE_BACK` internally but lets `KEYCODE_ESCAPE` fall through to the Activity.
     */
    fun handleKeyEvent(event: KeyEvent): Boolean {
        if (!isShowing()) {
            return false
        }
        if (event.keyCode == KeyEvent.KEYCODE_ESCAPE && event.action == KeyEvent.ACTION_UP) {
            dismissActiveTour()
            return true
        }
        return false
    }

    /**
     * Dismisses the soft keyboard if visible, waits for the IME inset to clear plus a short
     * layout-settle delay, and invokes [onReady]. Returns a cancel [Runnable] to abort safely
     * if the target popup hides, the tab switches, or the Activity closes.
     */
    @JvmOverloads
    fun dismissImeAndRun(
        timeoutMs: Long = 500L,
        onReady: Runnable
    ): Runnable {
        if (activity.isFinishing || activity.isDestroyed) {
            return Runnable {}
        }
        val decorView = activity.window?.decorView ?: return Runnable {}
        if (!isImeVisible()) {
            onReady.run()
            return Runnable {}
        }

        cancelPendingImeWait()

        var cancelled = false
        var settled = false
        var pollRunnable: Runnable? = null
        var settleRunnable: Runnable? = null

        val cancelHandle = Runnable {
            if (cancelled) {
                return@Runnable
            }
            cancelled = true
            pollRunnable?.let(decorView::removeCallbacks)
            settleRunnable?.let(decorView::removeCallbacks)
            pollRunnable = null
            settleRunnable = null
            activeImeWaitCancel = null
        }

        activeImeWaitCancel = cancelHandle

        // Hide without clearing editor focus so floating toolbars aren't dismissed by blur.
        WindowInsetsControllerCompat(activity.window, decorView).hide(WindowInsetsCompat.Type.ime())
        val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        val token = activity.currentFocus?.windowToken ?: decorView.windowToken
        if (imm != null && token != null) {
            imm.hideSoftInputFromWindow(token, 0)
        }

        val deadlineMs = System.currentTimeMillis() + timeoutMs.coerceAtLeast(0L)
        pollRunnable = object : Runnable {
            override fun run() {
                if (cancelled || settled || activity.isFinishing || activity.isDestroyed) {
                    cancelHandle.run()
                    return
                }
                if (!isImeVisible()) {
                    settled = true
                    pollRunnable = null
                    settleRunnable = Runnable {
                        settleRunnable = null
                        if (!cancelled && !activity.isFinishing && !activity.isDestroyed) {
                            activeImeWaitCancel = null
                            onReady.run()
                        }
                    }
                    decorView.postDelayed(settleRunnable, IME_SETTLE_DELAY_MS)
                    return
                }
                if (System.currentTimeMillis() >= deadlineMs) {
                    cancelHandle.run()
                    return
                }
                decorView.postDelayed(this, IME_POLL_INTERVAL_MS)
            }
        }
        decorView.postDelayed(pollRunnable, IME_POLL_INTERVAL_MS)
        return cancelHandle
    }

    private fun cancelPendingImeWait() {
        val cancel = activeImeWaitCancel
        activeImeWaitCancel = null
        cancel?.run()
    }

    fun dismissActiveTour() {
        cancelPendingImeWait()
        val tour = activeTour ?: return
        forcedDismissal = true
        if (tour.isRunning) {
            tour.dismiss()
        } else {
            finishActiveTour(completedOrSkipped = false)
        }
    }

    private fun finishActiveTour(completedOrSkipped: Boolean) {
        removeTouchShield()
        removePopupMirrorAndRestore()
        activeStepAllowFlags = emptyList()
        activeTour = null
        val maxShown = activeMaxShownStepIndex
        activeMaxShownStepIndex = -1
        forcedDismissal = false
        val concludedCallback = activeOnConcluded
        activeOnConcluded = null
        val callback = activeOnFinished
        activeOnFinished = null
        concludedCallback?.invoke(completedOrSkipped, maxShown)
        callback?.invoke()
    }

    private fun installPopupMirror(spec: PopupMirrorSpec): Boolean {
        val contentRoot = activity.findViewById<ViewGroup>(android.R.id.content) ?: return false
        val popupView = spec.popupContentView
        if (!popupView.isAttachedToWindow || popupView.width <= 0 || popupView.height <= 0) {
            return false
        }

        val popupScreen = IntArray(2)
        popupView.getLocationOnScreen(popupScreen)
        val contentScreen = IntArray(2)
        contentRoot.getLocationOnScreen(contentScreen)
        val leftInContent = popupScreen[0] - contentScreen[0]
        val topInContent = popupScreen[1] - contentScreen[1]

        val bitmap = try {
            Bitmap.createBitmap(popupView.width, popupView.height, Bitmap.Config.ARGB_8888)
        } catch (_: OutOfMemoryError) {
            return false
        }
        val canvas = Canvas(bitmap)
        popupView.draw(canvas)

        val mirror = ImageView(activity).apply {
            setImageBitmap(bitmap)
            scaleType = ImageView.ScaleType.FIT_XY
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val lp = FrameLayout.LayoutParams(bitmap.width, bitmap.height).apply {
            leftMargin = leftInContent
            topMargin = topInContent
        }
        contentRoot.addView(mirror, lp)
        mirrorImageView = mirror
        mirrorBitmap = bitmap
        return true
    }

    private fun removePopupMirrorAndRestore() {
        val mirror = mirrorImageView
        mirrorImageView = null
        if (mirror != null) {
            mirror.setImageDrawable(null)
            (mirror.parent as? ViewGroup)?.removeView(mirror)
        }
        val bmp = mirrorBitmap
        mirrorBitmap = null
        if (bmp != null && !bmp.isRecycled) {
            bmp.recycle()
        }
        val spec = activePopupMirror
        activePopupMirror = null
        if (spec != null && !activity.isFinishing && !activity.isDestroyed) {
            spec.onRestorePopup.run()
        }
    }

    private fun installTouchShield(blockTouches: Boolean) {
        removeTouchShield()
        val contentRoot = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        val shield = View(activity).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setOnTouchListener { _, _ -> isClickable }
            isClickable = blockTouches
        }
        contentRoot.addView(shield)
        touchShieldView = shield
    }

    private fun updateTouchShieldBlocking(blockTouches: Boolean) {
        touchShieldView?.isClickable = blockTouches
    }

    private fun removeTouchShield() {
        val shield = touchShieldView ?: return
        (shield.parent as? ViewGroup)?.removeView(shield)
        touchShieldView = null
    }

    private fun resolveValidSteps(specs: List<TourStepSpec>): List<Pair<FocoraStep, Boolean>> {
        val contentView = activity.findViewById<View>(android.R.id.content) ?: return emptyList()
        val contentLocation = IntArray(2)
        contentView.getLocationInWindow(contentLocation)
        val contentScreenLocation = IntArray(2)
        contentView.getLocationOnScreen(contentScreenLocation)
        val contentWidth = contentView.width
        val contentHeight = contentView.height

        val valid = ArrayList<Pair<FocoraStep, Boolean>>(specs.size)
        for (spec in specs) {
            val stepBuilder = when (val target = spec.target) {
                is TourTarget.ViewTarget -> {
                    if (target.view.visibility != View.VISIBLE) {
                        continue
                    }
                    FocoraStep.Builder(target.view)
                }

                is TourTarget.WindowRectTarget -> {
                    val windowRect = target.rectProvider() ?: continue
                    val relativeRect = convertWindowRectToContentRect(
                        windowRect = windowRect,
                        contentX = contentLocation[0],
                        contentY = contentLocation[1],
                        contentWidth = contentWidth,
                        contentHeight = contentHeight
                    ) ?: continue
                    FocoraStep.Builder(relativeRect)
                }

                is TourTarget.ScreenRectTarget -> {
                    val screenRect = target.rectProvider() ?: continue
                    val relativeRect = convertScreenRectToContentRect(
                        screenRect = screenRect,
                        contentScreenX = contentScreenLocation[0],
                        contentScreenY = contentScreenLocation[1],
                        contentWidth = contentWidth,
                        contentHeight = contentHeight
                    ) ?: continue
                    FocoraStep.Builder(relativeRect)
                }
            }

            stepBuilder
                .title(spec.title)
                .description(spec.description)
                .shape(spec.shape)
                .cornerRadius(spec.cornerRadiusDp)
                .advanceOnTargetTap(spec.allowTargetClick && spec.advanceOnTargetTap)

            if (spec.allowTargetClick) {
                spec.onTargetClicked?.let { action ->
                    stepBuilder.onTargetClicked(Runnable { action() })
                }
            }
            spec.customTooltipView?.let(stepBuilder::customTooltipView)
            valid.add(stepBuilder.build() to spec.allowTargetClick)
        }
        return valid
    }

    private fun hasVisibleDialogFragment(): Boolean {
        val fragmentActivity = activity as? FragmentActivity ?: return false
        return fragmentActivity.supportFragmentManager.fragments.any { fragment ->
            fragment is DialogFragment && fragment.isVisible
        }
    }

    private fun isImeVisible(): Boolean {
        val decorView = activity.window?.decorView ?: return false
        val insets = ViewCompat.getRootWindowInsets(decorView) ?: return false
        return insets.isVisible(WindowInsetsCompat.Type.ime())
    }

    companion object {
        private const val FOCORA_PREFS_NAME = "focora_discovery_prefs"
        private const val IME_POLL_INTERVAL_MS = 40L
        private const val IME_SETTLE_DELAY_MS = 60L

        /**
         * Mirrors Focora `1.0.6`'s Smart Step Tracking check so callers can avoid dismissing
         * the soft keyboard when a returning release user already saw every step of [tourKey].
         */
        @JvmStatic
        fun hasUnseenSteps(context: Context, tourKey: String, stepCount: Int): Boolean {
            if (stepCount <= 0) {
                return false
            }
            if (TourDebugConfig.isAlwaysShowEnabled(context)) {
                return true
            }
            val prefs = context.applicationContext
                .getSharedPreferences(FOCORA_PREFS_NAME, Context.MODE_PRIVATE)
            val seenSteps = prefs.getInt("${tourKey}_count", 0)
            if (seenSteps > 0) {
                return seenSteps < stepCount
            }
            return !prefs.getBoolean(tourKey, false)
        }

        /**
         * Converts a window-space [RectF] into `android.R.id.content`-relative coordinates so
         * Focora `1.0.6` virtual targets align properly under edge-to-edge system bar insets.
         * Returns `null` when the rect is empty or lies completely outside the content bounds.
         */
        fun convertWindowRectToContentRect(
            windowRect: RectF,
            contentX: Int,
            contentY: Int,
            contentWidth: Int,
            contentHeight: Int
        ): RectF? {
            if (windowRect.width() <= 0f || windowRect.height() <= 0f) {
                return null
            }
            if (contentWidth <= 0 || contentHeight <= 0) {
                return null
            }
            val left = windowRect.left - contentX
            val top = windowRect.top - contentY
            val right = windowRect.right - contentX
            val bottom = windowRect.bottom - contentY

            if (right <= 0f || bottom <= 0f || left >= contentWidth || top >= contentHeight) {
                return null
            }
            return RectF(left, top, right, bottom)
        }

        /**
         * Converts a screen-space [RectF] (`getLocationOnScreen` origin) into
         * `android.R.id.content`-relative coordinates so popup mirrors and spotlight rects share
         * the exact same origin across edge-to-edge insets and split-screen windows.
         */
        fun convertScreenRectToContentRect(
            screenRect: RectF,
            contentScreenX: Int,
            contentScreenY: Int,
            contentWidth: Int,
            contentHeight: Int
        ): RectF? = convertWindowRectToContentRect(
            windowRect = screenRect,
            contentX = contentScreenX,
            contentY = contentScreenY,
            contentWidth = contentWidth,
            contentHeight = contentHeight
        )

        private fun isNightModeActive(activity: Activity): Boolean {
            val mask = activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            return mask == Configuration.UI_MODE_NIGHT_YES
        }
    }
}
