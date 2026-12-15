package com.cocode.vcode.ide.ui.sheets.files

import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.rememberNestedScrollInteropConnection
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.core.editor.search.SearchEngine
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex
import com.cocode.vcode.ide.core.lsp.model.LspLocation
import com.cocode.vcode.ide.core.model.FileType
import com.cocode.vcode.ide.core.platform.PlatformFileOps
import com.cocode.vcode.ide.core.service.DocumentStore
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem
import com.cocode.vcode.ide.core.vfs.VirtualFile
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.ui.dialogs.ConfirmDialogConfig
import com.cocode.vcode.ide.ui.dialogs.UnifiedConfirmDialog
import com.cocode.vcode.ide.ui.settings.components.VCodeEmptyState
import com.cocode.vcode.ide.ui.settings.components.VCodePrimaryButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextField
import com.cocode.vcode.ide.ui.sheets.BaseBottomSheetDialogFragment
import com.cocode.vcode.ide.utils.ExecutorProvider
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import com.cocode.vcode.ide.views.util.ViewIconHelper
import com.google.android.material.bottomsheet.BottomSheetDialog
import kotlinx.coroutines.delay
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.net.URI
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Bottom sheet for project-wide Find & Replace and LSP Find Usages.
 */
class ProjectSearchBottomSheet : BaseBottomSheetDialogFragment() {

    enum class Mode {
        FIND_IN_FILES,
        FIND_USAGES
    }

    fun interface ProjectSearchListener {
        fun onSearchResultSelected(file: File, lineNumber: Int, column: Int)
    }

    class ProjectSearchResult(
        @JvmField val file: File,
        @JvmField val line: Int,
        @JvmField val column: Int,
        @JvmField val snippet: String,
        @JvmField val matchStart: Int,
        @JvmField val matchEnd: Int
    ) {
        constructor(
            file: File,
            line: Int,
            snippet: String,
            matchStart: Int,
            matchEnd: Int
        ) : this(file, line, 1, snippet, matchStart, matchEnd)
    }

    data class FileGroup(
        val file: File,
        val matches: List<ProjectSearchResult>
    )

    private var currentMode: Mode = Mode.FIND_IN_FILES
    private var projectRoot: File? = null
    private var customTitle: String? = null
    private var queryWord: String? = null
    private var locations: List<LspLocation>? = null
    private var listener: ProjectSearchListener? = null

    private val searchEngine = SearchEngine()
    private val searchSeq = AtomicLong(0L)
    private val isSearchingState = mutableStateOf(false)
    private val resultsState = mutableStateOf<List<FileGroup>>(emptyList())
    private val hasSearchedState = mutableStateOf(false)

    override fun expectsSoftInput(): Boolean = currentMode == Mode.FIND_IN_FILES

    fun setProjectRoot(root: File?) {
        this.projectRoot = root
        this.currentMode = Mode.FIND_IN_FILES
        if (!isStateSaved) {
            val args = arguments ?: Bundle()
            args.putString(ARG_MODE, Mode.FIND_IN_FILES.name)
            args.putString(ARG_PROJECT_ROOT_PATH, root?.absolutePath)
            arguments = args
        }
    }

    fun setListener(listener: ProjectSearchListener?) {
        this.listener = listener
    }

    fun setUsages(title: String?, query: String?, locations: List<LspLocation>?) {
        this.currentMode = Mode.FIND_USAGES
        this.customTitle = title
        this.queryWord = query
        this.locations = locations
        if (!isStateSaved) {
            val args = arguments ?: Bundle()
            args.putString(ARG_MODE, Mode.FIND_USAGES.name)
            args.putString(ARG_CUSTOM_TITLE, title)
            args.putString(ARG_INITIAL_QUERY, query)
            arguments = args
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        arguments?.let { args ->
            val modeName = args.getString(ARG_MODE)
            if (modeName == Mode.FIND_USAGES.name) {
                currentMode = Mode.FIND_USAGES
            } else if (modeName == Mode.FIND_IN_FILES.name) {
                currentMode = Mode.FIND_IN_FILES
            }
            if (projectRoot == null) {
                args.getString(ARG_PROJECT_ROOT_PATH)?.takeIf { it.isNotEmpty() }?.let {
                    projectRoot = File(it)
                }
            }
            if (customTitle == null) {
                customTitle = args.getString(ARG_CUSTOM_TITLE)
            }
            if (queryWord == null) {
                queryWord = args.getString(ARG_INITIAL_QUERY)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val bottomSheetDialog = dialog as? BottomSheetDialog ?: return
        val bottomSheet = bottomSheetDialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
        bottomSheet?.setBackgroundColor(Color.TRANSPARENT)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        if (currentMode == Mode.FIND_USAGES) {
            loadUsages()
        }

        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VCodeTheme {
                    ProjectSearchSheetContent(
                        mode = currentMode,
                        projectRoot = projectRoot,
                        customTitle = customTitle,
                        initialQuery = queryWord.orEmpty(),
                        isSearching = isSearchingState.value,
                        hasSearched = hasSearchedState.value,
                        fileGroups = resultsState.value,
                        onSearchParamsChanged = { q, caseSensitive, wholeWord, regex ->
                            performSearch(q, caseSensitive, wholeWord, regex)
                        },
                        onRequestReplaceAll = { q, replaceText, caseSensitive, wholeWord, regex ->
                            confirmReplaceAll(q, replaceText, caseSensitive, wholeWord, regex)
                        },
                        onMatchClick = { match ->
                            emitResult(match)
                            listener?.onSearchResultSelected(match.file, match.line, match.column)
                            dismiss()
                        }
                    )
                }
            }
        }
    }

    private fun emitResult(match: ProjectSearchResult) {
        if (!isAdded) return
        val result = Bundle().apply {
            putString(RESULT_FILE_PATH, match.file.absolutePath)
            putInt(RESULT_LINE, match.line)
            putInt(RESULT_COLUMN, match.column)
        }
        parentFragmentManager.setFragmentResult(REQUEST_KEY, result)
    }

    private fun performSearch(
        query: String,
        isCaseSensitive: Boolean,
        isWholeWord: Boolean,
        isRegex: Boolean
    ) {
        val root = projectRoot
        val seq = searchSeq.incrementAndGet()
        if (query.trim().isEmpty() || root == null) {
            isSearchingState.value = false
            hasSearchedState.value = false
            resultsState.value = emptyList()
            return
        }

        isSearchingState.value = true
        ExecutorProvider.getInstance().runOnCpu {
            if (searchSeq.get() != seq) return@runOnCpu
            val allResults = ArrayList<FileGroup>()
            if (!isRegex && SearchEngine.isSymbolQuery(query)) {
                val candidatePaths = WorkspaceIndex.getInstance().invertedIndex.findCandidateFiles(query)
                if (candidatePaths.isNotEmpty()) {
                    for (path in candidatePaths) {
                        if (searchSeq.get() != seq) return@runOnCpu
                        val candidate = File(path)
                        if (candidate.exists() && candidate.isFile) {
                            searchSingleFile(candidate, query, isCaseSensitive, isRegex, isWholeWord, allResults)
                            if (allResults.size > 100) break
                        }
                    }
                }
            }
            if (allResults.isEmpty()) {
                searchInDirectory(root, query, isCaseSensitive, isRegex, isWholeWord, allResults, seq)
            }

            ExecutorProvider.getInstance().runOnMain {
                if (!isAdded || searchSeq.get() != seq) return@runOnMain
                isSearchingState.value = false
                hasSearchedState.value = true
                resultsState.value = allResults
            }
        }
    }

    private fun confirmReplaceAll(
        query: String,
        replaceText: String,
        isCaseSensitive: Boolean,
        isWholeWord: Boolean,
        isRegex: Boolean
    ) {
        val currentGroups = resultsState.value
        if (currentGroups.isEmpty() || query.trim().isEmpty()) return

        val config = ConfirmDialogConfig(
            requestKey = "replace_all_confirm",
            title = getString(EditorUiR.string.vcode_replace_all_btn),
            message = getString(R.string.vcode_confirm_replace_all_desc, currentGroups.size),
            positiveLabel = getString(EditorUiR.string.vcode_replace_all_btn),
            negativeLabel = getString(EditorUiR.string.vcode_action_cancel),
            isDestructive = false,
            iconRes = EditorUiR.drawable.ic_triangle_exclamation
        )
        UnifiedConfirmDialog.newInstance(config)
            .setOnConfirmListener {
                performReplaceAll(currentGroups, query, replaceText, isCaseSensitive, isWholeWord, isRegex)
            }
            .show(childFragmentManager, "UnifiedConfirmDialog")
    }

    private fun performReplaceAll(
        groups: List<FileGroup>,
        query: String,
        replaceText: String,
        isCaseSensitive: Boolean,
        isWholeWord: Boolean,
        isRegex: Boolean
    ) {
        if (groups.isEmpty() || query.isEmpty()) return
        isSearchingState.value = true
        ExecutorProvider.getInstance().runOnCpu {
            var updatedCount = 0
            for (group in groups) {
                try {
                    val path = group.file.toPath()
                    val content = String(Files.readAllBytes(path), StandardCharsets.UTF_8)
                    val newContent = searchEngine.replaceAll(query, content, replaceText, isCaseSensitive, isRegex, isWholeWord)
                    if (content != newContent) {
                        Files.write(path, newContent.toByteArray(StandardCharsets.UTF_8))
                        updatedCount++
                        val absPath = group.file.absolutePath
                        val docStore = DocumentStore.getInstance()
                        if (docStore.isDocumentOpen(absPath)) {
                            docStore.notifyExternalReload(
                                absPath,
                                newContent,
                                docStore.getDocumentVersion(absPath) + 1L
                            )
                        }
                    }
                } catch (_: Exception) {
                }
            }

            ExecutorProvider.getInstance().runOnMain {
                if (!isAdded) return@runOnMain
                isSearchingState.value = false
                Toast.makeText(
                    requireContext(),
                    getString(R.string.vcode_replaced_in_files, updatedCount),
                    Toast.LENGTH_SHORT
                ).show()
                performSearch(query, isCaseSensitive, isWholeWord, isRegex)
            }
        }
    }

    private fun loadUsages() {
        val locs = locations
        if (locs.isNullOrEmpty()) {
            isSearchingState.value = false
            hasSearchedState.value = true
            resultsState.value = emptyList()
            return
        }

        isSearchingState.value = true
        val locCopy = ArrayList(locs)
        val targetQuery = queryWord.orEmpty()

        ExecutorProvider.getInstance().runOnCpu {
            val groups = buildUsagesGroups(locCopy, targetQuery)
            ExecutorProvider.getInstance().runOnMain {
                if (!isAdded) return@runOnMain
                isSearchingState.value = false
                hasSearchedState.value = true
                resultsState.value = groups
            }
        }
    }

    private fun buildUsagesGroups(locList: List<LspLocation>, query: String): List<FileGroup> {
        val byFile = LinkedHashMap<String, MutableList<LspLocation>>()
        for (loc in locList) {
            val rawUri = loc.uri ?: continue
            val path = if (rawUri.startsWith("file://")) {
                try {
                    URI(rawUri).path
                } catch (_: Exception) {
                    rawUri.substring(7)
                }
            } else {
                rawUri
            }
            byFile.getOrPut(path) { ArrayList() }.add(loc)
        }

        val groups = ArrayList<FileGroup>()
        var effectiveQuery = query

        for ((path, locs) in byFile) {
            val file = File(path)
            if (!file.exists()) continue

            val lines = getFileLines(file)
            if (lines.isEmpty()) continue

            if (effectiveQuery.isEmpty() && locs.isNotEmpty()) {
                val firstLoc = locs[0]
                val startPos = firstLoc.range?.start
                if (startPos != null && startPos.line in lines.indices) {
                    val sampleLine = lines[startPos.line]
                    val sc = startPos.character
                    val ec = firstLoc.range?.end?.character?.takeIf { it > sc } ?: sc
                    if (sc in 0 until sampleLine.length) {
                        effectiveQuery = sampleLine.substring(sc, minOf(ec, sampleLine.length))
                    }
                }
            }

            val matches = ArrayList<ProjectSearchResult>()
            for (loc in locs) {
                val line0 = loc.range?.start?.line ?: 0
                val lineNum = line0 + 1
                val rawLine = if (line0 in lines.indices) lines[line0] else ""
                val colStart = loc.range?.start?.character ?: -1
                val colEnd = loc.range?.end?.character ?: -1
                matches.add(createMatchSnippet(file, lineNum, rawLine, colStart, colEnd, effectiveQuery))
            }

            if (matches.isNotEmpty()) {
                groups.add(FileGroup(file, matches))
            }
        }
        return groups
    }

    private fun getFileLines(file: File): List<String> {
        val doc = WorkspaceIndex.getInstance().getDocument(file.absolutePath)
        if (doc != null) {
            return doc.text.split(Regex("\r?\n"))
        }
        if (file.length() > 5 * 1024 * 1024) return emptyList()
        val lines = ArrayList<String>()
        try {
            BufferedReader(InputStreamReader(FileInputStream(file), StandardCharsets.UTF_8)).use { br ->
                var line: String? = br.readLine()
                while (line != null) {
                    lines.add(line)
                    line = br.readLine()
                }
            }
        } catch (_: Exception) {
        }
        return lines
    }

    private fun searchInDirectory(
        dir: File,
        query: String,
        isCaseSensitive: Boolean,
        isRegex: Boolean,
        isWholeWord: Boolean,
        outResults: MutableList<FileGroup>,
        seq: Long
    ) {
        if (searchSeq.get() != seq) return
        val files = dir.listFiles() ?: return

        for (f in files) {
            if (searchSeq.get() != seq) return
            val name = f.name.lowercase()
            if (EXCLUDED_DIRS.contains(name)) continue

            if (f.isDirectory) {
                searchInDirectory(f, query, isCaseSensitive, isRegex, isWholeWord, outResults, seq)
            } else {
                if (name == "snippets.json" || hasBinaryExtension(name)) continue
                searchSingleFile(f, query, isCaseSensitive, isRegex, isWholeWord, outResults)
                if (outResults.size > 100) return
            }
        }
    }

    private fun searchSingleFile(
        f: File,
        query: String,
        isCaseSensitive: Boolean,
        isRegex: Boolean,
        isWholeWord: Boolean,
        outResults: MutableList<FileGroup>
    ) {
        try {
            if (f.length() > 1024 * 500) return
            val content = DefaultVirtualFileSystem.getInstance().readText(VirtualFile.fromFile(f)).toString()
            val results = searchEngine.find(query, content, isCaseSensitive, isRegex, isWholeWord)
            if (results.isNotEmpty()) {
                val matches = results.map { r ->
                    val start = maxOf(0, r.absoluteStart - 30)
                    val end = minOf(content.length, r.absoluteEnd + 30)
                    val snippet = content.substring(start, end).replace('\n', ' ')
                    val matchStart = r.absoluteStart - start
                    val matchEnd = r.absoluteEnd - start
                    ProjectSearchResult(f, r.lineNumber, r.columnStart, snippet, matchStart, matchEnd)
                }
                outResults.add(FileGroup(f, matches))
            }
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val ARG_MODE = "arg_mode"
        private const val ARG_PROJECT_ROOT_PATH = "arg_project_root_path"
        private const val ARG_CUSTOM_TITLE = "arg_custom_title"
        private const val ARG_INITIAL_QUERY = "arg_initial_query"

        const val REQUEST_KEY = "project_search_request"
        const val RESULT_FILE_PATH = "result_file_path"
        const val RESULT_LINE = "result_line"
        const val RESULT_COLUMN = "result_column"

        private val EXCLUDED_DIRS = setOf(".git", "node_modules", ".idea", "build", ".vcode")
        private val BINARY_EXTENSIONS = setOf(
            ".png", ".jpg", ".jpeg", ".gif", ".webp", ".bmp", ".ico",
            ".ttf", ".woff", ".woff2", ".eot", ".pdf", ".mp3", ".mp4",
            ".wav", ".ogg", ".zip", ".tar", ".gz", ".apk", ".jar", ".class", ".dex"
        )

        private fun hasBinaryExtension(lowerName: String): Boolean {
            return BINARY_EXTENSIONS.any { lowerName.endsWith(it) }
        }

        @JvmStatic
        fun createMatchSnippet(
            file: File,
            lineNum: Int,
            rawLine: String?,
            colStartArg: Int,
            colEndArg: Int,
            query: String?
        ): ProjectSearchResult {
            val line = rawLine?.replace('\r', ' ')?.replace('\n', ' ') ?: ""
            var colStart = colStartArg
            var colEnd = colEndArg

            if (colStart < 0 || colEnd <= colStart || colStart >= line.length) {
                if (!query.isNullOrEmpty()) {
                    var idx = line.indexOf(query)
                    if (idx < 0) {
                        idx = line.lowercase().indexOf(query.lowercase())
                    }
                    if (idx >= 0) {
                        colStart = idx
                        colEnd = idx + query.length
                    }
                }
            }

            if (colEnd < colStart) {
                colEnd = colStart
            }

            var indent = 0
            while (indent < line.length && (line[indent] == ' ' || line[indent] == '\t')) {
                indent++
            }

            val snippet: String
            val matchStart: Int
            var matchEnd: Int

            val trimmedLen = line.length - indent
            if (trimmedLen <= 120) {
                snippet = line.substring(indent)
                matchStart = maxOf(0, colStart - indent)
                matchEnd = minOf(snippet.length, maxOf(matchStart, colEnd - indent))
            } else {
                val winStart = maxOf(indent, colStart - 25)
                val winEnd = minOf(line.length, maxOf(colEnd + 35, winStart + 80))
                val prefix = if (winStart > indent) "..." else ""
                val suffix = if (winEnd < line.length) "..." else ""
                snippet = prefix + line.substring(winStart, winEnd) + suffix
                matchStart = prefix.length + maxOf(0, colStart - winStart)
                matchEnd = matchStart + maxOf(0, colEnd - colStart)
                matchEnd = minOf(snippet.length, matchEnd)
            }

            val column = if (colStart >= 0) colStart + 1 else 1
            return ProjectSearchResult(file, lineNum, column, snippet, matchStart, matchEnd)
        }
    }
}

@Composable
private fun ProjectSearchSheetContent(
    mode: ProjectSearchBottomSheet.Mode,
    projectRoot: File?,
    customTitle: String?,
    initialQuery: String,
    isSearching: Boolean,
    hasSearched: Boolean,
    fileGroups: List<ProjectSearchBottomSheet.FileGroup>,
    onSearchParamsChanged: (query: String, caseSensitive: Boolean, wholeWord: Boolean, regex: Boolean) -> Unit,
    onRequestReplaceAll: (query: String, replaceText: String, caseSensitive: Boolean, wholeWord: Boolean, regex: Boolean) -> Unit,
    onMatchClick: (ProjectSearchBottomSheet.ProjectSearchResult) -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val keyboardController = LocalSoftwareKeyboardController.current

    var query by rememberSaveable { mutableStateOf(initialQuery) }
    var replaceQuery by rememberSaveable { mutableStateOf("") }
    var showReplace by rememberSaveable { mutableStateOf(false) }
    var matchCase by rememberSaveable { mutableStateOf(false) }
    var wholeWord by rememberSaveable { mutableStateOf(false) }
    var useRegex by rememberSaveable { mutableStateOf(false) }
    var collapsedPaths by rememberSaveable { mutableStateOf(emptyList<String>()) }

    val searchFocusRequester = remember { FocusRequester() }

    if (mode == ProjectSearchBottomSheet.Mode.FIND_IN_FILES) {
        LaunchedEffect(Unit) {
            delay(80)
            searchFocusRequester.requestFocus()
            keyboardController?.show()
        }

        LaunchedEffect(query, matchCase, wholeWord, useRegex) {
            delay(300)
            onSearchParamsChanged(query, matchCase, wholeWord, useRegex)
        }
    }

    val totalMatches = remember(fileGroups) { fileGroups.sumOf { it.matches.size } }
    val collapsedSet = collapsedPaths.toSet()

    val headerTitle = if (mode == ProjectSearchBottomSheet.Mode.FIND_USAGES) {
        customTitle?.takeIf { it.isNotBlank() } ?: stringResource(EditorUiR.string.vcode_find_usages)
    } else {
        stringResource(R.string.vcode_find_in_files)
    }

    val nestedScrollInterop = rememberNestedScrollInteropConnection()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .nestedScroll(nestedScrollInterop)
            .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
            .background(colors.bgSurface)
            .padding(horizontal = 20.dp)
            .padding(bottom = 20.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 22.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 36.dp, height = 4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(colors.outlineVariant)
                )
            }

            Text(
                text = headerTitle,
                style = typography.dialogTitle,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (mode == ProjectSearchBottomSheet.Mode.FIND_IN_FILES) {
            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.bgCard)
                        .border(1.dp, colors.divider, RoundedCornerShape(8.dp))
                        .clickable(role = Role.Button) { showReplace = !showReplace },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(id = EditorUiR.drawable.ic_chevron_right),
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier
                            .size(14.dp)
                            .rotate(if (showReplace) 90f else 0f)
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                VCodeTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = stringResource(R.string.vcode_search_across_project),
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .focusRequester(searchFocusRequester),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(
                        onSearch = { onSearchParamsChanged(query, matchCase, wholeWord, useRegex) }
                    ),
                    trailingContent = if (query.isNotEmpty()) {
                        {
                            Box(
                                modifier = Modifier
                                    .size(22.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable(role = Role.Button) { query = "" },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    painter = painterResource(id = EditorUiR.drawable.ic_xmark),
                                    contentDescription = stringResource(R.string.vcode_clear_input),
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                    } else {
                        null
                    }
                )
            }

            AnimatedVisibility(visible = showReplace) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    VCodeTextField(
                        value = replaceQuery,
                        onValueChange = { replaceQuery = it },
                        placeholder = stringResource(EditorUiR.string.vcode_replace_with_hint),
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                if (fileGroups.isNotEmpty() && query.trim().isNotEmpty()) {
                                    onRequestReplaceAll(query, replaceQuery, matchCase, wholeWord, useRegex)
                                }
                            }
                        )
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    VCodePrimaryButton(
                        text = stringResource(EditorUiR.string.vcode_replace_all_btn),
                        onClick = { onRequestReplaceAll(query, replaceQuery, matchCase, wholeWord, useRegex) },
                        enabled = fileGroups.isNotEmpty() && query.trim().isNotEmpty(),
                        useTextButtonTypography = true
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SearchOptionChip(
                    label = stringResource(EditorUiR.string.vcode_find_case),
                    selected = matchCase,
                    onClick = { matchCase = !matchCase }
                )
                SearchOptionChip(
                    label = stringResource(EditorUiR.string.vcode_find_word),
                    selected = wholeWord,
                    onClick = { wholeWord = !wholeWord }
                )
                SearchOptionChip(
                    label = stringResource(EditorUiR.string.vcode_find_regex),
                    selected = useRegex,
                    onClick = { useRegex = !useRegex }
                )
            }
        }

        if (isSearching) {
            Spacer(modifier = Modifier.height(10.dp))
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = colors.accentPrimary,
                trackColor = colors.divider
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (fileGroups.isEmpty()) {
            val emptyTitle = when {
                mode == ProjectSearchBottomSheet.Mode.FIND_USAGES && hasSearched ->
                    stringResource(EditorUiR.string.vcode_no_usages_found)
                mode == ProjectSearchBottomSheet.Mode.FIND_IN_FILES && query.trim().isNotEmpty() && hasSearched && !isSearching ->
                    stringResource(EditorUiR.string.vcode_no_usages_found)
                else -> stringResource(R.string.vcode_search_across_project)
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(220.dp),
                contentAlignment = Alignment.Center
            ) {
                VCodeEmptyState(
                    iconRes = EditorUiR.drawable.ic_magnifying_glass,
                    title = emptyTitle
                )
            }
        } else {
            val rootPath = projectRoot?.absolutePath.orEmpty()
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 220.dp, max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(fileGroups, key = { it.file.absolutePath }) { group ->
                    val absPath = group.file.absolutePath
                    val isExpanded = !collapsedSet.contains(absPath)
                    val displayPath = if (rootPath.isNotEmpty() && absPath.startsWith(rootPath)) {
                        absPath.removePrefix(rootPath).trimStart(File.separatorChar, '/').ifEmpty { group.file.name }
                    } else {
                        group.file.name
                    }

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.bgCard,
                        border = BorderStroke(1.dp, colors.divider),
                        shadowElevation = 0.dp,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 44.dp)
                                    .clickable(role = Role.Button) {
                                        collapsedPaths = if (isExpanded) {
                                            collapsedPaths + absPath
                                        } else {
                                            collapsedPaths - absPath
                                        }
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    painter = painterResource(
                                        id = if (isExpanded) {
                                            EditorUiR.drawable.ic_chevron_down
                                        } else {
                                            EditorUiR.drawable.ic_chevron_right
                                        }
                                    ),
                                    contentDescription = null,
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                val ext = PlatformFileOps.getExtension(group.file.name.lowercase(Locale.ROOT))
                                val fileType = FileType.fromExtension(ext)
                                val iconRes = ViewIconHelper.getIconResId(fileType)
                                val colorRes = ViewIconHelper.getColorResId(fileType)
                                val iconTint = if (colorRes != 0) colorResource(colorRes) else colors.textSecondary
                                Icon(
                                    painter = painterResource(id = iconRes),
                                    contentDescription = null,
                                    tint = iconTint,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = displayPath,
                                    style = typography.rowTitle,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(colors.bgElevated)
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = group.matches.size.toString(),
                                        style = typography.codeBadge,
                                        color = colors.textSecondary
                                    )
                                }
                            }

                            if (isExpanded) {
                                group.matches.forEach { match ->
                                    val lineLabel = if (match.column > 0) "${match.line}:${match.column}" else "${match.line}"
                                    val highlightedSnippet = remember(match.snippet, match.matchStart, match.matchEnd, colors.primaryContainer, colors.onPrimaryContainer) {
                                        buildAnnotatedString {
                                            append(match.snippet)
                                            val start = match.matchStart.coerceIn(0, match.snippet.length)
                                            val end = match.matchEnd.coerceIn(start, match.snippet.length)
                                            if (end > start) {
                                                addStyle(
                                                    SpanStyle(
                                                        background = colors.primaryContainer,
                                                        color = colors.onPrimaryContainer
                                                    ),
                                                    start,
                                                    end
                                                )
                                            }
                                        }
                                    }

                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable(role = Role.Button) { onMatchClick(match) }
                                            .padding(start = 34.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = lineLabel,
                                            style = typography.codeSmall,
                                            color = colors.textHint
                                        )
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Text(
                                            text = highlightedSnippet,
                                            style = typography.codeSmall,
                                            color = colors.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchOptionChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    Box(
        modifier = Modifier
            .height(32.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) colors.primaryContainer else colors.bgCard)
            .border(1.dp, if (selected) colors.accentPrimary else colors.divider, RoundedCornerShape(8.dp))
            .clickable(role = Role.Checkbox, onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = typography.codeSmall,
            color = if (selected) colors.accentPrimary else colors.textSecondary
        )
    }
}
