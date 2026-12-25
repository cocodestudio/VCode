package com.cocode.vcode.ide.ui.git.compose

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cocode.vcode.ide.R
import com.cocode.vcode.ide.git.github.GitHubProfile
import com.cocode.vcode.ide.ui.settings.components.VCodeTonalButton
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import com.cocode.vcode.ide.editor.ui.R as EditorUiR

private val GitHubCardShape = RoundedCornerShape(16.dp)
private val ActionTileShape = RoundedCornerShape(12.dp)
private val IconTileShape = RoundedCornerShape(10.dp)

/**
 * Compact GitHub integration card: shows a single-row Link prompt when signed out,
 * or an account header row (opening [GitHubAccountSheet]) above Hub and Gists action tiles.
 */
@Composable
internal fun GitRemoteGitHubCard(
    isLinked: Boolean,
    username: String,
    profile: GitHubProfile?,
    hasGitHubRemote: Boolean,
    enabled: Boolean,
    onLinkClick: () -> Unit,
    onOpenAccountSheet: () -> Unit,
    onOpenHub: () -> Unit,
    onOpenGists: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val displayName = profile?.login?.ifBlank { username } ?: username

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = GitHubCardShape,
        color = colors.bgCard,
        border = BorderStroke(1.dp, colors.divider),
        tonalElevation = 0.dp
    ) {
        if (!isLinked) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(IconTileShape)
                        .background(colors.bgElevated),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_github),
                        contentDescription = null,
                        tint = colors.textPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.vcode_github_account),
                        style = typography.rowTitle.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = stringResource(R.string.vcode_git_github_subtitle_signed_out),
                        style = typography.description,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                VCodeTonalButton(
                    text = stringResource(R.string.vcode_git_link_short),
                    onClick = onLinkClick,
                    enabled = enabled,
                    useTextButtonTypography = true
                )
            }
        } else {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 56.dp)
                        .clickable(role = Role.Button, onClick = onOpenAccountSheet)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(colors.primaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = displayName.firstOrNull()?.uppercaseChar()?.toString() ?: "G",
                            style = typography.button.copy(fontWeight = FontWeight.Bold),
                            color = colors.onPrimaryContainer
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (displayName.isNotBlank()) "@$displayName"
                            else stringResource(R.string.vcode_github_account),
                            style = typography.rowTitle.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (profile != null) {
                                stringResource(
                                    R.string.vcode_git_github_repo_count_short,
                                    profile.publicRepos + profile.totalPrivateRepos
                                )
                            } else {
                                stringResource(R.string.vcode_git_github_account_subtitle)
                            },
                            style = typography.description,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Icon(
                        painter = painterResource(id = EditorUiR.drawable.ic_chevron_right),
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(14.dp)
                    )
                }

                HorizontalDivider(thickness = 1.dp, color = colors.divider)

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (hasGitHubRemote) {
                        GitHubActionTile(
                            iconRes = R.drawable.ic_github,
                            title = stringResource(R.string.vcode_git_github_hub_title),
                            subtitle = stringResource(R.string.vcode_git_github_hub_subtitle),
                            enabled = enabled,
                            onClick = onOpenHub,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    GitHubActionTile(
                        iconRes = R.drawable.ic_code_branch,
                        title = stringResource(R.string.vcode_github_gists_btn),
                        subtitle = stringResource(R.string.vcode_git_github_gists_subtitle),
                        enabled = enabled,
                        onClick = onOpenGists,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun GitHubActionTile(
    @DrawableRes iconRes: Int,
    title: String,
    subtitle: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    Surface(
        modifier = modifier
            .clip(ActionTileShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        shape = ActionTileShape,
        color = colors.bgElevated,
        border = BorderStroke(1.dp, colors.divider),
        tonalElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp)
        ) {
            Icon(
                painter = painterResource(id = iconRes),
                contentDescription = null,
                tint = if (enabled) colors.accentPrimary else colors.textHint,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = title,
                style = typography.rowTitle.copy(fontWeight = FontWeight.SemiBold),
                color = if (enabled) colors.textPrimary else colors.textHint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = typography.badge,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
