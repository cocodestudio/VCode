package com.cocode.vcode.ide.ui.dialogs

import android.content.Context
import android.content.DialogInterface
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Parcel
import android.os.Parcelable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.core.os.BundleCompat
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.ui.settings.components.VCodeDangerButton
import com.cocode.vcode.ide.ui.settings.components.VCodePrimaryButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTonalButton
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme

data class ConfirmDialogConfig @JvmOverloads constructor(
    val requestKey: String,
    val title: String,
    val message: String,
    val positiveLabel: String,
    val negativeLabel: String? = null,
    val isDestructive: Boolean = false,
    @DrawableRes val iconRes: Int = 0,
    val neutralLabel: String? = null
) : Parcelable {

    constructor(parcel: Parcel) : this(
        requestKey = parcel.readString().orEmpty(),
        title = parcel.readString().orEmpty(),
        message = parcel.readString().orEmpty(),
        positiveLabel = parcel.readString().orEmpty(),
        negativeLabel = parcel.readString(),
        isDestructive = parcel.readByte() != 0.toByte(),
        iconRes = parcel.readInt(),
        neutralLabel = parcel.readString()
    )

    override fun writeToParcel(parcel: Parcel, flags: Int) {
        parcel.writeString(requestKey)
        parcel.writeString(title)
        parcel.writeString(message)
        parcel.writeString(positiveLabel)
        parcel.writeString(negativeLabel)
        parcel.writeByte(if (isDestructive) 1 else 0)
        parcel.writeInt(iconRes)
        parcel.writeString(neutralLabel)
    }

    override fun describeContents(): Int = 0

    companion object CREATOR : Parcelable.Creator<ConfirmDialogConfig> {
        override fun createFromParcel(parcel: Parcel): ConfirmDialogConfig = ConfirmDialogConfig(parcel)
        override fun newArray(size: Int): Array<ConfirmDialogConfig?> = arrayOfNulls(size)
    }
}

/**
 * Unified 20dp `bgElevated` confirmation dialog for destructive and standard prompts.
 * Stores all display configuration in [Bundle] arguments and emits confirmation via both
 * `FragmentResult` and an optional callback.
 */
class UnifiedConfirmDialog : DialogFragment() {

    enum class DeleteType {
        PROJECT,
        FILE,
        FOLDER,
        BRANCH,
        DISCARD,
        STASH
    }

    fun interface OnConfirmListener {
        fun onConfirmed()
    }

    fun interface OnNeutralListener {
        fun onNeutral()
    }

    fun interface OnCancelListener {
        fun onCancelled()
    }

    private var onConfirmListener: OnConfirmListener? = null
    private var onNeutralListener: OnNeutralListener? = null
    private var onCancelListener: OnCancelListener? = null
    private var actionHandled = false

    fun setOnConfirmListener(listener: OnConfirmListener?): UnifiedConfirmDialog {
        this.onConfirmListener = listener
        return this
    }

    fun setOnNeutralListener(listener: OnNeutralListener?): UnifiedConfirmDialog {
        this.onNeutralListener = listener
        return this
    }

    fun setOnCancelListener(listener: OnCancelListener?): UnifiedConfirmDialog {
        this.onCancelListener = listener
        return this
    }

    override fun onStart() {
        super.onStart()
        val window = dialog?.window ?: return
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        val screenWidth = resources.displayMetrics.widthPixels
        val maxWidth = resources.getDimensionPixelSize(EditorUiR.dimen.dialog_max_width)
        val targetWidth = minOf((screenWidth * 0.88f).toInt(), maxWidth)
        window.setLayout(targetWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val config = arguments?.let {
            BundleCompat.getParcelable(it, ARG_CONFIG, ConfirmDialogConfig::class.java)
        }
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VCodeTheme {
                    if (config != null) {
                        UnifiedConfirmDialogContent(
                            config = config,
                            onNegative = {
                                if (!actionHandled) {
                                    actionHandled = true
                                    emitResult(config.requestKey, false, ACTION_NEGATIVE)
                                }
                                dismiss()
                                onCancelListener?.onCancelled()
                            },
                            onNeutral = {
                                if (!actionHandled) {
                                    actionHandled = true
                                    emitResult(config.requestKey, false, ACTION_NEUTRAL)
                                }
                                dismiss()
                                onNeutralListener?.onNeutral()
                            },
                            onConfirm = {
                                if (!actionHandled) {
                                    actionHandled = true
                                    emitResult(config.requestKey, true, ACTION_POSITIVE)
                                }
                                dismiss()
                                onConfirmListener?.onConfirmed()
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onCancel(dialog: DialogInterface) {
        super.onCancel(dialog)
        notifyCancelledIfNeeded()
    }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        notifyCancelledIfNeeded()
    }

    private fun notifyCancelledIfNeeded() {
        if (actionHandled) return
        actionHandled = true
        val config = arguments?.let {
            BundleCompat.getParcelable(it, ARG_CONFIG, ConfirmDialogConfig::class.java)
        }
        if (config != null && isAdded) {
            emitResult(config.requestKey, false, ACTION_CANCELLED)
        }
        onCancelListener?.onCancelled()
    }

    private fun emitResult(requestKey: String, confirmed: Boolean, action: String) {
        if (!isAdded) return
        val result = Bundle().apply {
            putBoolean(RESULT_CONFIRMED, confirmed)
            putString(RESULT_ACTION, action)
        }
        parentFragmentManager.setFragmentResult(requestKey, result)
    }

    companion object {
        private const val ARG_CONFIG = "arg_confirm_dialog_config"
        const val RESULT_CONFIRMED = "result_confirmed"
        const val RESULT_ACTION = "result_action"
        const val ACTION_POSITIVE = "positive"
        const val ACTION_NEGATIVE = "negative"
        const val ACTION_NEUTRAL = "neutral"
        const val ACTION_CANCELLED = "cancelled"

        @JvmStatic
        fun newInstance(config: ConfirmDialogConfig): UnifiedConfirmDialog {
            return UnifiedConfirmDialog().apply {
                arguments = Bundle().apply {
                    putParcelable(ARG_CONFIG, config)
                }
            }
        }

        @JvmStatic
        fun showDelete(
            manager: FragmentManager,
            context: Context,
            type: DeleteType,
            itemName: String?,
            customMessage: String?,
            listener: OnConfirmListener
        ) {
            val safeName = itemName.orEmpty()
            var positiveLabel = context.getString(R.string.vcode_action_delete)
            val title: String
            var message: String

            when (type) {
                DeleteType.PROJECT -> {
                    title = context.getString(R.string.vcode_delete_project, safeName)
                    message = context.getString(R.string.vcode_action_cannot_be_undone, "project")
                }
                DeleteType.FILE -> {
                    title = context.getString(R.string.vcode_delete_file, safeName)
                    message = context.getString(R.string.vcode_action_cannot_be_undone, "file")
                }
                DeleteType.FOLDER -> {
                    title = context.getString(R.string.vcode_delete_folder, safeName)
                    message = context.getString(R.string.vcode_action_cannot_be_undone, "folder")
                }
                DeleteType.BRANCH -> {
                    title = context.getString(R.string.vcode_delete_branch, safeName)
                    message = context.getString(R.string.vcode_action_cannot_be_undone, "branch")
                }
                DeleteType.DISCARD -> {
                    title = if (safeName.isNotEmpty()) {
                        context.getString(R.string.vcode_discard_file, safeName)
                    } else {
                        context.getString(R.string.vcode_discard_all_unstaged)
                    }
                    message = context.getString(R.string.vcode_this_action_cannot_be_undone)
                    positiveLabel = context.getString(R.string.vcode_discard)
                }
                DeleteType.STASH -> {
                    title = context.getString(R.string.vcode_drop_stash, safeName)
                    message = context.getString(R.string.vcode_this_action_cannot_be_undone)
                    positiveLabel = context.getString(R.string.vcode_drop)
                }
            }

            if (!customMessage.isNullOrEmpty()) {
                message = customMessage
            }

            val config = ConfirmDialogConfig(
                requestKey = "unified_delete_confirm",
                title = title,
                message = message,
                positiveLabel = positiveLabel,
                negativeLabel = context.getString(EditorUiR.string.vcode_action_cancel),
                isDestructive = true,
                iconRes = R.drawable.ic_trash
            )
            newInstance(config)
                .setOnConfirmListener(listener)
                .show(manager, "UnifiedConfirmDialog")
        }
    }
}

@Composable
private fun UnifiedConfirmDialogContent(
    config: ConfirmDialogConfig,
    onNegative: () -> Unit,
    onNeutral: () -> Unit,
    onConfirm: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = colors.bgElevated,
        border = BorderStroke(1.dp, colors.divider),
        shadowElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (config.iconRes != 0) {
                    Icon(
                        painter = painterResource(id = config.iconRes),
                        contentDescription = null,
                        tint = if (config.isDestructive) colors.accentError else colors.accentPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                }
                Text(
                    text = config.title,
                    style = typography.dialogTitle,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = config.message,
                style = typography.description,
                color = colors.textSecondary
            )

            Spacer(modifier = Modifier.height(16.dp))

            if (!config.neutralLabel.isNullOrBlank()) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (config.isDestructive) {
                        VCodeDangerButton(
                            text = config.positiveLabel,
                            onClick = onConfirm,
                            modifier = Modifier.fillMaxWidth(),
                            useTextButtonTypography = true
                        )
                    } else {
                        VCodePrimaryButton(
                            text = config.positiveLabel,
                            onClick = onConfirm,
                            modifier = Modifier.fillMaxWidth(),
                            useTextButtonTypography = true
                        )
                    }
                    VCodeTonalButton(
                        text = config.neutralLabel,
                        onClick = onNeutral,
                        modifier = Modifier.fillMaxWidth(),
                        useTextButtonTypography = true
                    )
                    if (!config.negativeLabel.isNullOrBlank()) {
                        VCodeTextButton(
                            text = config.negativeLabel,
                            onClick = onNegative,
                            modifier = Modifier.fillMaxWidth(),
                            contentColor = colors.textSecondary
                        )
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (!config.negativeLabel.isNullOrBlank()) {
                        VCodeTextButton(
                            text = config.negativeLabel,
                            onClick = onNegative,
                            contentColor = colors.textSecondary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    if (config.isDestructive) {
                        VCodeDangerButton(
                            text = config.positiveLabel,
                            onClick = onConfirm,
                            useTextButtonTypography = true
                        )
                    } else {
                        VCodePrimaryButton(
                            text = config.positiveLabel,
                            onClick = onConfirm,
                            useTextButtonTypography = true
                        )
                    }
                }
            }
        }
    }
}
