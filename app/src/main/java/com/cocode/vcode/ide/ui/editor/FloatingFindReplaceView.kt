package com.cocode.vcode.ide.ui.editor

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.TextViewCompat
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.core.editor.search.TextSearchEngine
import com.cocode.vcode.ide.core.model.SearchResult
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler
import com.cocode.vcode.ide.views.CodeEditText
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import com.cocode.vcode.ide.editor.ui.R as EditorUiR

/**
 * Non-modal, draggable, collapsible Find & Replace overlay built 100% programmatically in Kotlin.
 *
 * Lives inside `EditorActivity`'s overlay container with pass-through touch bounds so the underlying
 * `CodeEditText` stays scrollable and editable while Find & Replace is open or collapsed into its
 * bottom-right circular icon.
 */
class FloatingFindReplaceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    enum class State {
        HIDDEN,
        EXPANDED,
        COLLAPSED
    }

    companion object {
        private const val SEARCH_DEBOUNCE_MS = 300L
        private const val MORPH_DURATION_MS = 220L
        private const val MAX_CARD_WIDTH_DP = 340
        private const val CARD_CORNER_RADIUS_DP = 20
        private const val INPUT_HEIGHT_DP = 48
        private const val INPUT_CORNER_RADIUS_DP = 12
        private const val TOGGLE_HEIGHT_DP = 32
        private const val TOGGLE_CORNER_RADIUS_DP = 8
        private const val COLLAPSED_FAB_SIZE_DP = 50
        private const val COLLAPSED_FAB_BASE_MARGIN_DP = 16
        private const val COLLAPSED_FAB_GAP_DP = 12
        private const val PREVIEW_FAB_INTER_GAP_DP = 14
        private const val HORIZONTAL_SAFE_MARGIN_DP = 12
        private const val TOP_SAFE_MARGIN_DP = 8
        private const val BOTTOM_SAFE_MARGIN_DP = 12
        private const val DISABLED_ALPHA = 0.38f

        /**
         * Clamps a floating card's top-left `(x, y)` inside `[boundsLeft..boundsRight]` and
         * `[boundsTop..boundsBottom]`, keeping the card readable when the viewport shrinks.
         */
        @JvmStatic
        fun clampFloatingPosition(
            x: Float,
            y: Float,
            cardW: Float,
            cardH: Float,
            boundsLeft: Float,
            boundsTop: Float,
            boundsRight: Float,
            boundsBottom: Float
        ): Pair<Float, Float> {
            val maxX = max(boundsLeft, boundsRight - max(0f, cardW))
            val maxY = max(boundsTop, boundsBottom - max(0f, cardH))
            val clampedX = x.coerceIn(boundsLeft, maxX)
            val clampedY = y.coerceIn(boundsTop, maxY)
            return clampedX to clampedY
        }

        /**
         * Computes the bottom margin (in px) for the collapsed Find & Replace circular button so it
         * stacks cleanly above any visible editor preview FAB without overlapping.
         */
        @JvmStatic
        fun computeCollapsedBottomMarginPx(
            baseMarginPx: Int,
            fabSizePx: Int,
            fabGapPx: Int,
            interPreviewGapPx: Int,
            togglePreviewVisible: Boolean,
            viewPreviewVisible: Boolean
        ): Int {
            var visiblePreviewCount = 0
            if (togglePreviewVisible) visiblePreviewCount++
            if (viewPreviewVisible) visiblePreviewCount++
            if (visiblePreviewCount == 0) return baseMarginPx
            val previewStackHeight = visiblePreviewCount * fabSizePx +
                (if (visiblePreviewCount == 2) interPreviewGapPx else 0)
            return baseMarginPx + previewStackHeight + fabGapPx
        }
    }

    private val searchEngine = TextSearchEngine()
    private val debounceHandler = Handler(Looper.getMainLooper())
    private val morphInterpolator = FastOutSlowInInterpolator()
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val borderlessRippleResId = resolveBorderlessRippleResId(context)

    private var editor: CodeEditText? = null
    private var results: List<SearchResult> = emptyList()
    private var currentIndex = -1
    private var activeSearchId = 0

    private var caseSensitive = false
    private var wholeWord = false
    private var useRegex = false
    private var replaceExpanded = false
    private var readOnly = false
    private var hasPositionedCard = false
    private var rememberedX = 0f
    private var rememberedY = 0f
    private var togglePreviewVisible = false
    private var viewPreviewVisible = false
    private var lastNightModeMask = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK

    var state: State = State.HIDDEN
        private set

    var onBeforeExpand: (() -> Unit)? = null
    var onStateChanged: ((State) -> Unit)? = null
    var onClearHighlights: (() -> Unit)? = null

    private val floatingCard: LinearLayout
    private val headerBar: FrameLayout
    private val btnToggleReplace: ImageView
    private val dragHandle: View
    private val tvMatchCount: TextView
    private val btnCollapse: ImageView
    private val btnClose: ImageView

    private val findInputBox: LinearLayout
    private val etSearch: EditText
    private val btnClearSearch: ImageView
    private val btnPrev: ImageView
    private val btnNext: ImageView

    private val replaceSection: LinearLayout
    private val replaceInputBox: LinearLayout
    private val etReplace: EditText
    private val btnClearReplace: ImageView
    private val btnReplace: TextView
    private val btnReplaceAll: TextView

    private val btnToggleCase: TextView
    private val btnToggleWord: TextView
    private val btnToggleRegex: TextView

    private val collapsedContainer: FrameLayout
    private val collapsedFab: ImageView
    private val collapsedMatchDot: View

    init {
        clipChildren = false
        clipToPadding = false
        isClickable = false
        isFocusable = false
        visibility = View.GONE

        floatingCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(12)
            setPadding(pad, dp(8), pad, pad)
            elevation = dp(12).toFloat()
            isClickable = true
            isFocusable = true
            visibility = View.GONE
            layoutParams = LayoutParams(resolveCardWidthPx(), LayoutParams.WRAP_CONTENT)
        }

        // Header row: Replace chevron (start) + centered drag handle + collapse & close (end)
        headerBar = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(36)
            )
        }

        btnToggleReplace = createIconButton(
            resId = EditorUiR.drawable.ic_chevron_right,
            sizeDp = 32,
            paddingDp = 8,
            contentDesc = context.getString(R.string.vcode_find_toggle_replace)
        ).apply {
            layoutParams = LayoutParams(dp(32), dp(32), Gravity.START or Gravity.CENTER_VERTICAL)
            setOnClickListener { setReplaceExpanded(!replaceExpanded, focusReplace = false) }
        }
        headerBar.addView(btnToggleReplace)

        dragHandle = View(context).apply {
            layoutParams = LayoutParams(dp(32), dp(4), Gravity.CENTER)
        }
        headerBar.addView(dragHandle)

        val headerActionsEnd = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT,
                Gravity.END or Gravity.CENTER_VERTICAL
            )
        }

        btnCollapse = createIconButton(
            resId = R.drawable.ic_minus,
            sizeDp = 32,
            paddingDp = 8,
            contentDesc = context.getString(R.string.vcode_find_collapse)
        ).apply {
            setOnClickListener { collapse() }
        }
        headerActionsEnd.addView(btnCollapse)

        btnClose = createIconButton(
            resId = EditorUiR.drawable.ic_xmark,
            sizeDp = 32,
            paddingDp = 8,
            contentDesc = context.getString(R.string.vcode_close)
        ).apply {
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32)).apply {
                marginStart = dp(2)
            }
            setOnClickListener { close() }
        }
        headerActionsEnd.addView(btnClose)
        headerBar.addView(headerActionsEnd)

        floatingCard.addView(headerBar)

        // Find row
        val findRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(INPUT_HEIGHT_DP)
            ).apply {
                topMargin = dp(4)
            }
        }

        findInputBox = createInputContainer()
        etSearch = createStyledEditText(
            hintRes = EditorUiR.string.vcode_find_hint,
            imeAction = EditorInfo.IME_ACTION_SEARCH
        )
        btnClearSearch = createClearButton {
            etSearch.setText("")
            etSearch.requestFocus()
        }
        findInputBox.addView(etSearch)
        findInputBox.addView(btnClearSearch)
        findRow.addView(
            findInputBox,
            LinearLayout.LayoutParams(0, dp(INPUT_HEIGHT_DP), 1f).apply {
                marginEnd = dp(6)
            }
        )

        btnPrev = createIconButton(
            resId = EditorUiR.drawable.ic_chevron_down,
            sizeDp = 36,
            paddingDp = 9,
            contentDesc = context.getString(R.string.vcode_find_prev)
        ).apply {
            rotation = 180f
            setOnClickListener { navigatePrev() }
        }
        findRow.addView(btnPrev)

        btnNext = createIconButton(
            resId = EditorUiR.drawable.ic_chevron_down,
            sizeDp = 36,
            paddingDp = 9,
            contentDesc = context.getString(R.string.vcode_find_next)
        ).apply {
            setOnClickListener { navigateNext() }
        }
        findRow.addView(btnNext)

        floatingCard.addView(findRow)

        // Collapsible Replace section
        replaceSection = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8)
            }
        }

        replaceInputBox = createInputContainer()
        etReplace = createStyledEditText(
            hintRes = EditorUiR.string.vcode_replace_with_hint,
            imeAction = EditorInfo.IME_ACTION_DONE
        )
        btnClearReplace = createClearButton {
            etReplace.setText("")
            etReplace.requestFocus()
        }
        replaceInputBox.addView(etReplace)
        replaceInputBox.addView(btnClearReplace)
        replaceSection.addView(
            replaceInputBox,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(INPUT_HEIGHT_DP)
            )
        )

        val replaceActionsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8)
            }
        }

        btnReplace = createPillActionButton(EditorUiR.string.vcode_replace_btn).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(36)
            ).apply {
                marginEnd = dp(8)
            }
            setOnClickListener { replace() }
        }
        replaceActionsRow.addView(btnReplace)

        btnReplaceAll = createPillActionButton(EditorUiR.string.vcode_replace_all_btn).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(36)
            )
            setOnClickListener { replaceAll() }
        }
        replaceActionsRow.addView(btnReplaceAll)
        replaceSection.addView(replaceActionsRow)

        floatingCard.addView(replaceSection)

        // Option toggle chips row (Aa, W, .*)
        val optionsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8)
            }
        }

        btnToggleCase = createToggleChip(EditorUiR.string.vcode_find_case).apply {
            setOnClickListener {
                caseSensitive = !caseSensitive
                applyTheme()
                scheduleSearch()
            }
        }
        btnToggleWord = createToggleChip(EditorUiR.string.vcode_find_word).apply {
            setOnClickListener {
                wholeWord = !wholeWord
                applyTheme()
                scheduleSearch()
            }
        }
        btnToggleRegex = createToggleChip(EditorUiR.string.vcode_find_regex).apply {
            setOnClickListener {
                useRegex = !useRegex
                applyTheme()
                scheduleSearch()
            }
        }

        optionsRow.addView(btnToggleCase, createChipLayoutParams(marginEndDp = 8))
        optionsRow.addView(btnToggleWord, createChipLayoutParams(marginEndDp = 8))
        optionsRow.addView(btnToggleRegex, createChipLayoutParams(marginEndDp = 0))

        optionsRow.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })

        tvMatchCount = TextView(context).apply {
            TextViewCompat.setTextAppearance(this, EditorUiR.style.VCode_TextAppearance_Code_Small)
            includeFontPadding = false
            maxLines = 1
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(8)
            }
        }
        optionsRow.addView(tvMatchCount)
        floatingCard.addView(optionsRow)

        addView(floatingCard)

        // Collapsed bottom-right circular icon matching existing preview FABs
        val fabSizePx = dp(COLLAPSED_FAB_SIZE_DP)
        collapsedContainer = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            visibility = View.GONE
            layoutParams = LayoutParams(fabSizePx, fabSizePx, Gravity.BOTTOM or Gravity.END).apply {
                marginEnd = dp(COLLAPSED_FAB_BASE_MARGIN_DP)
                bottomMargin = dp(COLLAPSED_FAB_BASE_MARGIN_DP)
            }
        }

        collapsedFab = ImageView(context).apply {
            layoutParams = LayoutParams(fabSizePx, fabSizePx)
            val iconPad = dp(13)
            setPadding(iconPad, iconPad, iconPad, iconPad)
            setImageResource(EditorUiR.drawable.ic_magnifying_glass)
            contentDescription = context.getString(R.string.vcode_find_expand)
            elevation = dp(6).toFloat()
            isClickable = true
            isFocusable = true
            setOnClickListener { expand() }
        }
        collapsedContainer.addView(collapsedFab)

        val dotSize = dp(9)
        collapsedMatchDot = View(context).apply {
            layoutParams = LayoutParams(dotSize, dotSize, Gravity.TOP or Gravity.END).apply {
                topMargin = dp(2)
                marginEnd = dp(2)
            }
            visibility = View.GONE
        }
        collapsedContainer.addView(collapsedMatchDot)

        addView(collapsedContainer)

        setupDragGesture()
        setupInputListeners()
        applyTheme()
        updateMatchDependentControls()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val nightModeMask = newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK
        if (nightModeMask != lastNightModeMask) {
            lastNightModeMask = nightModeMask
            applyTheme()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val targetWidth = resolveCardWidthPx(w)
        val lp = floatingCard.layoutParams
        if (lp != null && lp.width != targetWidth) {
            lp.width = targetWidth
            floatingCard.layoutParams = lp
        }
        if (state == State.EXPANDED) {
            post { clampCardIntoBounds() }
        }
    }

    fun setEditor(editor: CodeEditText?) {
        val changed = this.editor !== editor
        this.editor = editor
        setReadOnly(editor?.isReadOnly == true)
        if (changed && state != State.HIDDEN && etSearch.text?.isNotEmpty() == true) {
            runSearch()
        }
    }

    fun setReadOnly(readOnly: Boolean) {
        this.readOnly = readOnly
        btnToggleReplace.visibility = if (readOnly) View.GONE else View.VISIBLE
        if (readOnly && replaceExpanded) {
            setReplaceExpanded(false, focusReplace = false)
        }
        updateMatchDependentControls()
    }

    fun isReadOnly(): Boolean = readOnly

    fun isExpanded(): Boolean = state == State.EXPANDED

    fun isCollapsed(): Boolean = state == State.COLLAPSED

    fun isActive(): Boolean = state != State.HIDDEN

    fun getCurrentQuery(): String = etSearch.text?.toString().orEmpty()

    fun getCurrentReplaceText(): String = etReplace.text?.toString().orEmpty()

    fun setQueryText(query: String) {
        etSearch.setText(query)
        etSearch.setSelection(query.length)
    }

    fun setReplaceText(replace: String) {
        etReplace.setText(replace)
        etReplace.setSelection(replace.length)
    }

    fun getMatchCountText(): String = tvMatchCount.text?.toString().orEmpty()

    fun isCaseSensitive(): Boolean = caseSensitive

    fun isWholeWord(): Boolean = wholeWord

    fun isUseRegex(): Boolean = useRegex

    fun isReplaceExpanded(): Boolean = replaceExpanded

    fun getCollapsedBottomMarginPx(): Int =
        (collapsedContainer.layoutParams as? LayoutParams)?.bottomMargin
            ?: dp(COLLAPSED_FAB_BASE_MARGIN_DP)

    fun getFloatingCardView(): View = floatingCard

    fun getCollapsedFabView(): View = collapsedContainer

    fun getHeaderBarView(): View = headerBar

    /**
     * Updates the collapsed circular icon's bottom margin so it stacks cleanly above any visible
     * editor preview circular buttons (`iv_toggle_preview`, `iv_view_preview`).
     */
    fun updatePreviewFabStacking(togglePreviewVisible: Boolean, viewPreviewVisible: Boolean) {
        this.togglePreviewVisible = togglePreviewVisible
        this.viewPreviewVisible = viewPreviewVisible
        val lp = collapsedContainer.layoutParams as? LayoutParams ?: return
        val newBottomMargin = computeCollapsedBottomMarginPx(
            baseMarginPx = dp(COLLAPSED_FAB_BASE_MARGIN_DP),
            fabSizePx = dp(COLLAPSED_FAB_SIZE_DP),
            fabGapPx = dp(COLLAPSED_FAB_GAP_DP),
            interPreviewGapPx = dp(PREVIEW_FAB_INTER_GAP_DP),
            togglePreviewVisible = togglePreviewVisible,
            viewPreviewVisible = viewPreviewVisible
        )
        if (lp.bottomMargin != newBottomMargin) {
            lp.bottomMargin = newBottomMargin
            collapsedContainer.layoutParams = lp
        }
    }

    /**
     * Opens or expands the floating dialog in Find mode.
     * Pre-fills [initialQuery] only when provided and non-empty.
     */
    fun openFind(initialQuery: String? = null) {
        openInternal(showReplace = false, initialQuery = initialQuery, focusReplace = false)
    }

    /**
     * Opens or expands the floating dialog with the Replace row visible and focused.
     */
    fun openReplace(initialQuery: String? = null) {
        openInternal(showReplace = true, initialQuery = initialQuery, focusReplace = true)
    }

    private fun openInternal(showReplace: Boolean, initialQuery: String?, focusReplace: Boolean) {
        onBeforeExpand?.invoke()
        if (!initialQuery.isNullOrEmpty() && etSearch.text.isNullOrEmpty()) {
            etSearch.setText(initialQuery)
            etSearch.setSelection(initialQuery.length)
        }
        setReplaceExpanded(showReplace, focusReplace = false)

        when (state) {
            State.HIDDEN -> {
                visibility = View.VISIBLE
                collapsedContainer.visibility = View.GONE
                floatingCard.visibility = View.VISIBLE
                floatingCard.alpha = 0f
                floatingCard.scaleX = 0.94f
                floatingCard.scaleY = 0.94f
                setState(State.EXPANDED)
                post {
                    dockCardDefaultIfNeeded()
                    clampCardIntoBounds()
                    animateCardEntrance()
                    focusTargetInput(focusReplace)
                }
            }
            State.COLLAPSED -> {
                expand(focusReplace)
            }
            State.EXPANDED -> {
                focusTargetInput(focusReplace)
            }
        }
    }

    /**
     * Collapses the floating dialog into the bottom-right circular icon while preserving
     * query text, replace text, flags, and active search highlights in `CodeEditText`.
     */
    fun collapse() {
        if (state != State.EXPANDED) return
        hideSoftKeyboard()
        etSearch.clearFocus()
        etReplace.clearFocus()
        rememberedX = floatingCard.translationX
        rememberedY = floatingCard.translationY
        hasPositionedCard = true
        setState(State.COLLAPSED)

        floatingCard.animate().cancel()
        collapsedContainer.animate().cancel()

        collapsedContainer.visibility = View.VISIBLE
        updateCollapsedMatchIndicator()

        if (!areAnimationsEnabled()) {
            floatingCard.visibility = View.GONE
            floatingCard.alpha = 1f
            floatingCard.scaleX = 1f
            floatingCard.scaleY = 1f
            collapsedContainer.alpha = 1f
            collapsedContainer.scaleX = 1f
            collapsedContainer.scaleY = 1f
            return
        }

        val (targetTx, targetTy) = computeCardToFabTranslation()
        floatingCard.animate()
            .translationX(targetTx)
            .translationY(targetTy)
            .scaleX(0.2f)
            .scaleY(0.2f)
            .alpha(0f)
            .setDuration(MORPH_DURATION_MS)
            .setInterpolator(morphInterpolator)
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    floatingCard.animate().setListener(null)
                    if (state == State.COLLAPSED) {
                        floatingCard.visibility = View.GONE
                        floatingCard.scaleX = 1f
                        floatingCard.scaleY = 1f
                        floatingCard.alpha = 1f
                        floatingCard.translationX = rememberedX
                        floatingCard.translationY = rememberedY
                    }
                }
            })
            .start()

        collapsedContainer.alpha = 0f
        collapsedContainer.scaleX = 0.6f
        collapsedContainer.scaleY = 0.6f
        collapsedContainer.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(MORPH_DURATION_MS)
            .setInterpolator(morphInterpolator)
            .setListener(null)
            .start()
    }

    /**
     * Morphs the collapsed circular icon back into the floating dialog at its remembered
     * (and freshly clamped) position.
     */
    fun expand(focusReplace: Boolean = false) {
        if (state == State.EXPANDED) {
            focusTargetInput(focusReplace)
            return
        }
        if (state == State.HIDDEN) {
            openInternal(showReplace = replaceExpanded || focusReplace, initialQuery = null, focusReplace = focusReplace)
            return
        }
        onBeforeExpand?.invoke()
        setState(State.EXPANDED)

        floatingCard.animate().cancel()
        collapsedContainer.animate().cancel()
        floatingCard.visibility = View.VISIBLE

        post {
            if (!hasPositionedCard) {
                dockCardDefaultIfNeeded()
            } else {
                floatingCard.translationX = rememberedX
                floatingCard.translationY = rememberedY
            }
            clampCardIntoBounds()
            val endX = floatingCard.translationX
            val endY = floatingCard.translationY

            if (!areAnimationsEnabled()) {
                collapsedContainer.visibility = View.GONE
                floatingCard.alpha = 1f
                floatingCard.scaleX = 1f
                floatingCard.scaleY = 1f
                focusTargetInput(focusReplace)
                return@post
            }

            val (startX, startY) = computeCardToFabTranslation()
            floatingCard.translationX = startX
            floatingCard.translationY = startY
            floatingCard.scaleX = 0.25f
            floatingCard.scaleY = 0.25f
            floatingCard.alpha = 0f

            floatingCard.animate()
                .translationX(endX)
                .translationY(endY)
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .setDuration(MORPH_DURATION_MS)
                .setInterpolator(morphInterpolator)
                .setListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        floatingCard.animate().setListener(null)
                        if (state == State.EXPANDED) {
                            clampCardIntoBounds()
                            focusTargetInput(focusReplace)
                        }
                    }
                })
                .start()

            collapsedContainer.animate()
                .alpha(0f)
                .scaleX(0.6f)
                .scaleY(0.6f)
                .setDuration(MORPH_DURATION_MS)
                .setInterpolator(morphInterpolator)
                .setListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        collapsedContainer.animate().setListener(null)
                        if (state == State.EXPANDED) {
                            collapsedContainer.visibility = View.GONE
                            collapsedContainer.alpha = 1f
                            collapsedContainer.scaleX = 1f
                            collapsedContainer.scaleY = 1f
                        }
                    }
                })
                .start()
        }
    }

    /**
     * Closes Find & Replace completely, clears search highlights in `CodeEditText`, and returns
     * focus to the editor.
     */
    fun close() {
        if (state == State.HIDDEN) return
        debounceHandler.removeCallbacksAndMessages(null)
        activeSearchId++
        floatingCard.animate().cancel()
        collapsedContainer.animate().cancel()
        hideSoftKeyboard()
        etSearch.clearFocus()
        etReplace.clearFocus()

        results = emptyList()
        currentIndex = -1
        updateMatchCountLabel()
        updateMatchDependentControls()
        clearHighlights()

        floatingCard.visibility = View.GONE
        collapsedContainer.visibility = View.GONE
        visibility = View.GONE
        setState(State.HIDDEN)
        editor?.requestFocus()
    }

    fun navigateNext() {
        if (results.isEmpty()) return
        currentIndex = (currentIndex + 1) % results.size
        scrollToCurrentResult()
    }

    fun navigatePrev() {
        if (results.isEmpty()) return
        currentIndex = (currentIndex - 1 + results.size) % results.size
        scrollToCurrentResult()
    }

    fun replace() {
        val targetEditor = editor ?: return
        if (readOnly || targetEditor.isReadOnly) return
        if (results.isEmpty() || currentIndex < 0 || currentIndex >= results.size) return
        val cur = results[currentIndex]
        val replacement = etReplace.text?.toString().orEmpty()
        targetEditor.replaceRange(cur.absoluteStart, cur.absoluteEnd, replacement)
        scheduleSearch()
    }

    fun replaceAll() {
        val targetEditor = editor ?: return
        if (readOnly || targetEditor.isReadOnly) return
        if (results.isEmpty()) return
        val replacement = etReplace.text?.toString().orEmpty()

        targetEditor.undoStack.beginAtomicGroup()
        try {
            for (i in results.indices.reversed()) {
                val r = results[i]
                targetEditor.replaceRange(r.absoluteStart, r.absoluteEnd, replacement)
            }
        } finally {
            targetEditor.undoStack.endAtomicGroup()
        }
        scheduleSearch()
    }

    fun setReplaceExpanded(expanded: Boolean, focusReplace: Boolean = false) {
        val effective = expanded && !readOnly
        replaceExpanded = effective
        replaceSection.visibility = if (effective) View.VISIBLE else View.GONE
        btnToggleReplace.rotation = if (effective) 90f else 0f
        if (effective && focusReplace && state == State.EXPANDED) {
            etReplace.requestFocus()
        }
        if (state == State.EXPANDED) {
            post { clampCardIntoBounds() }
        }
    }

    private fun setupDragGesture() {
        var downRawX = 0f
        var downRawY = 0f
        var startTransX = 0f
        var startTransY = 0f
        var isDragging = false

        headerBar.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startTransX = floatingCard.translationX
                    startTransY = floatingCard.translationY
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!isDragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        isDragging = true
                    }
                    if (isDragging) {
                        val (cx, cy) = clampPosition(startTransX + dx, startTransY + dy)
                        floatingCard.translationX = cx
                        floatingCard.translationY = cy
                        rememberedX = cx
                        rememberedY = cy
                        hasPositionedCard = true
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    isDragging = false
                    true
                }
                else -> false
            }
        }
    }

    private fun setupInputListeners() {
        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                btnClearSearch.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                scheduleSearch()
            }
        })

        etReplace.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                btnClearReplace.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
            }
        })

        etSearch.setOnFocusChangeListener { _, hasFocus ->
            styleInputBox(findInputBox, hasFocus)
        }
        etReplace.setOnFocusChangeListener { _, hasFocus ->
            styleInputBox(replaceInputBox, hasFocus)
        }

        etSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_NEXT) {
                navigateNext()
                true
            } else {
                false
            }
        }
        etReplace.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                replace()
                true
            } else {
                false
            }
        }
    }

    private fun scheduleSearch() {
        debounceHandler.removeCallbacksAndMessages(null)
        debounceHandler.postDelayed({ runSearch() }, SEARCH_DEBOUNCE_MS)
    }

    private fun runSearch() {
        val targetEditor = editor ?: return
        val query = etSearch.text?.toString().orEmpty()
        val text = targetEditor.text?.toString().orEmpty()

        if (query.isEmpty()) {
            activeSearchId++
            clearHighlights()
            results = emptyList()
            currentIndex = -1
            updateMatchCountLabel()
            updateMatchDependentControls()
            return
        }

        val searchId = ++activeSearchId
        IdeScheduler.getInstance().runOnCompute {
            val found = searchEngine.find(query, text, caseSensitive, useRegex, wholeWord)
            IdeScheduler.getInstance().runOnUi {
                if (searchId != activeSearchId || state == State.HIDDEN) return@runOnUi
                results = found
                currentIndex = if (found.isEmpty()) -1 else 0
                applyHighlights()
                updateMatchCountLabel()
                updateMatchDependentControls()
                if (found.isNotEmpty()) {
                    scrollToCurrentResult()
                }
            }
        }
    }

    private fun applyHighlights() {
        editor?.setSearchDecorations(results, currentIndex)
    }

    private fun clearHighlights() {
        editor?.clearSearchDecorations()
        onClearHighlights?.invoke()
    }

    private fun scrollToCurrentResult() {
        val targetEditor = editor ?: return
        if (currentIndex < 0 || currentIndex >= results.size) return
        val r = results[currentIndex]
        targetEditor.setSelection(r.absoluteEnd)
        targetEditor.scrollToOffset(r.absoluteStart)
        applyHighlights()
        updateMatchCountLabel()
    }

    private fun updateMatchCountLabel() {
        val queryNonEmpty = !etSearch.text.isNullOrEmpty()
        if (results.isEmpty()) {
            tvMatchCount.text = if (queryNonEmpty) {
                context.getString(R.string.vcode_find_no_matches)
            } else {
                ""
            }
            val colorRes = if (queryNonEmpty) {
                EditorUiR.color.vcode_accent_error
            } else {
                EditorUiR.color.vcode_text_secondary
            }
            tvMatchCount.setTextColor(ContextCompat.getColor(context, colorRes))
        } else {
            tvMatchCount.text = context.getString(
                R.string.vcode_find_match_count,
                currentIndex + 1,
                results.size
            )
            tvMatchCount.setTextColor(
                ContextCompat.getColor(context, EditorUiR.color.vcode_text_secondary)
            )
        }
        updateCollapsedMatchIndicator()
    }

    private fun updateMatchDependentControls() {
        val hasMatches = results.isNotEmpty()
        val alpha = if (hasMatches) 1f else DISABLED_ALPHA
        btnPrev.isEnabled = hasMatches
        btnPrev.alpha = alpha
        btnNext.isEnabled = hasMatches
        btnNext.alpha = alpha
        val canReplace = hasMatches && !readOnly
        val replaceAlpha = if (canReplace) 1f else DISABLED_ALPHA
        btnReplace.isEnabled = canReplace
        btnReplace.alpha = replaceAlpha
        btnReplaceAll.isEnabled = canReplace
        btnReplaceAll.alpha = replaceAlpha
    }

    private fun updateCollapsedMatchIndicator() {
        collapsedMatchDot.visibility =
            if (state == State.COLLAPSED && results.isNotEmpty()) View.VISIBLE else View.GONE
    }

    private fun applyTheme() {
        val bgElevated = ContextCompat.getColor(context, EditorUiR.color.vcode_bg_elevated)
        val divider = ContextCompat.getColor(context, EditorUiR.color.vcode_divider)
        val outlineVariant = ContextCompat.getColor(context, EditorUiR.color.vcode_outline_variant)
        val textPrimary = ContextCompat.getColor(context, EditorUiR.color.vcode_text_primary)
        val textSecondary = ContextCompat.getColor(context, EditorUiR.color.vcode_text_secondary)
        val textHint = ContextCompat.getColor(context, EditorUiR.color.vcode_text_hint)
        val accentPrimary = ContextCompat.getColor(context, EditorUiR.color.vcode_accent_primary)
        val onPrimary = ContextCompat.getColor(context, EditorUiR.color.vcode_on_primary)
        val bgCard = ContextCompat.getColor(context, EditorUiR.color.vcode_bg_card)
        val bgSurface = ContextCompat.getColor(context, EditorUiR.color.vcode_bg_surface)
        val accentSuccess = ContextCompat.getColor(context, EditorUiR.color.vcode_accent_success)

        floatingCard.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(CARD_CORNER_RADIUS_DP).toFloat()
            setColor(bgElevated)
            setStroke(dp(1), divider)
        }

        dragHandle.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(999).toFloat()
            setColor(outlineVariant)
        }

        btnToggleReplace.imageTintList = ColorStateList.valueOf(textSecondary)
        btnCollapse.imageTintList = ColorStateList.valueOf(textSecondary)
        btnClose.imageTintList = ColorStateList.valueOf(textPrimary)
        btnPrev.imageTintList = ColorStateList.valueOf(textSecondary)
        btnNext.imageTintList = ColorStateList.valueOf(textSecondary)
        btnClearSearch.imageTintList = ColorStateList.valueOf(textHint)
        btnClearReplace.imageTintList = ColorStateList.valueOf(textHint)

        etSearch.setTextColor(textPrimary)
        etSearch.setHintTextColor(textHint)
        etReplace.setTextColor(textPrimary)
        etReplace.setHintTextColor(textHint)

        styleInputBox(findInputBox, etSearch.hasFocus())
        styleInputBox(replaceInputBox, etReplace.hasFocus())

        btnReplace.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(999).toFloat()
            setColor(bgCard)
            setStroke(dp(1), divider)
        }
        btnReplace.setTextColor(textPrimary)

        btnReplaceAll.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(999).toFloat()
            setColor(accentPrimary)
        }
        btnReplaceAll.setTextColor(onPrimary)

        styleToggleChip(btnToggleCase, caseSensitive)
        styleToggleChip(btnToggleWord, wholeWord)
        styleToggleChip(btnToggleRegex, useRegex)

        collapsedFab.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor((accentPrimary and 0x00FFFFFF) or 0xD9000000.toInt())
            setStroke(dp(1), accentPrimary)
        }
        collapsedFab.imageTintList = ColorStateList.valueOf(bgSurface)

        collapsedMatchDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(accentSuccess)
            setStroke(dp(1.5f), bgSurface)
        }

        updateMatchCountLabel()
    }

    private fun styleInputBox(box: LinearLayout, focused: Boolean) {
        val bgCard = ContextCompat.getColor(context, EditorUiR.color.vcode_bg_card)
        val strokeColor = ContextCompat.getColor(
            context,
            if (focused) EditorUiR.color.vcode_accent_primary else EditorUiR.color.vcode_divider
        )
        val strokeWidth = if (focused) dp(1.5f) else dp(1)
        box.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(INPUT_CORNER_RADIUS_DP).toFloat()
            setColor(bgCard)
            setStroke(strokeWidth, strokeColor)
        }
    }

    private fun styleToggleChip(chip: TextView, selected: Boolean) {
        val bgColor = ContextCompat.getColor(
            context,
            if (selected) EditorUiR.color.vcode_primary_container else EditorUiR.color.vcode_bg_card
        )
        val strokeColor = ContextCompat.getColor(
            context,
            if (selected) EditorUiR.color.vcode_accent_primary else EditorUiR.color.vcode_divider
        )
        val textColor = ContextCompat.getColor(
            context,
            if (selected) EditorUiR.color.vcode_on_primary_container else EditorUiR.color.vcode_text_secondary
        )
        chip.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(TOGGLE_CORNER_RADIUS_DP).toFloat()
            setColor(bgColor)
            setStroke(dp(1), strokeColor)
        }
        chip.setTextColor(textColor)
    }

    private fun dockCardDefaultIfNeeded() {
        if (hasPositionedCard) return
        val parentW = width.toFloat()
        val cardW = (floatingCard.width.takeIf { it > 0 } ?: resolveCardWidthPx()).toFloat()
        val marginH = dp(HORIZONTAL_SAFE_MARGIN_DP).toFloat()
        val marginTop = dp(TOP_SAFE_MARGIN_DP).toFloat()
        val defaultX = max(marginH, parentW - cardW - marginH)
        val (cx, cy) = clampPosition(defaultX, marginTop)
        floatingCard.translationX = cx
        floatingCard.translationY = cy
        rememberedX = cx
        rememberedY = cy
        hasPositionedCard = true
    }

    private fun clampCardIntoBounds() {
        val (cx, cy) = clampPosition(floatingCard.translationX, floatingCard.translationY)
        floatingCard.translationX = cx
        floatingCard.translationY = cy
        rememberedX = cx
        rememberedY = cy
    }

    private fun clampPosition(x: Float, y: Float): Pair<Float, Float> {
        val parentW = width.toFloat()
        val parentH = height.toFloat()
        if (parentW <= 0f || parentH <= 0f) return x to y
        val cardW = (floatingCard.width.takeIf { it > 0 } ?: resolveCardWidthPx()).toFloat()
        val cardH = floatingCard.height.toFloat()
        val marginH = dp(HORIZONTAL_SAFE_MARGIN_DP).toFloat()
        val marginTop = dp(TOP_SAFE_MARGIN_DP).toFloat()
        val marginBottom = dp(BOTTOM_SAFE_MARGIN_DP).toFloat()
        return clampFloatingPosition(
            x = x,
            y = y,
            cardW = cardW,
            cardH = cardH,
            boundsLeft = marginH,
            boundsTop = marginTop,
            boundsRight = max(marginH, parentW - marginH),
            boundsBottom = max(marginTop, parentH - marginBottom)
        )
    }

    private fun computeCardToFabTranslation(): Pair<Float, Float> {
        val parentW = width.toFloat()
        val parentH = height.toFloat()
        val cardW = (floatingCard.width.takeIf { it > 0 } ?: resolveCardWidthPx()).toFloat()
        val cardH = floatingCard.height.toFloat()
        val fabSize = dp(COLLAPSED_FAB_SIZE_DP).toFloat()
        val fabRightMargin = dp(COLLAPSED_FAB_BASE_MARGIN_DP).toFloat()
        val fabBottomMargin = getCollapsedBottomMarginPx().toFloat()
        val fabCenterX = parentW - fabRightMargin - fabSize / 2f
        val fabCenterY = parentH - fabBottomMargin - fabSize / 2f
        return (fabCenterX - cardW / 2f) to (fabCenterY - cardH / 2f)
    }

    private fun animateCardEntrance() {
        if (!areAnimationsEnabled()) {
            floatingCard.alpha = 1f
            floatingCard.scaleX = 1f
            floatingCard.scaleY = 1f
            return
        }
        floatingCard.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(180L)
            .setInterpolator(morphInterpolator)
            .setListener(null)
            .start()
    }

    private fun focusTargetInput(focusReplace: Boolean) {
        val target = if (focusReplace && replaceExpanded) etReplace else etSearch
        target.requestFocus()
        showSoftKeyboard(target)
    }

    private fun showSoftKeyboard(view: View) {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideSoftKeyboard() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(windowToken, 0)
    }

    private fun setState(newState: State) {
        if (state == newState) return
        state = newState
        onStateChanged?.invoke(newState)
    }

    private fun createInputContainer(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), 0, dp(4), 0)
    }

    private fun createStyledEditText(hintRes: Int, imeAction: Int): EditText = EditText(context).apply {
        TextViewCompat.setTextAppearance(this, EditorUiR.style.VCode_TextAppearance_Input)
        background = null
        setHint(hintRes)
        isSingleLine = true
        maxLines = 1
        imeOptions = imeAction
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO
        includeFontPadding = false
        setPadding(0, 0, 0, 0)
        layoutParams = LinearLayout.LayoutParams(
            0,
            LinearLayout.LayoutParams.MATCH_PARENT,
            1f
        )
    }

    private fun createClearButton(onClick: () -> Unit): ImageView = createIconButton(
        resId = EditorUiR.drawable.ic_xmark,
        sizeDp = 32,
        paddingDp = 8,
        contentDesc = context.getString(R.string.vcode_clear_input)
    ).apply {
        visibility = View.GONE
        setOnClickListener { onClick() }
    }

    private fun createIconButton(
        resId: Int,
        sizeDp: Int,
        paddingDp: Int,
        contentDesc: String
    ): ImageView = ImageView(context).apply {
        val sizePx = dp(sizeDp)
        val padPx = dp(paddingDp)
        layoutParams = LinearLayout.LayoutParams(sizePx, sizePx)
        setPadding(padPx, padPx, padPx, padPx)
        setImageResource(resId)
        contentDescription = contentDesc
        isClickable = true
        isFocusable = true
        if (borderlessRippleResId != 0) {
            setBackgroundResource(borderlessRippleResId)
        }
    }

    private fun createPillActionButton(textRes: Int): TextView = TextView(context).apply {
        TextViewCompat.setTextAppearance(this, EditorUiR.style.VCode_TextAppearance_TextButton)
        setText(textRes)
        gravity = Gravity.CENTER
        setPadding(dp(16), 0, dp(16), 0)
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        isClickable = true
        isFocusable = true
    }

    private fun createToggleChip(textRes: Int): TextView = TextView(context).apply {
        TextViewCompat.setTextAppearance(this, EditorUiR.style.VCode_TextAppearance_Description)
        setText(textRes)
        gravity = Gravity.CENTER
        setPadding(dp(12), 0, dp(12), 0)
        minWidth = dp(40)
        includeFontPadding = false
        maxLines = 1
        isClickable = true
        isFocusable = true
    }

    private fun createChipLayoutParams(marginEndDp: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            dp(TOGGLE_HEIGHT_DP)
        ).apply {
            marginEnd = dp(marginEndDp)
        }

    private fun resolveCardWidthPx(parentWidth: Int = width): Int {
        val maxCardPx = dp(MAX_CARD_WIDTH_DP)
        val available = if (parentWidth > 0) {
            parentWidth - dp(HORIZONTAL_SAFE_MARGIN_DP * 2)
        } else {
            resources.displayMetrics.widthPixels - dp(HORIZONTAL_SAFE_MARGIN_DP * 2)
        }
        return min(maxCardPx, max(dp(240), available))
    }

    private fun areAnimationsEnabled(): Boolean =
        android.animation.ValueAnimator.areAnimatorsEnabled()

    private fun resolveBorderlessRippleResId(context: Context): Int {
        val outValue = TypedValue()
        return if (context.theme.resolveAttribute(
                android.R.attr.selectableItemBackgroundBorderless,
                outValue,
                true
            )
        ) {
            outValue.resourceId
        } else {
            0
        }
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        resources.displayMetrics
    ).toInt()

    private fun dp(value: Float): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value,
        resources.displayMetrics
    ).toInt()
}
