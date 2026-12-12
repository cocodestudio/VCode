package com.cocode.vcode.ide.views

import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.cocode.vcode.ide.views.compose.diagnostic.DiagnosticBarContent
import com.cocode.vcode.ide.views.compose.diagnostic.DiagnosticBarState
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme

/**
 * XML-inflatable Compose host for the dynamic diagnostic pill shown in the editor chrome.
 */
class DiagnosticBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private var uiState by mutableStateOf(DiagnosticBarState())
    private var openProblemsClickListener: OnClickListener? = null
    private var quickFixClickListener: Runnable? = null
    private var jumpToNextProblemListener: Runnable? = null

    private var composeView: ComposeView? = null

    val currentState: DiagnosticBarState
        get() = uiState

    private fun ensureComposeViewAttached() {
        if (composeView != null) return
        val cv = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                VCodeTheme {
                    DiagnosticBarContent(
                        state = uiState,
                        onOpenProblems = { openProblemsClickListener?.onClick(this@DiagnosticBar) },
                        onQuickFixClick = { quickFixClickListener?.run() },
                        onJumpToNextProblem = { jumpToNextProblemListener?.run() }
                    )
                }
            }
        }
        composeView = cv
        addView(cv, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    override fun setVisibility(visibility: Int) {
        super.setVisibility(visibility)
        if (visibility == VISIBLE) {
            ensureComposeViewAttached()
        }
    }

    override fun setOnClickListener(l: OnClickListener?) {
        openProblemsClickListener = l
    }

    fun setOnQuickFixClickListener(listener: Runnable?) {
        quickFixClickListener = listener
    }

    fun setOnJumpToNextProblemListener(listener: Runnable?) {
        jumpToNextProblemListener = listener
    }

    fun setLoading() {
        if (visibility == VISIBLE) {
            ensureComposeViewAttached()
        }
        uiState = uiState.copy(
            isLoading = true,
            errorCount = 0,
            warningCount = 0,
            infoCount = 0
        )
    }

    fun update(errors: Int, warnings: Int, infos: Int) {
        if (visibility == VISIBLE) {
            ensureComposeViewAttached()
        }
        uiState = uiState.copy(
            isLoading = false,
            errorCount = errors.coerceAtLeast(0),
            warningCount = warnings.coerceAtLeast(0),
            infoCount = infos.coerceAtLeast(0)
        )
    }

    fun updateCursorQuickFixes(count: Int) {
        uiState = uiState.copy(cursorQuickFixCount = count.coerceAtLeast(0))
    }
}
