package com.cocode.vcode.ide.ui.settings

import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.fragment.app.DialogFragment
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.core.keybinding.KeyCommand
import com.cocode.vcode.ide.core.keybinding.KeyStroke
import com.cocode.vcode.ide.core.keybinding.KeybindingManager
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.ui.editor.AndroidKeyInputMapper
import com.cocode.vcode.ide.ui.settings.components.VCodePrimaryButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextButton
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme

/**
 * 20dp `bgElevated` Compose dialog for recording physical keyboard shortcuts in real time.
 * Stores the target command ID in [Bundle] arguments and preserves recorded strokes across rotation.
 */
class EditKeybindingDialog : DialogFragment() {

    fun interface OnKeybindingSavedListener {
        fun onKeybindingSaved()
    }

    private var savedListener: OnKeybindingSavedListener? = null
    private val recordedStrokeState = mutableStateOf<KeyStroke?>(null)
    private var resolvedCommand: KeyCommand? = null

    fun setOnKeybindingSavedListener(listener: OnKeybindingSavedListener?): EditKeybindingDialog {
        this.savedListener = listener
        return this
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val commandId = arguments?.getString(ARG_COMMAND_ID).orEmpty()
        resolvedCommand = KeyCommand.fromCommandId(commandId)
        val savedSpec = savedInstanceState?.getString(STATE_RECORDED_STROKE)
        recordedStrokeState.value = if (savedSpec != null) {
            KeyStroke.fromString(savedSpec)
        } else {
            resolvedCommand?.let { KeybindingManager.getInstance().getKeyStroke(it) }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        recordedStrokeState.value?.toSpecString()?.let { spec ->
            outState.putString(STATE_RECORDED_STROKE, spec)
        }
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val dialog = object : Dialog(requireContext()) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode != KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_DOWN) {
                    if (handleHardwareKeyDown(event.keyCode, event)) {
                        return true
                    }
                }
                return super.dispatchKeyEvent(event)
            }
        }
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        return dialog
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
        val command = resolvedCommand
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VCodeTheme {
                    if (command != null) {
                        val recordedStroke = recordedStrokeState.value
                        val conflict = recordedStroke?.let { stroke ->
                            KeybindingManager.getInstance().findConflictingCommand(command, stroke)
                        }
                        val commandTitle = stringResource(KeyCommandUiMapper.getTitleResId(command))
                        val dialogTitle = "${stringResource(R.string.vcode_change_keybinding_title)}: $commandTitle"
                        val conflictText = conflict?.let { conflicting ->
                            val conflictTitle = stringResource(KeyCommandUiMapper.getTitleResId(conflicting))
                            stringResource(R.string.vcode_key_conflict_warning, conflictTitle)
                        }

                        EditKeybindingDialogContent(
                            title = dialogTitle,
                            recordedStroke = recordedStroke,
                            conflictWarning = conflictText,
                            onUnbind = {
                                KeybindingManager.getInstance().setKeybinding(command, null)
                                emitSavedAndDismiss()
                            },
                            onDismiss = { dismiss() },
                            onSave = {
                                val stroke = recordedStrokeState.value
                                if (stroke != null) {
                                    KeybindingManager.getInstance().setKeybinding(command, stroke)
                                    emitSavedAndDismiss()
                                } else {
                                    dismiss()
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    private fun handleHardwareKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_ESCAPE) {
            dismiss()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_ENTER && recordedStrokeState.value != null) {
            val command = resolvedCommand ?: return false
            KeybindingManager.getInstance().setKeybinding(command, recordedStrokeState.value)
            emitSavedAndDismiss()
            return true
        }
        if (KeyStroke.isModifierKeyCode(keyCode)) {
            return false
        }
        val stroke = AndroidKeyInputMapper.toKeyStroke(event) ?: return false
        recordedStrokeState.value = stroke
        return true
    }

    private fun emitSavedAndDismiss() {
        val result = Bundle().apply { putBoolean(RESULT_UPDATED, true) }
        parentFragmentManager.setFragmentResult(REQUEST_KEY, result)
        dismiss()
        savedListener?.onKeybindingSaved()
    }

    companion object {
        private const val ARG_COMMAND_ID = "arg_command_id"
        private const val STATE_RECORDED_STROKE = "state_recorded_stroke"
        const val REQUEST_KEY = "edit_keybinding_request"
        const val RESULT_UPDATED = "result_updated"

        @JvmStatic
        fun newInstance(commandId: String): EditKeybindingDialog {
            return EditKeybindingDialog().apply {
                arguments = Bundle().apply {
                    putString(ARG_COMMAND_ID, commandId)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditKeybindingDialogContent(
    title: String,
    recordedStroke: KeyStroke?,
    conflictWarning: String?,
    onUnbind: () -> Unit,
    onDismiss: () -> Unit,
    onSave: () -> Unit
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
                .verticalScroll(rememberScrollState())
                .padding(20.dp)
        ) {
            Text(
                text = title,
                style = typography.dialogTitle,
                color = colors.textPrimary
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = stringResource(R.string.vcode_press_keys_prompt),
                style = typography.description,
                color = colors.textSecondary
            )

            Spacer(modifier = Modifier.height(16.dp))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 56.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.bgCard)
                    .border(1.5.dp, colors.accentPrimary, RoundedCornerShape(12.dp))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                if (recordedStroke == null) {
                    Text(
                        text = stringResource(R.string.vcode_listening_for_keys),
                        style = typography.description,
                        color = colors.textHint
                    )
                } else {
                    val parts = recordedStroke.toDisplayParts()
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically)
                    ) {
                        parts.forEachIndexed { index, part ->
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(colors.bgSurface)
                                    .border(1.dp, colors.divider, RoundedCornerShape(6.dp))
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = part,
                                    style = typography.codeSmall,
                                    color = colors.textPrimary
                                )
                            }
                            if (index < parts.lastIndex) {
                                Box(
                                    modifier = Modifier.padding(vertical = 4.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "+",
                                        style = typography.badge,
                                        color = colors.textHint
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (!conflictWarning.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.accentWarning.copy(alpha = 0.12f))
                        .border(
                            1.dp,
                            colors.accentWarning.copy(alpha = 0.25f),
                            RoundedCornerShape(12.dp)
                        )
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        painter = painterResource(id = EditorUiR.drawable.ic_triangle_exclamation),
                        contentDescription = null,
                        tint = colors.accentWarning,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = conflictWarning,
                        style = typography.description,
                        color = colors.accentWarning
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            EditKeybindingFooter(
                saveEnabled = recordedStroke != null,
                onUnbind = onUnbind,
                onDismiss = onDismiss,
                onSave = onSave
            )
        }
    }
}

/**
 * Balanced 1-row footer (`[ Unbind ]    [ Cancel ] [ Save ]`) when all three buttons fit
 * naturally, falling back to a symmetrical 2-row layout (`[ Save ]` above 50/50
 * `[ Unbind ][ Cancel ]`) at larger font scales or narrow widths.
 */
@Composable
private fun EditKeybindingFooter(
    saveEnabled: Boolean,
    onUnbind: () -> Unit,
    onDismiss: () -> Unit,
    onSave: () -> Unit
) {
    val colors = VCodeTheme.colors
    val unbindLabel = stringResource(R.string.vcode_clear_keybinding)
    val cancelLabel = stringResource(EditorUiR.string.vcode_action_cancel)
    val saveLabel = stringResource(R.string.vcode_action_save)

    SubcomposeLayout(modifier = Modifier.fillMaxWidth()) { constraints ->
        val gapPx = 8.dp.roundToPx()
        val looseConstraints = constraints.copy(minWidth = 0)

        val unbindPlaceable = subcompose("unbind_measure") {
            VCodeTextButton(
                text = unbindLabel,
                onClick = onUnbind,
                contentColor = colors.accentError
            )
        }.first().measure(looseConstraints)

        val cancelPlaceable = subcompose("cancel_measure") {
            VCodeTextButton(
                text = cancelLabel,
                onClick = onDismiss,
                contentColor = colors.textSecondary
            )
        }.first().measure(looseConstraints)

        val savePlaceable = subcompose("save_measure") {
            VCodePrimaryButton(
                text = saveLabel,
                onClick = onSave,
                enabled = saveEnabled,
                useTextButtonTypography = true
            )
        }.first().measure(looseConstraints)

        val singleRowWidth = unbindPlaceable.width + gapPx + cancelPlaceable.width + gapPx + savePlaceable.width
        if (singleRowWidth <= constraints.maxWidth) {
            val rowHeight = maxOf(unbindPlaceable.height, cancelPlaceable.height, savePlaceable.height)
            layout(constraints.maxWidth, rowHeight) {
                unbindPlaceable.placeRelative(
                    x = 0,
                    y = (rowHeight - unbindPlaceable.height) / 2
                )
                val saveX = constraints.maxWidth - savePlaceable.width
                savePlaceable.placeRelative(
                    x = saveX,
                    y = (rowHeight - savePlaceable.height) / 2
                )
                cancelPlaceable.placeRelative(
                    x = saveX - gapPx - cancelPlaceable.width,
                    y = (rowHeight - cancelPlaceable.height) / 2
                )
            }
        } else {
            val halfWidth = ((constraints.maxWidth - gapPx) / 2).coerceAtLeast(0)
            val fullSavePlaceable = subcompose("save_full") {
                VCodePrimaryButton(
                    text = saveLabel,
                    onClick = onSave,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = saveEnabled,
                    useTextButtonTypography = true
                )
            }.first().measure(Constraints.fixedWidth(constraints.maxWidth))

            val halfUnbindPlaceable = subcompose("unbind_half") {
                VCodeTextButton(
                    text = unbindLabel,
                    onClick = onUnbind,
                    modifier = Modifier.fillMaxWidth(),
                    contentColor = colors.accentError
                )
            }.first().measure(Constraints.fixedWidth(halfWidth))

            val halfCancelPlaceable = subcompose("cancel_half") {
                VCodeTextButton(
                    text = cancelLabel,
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth(),
                    contentColor = colors.textSecondary
                )
            }.first().measure(Constraints.fixedWidth(halfWidth))

            val bottomRowHeight = maxOf(halfUnbindPlaceable.height, halfCancelPlaceable.height)
            val totalHeight = fullSavePlaceable.height + gapPx + bottomRowHeight
            layout(constraints.maxWidth, totalHeight) {
                fullSavePlaceable.placeRelative(x = 0, y = 0)
                val bottomY = fullSavePlaceable.height + gapPx
                halfUnbindPlaceable.placeRelative(
                    x = 0,
                    y = bottomY + (bottomRowHeight - halfUnbindPlaceable.height) / 2
                )
                halfCancelPlaceable.placeRelative(
                    x = halfWidth + gapPx,
                    y = bottomY + (bottomRowHeight - halfCancelPlaceable.height) / 2
                )
            }
        }
    }
}
