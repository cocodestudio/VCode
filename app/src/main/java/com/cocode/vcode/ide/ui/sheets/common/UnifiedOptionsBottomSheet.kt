package com.cocode.vcode.ide.ui.sheets.common

import android.graphics.Color
import android.os.Bundle
import android.os.Parcel
import android.os.Parcelable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.DrawableRes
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.rememberNestedScrollInteropConnection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.os.BundleCompat
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.ui.sheets.BaseBottomSheetDialogFragment
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import com.google.android.material.bottomsheet.BottomSheetDialog

enum class OptionsLayoutStyle {
    LIST,
    GRID_3_COL
}

enum class IconTintMode {
    PRIMARY,
    DEFAULT,
    ERROR
}

data class ActionItem @JvmOverloads constructor(
    val id: String,
    val title: String,
    val subtitle: String? = null,
    @DrawableRes val iconRes: Int = 0,
    val iconTintMode: IconTintMode = IconTintMode.PRIMARY,
    val isDestructive: Boolean = false,
    val isActive: Boolean = false,
    val isEnabled: Boolean = true
) : Parcelable {

    constructor(parcel: Parcel) : this(
        id = parcel.readString().orEmpty(),
        title = parcel.readString().orEmpty(),
        subtitle = parcel.readString(),
        iconRes = parcel.readInt(),
        iconTintMode = IconTintMode.entries[parcel.readInt()],
        isDestructive = parcel.readByte() != 0.toByte(),
        isActive = parcel.readByte() != 0.toByte(),
        isEnabled = parcel.readByte() != 0.toByte()
    )

    override fun writeToParcel(parcel: Parcel, flags: Int) {
        parcel.writeString(id)
        parcel.writeString(title)
        parcel.writeString(subtitle)
        parcel.writeInt(iconRes)
        parcel.writeInt(iconTintMode.ordinal)
        parcel.writeByte(if (isDestructive) 1 else 0)
        parcel.writeByte(if (isActive) 1 else 0)
        parcel.writeByte(if (isEnabled) 1 else 0)
    }

    override fun describeContents(): Int = 0

    companion object CREATOR : Parcelable.Creator<ActionItem> {
        override fun createFromParcel(parcel: Parcel): ActionItem = ActionItem(parcel)
        override fun newArray(size: Int): Array<ActionItem?> = arrayOfNulls(size)
    }
}

data class OptionsSheetConfig @JvmOverloads constructor(
    val requestKey: String,
    val title: String? = null,
    val subtitle: String? = null,
    val layoutStyle: OptionsLayoutStyle = OptionsLayoutStyle.LIST,
    val items: List<ActionItem>
) : Parcelable {

    constructor(parcel: Parcel) : this(
        requestKey = parcel.readString().orEmpty(),
        title = parcel.readString(),
        subtitle = parcel.readString(),
        layoutStyle = OptionsLayoutStyle.entries[parcel.readInt()],
        items = parcel.createTypedArrayList(ActionItem.CREATOR).orEmpty()
    )

    override fun writeToParcel(parcel: Parcel, flags: Int) {
        parcel.writeString(requestKey)
        parcel.writeString(title)
        parcel.writeString(subtitle)
        parcel.writeInt(layoutStyle.ordinal)
        parcel.writeTypedList(items)
    }

    override fun describeContents(): Int = 0

    companion object CREATOR : Parcelable.Creator<OptionsSheetConfig> {
        override fun createFromParcel(parcel: Parcel): OptionsSheetConfig = OptionsSheetConfig(parcel)
        override fun newArray(size: Int): Array<OptionsSheetConfig?> = arrayOfNulls(size)
    }
}

/**
 * Config-driven Compose bottom sheet for vertical action menus (`LIST`) and 3-column
 * circular icon action grids (`GRID_3_COL`).
 */
class UnifiedOptionsBottomSheet : BaseBottomSheetDialogFragment() {

    fun interface OnOptionSelectedListener {
        fun onOptionSelected(optionId: String)
    }

    private var onOptionSelectedListener: OnOptionSelectedListener? = null

    fun setOnOptionSelectedListener(listener: OnOptionSelectedListener?): UnifiedOptionsBottomSheet {
        this.onOptionSelectedListener = listener
        return this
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
        val config = arguments?.let {
            BundleCompat.getParcelable(it, ARG_CONFIG, OptionsSheetConfig::class.java)
        }
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VCodeTheme {
                    if (config != null) {
                        UnifiedOptionsSheetContent(
                            config = config,
                            onSelect = { optionId ->
                                val result = Bundle().apply {
                                    putString(RESULT_OPTION_ID, optionId)
                                }
                                parentFragmentManager.setFragmentResult(config.requestKey, result)
                                dismiss()
                                onOptionSelectedListener?.onOptionSelected(optionId)
                            }
                        )
                    }
                }
            }
        }
    }

    companion object {
        private const val ARG_CONFIG = "arg_options_sheet_config"
        const val RESULT_OPTION_ID = "result_option_id"

        @JvmStatic
        fun newInstance(config: OptionsSheetConfig): UnifiedOptionsBottomSheet {
            return UnifiedOptionsBottomSheet().apply {
                arguments = Bundle().apply {
                    putParcelable(ARG_CONFIG, config)
                }
            }
        }

        @JvmStatic
        fun showStringPicker(
            fragmentManager: androidx.fragment.app.FragmentManager,
            requestKey: String,
            title: String,
            options: List<String>,
            selectedOption: String?,
            listener: OnOptionSelectedListener
        ) {
            val items = options.map { option ->
                ActionItem(
                    id = option,
                    title = option,
                    iconRes = 0,
                    iconTintMode = IconTintMode.DEFAULT,
                    isActive = option == selectedOption
                )
            }
            val config = OptionsSheetConfig(
                requestKey = requestKey,
                title = title,
                layoutStyle = OptionsLayoutStyle.LIST,
                items = items
            )
            newInstance(config)
                .setOnOptionSelectedListener(listener)
                .show(fragmentManager, "UnifiedOptionsBottomSheet")
        }
    }
}

@Composable
private fun UnifiedOptionsSheetContent(
    config: OptionsSheetConfig,
    onSelect: (String) -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    val nestedScrollInterop = rememberNestedScrollInteropConnection()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .nestedScroll(nestedScrollInterop)
            .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
            .background(colors.bgSurface)
            .verticalScroll(rememberScrollState())
            .padding(bottom = 20.dp)
    ) {
        // Drag handle matching VCode BottomSheet spec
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

        if (!config.title.isNullOrBlank()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
            ) {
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
            }
            Spacer(modifier = Modifier.height(12.dp))
        }

        when (config.layoutStyle) {
            OptionsLayoutStyle.LIST -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    config.items.forEach { item ->
                        OptionListRow(item = item, onClick = { onSelect(item.id) })
                    }
                }
            }

            OptionsLayoutStyle.GRID_3_COL -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    config.items.chunked(3).forEach { rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            rowItems.forEach { item ->
                                OptionGridTile(
                                    item = item,
                                    modifier = Modifier.weight(1f),
                                    onClick = { onSelect(item.id) }
                                )
                            }
                            repeat(3 - rowItems.size) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OptionListRow(
    item: ActionItem,
    onClick: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val iconTint = when {
        item.isDestructive || item.iconTintMode == IconTintMode.ERROR -> colors.accentError
        item.isActive -> colors.accentPrimary
        item.iconTintMode == IconTintMode.PRIMARY -> colors.accentPrimary
        else -> colors.textPrimary
    }
    val titleColor = when {
        item.isDestructive -> colors.accentError
        item.isActive -> colors.onPrimaryContainer
        else -> colors.textPrimary
    }
    val rowBackground = if (item.isActive) colors.primaryContainer else ComposeColor.Transparent

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 52.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(rowBackground)
            .alpha(if (item.isEnabled) 1f else 0.45f)
            .clickable(enabled = item.isEnabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (item.iconRes != 0) {
            Icon(
                painter = painterResource(id = item.iconRes),
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(22.dp)
            )
            Spacer(modifier = Modifier.width(16.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title,
                style = typography.rowTitle,
                color = titleColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!item.subtitle.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = item.subtitle,
                    style = typography.description,
                    color = if (item.isActive) colors.onPrimaryContainer else colors.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (item.isActive) {
            Spacer(modifier = Modifier.width(12.dp))
            Icon(
                painter = painterResource(id = R.drawable.ic_check),
                contentDescription = null,
                tint = colors.accentPrimary,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun OptionGridTile(
    item: ActionItem,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val containerColor = if (item.isActive) colors.primaryContainer else colors.bgCard
    val borderColor = if (item.isActive) colors.accentPrimary else colors.divider
    val iconTint = when {
        item.isActive -> colors.onPrimaryContainer
        item.isDestructive || item.iconTintMode == IconTintMode.ERROR -> colors.accentError
        item.iconTintMode == IconTintMode.PRIMARY -> colors.accentPrimary
        else -> colors.textSecondary
    }

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .alpha(if (item.isEnabled) 1f else 0.45f)
            .clickable(enabled = item.isEnabled, role = Role.Button, onClick = onClick)
            .padding(vertical = 4.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(containerColor)
                .border(1.dp, borderColor, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(id = item.iconRes),
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(22.dp)
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = item.title,
            style = typography.fieldLabel,
            color = if (item.isActive) colors.accentPrimary else colors.textSecondary,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}
