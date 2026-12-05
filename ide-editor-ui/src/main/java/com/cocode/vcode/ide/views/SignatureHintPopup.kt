package com.cocode.vcode.ide.views

import android.content.Context
import android.view.View
import com.cocode.vcode.ide.core.lsp.model.SignatureHelp

/**
 * Adapter and backward-compatible wrapper for [DocumentationPopup] operating in Signature mode.
 */
open class SignatureHintPopup(private val delegate: DocumentationPopup?) {

    constructor(context: Context) : this(DocumentationPopup(context))

    open fun show(help: SignatureHelp?, editorView: View?, cursorOffset: Int) {
        delegate?.showSignature(help, editorView, cursorOffset)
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

    open fun isShowing(): Boolean = delegate != null && delegate.isSignatureMode()

    open fun getDelegate(): DocumentationPopup? = delegate

    companion object {
        /**
         * Extracts only the simple method or function name from a signature prefix string.
         */
        @JvmStatic
        fun extractMethodName(prefix: String?): String =
            DocumentationPopup.extractMethodName(prefix)
    }
}
