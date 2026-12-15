package com.cocode.vcode.ide.ui.sheets.git

import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentDialog
import androidx.activity.OnBackPressedCallback
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.rememberNestedScrollInteropConnection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.ui.git.GitViewModel
import com.cocode.vcode.ide.ui.settings.components.VCodePrimaryButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextField
import com.cocode.vcode.ide.ui.sheets.BaseBottomSheetDialogFragment
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import com.google.android.material.bottomsheet.BottomSheetDialog
import kotlinx.coroutines.delay

/**
 * Compose bottom sheet for creating a new Git branch with an in-place base-branch picker.
 */
class NewBranchBottomSheet : BaseBottomSheetDialogFragment() {

    private lateinit var viewModel: GitViewModel
    private val localBranchNamesState = mutableStateOf<List<String>>(emptyList())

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
        viewModel = ViewModelProvider(requireActivity())[GitViewModel::class.java]
        viewModel.localBranches.observe(viewLifecycleOwner) { branches ->
            localBranchNamesState.value = branches?.mapNotNull { it.name }.orEmpty()
        }

        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VCodeTheme {
                    NewBranchSheetContent(
                        hostDialog = dialog as? ComponentDialog,
                        branches = localBranchNamesState.value,
                        onDismiss = { dismiss() },
                        onCreateBranch = { name, baseBranch ->
                            viewModel.createBranch(name, baseBranch)
                            dismiss()
                        }
                    )
                }
            }
        }
    }
}

private val BRANCH_NAME_REGEX = Regex("^[a-zA-Z0-9._/-]+$")

@Composable
private fun NewBranchSheetContent(
    hostDialog: ComponentDialog?,
    branches: List<String>,
    onDismiss: () -> Unit,
    onCreateBranch: (name: String, baseBranch: String) -> Unit
) {
    val context = LocalContext.current
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current

    var branchName by rememberSaveable { mutableStateOf("") }
    var selectedBaseBranch by rememberSaveable { mutableStateOf("") }
    var showBranchPicker by rememberSaveable { mutableStateOf(false) }
    var branchSearchQuery by rememberSaveable { mutableStateOf("") }
    var nameError by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(branches) {
        if (selectedBaseBranch.isEmpty() && branches.isNotEmpty()) {
            selectedBaseBranch = branches.first()
        }
    }

    val nameFocusRequester = remember { FocusRequester() }
    val backCallback = remember {
        object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                branchSearchQuery = ""
                showBranchPicker = false
            }
        }
    }

    DisposableEffect(hostDialog) {
        hostDialog?.onBackPressedDispatcher?.addCallback(backCallback)
        onDispose { backCallback.remove() }
    }

    LaunchedEffect(showBranchPicker) {
        backCallback.isEnabled = showBranchPicker
    }

    LaunchedEffect(Unit) {
        if (!showBranchPicker) {
            delay(80)
            nameFocusRequester.requestFocus()
            keyboardController?.show()
        }
    }

    fun submitForm() {
        val trimmed = branchName.trim()
        if (!BRANCH_NAME_REGEX.matches(trimmed)) {
            nameError = context.getString(R.string.vcode_branch_name_invalid)
            nameFocusRequester.requestFocus()
            return
        }
        keyboardController?.hide()
        onCreateBranch(trimmed, selectedBaseBranch)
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
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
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

        AnimatedContent(
            targetState = showBranchPicker,
            transitionSpec = {
                if (targetState) {
                    (slideInHorizontally { it / 6 } + fadeIn()).togetherWith(
                        slideOutHorizontally { -it / 6 } + fadeOut()
                    )
                } else {
                    (slideInHorizontally { -it / 6 } + fadeIn()).togetherWith(
                        slideOutHorizontally { it / 6 } + fadeOut()
                    )
                }
            },
            label = "new_branch_sheet_step"
        ) { pickingBranch ->
            if (!pickingBranch) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(
                        text = stringResource(R.string.vcode_new_branch),
                        style = typography.modalTitle,
                        color = colors.textPrimary
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = stringResource(R.string.vcode_create_new_branch_desc),
                        style = typography.description,
                        color = colors.textSecondary
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    VCodeTextField(
                        value = branchName,
                        onValueChange = {
                            branchName = it
                            if (nameError != null) nameError = null
                        },
                        label = stringResource(R.string.vcode_branch_name),
                        placeholder = stringResource(R.string.vcode_branch_name),
                        errorText = nameError,
                        monospace = true,
                        singleLine = true,
                        modifier = Modifier.focusRequester(nameFocusRequester),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Text,
                            imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(onDone = { submitForm() })
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    Text(
                        text = stringResource(R.string.vcode_base_branch),
                        style = typography.fieldLabel,
                        color = colors.textSecondary,
                        modifier = Modifier.padding(bottom = 6.dp)
                    )

                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = colors.bgCard,
                        border = BorderStroke(1.dp, colors.divider),
                        shadowElevation = 0.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(
                                enabled = branches.isNotEmpty(),
                                role = Role.Button
                            ) {
                                focusManager.clearFocus()
                                keyboardController?.hide()
                                showBranchPicker = true
                            }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 52.dp)
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_code_branch),
                                contentDescription = null,
                                tint = colors.accentPrimary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = selectedBaseBranch.ifBlank { stringResource(R.string.vcode_create_from_hint) },
                                style = typography.code,
                                color = if (selectedBaseBranch.isNotBlank()) colors.textPrimary else colors.textHint,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Icon(
                                painter = painterResource(id = EditorUiR.drawable.ic_chevron_right),
                                contentDescription = null,
                                tint = colors.textSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(20.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        VCodeTextButton(
                            text = stringResource(EditorUiR.string.vcode_action_cancel),
                            onClick = onDismiss,
                            contentColor = colors.textSecondary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        VCodePrimaryButton(
                            text = stringResource(R.string.vcode_create_branch_btn),
                            onClick = { submitForm() },
                            useTextButtonTypography = true
                        )
                    }
                }
            } else {
                val filtered = remember(branches, branchSearchQuery) {
                    val q = branchSearchQuery.trim()
                    if (q.isEmpty()) branches else branches.filter { it.contains(q, ignoreCase = true) }
                }

                Column(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(role = Role.Button) {
                                        branchSearchQuery = ""
                                        showBranchPicker = false
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    painter = painterResource(id = EditorUiR.drawable.ic_chevron_left),
                                    contentDescription = stringResource(EditorUiR.string.vcode_action_cancel),
                                    tint = colors.textPrimary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.vcode_select_base_branch),
                                style = typography.modalTitle,
                                color = colors.textPrimary
                            )
                        }
                    }

                    if (branches.size > 6) {
                        Spacer(modifier = Modifier.height(12.dp))
                        VCodeTextField(
                            value = branchSearchQuery,
                            onValueChange = { branchSearchQuery = it },
                            placeholder = stringResource(R.string.vcode_search_branches),
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            leadingContent = {
                                Icon(
                                    painter = painterResource(id = EditorUiR.drawable.ic_magnifying_glass),
                                    contentDescription = null,
                                    tint = colors.textHint,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            trailingContent = if (branchSearchQuery.isNotEmpty()) {
                                {
                                    Box(
                                        modifier = Modifier
                                            .size(22.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable(role = Role.Button) { branchSearchQuery = "" },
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

                    Spacer(modifier = Modifier.height(12.dp))

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 300.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(filtered, key = { it }) { branch ->
                            val isSelected = branch == selectedBaseBranch
                            val bgColor = if (isSelected) colors.primaryContainer else colors.bgCard
                            val borderColor = if (isSelected) colors.accentPrimary else colors.divider
                            val textColor = if (isSelected) colors.onPrimaryContainer else colors.textPrimary

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(bgColor)
                                    .border(1.dp, borderColor, RoundedCornerShape(12.dp))
                                    .clickable(role = Role.Button) {
                                        selectedBaseBranch = branch
                                        branchSearchQuery = ""
                                        showBranchPicker = false
                                    }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = branch,
                                    style = typography.code,
                                    color = textColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                if (isSelected) {
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Icon(
                                        painter = painterResource(id = R.drawable.ic_check),
                                        contentDescription = null,
                                        tint = colors.accentPrimary,
                                        modifier = Modifier.size(18.dp)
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
