package com.cocode.vcode.ide.views.compose.popup

import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Shared motion timings, inset dimensions, shadow colors, and reduced-motion guards
 * for cursor-anchored Compose editor popups.
 */
object PopupAnimationPolicy {

    const val ENTER_SCALE_START = 0.88f
    const val EXIT_SCALE_END = 0.90f
    val ENTER_OFFSET_DP = 6.dp
    val EXIT_OFFSET_DP = 4.dp
    const val ENTER_ALPHA_DURATION_MS = 120
    const val EXIT_DURATION_MS = 110
    const val EXIT_SAFETY_TIMEOUT_MS = 220L

    val OUTER_PADDING_DP = 6.dp
    val SHADOW_ELEVATION_DP = 2.dp
    val AMBIENT_SHADOW = Color.Black.copy(alpha = 0.06f)
    val SPOT_SHADOW = Color.Black.copy(alpha = 0.12f)

    /**
     * Returns false under Robolectric or when system animator duration scale is zero
     * so popup exit animations do not stall window dismissal or deterministic tests.
     */
    fun shouldAnimate(context: Context?): Boolean {
        val ctx = context ?: return false
        if ("robolectric".equals(Build.FINGERPRINT, ignoreCase = true)) {
            return false
        }
        return try {
            Settings.Global.getFloat(
                ctx.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            ) != 0f
        } catch (_: Throwable) {
            true
        }
    }
}
