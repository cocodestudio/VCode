package com.cocode.vcode.ide.views.compose.doc

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cocode.vcode.ide.core.lsp.model.MarkupContent
import com.cocode.vcode.ide.core.lsp.model.SignatureInformation
import com.cocode.vcode.ide.views.DocumentationPopup

/**
 * Immutable UI snapshot rendered by [DocumentationPopupContent] for signature hints and hover docs.
 */
@Immutable
data class DocumentationPopupState(
    val mode: DocumentationPopup.PopupMode = DocumentationPopup.PopupMode.NONE,
    val signatures: List<SignatureInformation> = emptyList(),
    val activeSignatureIndex: Int = 0,
    val activeParameterIndex: Int = 0,
    val hoverOverloads: List<MarkupContent> = emptyList(),
    val activeHoverOverloadIndex: Int = 0,
    val headerText: String = "",
    val paramDocName: String = "",
    val paramDocText: String = "",
    val bodyMarkdown: String = "",
    val isAboveCursor: Boolean = true,
    val isVisible: Boolean = false,
    val maxWidthDp: Dp = 360.dp,
    val maxScrollHeightDp: Dp = 160.dp
)
