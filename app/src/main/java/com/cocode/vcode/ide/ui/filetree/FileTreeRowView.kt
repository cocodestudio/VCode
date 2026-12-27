package com.cocode.vcode.ide.ui.filetree

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.widget.ImageViewCompat
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.data.filetree.DiagnosticCountBadge
import com.cocode.vcode.ide.utils.FontManager
import com.cocode.vcode.ide.views.GitStatusBadge
import java.util.Locale
import com.cocode.vcode.ide.editor.ui.R as EditorUiR

/**
 * Zero-XML tree row view drawing hairline indent guides and active-file highlights
 * directly on the Canvas with zero per-frame allocations in [onDraw].
 */
class FileTreeRowView(
    context: Context,
    private val indentWidthPx: Int
) : LinearLayout(context) {

    val indentSpacer: Space
    val selectionCheck: ImageView
    val chevron: ImageView
    val icon: ImageView
    val nameView: TextView
    val dirtyDot: View
    val diagnosticBadge: TextView
    val gitStatusBadge: GitStatusBadge

    private val density = context.resources.displayMetrics.density
    private val startMarginPx = dp(4)
    private val chevronSizePx = dp(16)
    private val chevronEndMarginPx = dp(4)
    private val chevronCenterOffsetPx = startMarginPx + chevronSizePx / 2f
    private val highlightInsetHPx = dp(6).toFloat()
    private val highlightInsetVPx = dp(2).toFloat()
    private val highlightRadiusPx = dp(10).toFloat()
    private val activeBarWidthPx = 2.5f * density

    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = Math.max(1f, density)
        color = ContextCompat.getColor(context, EditorUiR.color.vcode_divider)
    }

    private val surfaceBgColor = ContextCompat.getColor(context, EditorUiR.color.vcode_bg_surface)
    private val accentColor = ContextCompat.getColor(context, EditorUiR.color.vcode_accent_primary)

    private val activeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        val tint = ColorUtils.setAlphaComponent(accentColor, (0.12f * 255).toInt())
        color = ColorUtils.compositeColors(tint, surfaceBgColor)
    }

    private val activeBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = accentColor
    }

    private val selectedBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        val tint = ColorUtils.setAlphaComponent(accentColor, (0.10f * 255).toInt())
        color = ColorUtils.compositeColors(tint, surfaceBgColor)
    }

    private val highlightRect = RectF()
    private val activeBarRect = RectF()

    private var currentDepth = 0
    private var isActiveRow = false
    private var isSelectedRow = false
    private val hintColor = ContextCompat.getColor(context, EditorUiR.color.vcode_text_hint)
    private val errorColor = ContextCompat.getColor(context, EditorUiR.color.vcode_accent_error)
    private val warningColor = ContextCompat.getColor(context, EditorUiR.color.vcode_accent_warning)
    private val errorBadgeBg = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(6).toFloat()
        setColor((errorColor and 0x00FFFFFF) or 0x24000000)
    }
    private val warningBadgeBg = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(6).toFloat()
        setColor((warningColor and 0x00FFFFFF) or 0x24000000)
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        isFocusable = true
        setWillNotDraw(false)
        val itemHeight = resources.getDimensionPixelSize(EditorUiR.dimen.vcode_file_tree_item_height)
        layoutParams = ViewGroup.LayoutParams(LayoutParams.MATCH_PARENT, itemHeight)
        setPadding(0, 0, dp(12), 0)

        val rippleValue = TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackground, rippleValue, true)
        setBackgroundResource(rippleValue.resourceId)

        indentSpacer = Space(context).apply {
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT)
        }
        addView(indentSpacer)

        selectionCheck = ImageView(context).apply {
            visibility = GONE
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            setImageResource(R.drawable.ic_check)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setStroke(dp(1), hintColor)
                setColor(ContextCompat.getColor(context, android.R.color.transparent))
            }
            val pad = dp(3)
            setPadding(pad, pad, pad, pad)
            layoutParams = LayoutParams(dp(18), dp(18)).apply {
                marginStart = dp(4)
                marginEnd = dp(4)
            }
        }
        addView(selectionCheck)

        chevron = ImageView(context).apply {
            setImageResource(EditorUiR.drawable.ic_chevron_right)
            ImageViewCompat.setImageTintList(
                this,
                ColorStateList.valueOf(ContextCompat.getColor(context, EditorUiR.color.vcode_text_secondary))
            )
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LayoutParams(chevronSizePx, chevronSizePx).apply {
                marginStart = startMarginPx
                marginEnd = chevronEndMarginPx
            }
        }
        addView(chevron)

        icon = ImageView(context).apply {
            setImageResource(EditorUiR.drawable.ic_folder)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LayoutParams(dp(18), dp(18)).apply {
                marginEnd = dp(8)
            }
        }
        addView(icon)

        nameView = TextView(context).apply {
            setTextAppearance(EditorUiR.style.VCode_TextAppearance_EmptyDescription)
            setTextColor(ContextCompat.getColor(context, EditorUiR.color.vcode_text_primary))
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            typeface = FontManager.getInstance().getUiMedium(context)
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        addView(nameView)

        dirtyDot = View(context).apply {
            visibility = GONE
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
        addView(dirtyDot)

        diagnosticBadge = TextView(context).apply {
            visibility = GONE
            setTextAppearance(EditorUiR.style.VCode_TextAppearance_Badge)
            typeface = FontManager.getInstance().getUiSemiBold(context)
            includeFontPadding = false
            setPadding(dp(5), dp(1), dp(5), dp(1))
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(4)
                marginEnd = dp(2)
            }
        }
        addView(diagnosticBadge)

        gitStatusBadge = GitStatusBadge(context).apply {
            visibility = GONE
            val badgeSize = resources.getDimensionPixelSize(EditorUiR.dimen.vcode_git_status_icon_size)
            layoutParams = LayoutParams(badgeSize, badgeSize).apply {
                marginStart = dp(8)
            }
        }
        addView(gitStatusBadge)
    }

    fun setDepth(depth: Int) {
        if (currentDepth != depth) {
            currentDepth = depth
            val params = indentSpacer.layoutParams
            params.width = depth * indentWidthPx
            indentSpacer.layoutParams = params
            invalidate()
        } else {
            val targetWidth = depth * indentWidthPx
            if (indentSpacer.layoutParams.width != targetWidth) {
                indentSpacer.layoutParams.width = targetWidth
                indentSpacer.requestLayout()
            }
        }
    }

    fun setActive(active: Boolean) {
        if (isActiveRow != active) {
            isActiveRow = active
            invalidate()
        }
    }

    fun setSelectionIndicator(selectionMode: Boolean, selected: Boolean) {
        selectionCheck.visibility = if (selectionMode) VISIBLE else GONE
        if (selectionMode) {
            val circle = selectionCheck.background as? GradientDrawable
            if (selected) {
                circle?.setColor(accentColor)
                circle?.setStroke(dp(1), accentColor)
                selectionCheck.setImageResource(R.drawable.ic_check)
                ImageViewCompat.setImageTintList(
                    selectionCheck,
                    ColorStateList.valueOf(ContextCompat.getColor(context, EditorUiR.color.vcode_on_primary))
                )
            } else {
                circle?.setColor(ContextCompat.getColor(context, android.R.color.transparent))
                circle?.setStroke(dp(1), hintColor)
                selectionCheck.setImageDrawable(null)
            }
        }
        if (isSelectedRow != selected) {
            isSelectedRow = selected
            invalidate()
        }
    }

    fun setDirty(dirty: Boolean) {
        dirtyDot.visibility = if (dirty) VISIBLE else GONE
    }

    fun setDiagnosticBadge(badge: DiagnosticCountBadge?) {
        if (badge == null || !badge.hasAny()) {
            diagnosticBadge.visibility = GONE
            return
        }
        diagnosticBadge.visibility = VISIBLE
        if (badge.hasErrors()) {
            diagnosticBadge.text = if (badge.errorCount > 99) "99+" else badge.errorCount.toString()
            diagnosticBadge.setTextColor(errorColor)
            diagnosticBadge.background = errorBadgeBg
        } else {
            diagnosticBadge.text = if (badge.warningCount > 99) "99+" else badge.warningCount.toString()
            diagnosticBadge.setTextColor(warningColor)
            diagnosticBadge.background = warningBadgeBg
        }
    }

    fun setExpandedState(expanded: Boolean, animate: Boolean) {
        val targetRotation = if (expanded) 90f else 0f
        chevron.animate().cancel()
        if (animate) {
            chevron.animate().rotation(targetRotation).setDuration(140L).start()
        } else {
            chevron.rotation = targetRotation
        }
    }

    /**
     * Renders the row label, muting compact-folder separators (`/`) and highlighting
     * active quick-filter matches when present.
     */
    fun setFormattedLabel(text: String, highlightQuery: String) {
        val hasSlash = text.contains('/')
        val query = highlightQuery.trim()
        val hasQuery = query.isNotEmpty()
        if (!hasSlash && !hasQuery) {
            nameView.text = text
            return
        }
        val spannable = SpannableStringBuilder(text)
        if (hasSlash) {
            var idx = text.indexOf('/')
            while (idx >= 0) {
                spannable.setSpan(
                    ForegroundColorSpan(hintColor),
                    idx,
                    idx + 1,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                idx = text.indexOf('/', idx + 1)
            }
        }
        if (hasQuery) {
            val lowerText = text.lowercase(Locale.ROOT)
            val lowerQuery = query.lowercase(Locale.ROOT)
            var start = lowerText.indexOf(lowerQuery)
            while (start >= 0) {
                val end = start + lowerQuery.length
                spannable.setSpan(
                    ForegroundColorSpan(accentColor),
                    start,
                    end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                spannable.setSpan(
                    StyleSpan(Typeface.BOLD),
                    start,
                    end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                start = lowerText.indexOf(lowerQuery, end)
            }
        }
        nameView.text = spannable
    }

    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat()
        val w = width.toFloat()
        val hasHighlight = isSelectedRow || isActiveRow

        if (currentDepth > 0) {
            if (hasHighlight) {
                val pillTop = highlightInsetVPx
                val pillBottom = h - highlightInsetVPx
                for (level in 1..currentDepth) {
                    val x = (level - 1) * indentWidthPx + chevronCenterOffsetPx
                    if (pillTop > 0f) {
                        canvas.drawLine(x, 0f, x, pillTop, guidePaint)
                    }
                    if (pillBottom < h) {
                        canvas.drawLine(x, pillBottom, x, h, guidePaint)
                    }
                }
            } else {
                for (level in 1..currentDepth) {
                    val x = (level - 1) * indentWidthPx + chevronCenterOffsetPx
                    canvas.drawLine(x, 0f, x, h, guidePaint)
                }
            }
        }

        if (isSelectedRow) {
            highlightRect.set(highlightInsetHPx, highlightInsetVPx, w - highlightInsetHPx, h - highlightInsetVPx)
            canvas.drawRoundRect(highlightRect, highlightRadiusPx, highlightRadiusPx, selectedBgPaint)
        } else if (isActiveRow) {
            highlightRect.set(highlightInsetHPx, highlightInsetVPx, w - highlightInsetHPx, h - highlightInsetVPx)
            canvas.drawRoundRect(highlightRect, highlightRadiusPx, highlightRadiusPx, activeBgPaint)
            activeBarRect.set(0f, highlightInsetVPx + dp(4), activeBarWidthPx, h - highlightInsetVPx - dp(4))
            canvas.drawRoundRect(activeBarRect, activeBarWidthPx, activeBarWidthPx, activeBarPaint)
        }

        super.onDraw(canvas)
    }

    private fun dp(value: Int): Int = (value * density).toInt()
}
