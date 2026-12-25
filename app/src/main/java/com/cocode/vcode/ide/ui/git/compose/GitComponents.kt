package com.cocode.vcode.ide.ui.git.compose

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.git.model.GitFileItem
import com.cocode.vcode.ide.ui.settings.components.VCodePrimaryButton
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import com.cocode.vcode.ide.editor.ui.R as EditorUiR

private val BadgeShape = RoundedCornerShape(6.dp)
private val CardShape = RoundedCornerShape(16.dp)
private val PillShape = RoundedCornerShape(8.dp)
private val BannerShape = RoundedCornerShape(12.dp)
private val SearchShape = RoundedCornerShape(12.dp)

/**
 * Bridges a [LiveData] stream into Compose state without adding `runtime-livedata` to Gradle.
 */
@Composable
fun <T> LiveData<T>.observeAsComposeState(initial: T): State<T> {
    val lifecycleOwner = LocalLifecycleOwner.current
    val state = remember(this) { mutableStateOf(value ?: initial) }
    DisposableEffect(this, lifecycleOwner) {
        val observer = Observer<T> { updated ->
            state.value = updated
        }
        observe(lifecycleOwner, observer)
        onDispose { removeObserver(observer) }
    }
    return state
}

/**
 * Resolves the semantic accent color for a single-letter Git status code using theme tokens
 * and `vcode_git_*` color resources so Light and Dark contrast both stay readable.
 */
@Composable
fun gitStatusColor(statusCode: String, isStaged: Boolean): Color {
    return when (GitUiLogic.classifyGitStatus(statusCode, isStaged)) {
        GitStatusKind.CONFLICTED -> VCodeTheme.colors.accentError
        GitStatusKind.ADDED -> colorResource(EditorUiR.color.vcode_git_staged_color)
        GitStatusKind.DELETED -> colorResource(EditorUiR.color.vcode_git_deleted_color)
        GitStatusKind.UNTRACKED -> colorResource(EditorUiR.color.vcode_git_untracked_color)
        GitStatusKind.RENAMED -> VCodeTheme.colors.accentPrimary
        GitStatusKind.MODIFIED -> colorResource(EditorUiR.color.vcode_git_modified_color)
    }
}

/**
 * Compact 24dp tonal status badge using a tinted background, 1dp border, and high-contrast
 * foreground glyph so amber/modified badges remain legible in Light mode too.
 */
@Composable
fun GitStatusBadge(
    statusCode: String,
    isStaged: Boolean,
    modifier: Modifier = Modifier
) {
    val color = gitStatusColor(statusCode = statusCode, isStaged = isStaged)
    val label = statusCode.trim().ifEmpty { "M" }.take(1).uppercase()

    Box(
        modifier = modifier
            .size(24.dp)
            .clip(BadgeShape)
            .background(color.copy(alpha = 0.16f))
            .border(width = 1.dp, color = color.copy(alpha = 0.35f), shape = BadgeShape),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = VCodeTheme.typography.codeBadge.copy(fontWeight = FontWeight.Bold),
            color = color,
            maxLines = 1
        )
    }
}

/**
 * Collapsible 16dp card container for grouped Git lists (Staged, Changes, Untracked, Conflicted).
 */
@Composable
fun GitSectionCard(
    title: String,
    count: Int,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    modifier: Modifier = Modifier,
    accentColor: Color? = null,
    headerActions: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = tween(durationMillis = 180),
        label = "gitSectionChevron"
    )
    val titleColor = accentColor ?: colors.textPrimary
    val strokeColor = accentColor?.copy(alpha = 0.4f) ?: colors.divider

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = CardShape,
        color = colors.bgCard,
        border = BorderStroke(1.dp, strokeColor),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 46.dp)
                    .clickable(role = Role.Button, onClick = onToggleExpanded)
                    .padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    painter = painterResource(id = EditorUiR.drawable.ic_chevron_right),
                    contentDescription = stringResource(
                        if (expanded) R.string.vcode_git_collapse_section
                        else R.string.vcode_git_expand_section
                    ),
                    tint = accentColor ?: colors.textSecondary,
                    modifier = Modifier
                        .size(14.dp)
                        .rotate(chevronRotation)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = title,
                    style = typography.rowTitle.copy(fontWeight = FontWeight.SemiBold),
                    color = titleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .clip(BadgeShape)
                        .background(
                            (accentColor ?: colors.textSecondary).copy(alpha = 0.14f)
                        )
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = count.toString(),
                        style = typography.codeBadge,
                        color = accentColor ?: colors.textSecondary,
                        maxLines = 1
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                if (headerActions != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        content = headerActions
                    )
                }
            }

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(animationSpec = tween(180)) + fadeIn(tween(140)),
                exit = shrinkVertically(animationSpec = tween(160)) + fadeOut(tween(120))
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(thickness = 1.dp, color = colors.divider)
                    content()
                }
            }
        }
    }
}

/**
 * Persistent top banner shown during active rebase/merge/cherry-pick/revert states,
 * detached HEAD, or stale `.git/index.lock` detection.
 */
@Composable
fun GitRepoStateBanner(
    state: com.cocode.vcode.ide.git.model.RepoStateInfo,
    onContinueRebase: () -> Unit,
    onSkipRebase: () -> Unit,
    onAbortState: () -> Unit,
    onOpenConflicts: () -> Unit,
    onCreateBranch: () -> Unit,
    onUnlockIndex: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (state.state != com.cocode.vcode.ide.git.model.RepoStateInfo.RepoState.SAFE) {
            val labelRes = when (state.state) {
                com.cocode.vcode.ide.git.model.RepoStateInfo.RepoState.REBASING -> R.string.vcode_git_state_rebasing
                com.cocode.vcode.ide.git.model.RepoStateInfo.RepoState.MERGING -> R.string.vcode_git_state_merging
                com.cocode.vcode.ide.git.model.RepoStateInfo.RepoState.CHERRY_PICKING -> R.string.vcode_git_state_cherry_picking
                com.cocode.vcode.ide.git.model.RepoStateInfo.RepoState.REVERTING -> R.string.vcode_git_state_reverting
                else -> R.string.vcode_git_state_bisecting
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = CardShape,
                color = colors.accentWarning.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, colors.accentWarning.copy(alpha = 0.45f)),
                tonalElevation = 0.dp
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            painter = painterResource(id = EditorUiR.drawable.ic_triangle_exclamation),
                            contentDescription = null,
                            tint = colors.accentWarning,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(labelRes),
                            style = typography.rowTitle.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (state.state == com.cocode.vcode.ide.git.model.RepoStateInfo.RepoState.REBASING) {
                            GitHeaderTextAction(
                                text = stringResource(R.string.vcode_git_state_continue),
                                onClick = onContinueRebase,
                                contentColor = colors.accentPrimary
                            )
                            GitHeaderTextAction(
                                text = stringResource(R.string.vcode_git_state_skip),
                                onClick = onSkipRebase,
                                contentColor = colors.textPrimary
                            )
                            GitHeaderTextAction(
                                text = stringResource(R.string.vcode_git_state_abort),
                                onClick = onAbortState,
                                contentColor = colors.accentError
                            )
                        } else {
                            GitHeaderTextAction(
                                text = stringResource(R.string.vcode_git_state_conflicts),
                                onClick = onOpenConflicts,
                                contentColor = colors.accentPrimary
                            )
                            GitHeaderTextAction(
                                text = stringResource(R.string.vcode_git_state_abort),
                                onClick = onAbortState,
                                contentColor = colors.accentError
                            )
                        }
                    }
                }
            }
        } else if (state.isDetachedHead) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = CardShape,
                color = colors.bgCard,
                border = BorderStroke(1.dp, colors.accentPrimary.copy(alpha = 0.4f)),
                tonalElevation = 0.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_code_branch),
                        contentDescription = null,
                        tint = colors.accentPrimary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.vcode_git_state_detached_head, state.headShortSha),
                        style = typography.codeSmall.copy(fontWeight = FontWeight.Medium),
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    GitHeaderTextAction(
                        text = stringResource(R.string.vcode_git_state_create_branch),
                        onClick = onCreateBranch,
                        contentColor = colors.accentPrimary
                    )
                }
            }
        }

        if (state.hasIndexLock()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = CardShape,
                color = colors.accentError.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, colors.accentError.copy(alpha = 0.4f)),
                tonalElevation = 0.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        painter = painterResource(id = EditorUiR.drawable.ic_triangle_exclamation),
                        contentDescription = null,
                        tint = colors.accentError,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.vcode_git_index_lock_warning),
                        style = typography.description.copy(fontWeight = FontWeight.Medium),
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    GitHeaderTextAction(
                        text = stringResource(R.string.vcode_git_index_lock_unlock),
                        onClick = onUnlockIndex,
                        contentColor = colors.accentError
                    )
                }
            }
        }
    }
}

/**
 * Compact header text action (`40dp` touch height, tight horizontal padding) so labels like
 * "Stage All" stay flush with the card edge and leave room for "Untracked Files" on 360dp phones.
 */
@Composable
fun GitHeaderTextAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentColor: Color = VCodeTheme.colors.accentPrimary,
    enabled: Boolean = true
) {
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = 40.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = VCodeTheme.typography.textButton,
            color = if (enabled) contentColor else contentColor.copy(alpha = 0.4f),
            maxLines = 1
        )
    }
}

/**
 * Single modified/staged/untracked/conflicted file row with 40dp+ touch targets.
 */
@Composable
fun GitFileRow(
    item: GitFileItem,
    projectName: String,
    onFileClick: () -> Unit,
    onStageToggle: () -> Unit,
    modifier: Modifier = Modifier,
    onDiscardClick: (() -> Unit)? = null
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val displayPath = remember(item.path, projectName) {
        val rawPath = item.path.orEmpty()
        val slash = rawPath.lastIndexOf('/')
        if (slash > 0) {
            rawPath.substring(0, slash)
        } else if (projectName.isNotBlank()) {
            projectName
        } else {
            ""
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 52.dp)
            .clickable(onClick = onFileClick)
            .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        GitStatusBadge(statusCode = item.status.orEmpty(), isStaged = item.isStaged)
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.fileName.orEmpty(),
                style = typography.rowTitle,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (displayPath.isNotEmpty()) {
                Spacer(modifier = Modifier.height(1.dp))
                Text(
                    text = displayPath,
                    style = typography.codeSmall,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(modifier = Modifier.width(4.dp))
        if (!item.isStaged && onDiscardClick != null) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onDiscardClick),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_trash),
                    contentDescription = stringResource(R.string.vcode_git_action_discard),
                    tint = colors.accentError,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onStageToggle),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(
                    id = if (item.isStaged) R.drawable.ic_minus else R.drawable.ic_plus
                ),
                contentDescription = stringResource(
                    if (item.isStaged) R.string.vcode_git_action_unstage
                    else R.string.vcode_git_action_stage
                ),
                tint = if (item.isStaged) colors.accentError else colors.accentPrimary,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

/**
 * Compact 8dp-radius monospace pill for displaying the active branch name in headers and cards.
 */
@Composable
fun GitBranchPill(
    branchName: String,
    modifier: Modifier = Modifier,
    highlighted: Boolean = true,
    onClick: (() -> Unit)? = null
) {
    val colors = VCodeTheme.colors
    val containerColor = if (highlighted) colors.primaryContainer else colors.bgElevated
    val contentColor = if (highlighted) colors.onPrimaryContainer else colors.textPrimary
    val borderColor = if (highlighted) colors.accentPrimary.copy(alpha = 0.28f) else colors.outline

    Surface(
        modifier = modifier
            .clip(PillShape)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier),
        shape = PillShape,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_code_branch),
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(13.dp)
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = branchName,
                style = VCodeTheme.typography.codeBadge,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Compact ahead/behind counter pill (e.g. `↑2 ↓1`) for headers and remote status strips.
 */
@Composable
fun GitAheadBehindPill(
    ahead: Int,
    behind: Int,
    modifier: Modifier = Modifier
) {
    if (ahead <= 0 && behind <= 0) return
    val colors = VCodeTheme.colors
    Surface(
        modifier = modifier,
        shape = PillShape,
        color = colors.bgElevated,
        border = BorderStroke(1.dp, colors.outline),
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (ahead > 0) {
                Text(
                    text = "↑$ahead",
                    style = VCodeTheme.typography.codeBadge,
                    color = colors.accentSuccess,
                    maxLines = 1
                )
            }
            if (behind > 0) {
                Text(
                    text = "↓$behind",
                    style = VCodeTheme.typography.codeBadge,
                    color = colors.accentWarning,
                    maxLines = 1
                )
            }
        }
    }
}

/**
 * Prominent inline warning banner shown when merge/rebase conflicts need resolution.
 */
@Composable
fun GitConflictBanner(
    conflictCount: Int,
    onResolveClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val subtitle = if (conflictCount == 1) {
        stringResource(R.string.vcode_git_conflicts_banner_desc_one)
    } else {
        stringResource(R.string.vcode_git_conflicts_banner_desc, conflictCount)
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = BannerShape,
        color = colors.accentError.copy(alpha = 0.1f),
        border = BorderStroke(1.dp, colors.accentError.copy(alpha = 0.35f)),
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                painter = painterResource(id = EditorUiR.drawable.ic_triangle_exclamation),
                contentDescription = null,
                tint = colors.accentError,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.vcode_git_conflicts_banner_title),
                    style = typography.rowTitle.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.accentError,
                    maxLines = 1
                )
                Text(
                    text = subtitle,
                    style = typography.description,
                    color = colors.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            VCodePrimaryButton(
                text = stringResource(R.string.vcode_git_action_resolve),
                onClick = onResolveClick,
                useTextButtonTypography = true
            )
        }
    }
}

/**
 * 44dp rounded search input matching VCode's `SettingsSearchBar` spec with a 40dp clear button.
 */
@Composable
fun GitSearchField(
    query: String,
    placeholder: String,
    onQueryChange: (String) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    var isFocused by remember { mutableStateOf(false) }
    val borderColor by animateColorAsState(
        targetValue = if (isFocused) colors.accentPrimary else colors.outline,
        animationSpec = tween(durationMillis = 150),
        label = "gitSearchBorder"
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(SearchShape)
            .background(colors.bgCard)
            .border(1.dp, borderColor, SearchShape)
            .padding(start = 14.dp, end = if (query.isNotEmpty()) 2.dp else 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painter = painterResource(id = EditorUiR.drawable.ic_magnifying_glass),
            contentDescription = null,
            tint = if (isFocused) colors.accentPrimary else colors.textHint,
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.width(10.dp))
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterStart
        ) {
            if (query.isEmpty()) {
                Text(
                    text = placeholder,
                    style = typography.input,
                    color = colors.textHint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = typography.input.copy(color = colors.textPrimary),
                cursorBrush = SolidColor(colors.accentPrimary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { }),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { isFocused = it.isFocused }
            )
        }
        if (query.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onClear),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(id = EditorUiR.drawable.ic_xmark),
                    contentDescription = stringResource(R.string.vcode_git_clear_search),
                    tint = colors.textSecondary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}
