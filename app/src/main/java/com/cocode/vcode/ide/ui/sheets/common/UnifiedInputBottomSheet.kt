package com.cocode.vcode.ide.ui.sheets.common

import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.os.Parcel
import android.os.Parcelable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.rememberNestedScrollInteropConnection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.os.BundleCompat
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.data.filetree.FilePathValidator
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.ui.settings.components.VCodeOutlinedButton
import com.cocode.vcode.ide.ui.settings.components.VCodePrimaryButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextField
import com.cocode.vcode.ide.ui.sheets.BaseBottomSheetDialogFragment
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import com.google.android.material.bottomsheet.BottomSheetDialog
import kotlinx.coroutines.delay

enum class InputKind {
    TEXT,
    NUMBER,
    EMAIL,
    URI
}

enum class SelectionMode {
    END,
    SELECT_ALL,
    STEM_BEFORE_DOT
}

/**
 * Serializable validation rule for [InputFieldSpec]. Error messages resolve from string
 * resources so callers never embed hardcoded text in config models.
 */
data class ValidationRule(
    val type: Type = Type.NONE,
    @StringRes val primaryErrorResId: Int = 0,
    @StringRes val secondaryErrorResId: Int = 0,
    @StringRes val tertiaryErrorResId: Int = 0,
    val min: Int = 0,
    val max: Int = 0
) : Parcelable {

    enum class Type {
        NONE,
        NON_EMPTY,
        INT_RANGE,
        EMAIL_NON_EMPTY,
        FILE_NAME,
        RELATIVE_PATH
    }

    constructor(parcel: Parcel) : this(
        type = Type.entries[parcel.readInt()],
        primaryErrorResId = parcel.readInt(),
        secondaryErrorResId = parcel.readInt(),
        tertiaryErrorResId = parcel.readInt(),
        min = parcel.readInt(),
        max = parcel.readInt()
    )

    override fun writeToParcel(parcel: Parcel, flags: Int) {
        parcel.writeInt(type.ordinal)
        parcel.writeInt(primaryErrorResId)
        parcel.writeInt(secondaryErrorResId)
        parcel.writeInt(tertiaryErrorResId)
        parcel.writeInt(min)
        parcel.writeInt(max)
    }

    override fun describeContents(): Int = 0

    fun validate(context: Context, rawValue: String): String? {
        val trimmed = rawValue.trim()
        return when (type) {
            Type.NONE -> null
            Type.NON_EMPTY -> if (trimmed.isEmpty()) context.getString(primaryErrorResId) else null
            Type.EMAIL_NON_EMPTY -> if (trimmed.isEmpty()) context.getString(primaryErrorResId) else null
            Type.INT_RANGE -> {
                if (trimmed.isEmpty()) {
                    return context.getString(primaryErrorResId)
                }
                val parsed = trimmed.toIntOrNull()
                    ?: return context.getString(tertiaryErrorResId)
                if (parsed < min || parsed > max) {
                    return context.getString(secondaryErrorResId, min, max)
                }
                null
            }
            Type.FILE_NAME -> {
                if (rawValue.trim().isEmpty()) {
                    return context.getString(primaryErrorResId)
                }
                val result = FilePathValidator.validateSingleName(rawValue)
                if (!result.isValid) context.getString(secondaryErrorResId) else null
            }
            Type.RELATIVE_PATH -> {
                if (rawValue.trim().isEmpty()) {
                    return context.getString(primaryErrorResId)
                }
                val result = FilePathValidator.validateRelativeCreationPath(
                    java.io.File(System.getProperty("java.io.tmpdir") ?: "/"),
                    rawValue
                )
                if (!result.isValid) context.getString(secondaryErrorResId) else null
            }
        }
    }

    companion object CREATOR : Parcelable.Creator<ValidationRule> {
        override fun createFromParcel(parcel: Parcel): ValidationRule = ValidationRule(parcel)
        override fun newArray(size: Int): Array<ValidationRule?> = arrayOfNulls(size)

        @JvmStatic
        fun none(): ValidationRule = ValidationRule(type = Type.NONE)

        @JvmStatic
        fun nonEmpty(@StringRes errorResId: Int): ValidationRule =
            ValidationRule(type = Type.NON_EMPTY, primaryErrorResId = errorResId)

        @JvmStatic
        fun emailNonEmpty(@StringRes errorResId: Int): ValidationRule =
            ValidationRule(type = Type.EMAIL_NON_EMPTY, primaryErrorResId = errorResId)

        @JvmStatic
        fun fileName(@StringRes emptyErrorResId: Int, @StringRes invalidErrorResId: Int): ValidationRule =
            ValidationRule(
                type = Type.FILE_NAME,
                primaryErrorResId = emptyErrorResId,
                secondaryErrorResId = invalidErrorResId
            )

        @JvmStatic
        fun relativePath(@StringRes emptyErrorResId: Int, @StringRes invalidErrorResId: Int): ValidationRule =
            ValidationRule(
                type = Type.RELATIVE_PATH,
                primaryErrorResId = emptyErrorResId,
                secondaryErrorResId = invalidErrorResId
            )

        @JvmStatic
        fun intRange(
            min: Int,
            max: Int,
            @StringRes emptyErrorResId: Int,
            @StringRes rangeErrorResId: Int,
            @StringRes formatErrorResId: Int
        ): ValidationRule = ValidationRule(
            type = Type.INT_RANGE,
            primaryErrorResId = emptyErrorResId,
            secondaryErrorResId = rangeErrorResId,
            tertiaryErrorResId = formatErrorResId,
            min = min,
            max = max
        )
    }
}

data class InputFieldSpec @JvmOverloads constructor(
    val key: String,
    val label: String,
    val hint: String = "",
    val initialValue: String = "",
    val helperText: String? = null,
    val inputType: InputKind = InputKind.TEXT,
    val monospace: Boolean = false,
    val selectionMode: SelectionMode = SelectionMode.END,
    val validator: ValidationRule = ValidationRule.none()
) : Parcelable {

    constructor(parcel: Parcel) : this(
        key = parcel.readString().orEmpty(),
        label = parcel.readString().orEmpty(),
        hint = parcel.readString().orEmpty(),
        initialValue = parcel.readString().orEmpty(),
        helperText = parcel.readString(),
        inputType = InputKind.entries[parcel.readInt()],
        monospace = parcel.readByte() != 0.toByte(),
        selectionMode = SelectionMode.entries[parcel.readInt()],
        validator = ValidationRule.CREATOR.createFromParcel(parcel)
    )

    override fun writeToParcel(parcel: Parcel, flags: Int) {
        parcel.writeString(key)
        parcel.writeString(label)
        parcel.writeString(hint)
        parcel.writeString(initialValue)
        parcel.writeString(helperText)
        parcel.writeInt(inputType.ordinal)
        parcel.writeByte(if (monospace) 1 else 0)
        parcel.writeInt(selectionMode.ordinal)
        validator.writeToParcel(parcel, flags)
    }

    override fun describeContents(): Int = 0

    companion object CREATOR : Parcelable.Creator<InputFieldSpec> {
        override fun createFromParcel(parcel: Parcel): InputFieldSpec = InputFieldSpec(parcel)
        override fun newArray(size: Int): Array<InputFieldSpec?> = arrayOfNulls(size)
    }
}

data class InputSheetConfig @JvmOverloads constructor(
    val requestKey: String,
    val title: String,
    val subtitle: String? = null,
    val fields: List<InputFieldSpec>,
    val positiveLabel: String,
    val secondaryActionLabel: String? = null,
    val secondaryActionDestructive: Boolean = false,
    val breadcrumbSegments: List<String>? = null,
    val dismissIfUnchanged: Boolean = false,
    val allowBackwardBreadcrumbTrim: Boolean = false
) : Parcelable {

    constructor(parcel: Parcel) : this(
        requestKey = parcel.readString().orEmpty(),
        title = parcel.readString().orEmpty(),
        subtitle = parcel.readString(),
        fields = parcel.createTypedArrayList(InputFieldSpec.CREATOR).orEmpty(),
        positiveLabel = parcel.readString().orEmpty(),
        secondaryActionLabel = parcel.readString(),
        secondaryActionDestructive = parcel.readByte() != 0.toByte(),
        breadcrumbSegments = parcel.createStringArrayList(),
        dismissIfUnchanged = parcel.readByte() != 0.toByte(),
        allowBackwardBreadcrumbTrim = parcel.readByte() != 0.toByte()
    )

    override fun writeToParcel(parcel: Parcel, flags: Int) {
        parcel.writeString(requestKey)
        parcel.writeString(title)
        parcel.writeString(subtitle)
        parcel.writeTypedList(fields)
        parcel.writeString(positiveLabel)
        parcel.writeString(secondaryActionLabel)
        parcel.writeByte(if (secondaryActionDestructive) 1 else 0)
        parcel.writeStringList(breadcrumbSegments)
        parcel.writeByte(if (dismissIfUnchanged) 1 else 0)
        parcel.writeByte(if (allowBackwardBreadcrumbTrim) 1 else 0)
    }

    override fun describeContents(): Int = 0

    companion object CREATOR : Parcelable.Creator<InputSheetConfig> {
        override fun createFromParcel(parcel: Parcel): InputSheetConfig = InputSheetConfig(parcel)
        override fun newArray(size: Int): Array<InputSheetConfig?> = arrayOfNulls(size)
    }
}

/**
 * Config-driven Compose bottom sheet for single- and dual-field text/numeric prompts.
 * Stores all UI configuration in [Bundle] arguments and emits results via both
 * `FragmentResult` and optional Java/Kotlin callback listeners.
 */
class UnifiedInputBottomSheet : BaseBottomSheetDialogFragment() {

    fun interface OnSubmitListener {
        fun onSubmit(values: Map<String, String>)
    }

    fun interface OnSecondaryActionListener {
        fun onSecondaryAction()
    }

    fun interface OnSubmitWithDepthListener {
        fun onSubmit(activeSegmentCount: Int, values: Map<String, String>)
    }

    private var onSubmitListener: OnSubmitListener? = null
    private var onSubmitWithDepthListener: OnSubmitWithDepthListener? = null
    private var onSecondaryActionListener: OnSecondaryActionListener? = null

    fun setOnSubmitListener(listener: OnSubmitListener?): UnifiedInputBottomSheet {
        this.onSubmitListener = listener
        return this
    }

    fun setOnSubmitWithDepthListener(listener: OnSubmitWithDepthListener?): UnifiedInputBottomSheet {
        this.onSubmitWithDepthListener = listener
        return this
    }

    fun setOnSecondaryActionListener(listener: OnSecondaryActionListener?): UnifiedInputBottomSheet {
        this.onSecondaryActionListener = listener
        return this
    }

    override fun expectsSoftInput(): Boolean = true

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
        val config = arguments?.let {
            BundleCompat.getParcelable(it, ARG_CONFIG, InputSheetConfig::class.java)
        }
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VCodeTheme {
                    if (config != null) {
                        UnifiedInputSheetContent(
                            config = config,
                            onSubmit = { activeSegmentCount, values ->
                                val resultBundle = Bundle().apply {
                                    putString(RESULT_ACTION, ACTION_SUBMIT)
                                    putInt(RESULT_BREADCRUMB_DEPTH, activeSegmentCount)
                                    values.forEach { (k, v) -> putString(k, v) }
                                }
                                parentFragmentManager.setFragmentResult(config.requestKey, resultBundle)
                                onSubmitWithDepthListener?.onSubmit(activeSegmentCount, values)
                                onSubmitListener?.onSubmit(values)
                                dismiss()
                            },
                            onSecondaryAction = {
                                val resultBundle = Bundle().apply {
                                    putString(RESULT_ACTION, ACTION_SECONDARY)
                                }
                                parentFragmentManager.setFragmentResult(config.requestKey, resultBundle)
                                onSecondaryActionListener?.onSecondaryAction()
                                dismiss()
                            },
                            onDismissUnchanged = { dismiss() }
                        )
                    }
                }
            }
        }
    }

    companion object {
        private const val ARG_CONFIG = "arg_input_sheet_config"
        const val RESULT_ACTION = "result_action"
        const val RESULT_BREADCRUMB_DEPTH = "result_breadcrumb_depth"
        const val ACTION_SUBMIT = "submit"
        const val ACTION_SECONDARY = "secondary"

        /**
         * Pure helper for backward-only breadcrumb trimming. Clicking a segment before
         * the current leaf shrinks the visible count permanently; clicking the leaf is a no-op.
         */
        @JvmStatic
        fun trimBreadcrumbDepth(currentCount: Int, clickedIndex: Int): Int {
            if (currentCount <= 1) return currentCount.coerceAtLeast(0)
            if (clickedIndex < 0 || clickedIndex >= currentCount - 1) {
                return currentCount
            }
            return clickedIndex + 1
        }

        @JvmStatic
        fun newInstance(config: InputSheetConfig): UnifiedInputBottomSheet {
            return UnifiedInputBottomSheet().apply {
                arguments = Bundle().apply {
                    putParcelable(ARG_CONFIG, config)
                }
            }
        }
    }
}

@Composable
private fun UnifiedInputSheetContent(
    config: InputSheetConfig,
    onSubmit: (Int, Map<String, String>) -> Unit,
    onSecondaryAction: () -> Unit,
    onDismissUnchanged: () -> Unit
) {
    val context = LocalContext.current
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val keyboardController = LocalSoftwareKeyboardController.current

    val initialSegments = config.breadcrumbSegments.orEmpty()
    var activeSegmentCount by rememberSaveable(config.requestKey, initialSegments.size) {
        mutableIntStateOf(initialSegments.size)
    }

    val fieldStates = remember(config) {
        mutableStateListOf<TextFieldValue>().apply {
            config.fields.forEach { spec ->
                add(initialTextFieldValue(spec.initialValue, spec.selectionMode))
            }
        }
    }
    val fieldErrors = remember(config) {
        mutableStateListOf<String?>().apply {
            repeat(config.fields.size) { add(null) }
        }
    }
    val focusRequesters = remember(config) {
        List(config.fields.size) { FocusRequester() }
    }

    LaunchedEffect(config) {
        if (focusRequesters.isNotEmpty()) {
            delay(80)
            focusRequesters[0].requestFocus()
            keyboardController?.show()
        }
    }

    fun submitForm() {
        var firstErrorIndex = -1
        for (i in config.fields.indices) {
            val err = config.fields[i].validator.validate(context, fieldStates[i].text)
            fieldErrors[i] = err
            if (err != null && firstErrorIndex == -1) {
                firstErrorIndex = i
            }
        }
        if (firstErrorIndex >= 0) {
            focusRequesters[firstErrorIndex].requestFocus()
            return
        }

        if (config.dismissIfUnchanged && config.fields.indices.all { i ->
                fieldStates[i].text.trim() == config.fields[i].initialValue.trim()
            }
        ) {
            onDismissUnchanged()
            return
        }

        val values = linkedMapOf<String, String>()
        for (i in config.fields.indices) {
            values[config.fields[i].key] = fieldStates[i].text.trim()
        }
        onSubmit(activeSegmentCount, values)
    }

    val nestedScrollInterop = rememberNestedScrollInteropConnection()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .nestedScroll(nestedScrollInterop)
            .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
            .background(colors.bgSurface)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 20.dp)
    ) {
        // Drag handle matching VCode BottomSheet spec (36dp x 4dp inside 48dp touch area)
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

        // Standard Header
        Text(
            text = config.title,
            style = typography.modalTitle,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (!config.subtitle.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = config.subtitle,
                style = typography.description,
                color = colors.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Optional compact breadcrumb strip (supports backward-only trimming when enabled)
        val visibleSegments = if (config.allowBackwardBreadcrumbTrim && initialSegments.isNotEmpty()) {
            initialSegments.take(activeSegmentCount.coerceIn(1, initialSegments.size))
        } else {
            initialSegments
        }
        if (visibleSegments.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.bgCard,
                border = BorderStroke(1.dp, colors.divider),
                shadowElevation = 0.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    visibleSegments.forEachIndexed { index, segment ->
                        if (index > 0) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Icon(
                                painter = painterResource(id = EditorUiR.drawable.ic_chevron_right),
                                contentDescription = null,
                                tint = colors.textHint,
                                modifier = Modifier.size(12.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                        }
                        val canTrimToThis = config.allowBackwardBreadcrumbTrim && index < visibleSegments.lastIndex
                        val chipModifier = if (canTrimToThis) {
                            Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(role = Role.Button) {
                                    activeSegmentCount = UnifiedInputBottomSheet.trimBreadcrumbDepth(
                                        activeSegmentCount,
                                        index
                                    )
                                }
                                .padding(horizontal = 4.dp, vertical = 2.dp)
                        } else {
                            Modifier.padding(horizontal = 2.dp, vertical = 2.dp)
                        }
                        Text(
                            text = segment,
                            style = if (index == visibleSegments.lastIndex) typography.fieldLabel else typography.description,
                            color = if (index == visibleSegments.lastIndex) colors.textPrimary else colors.textSecondary,
                            maxLines = 1,
                            modifier = chipModifier
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(14.dp))
        }

        // Input fields
        config.fields.forEachIndexed { index, spec ->
            if (index > 0) {
                Spacer(modifier = Modifier.height(14.dp))
            }
            val isLast = index == config.fields.lastIndex
            VCodeTextField(
                value = fieldStates[index],
                onValueChange = { updated ->
                    fieldStates[index] = updated
                    if (fieldErrors[index] != null) {
                        fieldErrors[index] = null
                    }
                },
                fieldModifier = Modifier.focusRequester(focusRequesters[index]),
                label = spec.label,
                placeholder = spec.hint,
                helperText = spec.helperText,
                errorText = fieldErrors[index],
                monospace = spec.monospace,
                keyboardOptions = KeyboardOptions(
                    keyboardType = when (spec.inputType) {
                        InputKind.TEXT -> KeyboardType.Text
                        InputKind.NUMBER -> KeyboardType.Number
                        InputKind.EMAIL -> KeyboardType.Email
                        InputKind.URI -> KeyboardType.Uri
                    },
                    autoCorrectEnabled = spec.inputType == InputKind.TEXT && !spec.monospace,
                    imeAction = if (isLast) ImeAction.Done else ImeAction.Next
                ),
                keyboardActions = KeyboardActions(
                    onNext = {
                        if (!isLast) {
                            focusRequesters[index + 1].requestFocus()
                        }
                    },
                    onDone = { submitForm() }
                )
            )
        }

        Spacer(modifier = Modifier.height(24.dp))

        // Footer buttons
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End
        ) {
            if (!config.secondaryActionLabel.isNullOrBlank()) {
                VCodeOutlinedButton(
                    text = config.secondaryActionLabel,
                    onClick = onSecondaryAction,
                    borderColor = if (config.secondaryActionDestructive) colors.accentError else colors.outline,
                    contentColor = if (config.secondaryActionDestructive) colors.accentError else colors.textPrimary,
                    useTextButtonTypography = true
                )
                Spacer(modifier = Modifier.weight(1f))
            }
            VCodePrimaryButton(
                text = config.positiveLabel,
                onClick = { submitForm() },
                useTextButtonTypography = true
            )
        }
    }
}

private fun initialTextFieldValue(initialValue: String, mode: SelectionMode): TextFieldValue {
    if (initialValue.isEmpty()) {
        return TextFieldValue("")
    }
    val selection = when (mode) {
        SelectionMode.END -> TextRange(initialValue.length)
        SelectionMode.SELECT_ALL -> TextRange(0, initialValue.length)
        SelectionMode.STEM_BEFORE_DOT -> {
            val dotIndex = initialValue.lastIndexOf('.')
            if (dotIndex > 0) TextRange(0, dotIndex) else TextRange(0, initialValue.length)
        }
    }
    return TextFieldValue(text = initialValue, selection = selection)
}
