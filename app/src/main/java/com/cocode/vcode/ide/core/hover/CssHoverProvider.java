package com.cocode.vcode.ide.core.hover;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionItem;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.extension.LanguageServiceProviderRegistry;
import com.cocode.vcode.ide.core.language.css.CssDocumentationProvider;
import com.cocode.vcode.ide.core.language.html.HtmlDocumentationProvider;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.HoverInfo;
import com.cocode.vcode.ide.core.lsp.LspRange;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.language.ParseResult;
import com.cocode.vcode.ide.core.language.treesitter.CstNode;
import com.cocode.vcode.ide.core.language.treesitter.NativeTreeSitterBridge;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterCursor;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.util.Locale;

/**
 * Rich documentation hover provider for CSS documents.
 * Resolves properties, values, functions, at-rules, pseudo-classes, pseudo-elements,
 * and custom variables with MDN links.
 */
public final class CssHoverProvider implements LanguageServiceProviderRegistry.HoverProvider {

    @Nullable
    @Override
    public HoverInfo provideHover(@NonNull TextSnapshot snapshot,
                                  @NonNull LspPosition position,
                                  @Nullable CancellationToken token) {
        if (token != null && token.isCancelled()) return null;
        int offset = snapshot.toOffset(position);
        if (offset < 0 || offset > snapshot.length()) return null;

        String text = snapshot.getText();
        int len = text.length();
        if (len == 0) return null;
        int safeOffset = Math.min(offset, len - 1);

        // 1. Check for CSS Custom Property (--var-name)
        String varName = extractCssVariableAtOffset(text, safeOffset);
        if (varName != null) {
            String val = resolveCssVariableValue(varName, text);
            String md;
            if (val != null && !val.isEmpty()) {
                md = "```css\n:root {\n  " + varName + ": " + val + ";\n}\n```\n\nCSS Custom Property";
            } else {
                md = "```css\n" + varName + "\n```\n\nCSS Custom Property";
            }
            int varStart = text.lastIndexOf(varName, safeOffset);
            if (varStart < 0) varStart = safeOffset;
            LspRange range = snapshot.toRange(varStart, varStart + varName.length());
            return new HoverInfo(range, md);
        }

        // 2. Query cached native Tree-sitter CST for semantic precision
        if (NativeTreeSitterBridge.isAvailable()) {
            try {
                ParseResult pr = LanguageServiceFacade.getInstance().getCachedParseResult(snapshot.getUri());
                if (pr != null && !pr.isClosed() && pr.getNativeTreeHandle() != 0L) {
                    TreeSitterCursor cursor = TreeSitterCursor.from(pr);
                    CstNode node = cursor.getNodeAt(safeOffset);
                    if (node != null) {
                        HoverInfo hover = resolveCstCssHover(snapshot, text, safeOffset, cursor, node);
                        if (hover != null) {
                            return hover;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        // Fallback: Extract CSS token boundaries
        int s = safeOffset;
        while (s > 0 && isCssNameChar(text.charAt(s - 1))) {
            s--;
        }
        int e = safeOffset;
        while (e < len && isCssNameChar(text.charAt(e))) {
            e++;
        }

        if (s >= 2 && text.charAt(s - 1) == ':' && text.charAt(s - 2) == ':') {
            s -= 2;
        } else if (s >= 1 && text.charAt(s - 1) == ':') {
            s -= 1;
        } else if (s >= 1 && text.charAt(s - 1) == '@') {
            s -= 1;
        } else if (s >= 1 && text.charAt(s - 1) == '.') {
            s -= 1;
        } else if (s >= 1 && text.charAt(s - 1) == '#') {
            s -= 1;
        }

        if (s >= e) return null;
        String word = text.substring(s, e).trim();
        if (word.isEmpty()) return null;

        String md = null;

        if (word.startsWith("@")) {
            md = CssDocumentationProvider.getAtRuleMarkdown(word);
        } else if (word.startsWith("::")) {
            md = CssDocumentationProvider.getPseudoElementMarkdown(word);
        } else if (word.startsWith(":")) {
            md = CssDocumentationProvider.getPseudoClassMarkdown(word);
        } else {
            boolean isFunction = false;
            int next = e;
            while (next < len && Character.isWhitespace(text.charAt(next))) next++;
            if (next < len && text.charAt(next) == '(') {
                isFunction = true;
            }

            if (isFunction) {
                md = CssDocumentationProvider.getFunctionMarkdown(word);
            }
            if (md == null) {
                // Check if property documentation exists
                md = CssDocumentationProvider.getPropertyMarkdown(word);
            }
            if (md == null) {
                md = CssDocumentationProvider.getDocForToken(word);
            }
            if (md == null) {
                // Check static completion catalog
                StaticCompletionItem item = StaticCompletionLoader.getCssProperty(word);
                if (item != null) {
                    md = buildStaticPropertyDoc(item);
                }
            }
            if (md == null) {
                // Check HTML element selector in CSS
                md = HtmlDocumentationProvider.getElementMarkdown(word);
            }
        }

        if (md != null) {
            LspRange range = snapshot.toRange(s, e);
            return new HoverInfo(range, md);
        }

        return null;
    }

    private static boolean isCssNameChar(char c) {
        return Character.isLetterOrDigit(c) || c == '-' || c == '_';
    }

    private static String extractCssVariableAtOffset(String text, int offset) {
        if (text == null || offset < 0 || offset >= text.length()) return null;
        int s = offset;
        while (s > 0 && isCssNameChar(text.charAt(s - 1))) {
            s--;
        }
        int e = offset;
        while (e < text.length() && isCssNameChar(text.charAt(e))) {
            e++;
        }
        if (s < e) {
            String candidate = text.substring(s, e);
            if (candidate.startsWith("--") && candidate.length() > 2) {
                return candidate;
            }
        }
        return null;
    }

    private static String resolveCssVariableValue(String varName, String text) {
        if (varName == null || text == null) return null;
        java.util.regex.Pattern pattern = java.util.regex.Pattern.compile(
                java.util.regex.Pattern.quote(varName) + "\\s*:\\s*([^;}\\n]+)");
        java.util.regex.Matcher matcher = pattern.matcher(text);
        if (matcher.find()) {
            return matcher.group(1).trim();
        }
        return null;
    }

    private static HoverInfo resolveCstCssHover(TextSnapshot snapshot,
                                                String text,
                                                int offset,
                                                TreeSitterCursor cursor,
                                                CstNode node) {
        String nodeType = node.getType();
        int s = node.getStartByte();
        int e = node.getEndByte();
        if (s < 0 || e > text.length() || s >= e) return null;

        String word = cursor.getNodeText(node);
        if (word == null || word.isEmpty()) {
            word = text.substring(s, e).trim();
        }

        // 1. Property Name (e.g. display, margin, color)
        if ("property_name".equals(nodeType)) {
            String md = CssDocumentationProvider.getPropertyMarkdown(word);
            if (md == null) {
                StaticCompletionItem item = StaticCompletionLoader.getCssProperty(word);
                if (item != null) {
                    md = buildStaticPropertyDoc(item);
                }
            }
            if (md != null) {
                return new HoverInfo(snapshot.toRange(s, e), md);
            }
        }

        // 2. At-rule or At-keyword (e.g. @media, @keyframes)
        if ("at_keyword".equals(nodeType) || "at_rule".equals(nodeType) || "media_statement".equals(nodeType) || word.startsWith("@")) {
            String atRule = word.startsWith("@") ? word : "@" + word;
            String md = CssDocumentationProvider.getAtRuleMarkdown(atRule);
            if (md != null) {
                return new HoverInfo(snapshot.toRange(s, e), md);
            }
        }

        // 3. Pseudo-class (:hover, :focus, :nth-child)
        if ("pseudo_class_selector".equals(nodeType) || "pseudo_class_name".equals(nodeType)) {
            String pseudo = word.startsWith(":") ? word : ":" + word;
            String md = CssDocumentationProvider.getPseudoClassMarkdown(pseudo);
            if (md != null) {
                return new HoverInfo(snapshot.toRange(s, e), md);
            }
        }

        // 4. Pseudo-element (::before, ::after, ::placeholder)
        if ("pseudo_element_selector".equals(nodeType) || "pseudo_element_name".equals(nodeType)) {
            String pseudo = word.startsWith("::") ? word : "::" + word;
            String md = CssDocumentationProvider.getPseudoElementMarkdown(pseudo);
            if (md != null) {
                return new HoverInfo(snapshot.toRange(s, e), md);
            }
        }

        // 5. HTML Element Selector in CSS (e.g. div, button, a)
        if ("tag_name".equals(nodeType)) {
            String md = HtmlDocumentationProvider.getElementMarkdown(word);
            if (md != null) {
                return new HoverInfo(snapshot.toRange(s, e), md);
            }
        }

        // 6. Function call (e.g. calc, rgb, var)
        if ("function_name".equals(nodeType) || "call_expression".equals(nodeType)) {
            String md = CssDocumentationProvider.getFunctionMarkdown(word);
            if (md != null) {
                return new HoverInfo(snapshot.toRange(s, e), md);
            }
        }

        // 7. Property values and keywords (e.g. block, flex, none, inherit)
        if ("plain_value".equals(nodeType) || "property_value".equals(nodeType)) {
            String md = CssDocumentationProvider.getDocForToken(word);
            if (md != null) {
                return new HoverInfo(snapshot.toRange(s, e), md);
            }
        }

        return null;
    }

    private static String buildStaticPropertyDoc(StaticCompletionItem item) {
        String detail = item.detail != null ? item.detail : "CSS Property";
        StringBuilder sb = new StringBuilder("### `").append(item.label).append("`\n\n").append(detail);
        if (item.values != null && item.values.length > 0) {
            sb.append("\n\n**Common Values:** `").append(String.join("`, `", item.values)).append("`");
        }
        sb.append("\n\n[MDN Reference](https://developer.mozilla.org/en-US/docs/Web/CSS/")
                .append(item.label.toLowerCase(Locale.ROOT)).append(")");
        return sb.toString();
    }
}