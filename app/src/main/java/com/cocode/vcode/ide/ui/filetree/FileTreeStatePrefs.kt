package com.cocode.vcode.ide.ui.filetree

import android.content.Context
import android.content.SharedPreferences
import com.cocode.vcode.ide.data.filetree.FileTreeOptions
import com.cocode.vcode.ide.data.filetree.FileTreeSortMode
import java.io.File

/**
 * Persists explorer display preferences and per-project expanded directory paths.
 * Stored paths are relative to the project root and capped to keep preferences compact.
 */
class FileTreeStatePrefs(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var sortMode: FileTreeSortMode
        get() {
            val raw = prefs.getString(KEY_SORT_MODE, FileTreeSortMode.NAME_ASC.name)
            return runCatching { FileTreeSortMode.valueOf(raw ?: "") }
                .getOrDefault(FileTreeSortMode.NAME_ASC)
        }
        set(value) {
            prefs.edit().putString(KEY_SORT_MODE, value.name).apply()
        }

    var compactFolders: Boolean
        get() = prefs.getBoolean(KEY_COMPACT_FOLDERS, true)
        set(value) {
            prefs.edit().putBoolean(KEY_COMPACT_FOLDERS, value).apply()
        }

    var showHiddenFiles: Boolean
        get() = prefs.getBoolean(KEY_SHOW_HIDDEN_FILES, true)
        set(value) {
            prefs.edit().putBoolean(KEY_SHOW_HIDDEN_FILES, value).apply()
        }

    var isOpenEditorsExpanded: Boolean
        get() = prefs.getBoolean(KEY_OPEN_EDITORS_EXPANDED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_OPEN_EDITORS_EXPANDED, value).apply()
        }

    var isTabletPanePinned: Boolean
        get() = prefs.getBoolean(KEY_TABLET_PANE_PINNED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_TABLET_PANE_PINNED, value).apply()
        }

    fun loadOptions(): FileTreeOptions = FileTreeOptions(
        sortMode,
        true,
        showHiddenFiles,
        compactFolders,
        FileTreeOptions.DEFAULT_MAX_CHILDREN_PER_DIR
    )

    fun getExpandedPaths(projectRoot: File): Set<String> {
        val key = expandedKey(projectRoot.absolutePath)
        val rawSet = prefs.getStringSet(key, emptySet()) ?: emptySet()
        if (rawSet.isEmpty()) return emptySet()
        return rawSet.asSequence()
            .filter { it.isNotBlank() }
            .map { File(projectRoot, it).absolutePath }
            .toSet()
    }

    fun saveExpandedPaths(projectRoot: File, absolutePaths: Set<String>) {
        val rootPath = projectRoot.absolutePath.replace('\\', '/').trimEnd('/')
        val rootPrefix = "$rootPath/"
        val relative = absolutePaths.asSequence()
            .map { it.replace('\\', '/').trimEnd('/') }
            .filter { it.startsWith(rootPrefix) }
            .map { it.removePrefix(rootPrefix) }
            .filter { it.isNotBlank() }
            .take(MAX_EXPANDED_PATHS_PER_PROJECT)
            .toSet()
        prefs.edit().putStringSet(expandedKey(projectRoot.absolutePath), relative).apply()
    }

    private fun expandedKey(projectPath: String): String {
        val normalized = projectPath.replace('\\', '/').trimEnd('/')
        return "$KEY_EXPANDED_PREFIX${normalized.hashCode()}"
    }

    companion object {
        private const val PREFS_NAME = "vcode_file_tree_prefs"
        private const val KEY_SORT_MODE = "sort_mode"
        private const val KEY_COMPACT_FOLDERS = "compact_folders"
        private const val KEY_SHOW_HIDDEN_FILES = "show_hidden_files"
        private const val KEY_OPEN_EDITORS_EXPANDED = "open_editors_expanded"
        private const val KEY_TABLET_PANE_PINNED = "tablet_pane_pinned"
        private const val KEY_EXPANDED_PREFIX = "expanded_paths_"
        private const val MAX_EXPANDED_PATHS_PER_PROJECT = 200
    }
}
