package com.cocode.vcode.ide.ui.tour

import android.graphics.RectF
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import java.util.concurrent.ConcurrentHashMap

/**
 * Thread-safe store of latest window-space bounds reported by Compose tour anchors so
 * [TourCoordinator] can target Compose nodes directly via Focora's `RectF` overload without
 * allocating invisible proxy Views.
 */
class ComposeTourAnchorRegistry {

    private class AnchorEntry(
        val ownerToken: Any,
        val bounds: RectF
    )

    private val entries = ConcurrentHashMap<String, AnchorEntry>()

    fun update(key: String, rect: RectF, ownerToken: Any = DEFAULT_OWNER) {
        if (key.isBlank() || rect.isEmpty) {
            return
        }
        entries[key] = AnchorEntry(ownerToken, RectF(rect))
    }

    fun remove(key: String, ownerToken: Any? = null) {
        if (ownerToken == null) {
            entries.remove(key)
            return
        }
        entries.computeIfPresent(key) { _, current ->
            if (current.ownerToken === ownerToken) null else current
        }
    }

    fun getWindowBounds(key: String): RectF? {
        val entry = entries[key] ?: return null
        return RectF(entry.bounds)
    }

    fun clear() {
        entries.clear()
    }

    private companion object {
        val DEFAULT_OWNER = Any()
    }
}

/**
 * Reports this composable's live window-space bounds to [registry] under [key] while attached.
 * Uses a per-modifier owner token so a disposed sibling instance cannot clear a newer anchor
 * that replaced the same key.
 */
fun Modifier.tourAnchor(
    registry: ComposeTourAnchorRegistry,
    key: String
): Modifier = composed {
    val ownerToken = remember(registry, key) { Any() }

    DisposableEffect(registry, key, ownerToken) {
        onDispose {
            registry.remove(key, ownerToken)
        }
    }

    onGloballyPositioned { coords ->
        if (!coords.isAttached) {
            return@onGloballyPositioned
        }
        val windowBounds = coords.boundsInWindow()
        if (windowBounds.width <= 0f || windowBounds.height <= 0f) {
            return@onGloballyPositioned
        }
        registry.update(
            key = key,
            rect = RectF(
                windowBounds.left,
                windowBounds.top,
                windowBounds.right,
                windowBounds.bottom
            ),
            ownerToken = ownerToken
        )
    }
}
