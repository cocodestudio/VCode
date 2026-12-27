package com.cocode.vcode.ide.ui.sheets.common

import android.content.Context
import androidx.fragment.app.FragmentManager
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.core.template.FileTemplateManager
import com.cocode.vcode.ide.data.repository.ProjectRepository
import com.cocode.vcode.ide.utils.FileUtils
import com.cocode.vcode.ide.utils.TagExtractor
import java.io.File

/**
 * Shared factory helpers for common [UnifiedInputBottomSheet] flows so Java and Kotlin
 * callers do not duplicate field specs, template evaluation, or breadcrumb building.
 */
object UnifiedInputPresets {

    enum class RenameType {
        PROJECT,
        FILE,
        FOLDER,
        BRANCH,
        SYMBOL
    }

    fun interface RenameCallback {
        fun onRename(newName: String)
    }

    fun interface ExtractTagsCallback {
        fun onExtract(targetFilename: String, type: TagExtractor.Type)
    }

    fun interface NewFileCallback {
        fun onCreateFile(fileName: String, initialContent: String)
    }

    fun interface NewFolderCallback {
        fun onCreateFolder(folderName: String)
    }

    fun interface NewFolderAtCallback {
        fun onCreateFolder(targetDir: File, folderName: String)
    }

    fun interface GoToLineCallback {
        fun onGoToLine(line: Int)
    }

    fun interface StashMessageCallback {
        fun onStash(message: String)
    }

    fun interface GitAuthorCallback {
        fun onSaveAuthor(name: String, email: String)
    }

    @JvmStatic
    fun showRename(
        manager: FragmentManager,
        context: Context,
        type: RenameType,
        currentName: String?,
        callback: RenameCallback
    ) {
        val (titleRes, labelRes, hintRes) = when (type) {
            RenameType.PROJECT -> Triple(R.string.vcode_rename_project, R.string.project_name, R.string.e_g_my_awesome_project)
            RenameType.FILE -> Triple(R.string.vcode_rename_file, R.string.file_name, R.string.e_g_index_file)
            RenameType.FOLDER -> Triple(R.string.vcode_rename_folder, R.string.folder_name, R.string.e_g_assets)
            RenameType.BRANCH -> Triple(R.string.vcode_rename_branch, R.string.vcode_branch_name, R.string.e_g_feature_branch)
            RenameType.SYMBOL -> Triple(R.string.vcode_rename_symbol, R.string.symbol_name, R.string.e_g_symbol)
        }
        val selectionMode = if (type == RenameType.FILE) SelectionMode.STEM_BEFORE_DOT else SelectionMode.SELECT_ALL
        val validator = if (type == RenameType.FILE || type == RenameType.FOLDER) {
            ValidationRule.fileName(R.string.vcode_name_required, R.string.vcode_invalid_file_name)
        } else {
            ValidationRule.nonEmpty(R.string.vcode_name_required)
        }
        val config = InputSheetConfig(
            requestKey = "unified_rename",
            title = context.getString(titleRes),
            fields = listOf(
                InputFieldSpec(
                    key = KEY_VALUE,
                    label = context.getString(labelRes),
                    hint = context.getString(hintRes),
                    initialValue = currentName.orEmpty(),
                    selectionMode = selectionMode,
                    validator = validator
                )
            ),
            positiveLabel = context.getString(EditorUiR.string.vcode_action_rename),
            dismissIfUnchanged = true
        )
        UnifiedInputBottomSheet.newInstance(config)
            .setOnSubmitListener { values ->
                val newName = values[KEY_VALUE].orEmpty()
                if (newName.isNotEmpty()) {
                    callback.onRename(newName)
                }
            }
            .show(manager, "UnifiedRenameBottomSheet")
    }

    @JvmStatic
    fun showExtractTags(
        manager: FragmentManager,
        context: Context,
        type: TagExtractor.Type,
        callback: ExtractTagsCallback
    ) {
        val isStyle = type == TagExtractor.Type.STYLE
        val config = InputSheetConfig(
            requestKey = "unified_extract_tags",
            title = context.getString(
                if (isStyle) R.string.vcode_extract_inline_styles else R.string.vcode_extract_inline_scripts
            ),
            fields = listOf(
                InputFieldSpec(
                    key = KEY_VALUE,
                    label = context.getString(R.string.vcode_target_file_name),
                    hint = context.getString(
                        if (isStyle) R.string.vcode_hint_extract_styles else R.string.vcode_hint_extract_scripts
                    ),
                    initialValue = if (isStyle) "styles.css" else "script.js",
                    selectionMode = SelectionMode.SELECT_ALL,
                    validator = ValidationRule.nonEmpty(R.string.vcode_file_name_is_required)
                )
            ),
            positiveLabel = context.getString(R.string.vcode_action_extract)
        )
        UnifiedInputBottomSheet.newInstance(config)
            .setOnSubmitListener { values ->
                val filename = values[KEY_VALUE].orEmpty()
                if (filename.isNotEmpty()) {
                    callback.onExtract(filename, type)
                }
            }
            .show(manager, "UnifiedExtractTagsBottomSheet")
    }

    @JvmStatic
    fun showNewFile(
        manager: FragmentManager,
        context: Context,
        parentDir: File?,
        projectName: String?,
        callback: NewFileCallback
    ) {
        val appContext = context.applicationContext
        val config = InputSheetConfig(
            requestKey = "unified_new_file",
            title = context.getString(R.string.vcode_create_new_file),
            subtitle = context.getString(R.string.vcode_choose_name_extension),
            fields = listOf(
                InputFieldSpec(
                    key = KEY_VALUE,
                    label = context.getString(R.string.file_name),
                    hint = context.getString(R.string.e_g_index_file),
                    validator = ValidationRule.relativePath(
                        R.string.vcode_file_name_cannot_be_empty,
                        R.string.vcode_invalid_relative_path
                    )
                )
            ),
            positiveLabel = context.getString(R.string.vcode_action_create_file)
        )
        UnifiedInputBottomSheet.newInstance(config)
            .setOnSubmitListener { values ->
                val name = values[KEY_VALUE].orEmpty()
                if (name.isEmpty()) return@setOnSubmitListener
                val ext = FileTemplateManager.getExtension(name)
                val template = FileTemplateManager.getInstance(appContext).getTemplateForExtension(ext)
                val initialContent = if (template != null) {
                    val resolvedProject = resolveProjectName(parentDir, projectName)
                    FileTemplateManager.evaluateTemplate(template.content, name, resolvedProject)
                } else {
                    ""
                }
                callback.onCreateFile(name, initialContent)
            }
            .show(manager, "UnifiedNewFileBottomSheet")
    }

    @JvmStatic
    fun showNewFolder(
        manager: FragmentManager,
        context: Context,
        projectRoot: File?,
        projectName: String?,
        parentDir: File,
        callback: NewFolderCallback
    ) {
        showNewFolder(manager, context, projectRoot, projectName, parentDir) { _, folderName ->
            callback.onCreateFolder(folderName)
        }
    }

    @JvmStatic
    fun showNewFolder(
        manager: FragmentManager,
        context: Context,
        projectRoot: File?,
        projectName: String?,
        parentDir: File,
        callback: NewFolderAtCallback
    ) {
        val relativePath = if (projectRoot != null) FileUtils.getRelativePath(projectRoot, parentDir) else ""
        val dirChain = ArrayList<File>()
        val segments = ArrayList<String>()
        val rootLabel = projectName?.takeIf { it.isNotBlank() } ?: projectRoot?.name.orEmpty()
        if (projectRoot != null && rootLabel.isNotEmpty()) {
            dirChain.add(projectRoot)
            segments.add(rootLabel)
        }
        var current = projectRoot
        relativePath.split('/', '\\')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { seg ->
                if (current != null) {
                    current = File(current, seg)
                    dirChain.add(current!!)
                }
                segments.add(seg)
            }

        val config = InputSheetConfig(
            requestKey = "unified_new_folder",
            title = context.getString(R.string.vcode_create_folder),
            fields = listOf(
                InputFieldSpec(
                    key = KEY_VALUE,
                    label = context.getString(R.string.folder_name),
                    hint = context.getString(R.string.e_g_assets),
                    validator = ValidationRule.relativePath(
                        R.string.vcode_folder_name_required,
                        R.string.vcode_invalid_relative_path
                    )
                )
            ),
            positiveLabel = context.getString(R.string.vcode_create_folder),
            breadcrumbSegments = segments.ifEmpty { null },
            allowBackwardBreadcrumbTrim = dirChain.size > 1
        )
        UnifiedInputBottomSheet.newInstance(config)
            .setOnSubmitWithDepthListener { activeCount, values ->
                val folderName = values[KEY_VALUE].orEmpty()
                if (folderName.isNotEmpty()) {
                    val targetDir = if (dirChain.isNotEmpty() && activeCount in 1..dirChain.size) {
                        dirChain[activeCount - 1]
                    } else {
                        parentDir
                    }
                    callback.onCreateFolder(targetDir, folderName)
                }
            }
            .show(manager, "UnifiedNewFolderBottomSheet")
    }

    @JvmStatic
    fun showGoToLine(
        manager: FragmentManager,
        context: Context,
        maxLines: Int,
        callback: GoToLineCallback
    ) {
        val safeMax = maxOf(1, maxLines)
        val config = InputSheetConfig(
            requestKey = "unified_go_to_line",
            title = context.getString(R.string.vcode_go_to_line),
            fields = listOf(
                InputFieldSpec(
                    key = KEY_VALUE,
                    label = context.getString(R.string.vcode_line_number),
                    helperText = context.getString(R.string.vcode_line_range_helper, 1, safeMax),
                    inputType = InputKind.NUMBER,
                    validator = ValidationRule.intRange(
                        min = 1,
                        max = safeMax,
                        emptyErrorResId = R.string.vcode_enter_line_number,
                        rangeErrorResId = R.string.vcode_line_out_of_range,
                        formatErrorResId = R.string.vcode_invalid_number_format
                    )
                )
            ),
            positiveLabel = context.getString(R.string.vcode_btn_go)
        )
        UnifiedInputBottomSheet.newInstance(config)
            .setOnSubmitListener { values ->
                val line = values[KEY_VALUE]?.toIntOrNull() ?: return@setOnSubmitListener
                callback.onGoToLine(line)
            }
            .show(manager, "UnifiedGoToLineBottomSheet")
    }

    @JvmStatic
    fun showStashMessage(
        manager: FragmentManager,
        context: Context,
        callback: StashMessageCallback
    ) {
        val config = InputSheetConfig(
            requestKey = "unified_stash_message",
            title = context.getString(R.string.vcode_stash_changes),
            subtitle = context.getString(R.string.vcode_stash_subtitle),
            fields = listOf(
                InputFieldSpec(
                    key = KEY_VALUE,
                    label = context.getString(R.string.vcode_stash_changes),
                    hint = context.getString(R.string.vcode_stash_description_hint),
                    validator = ValidationRule.none()
                )
            ),
            positiveLabel = context.getString(R.string.vcode_action_stash)
        )
        UnifiedInputBottomSheet.newInstance(config)
            .setOnSubmitListener { values ->
                callback.onStash(values[KEY_VALUE].orEmpty())
            }
            .show(manager, "UnifiedStashMessageBottomSheet")
    }

    @JvmStatic
    @JvmOverloads
    fun showGitAuthorInfo(
        manager: FragmentManager,
        context: Context,
        initialName: String?,
        initialEmail: String?,
        positiveButtonText: String? = null,
        callback: GitAuthorCallback
    ) {
        val safeName = initialName.orEmpty()
        val safeEmail = initialEmail.orEmpty()
        val hasExisting = safeName.isNotEmpty() || safeEmail.isNotEmpty()

        val config = InputSheetConfig(
            requestKey = "unified_git_author_info",
            title = context.getString(R.string.vcode_git_author_info),
            subtitle = context.getString(R.string.vcode_required_for_commits_to_manage_history),
            fields = listOf(
                InputFieldSpec(
                    key = KEY_AUTHOR_NAME,
                    label = context.getString(R.string.vcode_git_author_name_label),
                    initialValue = safeName,
                    validator = ValidationRule.nonEmpty(R.string.vcode_name_required)
                ),
                InputFieldSpec(
                    key = KEY_AUTHOR_EMAIL,
                    label = context.getString(R.string.vcode_git_author_email_label),
                    initialValue = safeEmail,
                    inputType = InputKind.EMAIL,
                    validator = ValidationRule.emailNonEmpty(R.string.vcode_author_email_required)
                )
            ),
            positiveLabel = positiveButtonText?.takeIf { it.isNotEmpty() }
                ?: context.getString(R.string.vcode_btn_save_and_commit),
            secondaryActionLabel = if (hasExisting) context.getString(R.string.vcode_btn_clear) else null,
            secondaryActionDestructive = true
        )
        UnifiedInputBottomSheet.newInstance(config)
            .setOnSubmitListener { values ->
                callback.onSaveAuthor(
                    values[KEY_AUTHOR_NAME].orEmpty(),
                    values[KEY_AUTHOR_EMAIL].orEmpty()
                )
            }
            .setOnSecondaryActionListener {
                callback.onSaveAuthor("", "")
            }
            .show(manager, "UnifiedGitAuthorInfoBottomSheet")
    }

    private fun resolveProjectName(parentDir: File?, projectName: String?): String {
        if (parentDir != null) {
            val fromMeta = ProjectRepository.getProjectName(parentDir)
            if (fromMeta.isNotEmpty() && fromMeta != parentDir.name) {
                return fromMeta
            }
        }
        if (!projectName.isNullOrBlank()) {
            return projectName.trim()
        }
        if (parentDir != null) {
            return ProjectRepository.getProjectName(parentDir)
        }
        return ""
    }

    private const val KEY_VALUE = "value"
    private const val KEY_AUTHOR_NAME = "author_name"
    private const val KEY_AUTHOR_EMAIL = "author_email"
}
