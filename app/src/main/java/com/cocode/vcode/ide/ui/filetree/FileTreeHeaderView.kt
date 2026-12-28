package com.cocode.vcode.ide.ui.filetree

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.utils.FontManager
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.cocode.vcode.ide.editor.ui.R as EditorUiR

/**
 * Zero-XML single-row explorer header containing:
 * - Title row (48dp): Explorer/project title + optional tablet pin + overflow options button
 * - Collapsible inline quick-filter bar (triggered from overflow menu)
 * - Selection mode replacement header when multi-select is active
 * - Slim 2dp indeterminate loading indicator pinned along the bottom hairline
 */
class FileTreeHeaderView(context: Context) : LinearLayout(context) {

    var onOverflowClick: ((View) -> Unit)? = null
    var onPinToggleClick: (() -> Unit)? = null
    var onFilterQueryChanged: ((String) -> Unit)? = null
    var onFilterVisibilityChanged: ((Boolean) -> Unit)? = null

    var onSelectionExitClick: (() -> Unit)? = null
    var onSelectionSelectAllClick: (() -> Unit)? = null
    var onSelectionClearClick: (() -> Unit)? = null
    var onSelectionCopyClick: (() -> Unit)? = null
    var onSelectionCutClick: (() -> Unit)? = null
    var onSelectionMoveClick: (() -> Unit)? = null
    var onSelectionGitToggleClick: (() -> Unit)? = null
    var onSelectionDeleteClick: (() -> Unit)? = null

    private val density = context.resources.displayMetrics.density
    private val normalContainer: LinearLayout
    private val titleView: TextView
    private val pinButton: ImageButton
    private val overflowButton: ImageButton
    private val filterContainer: LinearLayout
    private val filterInput: EditText
    private val matchCountBadge: TextView
    private val clearFilterButton: ImageButton
    private val loadingBar: LinearProgressIndicator

    private val selectionContainer: LinearLayout
    private val selectionCountTitle: TextView
    private val selectionCopyBtn: ImageButton
    private val selectionCutBtn: ImageButton
    private val selectionMoveBtn: ImageButton
    private val selectionGitBtn: ImageButton
    private val selectionDeleteBtn: ImageButton

    private var filterVisible = false
    private var suppressWatcher = false
    private var tabletPinned = false

    init {
        orientation = VERTICAL
        setBackgroundColor(ContextCompat.getColor(context, EditorUiR.color.vcode_bg_surface))

        normalContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }

        // Row 1: Title + optional tablet pin + overflow
        val titleRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(4), dp(8), dp(2))
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(48))
        }

        titleView = TextView(context).apply {
            text = context.getString(R.string.vcode_file_explorer)
            setTextAppearance(EditorUiR.style.VCode_TextAppearance_DialogTitle)
            setTextColor(ContextCompat.getColor(context, EditorUiR.color.vcode_text_primary))
            typeface = FontManager.getInstance().getUiSemiBold(context)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        titleRow.addView(titleView)

        pinButton = createIconButton(
            iconRes = R.drawable.ic_thumbtack,
            contentDescRes = R.string.vcode_explorer_pin_pane,
            sizeDp = 40,
            paddingDp = 10
        ).apply {
            visibility = GONE
            rotation = 45f
            setOnClickListener { onPinToggleClick?.invoke() }
        }
        titleRow.addView(pinButton)

        overflowButton = createIconButton(
            iconRes = EditorUiR.drawable.ic_ellipsis_vertical,
            contentDescRes = R.string.vcode_explorer_options,
            sizeDp = 40,
            paddingDp = 10
        ).apply {
            setOnClickListener { onOverflowClick?.invoke(it) }
        }
        titleRow.addView(overflowButton)
        normalContainer.addView(titleRow)

        // Collapsible quick-filter input bar
        filterContainer = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = GONE
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(ContextCompat.getColor(context, EditorUiR.color.vcode_bg_elevated))
                setStroke(dp(1), ContextCompat.getColor(context, EditorUiR.color.vcode_outline))
            }
            setPadding(dp(12), 0, dp(4), 0)
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(44)).apply {
                leftMargin = dp(12)
                rightMargin = dp(12)
                bottomMargin = dp(8)
            }
        }

        val searchIcon = ImageView(context).apply {
            setImageResource(EditorUiR.drawable.ic_magnifying_glass)
            ImageViewCompat.setImageTintList(
                this,
                ColorStateList.valueOf(ContextCompat.getColor(context, EditorUiR.color.vcode_text_hint))
            )
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LayoutParams(dp(16), dp(16)).apply {
                rightMargin = dp(8)
            }
        }
        filterContainer.addView(searchIcon)

        filterInput = EditText(context).apply {
            background = null
            hint = context.getString(R.string.vcode_explorer_filter_hint)
            setTextAppearance(EditorUiR.style.VCode_TextAppearance_Input)
            setTextColor(ContextCompat.getColor(context, EditorUiR.color.vcode_text_primary))
            setHintTextColor(ContextCompat.getColor(context, EditorUiR.color.vcode_text_hint))
            typeface = FontManager.getInstance().getUiFont(context)
            isSingleLine = true
            maxLines = 1
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    val query = s?.toString().orEmpty()
                    clearFilterButton.visibility = if (query.isNotEmpty()) VISIBLE else GONE
                    if (!suppressWatcher) {
                        onFilterQueryChanged?.invoke(query)
                    }
                }
            })
        }
        filterContainer.addView(filterInput)

        matchCountBadge = TextView(context).apply {
            visibility = GONE
            setTextAppearance(EditorUiR.style.VCode_TextAppearance_Badge)
            setTextColor(ContextCompat.getColor(context, EditorUiR.color.vcode_text_secondary))
            typeface = FontManager.getInstance().getUiSemiBold(context)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(6).toFloat()
                setColor(ContextCompat.getColor(context, EditorUiR.color.vcode_bg_card))
            }
            setPadding(dp(6), dp(2), dp(6), dp(2))
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(4)
                rightMargin = dp(2)
            }
        }
        filterContainer.addView(matchCountBadge)

        clearFilterButton = createIconButton(
            iconRes = EditorUiR.drawable.ic_xmark,
            contentDescRes = R.string.vcode_explorer_clear_filter,
            sizeDp = 36,
            paddingDp = 10
        ).apply {
            visibility = GONE
            setOnClickListener { clearFilter(hideBar = false) }
        }
        filterContainer.addView(clearFilterButton)
        normalContainer.addView(filterContainer)
        addView(normalContainer)

        // Selection mode replacement header (visible only when multi-select is active)
        selectionContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            visibility = GONE
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }

        val selTopRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(2))
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(48))
        }

        val exitSelBtn = createIconButton(
            iconRes = EditorUiR.drawable.ic_xmark,
            contentDescRes = R.string.vcode_explorer_exit_selection,
            sizeDp = 40,
            paddingDp = 10
        ).apply {
            setOnClickListener { onSelectionExitClick?.invoke() }
        }
        selTopRow.addView(exitSelBtn)

        selectionCountTitle = TextView(context).apply {
            setTextAppearance(EditorUiR.style.VCode_TextAppearance_DialogTitle)
            setTextColor(ContextCompat.getColor(context, EditorUiR.color.vcode_text_primary))
            typeface = FontManager.getInstance().getUiSemiBold(context)
            maxLines = 1
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(4)
            }
        }
        selTopRow.addView(selectionCountTitle)

        val borderlessAttr = TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, borderlessAttr, true)
        val selectAllBtn = TextView(context).apply {
            text = context.getString(R.string.vcode_explorer_select_all)
            setTextAppearance(EditorUiR.style.VCode_TextAppearance_Badge)
            setTextColor(ContextCompat.getColor(context, EditorUiR.color.vcode_accent_primary))
            typeface = FontManager.getInstance().getUiSemiBold(context)
            setBackgroundResource(borderlessAttr.resourceId)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setOnClickListener { onSelectionSelectAllClick?.invoke() }
        }
        selTopRow.addView(selectAllBtn)

        val clearSelBtn = TextView(context).apply {
            text = context.getString(R.string.vcode_explorer_clear_selection)
            setTextAppearance(EditorUiR.style.VCode_TextAppearance_Badge)
            setTextColor(ContextCompat.getColor(context, EditorUiR.color.vcode_text_secondary))
            typeface = FontManager.getInstance().getUiSemiBold(context)
            setBackgroundResource(borderlessAttr.resourceId)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setOnClickListener { onSelectionClearClick?.invoke() }
        }
        selTopRow.addView(clearSelBtn)
        selectionContainer.addView(selTopRow)

        val selActionRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(8), dp(4))
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(40))
        }

        selectionCopyBtn = createStripButton(EditorUiR.drawable.ic_copy, EditorUiR.string.vcode_action_copy) {
            onSelectionCopyClick?.invoke()
        }
        selectionCutBtn = createStripButton(R.drawable.ic_scissors, EditorUiR.string.vcode_action_cut) {
            onSelectionCutClick?.invoke()
        }
        selectionMoveBtn = createStripButton(R.drawable.ic_folder_open, R.string.vcode_explorer_move_to) {
            onSelectionMoveClick?.invoke()
        }
        selectionGitBtn = createStripButton(R.drawable.ic_plus, R.string.vcode_explorer_stage_selected) {
            onSelectionGitToggleClick?.invoke()
        }
        selectionDeleteBtn = createStripButton(R.drawable.ic_trash, R.string.vcode_action_delete) {
            onSelectionDeleteClick?.invoke()
        }.apply {
            ImageViewCompat.setImageTintList(
                this,
                ColorStateList.valueOf(ContextCompat.getColor(context, EditorUiR.color.vcode_accent_error))
            )
        }

        selActionRow.addView(selectionCopyBtn)
        selActionRow.addView(selectionCutBtn)
        selActionRow.addView(selectionMoveBtn)
        selActionRow.addView(selectionGitBtn)
        selActionRow.addView(selectionDeleteBtn)
        selectionContainer.addView(selActionRow)
        addView(selectionContainer)

        // Slim indeterminate loading bar above divider
        loadingBar = LinearProgressIndicator(context).apply {
            isIndeterminate = true
            visibility = GONE
            trackThickness = dp(2)
            setIndicatorColor(ContextCompat.getColor(context, EditorUiR.color.vcode_accent_primary))
            trackColor = ContextCompat.getColor(context, android.R.color.transparent)
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(2))
        }
        addView(loadingBar)

        // Bottom hairline divider
        val divider = View(context).apply {
            setBackgroundColor(ContextCompat.getColor(context, EditorUiR.color.vcode_divider))
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(1))
        }
        addView(divider)
    }

    fun setTitle(title: String?) {
        titleView.text = if (!title.isNullOrBlank()) title else context.getString(R.string.vcode_file_explorer)
    }

    fun setTabletPinControls(eligible: Boolean, pinned: Boolean) {
        tabletPinned = pinned
        pinButton.visibility = if (eligible) VISIBLE else GONE
        if (eligible) {
            val descRes = if (pinned) R.string.vcode_explorer_unpin_pane else R.string.vcode_explorer_pin_pane
            val colorRes = if (pinned) EditorUiR.color.vcode_accent_primary else EditorUiR.color.vcode_text_secondary
            val label = context.getString(descRes)
            pinButton.setImageResource(R.drawable.ic_thumbtack)
            pinButton.rotation = if (pinned) 0f else 45f
            pinButton.contentDescription = label
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) pinButton.tooltipText = label
            ImageViewCompat.setImageTintList(
                pinButton,
                ColorStateList.valueOf(ContextCompat.getColor(context, colorRes))
            )
        }
    }

    fun renderSelectionMode(active: Boolean, selectedCount: Int, showGitAction: Boolean, allSelectedStaged: Boolean) {
        normalContainer.visibility = if (active) GONE else VISIBLE
        selectionContainer.visibility = if (active) VISIBLE else GONE
        if (!active) return
        selectionCountTitle.text = context.getString(R.string.vcode_explorer_selected_count, selectedCount)
        val hasItems = selectedCount > 0
        selectionCopyBtn.isEnabled = hasItems
        selectionCutBtn.isEnabled = hasItems
        selectionMoveBtn.isEnabled = hasItems
        selectionDeleteBtn.isEnabled = hasItems
        selectionCopyBtn.alpha = if (hasItems) 1f else 0.4f
        selectionCutBtn.alpha = if (hasItems) 1f else 0.4f
        selectionMoveBtn.alpha = if (hasItems) 1f else 0.4f
        selectionDeleteBtn.alpha = if (hasItems) 1f else 0.4f
        selectionGitBtn.visibility = if (showGitAction) VISIBLE else GONE
        selectionGitBtn.isEnabled = hasItems
        selectionGitBtn.alpha = if (hasItems) 1f else 0.4f
        val gitDesc = context.getString(
            if (allSelectedStaged) R.string.vcode_explorer_unstage_selected else R.string.vcode_explorer_stage_selected
        )
        selectionGitBtn.contentDescription = gitDesc
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) selectionGitBtn.tooltipText = gitDesc
    }

    fun setLoading(loading: Boolean) {
        loadingBar.visibility = if (loading) VISIBLE else GONE
    }

    fun setFilterVisible(visible: Boolean, requestFocus: Boolean = false) {
        filterVisible = visible
        filterContainer.visibility = if (visible) VISIBLE else GONE
        if (visible && requestFocus) {
            filterInput.requestFocus()
        } else if (!visible) {
            clearFilter(hideBar = false)
            filterInput.clearFocus()
        }
        onFilterVisibilityChanged?.invoke(visible)
    }

    fun isFilterVisible(): Boolean = filterVisible

    fun getOverflowButtonView(): View = overflowButton

    fun getPinButtonView(): View = pinButton

    fun getFilterQuery(): String = filterInput.text?.toString().orEmpty()

    fun clearFilter(hideBar: Boolean = false) {
        if (filterInput.text?.isNotEmpty() == true) {
            suppressWatcher = true
            filterInput.setText("")
            suppressWatcher = false
            clearFilterButton.visibility = GONE
            matchCountBadge.visibility = GONE
            onFilterQueryChanged?.invoke("")
        }
        if (hideBar && filterVisible) {
            setFilterVisible(false)
        }
    }

    fun updateFilterMatchCount(query: String, count: Int) {
        if (query.isBlank()) {
            matchCountBadge.visibility = GONE
        } else {
            matchCountBadge.text = count.toString()
            matchCountBadge.visibility = VISIBLE
        }
    }

    private fun createStripButton(
        @DrawableRes iconRes: Int,
        @StringRes contentDescRes: Int,
        onClick: () -> Unit
    ): ImageButton = createIconButton(iconRes, contentDescRes, sizeDp = 40, paddingDp = 10).apply {
        layoutParams = LayoutParams(0, dp(40), 1f)
        setOnClickListener { onClick() }
    }

    private fun createIconButton(
        @DrawableRes iconRes: Int,
        @StringRes contentDescRes: Int,
        sizeDp: Int,
        paddingDp: Int
    ): ImageButton {
        val label = context.getString(contentDescRes)
        val outValue = TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, outValue, true)
        return ImageButton(context).apply {
            setImageResource(iconRes)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundResource(outValue.resourceId)
            ImageViewCompat.setImageTintList(
                this,
                ColorStateList.valueOf(ContextCompat.getColor(context, EditorUiR.color.vcode_text_secondary))
            )
            contentDescription = label
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                tooltipText = label
            }
            val p = dp(paddingDp)
            setPadding(p, p, p, p)
            layoutParams = LayoutParams(dp(sizeDp), dp(sizeDp))
        }
    }

    private fun dp(value: Int): Int = (value * density).toInt()
}
