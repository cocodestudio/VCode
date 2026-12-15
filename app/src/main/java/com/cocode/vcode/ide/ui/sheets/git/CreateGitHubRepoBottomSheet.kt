package com.cocode.vcode.ide.ui.sheets.git

import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.rememberNestedScrollInteropConnection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentManager
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.editor.ui.R as EditorUiR
import com.cocode.vcode.ide.ui.settings.components.VCodePrimaryButton
import com.cocode.vcode.ide.ui.settings.components.VCodeSwitch
import com.cocode.vcode.ide.ui.settings.components.VCodeTextButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextField
import com.cocode.vcode.ide.ui.sheets.BaseBottomSheetDialogFragment
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import com.google.android.material.bottomsheet.BottomSheetDialog
import kotlinx.coroutines.delay

/**
 * Compose bottom sheet for creating a new GitHub repository and pushing the local project.
 */
class CreateGitHubRepoBottomSheet : BaseBottomSheetDialogFragment() {

    fun interface CreateRepoListener {
        fun onPublish(name: String, desc: String, isPrivate: Boolean)
    }

    private var listener: CreateRepoListener? = null

    fun setListener(listener: CreateRepoListener?): CreateGitHubRepoBottomSheet {
        this.listener = listener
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
        val initialProjectName = arguments?.getString(ARG_PROJECT_NAME).orEmpty()

        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VCodeTheme {
                    CreateGitHubRepoSheetContent(
                        initialProjectName = initialProjectName,
                        onDismiss = { dismiss() },
                        onPublish = { name, desc, isPrivate ->
                            val result = Bundle().apply {
                                putString(RESULT_REPO_NAME, name)
                                putString(RESULT_REPO_DESC, desc)
                                putBoolean(RESULT_IS_PRIVATE, isPrivate)
                            }
                            parentFragmentManager.setFragmentResult(REQUEST_KEY, result)
                            listener?.onPublish(name, desc, isPrivate)
                            dismiss()
                        }
                    )
                }
            }
        }
    }

    companion object {
        private const val TAG = "CreateGitHubRepoBottomSheet"
        private const val ARG_PROJECT_NAME = "arg_project_name"
        const val REQUEST_KEY = "create_github_repo_request"
        const val RESULT_REPO_NAME = "result_repo_name"
        const val RESULT_REPO_DESC = "result_repo_desc"
        const val RESULT_IS_PRIVATE = "result_is_private"

        @JvmStatic
        fun newInstance(projectName: String?): CreateGitHubRepoBottomSheet {
            return CreateGitHubRepoBottomSheet().apply {
                arguments = Bundle().apply {
                    putString(ARG_PROJECT_NAME, projectName.orEmpty())
                }
            }
        }

        @JvmStatic
        fun show(manager: FragmentManager, projectName: String?, listener: CreateRepoListener?) {
            newInstance(projectName)
                .setListener(listener)
                .show(manager, TAG)
        }
    }
}

@Composable
private fun CreateGitHubRepoSheetContent(
    initialProjectName: String,
    onDismiss: () -> Unit,
    onPublish: (name: String, desc: String, isPrivate: Boolean) -> Unit
) {
    val context = LocalContext.current
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val keyboardController = LocalSoftwareKeyboardController.current

    var repoName by rememberSaveable(initialProjectName) { mutableStateOf(initialProjectName) }
    var description by rememberSaveable { mutableStateOf("") }
    var isPrivate by rememberSaveable { mutableStateOf(true) }
    var nameError by rememberSaveable { mutableStateOf<String?>(null) }

    val nameFocusRequester = remember { FocusRequester() }
    val descFocusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        delay(80)
        nameFocusRequester.requestFocus()
        keyboardController?.show()
    }

    fun submitForm() {
        val trimmedName = repoName.trim()
        if (trimmedName.isEmpty()) {
            nameError = context.getString(R.string.vcode_repo_name_required)
            nameFocusRequester.requestFocus()
            return
        }
        keyboardController?.hide()
        onPublish(trimmedName, description.trim(), isPrivate)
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

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_github),
                contentDescription = null,
                tint = colors.textPrimary,
                modifier = Modifier.size(28.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.vcode_create_github_repo),
                    style = typography.dialogTitle,
                    color = colors.textPrimary
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = stringResource(R.string.vcode_create_a_repository_desc),
                    style = typography.description,
                    color = colors.textSecondary
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        VCodeTextField(
            value = repoName,
            onValueChange = {
                repoName = it
                if (nameError != null) nameError = null
            },
            label = stringResource(R.string.vcode_repository_name_label),
            placeholder = stringResource(R.string.e_g_my_awesome_project),
            errorText = nameError,
            monospace = true,
            singleLine = true,
            modifier = Modifier.focusRequester(nameFocusRequester),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Text,
                imeAction = ImeAction.Next
            ),
            keyboardActions = KeyboardActions(onNext = { descFocusRequester.requestFocus() })
        )

        Spacer(modifier = Modifier.height(14.dp))

        VCodeTextField(
            value = description,
            onValueChange = { description = it },
            label = stringResource(R.string.vcode_description_label),
            placeholder = stringResource(R.string.e_g_this_is_my_awesome_creation),
            singleLine = true,
            modifier = Modifier.focusRequester(descFocusRequester),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Text,
                imeAction = ImeAction.Done
            ),
            keyboardActions = KeyboardActions(onDone = { submitForm() })
        )

        Spacer(modifier = Modifier.height(16.dp))

        Surface(
            shape = RoundedCornerShape(14.dp),
            color = colors.bgCard,
            border = BorderStroke(1.dp, colors.divider),
            shadowElevation = 0.dp,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .clickable(role = Role.Switch) { isPrivate = !isPrivate }
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_lock),
                    contentDescription = null,
                    tint = colors.accentPrimary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.vcode_private_repository),
                        style = typography.rowTitle,
                        color = colors.textPrimary
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = stringResource(R.string.vcode_creates_private_repo_desc),
                        style = typography.description,
                        color = colors.textSecondary
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                VCodeSwitch(
                    checked = isPrivate,
                    onCheckedChange = { isPrivate = it }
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
                text = stringResource(R.string.vcode_publish_btn),
                onClick = { submitForm() },
                useTextButtonTypography = true
            )
        }
    }
}
