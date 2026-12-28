package com.cocode.vcode.ide.ui.filetree

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.InputDevice
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.widget.ImageViewCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.cocode.vcode.ide.FeatureFlags
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.core.command.CommandRegistry
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex
import com.cocode.vcode.ide.core.model.Problem
import com.cocode.vcode.ide.data.filetree.DiagnosticCountBadge
import com.cocode.vcode.ide.data.filetree.FileTreeDiagnosticsAggregator
import com.cocode.vcode.ide.data.filetree.FileTreeFilter
import com.cocode.vcode.ide.data.filetree.FileTreeSortMode
import com.cocode.vcode.ide.data.model.FileNode
import com.cocode.vcode.ide.data.repository.ProjectRepository
import com.cocode.vcode.ide.git.core.GitCredentialStore
import com.cocode.vcode.ide.git.core.GitRepository
import com.cocode.vcode.ide.git.core.GitWorkspaceSyncHelper
import com.cocode.vcode.ide.git.model.FileStatus
import com.cocode.vcode.ide.git.model.GitFileItem
import com.cocode.vcode.ide.ui.dialogs.UnifiedConfirmDialog
import com.cocode.vcode.ide.ui.diff.DiffViewerActivity
import com.cocode.vcode.ide.ui.editor.EditorActivity
import com.cocode.vcode.ide.ui.editor.EditorViewModel
import com.cocode.vcode.ide.ui.filetree.helper.FileClipboardHelper
import com.cocode.vcode.ide.ui.filetree.helper.FileImportHelper
import com.cocode.vcode.ide.ui.git.GitBlameActivity
import com.cocode.vcode.ide.ui.github.ShareGistDialogFragment
import com.cocode.vcode.ide.ui.packages.PackageManagerActivity
import com.cocode.vcode.ide.ui.sheets.common.UnifiedInputPresets
import com.cocode.vcode.ide.ui.sheets.files.ProjectSearchBottomSheet
import com.cocode.vcode.ide.ui.sheets.git.FileHistoryDialogFragment
import com.cocode.focora.FocoraShape
import com.cocode.vcode.ide.ui.tour.TourStepSpec
import com.cocode.vcode.ide.ui.util.UiUtils
import com.cocode.vcode.ide.utils.ExecutorProvider
import com.cocode.vcode.ide.utils.FileUtils
import com.cocode.vcode.ide.utils.FontManager
import com.cocode.vcode.ide.views.CustomPopupMenu
import com.cocode.vcode.ide.views.compose.menu.QuickActionItem
import com.google.android.material.button.MaterialButton
import java.io.File
import java.io.FileInputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicLong
import com.cocode.vcode.ide.editor.ui.R as EditorUiR

/**
 * Zero-XML file explorer fragment hosting [FileTreeHeaderView], [RecyclerView],
 * empty/no-filter-match states, quick-filter debouncing, Reveal Active File,
 * persisted tree preferences, and full Pattern 2 context menu + Git actions integration.
 */
class FileTreeFragment : Fragment(), FileTreeAdapter.FileTreeListener {

    interface FileSelectionListener {
        fun onFileSelected(fileNode: FileNode)
        fun onFindInFile(fileNode: FileNode)
        fun onTabSelectedFromExplorer(index: Int) {}
        fun onTabCloseFromExplorer(index: Int) {}
        fun onTabletPanePinChanged(pinned: Boolean) {}
    }

    private lateinit var headerView: FileTreeHeaderView
    private lateinit var openEditorsView: FileTreeOpenEditorsView
    private lateinit var recyclerView: RecyclerView
    private lateinit var emptyStateLayout: LinearLayout
    private lateinit var noMatchStateLayout: LinearLayout

    private lateinit var viewModel: EditorViewModel
    private lateinit var prefs: FileTreeStatePrefs
    private lateinit var adapter: FileTreeAdapter

    private var selectionListener: FileSelectionListener? = null
    private var selectedImportDestination: File? = null
    private var focusedFolderForCreation: File? = null
    private var latestRootNodes: List<FileNode> = emptyList()
    private var cachedIsGitRepo: Boolean? = null

    private var drawerListener: DrawerLayout.DrawerListener? = null
    private var attachedDrawerLayout: DrawerLayout? = null
    private var activeContextPopup: CustomPopupMenu? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingJumpRunnable: Runnable? = null
    private var pendingFilterRunnable: Runnable? = null
    private val filterGeneration = AtomicLong(0L)
    private var currentFilterQuery: String = ""

    private val importFilesLauncher = registerForActivityResult(
        ActivityResultContracts.GetMultipleContents()
    ) { uris ->
        if (!uris.isNullOrEmpty()) {
            copyUrisToProject(uris)
        }
    }

    private val importFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            copyFolderToProject(uri)
        }
    }

    override fun onAttach(context: Context) {
        super.onAttach(context)
        if (context is FileSelectionListener) {
            selectionListener = context
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        val density = ctx.resources.displayMetrics.density
        val outerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(ContextCompat.getColor(ctx, EditorUiR.color.vcode_bg_surface))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val contentColumn = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }

        headerView = FileTreeHeaderView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        contentColumn.addView(headerView)

        openEditorsView = FileTreeOpenEditorsView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        contentColumn.addView(openEditorsView)

        val bodyFrame = FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        recyclerView = RecyclerView(ctx).apply {
            clipToPadding = false
            setPadding(0, (6 * density).toInt(), 0, (12 * density).toInt())
            isVerticalScrollBarEnabled = false
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        bodyFrame.addView(recyclerView)

        emptyStateLayout = buildEmptyProjectState(ctx, density)
        noMatchStateLayout = buildNoFilterMatchState(ctx, density)
        bodyFrame.addView(emptyStateLayout)
        bodyFrame.addView(noMatchStateLayout)

        contentColumn.addView(bodyFrame)
        outerRow.addView(contentColumn)

        // 1dp right-edge hairline separating the drawer cleanly from the editor canvas.
        val rightEdgeDivider = View(ctx).apply {
            setBackgroundColor(ContextCompat.getColor(ctx, EditorUiR.color.vcode_divider))
            layoutParams = LinearLayout.LayoutParams(
                Math.max(1, density.toInt()),
                LinearLayout.LayoutParams.MATCH_PARENT
            )
        }
        outerRow.addView(rightEdgeDivider)

        return outerRow
    }

    private fun buildEmptyProjectState(ctx: Context, density: Float): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            val hPad = (32 * density).toInt()
            setPadding(hPad, 0, hPad, 0)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )

            addView(ImageView(ctx).apply {
                setImageResource(EditorUiR.drawable.ic_folder)
                ImageViewCompat.setImageTintList(
                    this,
                    ColorStateList.valueOf(ContextCompat.getColor(ctx, EditorUiR.color.vcode_text_hint))
                )
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                val iconSize = (52 * density).toInt()
                layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
            })

            addView(TextView(ctx).apply {
                text = ctx.getString(R.string.vcode_empty_folder)
                setTextAppearance(EditorUiR.style.VCode_TextAppearance_DialogTitle)
                setTextColor(ContextCompat.getColor(ctx, EditorUiR.color.vcode_text_primary))
                typeface = FontManager.getInstance().getUiSemiBold(ctx)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (16 * density).toInt() }
            })

            addView(TextView(ctx).apply {
                text = ctx.getString(R.string.vcode_empty_folder_desc)
                setTextAppearance(EditorUiR.style.VCode_TextAppearance_EmptyDescription)
                setTextColor(ContextCompat.getColor(ctx, EditorUiR.color.vcode_text_secondary))
                typeface = FontManager.getInstance().getUiFont(ctx)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (6 * density).toInt() }
            })

            val ctaRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (20 * density).toInt() }
            }

            ctaRow.addView(MaterialButton(ctx).apply {
                text = ctx.getString(R.string.vcode_explorer_new_file)
                isAllCaps = false
                setOnClickListener { resolveCreationTargetFolder()?.let { onAddFileClick(it) } }
            })

            ctaRow.addView(MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = ctx.getString(R.string.vcode_import_files)
                isAllCaps = false
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = (8 * density).toInt() }
                setOnClickListener { launchImportFiles(viewModel.projectRoot) }
            })
            addView(ctaRow)
        }

    private fun buildNoFilterMatchState(ctx: Context, density: Float): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            val hPad = (32 * density).toInt()
            setPadding(hPad, 0, hPad, 0)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )

            addView(ImageView(ctx).apply {
                setImageResource(EditorUiR.drawable.ic_magnifying_glass)
                ImageViewCompat.setImageTintList(
                    this,
                    ColorStateList.valueOf(ContextCompat.getColor(ctx, EditorUiR.color.vcode_text_hint))
                )
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                val iconSize = (52 * density).toInt()
                layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
            })

            addView(TextView(ctx).apply {
                text = ctx.getString(R.string.vcode_explorer_no_filter_matches)
                setTextAppearance(EditorUiR.style.VCode_TextAppearance_DialogTitle)
                setTextColor(ContextCompat.getColor(ctx, EditorUiR.color.vcode_text_primary))
                typeface = FontManager.getInstance().getUiSemiBold(ctx)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (16 * density).toInt() }
            })

            addView(TextView(ctx).apply {
                text = ctx.getString(R.string.vcode_explorer_no_filter_matches_desc)
                setTextAppearance(EditorUiR.style.VCode_TextAppearance_EmptyDescription)
                setTextColor(ContextCompat.getColor(ctx, EditorUiR.color.vcode_text_secondary))
                typeface = FontManager.getInstance().getUiFont(ctx)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (6 * density).toInt() }
            })

            addView(MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = ctx.getString(R.string.vcode_explorer_clear_filter)
                isAllCaps = false
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (20 * density).toInt() }
                setOnClickListener { headerView.clearFilter(hideBar = false) }
            })
        }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        prefs = FileTreeStatePrefs(requireContext())
        viewModel = ViewModelProvider(requireActivity())[EditorViewModel::class.java]

        val indentPx = resources.getDimensionPixelSize(EditorUiR.dimen.vcode_file_tree_indent_per_level)
        val density = resources.displayMetrics.density
        val indentDp = Math.max(1, Math.round(indentPx / Math.max(density, 0.5f)))

        adapter = FileTreeAdapter(this, indentDp, density).apply {
            setFileTreeOptions(prefs.loadOptions())
            onExpandedPathsChanged = { paths ->
                viewModel.projectRoot?.let { prefs.saveExpandedPaths(it, paths) }
            }
            onSelectionChanged = { active, count ->
                updateSelectionHeader(active, count)
            }
        }

        val isTablet = resources.configuration.smallestScreenWidthDp >= 600
        headerView.setTabletPinControls(isTablet, isTablet && prefs.isTabletPanePinned)

        openEditorsView.setExpanded(prefs.isOpenEditorsExpanded)
        openEditorsView.onToggleExpanded = { expanded -> prefs.isOpenEditorsExpanded = expanded }
        openEditorsView.onSaveAllClick = { viewModel.saveAll() }
        openEditorsView.onTabSelected = { index -> selectionListener?.onTabSelectedFromExplorer(index) }
        openEditorsView.onTabCloseRequested = { index -> selectionListener?.onTabCloseFromExplorer(index) }

        recyclerView.layoutManager = LinearLayoutManager(context)
        recyclerView.itemAnimator = null
        recyclerView.adapter = adapter

        if (savedInstanceState != null) {
            val pendingPath = savedInstanceState.getString(KEY_PENDING_IMPORT_DEST)
            if (!pendingPath.isNullOrEmpty()) {
                selectedImportDestination = File(pendingPath)
            }
        }

        // Seed ViewModel with persisted preferences and expanded folders before Stage 2 scans.
        viewModel.setFileTreeOptions(prefs.loadOptions())
        viewModel.projectRoot?.let { root ->
            headerView.setTitle(viewModel.projectName)
            viewModel.setInitialExpandedPaths(prefs.getExpandedPaths(root))
        }

        setupHeaderCallbacks()
        setupEmptySpaceContextMenus()
        setupObservers()
        setupDrawerListener(view)
    }

    private fun setupHeaderCallbacks() {
        headerView.onOverflowClick = { anchor -> showExplorerOptionsMenu(anchor) }
        headerView.onPinToggleClick = {
            val nextPinned = !prefs.isTabletPanePinned
            prefs.isTabletPanePinned = nextPinned
            headerView.setTabletPinControls(true, nextPinned)
            selectionListener?.onTabletPanePinChanged(nextPinned)
        }
        headerView.onFilterQueryChanged = { query -> scheduleFilter(query) }

        headerView.onSelectionExitClick = { adapter.exitSelectionMode() }
        headerView.onSelectionSelectAllClick = { adapter.selectAllVisible() }
        headerView.onSelectionClearClick = { adapter.clearSelection() }
        headerView.onSelectionCopyClick = {
            val files = adapter.getSelectedFiles()
            if (files.isNotEmpty()) {
                adapter.setClipboardFiles(files, false)
                adapter.exitSelectionMode()
            }
        }
        headerView.onSelectionCutClick = {
            val files = adapter.getSelectedFiles()
            if (files.isNotEmpty()) {
                adapter.setClipboardFiles(files, true)
                adapter.exitSelectionMode()
            }
        }
        headerView.onSelectionMoveClick = {
            val files = adapter.getSelectedFiles()
            if (files.isNotEmpty()) {
                showMoveToSheet(files, exitSelectionOnSuccess = true)
            }
        }
        headerView.onSelectionGitToggleClick = {
            performBatchGitStageToggle(adapter.getSelectedFiles())
        }
        headerView.onSelectionDeleteClick = {
            val files = adapter.getSelectedFiles()
            if (files.isNotEmpty()) {
                showDeleteMultipleDialog(files)
            }
        }
    }

    fun exitSelectionModeIfActive(): Boolean {
        if (::adapter.isInitialized && adapter.isSelectionMode()) {
            adapter.exitSelectionMode()
            return true
        }
        return false
    }

    /**
     * Builds the append-only step list for [com.cocode.vcode.ide.ui.tour.TourKeys.FILE_TREE].
     * Returns an empty list while filtering or multi-select mode is active so active workflows
     * are never interrupted.
     */
    fun buildTourSteps(context: Context): List<TourStepSpec> {
        if (!::headerView.isInitialized || !::recyclerView.isInitialized || !::adapter.isInitialized) {
            return emptyList()
        }
        if (headerView.isFilterVisible() || adapter.isSelectionMode()) {
            return emptyList()
        }
        if (activeContextPopup != null) {
            return emptyList()
        }

        val steps = ArrayList<TourStepSpec>(3)
        val overflowView = headerView.getOverflowButtonView()
        if (overflowView.visibility == View.VISIBLE) {
            steps.add(
                TourStepSpec.forView(
                    view = overflowView,
                    title = context.getString(R.string.vcode_tour_filetree_overflow_title),
                    description = context.getString(R.string.vcode_tour_filetree_overflow_desc),
                    shape = FocoraShape.CIRCLE
                )
            )
        }

        val firstRowView = findFirstVisibleTreeRowView()
        if (firstRowView != null) {
            steps.add(
                TourStepSpec.forView(
                    view = firstRowView,
                    title = context.getString(R.string.vcode_tour_filetree_longpress_title),
                    description = context.getString(R.string.vcode_tour_filetree_longpress_desc),
                    shape = FocoraShape.ROUNDED_RECT,
                    cornerRadiusDp = 10f
                )
            )
        }

        val pinView = headerView.getPinButtonView()
        if (pinView.visibility == View.VISIBLE) {
            steps.add(
                TourStepSpec.forView(
                    view = pinView,
                    title = context.getString(R.string.vcode_tour_filetree_pin_title),
                    description = context.getString(R.string.vcode_tour_filetree_pin_desc),
                    shape = FocoraShape.CIRCLE
                )
            )
        }
        return steps
    }

    private fun findFirstVisibleTreeRowView(): View? {
        if (recyclerView.visibility != View.VISIBLE || adapter.itemCount <= 0) {
            return null
        }
        val lm = recyclerView.layoutManager as? LinearLayoutManager ?: return null
        var pos = lm.findFirstCompletelyVisibleItemPosition()
        if (pos == RecyclerView.NO_POSITION) {
            pos = lm.findFirstVisibleItemPosition()
        }
        if (pos == RecyclerView.NO_POSITION) {
            return null
        }
        val itemView = recyclerView.findViewHolderForAdapterPosition(pos)?.itemView ?: return null
        if (!itemView.isAttachedToWindow || itemView.visibility != View.VISIBLE) {
            return null
        }
        if (itemView.width <= 0 || itemView.height <= 0) {
            return null
        }
        return itemView
    }

    fun syncTabletPinState(eligible: Boolean, pinned: Boolean) {
        if (::headerView.isInitialized) {
            headerView.setTabletPinControls(eligible, pinned)
        }
    }

    private fun updateSelectionHeader(active: Boolean, count: Int) {
        val isGitRepo = cachedIsGitRepo == true
        val allStaged = if (isGitRepo && count > 0) {
            val root = viewModel.projectRoot
            val statuses = viewModel.gitStatuses.value
            if (root != null && statuses != null) {
                adapter.getSelectedFiles().all { f ->
                    val rel = FileUtils.getRelativePath(root, f)
                    val s = statuses[rel]
                    s == FileStatus.Type.STAGED_ADDED ||
                        s == FileStatus.Type.STAGED_MODIFIED ||
                        s == FileStatus.Type.STAGED_DELETED
                }
            } else {
                false
            }
        } else {
            false
        }
        headerView.renderSelectionMode(active, count, isGitRepo, allStaged)
    }

    private fun setupEmptySpaceContextMenus() {
        recyclerView.setOnGenericMotionListener { _, event ->
            if (event.isFromSource(InputDevice.SOURCE_CLASS_POINTER) &&
                event.action == MotionEvent.ACTION_BUTTON_PRESS &&
                event.actionButton == MotionEvent.BUTTON_SECONDARY
            ) {
                val child = recyclerView.findChildViewUnder(event.x, event.y)
                val root = viewModel.projectRoot
                if (child == null && root != null) {
                    onNodeContextMenu(recyclerView, FileNode(root, 0), event.x, event.y)
                    return@setOnGenericMotionListener true
                }
            }
            false
        }

        recyclerView.setOnContextClickListener { v ->
            val root = viewModel.projectRoot ?: return@setOnContextClickListener false
            onNodeContextMenu(recyclerView, FileNode(root, 0), v.width / 2f, v.height / 2f)
            true
        }
    }

    private fun setupDrawerListener(view: View) {
        val dl = activity?.findViewById<DrawerLayout>(R.id.drawer_layout)
        if (dl != null) {
            attachDrawerListener(dl)
            return
        }
        view.post {
            if (!isAdded || attachedDrawerLayout != null) return@post
            var parent = view.parent
            while (parent != null) {
                if (parent is DrawerLayout) {
                    attachDrawerListener(parent)
                    break
                }
                parent = parent.parent
            }
        }
    }

    private fun attachDrawerListener(drawerLayout: DrawerLayout) {
        attachedDrawerLayout = drawerLayout
        drawerListener = object : DrawerLayout.SimpleDrawerListener() {
            override fun onDrawerClosed(drawerView: View) {
                clearClipboardState()
            }
        }
        drawerLayout.addDrawerListener(drawerListener!!)
    }

    fun clearClipboardState() {
        if (::adapter.isInitialized) {
            adapter.clearClipboardState()
        }
    }

    private fun setupObservers() {
        viewModel.fileTree.observe(viewLifecycleOwner) { nodes ->
            val root = viewModel.projectRoot ?: return@observe
            if (nodes != null) {
                latestRootNodes = nodes
                headerView.setTitle(viewModel.projectName)
                adapter.setRootPath(root.absolutePath)
                adapter.setProjectName(viewModel.projectName)
                if (currentFilterQuery.isBlank()) {
                    adapter.setHighlightQuery("", isFilterMode = false)
                    adapter.setTree(nodes)
                    updateEmptyVisibility(isTreeEmpty = nodes.isEmpty(), isNoFilterMatch = false)
                } else {
                    runFilterNow(currentFilterQuery)
                }
            }
        }

        viewModel.fileTreeLoading.observe(viewLifecycleOwner) { loading ->
            headerView.setLoading(loading == true)
        }

        viewModel.gitStatuses.observe(viewLifecycleOwner) { statuses ->
            val settings = viewModel.settingsLiveData.value
            if (settings != null && settings.gitShowFileTreeStatus && statuses != null) {
                adapter.setGitStatuses(statuses)
            } else {
                adapter.setGitStatuses(emptyMap())
            }
        }

        viewModel.ignoredPaths.observe(viewLifecycleOwner) { ignored ->
            adapter.setIgnoredPaths(ignored ?: emptySet())
        }

        viewModel.gitRepoSummary.observe(viewLifecycleOwner) { summary ->
            cachedIsGitRepo = summary?.isGitRepo == true
        }

        viewModel.settingsLiveData.observe(viewLifecycleOwner) { settings ->
            if (settings != null) {
                val statuses = viewModel.gitStatuses.value
                if (settings.gitShowFileTreeStatus && statuses != null) {
                    adapter.setGitStatuses(statuses)
                } else {
                    adapter.setGitStatuses(emptyMap())
                }
            }
        }

        viewModel.openFiles.observe(viewLifecycleOwner) { syncOpenEditorsAndDirtyState() }
        viewModel.activeTabIndex.observe(viewLifecycleOwner) { syncOpenEditorsAndDirtyState() }
        viewModel.problems.observe(viewLifecycleOwner) { problems -> updateDiagnosticBadges(problems) }
    }

    private fun syncOpenEditorsAndDirtyState() {
        val openFiles = viewModel.openFiles.value ?: emptyList()
        val activeIndex = viewModel.activeTabIndex.value ?: -1
        openEditorsView.render(openFiles, activeIndex)

        val dirtyPaths = openFiles.asSequence()
            .filter { it.isDirty }
            .mapNotNull { it.file?.absolutePath }
            .toSet()
        adapter.setDirtyFilePaths(dirtyPaths)

        val activeFile = getActiveEditorFile()
        adapter.setActiveFilePath(activeFile?.absolutePath)
    }

    private fun updateDiagnosticBadges(problems: List<Problem>?) {
        val root = viewModel.projectRoot ?: return
        if (problems.isNullOrEmpty()) {
            adapter.setDiagnosticBadges(emptyMap())
            return
        }
        val snapshot = ArrayList(problems)
        ExecutorProvider.getInstance().runOnIo {
            val perFile = HashMap<String, DiagnosticCountBadge>()
            for (p in snapshot) {
                val file = p.file ?: continue
                val key = file.absolutePath
                val delta = when (p.severity) {
                    Problem.Severity.ERROR -> DiagnosticCountBadge(1, 0)
                    Problem.Severity.WARNING -> DiagnosticCountBadge(0, 1)
                    else -> continue
                }
                val existing = perFile[key]
                perFile[key] = if (existing != null) existing.plus(delta) else delta
            }
            val aggregated = FileTreeDiagnosticsAggregator.aggregateByPathWithAncestors(root, perFile)
            ExecutorProvider.getInstance().runOnMain {
                if (isAdded) {
                    adapter.setDiagnosticBadges(aggregated)
                }
            }
        }
    }

    private fun getActiveEditorFile(): File? {
        val files = viewModel.openFiles.value ?: return null
        val index = viewModel.activeTabIndex.value ?: return null
        if (index < 0 || index >= files.size) return null
        return files[index].file
    }

    private fun resolveCreationTargetFolder(): File? {
        val focused = focusedFolderForCreation
        if (focused != null && focused.exists() && focused.isDirectory) {
            return focused
        }
        val activeParent = getActiveEditorFile()?.parentFile
        if (activeParent != null && activeParent.exists() && activeParent.isDirectory) {
            return activeParent
        }
        return viewModel.projectRoot
    }

    private fun revealActiveFileInTree() {
        val activeFile = getActiveEditorFile() ?: return
        if (currentFilterQuery.isNotBlank()) {
            headerView.clearFilter(hideBar = false)
        }
        adapter.revealFile(activeFile) { position ->
            if (isAdded && position >= 0) {
                recyclerView.post {
                    if (isAdded) {
                        recyclerView.smoothScrollToPosition(position)
                    }
                }
            }
        }
    }

    private fun scheduleFilter(query: String) {
        currentFilterQuery = query
        pendingFilterRunnable?.let { mainHandler.removeCallbacks(it) }
        if (query.isBlank()) {
            filterGeneration.incrementAndGet()
            headerView.updateFilterMatchCount("", 0)
            headerView.setLoading(false)
            adapter.setHighlightQuery("", isFilterMode = false)
            adapter.setTree(latestRootNodes)
            updateEmptyVisibility(isTreeEmpty = latestRootNodes.isEmpty(), isNoFilterMatch = false)
            return
        }
        val runnable = Runnable { runFilterNow(query) }
        pendingFilterRunnable = runnable
        mainHandler.postDelayed(runnable, FILTER_DEBOUNCE_MS)
    }

    private fun runFilterNow(query: String) {
        val rootNode = latestRootNodes.firstOrNull() ?: return
        val gen = filterGeneration.incrementAndGet()
        val options = prefs.loadOptions()
        headerView.setLoading(true)
        ExecutorProvider.getInstance().runOnIo {
            val result = FileTreeFilter.filterTree(rootNode, query, options)
            ExecutorProvider.getInstance().runOnMain {
                if (!isAdded || filterGeneration.get() != gen) return@runOnMain
                headerView.setLoading(false)
                headerView.updateFilterMatchCount(query, result.matchCount)
                val filteredRoot = result.filteredRoot
                if (filteredRoot != null && result.matchCount > 0) {
                    adapter.setHighlightQuery(query, isFilterMode = true)
                    adapter.setTree(listOf(filteredRoot))
                    updateEmptyVisibility(isTreeEmpty = false, isNoFilterMatch = false)
                } else {
                    adapter.setHighlightQuery(query, isFilterMode = true)
                    adapter.setTree(emptyList())
                    updateEmptyVisibility(isTreeEmpty = false, isNoFilterMatch = true)
                }
            }
        }
    }

    private fun updateEmptyVisibility(isTreeEmpty: Boolean, isNoFilterMatch: Boolean) {
        emptyStateLayout.visibility = if (isTreeEmpty && !isNoFilterMatch) View.VISIBLE else View.GONE
        noMatchStateLayout.visibility = if (isNoFilterMatch) View.VISIBLE else View.GONE
        recyclerView.visibility = if (!isTreeEmpty && !isNoFilterMatch) View.VISIBLE else View.GONE
    }

    private fun showExplorerOptionsMenu(anchor: View) {
        if (!isAdded || context == null) return
        dismissActiveContextPopup()
        val popup = CustomPopupMenu(requireContext(), anchor)
            .setWidth(UiUtils.dpToPx(requireContext(), 236f))
            .setOnDismissListener { activeContextPopup = null }

        popup.addItem(
            R.drawable.ic_filter,
            getString(R.string.vcode_explorer_filter_files)
        ) {
            headerView.setFilterVisible(!headerView.isFilterVisible(), requestFocus = true)
        }

        popup.addSubmenuItem(
            R.drawable.ic_arrow_down_wide_short,
            getString(R.string.vcode_explorer_sort_by),
            null
        ) { showSortSubmenu(anchor) }

        popup.addToggleItem(
            R.drawable.ic_folder_tree,
            getString(R.string.vcode_explorer_compact_folders),
            prefs.compactFolders,
            true
        ) { checked ->
            prefs.compactFolders = checked
            applyOptionsAndRefresh()
        }

        popup.addToggleItem(
            R.drawable.ic_eye,
            getString(R.string.vcode_explorer_show_hidden),
            prefs.showHiddenFiles,
            true
        ) { checked ->
            prefs.showHiddenFiles = checked
            applyOptionsAndRefresh()
        }

        popup.addDivider()
        popup.addItem(R.drawable.ic_list_check, getString(R.string.vcode_explorer_select_multiple)) {
            adapter.enterSelectionMode(null)
        }
        popup.addItem(R.drawable.ic_arrows_rotate, getString(R.string.vcode_explorer_refresh)) {
            viewModel.refreshFileTree()
        }

        activeContextPopup = popup
        popup.show()
    }

    private fun showSortSubmenu(anchor: View) {
        if (!isAdded || context == null) return
        dismissActiveContextPopup()
        val currentMode = prefs.sortMode
        val popup = CustomPopupMenu(requireContext(), anchor)
            .setWidth(UiUtils.dpToPx(requireContext(), 220f))
            .setOnDismissListener { activeContextPopup = null }

        fun addSortChoice(mode: FileTreeSortMode, labelRes: Int) {
            val iconRes = if (mode == currentMode) R.drawable.ic_check else R.drawable.ic_arrow_down_wide_short
            popup.addItem(iconRes, getString(labelRes)) {
                if (prefs.sortMode != mode) {
                    prefs.sortMode = mode
                    applyOptionsAndRefresh()
                }
            }
        }

        addSortChoice(FileTreeSortMode.NAME_ASC, R.string.vcode_explorer_sort_name_asc)
        addSortChoice(FileTreeSortMode.NAME_DESC, R.string.vcode_explorer_sort_name_desc)
        addSortChoice(FileTreeSortMode.TYPE_ASC, R.string.vcode_explorer_sort_type)
        addSortChoice(FileTreeSortMode.MODIFIED_DESC, R.string.vcode_explorer_sort_modified)

        activeContextPopup = popup
        popup.show()
    }

    private fun applyOptionsAndRefresh() {
        val options = prefs.loadOptions()
        adapter.setFileTreeOptions(options)
        viewModel.setFileTreeOptions(options)
        viewModel.refreshFileTree()
    }

    private fun copyUrisToProject(uris: List<Uri>) {
        val root = selectedImportDestination ?: viewModel.projectRoot
        FileImportHelper.copyUrisToProject(requireContext(), uris, root) {
            viewModel.refreshFileTree()
            viewModel.projectRoot?.let { WorkspaceIndex.getInstance().indexProjectIncremental(it) }
        }
    }

    private fun copyFolderToProject(treeUri: Uri) {
        val root = selectedImportDestination ?: viewModel.projectRoot
        FileImportHelper.copyFolderToProject(requireContext(), treeUri, root) {
            viewModel.refreshFileTree()
            viewModel.projectRoot?.let { WorkspaceIndex.getInstance().indexProjectIncremental(it) }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        selectedImportDestination?.let {
            outState.putString(KEY_PENDING_IMPORT_DEST, it.absolutePath)
        }
    }

    private fun launchImportFiles(targetFile: File?) {
        selectedImportDestination = resolveImportDestination(targetFile)
        importFilesLauncher.launch("*/*")
    }

    private fun launchImportFolder(targetFile: File?) {
        selectedImportDestination = resolveImportDestination(targetFile)
        importFolderLauncher.launch(null)
    }

    private fun resolveImportDestination(targetFile: File?): File? {
        if (targetFile == null) return viewModel.projectRoot
        if (targetFile.isDirectory) return targetFile
        return targetFile.parentFile ?: viewModel.projectRoot
    }

    override fun onFolderFocused(folder: File) {
        focusedFolderForCreation = folder
    }

    override fun onFileClick(file: File) {
        if (!file.isDirectory) {
            selectionListener?.onFileSelected(FileNode(file, 0))
        }
    }

    override fun onNodeLongClick(anchor: View?, node: FileNode) {
        if (anchor == null) return
        onNodeContextMenu(anchor, node, anchor.width / 2f, anchor.height / 2f)
    }

    override fun onNodeContextMenu(anchor: View?, node: FileNode, x: Float, y: Float) {
        if (anchor == null || !isAdded || context == null) return
        dismissActiveContextPopup()
        val file = node.file
        val projectRoot = viewModel.projectRoot
        val isRoot = projectRoot != null && file.absolutePath == projectRoot.absolutePath

        val clipboardFile = adapter.getClipboardFile()
        val canPaste = clipboardFile != null && clipboardFile.exists()

        val anchorLocation = IntArray(2)
        anchor.getLocationOnScreen(anchorLocation)
        val clickXOnScreen = anchorLocation[0] + x.toInt()
        val clickYOnScreen = anchorLocation[1] + y.toInt()

        val popup = CustomPopupMenu(requireContext(), anchor)
            .setWidth(UiUtils.dpToPx(requireContext(), if (isRoot) 220f else 248f))
            .setOnDismissListener { activeContextPopup = null }

        if (isRoot) {
            popup.addItem(R.drawable.ic_file_plus, getString(R.string.vcode_explorer_new_file)) {
                onAddFileClick(file)
            }
            popup.addItem(R.drawable.ic_folder_plus, getString(R.string.vcode_explorer_new_folder)) {
                onAddFolderClick(file)
            }
            popup.addDivider()
            if (canPaste) {
                popup.addItem(R.drawable.ic_paste, getString(EditorUiR.string.vcode_action_paste)) {
                    performPaste(file)
                }
                popup.addDivider()
            }
            popup.addItem(R.drawable.ic_file_import, getString(R.string.vcode_import_files)) {
                launchImportFiles(file)
            }
            popup.addItem(R.drawable.ic_folder_plus, getString(R.string.vcode_import_folder)) {
                launchImportFolder(file)
            }
            popup.addDivider()
            if (FeatureFlags.ENABLE_PACKAGE_MANAGER) {
                popup.addItem(R.drawable.ic_box, getString(R.string.vcode_package_manager)) {
                    showPackageManager()
                }
                popup.addDivider()
            }
            addFindInFilesPopupItem(popup, file, node)
        } else {
            // Compact folder chains let users switch which intermediate directory popup actions target.
            var activeTargetFile: File = file
            val compactChain = if (node.isDirectory) node.compactChain else emptyList()
            if (compactChain.size > 1) {
                popup.addSegmentSwitcherRow(
                    segments = compactChain.map { it.name },
                    initialSelectedIndex = compactChain.lastIndex
                ) { idx ->
                    activeTargetFile = compactChain[idx]
                }
                popup.addDivider()
            }

            val quickActions = listOf(
                popup.createQuickAction(
                    getString(EditorUiR.string.vcode_action_rename),
                    EditorUiR.drawable.ic_pen,
                    false,
                    true
                ) { showRenameDialog(activeTargetFile) },
                popup.createQuickAction(
                    getString(EditorUiR.string.vcode_action_copy),
                    EditorUiR.drawable.ic_copy,
                    false,
                    true
                ) { adapter.setClipboardState(activeTargetFile, false) },
                popup.createQuickAction(
                    getString(EditorUiR.string.vcode_action_cut),
                    R.drawable.ic_scissors,
                    false,
                    true
                ) { adapter.setClipboardState(activeTargetFile, true) },
                popup.createQuickAction(
                    getString(R.string.vcode_action_delete),
                    R.drawable.ic_trash,
                    true,
                    true
                ) { showDeleteDialog(activeTargetFile) }
            )
            popup.addQuickActionRow(quickActions)
            popup.addDivider()

            if (node.isDirectory) {
                popup.addItem(R.drawable.ic_file_plus, getString(R.string.vcode_explorer_new_file)) {
                    onAddFileClick(activeTargetFile)
                }
                popup.addItem(R.drawable.ic_folder_plus, getString(R.string.vcode_explorer_new_folder)) {
                    onAddFolderClick(activeTargetFile)
                }
            }

            if (canPaste) {
                popup.addItem(R.drawable.ic_paste, getString(EditorUiR.string.vcode_action_paste)) {
                    val destDir = if (node.isDirectory) activeTargetFile else activeTargetFile.parentFile
                    performPaste(destDir)
                }
            }

            popup.addSubmenuItem(
                EditorUiR.drawable.ic_copy,
                getString(R.string.vcode_copy_path),
                null
            ) { showCopyPathPopup(anchor, activeTargetFile, clickXOnScreen, clickYOnScreen) }

            popup.addSubmenuItem(
                R.drawable.ic_file_import,
                getString(R.string.vcode_file_tree_import),
                null
            ) { showImportPopup(anchor, activeTargetFile, clickXOnScreen, clickYOnScreen) }

            popup.addSubmenuItem(
                EditorUiR.drawable.ic_ellipsis_vertical,
                getString(R.string.vcode_explorer_more),
                null
            ) { showMoreSubmenu(anchor, activeTargetFile, node, clickXOnScreen, clickYOnScreen) }

            popup.addDivider()

            if (FeatureFlags.ENABLE_PACKAGE_MANAGER && "package.json" == file.name) {
                popup.addItem(R.drawable.ic_box, getString(R.string.vcode_package_manager)) {
                    showPackageManager()
                }
            }
            addFindInFilesPopupItem(popup, activeTargetFile, node)
            if (!node.isDirectory) {
                popup.addItem(EditorUiR.drawable.ic_magnifying_glass, getString(EditorUiR.string.vcode_find_usages)) {
                    val usages = WorkspaceIndex.getInstance().findFileUsages(activeTargetFile.name)
                    if (usages.isNullOrEmpty()) {
                        Toast.makeText(context, EditorUiR.string.vcode_no_usages_found, Toast.LENGTH_SHORT).show()
                        return@addItem
                    }
                    val searchSheet = ProjectSearchBottomSheet()
                    searchSheet.setUsages(getString(EditorUiR.string.vcode_find_usages), activeTargetFile.name, usages)
                    searchSheet.setListener { f, line, col -> navigateToSearchResult(f, line, col) }
                    searchSheet.show(childFragmentManager, "FindUsages")
                }
            }

            val isGitRepo = cachedIsGitRepo ?: (projectRoot != null && File(projectRoot, ".git").exists())
            val relPath = if (isGitRepo && projectRoot != null) FileUtils.getRelativePath(projectRoot, file) else ""
            val isSignedInToGitHub = !node.isDirectory && GitCredentialStore().hasCredentials(requireContext())
            val showGitRow = (isGitRepo && !relPath.isNullOrEmpty()) || isSignedInToGitHub

            if (showGitRow) {
                popup.addDivider()
                val statuses = viewModel.gitStatuses.value
                val status = if (statuses != null && relPath != null) statuses[relPath] else null
                val ignored = viewModel.ignoredPaths.value
                val isIgnored = ignored != null && relPath != null && ignored.contains(relPath)
                val dotColor = resolveGitStatusDotColor(status)

                popup.addSubmenuItem(
                    EditorUiR.drawable.ic_git,
                    getString(R.string.vcode_file_tree_git_and_github),
                    dotColor
                ) {
                    val target = activeTargetFile
                    val targetRel = if (isGitRepo && projectRoot != null) {
                        FileUtils.getRelativePath(projectRoot, target) ?: ""
                    } else {
                        ""
                    }
                    val targetStatus = if (statuses != null && targetRel.isNotEmpty()) statuses[targetRel] else null
                    val targetIgnored = ignored != null && targetRel.isNotEmpty() && ignored.contains(targetRel)
                    openGitActionsSheet(
                        projectRoot,
                        target,
                        targetRel,
                        isGitRepo,
                        targetStatus,
                        targetIgnored,
                        isSignedInToGitHub
                    )
                }
            }
        }

        val fileCommands = CommandRegistry.getInstance().allCommands
        var hasCustomFileCommand = false
        for (cmd in fileCommands) {
            if ("File".equals(cmd.category, ignoreCase = true) || "FileTree".equals(cmd.category, ignoreCase = true)) {
                if (!hasCustomFileCommand) {
                    popup.addDivider()
                    hasCustomFileCommand = true
                }
                val icon = if (cmd.iconResId != 0) cmd.iconResId else EditorUiR.drawable.ic_terminal
                popup.addItem(icon, cmd.title) {
                    try {
                        cmd.execute(file, node)
                    } catch (t: Throwable) {
                        Log.e("FileTreeFragment", "Error executing file command ${cmd.id}", t)
                    }
                }
            }
        }

        activeContextPopup = popup
        popup.showAtAnchorRect(anchor, clickXOnScreen, clickYOnScreen, clickXOnScreen, clickYOnScreen)
    }

    private fun resolveGitStatusDotColor(status: FileStatus.Type?): Int? {
        if (status == null || context == null) return null
        val colorRes = when (status) {
            FileStatus.Type.CONFLICTED -> EditorUiR.color.vcode_accent_error
            FileStatus.Type.STAGED_ADDED,
            FileStatus.Type.STAGED_MODIFIED,
            FileStatus.Type.STAGED_DELETED -> EditorUiR.color.vcode_git_staged_color
            FileStatus.Type.UNSTAGED_MODIFIED,
            FileStatus.Type.UNSTAGED_DELETED -> EditorUiR.color.vcode_git_modified_color
            FileStatus.Type.UNTRACKED -> EditorUiR.color.vcode_git_untracked_color
            else -> return null
        }
        return ContextCompat.getColor(requireContext(), colorRes)
    }

    private fun openGitActionsSheet(
        projectRoot: File?,
        file: File,
        relPath: String,
        isGitRepo: Boolean,
        status: FileStatus.Type?,
        isIgnored: Boolean,
        isSignedInToGitHub: Boolean
    ) {
        if (!isAdded || context == null) return
        val projectPath = projectRoot?.absolutePath ?: ""
        val isStaged = status == FileStatus.Type.STAGED_ADDED ||
            status == FileStatus.Type.STAGED_MODIFIED ||
            status == FileStatus.Type.STAGED_DELETED
        val code = if (status == FileStatus.Type.CONFLICTED) "U" else "M"

        FileTreeGitActionsDialogFragment.show(
            childFragmentManager,
            projectPath,
            file.name,
            relPath,
            file.isDirectory,
            isGitRepo,
            status,
            isIgnored,
            isSignedInToGitHub,
            object : FileTreeGitActionsListener {
                override fun onViewDiff() {
                    if (projectRoot == null || !isAdded) return
                    val item = GitFileItem(relPath, file.name, code, isStaged)
                    startActivity(DiffViewerActivity.newIntent(requireContext(), projectRoot.absolutePath, item))
                }

                override fun onStage() {
                    if (projectRoot == null) return
                    runGitFileAction(projectRoot) { repo -> repo.stageFile(relPath) }
                }

                override fun onUnstage() {
                    if (projectRoot == null) return
                    runGitFileAction(projectRoot) { repo -> repo.unstageFile(relPath) }
                }

                override fun onDiscardChanges() {
                    if (projectRoot == null || !isAdded) return
                    UnifiedConfirmDialog.showDelete(
                        childFragmentManager,
                        requireContext(),
                        UnifiedConfirmDialog.DeleteType.DISCARD,
                        file.name,
                        null
                    ) { runGitDiscardAction(projectRoot, relPath) }
                }

                override fun onAddToGitIgnore() {
                    if (projectRoot == null) return
                    runGitFileAction(projectRoot) { repo ->
                        repo.addToGitIgnore(relPath)
                        ExecutorProvider.getInstance().runOnMain {
                            if (isAdded) {
                                Toast.makeText(
                                    requireContext(),
                                    getString(R.string.vcode_git_added_to_gitignore, file.name),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }
                }

                override fun onViewHistory() {
                    if (projectRoot == null || !isAdded) return
                    FileHistoryDialogFragment.show(childFragmentManager, projectRoot.absolutePath, relPath)
                }

                override fun onViewBlame() {
                    if (projectRoot == null || !isAdded) return
                    startActivity(GitBlameActivity.newIntent(requireContext(), projectRoot.absolutePath, relPath))
                }

                override fun onOpenOnGitHub(resolvedUrl: String) {
                    if (!isAdded) return
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(resolvedUrl)))
                    } catch (_: Exception) {
                        Toast.makeText(requireContext(), R.string.vcode_could_not_open_url, Toast.LENGTH_SHORT).show()
                    }
                }

                override fun onShareAsGist() {
                    shareFileAsGist(file)
                }
            }
        )
    }

    private fun shareFileAsGist(file: File?) {
        if (file == null) return
        ExecutorProvider.getInstance().runOnIo {
            if (!file.isFile) return@runOnIo
            if (file.length() > MAX_GIST_SHARE_BYTES) {
                ExecutorProvider.getInstance().runOnMain {
                    if (isAdded) {
                        Toast.makeText(requireContext(), R.string.vcode_github_gist_too_large_error, Toast.LENGTH_SHORT).show()
                    }
                }
                return@runOnIo
            }
            var bytes: ByteArray
            try {
                FileInputStream(file).use { input ->
                    val len = Math.max(0, file.length().toInt())
                    bytes = ByteArray(len)
                    var offset = 0
                    while (offset < bytes.size) {
                        val read = input.read(bytes, offset, bytes.size - offset)
                        if (read < 0) break
                        offset += read
                    }
                    if (offset < bytes.size) {
                        bytes = bytes.copyOf(offset)
                    }
                }
            } catch (e: Exception) {
                ExecutorProvider.getInstance().runOnMain {
                    if (isAdded) {
                        Toast.makeText(requireContext(), e.message, Toast.LENGTH_SHORT).show()
                    }
                }
                return@runOnIo
            }
            val probeLen = Math.min(bytes.size, 8192)
            for (i in 0 until probeLen) {
                if (bytes[i] == 0.toByte()) {
                    ExecutorProvider.getInstance().runOnMain {
                        if (isAdded) {
                            Toast.makeText(requireContext(), R.string.vcode_github_gist_binary_error, Toast.LENGTH_SHORT).show()
                        }
                    }
                    return@runOnIo
                }
            }
            val content = String(bytes, StandardCharsets.UTF_8)
            ExecutorProvider.getInstance().runOnMain {
                if (isAdded) {
                    ShareGistDialogFragment.show(childFragmentManager, file.name, content)
                }
            }
        }
    }

    private fun runGitFileAction(projectRoot: File, op: (GitRepository) -> Unit) {
        ExecutorProvider.getInstance().runOnIo {
            val repo = GitRepository()
            try {
                repo.openRepository(projectRoot)
                op(repo)
                viewModel.refreshGitStatuses()
            } catch (e: Exception) {
                ExecutorProvider.getInstance().runOnMain {
                    if (isAdded) {
                        Toast.makeText(requireContext(), e.message, Toast.LENGTH_SHORT).show()
                    }
                }
            } finally {
                repo.close()
            }
        }
    }

    private fun runGitDiscardAction(projectRoot: File, relPath: String) {
        ExecutorProvider.getInstance().runOnIo {
            val repo = GitRepository()
            try {
                repo.openRepository(projectRoot)
                val pre = GitWorkspaceSyncHelper.capturePreState(repo)
                repo.discardFile(relPath)
                GitWorkspaceSyncHelper.syncAfterGitMutation(
                    repo, projectRoot, pre, listOf(relPath), true
                )
                viewModel.refreshGitStatuses()
            } catch (e: Exception) {
                ExecutorProvider.getInstance().runOnMain {
                    if (isAdded) {
                        Toast.makeText(requireContext(), e.message, Toast.LENGTH_SHORT).show()
                    }
                }
            } finally {
                repo.close()
            }
        }
    }

    private fun addFindInFilesPopupItem(popup: CustomPopupMenu, file: File, node: FileNode) {
        popup.addItem(EditorUiR.drawable.ic_magnifying_glass, getString(R.string.vcode_find_in_files)) {
            if (node.isDirectory) {
                val searchSheet = ProjectSearchBottomSheet()
                searchSheet.setProjectRoot(file)
                searchSheet.setListener { f, line, col -> navigateToSearchResult(f, line, col) }
                searchSheet.show(childFragmentManager, "ProjectSearch")
            } else {
                selectionListener?.onFindInFile(node)
            }
        }
    }

    private fun navigateToSearchResult(searchedFile: File, lineNumber: Int, column: Int) {
        selectionListener?.onFileSelected(FileNode(searchedFile, 0))
        val editorActivity = activity as? EditorActivity ?: return
        pendingJumpRunnable?.let { mainHandler.removeCallbacks(it) }
        val runnable = Runnable {
            pendingJumpRunnable = null
            if (isAdded && !editorActivity.isFinishing && !editorActivity.isDestroyed) {
                editorActivity.jumpToPosition(lineNumber, column)
            }
        }
        pendingJumpRunnable = runnable
        mainHandler.postDelayed(runnable, 500L)
    }

    private fun showCopyPathPopup(anchor: View, file: File, anchorX: Int, anchorY: Int) {
        if (!isAdded || context == null) return
        dismissActiveContextPopup()
        val popup = CustomPopupMenu(requireContext(), anchor)
            .setWidth(UiUtils.dpToPx(requireContext(), 248f))
            .setOnDismissListener { activeContextPopup = null }
            .addItem(EditorUiR.drawable.ic_copy, getString(R.string.vcode_absolute_path)) {
                copyToSystemClipboard("Absolute Path", file.absolutePath)
            }
            .addItem(EditorUiR.drawable.ic_copy, getString(R.string.vcode_relative_path)) {
                viewModel.projectRoot?.let { root ->
                    val relPath = FileUtils.getRelativePath(root, file)
                    if (!relPath.isNullOrEmpty()) {
                        copyToSystemClipboard("Relative Path", relPath)
                    }
                }
            }
        activeContextPopup = popup
        popup.showAtAnchorRect(anchor, anchorX, anchorY, anchorX, anchorY)
    }

    private fun showImportPopup(anchor: View, file: File, anchorX: Int, anchorY: Int) {
        if (!isAdded || context == null) return
        dismissActiveContextPopup()
        val popup = CustomPopupMenu(requireContext(), anchor)
            .setWidth(UiUtils.dpToPx(requireContext(), 248f))
            .setOnDismissListener { activeContextPopup = null }
            .addItem(R.drawable.ic_file_import, getString(R.string.vcode_import_files)) {
                launchImportFiles(file)
            }
            .addItem(R.drawable.ic_folder_plus, getString(R.string.vcode_import_folder)) {
                launchImportFolder(file)
            }
        activeContextPopup = popup
        popup.showAtAnchorRect(anchor, anchorX, anchorY, anchorX, anchorY)
    }

    private fun dismissActiveContextPopup() {
        activeContextPopup?.dismissImmediate()
        activeContextPopup = null
    }

    private fun copyToSystemClipboard(label: String, text: String) {
        val clipboard = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(context, R.string.vcode_path_copied_to_clipboard, Toast.LENGTH_SHORT).show()
    }

    private fun showMoreSubmenu(anchor: View, file: File, node: FileNode, anchorX: Int, anchorY: Int) {
        if (!isAdded || context == null) return
        dismissActiveContextPopup()
        val popup = CustomPopupMenu(requireContext(), anchor)
            .setWidth(UiUtils.dpToPx(requireContext(), 228f))
            .setOnDismissListener { activeContextPopup = null }

        popup.addItem(R.drawable.ic_clone, getString(R.string.vcode_explorer_duplicate)) {
            duplicateNode(file)
        }
        popup.addItem(R.drawable.ic_folder_open, getString(R.string.vcode_explorer_move_to)) {
            showMoveToSheet(listOf(file), exitSelectionOnSuccess = false)
        }
        if (!node.isDirectory) {
            popup.addItem(R.drawable.ic_share_nodes, getString(R.string.vcode_explorer_share_file)) {
                shareFileExternally(file)
            }
        }
        popup.addItem(EditorUiR.drawable.ic_info, getString(R.string.vcode_explorer_properties)) {
            val root = viewModel.projectRoot
            val rel = if (root != null) FileUtils.getRelativePath(root, file) else ""
            val status = if (!rel.isNullOrEmpty()) viewModel.gitStatuses.value?.get(rel) else null
            FilePropertiesDialogFragment.show(childFragmentManager, root, file, status)
        }
        popup.addDivider()
        popup.addItem(R.drawable.ic_list_check, getString(R.string.vcode_explorer_select_multiple)) {
            adapter.enterSelectionMode(file)
        }

        activeContextPopup = popup
        popup.showAtAnchorRect(anchor, anchorX, anchorY, anchorX, anchorY)
    }

    private fun duplicateNode(source: File) {
        val parent = source.parentFile ?: return
        FileClipboardHelper.performPaste(requireContext(), source, false, parent) { success, _, _ ->
            if (success) {
                viewModel.refreshFileTree()
                viewModel.projectRoot?.let { WorkspaceIndex.getInstance().indexProjectIncremental(it) }
            }
        }
    }

    private fun showMoveToSheet(sources: List<File>, exitSelectionOnSuccess: Boolean) {
        val root = viewModel.projectRoot ?: return
        MoveToFolderDialogFragment.show(childFragmentManager, root, sources) { destDir ->
            FileClipboardHelper.performPasteMultiple(requireContext(), sources, true, destDir) { success, movedSources, movedTargets ->
                if (exitSelectionOnSuccess) {
                    adapter.exitSelectionMode()
                }
                if (success) {
                    for (i in movedSources.indices) {
                        if (i < movedTargets.size) {
                            viewModel.handleNodeMoved(movedSources[i], movedTargets[i])
                        }
                    }
                } else {
                    viewModel.refreshFileTree()
                }
            }
        }
    }

    private fun shareFileExternally(file: File) {
        try {
            val ctx = requireContext()
            val authority = "${ctx.packageName}.fileprovider"
            val contentUri = FileProvider.getUriForFile(ctx, authority, file)
            val mimeType = ctx.contentResolver.getType(contentUri) ?: "text/plain"
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, contentUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(sendIntent, getString(R.string.vcode_explorer_share_file)))
        } catch (_: Exception) {
            Toast.makeText(context, R.string.vcode_explorer_share_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun performBatchGitStageToggle(files: List<File>) {
        val root = viewModel.projectRoot ?: return
        val statuses = viewModel.gitStatuses.value ?: emptyMap()
        val relPaths = files.mapNotNull { f ->
            val rel = FileUtils.getRelativePath(root, f)
            if (rel.isNullOrEmpty()) null else rel
        }
        if (relPaths.isEmpty()) return
        val allStaged = relPaths.all { rel ->
            val s = statuses[rel]
            s == FileStatus.Type.STAGED_ADDED ||
                s == FileStatus.Type.STAGED_MODIFIED ||
                s == FileStatus.Type.STAGED_DELETED
        }
        runGitFileAction(root) { repo ->
            for (rel in relPaths) {
                if (allStaged) repo.unstageFile(rel) else repo.stageFile(rel)
            }
            ExecutorProvider.getInstance().runOnMain {
                if (isAdded) adapter.exitSelectionMode()
            }
        }
    }

    private fun showDeleteMultipleDialog(files: List<File>) {
        if (!isAdded || context == null) return
        val label = getString(R.string.vcode_explorer_delete_multiple_title, files.size)
        UnifiedConfirmDialog.showDelete(
            childFragmentManager,
            requireContext(),
            UnifiedConfirmDialog.DeleteType.FILE,
            label,
            getString(R.string.vcode_explorer_delete_multiple_desc)
        ) {
            adapter.exitSelectionMode()
            for (file in files) {
                viewModel.deleteNode(file)
            }
        }
    }

    private fun performPaste(destinationDir: File?) {
        val sources = adapter.getClipboardFiles()
        val isCut = adapter.isCutAction()
        if (sources.size > 1) {
            FileClipboardHelper.performPasteMultiple(requireContext(), sources, isCut, destinationDir) { success, movedSources, movedTargets ->
                if (success) {
                    if (isCut) {
                        adapter.clearClipboardState()
                        for (i in movedSources.indices) {
                            if (i < movedTargets.size) {
                                viewModel.handleNodeMoved(movedSources[i], movedTargets[i])
                            }
                        }
                    } else {
                        viewModel.refreshFileTree()
                        viewModel.projectRoot?.let { WorkspaceIndex.getInstance().indexProjectIncremental(it) }
                    }
                } else {
                    viewModel.refreshFileTree()
                }
            }
            return
        }
        val source = sources.firstOrNull() ?: adapter.getClipboardFile()
        FileClipboardHelper.performPaste(requireContext(), source, isCut, destinationDir) { success, src, tgt ->
            if (success) {
                if (isCut) {
                    adapter.setClipboardState(null, false)
                    viewModel.handleNodeMoved(src, tgt)
                } else {
                    viewModel.refreshFileTree()
                    viewModel.projectRoot?.let { WorkspaceIndex.getInstance().indexProjectIncremental(it) }
                }
            } else {
                viewModel.refreshFileTree()
            }
        }
    }

    private fun showRenameDialog(file: File) {
        val type = if (file.isDirectory) UnifiedInputPresets.RenameType.FOLDER else UnifiedInputPresets.RenameType.FILE
        UnifiedInputPresets.showRename(childFragmentManager, requireContext(), type, file.name) { newName ->
            viewModel.renameNode(file, newName)
        }
    }

    private fun showDeleteDialog(file: File) {
        val type = if (file.isDirectory) UnifiedConfirmDialog.DeleteType.FOLDER else UnifiedConfirmDialog.DeleteType.FILE
        UnifiedConfirmDialog.showDelete(childFragmentManager, requireContext(), type, file.name, null) {
            viewModel.deleteNode(file)
        }
    }

    override fun onAddFileClick(parentDir: File) {
        var projectName = viewModel.projectName
        if (projectName.isNullOrEmpty() || (viewModel.projectRoot != null && projectName == viewModel.projectRoot.name)) {
            projectName = ProjectRepository.getProjectName(parentDir)
        }
        UnifiedInputPresets.showNewFile(childFragmentManager, requireContext(), parentDir, projectName) { fileName, initialContent ->
            viewModel.createFile(parentDir, fileName, initialContent)
        }
    }

    override fun onAddFolderClick(parentDir: File) {
        UnifiedInputPresets.showNewFolder(
            childFragmentManager,
            requireContext(),
            viewModel.projectRoot,
            viewModel.projectName,
            parentDir,
            UnifiedInputPresets.NewFolderAtCallback { targetDir, folderName ->
                viewModel.createDirectory(targetDir, folderName)
            }
        )
    }

    private fun showPackageManager() {
        val root = viewModel.projectRoot ?: return
        context?.let { PackageManagerActivity.start(it, root) }
    }

    override fun onDestroyView() {
        pendingJumpRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingJumpRunnable = null
        pendingFilterRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingFilterRunnable = null
        dismissActiveContextPopup()
        attachedDrawerLayout?.let { dl ->
            drawerListener?.let { dl.removeDrawerListener(it) }
        }
        drawerListener = null
        attachedDrawerLayout = null
        clearClipboardState()
        super.onDestroyView()
    }

    companion object {
        private const val KEY_PENDING_IMPORT_DEST = "pending_import_destination"
        private const val FILTER_DEBOUNCE_MS = 180L
        private const val MAX_GIST_SHARE_BYTES = 512L * 1024L
    }
}
