package com.cocode.vcode.ide.views.compose.popup

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/**
 * Propagates ViewTree owners from an anchor view to a PopupWindow's ComposeView,
 * installing fallback owners when the anchor is detached or running under Robolectric.
 */
class ComposePopupViewTreeOwner {

    private var fallbackLifecycleOwner: FallbackPopupLifecycleOwner? = null
    private var fallbackViewModelStoreOwner: FallbackPopupViewModelStoreOwner? = null
    private var fallbackSavedStateOwner: FallbackPopupSavedStateRegistryOwner? = null

    fun attach(composeView: ComposeView, anchorView: View?) {
        composeView.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)

        val anchorRoot = anchorView?.rootView
        val hostLifecycleOwner = anchorView?.findViewTreeLifecycleOwner()
            ?: anchorRoot?.findViewTreeLifecycleOwner()
        val hostViewModelStoreOwner = anchorView?.findViewTreeViewModelStoreOwner()
            ?: anchorRoot?.findViewTreeViewModelStoreOwner()
        val hostSavedStateOwner = anchorView?.findViewTreeSavedStateRegistryOwner()
            ?: anchorRoot?.findViewTreeSavedStateRegistryOwner()

        val resolvedLifecycleOwner = hostLifecycleOwner ?: ensureFallbackLifecycleOwner()
        val resolvedViewModelStoreOwner = hostViewModelStoreOwner ?: ensureFallbackViewModelStoreOwner()
        val resolvedSavedStateOwner = hostSavedStateOwner
            ?: ensureFallbackSavedStateOwner(resolvedLifecycleOwner)

        if (hostLifecycleOwner == null) {
            fallbackLifecycleOwner?.moveToState(Lifecycle.State.CREATED)
        }

        composeView.setViewTreeLifecycleOwner(resolvedLifecycleOwner)
        composeView.setViewTreeViewModelStoreOwner(resolvedViewModelStoreOwner)
        composeView.setViewTreeSavedStateRegistryOwner(resolvedSavedStateOwner)

        // Propagate to the root view as well when already mounted inside PopupDecorView.
        val currentRoot = composeView.rootView
        if (currentRoot != null && currentRoot !== composeView) {
            if (currentRoot.findViewTreeLifecycleOwner() == null) {
                currentRoot.setViewTreeLifecycleOwner(resolvedLifecycleOwner)
            }
            if (currentRoot.findViewTreeViewModelStoreOwner() == null) {
                currentRoot.setViewTreeViewModelStoreOwner(resolvedViewModelStoreOwner)
            }
            if (currentRoot.findViewTreeSavedStateRegistryOwner() == null) {
                currentRoot.setViewTreeSavedStateRegistryOwner(resolvedSavedStateOwner)
            }
        }
    }

    /**
     * Wraps [composeView] so that when [android.widget.PopupWindow] attaches it inside a
     * `PopupDecorView`, the resolved ViewTree owners are stamped onto that `PopupDecorView`
     * before [ComposeView.onAttachedToWindow] initializes the WindowRecomposer.
     */
    fun createPopupHostContainer(context: Context, composeView: ComposeView): ViewGroup {
        return object : FrameLayout(context) {
            override fun onAttachedToWindow() {
                propagateOwnersToRoot(composeView, this)
                super.onAttachedToWindow()
            }
        }.apply {
            clipChildren = false
            clipToPadding = false
            addView(
                composeView,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
    }

    private fun propagateOwnersToRoot(source: View, container: View) {
        val lifecycleOwner = source.findViewTreeLifecycleOwner() ?: fallbackLifecycleOwner
        val vmOwner = source.findViewTreeViewModelStoreOwner() ?: fallbackViewModelStoreOwner
        val savedOwner = source.findViewTreeSavedStateRegistryOwner() ?: fallbackSavedStateOwner

        val targetRoot = container.rootView ?: return
        if (lifecycleOwner != null && targetRoot.findViewTreeLifecycleOwner() == null) {
            targetRoot.setViewTreeLifecycleOwner(lifecycleOwner)
        }
        if (vmOwner != null && targetRoot.findViewTreeViewModelStoreOwner() == null) {
            targetRoot.setViewTreeViewModelStoreOwner(vmOwner)
        }
        if (savedOwner != null && targetRoot.findViewTreeSavedStateRegistryOwner() == null) {
            targetRoot.setViewTreeSavedStateRegistryOwner(savedOwner)
        }
    }

    fun onShow() {
        fallbackLifecycleOwner?.moveToState(Lifecycle.State.RESUMED)
    }

    fun onDismiss() {
        fallbackLifecycleOwner?.moveToState(Lifecycle.State.CREATED)
    }

    fun dispose() {
        fallbackLifecycleOwner?.moveToState(Lifecycle.State.DESTROYED)
        fallbackLifecycleOwner = null
        fallbackSavedStateOwner = null
        fallbackViewModelStoreOwner?.clear()
        fallbackViewModelStoreOwner = null
    }

    private fun ensureFallbackLifecycleOwner(): FallbackPopupLifecycleOwner {
        val existing = fallbackLifecycleOwner
        if (existing != null && existing.lifecycle.currentState != Lifecycle.State.DESTROYED) {
            return existing
        }
        return FallbackPopupLifecycleOwner().also {
            fallbackLifecycleOwner = it
        }
    }

    private fun ensureFallbackViewModelStoreOwner(): FallbackPopupViewModelStoreOwner {
        val existing = fallbackViewModelStoreOwner
        if (existing != null) return existing
        return FallbackPopupViewModelStoreOwner().also { fallbackViewModelStoreOwner = it }
    }

    private fun ensureFallbackSavedStateOwner(
        lifecycleOwner: LifecycleOwner
    ): FallbackPopupSavedStateRegistryOwner {
        val existing = fallbackSavedStateOwner
        if (existing != null && existing.lifecycle === lifecycleOwner.lifecycle) {
            return existing
        }
        return FallbackPopupSavedStateRegistryOwner(lifecycleOwner).also {
            fallbackSavedStateOwner = it
        }
    }

    private class FallbackPopupLifecycleOwner : LifecycleOwner {
        private val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle
            get() = registry

        fun moveToState(target: Lifecycle.State) {
            if (registry.currentState == Lifecycle.State.DESTROYED && target != Lifecycle.State.DESTROYED) {
                return
            }
            registry.currentState = target
        }
    }

    private class FallbackPopupViewModelStoreOwner : ViewModelStoreOwner {
        override val viewModelStore: ViewModelStore = ViewModelStore()

        fun clear() {
            viewModelStore.clear()
        }
    }

    private class FallbackPopupSavedStateRegistryOwner(
        private val delegateLifecycleOwner: LifecycleOwner
    ) : SavedStateRegistryOwner {
        private val controller = SavedStateRegistryController.create(this)
        private val standaloneRegistry: SavedStateRegistry?

        init {
            if (delegateLifecycleOwner.lifecycle.currentState == Lifecycle.State.INITIALIZED) {
                controller.performAttach()
                controller.performRestore(null)
                standaloneRegistry = null
            } else {
                // SavedStateRegistryController requires attach/restore while INITIALIZED; when borrowing
                // a host lifecycle already past INITIALIZED, back it with an initialized standalone registry.
                val standaloneOwner = StandaloneSavedStateOwner()
                standaloneOwner.initialize()
                standaloneRegistry = standaloneOwner.savedStateRegistry
            }
        }

        override val lifecycle: Lifecycle
            get() = delegateLifecycleOwner.lifecycle

        override val savedStateRegistry: SavedStateRegistry
            get() = standaloneRegistry ?: controller.savedStateRegistry
    }

    private class StandaloneSavedStateOwner : SavedStateRegistryOwner {
        private val registry = LifecycleRegistry.createUnsafe(this)
        private val controller = SavedStateRegistryController.create(this)

        override val lifecycle: Lifecycle
            get() = registry

        override val savedStateRegistry: SavedStateRegistry
            get() = controller.savedStateRegistry

        fun initialize() {
            controller.performAttach()
            controller.performRestore(null)
            registry.currentState = Lifecycle.State.CREATED
        }
    }
}
