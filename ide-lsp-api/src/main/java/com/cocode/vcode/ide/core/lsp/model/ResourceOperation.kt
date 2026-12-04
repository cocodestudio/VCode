package com.cocode.vcode.ide.core.lsp.model

/**
 * Typed filesystem resource operations carried by a [WorkspaceEdit].
 */
sealed interface ResourceOperation {

    data class CreateFolder @JvmOverloads constructor(
        val uri: String,
        val ignoreIfExists: Boolean = true
    ) : ResourceOperation

    data class CreateFile @JvmOverloads constructor(
        val uri: String,
        val initialContent: String = "",
        val overwrite: Boolean = false,
        val ignoreIfExists: Boolean = true,
        val openAfterCreate: Boolean = false
    ) : ResourceOperation

    data class DeleteFile @JvmOverloads constructor(
        val uri: String,
        val recursive: Boolean = false,
        val ignoreIfNotExists: Boolean = true
    ) : ResourceOperation
}
