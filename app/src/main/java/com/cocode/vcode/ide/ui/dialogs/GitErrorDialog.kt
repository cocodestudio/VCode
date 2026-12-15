package com.cocode.vcode.ide.ui.dialogs

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.fragment.app.FragmentManager
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.git.core.GitRepository

/**
 * Classifies Git exceptions and presents them through [UnifiedConfirmDialog].
 */
object GitErrorDialog {

    fun interface OnActionClickListener {
        fun onAction()
    }

    @JvmStatic
    fun show(
        fragmentManager: FragmentManager,
        context: Context,
        title: String,
        message: String
    ) {
        show(
            fragmentManager = fragmentManager,
            context = context,
            iconResId = EditorUiR.drawable.ic_triangle_exclamation,
            title = title,
            message = message,
            positiveBtnText = null,
            onPositive = null,
            negativeBtnText = null
        )
    }

    @JvmStatic
    fun show(
        fragmentManager: FragmentManager,
        context: Context,
        @DrawableRes iconResId: Int,
        title: String,
        message: String,
        positiveBtnText: String?,
        onPositive: OnActionClickListener?,
        negativeBtnText: String?
    ) {
        val positiveLabel = positiveBtnText?.takeIf { it.isNotEmpty() }
            ?: context.getString(R.string.vcode_dismiss)

        val config = ConfirmDialogConfig(
            requestKey = "git_error_dialog",
            title = title,
            message = message,
            positiveLabel = positiveLabel,
            negativeLabel = negativeBtnText?.takeIf { it.isNotEmpty() },
            isDestructive = onPositive == null,
            iconRes = iconResId
        )

        UnifiedConfirmDialog.newInstance(config)
            .setOnConfirmListener { onPositive?.onAction() }
            .show(fragmentManager, "UnifiedConfirmDialog")
    }

    @JvmStatic
    fun showCheckoutConflict(
        fragmentManager: FragmentManager,
        context: Context,
        conflictingFiles: List<String>,
        onViewChanges: Runnable?
    ) {
        val formattedFiles = conflictingFiles
            .mapNotNull { it.trim().takeIf(String::isNotEmpty) }
            .joinToString("\n") { "• $it" }
            .ifEmpty { context.getString(R.string.vcode_git_checkout_conflict_unknown_file) }

        show(
            fragmentManager = fragmentManager,
            context = context,
            iconResId = EditorUiR.drawable.ic_triangle_exclamation,
            title = context.getString(R.string.vcode_git_checkout_conflict_title),
            message = context.getString(R.string.vcode_git_checkout_conflict_desc, formattedFiles),
            positiveBtnText = context.getString(R.string.vcode_view_changes),
            onPositive = { onViewChanges?.run() },
            negativeBtnText = context.getString(EditorUiR.string.vcode_action_cancel)
        )
    }

    @JvmStatic
    fun showOperationalError(
        fragmentManager: FragmentManager,
        context: Context,
        operation: String?,
        error: Throwable?,
        onViewChanges: Runnable?
    ) {
        if (error == null) return

        val rawMsg = error.message.orEmpty()
        val lowerMsg = rawMsg.lowercase()

        if (error is GitRepository.GitCheckoutConflictException) {
            showCheckoutConflict(fragmentManager, context, error.conflictingFiles, onViewChanges)
            return
        }

        if (lowerMsg.contains("checkout conflict") || lowerMsg.contains("checkout conflicts")) {
            val files = extractConflictingFilesFromMessage(rawMsg)
            showCheckoutConflict(fragmentManager, context, files, onViewChanges)
            return
        }

        if (lowerMsg.contains("not authorized") || lowerMsg.contains("authentication")
            || lowerMsg.contains("401") || lowerMsg.contains("credentials")
            || lowerMsg.contains("auth fail") || lowerMsg.contains("permission denied")
        ) {
            show(
                fragmentManager = fragmentManager,
                context = context,
                iconResId = R.drawable.ic_lock,
                title = context.getString(R.string.vcode_git_auth_failed_title),
                message = context.getString(R.string.vcode_git_auth_failed_desc),
                positiveBtnText = context.getString(R.string.vcode_dismiss),
                onPositive = null,
                negativeBtnText = null
            )
            return
        }

        if (lowerMsg.contains("cannot open git-upload-pack") || lowerMsg.contains("connection")
            || lowerMsg.contains("connect") || lowerMsg.contains("timeout")
            || lowerMsg.contains("network") || lowerMsg.contains("host")
            || lowerMsg.contains("offline") || lowerMsg.contains("unreachable")
        ) {
            show(
                fragmentManager = fragmentManager,
                context = context,
                iconResId = EditorUiR.drawable.ic_globe,
                title = context.getString(R.string.vcode_git_connection_failed_title),
                message = context.getString(R.string.vcode_git_connection_failed_desc),
                positiveBtnText = context.getString(R.string.vcode_dismiss),
                onPositive = null,
                negativeBtnText = null
            )
            return
        }

        val title = when (operation?.lowercase()) {
            "pull" -> context.getString(R.string.vcode_git_pull_failed_title)
            "push" -> context.getString(R.string.vcode_git_push_failed_title)
            "fetch" -> context.getString(R.string.vcode_git_fetch_failed_title)
            else -> context.getString(R.string.vcode_git_operation_error_title)
        }

        val cleanMsg = rawMsg.replace("Operational Error: ", "").trim()
            .ifEmpty { context.getString(R.string.vcode_git_operation_error_generic) }

        show(
            fragmentManager = fragmentManager,
            context = context,
            iconResId = EditorUiR.drawable.ic_triangle_exclamation,
            title = title,
            message = cleanMsg,
            positiveBtnText = context.getString(R.string.vcode_dismiss),
            onPositive = null,
            negativeBtnText = null
        )
    }

    private fun extractConflictingFilesFromMessage(msg: String): List<String> {
        val colonIdx = msg.indexOf(':')
        if (colonIdx == -1 || colonIdx + 1 >= msg.length) return emptyList()
        return msg.substring(colonIdx + 1)
            .split(',', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    }
}
