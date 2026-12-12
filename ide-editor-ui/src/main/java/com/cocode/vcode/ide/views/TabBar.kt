package com.cocode.vcode.ide.views

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.TextViewCompat
import com.cocode.vcode.ide.core.model.FileType
import com.cocode.vcode.ide.data.model.EditorFile
import com.cocode.vcode.ide.editor.ui.R
import com.cocode.vcode.ide.utils.FontManager
import com.cocode.vcode.ide.views.util.ViewIconHelper
import java.util.Objects

/**
 * Horizontal tab bar displaying open editor files.
 * Builds tab item views programmatically to avoid per-tab XML inflation on startup.
 */
class TabBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : HorizontalScrollView(context, attrs, defStyleAttr) {

    fun interface OnTabClickListener {
        fun onTabClick(index: Int)
    }

    fun interface OnTabCloseListener {
        fun onTabClose(index: Int)
    }

    private class TabItemHolder(
        val root: LinearLayout,
        val fileIcon: ImageView,
        val fileName: TextView,
        val dirtyDot: View,
        val closeButton: ImageView
    )

    private val tabContainer: LinearLayout
    private val tabs = mutableListOf<EditorFile>()
    private var activeIndex = -1
    private var tabClickListener: OnTabClickListener? = null
    private var tabCloseListener: OnTabCloseListener? = null
    private var isAutoSaveOn = false

    private val tabMinWidthPx = resources.getDimensionPixelSize(R.dimen.vcode_editor_tab_min_width)
    private val dirtyDotSizePx = resources.getDimensionPixelSize(R.dimen.vcode_tab_dirty_dot_size)
    private val tabPaddingHorizontalPx = dp(12)
    private val fileIconSizePx = dp(14)
    private val fileIconMarginEndPx = dp(6)
    private val dirtyDotMarginStartPx = dp(6)
    private val closeButtonSizePx = dp(32)
    private val closeButtonMarginStartPx = dp(8)
    private val closeButtonPaddingPx = dp(8)
    private val borderlessRippleResId = resolveBorderlessRippleResId(context)

    private var textPrimaryColor = 0
    private var textSecondaryColor = 0
    private var lastNightModeMask = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK

    init {
        isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        resolveThemeColors()
        background = ContextCompat.getDrawable(context, R.drawable.vcode_bg_toolbar)

        tabContainer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT)
        }
        addView(tabContainer)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val nightModeMask = newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK
        if (nightModeMask == lastNightModeMask) return
        lastNightModeMask = nightModeMask

        resolveThemeColors()
        background = ContextCompat.getDrawable(context, R.drawable.vcode_bg_toolbar)
        for (i in 0 until tabContainer.childCount) {
            val holder = tabContainer.getChildAt(i).tag as? TabItemHolder ?: continue
            val file = tabs.getOrNull(i)
            val fileType = file?.fileType ?: FileType.TEXT
            holder.fileIcon.imageTintList = ColorStateList.valueOf(
                ContextCompat.getColor(context, ViewIconHelper.getColorResId(fileType))
            )
            holder.dirtyDot.background =
                ContextCompat.getDrawable(context, R.drawable.vcode_bg_git_status_modified)
            holder.closeButton.imageTintList = ColorStateList.valueOf(textSecondaryColor)
            updateTabActiveState(holder, i == activeIndex)
        }
    }

    /** Replaces the open tab list and updates the active tab selection. */
    fun setTabs(files: List<EditorFile>?, activeIdx: Int) {
        val newTabs = files?.toList().orEmpty()
        var sameTabs = tabs.size == newTabs.size && tabContainer.childCount == newTabs.size
        if (sameTabs) {
            for (i in newTabs.indices) {
                val oldFile = tabs[i]
                val newFile = newTabs[i]
                if (!Objects.equals(oldFile.id, newFile.id)) {
                    sameTabs = false
                    break
                }
            }
        }

        tabs.clear()
        tabs.addAll(newTabs)
        activeIndex = activeIdx

        if (sameTabs) {
            for (i in 0 until tabContainer.childCount) {
                val holder = tabContainer.getChildAt(i).tag as? TabItemHolder ?: continue
                val file = tabs[i]
                holder.fileName.text = getFileName(file)
                updateTabActiveState(holder, i == activeIndex)
                updateTabDirtyState(i, file.isDirty)
            }
            scrollToActiveTab()
            return
        }

        rebuildTabs()
        scrollToActiveTab()
    }

    /** Updates the active tab highlight and scrolls it into view. */
    fun setActiveTab(index: Int) {
        if (index == activeIndex) return
        activeIndex = index

        for (i in 0 until tabContainer.childCount) {
            val holder = tabContainer.getChildAt(i).tag as? TabItemHolder ?: continue
            updateTabActiveState(holder, i == activeIndex)
        }
        scrollToActiveTab()
    }

    fun setAutoSaveOn(autoSaveOn: Boolean) {
        isAutoSaveOn = autoSaveOn
        for (i in tabs.indices) {
            updateTabDirtyState(i, tabs[i].isDirty)
        }
    }

    /** Updates the unsaved changes dot indicator for the tab at [index]. */
    fun updateTabDirtyState(index: Int, dirty: Boolean) {
        val tabView = tabContainer.getChildAt(index) ?: return
        val holder = tabView.tag as? TabItemHolder ?: return
        val file = tabs.getOrNull(index) ?: return

        val showDot = dirty &&
            file.fileType != FileType.API_TESTER &&
            file.fileType != FileType.TERMINAL &&
            !isAutoSaveOn
        holder.dirtyDot.visibility = if (showDot) VISIBLE else GONE
    }

    fun addTab(file: EditorFile?) {
        if (file == null) return
        tabs.add(file)
        tabContainer.addView(createTabView(tabs.size - 1, file))
    }

    fun removeTab(index: Int) {
        if (index < 0 || index >= tabs.size) return
        tabs.removeAt(index)
        tabContainer.removeViewAt(index)
        rebuildTabs()
    }

    fun setOnTabClickListener(listener: OnTabClickListener?) {
        tabClickListener = listener
    }

    fun setOnTabCloseListener(listener: OnTabCloseListener?) {
        tabCloseListener = listener
    }

    private fun rebuildTabs() {
        tabContainer.removeAllViews()
        for (i in tabs.indices) {
            tabContainer.addView(createTabView(i, tabs[i]))
        }
    }

    private fun createTabView(index: Int, file: EditorFile): View {
        val ctx = context
        val fileType = file.fileType ?: FileType.TEXT

        val root = LinearLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumWidth = tabMinWidthPx
            setPaddingRelative(tabPaddingHorizontalPx, 0, tabPaddingHorizontalPx, 0)
            isClickable = true
            isFocusable = true
            foreground = ContextCompat.getDrawable(ctx, R.drawable.vcode_ripple_tab)
        }

        val fileIcon = ImageView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(fileIconSizePx, fileIconSizePx).apply {
                marginEnd = fileIconMarginEndPx
            }
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            setImageResource(ViewIconHelper.getIconResId(fileType))
            imageTintList = ColorStateList.valueOf(
                ContextCompat.getColor(ctx, ViewIconHelper.getColorResId(fileType))
            )
        }

        val fileName = TextView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            maxLines = 1
            TextViewCompat.setTextAppearance(this, R.style.VCode_TextAppearance_EmptyDescription)
            // Apply Medium weight after setTextAppearance so the style does not reset it to Regular.
            typeface = FontManager.getInstance().getUiMedium(ctx)
            text = getFileName(file)
        }

        val showDot = file.isDirty &&
            fileType != FileType.API_TESTER &&
            fileType != FileType.TERMINAL &&
            !isAutoSaveOn

        val dirtyDot = View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(dirtyDotSizePx, dirtyDotSizePx).apply {
                marginStart = dirtyDotMarginStartPx
            }
            background = ContextCompat.getDrawable(ctx, R.drawable.vcode_bg_git_status_modified)
            visibility = if (showDot) VISIBLE else GONE
        }

        val closeButton = ImageView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(closeButtonSizePx, closeButtonSizePx).apply {
                marginStart = closeButtonMarginStartPx
            }
            setPadding(
                closeButtonPaddingPx,
                closeButtonPaddingPx,
                closeButtonPaddingPx,
                closeButtonPaddingPx
            )
            isClickable = true
            isFocusable = true
            contentDescription = ctx.getString(R.string.vcode_action_cancel)
            setImageResource(R.drawable.ic_xmark)
            imageTintList = ColorStateList.valueOf(textSecondaryColor)
            if (borderlessRippleResId != 0) {
                background = ContextCompat.getDrawable(ctx, borderlessRippleResId)
            }
        }

        root.addView(fileIcon)
        root.addView(fileName)
        root.addView(dirtyDot)
        root.addView(closeButton)

        val holder = TabItemHolder(root, fileIcon, fileName, dirtyDot, closeButton)
        root.tag = holder

        updateTabActiveState(holder, index == activeIndex)

        root.setOnClickListener {
            val listener = tabClickListener ?: return@setOnClickListener
            val currentIndex = tabContainer.indexOfChild(root)
            if (currentIndex >= 0) listener.onTabClick(currentIndex)
        }

        closeButton.setOnClickListener {
            val listener = tabCloseListener ?: return@setOnClickListener
            val currentIndex = tabContainer.indexOfChild(root)
            if (currentIndex >= 0) listener.onTabClose(currentIndex)
        }

        return root
    }

    /** Middle-truncates filenames longer than [MAX_TAB_NAME_LENGTH] while preserving the extension. */
    private fun getFileName(file: EditorFile): String? {
        if (file.fileType == FileType.API_TESTER) {
            return "API Tester"
        }
        if (file.fileType == FileType.TERMINAL) {
            val name = file.fileName
            if (name == "Terminal") {
                val terminalCount = tabs.count { it.fileType == FileType.TERMINAL }
                if (terminalCount > 1) {
                    return "Terminal 1"
                }
            }
            return name
        }

        val displayFileName = file.fileName ?: return null
        if (displayFileName.length <= MAX_TAB_NAME_LENGTH) {
            return displayFileName
        }

        val dotIndex = displayFileName.lastIndexOf('.')
        return if (dotIndex > 0) {
            val extension = displayFileName.substring(dotIndex)
            val prefixLength = MAX_TAB_NAME_LENGTH - ELLIPSIS.length - extension.length
            if (prefixLength > 0) {
                displayFileName.substring(0, prefixLength) + ELLIPSIS + extension
            } else {
                val safePrefix = minOf(3, dotIndex)
                displayFileName.substring(0, safePrefix) + ELLIPSIS + extension
            }
        } else {
            displayFileName.substring(0, MAX_TAB_NAME_LENGTH - ELLIPSIS.length) + ELLIPSIS
        }
    }

    private fun updateTabActiveState(holder: TabItemHolder, active: Boolean) {
        holder.root.isSelected = active
        val bgDrawable = if (active) {
            R.drawable.vcode_bg_editor_tab_active
        } else {
            R.drawable.vcode_bg_editor_tab_inactive
        }
        holder.root.background = ContextCompat.getDrawable(context, bgDrawable)
        holder.fileName.setTextColor(if (active) textPrimaryColor else textSecondaryColor)
    }

    private fun scrollToActiveTab() {
        if (activeIndex < 0 || activeIndex >= tabContainer.childCount) return
        val tabView = tabContainer.getChildAt(activeIndex) ?: return
        post {
            val scrollX = tabView.left - (width / 2) + (tabView.width / 2)
            smoothScrollTo(maxOf(0, scrollX), 0)
        }
    }

    private fun resolveThemeColors() {
        textPrimaryColor = ContextCompat.getColor(context, R.color.vcode_text_primary)
        textSecondaryColor = ContextCompat.getColor(context, R.color.vcode_text_secondary)
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()

    private companion object {
        private const val MAX_TAB_NAME_LENGTH = 18
        private const val ELLIPSIS = "..."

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
    }
}
