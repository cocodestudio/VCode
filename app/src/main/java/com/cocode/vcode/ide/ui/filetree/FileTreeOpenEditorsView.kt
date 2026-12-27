package com.cocode.vcode.ide.ui.filetree

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.data.model.EditorFile
import com.cocode.vcode.ide.ui.util.FileIconHelper
import com.cocode.vcode.ide.utils.FontManager
import com.cocode.vcode.ide.editor.ui.R as EditorUiR

/**
 * Zero-XML collapsible "Open Editors" section placed between the explorer header and file tree.
 * Capped at 160dp max height so open tabs never crowd out the project hierarchy on phones.
 */
class FileTreeOpenEditorsView(context: Context) : LinearLayout(context) {

    var onToggleExpanded: ((Boolean) -> Unit)? = null
    var onSaveAllClick: (() -> Unit)? = null
    var onTabSelected: ((Int) -> Unit)? = null
    var onTabCloseRequested: ((Int) -> Unit)? = null

    private val density = context.resources.displayMetrics.density
    private val chevron: ImageView
    private val titleView: TextView
    private val saveAllButton: TextView
    private val listContainer: LinearLayout
    private val scrollView: ScrollView
    private var isExpanded = false

    init {
        orientation = VERTICAL
        visibility = GONE
        setBackgroundColor(ContextCompat.getColor(context, EditorUiR.color.vcode_bg_surface))

        val rippleValue = TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackground, rippleValue, true)

        val headerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(rippleValue.resourceId)
            isClickable = true
            isFocusable = true
            setPadding(dp(8), 0, dp(10), 0)
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(36))
            setOnClickListener { setExpanded(!isExpanded, notify = true) }
        }

        chevron = ImageView(context).apply {
            setImageResource(EditorUiR.drawable.ic_chevron_right)
            ImageViewCompat.setImageTintList(
                this,
                ColorStateList.valueOf(ContextCompat.getColor(context, EditorUiR.color.vcode_text_secondary))
            )
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LayoutParams(dp(14), dp(14)).apply {
                marginEnd = dp(6)
            }
        }
        headerRow.addView(chevron)

        titleView = TextView(context).apply {
            setTextAppearance(EditorUiR.style.VCode_TextAppearance_FieldLabel)
            setTextColor(ContextCompat.getColor(context, EditorUiR.color.vcode_text_secondary))
            typeface = FontManager.getInstance().getUiSemiBold(context)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        headerRow.addView(titleView)

        val borderlessValue = TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, borderlessValue, true)
        saveAllButton = TextView(context).apply {
            text = context.getString(R.string.vcode_explorer_save_all)
            setTextAppearance(EditorUiR.style.VCode_TextAppearance_Badge)
            setTextColor(ContextCompat.getColor(context, EditorUiR.color.vcode_accent_primary))
            typeface = FontManager.getInstance().getUiSemiBold(context)
            setBackgroundResource(borderlessValue.resourceId)
            isClickable = true
            isFocusable = true
            visibility = GONE
            setPadding(dp(8), dp(4), dp(8), dp(4))
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
            setOnClickListener { onSaveAllClick?.invoke() }
        }
        headerRow.addView(saveAllButton)
        addView(headerRow)

        listContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }

        scrollView = object : ScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val maxHeight = dp(160)
                val cappedSpec = MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST)
                super.onMeasure(widthMeasureSpec, cappedSpec)
            }
        }.apply {
            visibility = GONE
            isVerticalScrollBarEnabled = false
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            addView(listContainer)
        }
        addView(scrollView)

        addView(View(context).apply {
            setBackgroundColor(ContextCompat.getColor(context, EditorUiR.color.vcode_divider))
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, Math.max(1, dp(1)))
        })
    }

    fun setExpanded(expanded: Boolean, notify: Boolean = false) {
        isExpanded = expanded
        chevron.rotation = if (expanded) 90f else 0f
        scrollView.visibility = if (expanded) VISIBLE else GONE
        if (notify) {
            onToggleExpanded?.invoke(expanded)
        }
    }

    fun render(openFiles: List<EditorFile>, activeIndex: Int) {
        if (openFiles.isEmpty()) {
            visibility = GONE
            listContainer.removeAllViews()
            return
        }
        visibility = VISIBLE
        titleView.text = context.getString(R.string.vcode_explorer_open_editors, openFiles.size)
        val hasDirty = openFiles.any { it.isDirty }
        saveAllButton.visibility = if (hasDirty) VISIBLE else GONE

        listContainer.removeAllViews()
        val rippleValue = TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackground, rippleValue, true)
        val borderlessValue = TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, borderlessValue, true)

        val accentColor = ContextCompat.getColor(context, EditorUiR.color.vcode_accent_primary)
        val activeBgColor = (accentColor and 0x00FFFFFF) or 0x1A000000
        val primaryText = ContextCompat.getColor(context, EditorUiR.color.vcode_text_primary)
        val secondaryTint = ColorStateList.valueOf(
            ContextCompat.getColor(context, EditorUiR.color.vcode_text_secondary)
        )

        openFiles.forEachIndexed { index, editorFile ->
            val isActive = index == activeIndex
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
                if (isActive) {
                    setBackgroundColor(activeBgColor)
                } else {
                    setBackgroundResource(rippleValue.resourceId)
                }
                setPadding(dp(20), 0, dp(4), 0)
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(36))
                setOnClickListener { onTabSelected?.invoke(index) }
            }

            val iconView = ImageView(context).apply {
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                layoutParams = LayoutParams(dp(16), dp(16)).apply {
                    marginEnd = dp(8)
                }
            }
            FileIconHelper.setFileIconAndColor(iconView, editorFile.fileName)
            row.addView(iconView)

            val nameView = TextView(context).apply {
                text = editorFile.fileName
                setTextAppearance(EditorUiR.style.VCode_TextAppearance_Description)
                setTextColor(primaryText)
                typeface = if (isActive) {
                    FontManager.getInstance().getUiSemiBold(context)
                } else {
                    FontManager.getInstance().getUiFont(context)
                }
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.MIDDLE
                layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            }
            row.addView(nameView)

            if (editorFile.isDirty) {
                val dirtyDot = View(context).apply {
                    contentDescription = context.getString(R.string.vcode_explorer_unsaved_changes)
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(accentColor)
                    }
                    layoutParams = LayoutParams(dp(6), dp(6)).apply {
                        marginStart = dp(6)
                        marginEnd = dp(2)
                    }
                }
                row.addView(dirtyDot)
            }

            val closeBtn = ImageButton(context).apply {
                setImageResource(EditorUiR.drawable.ic_xmark)
                scaleType = ImageView.ScaleType.FIT_CENTER
                setBackgroundResource(borderlessValue.resourceId)
                ImageViewCompat.setImageTintList(this, secondaryTint)
                contentDescription = context.getString(R.string.vcode_explorer_close_tab)
                val pad = dp(10)
                setPadding(pad, pad, pad, pad)
                layoutParams = LayoutParams(dp(36), dp(36))
                setOnClickListener { onTabCloseRequested?.invoke(index) }
            }
            row.addView(closeBtn)

            listContainer.addView(row)
        }

        scrollView.visibility = if (isExpanded) VISIBLE else GONE
    }

    private fun dp(value: Int): Int = (value * density).toInt()
}
