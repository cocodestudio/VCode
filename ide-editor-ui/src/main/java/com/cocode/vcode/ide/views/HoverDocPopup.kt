package com.cocode.vcode.ide.views

import android.content.Context
import android.view.View
import com.cocode.vcode.ide.core.lsp.model.Hover

/**
 * Adapter and backward-compatible wrapper for [DocumentationPopup] operating in Hover mode.
 */
open class HoverDocPopup(private val delegate: DocumentationPopup?) {

    constructor(context: Context) : this(DocumentationPopup(context))

    open fun show(info: Hover?, anchor: View?, screenX: Int, screenY: Int) {
        delegate?.showHover(info, anchor, screenX, screenY)
    }

    open fun show(info: Hover?, editorView: View?, cursorOffset: Int) {
        delegate?.showHover(info, editorView, cursorOffset)
    }

    open fun dismiss() {
        delegate?.dismiss()
    }

    open fun dismissImmediate() {
        delegate?.dismissImmediate()
    }

    open fun updatePosition() {
        if (delegate != null && isShowing()) {
            delegate.updatePosition()
        }
    }

    open fun isShowing(): Boolean = delegate != null && delegate.isHoverMode()

    open fun getDelegate(): DocumentationPopup? = delegate
}
