package com.cocode.vcode.ide.views.compose.diagnostic

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cocode.vcode.ide.editor.ui.R
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme

private val PILL_SHAPE = RoundedCornerShape(999.dp)

/**
 * Dynamic Diagnostic Pill rendered in Jetpack Compose with spring-morphing size,
 * peripheral severity border, rolling counters, and contextual Quick-Fix spark.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DiagnosticBarContent(
    state: DiagnosticBarState,
    onOpenProblems: () -> Unit,
    onQuickFixClick: () -> Unit,
    onJumpToNextProblem: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = VCodeTheme.colors
    val haptic = LocalHapticFeedback.current

    val targetBorderColor = when {
        state.isLoading -> colors.popupBorder
        state.errorCount > 0 -> colors.accentError.copy(alpha = 0.42f)
        state.warningCount > 0 -> colors.accentWarning.copy(alpha = 0.42f)
        state.isClean -> colors.accentSuccess.copy(alpha = 0.32f)
        else -> colors.popupBorder
    }
    val borderColor by animateColorAsState(
        targetValue = targetBorderColor,
        animationSpec = tween(durationMillis = 180),
        label = "diagnosticPillBorder"
    )

    Surface(
        modifier = modifier
            .testTag("diagnostic_bar_pill")
            .animateContentSize(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMediumLow
                )
            ),
        shape = PILL_SHAPE,
        color = colors.popupBackground,
        border = BorderStroke(1.dp, borderColor),
        shadowElevation = 0.dp,
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .clip(PILL_SHAPE)
                    .combinedClickable(
                        onClick = onOpenProblems,
                        onLongClick = if (state.totalProblems > 0) {
                            {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onJumpToNextProblem()
                            }
                        } else {
                            null
                        }
                    )
                    .padding(horizontal = 2.dp, vertical = 1.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                when {
                    state.isLoading -> {
                        Row(
                            modifier = Modifier.testTag("diagnostic_bar_loading"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(12.dp),
                                strokeWidth = 1.75.dp,
                                color = colors.accentPrimary
                            )
                            Text(
                                text = stringResource(R.string.vcode_analyzing),
                                color = colors.popupTextPrimary,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1
                            )
                        }
                    }

                    state.isClean -> {
                        Image(
                            painter = painterResource(R.drawable.ic_circle_check),
                            contentDescription = null,
                            modifier = Modifier
                                .size(14.dp)
                                .testTag("diagnostic_bar_clean"),
                            colorFilter = ColorFilter.tint(colors.accentSuccess)
                        )
                    }

                    else -> {
                        if (state.errorCount > 0) {
                            DiagnosticCounterBadge(
                                iconRes = R.drawable.ic_error,
                                count = state.errorCount,
                                tint = colors.accentError,
                                tag = "diagnostic_bar_errors"
                            )
                        }
                        if (state.warningCount > 0) {
                            DiagnosticCounterBadge(
                                iconRes = R.drawable.ic_triangle_exclamation,
                                count = state.warningCount,
                                tint = colors.accentWarning,
                                tag = "diagnostic_bar_warnings"
                            )
                        }
                        if (state.infoCount > 0) {
                            DiagnosticCounterBadge(
                                iconRes = R.drawable.ic_info,
                                count = state.infoCount,
                                tint = colors.accentPrimary,
                                tag = "diagnostic_bar_infos"
                            )
                        }
                    }
                }
            }

            AnimatedVisibility(visible = state.cursorQuickFixCount > 0) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .height(14.dp)
                            .background(colors.popupBorder)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .testTag("diagnostic_bar_quick_fix_spark")
                            .clip(PILL_SHAPE)
                            .clickable(onClick = onQuickFixClick)
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            painter = painterResource(R.drawable.ic_lightbulb),
                            contentDescription = null,
                            modifier = Modifier.size(13.dp),
                            colorFilter = ColorFilter.tint(colors.accentWarning)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DiagnosticCounterBadge(
    @DrawableRes iconRes: Int,
    count: Int,
    tint: Color,
    tag: String
) {
    Row(
        modifier = Modifier.testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Image(
            painter = painterResource(iconRes),
            contentDescription = null,
            modifier = Modifier.size(12.dp),
            colorFilter = ColorFilter.tint(tint)
        )
        AnimatedContent(
            targetState = count,
            transitionSpec = {
                (slideInVertically(animationSpec = tween(140)) { height -> height / 2 } + fadeIn(tween(140)))
                    .togetherWith(
                        slideOutVertically(animationSpec = tween(120)) { height -> -height / 2 } + fadeOut(tween(120))
                    )
            },
            label = "diagnosticCounter"
        ) { value ->
            Text(
                text = value.toString(),
                color = tint,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
    }
}
