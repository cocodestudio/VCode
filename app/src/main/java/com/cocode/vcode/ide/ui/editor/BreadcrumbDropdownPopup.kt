package com.cocode.vcode.ide.ui.editor

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.text.Editable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.TextViewCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.core.lsp.CancellationToken
import com.cocode.vcode.ide.core.lsp.OffsetIndexCache
import com.cocode.vcode.ide.core.lsp.model.DocumentSymbol
import com.cocode.vcode.ide.core.model.FileType
import com.cocode.vcode.ide.core.platform.PlatformFileOps
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler
import com.cocode.vcode.ide.core.service.Callback
import com.cocode.vcode.ide.core.service.DocumentStore
import com.cocode.vcode.ide.core.service.LanguageServiceFacade
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer
import com.cocode.vcode.ide.utils.FileUtils
import com.cocode.vcode.ide.utils.FontManager
import com.cocode.vcode.ide.views.BreadcrumbView
import com.cocode.vcode.ide.views.util.ViewDisplayUtils
import com.cocode.vcode.ide.views.util.ViewIconHelper
import com.google.android.material.progressindicator.CircularProgressIndicator
import java.io.File
import java.util.Locale

/**
 * Anchored desktop-IDE dropdown picker for [BreadcrumbView] segments.
 * Supports in-place folder/file browsing (Mode A) and expandable live symbol outlines (Mode B)
 * using a lightweight [PopupWindow] with zero Compose startup cost.
 */
class BreadcrumbDropdownPopup @JvmOverloads constructor(
    private val context: Context,
    private val breadcrumbView: BreadcrumbView,
    private val onWillShow: (() -> Unit)? = null
) {

    private enum class Mode {
        FILES,
        OUTLINE
    }

    internal sealed class DropdownItem {
        data class FileEntry(
            val file: File,
            val isDirectory: Boolean,
            val isActive: Boolean,
            val isOpenInTab: Boolean = false
        ) : DropdownItem()

        data class SymbolEntry(
            val symbol: DocumentSymbol,
            val displayName: String,
            val containerName: String? = null,
            val depth: Int,
            val lineNumber: Int,
            val selectionStartOffset: Int,
            val hasChildren: Boolean,
            val isExpanded: Boolean,
            val isActive: Boolean
        ) : DropdownItem()
    }

    private var popupWindow: PopupWindow? = null
    private var activeToken: CancellationToken? = null
    private var currentMode: Mode = Mode.FILES
    private var activeAnchorView: View? = null
    private var lastDismissedAnchor: View? = null
    private var lastDismissTimeMs: Long = 0L

    private var rootContainer: LinearLayout? = null
    private var upButton: ImageView? = null
    private var headerIcon: ImageView? = null
    private var titleView: TextView? = null
    private var subtitleView: TextView? = null
    private var modeToggleContainer: LinearLayout? = null
    private var filesTabButton: TextView? = null
    private var outlineTabButton: TextView? = null
    private var searchToggleButton: ImageView? = null
    private var filterWrapper: FrameLayout? = null
    private var filterInput: EditText? = null
    private var clearFilterButton: ImageView? = null
    private var loadingIndicator: CircularProgressIndicator? = null
    private var emptyContainer: LinearLayout? = null
    private var emptyIcon: ImageView? = null
    private var emptyView: TextView? = null
    private var recyclerView: RecyclerView? = null
    private var adapter: DropdownAdapter? = null

    private var currentFilterQuery: String = ""
    private var filterManuallyToggled: Boolean? = null
    private val folderStack = ArrayList<File>()
    private var anchorFolder: File? = null
    private var activeFile: File? = null
    private var activeProjectRoot: File? = null
    private var activeProjectName: String = ""
    private var openTabFiles: Set<File> = emptySet()
    private var activeViewer: CodeFileViewer? = null
    private var onFileSelectedCallback: ((File) -> Unit)? = null
    private var onSymbolSelectedCallback: ((Int) -> Unit)? = null

    private var allFileEntries: List<DropdownItem.FileEntry> = emptyList()
    private var outlineRootSymbols: List<DocumentSymbol> = emptyList()
    private var outlineOffsetCache: OffsetIndexCache? = null
    private var outlineTextLength: Int = 0
    private var outlineActiveChain: List<BreadcrumbView.BreadcrumbSymbol> = emptyList()
    private var outlineTargetIndex: Int = 0
    private val expandedSymbolKeys = HashSet<String>()

    fun isShowing(): Boolean = popupWindow?.isShowing == true

    fun dismiss() {
        cancelPendingLoad()
        val pw = popupWindow
        popupWindow = null
        if (activeAnchorView != null) {
            lastDismissedAnchor = activeAnchorView
            lastDismissTimeMs = SystemClock.uptimeMillis()
        }
        activeAnchorView = null
        if (pw != null && pw.isShowing) {
            try {
                pw.dismiss()
            } catch (_: Exception) {
            }
        }
        breadcrumbView.setHighlightedSegment(null)
    }

    @JvmOverloads
    fun showForPath(
        anchorView: View,
        segmentType: BreadcrumbView.SegmentType,
        relativePath: String,
        projectRoot: File?,
        projectName: String? = null,
        currentFile: File?,
        openFiles: Set<File> = emptySet(),
        viewer: CodeFileViewer?,
        onFileSelected: (File) -> Unit,
        onSymbolSelected: (Int) -> Unit
    ) {
        if (shouldToggleClose(anchorView)) return
        if (projectRoot == null && currentFile == null) return
        dismiss()

        activeAnchorView = anchorView
        activeProjectRoot = projectRoot
        activeProjectName = projectName?.takeIf { it.isNotBlank() }
            ?: context.getString(EditorUiR.string.vcode_breadcrumb_default_project)
        activeFile = currentFile
        openTabFiles = openFiles
        activeViewer = viewer
        onFileSelectedCallback = onFileSelected
        onSymbolSelectedCallback = onSymbolSelected
        currentMode = Mode.FILES
        currentFilterQuery = ""
        filterManuallyToggled = null
        folderStack.clear()
        expandedSymbolKeys.clear()

        val targetDir = when (segmentType) {
            BreadcrumbView.SegmentType.PROJECT -> projectRoot ?: currentFile?.parentFile
            BreadcrumbView.SegmentType.FOLDER -> {
                if (projectRoot != null && relativePath.isNotEmpty()) {
                    File(projectRoot, relativePath)
                } else {
                    projectRoot ?: currentFile?.parentFile
                }
            }
            BreadcrumbView.SegmentType.FILE,
            BreadcrumbView.SegmentType.SYMBOL -> currentFile?.parentFile ?: projectRoot
        } ?: return

        anchorFolder = targetDir
        folderStack.add(targetDir)

        val showModeToggle = segmentType == BreadcrumbView.SegmentType.FILE && viewer != null
        showPopupWindow(anchorView, showModeToggle)
        loadDirectory(targetDir)
    }

    fun showForSymbol(
        anchorView: View,
        viewer: CodeFileViewer,
        activeChain: List<BreadcrumbView.BreadcrumbSymbol>,
        symbolIndex: Int,
        onSymbolSelected: (Int) -> Unit
    ) {
        if (shouldToggleClose(anchorView)) return
        dismiss()

        activeAnchorView = anchorView
        activeViewer = viewer
        activeFile = viewer.currentFile?.file
        onSymbolSelectedCallback = onSymbolSelected
        currentMode = Mode.OUTLINE
        currentFilterQuery = ""
        filterManuallyToggled = null
        folderStack.clear()
        expandedSymbolKeys.clear()
        outlineActiveChain = activeChain
        outlineTargetIndex = symbolIndex

        showPopupWindow(anchorView, showModeToggle = false)
        loadOutlineSymbols(viewer, symbolIndex)
    }

    private fun shouldToggleClose(anchorView: View): Boolean {
        if (isShowing() && activeAnchorView === anchorView) {
            dismiss()
            return true
        }
        if (anchorView === lastDismissedAnchor &&
            SystemClock.uptimeMillis() - lastDismissTimeMs < RETAP_TOGGLE_DEBOUNCE_MS
        ) {
            lastDismissedAnchor = null
            return true
        }
        return false
    }

    private fun showPopupWindow(anchorView: View, showModeToggle: Boolean) {
        val activity = findActivity(anchorView.context) ?: findActivity(context)
        if (activity != null && (activity.isFinishing || activity.isDestroyed)) {
            return
        }

        val visibleFrame = Rect()
        val rootAnchor = activity?.window?.decorView ?: anchorView.rootView ?: anchorView
        rootAnchor.getWindowVisibleDisplayFrame(visibleFrame)
        if (visibleFrame.isEmpty || visibleFrame.width() <= 0 || visibleFrame.height() <= 0) {
            val dm = context.resources.displayMetrics
            visibleFrame.set(0, 0, dm.widthPixels, dm.heightPixels)
        }

        val marginH = dp(12f)
        val maxAvailableW = (visibleFrame.width() - marginH * 2).coerceAtLeast(dp(200f))
        val minW = dp(288f).coerceAtMost(maxAvailableW)
        val maxW = dp(352f).coerceAtMost(maxAvailableW)
        val popupWidth = dp(312f).coerceIn(minW, maxW)

        val contentView = buildContentView(popupWidth, showModeToggle)
        updateModeToggleUi()

        val anchorLoc = IntArray(2)
        anchorView.getLocationOnScreen(anchorLoc)
        val anchorLeft = anchorLoc[0]
        val anchorTop = anchorLoc[1]
        val anchorBottom = anchorTop + anchorView.height

        val yOffsetPx = dp(4f)
        val pw = PopupWindow(
            contentView,
            popupWidth,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            true
        ).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            isOutsideTouchable = true
            isFocusable = true
            elevation = dp(10f).toFloat()
            inputMethodMode = PopupWindow.INPUT_METHOD_NEEDED
            setOnDismissListener {
                cancelPendingLoad()
                breadcrumbView.setHighlightedSegment(null)
                if (activeAnchorView != null) {
                    lastDismissedAnchor = activeAnchorView
                    lastDismissTimeMs = SystemClock.uptimeMillis()
                    activeAnchorView = null
                }
                if (popupWindow === this) {
                    popupWindow = null
                }
            }
        }
        popupWindow = pw
        breadcrumbView.setHighlightedSegment(anchorView)

        val maxAvailBelow = try {
            pw.getMaxAvailableHeight(anchorView, yOffsetPx, false)
        } catch (_: Exception) {
            visibleFrame.bottom - anchorBottom - dp(8f)
        }
        val spaceAbove = anchorTop - visibleFrame.top - dp(8f)
        val placeBelow = maxAvailBelow >= dp(180f) || maxAvailBelow >= spaceAbove
        val availVertical = if (placeBelow) maxAvailBelow else spaceAbove
        val maxListHeight = dp(340f).coerceAtMost(availVertical - dp(92f)).coerceAtLeast(dp(120f))
        (recyclerView as? BoundedRecyclerView)?.maxHeightPx = maxListHeight

        val x = anchorLeft.coerceIn(
            visibleFrame.left + marginH,
            (visibleFrame.right - popupWidth - marginH).coerceAtLeast(visibleFrame.left + marginH)
        )
        val y = if (placeBelow) {
            anchorBottom + yOffsetPx
        } else {
            (anchorTop - dp(320f)).coerceAtLeast(visibleFrame.top + dp(8f))
        }

        try {
            onWillShow?.invoke()
            pw.showAtLocation(rootAnchor, Gravity.NO_GRAVITY, x, y)
            playEnterAnimation(contentView)
        } catch (_: WindowManager.BadTokenException) {
            breadcrumbView.setHighlightedSegment(null)
            activeAnchorView = null
            popupWindow = null
        }
    }

    private fun playEnterAnimation(view: View) {
        if (!ValueAnimator.areAnimatorsEnabled()) return
        view.pivotY = 0f
        view.alpha = 0f
        view.scaleY = 0.94f
        view.animate()
            .alpha(1f)
            .scaleY(1f)
            .setDuration(ENTER_ANIM_DURATION_MS)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    private fun buildContentView(popupWidth: Int, showModeToggle: Boolean): View {
        val ctx = context
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(ctx, R.drawable.vcode_bg_breadcrumb_dropdown)
            layoutParams = ViewGroup.LayoutParams(popupWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
            clipToOutline = true
            isFocusableInTouchMode = true
            setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    handleBackAction()
                } else {
                    false
                }
            }
        }
        rootContainer = root

        // Compact header (40dp-44dp)
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(42f)
            setPadding(dp(10f), dp(6f), dp(8f), dp(6f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val upBtn = ImageView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(28f), dp(28f)).apply {
                marginEnd = dp(4f)
            }
            setPadding(dp(5f), dp(5f), dp(5f), dp(5f))
            setImageResource(R.drawable.ic_arrow_left)
            imageTintList = ColorStateList.valueOf(
                ContextCompat.getColor(ctx, EditorUiR.color.vcode_text_secondary)
            )
            contentDescription = ctx.getString(R.string.vcode_breadcrumb_up_folder)
            visibility = View.GONE
            setOnClickListener { navigateUpFolder() }
        }
        upButton = upBtn

        val ctxIcon = ImageView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(14f), dp(14f)).apply {
                marginEnd = dp(6f)
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        headerIcon = ctxIcon

        val titleCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val titleTv = TextView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            includeFontPadding = false
            TextViewCompat.setTextAppearance(this, EditorUiR.style.VCode_TextAppearance_RowTitle)
            typeface = FontManager.getInstance().getUiMedium(ctx)
            setTextColor(ContextCompat.getColor(ctx, EditorUiR.color.vcode_text_primary))
        }
        titleView = titleTv

        val subtitleTv = TextView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.START
            includeFontPadding = false
            TextViewCompat.setTextAppearance(this, EditorUiR.style.VCode_TextAppearance_Code_Small)
            typeface = FontManager.getInstance().getCodeFont(ctx)
            setTextColor(ContextCompat.getColor(ctx, EditorUiR.color.vcode_text_hint))
            visibility = View.GONE
        }
        subtitleView = subtitleTv

        titleCol.addView(titleTv)
        titleCol.addView(subtitleTv)

        val toggleBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ContextCompat.getDrawable(ctx, R.drawable.vcode_bg_breadcrumb_dropdown_toggle_track)
            setPadding(dp(2f), dp(2f), dp(2f), dp(2f))
            visibility = if (showModeToggle) View.VISIBLE else View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(28f)
            ).apply {
                marginStart = dp(6f)
            }
        }
        modeToggleContainer = toggleBox

        val filesBtn = createToggleChip(ctx, ctx.getString(R.string.vcode_breadcrumb_tab_files)) {
            if (currentMode != Mode.FILES) {
                currentMode = Mode.FILES
                currentFilterQuery = ""
                filterManuallyToggled = null
                filterInput?.setText("")
                updateModeToggleUi()
                val dir = folderStack.lastOrNull() ?: anchorFolder
                if (dir != null) loadDirectory(dir)
            }
        }
        filesTabButton = filesBtn

        val outlineBtn = createToggleChip(ctx, ctx.getString(R.string.vcode_breadcrumb_tab_outline)) {
            if (currentMode != Mode.OUTLINE) {
                currentMode = Mode.OUTLINE
                currentFilterQuery = ""
                filterManuallyToggled = null
                filterInput?.setText("")
                updateModeToggleUi()
                val viewer = activeViewer
                if (viewer != null) {
                    loadOutlineSymbols(viewer, 0)
                }
            }
        }
        outlineTabButton = outlineBtn

        toggleBox.addView(filesBtn)
        toggleBox.addView(outlineBtn)

        val searchToggle = ImageView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(28f), dp(28f)).apply {
                marginStart = dp(4f)
            }
            setPadding(dp(6f), dp(6f), dp(6f), dp(6f))
            setImageResource(EditorUiR.drawable.ic_magnifying_glass)
            contentDescription = ctx.getString(R.string.vcode_breadcrumb_toggle_filter)
            setOnClickListener {
                val currentlyVisible = filterWrapper?.visibility == View.VISIBLE
                setFilterBarVisible(!currentlyVisible, focusInput = !currentlyVisible)
                filterManuallyToggled = !currentlyVisible
                if (currentlyVisible && currentFilterQuery.isNotEmpty()) {
                    filterInput?.setText("")
                }
            }
        }
        searchToggleButton = searchToggle

        header.addView(upBtn)
        header.addView(ctxIcon)
        header.addView(titleCol)
        header.addView(toggleBox)
        header.addView(searchToggle)
        root.addView(header)
        root.addView(createHairlineDivider(ctx))

        // Integrated 36dp search/filter strip
        val filterOuter = FrameLayout(ctx).apply {
            setPadding(dp(8f), dp(6f), dp(8f), dp(4f))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        filterWrapper = filterOuter

        val filterRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ContextCompat.getDrawable(ctx, R.drawable.vcode_bg_breadcrumb_dropdown_filter)
            setPadding(dp(10f), 0, dp(8f), 0)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                dp(36f)
            )
        }

        val searchIcon = ImageView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(14f), dp(14f)).apply {
                marginEnd = dp(8f)
            }
            setImageResource(EditorUiR.drawable.ic_magnifying_glass)
            imageTintList = ColorStateList.valueOf(
                ContextCompat.getColor(ctx, EditorUiR.color.vcode_text_hint)
            )
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        val edit = EditText(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            background = null
            setPadding(0, 0, 0, 0)
            maxLines = 1
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            TextViewCompat.setTextAppearance(this, EditorUiR.style.VCode_TextAppearance_Input)
            typeface = FontManager.getInstance().getUiFont(ctx)
            setTextColor(ContextCompat.getColor(ctx, EditorUiR.color.vcode_text_primary))
            setHintTextColor(ContextCompat.getColor(ctx, EditorUiR.color.vcode_text_hint))
            hint = ctx.getString(R.string.vcode_breadcrumb_filter_hint)
            setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    handleBackAction()
                } else {
                    false
                }
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val q = s?.toString()?.trim().orEmpty()
                    clearFilterButton?.visibility = if (q.isNotEmpty()) View.VISIBLE else View.GONE
                    if (q != currentFilterQuery) {
                        currentFilterQuery = q
                        applyFilterAndRender(scrollToActive = false)
                    }
                }
            })
        }
        filterInput = edit

        val clearBtn = ImageView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(22f), dp(22f)).apply {
                marginStart = dp(4f)
            }
            setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
            setImageResource(EditorUiR.drawable.ic_xmark)
            imageTintList = ColorStateList.valueOf(
                ContextCompat.getColor(ctx, EditorUiR.color.vcode_text_hint)
            )
            visibility = View.GONE
            contentDescription = ctx.getString(R.string.vcode_clear_input)
            setOnClickListener { edit.setText("") }
        }
        clearFilterButton = clearBtn

        filterRow.addView(searchIcon)
        filterRow.addView(edit)
        filterRow.addView(clearBtn)
        filterOuter.addView(filterRow)
        root.addView(filterOuter)

        // Body container (RecyclerView + loading + empty state)
        val bodyFrame = FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val rv = BoundedRecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
            clipToPadding = false
            setPadding(0, dp(4f), 0, dp(4f))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val listAdapter = DropdownAdapter()
        rv.adapter = listAdapter
        recyclerView = rv
        adapter = listAdapter

        val spinner = CircularProgressIndicator(ctx).apply {
            isIndeterminate = true
            indicatorSize = dp(22f)
            trackThickness = dp(2f)
            setIndicatorColor(ContextCompat.getColor(ctx, EditorUiR.color.vcode_accent_primary))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            ).apply {
                topMargin = dp(20f)
                bottomMargin = dp(20f)
            }
        }
        loadingIndicator = spinner

        val emptyBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(16f), dp(20f), dp(16f), dp(20f))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        }
        emptyContainer = emptyBox

        val emptyIv = ImageView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(24f), dp(24f)).apply {
                bottomMargin = dp(6f)
            }
            imageTintList = ColorStateList.valueOf(
                ContextCompat.getColor(ctx, EditorUiR.color.vcode_text_hint)
            )
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        emptyIcon = emptyIv

        val emptyTv = TextView(ctx).apply {
            gravity = Gravity.CENTER
            TextViewCompat.setTextAppearance(this, EditorUiR.style.VCode_TextAppearance_Description)
            typeface = FontManager.getInstance().getUiFont(ctx)
            setTextColor(ContextCompat.getColor(ctx, EditorUiR.color.vcode_text_secondary))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        emptyView = emptyTv

        emptyBox.addView(emptyIv)
        emptyBox.addView(emptyTv)

        bodyFrame.addView(rv)
        bodyFrame.addView(spinner)
        bodyFrame.addView(emptyBox)
        root.addView(bodyFrame)

        updateSearchToggleTint(false)
        return root
    }

    private fun setFilterBarVisible(visible: Boolean, focusInput: Boolean = false) {
        filterWrapper?.visibility = if (visible) View.VISIBLE else View.GONE
        updateSearchToggleTint(visible)
        if (visible && focusInput) {
            filterInput?.requestFocus()
        }
    }

    private fun updateSearchToggleTint(active: Boolean) {
        val colorRes = if (active) EditorUiR.color.vcode_accent_primary else EditorUiR.color.vcode_text_secondary
        searchToggleButton?.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(context, colorRes))
    }

    private fun createToggleChip(ctx: Context, label: String, onClick: () -> Unit): TextView =
        TextView(ctx).apply {
            text = label
            maxLines = 1
            gravity = Gravity.CENTER
            includeFontPadding = false
            setPadding(dp(8f), dp(3f), dp(8f), dp(3f))
            TextViewCompat.setTextAppearance(this, EditorUiR.style.VCode_TextAppearance_Badge)
            typeface = FontManager.getInstance().getUiMedium(ctx)
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )
            setOnClickListener { onClick() }
        }

    private fun updateModeToggleUi() {
        val filesBtn = filesTabButton ?: return
        val outlineBtn = outlineTabButton ?: return
        val activeColor = ContextCompat.getColor(context, EditorUiR.color.vcode_accent_primary)
        val inactiveColor = ContextCompat.getColor(context, EditorUiR.color.vcode_text_secondary)

        if (currentMode == Mode.FILES) {
            filesBtn.background = ContextCompat.getDrawable(
                context,
                EditorUiR.drawable.vcode_bg_breadcrumb_active
            )
            filesBtn.setTextColor(activeColor)
            outlineBtn.background = null
            outlineBtn.setTextColor(inactiveColor)
        } else {
            outlineBtn.background = ContextCompat.getDrawable(
                context,
                EditorUiR.drawable.vcode_bg_breadcrumb_active
            )
            outlineBtn.setTextColor(activeColor)
            filesBtn.background = null
            filesBtn.setTextColor(inactiveColor)
        }
    }

    private fun createHairlineDivider(ctx: Context): View = View(ctx).apply {
        setBackgroundColor(ContextCompat.getColor(ctx, EditorUiR.color.vcode_divider))
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1f))
    }

    internal fun handleBackAction(): Boolean {
        if (currentFilterQuery.isNotEmpty()) {
            filterInput?.setText("")
            return true
        }
        if (currentMode == Mode.FILES && folderStack.size > 1) {
            navigateUpFolder()
            return true
        }
        dismiss()
        return true
    }

    internal fun navigateUpFolder() {
        if (folderStack.size <= 1) return
        val current = folderStack.last()
        val root = activeProjectRoot
        if (root != null && isSameDirectory(current, root)) return
        folderStack.removeAt(folderStack.lastIndex)
        currentFilterQuery = ""
        filterManuallyToggled = null
        filterInput?.setText("")
        loadDirectory(folderStack.last())
    }

    private fun loadDirectory(dir: File) {
        cancelPendingLoad()
        val token = CancellationToken()
        activeToken = token

        headerIcon?.setImageResource(EditorUiR.drawable.ic_folder)
        headerIcon?.imageTintList = ColorStateList.valueOf(
            ContextCompat.getColor(context, EditorUiR.color.vcode_text_secondary)
        )
        titleView?.text = resolveDisplayFolderName(dir, activeProjectRoot, activeProjectName)

        val relPath = resolveDisplayRelativePath(dir, activeProjectRoot, activeProjectName)
        if (folderStack.size > 1 && relPath.isNotEmpty()) {
            subtitleView?.text = relPath
            subtitleView?.visibility = View.VISIBLE
        } else {
            subtitleView?.visibility = View.GONE
        }

        val canGoUp = folderStack.size > 1 &&
            (activeProjectRoot == null || !isSameDirectory(dir, activeProjectRoot))
        upButton?.visibility = if (canGoUp) View.VISIBLE else View.GONE
        loadingIndicator?.visibility = View.VISIBLE
        emptyContainer?.visibility = View.GONE
        recyclerView?.visibility = View.GONE

        val currentActive = activeFile
        val openSet = openTabFiles

        IdeScheduler.getInstance().runOnIo {
            val entries = scanDirectoryEntries(dir, currentActive, openSet)
            if (token.isCancelled) return@runOnIo

            IdeScheduler.getInstance().runOnUi {
                if (token.isCancelled || !isShowing()) return@runOnUi
                loadingIndicator?.visibility = View.GONE
                allFileEntries = entries
                val showFilter = filterManuallyToggled ?: shouldShowFilter(entries.size)
                setFilterBarVisible(showFilter)
                applyFilterAndRender(scrollToActive = true)
            }
        }
    }

    private fun loadOutlineSymbols(viewer: CodeFileViewer, symbolIndex: Int) {
        cancelPendingLoad()
        val file = viewer.currentFile?.file
        val editor = viewer.codeEditor

        headerIcon?.setImageResource(EditorUiR.drawable.ic_code)
        headerIcon?.imageTintList = ColorStateList.valueOf(
            ContextCompat.getColor(context, EditorUiR.color.vcode_accent_primary)
        )
        val scopeTitle = if (symbolIndex > 0) {
            outlineActiveChain.getOrNull(symbolIndex - 1)?.name
        } else {
            null
        }
        titleView?.text = scopeTitle ?: file?.name ?: context.getString(R.string.vcode_breadcrumb_tab_outline)
        subtitleView?.visibility = View.GONE
        upButton?.visibility = View.GONE

        val cached = viewer.cachedDocumentSymbols
        val cachedIndex = viewer.cachedOffsetIndexCache
        val textLen = editor?.length() ?: 0

        if (cached.isNotEmpty() && cachedIndex != null) {
            bindOutlineSymbols(cached, cachedIndex, textLen, symbolIndex)
            return
        }

        if (file == null) {
            bindOutlineSymbols(emptyList(), null, 0, symbolIndex)
            return
        }

        val token = CancellationToken()
        activeToken = token
        loadingIndicator?.visibility = View.VISIBLE
        emptyContainer?.visibility = View.GONE
        recyclerView?.visibility = View.GONE

        val uri = file.absolutePath
        LanguageServiceFacade.getInstance().requestDocumentSymbols(uri, token, object : Callback<List<DocumentSymbol>> {
            override fun onResult(result: List<DocumentSymbol>?) {
                if (token.isCancelled || !isShowing()) return
                loadingIndicator?.visibility = View.GONE
                val snapshot = DocumentStore.getInstance().getSnapshot(uri)
                val cache = snapshot?.offsetIndexCache
                    ?: editor?.text?.let { OffsetIndexCache(it) }
                bindOutlineSymbols(result.orEmpty(), cache, editor?.length() ?: 0, symbolIndex)
            }

            override fun onError(errorMessage: String?) {
                if (token.isCancelled || !isShowing()) return
                loadingIndicator?.visibility = View.GONE
                bindOutlineSymbols(emptyList(), null, 0, symbolIndex)
            }
        })
    }

    private fun bindOutlineSymbols(
        roots: List<DocumentSymbol>,
        cache: OffsetIndexCache?,
        textLen: Int,
        symbolIndex: Int
    ) {
        outlineRootSymbols = roots
        outlineOffsetCache = cache
        outlineTextLength = textLen
        outlineTargetIndex = symbolIndex

        val scopedCount = resolveScopedSymbols(roots, cache, textLen, symbolIndex).size
        val showFilter = filterManuallyToggled ?: shouldShowFilter(scopedCount)
        setFilterBarVisible(showFilter)
        applyFilterAndRender(scrollToActive = true)
    }

    private fun applyFilterAndRender(scrollToActive: Boolean) {
        val items: List<DropdownItem> = if (currentMode == Mode.FILES) {
            if (currentFilterQuery.isEmpty()) {
                allFileEntries
            } else {
                val q = currentFilterQuery.lowercase(Locale.ROOT)
                allFileEntries.filter { it.file.name.lowercase(Locale.ROOT).contains(q) }
            }
        } else {
            buildOutlineItems(
                roots = outlineRootSymbols,
                cache = outlineOffsetCache,
                textLen = outlineTextLength,
                symbolIndex = outlineTargetIndex,
                activeChain = outlineActiveChain,
                expandedKeys = expandedSymbolKeys,
                filterQuery = currentFilterQuery
            )
        }

        adapter?.submitList(items)

        if (items.isEmpty()) {
            recyclerView?.visibility = View.GONE
            emptyContainer?.visibility = View.VISIBLE
            emptyIcon?.setImageResource(
                when {
                    currentFilterQuery.isNotEmpty() -> EditorUiR.drawable.ic_magnifying_glass
                    currentMode == Mode.FILES -> EditorUiR.drawable.ic_folder
                    else -> EditorUiR.drawable.ic_code
                }
            )
            emptyView?.text = when {
                currentFilterQuery.isNotEmpty() -> context.getString(R.string.vcode_breadcrumb_no_matches)
                currentMode == Mode.FILES -> context.getString(R.string.vcode_breadcrumb_empty_folder)
                else -> context.getString(R.string.vcode_breadcrumb_empty_symbols)
            }
        } else {
            emptyContainer?.visibility = View.GONE
            recyclerView?.visibility = View.VISIBLE
            if (scrollToActive) {
                val activePos = items.indexOfFirst {
                    (it is DropdownItem.FileEntry && it.isActive) ||
                        (it is DropdownItem.SymbolEntry && it.isActive)
                }
                if (activePos >= 0) {
                    recyclerView?.post {
                        (recyclerView?.layoutManager as? LinearLayoutManager)
                            ?.scrollToPositionWithOffset(activePos, dp(64f))
                    }
                }
            }
        }
    }

    private fun cancelPendingLoad() {
        activeToken?.cancel()
        activeToken = null
    }

    private inner class DropdownAdapter : RecyclerView.Adapter<DropdownAdapter.RowHolder>() {

        private val items = ArrayList<DropdownItem>()

        fun submitList(newItems: List<DropdownItem>) {
            items.clear()
            items.addAll(newItems)
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RowHolder {
            val ctx = parent.context
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(40f)
                layoutParams = RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT,
                    RecyclerView.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = dp(6f)
                    marginEnd = dp(6f)
                }
            }

            val accentBar = View(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(dp(2.5f), dp(18f)).apply {
                    marginStart = dp(4f)
                    marginEnd = dp(4f)
                }
                background = ContextCompat.getDrawable(ctx, R.drawable.vcode_bg_breadcrumb_dropdown_accent_bar)
                visibility = View.GONE
            }

            val indentGuides = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.MATCH_PARENT
                )
                visibility = View.GONE
            }

            val expandChevron = ImageView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(dp(28f), dp(36f))
                setPadding(dp(7f), dp(11f), dp(7f), dp(11f))
                visibility = View.GONE
            }

            val icon = ImageView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(dp(15f), dp(15f)).apply {
                    marginEnd = dp(8f)
                }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }

            val label = TextView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                includeFontPadding = false
                TextViewCompat.setTextAppearance(this, EditorUiR.style.VCode_TextAppearance_Body)
            }

            val trailingMeta = TextView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = dp(8f)
                }
                maxLines = 1
                includeFontPadding = false
                TextViewCompat.setTextAppearance(this, EditorUiR.style.VCode_TextAppearance_Code_Small)
                typeface = FontManager.getInstance().getCodeFont(ctx)
                setTextColor(ContextCompat.getColor(ctx, EditorUiR.color.vcode_text_hint))
                visibility = View.GONE
            }

            val openDot = View(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(dp(6f), dp(6f)).apply {
                    marginStart = dp(6f)
                }
                background = ContextCompat.getDrawable(ctx, R.drawable.vcode_bg_breadcrumb_dropdown_open_dot)
                visibility = View.GONE
            }

            val trailingIcon = ImageView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(dp(14f), dp(14f)).apply {
                    marginStart = dp(6f)
                }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                visibility = View.GONE
            }

            row.addView(accentBar)
            row.addView(indentGuides)
            row.addView(expandChevron)
            row.addView(icon)
            row.addView(label)
            row.addView(trailingMeta)
            row.addView(openDot)
            row.addView(trailingIcon)
            return RowHolder(row, accentBar, indentGuides, expandChevron, icon, label, trailingMeta, openDot, trailingIcon)
        }

        override fun onBindViewHolder(holder: RowHolder, position: Int) {
            when (val item = items[position]) {
                is DropdownItem.FileEntry -> bindFileRow(holder, item)
                is DropdownItem.SymbolEntry -> bindSymbolRow(holder, item)
            }
        }

        private fun bindFileRow(holder: RowHolder, item: DropdownItem.FileEntry) {
            val ctx = holder.row.context
            holder.row.setPadding(dp(8f), dp(6f), dp(10f), dp(6f))
            holder.indentGuides.visibility = View.GONE
            holder.expandChevron.visibility = View.GONE
            holder.trailingMeta.visibility = View.GONE

            holder.accentBar.visibility = if (item.isActive && !item.isDirectory) View.VISIBLE else View.GONE
            holder.label.text = highlightMatch(item.file.name, currentFilterQuery, ctx)
            holder.label.typeface = if (item.isActive) {
                FontManager.getInstance().getUiMedium(ctx)
            } else {
                FontManager.getInstance().getUiFont(ctx)
            }
            holder.label.setTextColor(
                ContextCompat.getColor(
                    ctx,
                    if (item.isActive) EditorUiR.color.vcode_on_primary_container else EditorUiR.color.vcode_text_primary
                )
            )

            if (item.isDirectory) {
                holder.icon.setImageResource(EditorUiR.drawable.ic_folder)
                holder.icon.imageTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(
                        ctx,
                        if (item.isActive) EditorUiR.color.vcode_accent_primary else EditorUiR.color.vcode_text_secondary
                    )
                )
                holder.openDot.visibility = View.GONE
                holder.trailingIcon.visibility = View.VISIBLE
                holder.trailingIcon.setImageResource(EditorUiR.drawable.ic_chevron_right)
                holder.trailingIcon.imageTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(ctx, EditorUiR.color.vcode_text_hint)
                )
            } else {
                val ft = FileType.fromExtension(PlatformFileOps.getExtension(item.file.name.lowercase(Locale.ROOT)))
                holder.icon.setImageResource(ViewIconHelper.getIconResId(ft))
                holder.icon.imageTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(ctx, ViewIconHelper.getColorResId(ft))
                )
                holder.trailingIcon.visibility = View.GONE
                holder.openDot.visibility = if (item.isOpenInTab && !item.isActive) View.VISIBLE else View.GONE
            }

            holder.row.background = if (item.isActive) {
                ContextCompat.getDrawable(ctx, R.drawable.vcode_bg_breadcrumb_dropdown_row_active)
            } else {
                null
            }

            holder.row.setOnClickListener {
                if (item.isDirectory) {
                    folderStack.add(item.file)
                    currentFilterQuery = ""
                    filterManuallyToggled = null
                    filterInput?.setText("")
                    loadDirectory(item.file)
                } else {
                    dismiss()
                    onFileSelectedCallback?.invoke(item.file)
                }
            }
        }

        private fun bindSymbolRow(holder: RowHolder, item: DropdownItem.SymbolEntry) {
            val ctx = holder.row.context
            holder.row.setPadding(dp(4f), dp(4f), dp(10f), dp(4f))
            holder.openDot.visibility = View.GONE
            holder.trailingIcon.visibility = View.GONE
            holder.accentBar.visibility = if (item.isActive) View.VISIBLE else View.GONE

            // Tree indent guides (16dp per ancestor level) when not searching
            if (currentFilterQuery.isEmpty() && item.depth > 0) {
                holder.indentGuides.visibility = View.VISIBLE
                holder.indentGuides.removeAllViews()
                val dividerColor = ContextCompat.getColor(ctx, EditorUiR.color.vcode_divider)
                for (d in 0 until item.depth) {
                    val slot = FrameLayout(ctx).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(16f), dp(32f))
                    }
                    val line = View(ctx).apply {
                        setBackgroundColor(dividerColor)
                        layoutParams = FrameLayout.LayoutParams(dp(1f), FrameLayout.LayoutParams.MATCH_PARENT).apply {
                            marginStart = dp(7f)
                        }
                    }
                    slot.addView(line)
                    holder.indentGuides.addView(slot)
                }
            } else {
                holder.indentGuides.visibility = View.GONE
            }

            // Split chevron / jump target
            if (item.hasChildren) {
                holder.expandChevron.visibility = View.VISIBLE
                holder.expandChevron.setImageResource(
                    if (item.isExpanded) EditorUiR.drawable.ic_chevron_down else EditorUiR.drawable.ic_chevron_right
                )
                holder.expandChevron.imageTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(ctx, EditorUiR.color.vcode_text_secondary)
                )
                holder.expandChevron.setOnClickListener {
                    val key = symbolKey(item.symbol, item.selectionStartOffset)
                    if (!expandedSymbolKeys.add(key)) {
                        expandedSymbolKeys.remove(key)
                    }
                    applyFilterAndRender(scrollToActive = false)
                }
            } else {
                holder.expandChevron.visibility = if (currentFilterQuery.isEmpty()) View.INVISIBLE else View.GONE
                holder.expandChevron.setOnClickListener(null)
            }

            val iconColor = ContextCompat.getColor(
                ctx,
                BreadcrumbView.getSymbolColorResId(item.symbol.kind, item.displayName, true)
            )
            holder.icon.setImageResource(BreadcrumbView.getSymbolIconResId(item.symbol.kind))
            holder.icon.imageTintList = ColorStateList.valueOf(iconColor)

            val labelText = if (!item.containerName.isNullOrEmpty() && currentFilterQuery.isNotEmpty()) {
                "${item.displayName}  ${item.containerName}"
            } else {
                item.displayName
            }
            holder.label.text = highlightMatch(labelText, currentFilterQuery, ctx)
            holder.label.typeface = FontManager.getInstance().getCodeFont(ctx)
            holder.label.setTextColor(
                ContextCompat.getColor(
                    ctx,
                    if (item.isActive) EditorUiR.color.vcode_on_primary_container else EditorUiR.color.vcode_text_primary
                )
            )

            if (item.lineNumber > 0) {
                holder.trailingMeta.visibility = View.VISIBLE
                holder.trailingMeta.text = ":${item.lineNumber}"
            } else {
                holder.trailingMeta.visibility = View.GONE
            }

            holder.row.background = if (item.isActive) {
                ContextCompat.getDrawable(ctx, R.drawable.vcode_bg_breadcrumb_dropdown_row_active)
            } else {
                null
            }

            holder.row.setOnClickListener {
                dismiss()
                onSymbolSelectedCallback?.invoke(item.selectionStartOffset)
            }
        }

        private fun highlightMatch(text: String, query: String, ctx: Context): CharSequence {
            if (query.isEmpty()) return text
            val idx = text.lowercase(Locale.ROOT).indexOf(query.lowercase(Locale.ROOT))
            if (idx < 0) return text
            return SpannableString(text).apply {
                val accent = ContextCompat.getColor(ctx, EditorUiR.color.vcode_accent_primary)
                setSpan(ForegroundColorSpan(accent), idx, idx + query.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(StyleSpan(Typeface.BOLD), idx, idx + query.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }

        private inner class RowHolder(
            val row: LinearLayout,
            val accentBar: View,
            val indentGuides: LinearLayout,
            val expandChevron: ImageView,
            val icon: ImageView,
            val label: TextView,
            val trailingMeta: TextView,
            val openDot: View,
            val trailingIcon: ImageView
        ) : RecyclerView.ViewHolder(row)
    }

    private class BoundedRecyclerView(context: Context) : RecyclerView(context) {
        var maxHeightPx: Int = Int.MAX_VALUE

        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val boundedSpec = if (maxHeightPx in 1 until Int.MAX_VALUE) {
                MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST)
            } else {
                heightSpec
            }
            super.onMeasure(widthSpec, boundedSpec)
        }
    }

    private fun dp(value: Float): Int = ViewDisplayUtils.dpToPx(context, value)

    internal companion object {
        private const val FILTER_THRESHOLD = 8
        private const val ENTER_ANIM_DURATION_MS = 140L
        private const val RETAP_TOGGLE_DEBOUNCE_MS = 250L

        internal fun shouldShowFilter(itemCount: Int): Boolean = itemCount > FILTER_THRESHOLD

        internal fun resolveDisplayFolderName(
            dir: File,
            projectRoot: File?,
            projectName: String?
        ): String {
            if (projectRoot != null && isSameDirectory(dir, projectRoot)) {
                val clean = projectName?.trim()
                if (!clean.isNullOrEmpty()) return clean
            }
            return dir.name
        }

        internal fun resolveDisplayRelativePath(
            dir: File,
            projectRoot: File?,
            projectName: String?
        ): String {
            if (projectRoot == null) return ""
            val rootDisplay = projectName?.trim().takeIf { !it.isNullOrEmpty() } ?: return ""
            if (isSameDirectory(dir, projectRoot)) return rootDisplay
            val rootPath = normalizePath(projectRoot)
            val dirPath = normalizePath(dir)
            if (!dirPath.startsWith("$rootPath/")) return rootDisplay
            val rel = dirPath.substring(rootPath.length + 1)
            return "$rootDisplay / ${rel.replace("/", " / ")}"
        }

        private fun isSameDirectory(a: File?, b: File?): Boolean {
            if (a == null || b == null) return false
            if (FileUtils.isSameFile(a, b)) return true
            return normalizePath(a) == normalizePath(b)
        }

        private fun normalizePath(file: File): String = try {
            file.canonicalPath.replace('\\', '/').trimEnd('/')
        } catch (_: Exception) {
            file.absolutePath.replace('\\', '/').trimEnd('/')
        }

        @JvmOverloads
        internal fun scanDirectoryEntries(
            dir: File,
            currentActive: File?,
            openFiles: Set<File> = emptySet()
        ): List<DropdownItem.FileEntry> {
            val rawChildren = dir.listFiles() ?: return emptyList()
            val activePath = currentActive?.absolutePath
            val entries = ArrayList<DropdownItem.FileEntry>()
            for (child in rawChildren) {
                val name = child.name
                if (FileUtils.isHiddenTreeEntry(name)) continue
                val isDir = child.isDirectory
                val isSelected = if (isDir) {
                    activePath != null && activePath.startsWith(child.absolutePath + File.separator)
                } else {
                    currentActive != null && FileUtils.isSameFile(child, currentActive)
                }
                val isOpen = !isDir && openFiles.any { FileUtils.isSameFile(child, it) }
                entries.add(DropdownItem.FileEntry(child, isDir, isSelected, isOpen))
            }
            entries.sortWith(Comparator { a, b ->
                if (a.isDirectory != b.isDirectory) {
                    if (a.isDirectory) -1 else 1
                } else {
                    a.file.name.compareTo(b.file.name, ignoreCase = true)
                }
            })
            return entries
        }

        internal fun resolveScopedSymbols(
            roots: List<DocumentSymbol>,
            cache: OffsetIndexCache?,
            textLen: Int,
            symbolIndex: Int,
            activeChain: List<BreadcrumbView.BreadcrumbSymbol>
        ): List<DocumentSymbol> {
            if (symbolIndex <= 0 || cache == null || activeChain.isEmpty()) {
                return roots
            }
            var currentList = roots
            for (depth in 0 until symbolIndex) {
                val target = activeChain.getOrNull(depth) ?: return currentList
                val match = currentList.firstOrNull { sym ->
                    val selRange = sym.selectionRange ?: sym.range ?: return@firstOrNull false
                    val startOff = cache.toOffset(selRange.start).coerceIn(0, textLen)
                    startOff == target.selectionStartOffset || startOff == target.startOffset
                } ?: return currentList
                currentList = match.children
            }
            return currentList
        }

        internal fun buildOutlineItems(
            roots: List<DocumentSymbol>,
            cache: OffsetIndexCache?,
            textLen: Int,
            symbolIndex: Int,
            activeChain: List<BreadcrumbView.BreadcrumbSymbol>,
            expandedKeys: Set<String>,
            filterQuery: String
        ): List<DropdownItem.SymbolEntry> {
            if (cache == null) return emptyList()
            val scoped = resolveScopedSymbols(roots, cache, textLen, symbolIndex, activeChain)
            if (scoped.isEmpty()) return emptyList()

            val activeSymbol = activeChain.getOrNull(symbolIndex)
            val out = ArrayList<DropdownItem.SymbolEntry>()
            val query = filterQuery.trim().lowercase(Locale.ROOT)

            fun appendNodes(nodes: List<DocumentSymbol>, depth: Int, containerName: String?) {
                for (sym in nodes) {
                    val displayName = formatSymbolLabel(sym)
                    val selRange = sym.selectionRange ?: sym.range
                    val selStart = if (selRange != null) {
                        cache.toOffset(selRange.start).coerceIn(0, textLen)
                    } else {
                        0
                    }
                    val lineNumber = (selRange?.start?.line ?: sym.range?.start?.line ?: 0) + 1
                    val key = symbolKey(sym, selStart)
                    val hasChildren = sym.children.isNotEmpty()
                    val isExpanded = expandedKeys.contains(key)
                    val isActive = activeSymbol != null &&
                        (activeSymbol.selectionStartOffset == selStart || activeSymbol.startOffset == selStart) &&
                        activeSymbol.name.contains(sym.name)

                    if (query.isEmpty()) {
                        out.add(
                            DropdownItem.SymbolEntry(
                                symbol = sym,
                                displayName = displayName,
                                containerName = null,
                                depth = depth,
                                lineNumber = lineNumber,
                                selectionStartOffset = selStart,
                                hasChildren = hasChildren,
                                isExpanded = isExpanded,
                                isActive = isActive
                            )
                        )
                        if (hasChildren && isExpanded) {
                            appendNodes(sym.children, depth + 1, displayName)
                        }
                    } else {
                        if (displayName.lowercase(Locale.ROOT).contains(query)) {
                            out.add(
                                DropdownItem.SymbolEntry(
                                    symbol = sym,
                                    displayName = displayName,
                                    containerName = containerName,
                                    depth = depth,
                                    lineNumber = lineNumber,
                                    selectionStartOffset = selStart,
                                    hasChildren = false,
                                    isExpanded = false,
                                    isActive = isActive
                                )
                            )
                        }
                        if (hasChildren) {
                            appendNodes(sym.children, depth + 1, displayName)
                        }
                    }
                }
            }

            appendNodes(scoped, 0, null)
            return out
        }

        private fun formatSymbolLabel(sym: DocumentSymbol): String {
            val name = sym.name.trim()
            if (name.isEmpty()) return ""
            return if (sym.detail.isNotEmpty() && !name.contains(sym.detail)) {
                "$name ${sym.detail}"
            } else {
                name
            }
        }

        internal fun symbolKey(sym: DocumentSymbol, selStart: Int): String =
            "${sym.kind.value}:${sym.name}:$selStart"

        private fun findActivity(context: Context?): Activity? {
            var current = context
            while (current is ContextWrapper) {
                if (current is Activity) return current
                current = current.baseContext
            }
            return null
        }
    }

    private fun resolveScopedSymbols(
        roots: List<DocumentSymbol>,
        cache: OffsetIndexCache?,
        textLen: Int,
        symbolIndex: Int
    ): List<DocumentSymbol> = resolveScopedSymbols(roots, cache, textLen, symbolIndex, outlineActiveChain)
}
