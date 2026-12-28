package com.cocode.vcode.ide.ui.tour

import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.annotation.VisibleForTesting

/**
 * Controls repeat-display behavior for guided tours during local testing without relying on
 * `BuildConfig` (disabled in `:app`). Release builds (`FLAG_DEBUGGABLE == 0`) are hard-locked
 * to [DebugTourMode.NORMAL] so real Smart Step Tracking always runs in production.
 */
object TourDebugConfig {

    enum class DebugTourMode {
        NORMAL,
        ALWAYS_SHOW
    }

    /**
     * Switch to [DebugTourMode.NORMAL] locally whenever testing Focora's incremental
     * Smart Step Tracking across repeated launches.
     */
    private val ACTIVE_DEBUG_MODE: DebugTourMode = DebugTourMode.ALWAYS_SHOW

    @Volatile
    private var debugModeOverride: DebugTourMode? = null

    fun isDebuggable(context: Context): Boolean {
        return (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }

    fun resolveMode(context: Context): DebugTourMode {
        if (!isDebuggable(context)) {
            return DebugTourMode.NORMAL
        }
        return debugModeOverride ?: ACTIVE_DEBUG_MODE
    }

    fun isAlwaysShowEnabled(context: Context): Boolean {
        return resolveMode(context) == DebugTourMode.ALWAYS_SHOW
    }

    @VisibleForTesting
    fun setDebugModeOverrideForTest(mode: DebugTourMode?) {
        debugModeOverride = mode
    }
}
