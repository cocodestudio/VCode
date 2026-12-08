package com.cocode.vcode.ide.views.compose.doc

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cocode.vcode.ide.views.compose.theme.VCodeTheme

private val CODE_CARD_SHAPE = RoundedCornerShape(6.dp)

/**
 * Renders parsed documentation markdown blocks natively in Compose: rounded code cards,
 * headings, JSDoc tags, bullets, inline code pills, and safe clickable links.
 */
@Composable
fun DocMarkdownContent(
    markdown: String,
    modifier: Modifier = Modifier
) {
    if (markdown.isBlank()) return

    val colors = VCodeTheme.colors
    val typography = VCodeTheme.typography
    val uriHandler = LocalUriHandler.current

    val linkListener = remember(uriHandler) {
        LinkInteractionListener { annotation ->
            val url = (annotation as? LinkAnnotation.Url)?.url ?: return@LinkInteractionListener
            runCatching { uriHandler.openUri(url) }
        }
    }

    val blocks = remember(markdown) { DocMarkdownParser.parseBlocks(markdown) }
    if (blocks.isEmpty()) return

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        blocks.forEach { block ->
            when (block) {
                is DocMarkdownParser.Block.CodeBlock -> {
                    val highlighted = remember(block.code, block.language, colors) {
                        DeclarationSyntaxHighlighter.highlightCodeBlock(block.code, block.language, colors)
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(CODE_CARD_SHAPE)
                            .background(colors.popupCodeCardBackground)
                            .border(1.dp, colors.popupBorder, CODE_CARD_SHAPE)
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = highlighted,
                            color = colors.popupTextPrimary,
                            fontFamily = typography.codeFontFamily,
                            fontSize = 12.sp,
                            lineHeight = 17.sp
                        )
                    }
                }

                is DocMarkdownParser.Block.Heading -> {
                    val annotated = remember(block.text, colors, typography, linkListener) {
                        DocMarkdownParser.buildInlineAnnotatedString(
                            text = block.text,
                            colors = colors,
                            codeFontFamily = typography.codeFontFamily,
                            linkInteractionListener = linkListener
                        )
                    }
                    Text(
                        text = annotated,
                        color = colors.popupTextPrimary,
                        fontFamily = typography.uiFontFamily,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 12.5.sp,
                        lineHeight = 17.sp
                    )
                }

                is DocMarkdownParser.Block.JsDocTag -> {
                    val annotated = remember(block, colors, typography, linkListener) {
                        buildAnnotatedString {
                            val isDeprecated = block.tag.equals("@deprecated", ignoreCase = true)
                            val tagStart = length
                            append(block.tag)
                            addStyle(
                                SpanStyle(
                                    color = if (isDeprecated) colors.accentWarning else colors.accentSecondary,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                tagStart,
                                length
                            )

                            if (!block.paramName.isNullOrEmpty()) {
                                append(' ')
                                val paramStart = length
                                append(block.paramName)
                                addStyle(
                                    SpanStyle(
                                        color = colors.accentPrimary,
                                        fontFamily = typography.codeFontFamily,
                                        fontWeight = FontWeight.Bold
                                    ),
                                    paramStart,
                                    length
                                )
                            }

                            if (!block.typeText.isNullOrEmpty()) {
                                append(' ')
                                val typeStart = length
                                append('{')
                                append(block.typeText)
                                append('}')
                                addStyle(
                                    SpanStyle(
                                        color = colors.syntaxType,
                                        fontFamily = typography.codeFontFamily
                                    ),
                                    typeStart,
                                    length
                                )
                            }

                            if (block.description.isNotEmpty()) {
                                append(' ')
                                val descStart = length
                                append(
                                    DocMarkdownParser.buildInlineAnnotatedString(
                                        text = block.description,
                                        colors = colors,
                                        codeFontFamily = typography.codeFontFamily,
                                        linkInteractionListener = linkListener
                                    )
                                )
                                addStyle(
                                    SpanStyle(color = colors.popupTextSecondary),
                                    descStart,
                                    length
                                )
                            }
                        }
                    }
                    Text(
                        text = annotated,
                        color = colors.popupTextSecondary,
                        fontFamily = typography.uiFontFamily,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                }

                is DocMarkdownParser.Block.BulletItem -> {
                    val annotated = remember(block.text, colors, typography, linkListener) {
                        DocMarkdownParser.buildInlineAnnotatedString(
                            text = block.text,
                            colors = colors,
                            codeFontFamily = typography.codeFontFamily,
                            linkInteractionListener = linkListener
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top
                    ) {
                        Text(
                            text = "•",
                            color = colors.accentPrimary,
                            fontFamily = typography.uiFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            lineHeight = 17.sp
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = annotated,
                            color = colors.popupTextPrimary,
                            fontFamily = typography.uiFontFamily,
                            fontSize = 12.sp,
                            lineHeight = 17.sp
                        )
                    }
                }

                is DocMarkdownParser.Block.Paragraph -> {
                    val annotated = remember(block.text, colors, typography, linkListener) {
                        DocMarkdownParser.buildInlineAnnotatedString(
                            text = block.text,
                            colors = colors,
                            codeFontFamily = typography.codeFontFamily,
                            linkInteractionListener = linkListener
                        )
                    }
                    Text(
                        text = annotated,
                        color = colors.popupTextPrimary,
                        fontFamily = typography.uiFontFamily,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                }
            }
        }
    }
}
