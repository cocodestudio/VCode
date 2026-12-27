package com.cocode.vcode.ide.ui.filetree

import android.graphics.PorterDuff
import android.graphics.Typeface
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.AsyncListDiffer
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.core.model.FileType
import com.cocode.vcode.ide.data.filetree.DiagnosticCountBadge
import com.cocode.vcode.ide.data.filetree.FileTreeFilter
import com.cocode.vcode.ide.data.filetree.FileTreeOptions
import com.cocode.vcode.ide.data.model.FileNode
import com.cocode.vcode.ide.git.model.FileStatus
import com.cocode.vcode.ide.ui.util.FileIconHelper
import com.cocode.vcode.ide.ui.util.UiUtils
import com.cocode.vcode.ide.utils.ExecutorProvider
import com.cocode.vcode.ide.utils.FileUtils
import com.cocode.vcode.ide.utils.FontManager
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import com.cocode.vcode.ide.editor.ui.R as EditorUiR

/**
 * Multi-view-type RecyclerView adapter for the zero-XML file explorer.
 * Uses [AsyncListDiffer] for off-thread diffing, supports Compact Folders,
 * empty/unreadable folder placeholders, smooth chevron feedback, and targeted payload updates.
 */
class FileTreeAdapter @JvmOverloads constructor(
    private val listener: FileTreeListener?,
    indentDp: Int,
    screenDensity: Float
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    enum class PlaceholderKind {
        EMPTY_FOLDER,
        PERMISSION_DENIED
    }

    sealed class TreeDisplayItem {
        abstract val stableKey: String

        data class NodeItem(
            val node: FileNode,
            val isActiveFile: Boolean,
            val highlightQuery: String
        ) : TreeDisplayItem() {
            override val stableKey: String get() = node.absolutePath
        }

        data class PlaceholderItem(
            val parentPath: String,
            val depth: Int,
            val kind: PlaceholderKind
        ) : TreeDisplayItem() {
            override val stableKey: String get() = "placeholder:$parentPath:${kind.name}"
        }
    }

    interface FileTreeListener {
        fun onFileClick(file: File)
        fun onAddFileClick(parentDir: File)
        fun onAddFolderClick(parentDir: File)
        fun onNodeLongClick(anchor: View?, node: FileNode)

        fun onNodeContextMenu(anchor: View?, node: FileNode, x: Float, y: Float) {
            onNodeLongClick(anchor, node)
        }

        fun onFolderFocused(folder: File) {}
    }

    private val indentWidthPx: Int = (indentDp * screenDensity).toInt()
    private val flatItems = ArrayList<TreeDisplayItem>()
    private var differ: AsyncListDiffer<TreeDisplayItem>? = null
    private val treeVersion = AtomicLong(0L)

    private var rootNodesCache: List<FileNode> = emptyList()
    private var gitStatusMap: Map<String, FileStatus.Type>? = null
    private var ignoredPaths: Set<String>? = null
    private var diagnosticBadgeMap: Map<String, DiagnosticCountBadge> = emptyMap()
    private var dirtyFilePaths: Set<String> = emptySet()
    private var rootPath: String? = null
    private var projectName: String? = null
    private var activeFilePath: String? = null
    private var highlightQuery: String = ""
    private var fileTreeOptions: FileTreeOptions = FileTreeOptions.DEFAULT
    private var filterMode: Boolean = false

    private var clipboardFile: File? = null
    private var clipboardFiles: List<File> = emptyList()
    private var isCutAction: Boolean = false

    private var selectionMode: Boolean = false
    private val selectedPaths = LinkedHashSet<String>()

    var onExpandedPathsChanged: ((Set<String>) -> Unit)? = null
    var onSelectionChanged: ((Boolean, Int) -> Unit)? = null

    private fun ensureDiffer(): AsyncListDiffer<TreeDisplayItem> {
        var current = differ
        if (current == null) {
            current = AsyncListDiffer(this, ITEM_DIFF_CALLBACK)
            differ = current
        }
        return current
    }

    private fun currentSnapshot(): List<TreeDisplayItem> =
        differ?.currentList ?: flatItems

    private fun submitSnapshot(items: List<TreeDisplayItem>) {
        ensureDiffer().submitList(ArrayList(items))
    }

    fun setRootPath(rootPath: String?) {
        this.rootPath = rootPath
    }

    fun setProjectName(projectName: String?) {
        this.projectName = projectName
    }

    fun setFileTreeOptions(options: FileTreeOptions) {
        this.fileTreeOptions = options
    }

    fun setHighlightQuery(query: String, isFilterMode: Boolean = query.isNotBlank()) {
        val normalized = query.trim()
        val changed = this.highlightQuery != normalized || this.filterMode != isFilterMode
        this.highlightQuery = normalized
        this.filterMode = isFilterMode
        if (changed && flatItems.isNotEmpty()) {
            rebuildDisplayItems(preserveExistingExpansion = false)
        }
    }

    fun setActiveFilePath(path: String?) {
        val normalizedNew = normalizePath(path)
        val normalizedOld = normalizePath(activeFilePath)
        if (normalizedOld == normalizedNew) return
        activeFilePath = normalizedNew

        val snapshot = currentSnapshot()
        for (i in snapshot.indices) {
            val item = snapshot[i]
            if (item is TreeDisplayItem.NodeItem) {
                val nodePath = normalizePath(item.node.absolutePath)
                if (nodePath == normalizedOld || nodePath == normalizedNew) {
                    val updated = item.copy(isActiveFile = nodePath == normalizedNew)
                    if (i < flatItems.size && flatItems[i].stableKey == item.stableKey) {
                        flatItems[i] = updated
                    }
                    notifyItemChanged(i, PAYLOAD_ACTIVE_FILE)
                }
            }
        }
    }

    /**
     * Updates the tree off the main thread while preserving expanded folder paths unless in filter mode.
     */
    fun setTree(rootNodes: List<FileNode>?) {
        treeVersion.incrementAndGet()
        val incoming = rootNodes ?: emptyList()

        if (!filterMode) {
            val expandedPaths = collectExpandedPathsFromFlat()
            if (expandedPaths.isNotEmpty()) {
                restoreExpandedState(incoming, expandedPaths)
            }
        }

        rootNodesCache = incoming
        rebuildDisplayItems(preserveExistingExpansion = false)
    }

    private fun rebuildDisplayItems(preserveExistingExpansion: Boolean) {
        if (preserveExistingExpansion && !filterMode) {
            restoreExpandedState(rootNodesCache, collectExpandedPathsFromFlat())
        }
        val newItems = ArrayList<TreeDisplayItem>()
        flatten(rootNodesCache, newItems)
        flatItems.clear()
        flatItems.addAll(newItems)
        submitSnapshot(newItems)
    }

    fun collapseAll() {
        var changed = false
        for (node in rootNodesCache) {
            if (collapseDescendants(node, isRoot = true)) {
                changed = true
            }
        }
        if (changed) {
            rebuildDisplayItems(preserveExistingExpansion = false)
            notifyExpandedPathsChanged()
        }
    }

    private fun collapseDescendants(node: FileNode, isRoot: Boolean): Boolean {
        var changed = false
        if (!isRoot && node.isDirectory && node.isExpanded) {
            node.isExpanded = false
            changed = true
        }
        val children = node.children
        if (children != null) {
            for (child in children) {
                if (collapseDescendants(child, isRoot = false)) {
                    changed = true
                }
            }
        }
        return changed
    }

    fun getExpandedPaths(): Set<String> = collectExpandedPathsFromFlat()

    /**
     * Lazily expands all ancestor directories of [targetFile] (handling compact folder chains)
     * and invokes [onRevealed] with the flat adapter index once visible.
     */
    fun revealFile(targetFile: File, onRevealed: (Int) -> Unit) {
        val rootDir = rootPath?.let { File(it) } ?: return
        val ancestors = FileTreeFilter.collectAncestorPathsForReveal(rootDir, targetFile)
        val versionAtStart = treeVersion.get()
        expandAncestorsAndLocate(rootDir, targetFile, ancestors, 0, versionAtStart, onRevealed)
    }

    private fun expandAncestorsAndLocate(
        rootDir: File,
        targetFile: File,
        ancestors: List<String>,
        ancestorIdx: Int,
        versionAtStart: Long,
        onRevealed: (Int) -> Unit
    ) {
        if (treeVersion.get() != versionAtStart) return
        val targetNorm = normalizePath(targetFile.absolutePath)

        // Check if target is already visible in the flattened list.
        val existingIdx = flatItems.indexOfFirst {
            it is TreeDisplayItem.NodeItem && normalizePath(it.node.absolutePath) == targetNorm
        }
        if (existingIdx >= 0) {
            onRevealed(existingIdx)
            return
        }

        if (ancestorIdx >= ancestors.size) return
        val desiredAncestorNorm = normalizePath(ancestors[ancestorIdx])
        val matchingFolderIdx = flatItems.indexOfFirst { item ->
            if (item !is TreeDisplayItem.NodeItem || !item.node.isDirectory) return@indexOfFirst false
            val node = item.node
            normalizePath(node.absolutePath) == desiredAncestorNorm ||
                node.compactChain.any { normalizePath(it.absolutePath) == desiredAncestorNorm }
        }

        if (matchingFolderIdx < 0) {
            expandAncestorsAndLocate(rootDir, targetFile, ancestors, ancestorIdx + 1, versionAtStart, onRevealed)
            return
        }

        val folderNode = (flatItems[matchingFolderIdx] as TreeDisplayItem.NodeItem).node
        if (folderNode.isExpanded && folderNode.isChildrenLoaded) {
            expandAncestorsAndLocate(rootDir, targetFile, ancestors, ancestorIdx + 1, versionAtStart, onRevealed)
            return
        }

        folderNode.isExpanded = true
        if (!folderNode.isChildrenLoaded) {
            val dirFile = folderNode.file
            val childDepth = folderNode.depth + 1
            val optionsSnapshot = fileTreeOptions
            ExecutorProvider.getInstance().runOnIo {
                val directChildren = FileUtils.buildDirectoryChildren(rootDir, dirFile, childDepth, optionsSnapshot)
                ExecutorProvider.getInstance().runOnMain {
                    if (treeVersion.get() != versionAtStart) return@runOnMain
                    folderNode.children = directChildren
                    folderNode.isChildrenLoaded = true
                    rebuildDisplayItems(preserveExistingExpansion = false)
                    notifyExpandedPathsChanged()
                    expandAncestorsAndLocate(rootDir, targetFile, ancestors, ancestorIdx + 1, versionAtStart, onRevealed)
                }
            }
        } else {
            rebuildDisplayItems(preserveExistingExpansion = false)
            notifyExpandedPathsChanged()
            expandAncestorsAndLocate(rootDir, targetFile, ancestors, ancestorIdx + 1, versionAtStart, onRevealed)
        }
    }

    fun getCurrentItemsForTest(): List<TreeDisplayItem> = ArrayList(flatItems)

    fun setClipboardState(file: File?, isCut: Boolean) {
        setClipboardFiles(if (file != null) listOf(file) else emptyList(), isCut)
    }

    fun setClipboardFiles(files: List<File>, isCut: Boolean) {
        val oldPaths = clipboardFiles.mapNotNull { normalizePath(it.absolutePath) }
        val newPaths = files.mapNotNull { normalizePath(it.absolutePath) }
        clipboardFiles = ArrayList(files)
        clipboardFile = files.firstOrNull()
        isCutAction = isCut && files.isNotEmpty()

        try {
            if (hasObservers()) {
                val snapshot = currentSnapshot()
                for (i in snapshot.indices) {
                    val item = snapshot[i]
                    if (item is TreeDisplayItem.NodeItem) {
                        val nodePath = normalizePath(item.node.absolutePath) ?: continue
                        val affectsOld = oldPaths.any { nodePath == it || nodePath.startsWith("$it/") }
                        val affectsNew = newPaths.any { nodePath == it || nodePath.startsWith("$it/") }
                        if (affectsOld || affectsNew) {
                            notifyItemChanged(i, PAYLOAD_CLIPBOARD)
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    fun getClipboardFiles(): List<File> = ArrayList(clipboardFiles)

    fun clearClipboardState() {
        if (clipboardFile != null || clipboardFiles.isNotEmpty() || isCutAction) {
            setClipboardFiles(emptyList(), false)
        }
    }

    fun isNodeCut(node: FileNode?): Boolean {
        if (!isCutAction || clipboardFiles.isEmpty() || node?.file == null) {
            return false
        }
        val nodePath = normalizePath(node.absolutePath) ?: return false
        return clipboardFiles.any { cutFile ->
            if (node.file == cutFile) return@any true
            val cutPath = normalizePath(cutFile.absolutePath) ?: return@any false
            nodePath == cutPath || nodePath.startsWith("$cutPath/")
        }
    }

    fun isSelectionMode(): Boolean = selectionMode

    fun getSelectedFiles(): List<File> = selectedPaths.map { File(it) }

    fun enterSelectionMode(initialFile: File?) {
        val changedMode = !selectionMode
        selectionMode = true
        if (initialFile != null) {
            selectedPaths.add(initialFile.absolutePath)
        }
        if (changedMode) {
            notifySelectionRowsChanged()
        } else if (initialFile != null) {
            notifySingleSelectionRow(initialFile.absolutePath)
        }
        onSelectionChanged?.invoke(selectionMode, selectedPaths.size)
    }

    fun exitSelectionMode() {
        if (!selectionMode && selectedPaths.isEmpty()) return
        selectionMode = false
        selectedPaths.clear()
        notifySelectionRowsChanged()
        onSelectionChanged?.invoke(false, 0)
    }

    fun toggleSelection(file: File) {
        if (!selectionMode) {
            enterSelectionMode(file)
            return
        }
        val path = file.absolutePath
        if (!selectedPaths.add(path)) {
            selectedPaths.remove(path)
        }
        notifySingleSelectionRow(path)
        onSelectionChanged?.invoke(selectionMode, selectedPaths.size)
    }

    fun selectAllVisible() {
        if (!selectionMode) selectionMode = true
        for (item in flatItems) {
            if (item is TreeDisplayItem.NodeItem) {
                val node = item.node
                if (rootPath == null || node.absolutePath != rootPath) {
                    selectedPaths.add(node.absolutePath)
                }
            }
        }
        notifySelectionRowsChanged()
        onSelectionChanged?.invoke(selectionMode, selectedPaths.size)
    }

    fun clearSelection() {
        selectedPaths.clear()
        notifySelectionRowsChanged()
        onSelectionChanged?.invoke(selectionMode, 0)
    }

    private fun isNodeSelected(node: FileNode): Boolean =
        selectionMode && selectedPaths.contains(node.absolutePath)

    private fun notifySelectionRowsChanged() {
        val size = currentSnapshot().size
        if (size > 0 && hasObservers()) {
            notifyItemRangeChanged(0, size, PAYLOAD_SELECTION)
        }
    }

    private fun notifySingleSelectionRow(absPath: String) {
        if (!hasObservers()) return
        val snapshot = currentSnapshot()
        for (i in snapshot.indices) {
            val item = snapshot[i]
            if (item is TreeDisplayItem.NodeItem && item.node.absolutePath == absPath) {
                notifyItemChanged(i, PAYLOAD_SELECTION)
                break
            }
        }
    }

    fun setDiagnosticBadges(badges: Map<String, DiagnosticCountBadge>?) {
        val next = badges ?: emptyMap()
        if (diagnosticBadgeMap == next) return
        val previous = diagnosticBadgeMap
        diagnosticBadgeMap = next
        if (!hasObservers()) return
        val snapshot = currentSnapshot()
        for (i in snapshot.indices) {
            val item = snapshot[i]
            if (item is TreeDisplayItem.NodeItem) {
                val rel = item.node.relativePath
                if (previous[rel] != next[rel]) {
                    notifyItemChanged(i, PAYLOAD_DIAGNOSTICS)
                }
            }
        }
    }

    fun setDirtyFilePaths(paths: Set<String>?) {
        val next = paths?.mapNotNull { normalizePath(it) }?.toSet() ?: emptySet()
        if (dirtyFilePaths == next) return
        val previous = dirtyFilePaths
        dirtyFilePaths = next
        if (!hasObservers()) return
        val snapshot = currentSnapshot()
        for (i in snapshot.indices) {
            val item = snapshot[i]
            if (item is TreeDisplayItem.NodeItem && !item.node.isDirectory) {
                val norm = normalizePath(item.node.absolutePath) ?: continue
                if (previous.contains(norm) != next.contains(norm)) {
                    notifyItemChanged(i, PAYLOAD_DIRTY_STATE)
                }
            }
        }
    }

    fun getClipboardFile(): File? = clipboardFile

    fun isCutAction(): Boolean = isCutAction

    fun setGitStatuses(statuses: Map<String, FileStatus.Type>?) {
        if (gitStatusMap == statuses) return
        gitStatusMap = statuses
        val size = currentSnapshot().size
        if (size > 0) {
            notifyItemRangeChanged(0, size, PAYLOAD_GIT_STATUS)
        }
    }

    fun setIgnoredPaths(ignoredPaths: Set<String>?) {
        if (this.ignoredPaths == ignoredPaths) return
        this.ignoredPaths = ignoredPaths
        val size = currentSnapshot().size
        if (size > 0) {
            notifyItemRangeChanged(0, size, PAYLOAD_GIT_STATUS)
        }
    }

    private fun collectExpandedPathsFromFlat(): Set<String> {
        val expanded = HashSet<String>()
        for (item in flatItems) {
            if (item is TreeDisplayItem.NodeItem && item.node.isDirectory && item.node.isExpanded) {
                expanded.add(item.node.absolutePath)
            }
        }
        return expanded
    }

    private fun notifyExpandedPathsChanged() {
        if (!filterMode) {
            onExpandedPathsChanged?.invoke(collectExpandedPathsFromFlat())
        }
    }

    private fun restoreExpandedState(nodes: List<FileNode>?, expandedPaths: Set<String>) {
        if (nodes == null) return
        for (node in nodes) {
            if (node.isDirectory) {
                if (expandedPaths.contains(node.absolutePath)) {
                    node.isExpanded = true
                }
                restoreExpandedState(node.children, expandedPaths)
            }
        }
    }

    private fun flatten(nodes: List<FileNode>?, out: MutableList<TreeDisplayItem>) {
        if (nodes == null) return
        val activeNorm = normalizePath(activeFilePath)
        for (node in nodes) {
            val isActive = !node.isDirectory && activeNorm != null && normalizePath(node.absolutePath) == activeNorm
            out.add(TreeDisplayItem.NodeItem(node, isActive, highlightQuery))
            if (node.isDirectory && node.isExpanded) {
                val children = node.children
                if (!node.isReadable) {
                    out.add(
                        TreeDisplayItem.PlaceholderItem(
                            node.absolutePath,
                            node.depth + 1,
                            PlaceholderKind.PERMISSION_DENIED
                        )
                    )
                } else if (children != null && children.isNotEmpty()) {
                    flatten(children, out)
                } else if (node.isChildrenLoaded && !filterMode && node.depth > 0) {
                    out.add(
                        TreeDisplayItem.PlaceholderItem(
                            node.absolutePath,
                            node.depth + 1,
                            PlaceholderKind.EMPTY_FOLDER
                        )
                    )
                }
            }
        }
    }

    private fun isSupportedByEditor(file: File): Boolean {
        val ext = FileUtils.getExtension(file.name).lowercase()
        if (ext.isEmpty()) return true
        val fileType = FileType.fromExtension(ext)
        if (fileType == FileType.IMAGE || fileType == FileType.GIF ||
            fileType == FileType.ICO || fileType == FileType.BMP ||
            fileType == FileType.FONT
        ) {
            return true
        }
        return fileType == null || fileType.isTextBased
    }

    override fun getItemViewType(position: Int): Int {
        val item = currentSnapshot().getOrNull(position) ?: flatItems.getOrNull(position)
        return if (item is TreeDisplayItem.PlaceholderItem) VIEW_TYPE_PLACEHOLDER else VIEW_TYPE_NODE
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return if (viewType == VIEW_TYPE_PLACEHOLDER) {
            PlaceholderViewHolder(createPlaceholderView(parent), indentWidthPx)
        } else {
            NodeViewHolder(FileTreeRowView(parent.context, indentWidthPx), this)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val item = currentSnapshot().getOrNull(position) ?: flatItems.getOrNull(position) ?: return
        when (holder) {
            is NodeViewHolder -> if (item is TreeDisplayItem.NodeItem) holder.bind(item)
            is PlaceholderViewHolder -> if (item is TreeDisplayItem.PlaceholderItem) holder.bind(item)
        }
    }

    override fun onBindViewHolder(
        holder: RecyclerView.ViewHolder,
        position: Int,
        payloads: MutableList<Any>
    ) {
        if (payloads.isEmpty() || holder !is NodeViewHolder) {
            super.onBindViewHolder(holder, position, payloads)
            return
        }
        val item = (currentSnapshot().getOrNull(position) ?: flatItems.getOrNull(position)) as? TreeDisplayItem.NodeItem
            ?: return
        if (payloads.contains(PAYLOAD_CLIPBOARD)) {
            holder.updateCutOpacity(item.node)
        }
        if (payloads.contains(PAYLOAD_GIT_STATUS)) {
            holder.updateGitStatus(item.node)
        }
        if (payloads.contains(PAYLOAD_ACTIVE_FILE)) {
            holder.updateActiveState(item.node)
        }
        if (payloads.contains(PAYLOAD_DIAGNOSTICS)) {
            holder.updateDiagnosticBadge(item.node)
        }
        if (payloads.contains(PAYLOAD_DIRTY_STATE)) {
            holder.updateDirtyState(item.node)
        }
        if (payloads.contains(PAYLOAD_SELECTION)) {
            holder.updateSelectionState(item.node)
        }
    }

    override fun getItemCount(): Int = currentSnapshot().size

    private fun createPlaceholderView(parent: ViewGroup): LinearLayout {
        val ctx = parent.context
        val density = ctx.resources.displayMetrics.density
        val rowHeight = ctx.resources.getDimensionPixelSize(EditorUiR.dimen.vcode_file_tree_item_height)
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = false
            isFocusable = false
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (rowHeight * 0.8f).toInt()
            )
            setPadding(0, 0, (16 * density).toInt(), 0)
            val label = TextView(ctx).apply {
                setTextAppearance(EditorUiR.style.VCode_TextAppearance_Description)
                setTextColor(ContextCompat.getColor(ctx, EditorUiR.color.vcode_text_hint))
                typeface = Typeface.create(FontManager.getInstance().getUiFont(ctx), Typeface.ITALIC)
                maxLines = 1
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            }
            addView(label)
        }
    }

    private class PlaceholderViewHolder(
        private val root: LinearLayout,
        private val indentWidthPx: Int
    ) : RecyclerView.ViewHolder(root) {
        private val label: TextView = root.getChildAt(0) as TextView

        fun bind(item: TreeDisplayItem.PlaceholderItem) {
            val density = root.resources.displayMetrics.density
            val startPad = item.depth * indentWidthPx + (26 * density).toInt()
            root.setPadding(startPad, 0, (16 * density).toInt(), 0)
            val textRes = if (item.kind == PlaceholderKind.PERMISSION_DENIED) {
                R.string.vcode_explorer_permission_denied
            } else {
                R.string.vcode_explorer_empty_subdir
            }
            label.setText(textRes)
        }
    }

    class NodeViewHolder(
        val rowView: FileTreeRowView,
        private val adapter: FileTreeAdapter
    ) : RecyclerView.ViewHolder(rowView) {

        private var boundNode: FileNode? = null
        private var lastContextMenuTime = 0L

        init {
            setupListeners()
        }

        private fun resolvePosition(): Int {
            val bindingPos = bindingAdapterPosition
            if (bindingPos != RecyclerView.NO_POSITION) return bindingPos
            val absPos = absoluteAdapterPosition
            if (absPos != RecyclerView.NO_POSITION) return absPos
            val node = boundNode ?: return RecyclerView.NO_POSITION
            return adapter.flatItems.indexOfFirst {
                it is TreeDisplayItem.NodeItem && it.node === node
            }
        }

        private fun resolveNode(): FileNode? {
            val pos = resolvePosition()
            if (pos != RecyclerView.NO_POSITION) {
                val item = adapter.currentSnapshot().getOrNull(pos) ?: adapter.flatItems.getOrNull(pos)
                if (item is TreeDisplayItem.NodeItem) {
                    return item.node
                }
            }
            return boundNode
        }

        private fun setupListeners() {
            rowView.setOnClickListener {
                val pos = resolvePosition()
                val node = resolveNode() ?: return@setOnClickListener
                if (adapter.selectionMode) {
                    val isRoot = adapter.rootPath != null && node.absolutePath == adapter.rootPath
                    if (!isRoot) {
                        adapter.toggleSelection(node.file)
                    }
                    return@setOnClickListener
                }
                if (node.isDirectory) {
                    adapter.listener?.onFolderFocused(node.file)
                    val targetPos = if (pos != RecyclerView.NO_POSITION) {
                        pos
                    } else {
                        adapter.flatItems.indexOfFirst { it is TreeDisplayItem.NodeItem && it.node === node }
                    }
                    if (targetPos != RecyclerView.NO_POSITION) {
                        handleDirectoryClick(node)
                    }
                } else {
                    handleFileClick(node.file)
                }
            }

            rowView.setOnLongClickListener { v ->
                triggerContextMenu(v.width / 2f, v.height / 2f)
            }

            rowView.setOnContextClickListener { v ->
                triggerContextMenu(v.width / 2f, v.height / 2f)
            }

            rowView.chevron.setOnContextClickListener {
                triggerContextMenu(rowView.width / 2f, rowView.height / 2f)
            }

            rowView.setOnGenericMotionListener { _, event ->
                if (event.isFromSource(InputDevice.SOURCE_CLASS_POINTER) &&
                    event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS &&
                    event.actionButton == MotionEvent.BUTTON_SECONDARY
                ) {
                    triggerContextMenu(event.x, event.y)
                } else {
                    false
                }
            }

            rowView.setOnTouchListener(object : View.OnTouchListener {
                private var isSecondaryDown = false
                private var downX = 0f
                private var downY = 0f

                override fun onTouch(v: View, event: MotionEvent): Boolean {
                    if (event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) {
                        return false
                    }
                    val isPointer = event.isFromSource(InputDevice.SOURCE_MOUSE) ||
                        event.isFromSource(InputDevice.SOURCE_STYLUS)
                    val action = event.actionMasked
                    val hasSecondary = (event.buttonState and MotionEvent.BUTTON_SECONDARY) != 0 ||
                        event.actionButton == MotionEvent.BUTTON_SECONDARY

                    if (isPointer && hasSecondary) {
                        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_BUTTON_PRESS) {
                            isSecondaryDown = true
                            downX = event.x
                            downY = event.y
                            return true
                        }
                    }

                    if (isSecondaryDown) {
                        when (action) {
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_BUTTON_RELEASE -> {
                                isSecondaryDown = false
                                return triggerContextMenu(downX, downY)
                            }
                            MotionEvent.ACTION_CANCEL -> {
                                isSecondaryDown = false
                                return true
                            }
                            MotionEvent.ACTION_MOVE -> return true
                        }
                    }
                    return false
                }
            })

            rowView.setOnKeyListener { v, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN &&
                    (keyCode == KeyEvent.KEYCODE_MENU || (keyCode == KeyEvent.KEYCODE_F10 && event.isShiftPressed))
                ) {
                    triggerContextMenu(v.width / 2f, v.height / 2f)
                } else {
                    false
                }
            }
        }

        private fun triggerContextMenu(x: Float, y: Float): Boolean {
            val now = SystemClock.uptimeMillis()
            if (now - lastContextMenuTime < 250L) {
                return true
            }
            lastContextMenuTime = now
            val node = resolveNode() ?: return false
            if (node.isDirectory) {
                adapter.listener?.onFolderFocused(node.file)
            }
            adapter.listener?.onNodeContextMenu(rowView, node, x, y)
            return true
        }

        private fun handleDirectoryClick(node: FileNode) {
            val newExpanded = !node.isExpanded
            node.isExpanded = newExpanded
            rowView.setExpandedState(newExpanded, animate = true)

            if (newExpanded && !node.isChildrenLoaded && !adapter.filterMode) {
                val dirFile = node.file
                val rootFile = adapter.rootPath?.let { File(it) } ?: dirFile
                val childDepth = node.depth + 1
                val versionAtStart = adapter.treeVersion.get()
                val optionsSnapshot = adapter.fileTreeOptions
                ExecutorProvider.getInstance().runOnIo {
                    val directChildren = FileUtils.buildDirectoryChildren(rootFile, dirFile, childDepth, optionsSnapshot)
                    ExecutorProvider.getInstance().runOnMain {
                        if (adapter.treeVersion.get() != versionAtStart || !node.isExpanded) {
                            return@runOnMain
                        }
                        node.children = directChildren
                        node.isChildrenLoaded = true
                        if (dirFile.listFiles() == null) {
                            node.isReadable = false
                        }
                        adapter.rebuildDisplayItems(preserveExistingExpansion = false)
                        adapter.notifyExpandedPathsChanged()
                    }
                }
                return
            }

            adapter.rebuildDisplayItems(preserveExistingExpansion = false)
            adapter.notifyExpandedPathsChanged()
        }

        private fun handleFileClick(clickedFile: File) {
            if (adapter.isSupportedByEditor(clickedFile)) {
                adapter.listener?.onFileClick(clickedFile)
            } else {
                UiUtils.openFileExternally(rowView.context, clickedFile)
            }
        }

        fun bind(item: TreeDisplayItem.NodeItem) {
            val node = item.node
            boundNode = node
            rowView.setDepth(node.depth)

            val isRoot = adapter.rootPath != null && node.absolutePath == adapter.rootPath
            val labelText = if (isRoot && !adapter.projectName.isNullOrEmpty()) {
                adapter.projectName!!
            } else {
                node.displayName
            }
            rowView.setFormattedLabel(labelText, if (isRoot) "" else item.highlightQuery)
            rowView.icon.imageTintList = null

            updateActiveState(node)
            updateSelectionState(node)
            updateDirtyState(node)
            updateDiagnosticBadge(node)
            updateCutOpacity(node)

            if (node.isDirectory) {
                bindDirectory(node)
            } else {
                bindFile(node)
            }
        }

        fun updateActiveState(node: FileNode) {
            val activeNorm = normalizePath(adapter.activeFilePath)
            val isActive = !node.isDirectory && activeNorm != null && normalizePath(node.absolutePath) == activeNorm
            rowView.setActive(isActive)
        }

        fun updateSelectionState(node: FileNode) {
            val isRoot = adapter.rootPath != null && node.absolutePath == adapter.rootPath
            rowView.setSelectionIndicator(adapter.selectionMode && !isRoot, adapter.isNodeSelected(node))
        }

        fun updateDirtyState(node: FileNode) {
            val dirty = !node.isDirectory &&
                normalizePath(node.absolutePath)?.let { adapter.dirtyFilePaths.contains(it) } == true
            rowView.setDirty(dirty)
        }

        fun updateDiagnosticBadge(node: FileNode) {
            val rel = resolveRelativePath(node)
            rowView.setDiagnosticBadge(adapter.diagnosticBadgeMap[rel])
        }

        fun updateCutOpacity(node: FileNode) {
            rowView.alpha = if (adapter.isNodeCut(node)) CUT_OPACITY else NORMAL_OPACITY
        }

        private fun bindDirectory(node: FileNode) {
            rowView.chevron.visibility = View.VISIBLE
            rowView.setExpandedState(node.isExpanded, animate = false)

            rowView.icon.visibility = View.VISIBLE
            rowView.icon.setImageResource(
                if (node.isExpanded) R.drawable.ic_folder_open else EditorUiR.drawable.ic_folder
            )
            val folderColor = ContextCompat.getColor(rowView.context, EditorUiR.color.vcode_accent_primary)
            rowView.icon.setColorFilter(folderColor, PorterDuff.Mode.SRC_IN)
            rowView.nameView.typeface = FontManager.getInstance().getUiSemiBold(rowView.context)

            updateGitStatus(node)
        }

        private fun bindFile(node: FileNode) {
            rowView.chevron.visibility = View.INVISIBLE
            rowView.icon.visibility = View.VISIBLE
            rowView.nameView.typeface = FontManager.getInstance().getUiMedium(rowView.context)

            FileIconHelper.setFileIconAndColor(rowView.icon, node.name)
            updateGitStatus(node)
        }

        fun updateGitStatus(node: FileNode) {
            val relativePath = resolveRelativePath(node)
            val isIgnored = adapter.ignoredPaths?.contains(relativePath) == true
            val isCut = adapter.isNodeCut(node)
            rowView.alpha = when {
                isCut -> CUT_OPACITY
                isIgnored -> IGNORED_OPACITY
                else -> NORMAL_OPACITY
            }
            val statusMap = adapter.gitStatusMap
            if (statusMap != null && adapter.rootPath != null) {
                val status = statusMap[relativePath]
                if (status != null) {
                    rowView.gitStatusBadge.visibility = View.VISIBLE
                    rowView.gitStatusBadge.setStatus(status)
                } else {
                    rowView.gitStatusBadge.visibility = View.GONE
                }
            } else {
                rowView.gitStatusBadge.visibility = View.GONE
            }
        }

        private fun resolveRelativePath(node: FileNode): String {
            val cached = node.relativePath
            if (cached.isNotEmpty()) return cached
            val root = adapter.rootPath ?: return ""
            val computed = FileUtils.getRelativePath(File(root), node.file)
            node.relativePath = computed
            return computed ?: ""
        }
    }

    companion object {
        const val CUT_OPACITY = 0.5f
        const val IGNORED_OPACITY = 0.55f
        const val NORMAL_OPACITY = 1.0f

        @JvmField
        val PAYLOAD_CLIPBOARD: Any = Any()

        @JvmField
        val PAYLOAD_GIT_STATUS: Any = Any()

        @JvmField
        val PAYLOAD_ACTIVE_FILE: Any = Any()

        @JvmField
        val PAYLOAD_DIAGNOSTICS: Any = Any()

        @JvmField
        val PAYLOAD_DIRTY_STATE: Any = Any()

        @JvmField
        val PAYLOAD_SELECTION: Any = Any()

        private const val VIEW_TYPE_NODE = 0
        private const val VIEW_TYPE_PLACEHOLDER = 1

        private val ITEM_DIFF_CALLBACK = object : DiffUtil.ItemCallback<TreeDisplayItem>() {
            override fun areItemsTheSame(oldItem: TreeDisplayItem, newItem: TreeDisplayItem): Boolean =
                oldItem.stableKey == newItem.stableKey

            override fun areContentsTheSame(oldItem: TreeDisplayItem, newItem: TreeDisplayItem): Boolean {
                if (oldItem is TreeDisplayItem.NodeItem && newItem is TreeDisplayItem.NodeItem) {
                    val o = oldItem.node
                    val n = newItem.node
                    return o.isExpanded == n.isExpanded &&
                        o.depth == n.depth &&
                        o.isDirectory == n.isDirectory &&
                        o.isReadable == n.isReadable &&
                        o.displayName == n.displayName &&
                        o.name == n.name &&
                        oldItem.isActiveFile == newItem.isActiveFile &&
                        oldItem.highlightQuery == newItem.highlightQuery
                }
                return oldItem == newItem
            }
        }

        private fun normalizePath(path: String?): String? {
            if (path == null) return null
            var normalized = path.replace('\\', '/')
            if (normalized.endsWith("/") && normalized.length > 1) {
                normalized = normalized.substring(0, normalized.length - 1)
            }
            return normalized
        }
    }
}
