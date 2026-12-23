package com.cocode.vcode.ide.core.hover;

import com.cocode.vcode.ide.core.language.api.LanguagePlugin;
import com.cocode.vcode.ide.core.language.css.CssContextScanner;
import com.cocode.vcode.ide.core.language.css.CssDocumentationProvider;
import com.cocode.vcode.ide.core.language.html.HtmlDocumentationProvider;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.language.treesitter.CstNode;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterCursor;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterNativePort;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.model.Hover;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Documentation hover provider for CSS documents backed by {@link CssDocumentationProvider}
 * (single source of truth via {@code CssSpecification}). Supports properties, at-rules,
 * at-rule descriptors, pseudo-classes, pseudo-elements, functions, values, named and
 * system colors, units, custom properties, and HTML element selectors.
 */
public final class CssHoverProvider implements LanguagePlugin.HoverProvider {

    @Nullable
    @Override
    public Hover provideHover(@NonNull TextSnapshot snapshot,
                              @NonNull LspPosition position,
                              @Nullable CancellationToken token) {
        if (token != null && token.isCancelled()) return null;
        int offset = snapshot.toOffset(position);
        if (offset < 0 || offset > snapshot.length()) return null;

        String text = snapshot.getText();
        int len = text.length();
        if (len == 0) return null;
        int safeOffset = Math.min(offset, len - 1);

        // 1. CSS Custom Property (--var-name)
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
            return new Hover(range, md);
        }

        // Resolve lexical context once for descriptor & value disambiguation
        CssContextScanner.CssContext ctx = CssContextScanner.scan(text, safeOffset, false);

        // 2. Query cached native Tree-sitter CST when available
        if (TreeSitterNativePort.Global.get().isAvailable()) {
            try (CstLease lease = LanguageServiceFacade.getInstance().acquireLatestCstLease(snapshot.getUri())) {
                if (lease != null && !lease.isClosed() && lease.nativeTreePtr() != 0L) {
                    TreeSitterCursor cursor = TreeSitterCursor.fromLease(lease);
                    CstNode node = cursor.getNodeAt(safeOffset);
                    if (node != null) {
                        Hover hover = resolveCstCssHover(snapshot, text, safeOffset, ctx, node);
                        if (hover != null) {
                            return hover;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        // 3. Fallback: extract CSS token boundaries directly in UTF-16
        return resolveTextHover(snapshot, text, safeOffset, ctx);
    }

    private static Hover resolveTextHover(TextSnapshot snapshot,
                                          String text,
                                          int safeOffset,
                                          CssContextScanner.CssContext ctx) {
        int len = text.length();

        // Check unit suffix on numeric literals (e.g. 100dvh, 1.5rem)
        Hover unitHover = resolveUnitAtOffset(snapshot, text, safeOffset);
        if (unitHover != null) {
            return unitHover;
        }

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
            if (md == null && ctx != null && ctx.enclosingAtRule != null
                    && ctx.type == CssContextScanner.ContextType.PROPERTY_NAME) {
                md = CssDocumentationProvider.getDescriptorMarkdown(ctx.enclosingAtRule, word);
            }
            if (md == null && ctx != null && ctx.type == CssContextScanner.ContextType.PROPERTY_VALUE) {
                md = CssDocumentationProvider.getValueMarkdown(ctx.propertyName, word);
                if (md == null) {
                    md = CssDocumentationProvider.getColorMarkdown(word);
                }
            }
            if (md == null) {
                md = CssDocumentationProvider.getPropertyMarkdown(word);
            }
            if (md == null) {
                md = CssDocumentationProvider.getDocForToken(word);
            }
            if (md == null) {
                md = HtmlDocumentationProvider.getElementMarkdown(word);
            }
        }

        return md != null ? new Hover(snapshot.toRange(s, e), md) : null;
    }

    private static Hover resolveCstCssHover(TextSnapshot snapshot,
                                            String text,
                                            int safeOffset,
                                            CssContextScanner.CssContext ctx,
                                            CstNode node) {
        String nodeType = node.getType();
        // Tree-sitter node ranges are UTF-8 byte offsets; convert safely to UTF-16 char indices.
        int s = utf8ByteOffsetToCharIndex(text, node.getStartByte());
        int e = utf8ByteOffsetToCharIndex(text, node.getEndByte());
        if (s < 0 || e > text.length() || s >= e) return null;

        String word = text.substring(s, e).trim();
        if (word.isEmpty()) return null;

        // 1. Property or at-rule descriptor name
        if ("property_name".equals(nodeType)) {
            String md = null;
            if (ctx != null && ctx.enclosingAtRule != null) {
                md = CssDocumentationProvider.getDescriptorMarkdown(ctx.enclosingAtRule, word);
            }
            if (md == null) {
                md = CssDocumentationProvider.getPropertyMarkdown(word);
            }
            if (md != null) {
                return new Hover(snapshot.toRange(s, e), md);
            }
        }

        // 2. At-rule or at-keyword
        if ("at_keyword".equals(nodeType) || "at_rule".equals(nodeType)
                || "media_statement".equals(nodeType) || word.startsWith("@")) {
            String atRule = word.startsWith("@") ? word : "@" + word;
            String md = CssDocumentationProvider.getAtRuleMarkdown(atRule);
            if (md != null) {
                return new Hover(snapshot.toRange(s, e), md);
            }
        }

        // 3. Pseudo-class
        if ("pseudo_class_selector".equals(nodeType) || "pseudo_class_name".equals(nodeType)) {
            String pseudo = word.startsWith(":") ? word : ":" + word;
            String md = CssDocumentationProvider.getPseudoClassMarkdown(pseudo);
            if (md != null) {
                return new Hover(snapshot.toRange(s, e), md);
            }
        }

        // 4. Pseudo-element
        if ("pseudo_element_selector".equals(nodeType) || "pseudo_element_name".equals(nodeType)) {
            String pseudo = word.startsWith("::") ? word : "::" + word;
            String md = CssDocumentationProvider.getPseudoElementMarkdown(pseudo);
            if (md != null) {
                return new Hover(snapshot.toRange(s, e), md);
            }
        }

        // 5. HTML element selector in CSS
        if ("tag_name".equals(nodeType)) {
            String md = HtmlDocumentationProvider.getElementMarkdown(word);
            if (md != null) {
                return new Hover(snapshot.toRange(s, e), md);
            }
        }

        // 6. Function call
        if ("function_name".equals(nodeType) || "call_expression".equals(nodeType)) {
            String md = CssDocumentationProvider.getFunctionMarkdown(word);
            if (md != null) {
                return new Hover(snapshot.toRange(s, e), md);
            }
        }

        // 7. Numeric units (e.g. 100dvh, 2rem)
        if ("unit".equals(nodeType) || "integer_value".equals(nodeType) || "float_value".equals(nodeType)) {
            Hover unitHover = resolveUnitAtOffset(snapshot, text, safeOffset);
            if (unitHover != null) {
                return unitHover;
            }
        }

        // 8. Property values, colors, and keywords
        if ("plain_value".equals(nodeType) || "property_value".equals(nodeType)) {
            String md = CssDocumentationProvider.getValueMarkdown(ctx != null ? ctx.propertyName : null, word);
            if (md == null) {
                md = CssDocumentationProvider.getColorMarkdown(word);
            }
            if (md == null) {
                md = CssDocumentationProvider.getDocForToken(word);
            }
            if (md != null) {
                return new Hover(snapshot.toRange(s, e), md);
            }
        }

        return null;
    }

    private static Hover resolveUnitAtOffset(TextSnapshot snapshot, String text, int offset) {
        int len = text.length();
        if (offset < 0 || offset >= len) return null;
        char ch = text.charAt(offset);
        if (!Character.isLetter(ch) && ch != '%') return null;

        int uStart = offset;
        while (uStart > 0 && (Character.isLetter(text.charAt(uStart - 1)) || text.charAt(uStart - 1) == '%')) {
            uStart--;
        }
        int uEnd = offset;
        while (uEnd < len && (Character.isLetter(text.charAt(uEnd)) || text.charAt(uEnd) == '%')) {
            uEnd++;
        }
        // Only treat as a CSS unit when immediately preceded by a digit (e.g. 100dvh, 1.5rem, 50%)
        if (uStart == 0 || !Character.isDigit(text.charAt(uStart - 1))) {
            return null;
        }
        String unit = text.substring(uStart, uEnd);
        String md = CssDocumentationProvider.getUnitMarkdown(unit);
        return md != null ? new Hover(snapshot.toRange(uStart, uEnd), md) : null;
    }

    /**
     * Converts a UTF-8 byte offset from Tree-sitter into a clamped UTF-16 char index
     * without allocating byte arrays.
     */
    static int utf8ByteOffsetToCharIndex(String text, int targetByteOffset) {
        if (text == null || targetByteOffset <= 0) return 0;
        int len = text.length();
        int bytes = 0;
        int i = 0;
        while (i < len && bytes < targetByteOffset) {
            char c = text.charAt(i);
            if (c < 0x80) {
                bytes += 1;
                i += 1;
            } else if (c < 0x800) {
                bytes += 2;
                i += 1;
            } else if (Character.isHighSurrogate(c) && i + 1 < len && Character.isLowSurrogate(text.charAt(i + 1))) {
                bytes += 4;
                i += 2;
            } else {
                bytes += 3;
                i += 1;
            }
        }
        return Math.min(i, len);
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
        Pattern pattern = Pattern.compile(Pattern.quote(varName) + "\\s*:\\s*([^;}\\n]+)");
        Matcher matcher = pattern.matcher(text);
        if (matcher.find()) {
            return matcher.group(1).trim();
        }
        return null;
    }
}
