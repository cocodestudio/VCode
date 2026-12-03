package com.cocode.vcode.ide.views.compose.popup

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Reusable cursor-anchored popup container providing bouncy spring-in / retract-out
 * motion, transparent outer headroom for shadow and overshoot, and consistent card styling.
 */
@Composable
fun BouncyPopupSurface(
    visible: Boolean,
    isAboveCursor: Boolean,
    animationsEnabled: Boolean,
    shape: Shape = RoundedCornerShape(10.dp),
    modifier: Modifier = Modifier,
    backgroundColor: Color? = null,
    onContentSizeChanged: ((widthPx: Int, heightPx: Int) -> Unit)? = null,
    onExitAnimationComplete: () -> Unit = {},
    content: @Composable () -> Unit
) {
    val colors = VCodeTheme.colors
    val density = LocalDensity.current
    val latestOnExitComplete by rememberUpdatedState(onExitAnimationComplete)

    val scale = remember {
        Animatable(if (animationsEnabled) PopupAnimationPolicy.ENTER_SCALE_START else 1f)
    }
    val alpha = remember { Animatable(if (animationsEnabled) 0f else 1f) }
    val translationY = remember { Animatable(0f) }

    val enterOffsetPx = with(density) {
        (if (isAboveCursor) PopupAnimationPolicy.ENTER_OFFSET_DP else -PopupAnimationPolicy.ENTER_OFFSET_DP).toPx()
    }
    val exitOffsetPx = with(density) {
        (if (isAboveCursor) PopupAnimationPolicy.EXIT_OFFSET_DP else -PopupAnimationPolicy.EXIT_OFFSET_DP).toPx()
    }

    LaunchedEffect(visible, animationsEnabled) {
        if (!animationsEnabled) {
            scale.snapTo(1f)
            alpha.snapTo(if (visible) 1f else 0f)
            translationY.snapTo(0f)
            if (!visible) {
                latestOnExitComplete()
            }
            return@LaunchedEffect
        }

        if (visible) {
            // Only snap from starting pose if currently near hidden so live updates stay calm.
            if (alpha.value < 0.25f) {
                scale.snapTo(PopupAnimationPolicy.ENTER_SCALE_START)
                translationY.snapTo(enterOffsetPx)
            }
            coroutineScope {
                launch {
                    scale.animateTo(
                        targetValue = 1f,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioMediumBouncy,
                            stiffness = Spring.StiffnessMediumLow
                        )
                    )
                }
                launch {
                    translationY.animateTo(
                        targetValue = 0f,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioMediumBouncy,
                            stiffness = Spring.StiffnessMediumLow
                        )
                    )
                }
                launch {
                    alpha.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(
                            durationMillis = PopupAnimationPolicy.ENTER_ALPHA_DURATION_MS,
                            easing = FastOutSlowInEasing
                        )
                    )
                }
            }
        } else {
            val exitSpec = tween<Float>(
                durationMillis = PopupAnimationPolicy.EXIT_DURATION_MS,
                easing = FastOutLinearInEasing
            )
            coroutineScope {
                launch { scale.animateTo(PopupAnimationPolicy.EXIT_SCALE_END, exitSpec) }
                launch { alpha.animateTo(0f, exitSpec) }
                launch { translationY.animateTo(exitOffsetPx, exitSpec) }
            }
            latestOnExitComplete()
        }
    }

    val containerModifier = if (onContentSizeChanged != null) {
        modifier.onSizeChanged { size -> onContentSizeChanged(size.width, size.height) }
    } else {
        modifier
    }

    Box(
        modifier = containerModifier
            .padding(PopupAnimationPolicy.OUTER_PADDING_DP)
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
                this.alpha = alpha.value
                this.translationY = translationY.value
                transformOrigin = TransformOrigin(0.5f, if (isAboveCursor) 1f else 0f)
            }
    ) {
        Surface(
            modifier = Modifier.shadow(
                elevation = PopupAnimationPolicy.SHADOW_ELEVATION_DP,
                shape = shape,
                clip = false,
                ambientColor = PopupAnimationPolicy.AMBIENT_SHADOW,
                spotColor = PopupAnimationPolicy.SPOT_SHADOW
            ),
            shape = shape,
            color = backgroundColor ?: colors.popupBackground,
            border = BorderStroke(1.dp, colors.popupBorder),
            shadowElevation = 0.dp,
            content = content
        )
    }
}
