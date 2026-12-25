package com.cocode.vcode.ide.ui.sheets.git

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.rememberNestedScrollInteropConnection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.fragment.app.FragmentManager
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.data.git.GitHubAuthSessionManager
import com.cocode.vcode.ide.data.git.GitHubAuthState
import com.cocode.vcode.ide.ui.settings.components.VCodeDangerButton
import com.cocode.vcode.ide.ui.settings.components.VCodePrimaryButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextButton
import com.cocode.vcode.ide.ui.settings.components.VCodeTextField
import com.cocode.vcode.ide.ui.sheets.BaseBottomSheetDialogFragment
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import kotlinx.coroutines.delay
import com.cocode.vcode.ide.editor.ui.R as EditorUiR

/**
 * Compose-backed bottom sheet for GitHub OAuth Device Flow authentication and account status.
 * Delegates session state and polling to [GitHubAuthSessionManager] so authorization survives
 * configuration changes and Android process death while the user signs in via Chrome.
 */
class GitHubLoginBottomSheet : BaseBottomSheetDialogFragment() {

    fun interface OnGitHubAuthListener {
        fun onAuthChanged(isConnected: Boolean, username: String?)
    }

    private var authListener: OnGitHubAuthListener? = null
    private var hadActiveAuthFlowInSheet = false

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        // Device flow works with or without notification permission.
    }

    fun setOnGitHubAuthListener(listener: OnGitHubAuthListener?) {
        this.authListener = listener
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VCodeTheme {
                    val authState by GitHubAuthSessionManager.state.collectAsState()

                    LaunchedEffect(authState) {
                        when (val current = authState) {
                            is GitHubAuthState.RequestingCode,
                            is GitHubAuthState.WaitingForAuthorization -> {
                                hadActiveAuthFlowInSheet = true
                            }

                            is GitHubAuthState.LoggedIn -> {
                                if (hadActiveAuthFlowInSheet) {
                                    hadActiveAuthFlowInSheet = false
                                    notifyAuthResult(isConnected = true, username = current.username)
                                }
                            }

                            is GitHubAuthState.LoggedOut -> Unit
                        }
                    }

                    GitHubLoginSheetContent(
                        authState = authState,
                        onStartAuth = {
                            hadActiveAuthFlowInSheet = true
                            GitHubAuthSessionManager.startAuthorization(requireContext())
                        },
                        onSignInWithPat = { pat, callback ->
                            hadActiveAuthFlowInSheet = true
                            GitHubAuthSessionManager.signInWithPat(requireContext(), pat) { ok, err ->
                                callback(ok, err)
                                if (!ok) hadActiveAuthFlowInSheet = false
                            }
                        },
                        onCancelAuth = {
                            hadActiveAuthFlowInSheet = false
                            GitHubAuthSessionManager.cancelAuthorization(requireContext())
                            dismiss()
                        },
                        onOpenGitHub = { userCode, uri ->
                            copyCodeToClipboard(requireContext(), userCode, showToast = false)
                            GitHubAuthSessionManager.openVerificationUrl(requireContext(), uri)
                        },
                        onDisconnect = {
                            val disconnected = GitHubAuthSessionManager.disconnect(requireContext())
                            if (disconnected) {
                                Toast.makeText(
                                    requireContext(),
                                    R.string.vcode_github_disconnected,
                                    Toast.LENGTH_SHORT
                                ).show()
                                notifyAuthResult(isConnected = false, username = null)
                            } else {
                                Toast.makeText(
                                    requireContext(),
                                    R.string.vcode_github_disconnect_failed,
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        onDismiss = { dismiss() }
                    )
                }
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                requireContext(),
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        GitHubAuthSessionManager.resumePendingAuthIfNeeded(requireContext())
    }

    private fun notifyAuthResult(isConnected: Boolean, username: String?) {
        if (isAdded) {
            parentFragmentManager.setFragmentResult(
                REQUEST_KEY,
                bundleOf(
                    RESULT_CONNECTED to isConnected,
                    RESULT_USERNAME to username
                )
            )
        }
        authListener?.onAuthChanged(isConnected, username)
    }

    companion object {
        const val TAG = "GitHubLoginBottomSheet"
        const val REQUEST_KEY = "vcode_github_login_result"
        const val RESULT_CONNECTED = "connected"
        const val RESULT_USERNAME = "username"

        @JvmStatic
        fun newInstance(): GitHubLoginBottomSheet = GitHubLoginBottomSheet()

        @JvmStatic
        @JvmOverloads
        fun show(
            manager: FragmentManager,
            listener: OnGitHubAuthListener? = null
        ) {
            val existing = manager.findFragmentByTag(TAG) as? GitHubLoginBottomSheet
            if (existing != null) {
                existing.setOnGitHubAuthListener(listener)
                return
            }
            newInstance().apply {
                setOnGitHubAuthListener(listener)
                show(manager, TAG)
            }
        }
    }
}

private fun copyCodeToClipboard(context: Context, userCode: String, showToast: Boolean) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText("GitHub Device Code", userCode))
    if (showToast) {
        Toast.makeText(context, R.string.vcode_github_code_copied, Toast.LENGTH_SHORT).show()
    }
}

@Composable
private fun GitHubLoginSheetContent(
    authState: GitHubAuthState,
    onStartAuth: () -> Unit,
    onSignInWithPat: (String, (Boolean, String?) -> Unit) -> Unit,
    onCancelAuth: () -> Unit,
    onOpenGitHub: (userCode: String, uri: String) -> Unit,
    onDisconnect: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    var lastAutoCopiedCode by rememberSaveable { mutableStateOf<String?>(null) }
    var copiedBadgeVisible by remember { mutableStateOf(false) }

    LaunchedEffect(authState) {
        if (authState is GitHubAuthState.WaitingForAuthorization && authState.userCode != lastAutoCopiedCode) {
            lastAutoCopiedCode = authState.userCode
            copyCodeToClipboard(context, authState.userCode, showToast = false)
            copiedBadgeVisible = true
        }
    }

    LaunchedEffect(copiedBadgeVisible) {
        if (copiedBadgeVisible) {
            delay(2000)
            copiedBadgeVisible = false
        }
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

        AnimatedContent(
            targetState = authState,
            contentKey = { it::class },
            transitionSpec = { fadeIn().togetherWith(fadeOut()) },
            label = "github_login_sheet_state"
        ) { state ->
            when (state) {
                is GitHubAuthState.LoggedOut -> LoggedOutContent(
                    errorMessage = state.errorMessage,
                    onStartAuth = onStartAuth,
                    onSignInWithPat = onSignInWithPat,
                    onDismiss = onDismiss
                )

                is GitHubAuthState.RequestingCode -> RequestingCodeContent(
                    onCancelAuth = onCancelAuth
                )

                is GitHubAuthState.WaitingForAuthorization -> WaitingForAuthContent(
                    state = state,
                    copiedBadgeVisible = copiedBadgeVisible,
                    onCopyCode = {
                        copyCodeToClipboard(context, state.userCode, showToast = true)
                        copiedBadgeVisible = true
                    },
                    onOpenGitHub = { onOpenGitHub(state.userCode, state.verificationUri) },
                    onCancelAuth = onCancelAuth
                )

                is GitHubAuthState.LoggedIn -> LoggedInContent(
                    username = state.username,
                    onDisconnect = onDisconnect,
                    onDismiss = onDismiss
                )
            }
        }
    }
}

@Composable
private fun LoggedOutContent(
    errorMessage: String?,
    onStartAuth: () -> Unit,
    onSignInWithPat: (String, (Boolean, String?) -> Unit) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    var selectedTab by rememberSaveable { mutableStateOf(0) } // 0 = Device Code, 1 = PAT
    var patValue by remember { mutableStateOf("") }
    var patVisible by remember { mutableStateOf(false) }
    var isValidatingPat by remember { mutableStateOf(false) }
    var patError by remember { mutableStateOf<String?>(null) }

    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.vcode_connect_your_github),
            style = typography.modalTitle,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = stringResource(
                if (selectedTab == 0) R.string.vcode_github_device_flow_instructions
                else R.string.vcode_github_pat_scopes_hint
            ),
            style = typography.description,
            color = colors.textSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(
                stringResource(R.string.vcode_github_tab_device_code),
                stringResource(R.string.vcode_github_tab_pat)
            ).forEachIndexed { index, label ->
                val selected = selectedTab == index
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(enabled = !isValidatingPat, role = Role.Tab) {
                            selectedTab = index
                            patError = null
                        },
                    shape = RoundedCornerShape(10.dp),
                    color = if (selected) colors.primaryContainer else colors.bgCard,
                    border = BorderStroke(
                        1.dp,
                        if (selected) colors.accentPrimary.copy(alpha = 0.45f) else colors.divider
                    ),
                    shadowElevation = 0.dp
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            style = typography.button.copy(
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                            ),
                            color = if (selected) colors.onPrimaryContainer else colors.textSecondary,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        val displayError = if (selectedTab == 1) patError ?: errorMessage else errorMessage
        if (!displayError.isNullOrBlank()) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.accentError.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, colors.accentError.copy(alpha = 0.25f)),
                shadowElevation = 0.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        painter = painterResource(EditorUiR.drawable.ic_error),
                        contentDescription = null,
                        tint = colors.accentError,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = displayError,
                        style = typography.description,
                        color = colors.accentError,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            Spacer(modifier = Modifier.height(14.dp))
        }

        if (selectedTab == 0) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = colors.bgCard,
                border = BorderStroke(1.dp, colors.divider),
                shadowElevation = 0.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_github),
                        contentDescription = null,
                        tint = colors.textPrimary,
                        modifier = Modifier.size(36.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.vcode_github_account),
                            style = typography.rowTitle,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = stringResource(R.string.vcode_github_device_flow_overview),
                            style = typography.description,
                            color = colors.textSecondary
                        )
                    }
                }
            }
        } else {
            Text(
                text = stringResource(R.string.vcode_github_pat_label),
                style = typography.fieldLabel,
                color = colors.textSecondary
            )
            Spacer(modifier = Modifier.height(6.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = colors.bgCard,
                border = BorderStroke(1.dp, if (patError != null) colors.accentError else colors.outline),
                shadowElevation = 0.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .padding(start = 14.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (patValue.isEmpty()) {
                            Text(
                                text = stringResource(R.string.vcode_github_pat_hint),
                                style = typography.codeSmall,
                                color = colors.textHint,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        BasicTextField(
                            value = patValue,
                            onValueChange = { updated ->
                                if (!isValidatingPat) {
                                    patValue = updated
                                    patError = null
                                }
                            },
                            singleLine = true,
                            textStyle = typography.codeSmall.copy(color = colors.textPrimary),
                            cursorBrush = SolidColor(colors.accentPrimary),
                            visualTransformation = if (patVisible) VisualTransformation.None else PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(role = Role.Button) { patVisible = !patVisible },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_lock),
                            contentDescription = null,
                            tint = if (patVisible) colors.accentPrimary else colors.textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End
        ) {
            VCodeTextButton(
                text = stringResource(R.string.vcode_customize_symbols_cancel),
                onClick = onDismiss
            )
            Spacer(modifier = Modifier.width(8.dp))
            if (selectedTab == 0) {
                VCodePrimaryButton(
                    text = stringResource(R.string.vcode_connect_github),
                    onClick = onStartAuth,
                    useTextButtonTypography = true
                )
            } else {
                VCodePrimaryButton(
                    text = if (isValidatingPat) stringResource(R.string.vcode_working)
                    else stringResource(R.string.vcode_github_pat_connect_btn),
                    enabled = !isValidatingPat && patValue.isNotBlank(),
                    onClick = {
                        isValidatingPat = true
                        patError = null
                        onSignInWithPat(patValue) { ok, err ->
                            isValidatingPat = false
                            if (!ok) patError = err
                        }
                    },
                    useTextButtonTypography = true
                )
            }
        }
    }
}

@Composable
private fun RequestingCodeContent(
    onCancelAuth: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.vcode_connect_your_github),
            style = typography.modalTitle,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = stringResource(R.string.vcode_requesting_device_code),
            style = typography.description,
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        Spacer(modifier = Modifier.height(12.dp))

        Surface(
            shape = RoundedCornerShape(16.dp),
            color = colors.bgCard,
            border = BorderStroke(1.dp, colors.divider),
            shadowElevation = 0.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(36.dp),
                    color = colors.accentPrimary,
                    trackColor = colors.divider,
                    strokeWidth = 3.dp
                )
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = stringResource(R.string.vcode_requesting_device_code),
                    style = typography.description,
                    color = colors.textSecondary
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End
        ) {
            VCodeTextButton(
                text = stringResource(R.string.vcode_customize_symbols_cancel),
                onClick = onCancelAuth
            )
        }
    }
}

@Composable
private fun WaitingForAuthContent(
    state: GitHubAuthState.WaitingForAuthorization,
    copiedBadgeVisible: Boolean,
    onCopyCode: () -> Unit,
    onOpenGitHub: () -> Unit,
    onCancelAuth: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.vcode_enter_code_on_github),
            style = typography.modalTitle,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = stringResource(R.string.vcode_github_code_copied_paste_hint),
            style = typography.description,
            color = colors.textSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )

        Spacer(modifier = Modifier.height(12.dp))

        Surface(
            shape = RoundedCornerShape(16.dp),
            color = colors.bgCard,
            border = BorderStroke(1.dp, colors.divider),
            shadowElevation = 0.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
            ) {
                Text(
                    text = stringResource(R.string.vcode_github_device_code_label),
                    style = typography.fieldLabel,
                    color = colors.textSecondary
                )

                Spacer(modifier = Modifier.height(8.dp))

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.bgSurface,
                    border = BorderStroke(1.dp, colors.divider),
                    shadowElevation = 0.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SelectionContainer(modifier = Modifier.weight(1f)) {
                            Text(
                                text = state.userCode,
                                style = typography.screenTitle.copy(
                                    fontFamily = typography.codeFontFamily,
                                    letterSpacing = typography.sectionHeader.letterSpacing
                                ),
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        if (copiedBadgeVisible) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = colors.primaryContainer,
                                shadowElevation = 0.dp,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable(onClick = onCopyCode)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_check),
                                        contentDescription = null,
                                        tint = colors.onPrimaryContainer,
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = stringResource(R.string.vcode_copied_short),
                                        style = typography.badge,
                                        color = colors.onPrimaryContainer
                                    )
                                }
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(onClick = onCopyCode),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    painter = painterResource(EditorUiR.drawable.ic_copy),
                                    contentDescription = stringResource(R.string.vcode_github_action_copy_code),
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = colors.accentPrimary,
                        trackColor = colors.divider,
                        strokeWidth = 2.dp
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = state.statusMessage,
                        style = typography.description,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))

                Text(
                    text = stringResource(R.string.vcode_github_return_auto_complete),
                    style = typography.description,
                    color = colors.textHint
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End
        ) {
            VCodeTextButton(
                text = stringResource(R.string.vcode_customize_symbols_cancel),
                onClick = onCancelAuth
            )
            Spacer(modifier = Modifier.width(8.dp))
            VCodePrimaryButton(
                text = stringResource(R.string.vcode_github_action_open_page),
                onClick = onOpenGitHub,
                useTextButtonTypography = true
            )
        }
    }
}

@Composable
private fun LoggedInContent(
    username: String,
    onDisconnect: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.vcode_github_account),
            style = typography.modalTitle,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = stringResource(R.string.vcode_github_connected_subtitle),
            style = typography.description,
            color = colors.textSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )

        Spacer(modifier = Modifier.height(12.dp))

        Surface(
            shape = RoundedCornerShape(16.dp),
            color = colors.bgCard,
            border = BorderStroke(1.dp, colors.divider),
            shadowElevation = 0.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_github),
                    contentDescription = null,
                    tint = colors.textPrimary,
                    modifier = Modifier.size(32.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.vcode_github_account),
                        style = typography.rowTitle,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "@$username",
                        style = typography.codeSmall,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End
        ) {
            VCodeTextButton(
                text = stringResource(R.string.vcode_close),
                onClick = onDismiss
            )
            Spacer(modifier = Modifier.width(8.dp))
            VCodeDangerButton(
                text = stringResource(R.string.vcode_disconnect),
                onClick = onDisconnect,
                useTextButtonTypography = true
            )
        }
    }
}
