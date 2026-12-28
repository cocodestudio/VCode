package com.cocode.vcode.ide.views

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.TextViewCompat
import com.cocode.vcode.ide.core.lsp.model.SymbolKind
import com.cocode.vcode.ide.core.model.FileType
import com.cocode.vcode.ide.core.platform.PlatformFileOps
import com.cocode.vcode.ide.editor.ui.R
import com.cocode.vcode.ide.utils.FontManager
import com.cocode.vcode.ide.views.util.ViewDisplayUtils
import com.cocode.vcode.ide.views.util.ViewIconHelper
import java.util.Objects

/**
 * Horizontal navigation trail displaying project root, folder hierarchy, active file,
 * and enclosing AST symbols. Built programmatically to avoid per-segment XML inflation
 * or Compose initialization on the editor's first frame.
 */
class BreadcrumbView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : HorizontalScrollView(context, attrs, defStyleAttr) {

    enum class SegmentType {
        PROJECT,
        FOLDER,
        FILE,
        SYMBOL
    }

    class BreadcrumbSymbol @JvmOverloads constructor(
        name: String?,
        val kind: Int,
        val startOffset: Int,
        val endOffset: Int,
        val selectionStartOffset: Int = startOffset,
        val selectionEndOffset: Int = endOffset,
        val detail: String? = null,
        val depth: Int = 0
    ) {
        val name: String = name ?: ""

        val symbolKind: SymbolKind
            get() = SymbolKind.fromValue(kind)

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is BreadcrumbSymbol) return false
            return kind == other.kind &&
                startOffset == other.startOffset &&
                endOffset == other.endOffset &&
                selectionStartOffset == other.selectionStartOffset &&
                selectionEndOffset == other.selectionEndOffset &&
                depth == other.depth &&
                name == other.name &&
                detail == other.detail
        }

        override fun hashCode(): Int = Objects.hash(
            name,
            kind,
            startOffset,
            endOffset,
            selectionStartOffset,
            selectionEndOffset,
            detail,
            depth
        )

        override fun toString(): String =
            "BreadcrumbSymbol(name='$name', kind=$kind, range=$startOffset..$endOffset, selection=$selectionStartOffset..$selectionEndOffset, depth=$depth)"
    }

    fun interface OnPathSegmentClickListener {
        fun onPathSegmentClick(
            anchorView: View,
            segmentType: SegmentType,
            relativePath: String,
            displayName: String
        )
    }

    fun interface OnPathSegmentLongClickListener {
        fun onPathSegmentLongClick(
            segmentType: SegmentType,
            relativePath: String,
            displayName: String
        )
    }

    fun interface OnSymbolClickListener {
        fun onSymbolClick(anchorView: View, symbol: BreadcrumbSymbol, symbolIndex: Int)
    }

    fun interface OnSymbolLongClickListener {
        fun onSymbolLongClick(symbol: BreadcrumbSymbol)
    }

    private class PathSegmentHolder(
        val type: SegmentType,
        val icon: ImageView,
        val label: TextView,
        val fileType: FileType?,
        var isActive: Boolean
    )

    private class SymbolSegmentHolder(
        val symbol: BreadcrumbSymbol,
        val icon: ImageView,
        val label: TextView,
        val isActive: Boolean
    )

    private val container: LinearLayout

    fun hasSegments(): Boolean = container.childCount > 0
    private var cachedProjectName: String? = null
    private var cachedRelativePath: String? = null
    private var cachedBasePathViewCount: Int = 0
    private var cachedSymbols: List<BreadcrumbSymbol> = emptyList()
    private var hideRootPath: Boolean = false
    private var cachedHideRootPath: Boolean = false

    private var pathSegmentClickListener: OnPathSegmentClickListener? = null
    private var pathSegmentLongClickListener: OnPathSegmentLongClickListener? = null
    private var symbolClickListener: OnSymbolClickListener? = null
    private var symbolLongClickListener: OnSymbolLongClickListener? = null
    private var highlightedSegment: View? = null

    private val selectableItemBgResId = resolveSelectableItemBackgroundResId(context)
    private val containerPadPx = ViewDisplayUtils.dpToPx(context, 16f)
    private val segmentPadHPx = ViewDisplayUtils.dpToPx(context, 4f)
    private val segmentPadVPx = ViewDisplayUtils.dpToPx(context, 2f)
    private val iconSizePx = ViewDisplayUtils.dpToPx(context, 14f)
    private val iconMarginEndPx = ViewDisplayUtils.dpToPx(context, 4f)
    private val chevronMarginPx = ViewDisplayUtils.dpToPx(context, 4f)
    private var lastNightModeMask = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK

    init {
        isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER

        if (background == null) {
            setBackgroundColor(ContextCompat.getColor(context, R.color.vcode_bg_surface))
        }

        container = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(containerPadPx, 0, containerPadPx, 0)
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT)
        }
        addView(container)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val nightModeMask = newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK
        if (nightModeMask == lastNightModeMask) return
        lastNightModeMask = nightModeMask

        setBackgroundColor(ContextCompat.getColor(context, R.color.vcode_bg_surface))
        val hintColor = ContextCompat.getColor(context, R.color.vcode_text_hint)
        val primaryColor = ContextCompat.getColor(context, R.color.vcode_text_primary)
        val secondaryColor = ContextCompat.getColor(context, R.color.vcode_text_secondary)

        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            when (val holder = child.tag) {
                is PathSegmentHolder -> {
                    val textColor = if (holder.isActive) primaryColor else secondaryColor
                    holder.label.setTextColor(textColor)
                    if (holder.type == SegmentType.FILE && holder.fileType != null) {
                        val iconColor = ContextCompat.getColor(
                            context,
                            ViewIconHelper.getColorResId(holder.fileType)
                        )
                        holder.icon.imageTintList = ColorStateList.valueOf(iconColor)
                    } else {
                        holder.icon.imageTintList = ColorStateList.valueOf(textColor)
                    }
                }
                is SymbolSegmentHolder -> {
                    val color = ContextCompat.getColor(
                        context,
                        getSymbolColorResId(holder.symbol.symbolKind, holder.symbol.name, holder.isActive)
                    )
                    holder.label.setTextColor(color)
                    holder.icon.imageTintList = ColorStateList.valueOf(color)
                }
                else -> {
                    if (child is ImageView) {
                        child.imageTintList = ColorStateList.valueOf(hintColor)
                    }
                }
            }
            if (child === highlightedSegment) {
                child.background = ContextCompat.getDrawable(context, R.drawable.vcode_bg_breadcrumb_active)
            }
        }
    }

    fun setOnPathSegmentClickListener(listener: OnPathSegmentClickListener?) {
        pathSegmentClickListener = listener
    }

    fun setOnPathSegmentLongClickListener(listener: OnPathSegmentLongClickListener?) {
        pathSegmentLongClickListener = listener
    }

    fun setOnSymbolClickListener(listener: OnSymbolClickListener?) {
        symbolClickListener = listener
    }

    fun setOnSymbolLongClickListener(listener: OnSymbolLongClickListener?) {
        symbolLongClickListener = listener
    }

    /**
     * Highlights the active dropdown anchor segment with a rounded container pill,
     * or clears the highlight when passed null.
     */
    fun setHideRootPath(hide: Boolean) {
        if (hideRootPath == hide) return
        hideRootPath = hide
        cachedProjectName = null
        cachedRelativePath = null
        cachedBasePathViewCount = 0
    }

    fun setHighlightedSegment(anchorView: View?) {
        val previous = highlightedSegment
        if (previous === anchorView) return
        if (previous != null) {
            applyDefaultSegmentBackground(previous)
        }
        highlightedSegment = anchorView
        if (anchorView != null) {
            anchorView.background = ContextCompat.getDrawable(context, R.drawable.vcode_bg_breadcrumb_active)
        }
    }

    /** Convenience delegation for callers that only specify file path without symbols. */
    fun setPath(projectName: String?, relativePath: String?) {
        setPathAndSymbols(projectName, relativePath, emptyList(), null)
    }

    /**
     * Updates the base project and relative path while clearing stale symbols when the file changes.
     */
    fun updateBasePath(projectName: String?, relativePath: String?) {
        if (cachedProjectName == projectName && cachedRelativePath == relativePath) {
            return
        }
        setPathAndSymbols(projectName, relativePath, emptyList(), symbolClickListener)
    }

    /**
     * Updates the breadcrumb trail with the project name, relative path, and active AST symbols.
     * Skips view reconstruction if the path and symbol chain are identical to the cached state.
     */
    fun setPathAndSymbols(
        projectName: String?,
        relativePath: String?,
        symbols: List<BreadcrumbSymbol>?,
        listener: OnSymbolClickListener?
    ) {
        val safeSymbols = if (!symbols.isNullOrEmpty()) symbols else emptyList()
        if (listener != null) {
            symbolClickListener = listener
        }

        if (cachedProjectName == projectName &&
            cachedRelativePath == relativePath &&
            cachedSymbols == safeSymbols &&
            cachedHideRootPath == hideRootPath
        ) {
            return
        }

        setHighlightedSegment(null)

        val samePath = cachedProjectName == projectName &&
            cachedRelativePath == relativePath &&
            cachedHideRootPath == hideRootPath &&
            cachedBasePathViewCount > 0 &&
            container.childCount >= cachedBasePathViewCount

        if (samePath) {
            val extraViews = container.childCount - cachedBasePathViewCount
            if (extraViews > 0) {
                container.removeViews(cachedBasePathViewCount, extraViews)
            }

            val lastPathView = container.getChildAt(cachedBasePathViewCount - 1)
            val lastHolder = lastPathView?.tag as? PathSegmentHolder
            if (lastHolder != null) {
                lastHolder.isActive = safeSymbols.isEmpty()
                val color = ContextCompat.getColor(
                    context,
                    if (lastHolder.isActive) R.color.vcode_text_primary else R.color.vcode_text_secondary
                )
                lastHolder.label.setTextColor(color)
                if (lastHolder.type != SegmentType.FILE) {
                    lastHolder.icon.imageTintList = ColorStateList.valueOf(color)
                }
            }

            appendSymbolSegments(safeSymbols)
            cachedSymbols = safeSymbols.toList()
            post { fullScroll(FOCUS_RIGHT) }
            return
        }

        cachedProjectName = projectName
        cachedRelativePath = relativePath
        cachedSymbols = safeSymbols.toList()
        cachedHideRootPath = hideRootPath

        container.removeAllViews()

        val hasSymbols = safeSymbols.isNotEmpty()
        val hasPath = !relativePath.isNullOrEmpty()
        val projectLabel = if (!projectName.isNullOrEmpty()) {
            projectName
        } else {
            context.getString(R.string.vcode_breadcrumb_default_project)
        }

        if (!hideRootPath || !hasPath) {
            addPathSegment(
                displayName = projectLabel,
                relativePath = "",
                segmentType = SegmentType.PROJECT,
                isActive = !hasPath && !hasSymbols
            )
        }

        if (hasPath) {
            val normalized = relativePath!!.replace('\\', '/')
            val validParts = normalized.split('/').filter { it.isNotEmpty() }
            val pathBuilder = StringBuilder()
            for (i in validParts.indices) {
                val part = validParts[i]
                if (pathBuilder.isNotEmpty()) {
                    pathBuilder.append('/')
                }
                pathBuilder.append(part)
                if (!hideRootPath || i > 0) {
                    addDivider()
                }

                val isLastPart = i == validParts.lastIndex
                val segmentType = if (isLastPart) SegmentType.FILE else SegmentType.FOLDER
                addPathSegment(
                    displayName = part,
                    relativePath = pathBuilder.toString(),
                    segmentType = segmentType,
                    isActive = isLastPart && !hasSymbols
                )
            }
        }

        cachedBasePathViewCount = container.childCount

        if (hasSymbols) {
            appendSymbolSegments(safeSymbols)
        }

        post { fullScroll(FOCUS_RIGHT) }
    }

    private fun appendSymbolSegments(symbols: List<BreadcrumbSymbol>) {
        for (i in symbols.indices) {
            addDivider()
            addSymbolSegment(symbols[i], i, i == symbols.lastIndex)
        }
    }

    private fun addPathSegment(
        displayName: String,
        relativePath: String,
        segmentType: SegmentType,
        isActive: Boolean
    ) {
        val ctx = context
        val fileType = if (segmentType == SegmentType.FILE) {
            FileType.fromExtension(PlatformFileOps.getExtension(displayName.lowercase()))
        } else {
            null
        }

        val segmentView = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(segmentPadHPx, segmentPadVPx, segmentPadHPx, segmentPadVPx)
            isClickable = true
            isFocusable = true
            applyDefaultSegmentBackground(this)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val textColor = ContextCompat.getColor(
            ctx,
            if (isActive) R.color.vcode_text_primary else R.color.vcode_text_secondary
        )

        val iconView = ImageView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(iconSizePx, iconSizePx).apply {
                marginEnd = iconMarginEndPx
            }
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            if (fileType != null) {
                setImageResource(ViewIconHelper.getIconResId(fileType))
                imageTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(ctx, ViewIconHelper.getColorResId(fileType))
                )
            } else {
                setImageResource(R.drawable.ic_folder)
                imageTintList = ColorStateList.valueOf(textColor)
            }
        }

        val labelView = TextView(ctx).apply {
            text = displayName
            maxLines = 1
            includeFontPadding = false
            TextViewCompat.setTextAppearance(this, R.style.VCode_TextAppearance_Description)
            typeface = if (isActive) {
                FontManager.getInstance().getUiMedium(ctx)
            } else {
                FontManager.getInstance().getUiFont(ctx)
            }
            setTextColor(textColor)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        segmentView.addView(iconView)
        segmentView.addView(labelView)
        segmentView.tag = PathSegmentHolder(segmentType, iconView, labelView, fileType, isActive)
        segmentView.setOnClickListener { view ->
            pathSegmentClickListener?.onPathSegmentClick(view, segmentType, relativePath, displayName)
        }
        segmentView.setOnLongClickListener { view ->
            val listener = pathSegmentLongClickListener ?: return@setOnLongClickListener false
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            listener.onPathSegmentLongClick(segmentType, relativePath, displayName)
            true
        }

        container.addView(segmentView)
    }

    private fun addSymbolSegment(symbol: BreadcrumbSymbol, symbolIndex: Int, isActive: Boolean) {
        val ctx = context
        val color = ContextCompat.getColor(ctx, getSymbolColorResId(symbol.symbolKind, symbol.name, isActive))

        val segmentView = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(segmentPadHPx, segmentPadVPx, segmentPadHPx, segmentPadVPx)
            isClickable = true
            isFocusable = true
            applyDefaultSegmentBackground(this)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val iconView = ImageView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(iconSizePx, iconSizePx).apply {
                marginEnd = iconMarginEndPx
            }
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            setImageResource(getSymbolIconResId(symbol.symbolKind))
            imageTintList = ColorStateList.valueOf(color)
        }

        val labelView = TextView(ctx).apply {
            text = symbol.name
            maxLines = 1
            includeFontPadding = false
            TextViewCompat.setTextAppearance(this, R.style.VCode_TextAppearance_Code_Small)
            setTypeface(
                FontManager.getInstance().getCodeFont(ctx),
                if (isActive) Typeface.BOLD else Typeface.NORMAL
            )
            setTextColor(color)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        segmentView.addView(iconView)
        segmentView.addView(labelView)
        segmentView.tag = SymbolSegmentHolder(symbol, iconView, labelView, isActive)

        segmentView.setOnClickListener { view ->
            symbolClickListener?.onSymbolClick(view, symbol, symbolIndex)
        }
        segmentView.setOnLongClickListener { view ->
            val listener = symbolLongClickListener ?: return@setOnLongClickListener false
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            listener.onSymbolLongClick(symbol)
            true
        }

        container.addView(segmentView)
    }

    private fun addDivider() {
        val iv = ImageView(context).apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_chevron_right))
            imageTintList = ColorStateList.valueOf(
                ContextCompat.getColor(context, R.color.vcode_text_hint)
            )
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LinearLayout.LayoutParams(iconSizePx, iconSizePx).apply {
                marginStart = chevronMarginPx
                marginEnd = chevronMarginPx
                gravity = Gravity.CENTER_VERTICAL
            }
        }
        container.addView(iv)
    }

    private fun applyDefaultSegmentBackground(view: View) {
        if (selectableItemBgResId != 0) {
            view.setBackgroundResource(selectableItemBgResId)
        } else {
            view.background = null
        }
    }

    companion object {
        @JvmStatic
        fun getSymbolIconResId(kind: SymbolKind): Int = when (kind) {
            SymbolKind.CLASS,
            SymbolKind.INTERFACE,
            SymbolKind.ENUM,
            SymbolKind.STRUCT,
            SymbolKind.NAMESPACE,
            SymbolKind.PACKAGE -> R.drawable.ic_symbol_class
            SymbolKind.FUNCTION,
            SymbolKind.METHOD,
            SymbolKind.CONSTRUCTOR -> R.drawable.ic_symbol_function
            SymbolKind.VARIABLE,
            SymbolKind.CONSTANT,
            SymbolKind.ENUM_MEMBER -> R.drawable.ic_symbol_variable
            SymbolKind.FIELD,
            SymbolKind.PROPERTY,
            SymbolKind.KEY,
            SymbolKind.OBJECT,
            SymbolKind.ARRAY -> R.drawable.ic_symbol_property
            SymbolKind.STRING -> R.drawable.ic_file_lines
            SymbolKind.MODULE -> R.drawable.ic_code
            else -> R.drawable.ic_code
        }

        @JvmStatic
        fun getSymbolColorResId(kind: SymbolKind, name: String, isActive: Boolean): Int {
            if (!isActive) {
                return R.color.vcode_text_secondary
            }
            return when (kind) {
                SymbolKind.CLASS,
                SymbolKind.INTERFACE,
                SymbolKind.ENUM,
                SymbolKind.STRUCT,
                SymbolKind.NAMESPACE -> R.color.vcode_accent_secondary
                SymbolKind.FUNCTION,
                SymbolKind.METHOD,
                SymbolKind.CONSTRUCTOR -> R.color.vcode_accent_primary
                SymbolKind.VARIABLE,
                SymbolKind.CONSTANT,
                SymbolKind.ENUM_MEMBER -> R.color.vcode_lang_ts
                SymbolKind.FIELD,
                SymbolKind.MODULE -> {
                    when {
                        name.startsWith("<") -> R.color.vcode_lang_html
                        name.startsWith(".") || name.startsWith("@") -> R.color.vcode_lang_css
                        else -> R.color.vcode_lang_ts
                    }
                }
                SymbolKind.PROPERTY,
                SymbolKind.KEY -> R.color.vcode_lang_css
                SymbolKind.STRING -> R.color.vcode_lang_md
                else -> R.color.vcode_text_primary
            }
        }

        private fun resolveSelectableItemBackgroundResId(context: Context): Int {
            val outValue = TypedValue()
            return if (context.theme.resolveAttribute(
                    android.R.attr.selectableItemBackground,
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
