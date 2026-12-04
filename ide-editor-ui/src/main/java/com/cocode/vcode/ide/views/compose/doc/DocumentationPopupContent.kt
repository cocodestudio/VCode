package com.cocode.vcode.ide.views.compose.doc

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cocode.vcode.ide.editor.ui.R
import com.cocode.vcode.ide.views.DocumentationPopup
import com.cocode.vcode.ide.views.compose.popup.BouncyPopupSurface
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme

private val POPUP_SHAPE = RoundedCornerShape(10.dp)
private val OVERLOAD_PILL_SHAPE = RoundedCornerShape(6.dp)
private val MIN_POPUP_WIDTH_DP = 100.dp

/**
 * Animated Jetpack Compose container for [DocumentationPopup], rendering both Signature Help
 * (with optional overload cycling) and Hover Documentation cards inside [BouncyPopupSurface].
 */
@Composable
fun DocumentationPopupContent(
    state: DocumentationPopupState,
    animationsEnabled: Boolean,
    onCycleOverload: (Int) -> Unit = {},
    onContentSizeChanged: ((widthPx: Int, heightPx: Int) -> Unit)? = null,
    onExitAnimationComplete: () -> Unit = {}
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography

    BouncyPopupSurface(
        visible = state.isVisible,
        isAboveCursor = state.isAboveCursor,
        animationsEnabled = animationsEnabled,
        shape = POPUP_SHAPE,
        onContentSizeChanged = onContentSizeChanged,
        onExitAnimationComplete = onExitAnimationComplete
    ) {
        Column(
            modifier = Modifier.widthIn(min = MIN_POPUP_WIDTH_DP, max = state.maxWidthDp)
        ) {
            when (state.mode) {
                DocumentationPopup.PopupMode.SIGNATURE -> {
                    val activeSig = state.signatures.getOrNull(
                        state.activeSignatureIndex.coerceIn(0, (state.signatures.size - 1).coerceAtLeast(0))
                    )
                    if (activeSig != null) {
                        val headerAnnotated = remember(activeSig, state.activeParameterIndex, colors) {
                            DeclarationSyntaxHighlighter.formatSignatureHeader(
                                signature = activeSig,
                                activeParameter = state.activeParameterIndex,
                                colors = colors
                            )
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = headerAnnotated,
                                modifier = Modifier.weight(1f, fill = false),
                                color = colors.popupTextPrimary,
                                fontFamily = typography.codeFontFamily,
                                fontSize = 13.sp,
                                lineHeight = 18.sp
                            )

                            if (state.signatures.size > 1) {
                                Spacer(modifier = Modifier.width(8.dp))
                                OverloadCyclePill(
                                    activeIndex = state.activeSignatureIndex,
                                    totalCount = state.signatures.size,
                                    onCycleOverload = onCycleOverload
                                )
                            }
                        }

                        val hasParamDoc = state.paramDocText.isNotEmpty()
                        val hasBodyDoc = state.bodyMarkdown.isNotEmpty()
                        if (hasParamDoc || hasBodyDoc) {
                            HorizontalDivider(thickness = 1.dp, color = colors.popupBorder)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = state.maxScrollHeightDp)
                                    .verticalScroll(rememberScrollState())
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (hasParamDoc) {
                                    val paramAnnotated = remember(state.paramDocName, state.paramDocText, colors) {
                                        buildAnnotatedString {
                                            if (state.paramDocName.isNotEmpty()) {
                                                val nameStart = length
                                                append(state.paramDocName)
                                                append(": ")
                                                addStyle(
                                                    SpanStyle(
                                                        color = colors.accentPrimary,
                                                        fontWeight = FontWeight.Bold
                                                    ),
                                                    nameStart,
                                                    nameStart + state.paramDocName.length
                                                )
                                            }
                                            append(state.paramDocText)
                                        }
                                    }
                                    Text(
                                        text = paramAnnotated,
                                        color = colors.popupTextSecondary,
                                        fontFamily = typography.uiFontFamily,
                                        fontSize = 12.sp,
                                        lineHeight = 17.sp
                                    )
                                }

                                if (hasBodyDoc) {
                                    DocMarkdownContent(markdown = state.bodyMarkdown)
                                }
                            }
                        }
                    }
                }

                DocumentationPopup.PopupMode.HOVER -> {
                    val hasHeader = state.headerText.isNotEmpty()
                    val hasBody = state.bodyMarkdown.isNotEmpty()

                    if (hasHeader) {
                        val headerAnnotated = remember(state.headerText, colors) {
                            DeclarationSyntaxHighlighter.highlightDeclaration(state.headerText, colors)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colors.popupCodeCardBackground)
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = headerAnnotated,
                                modifier = Modifier.weight(1f, fill = false),
                                color = colors.popupTextPrimary,
                                fontFamily = typography.codeFontFamily,
                                fontSize = 13.sp,
                                lineHeight = 18.sp
                            )

                            if (state.hoverOverloads.size > 1) {
                                Spacer(modifier = Modifier.width(8.dp))
                                OverloadCyclePill(
                                    activeIndex = state.activeHoverOverloadIndex,
                                    totalCount = state.hoverOverloads.size,
                                    onCycleOverload = onCycleOverload
                                )
                            }
                        }
                    }

                    if (hasHeader && hasBody) {
                        HorizontalDivider(thickness = 1.dp, color = colors.popupBorder)
                    }

                    if (hasBody) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = state.maxScrollHeightDp)
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 12.dp, vertical = 9.dp)
                        ) {
                            DocMarkdownContent(markdown = state.bodyMarkdown)
                        }
                    }
                }

                DocumentationPopup.PopupMode.NONE -> Unit
            }
        }
    }
}

@Composable
private fun OverloadCyclePill(
    activeIndex: Int,
    totalCount: Int,
    onCycleOverload: (Int) -> Unit
) {
    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val prevDesc = stringResource(R.string.vcode_signature_prev_overload)
    val nextDesc = stringResource(R.string.vcode_signature_next_overload)

    Row(
        modifier = Modifier
            .clip(OVERLOAD_PILL_SHAPE)
            .background(colors.popupInlineCodeBackground)
            .border(1.dp, colors.popupBorder, OVERLOAD_PILL_SHAPE),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .semantics { contentDescription = prevDesc }
                .clickable { onCycleOverload(-1) },
            contentAlignment = Alignment.Center
        ) {
            Image(
                painter = painterResource(R.drawable.ic_chevron_left),
                contentDescription = prevDesc,
                colorFilter = ColorFilter.tint(colors.popupTextSecondary),
                modifier = Modifier.size(14.dp)
            )
        }

        Text(
            text = "${activeIndex + 1}/$totalCount",
            color = colors.popupTextSecondary,
            fontFamily = typography.uiFontFamily,
            fontWeight = FontWeight.Medium,
            fontSize = 11.sp,
            modifier = Modifier.padding(horizontal = 2.dp)
        )

        Box(
            modifier = Modifier
                .size(28.dp)
                .semantics { contentDescription = nextDesc }
                .clickable { onCycleOverload(1) },
            contentAlignment = Alignment.Center
        ) {
            Image(
                painter = painterResource(R.drawable.ic_chevron_right),
                contentDescription = nextDesc,
                colorFilter = ColorFilter.tint(colors.popupTextSecondary),
                modifier = Modifier.size(14.dp)
            )
        }
    }
}
