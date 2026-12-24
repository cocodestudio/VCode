package com.cocode.vcode.ide.ui.editor

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.git.core.GitRepository
import com.cocode.vcode.ide.utils.FontManager

/**
 * Programmatic pure-View action bar docked above the code editor when merge conflicts exist.
 * Avoids embedding Compose inside the editor hot path while matching VCode tokens and Light/Dark themes.
 */
class InlineConflictBarView(context: Context) : LinearLayout(context) {

    interface Listener {
        fun onNavigatePrevious()
        fun onNavigateNext()
        fun onResolve(strategy: GitRepository.ConflictStrategy)
    }

    private val density = context.resources.displayMetrics.density
    private val counterText: TextView
    private val prevButton: ImageView
    private val nextButton: ImageView
    var listener: Listener? = null

    init {
        orientation = VERTICAL
        setBackgroundColor(ContextCompat.getColor(context, EditorUiR.color.vcode_bg_surface))
        visibility = View.GONE

        val contentRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(4), dp(8), dp(4))
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(40))
        }

        val fm = FontManager.getInstance()
        val textSecondary = ContextCompat.getColor(context, EditorUiR.color.vcode_text_secondary)
        val accentWarning = ContextCompat.getColor(context, EditorUiR.color.vcode_accent_warning)
        val accentSuccess = ContextCompat.getColor(context, EditorUiR.color.vcode_accent_success)
        val accentPrimary = ContextCompat.getColor(context, EditorUiR.color.vcode_accent_primary)
        val textPrimary = ContextCompat.getColor(context, EditorUiR.color.vcode_text_primary)
        val dividerColor = ContextCompat.getColor(context, EditorUiR.color.vcode_divider)

        counterText = TextView(context).apply {
            typeface = fm.getUiSemiBold(context)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(accentWarning)
            maxLines = 1
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        contentRow.addView(counterText)

        prevButton = makeChevronButton(
            context = context,
            rotation = 180f,
            tint = textSecondary,
            contentDesc = context.getString(R.string.vcode_git_conflict_prev)
        ) { listener?.onNavigatePrevious() }
        contentRow.addView(prevButton)

        nextButton = makeChevronButton(
            context = context,
            rotation = 0f,
            tint = textSecondary,
            contentDesc = context.getString(R.string.vcode_git_conflict_next)
        ) { listener?.onNavigateNext() }
        contentRow.addView(nextButton)

        contentRow.addView(makeActionPill(context, R.string.vcode_git_conflict_current, accentSuccess) {
            listener?.onResolve(GitRepository.ConflictStrategy.OURS)
        })
        contentRow.addView(makeActionPill(context, R.string.vcode_git_conflict_incoming, accentPrimary) {
            listener?.onResolve(GitRepository.ConflictStrategy.THEIRS)
        })
        contentRow.addView(makeActionPill(context, R.string.vcode_git_conflict_both, textPrimary) {
            listener?.onResolve(GitRepository.ConflictStrategy.BOTH)
        })

        addView(contentRow)

        val divider = View(context).apply {
            setBackgroundColor(dividerColor)
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(1).coerceAtLeast(1))
        }
        addView(divider)
    }

    fun updateState(activeIndex: Int, totalCount: Int) {
        if (totalCount <= 0) {
            visibility = View.GONE
            return
        }
        visibility = View.VISIBLE
        val safeIdx = activeIndex.coerceIn(0, totalCount - 1)
        counterText.text = context.getString(R.string.vcode_git_conflict_counter, safeIdx + 1, totalCount)
        val multi = totalCount > 1
        prevButton.visibility = if (multi) View.VISIBLE else View.GONE
        nextButton.visibility = if (multi) View.VISIBLE else View.GONE
    }

    private fun makeChevronButton(
        context: Context,
        rotation: Float,
        tint: Int,
        contentDesc: String,
        onClick: () -> Unit
    ): ImageView {
        return ImageView(context).apply {
            setImageResource(EditorUiR.drawable.ic_chevron_down)
            this.rotation = rotation
            setColorFilter(tint)
            contentDescription = contentDesc
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(7), dp(7), dp(7), dp(7))
            layoutParams = LayoutParams(dp(30), dp(30)).apply {
                marginEnd = dp(2)
            }
            val tv = TypedValue()
            if (context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)) {
                setBackgroundResource(tv.resourceId)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun makeActionPill(
        context: Context,
        labelRes: Int,
        color: Int,
        onClick: () -> Unit
    ): TextView {
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(6).toFloat()
            setColor((color and 0x00FFFFFF) or 0x1F000000)
            setStroke(dp(1).coerceAtLeast(1), (color and 0x00FFFFFF) or 0x4D000000)
        }
        return TextView(context).apply {
            setText(labelRes)
            typeface = FontManager.getInstance().getUiSemiBold(context)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(color)
            background = bg
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(dp(8), dp(4), dp(8), dp(4))
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(4)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun dp(value: Int): Int = (value * density).toInt()
}
