package com.cocode.vcode.ide.core.hover;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.extension.LanguageServiceProviderRegistry;
import com.cocode.vcode.ide.core.language.html.HtmlDocumentationProvider;
import com.cocode.vcode.ide.core.language.html.HtmlLexer;
import com.cocode.vcode.ide.core.language.html.HtmlParser;
import com.cocode.vcode.ide.core.language.html.HtmlSyntaxTree;
import com.cocode.vcode.ide.core.language.html.HtmlTokenStream;
import com.cocode.vcode.ide.core.language.js.ParseResult;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.HoverInfo;
import com.cocode.vcode.ide.core.lsp.LspRange;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.servers.HtmlEmbeddedProjector;
import com.cocode.vcode.ide.core.lsp.servers.JsLspServer;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.util.List;
import java.util.Locale;

/**
 * Rich documentation hover provider for HTML documents.
 * Resolves element tags, attributes, and embedded CSS and JavaScript regions with 1:1 coordinates.
 */
public final class HtmlHoverProvider implements LanguageServiceProviderRegistry.HoverProvider {

    private final CssHoverProvider cssHoverProvider = new CssHoverProvider();

    @Nullable
    @Override
    public HoverInfo provideHover(@NonNull TextSnapshot snapshot,
                                  @NonNull LspPosition position,
                                  @Nullable CancellationToken token) {
        if (token != null && token.isCancelled()) return null;
        int offset = snapshot.toOffset(position);
        if (offset < 0 || offset > snapshot.length()) return null;

        String text = snapshot.getText();
        if (text.isEmpty()) return null;

        // 1. Delegate to sub-languages inside embedded <style> and <script> regions
        List<HtmlEmbeddedProjector.EmbeddedRegion> regions = HtmlEmbeddedProjector.findEmbeddedRegions(text);
        HtmlEmbeddedProjector.EmbeddedRegion region = HtmlEmbeddedProjector.getRegionAt(regions, offset);
        if (region != null) {
            if (region.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_CSS) {
                TextSnapshot vCss = HtmlEmbeddedProjector.createVirtualCssSnapshot(snapshot, regions);
                if (vCss != null) {
                    return cssHoverProvider.provideHover(vCss, position, token);
                }
            } else if (region.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS) {
                TextSnapshot vJs = HtmlEmbeddedProjector.createVirtualJsSnapshot(snapshot, regions);
                if (vJs != null) {
                    JsLspServer jsServer = new JsLspServer(null);
                    com.cocode.vcode.ide.core.lsp.LspPosition legacyPos =
                            new com.cocode.vcode.ide.core.lsp.LspPosition(position.line, position.character);
                    return jsServer.hover(vJs.toLspDocument(), legacyPos);
                }
            }
        }

        // 2. Parse HTML syntax tree to resolve tags and attributes under caret
        try {
            HtmlTokenStream stream = HtmlLexer.tokenize(text);
            ParseResult result = HtmlParser.parse(text, stream);
            HtmlSyntaxTree tree = result != null ? result.htmlTree : null;
            if (tree != null) {
                for (int i = 1; i < tree.nodeCount; i++) {
                    if (token != null && token.isCancelled()) return null;
                    int start = tree.nodeStart[i];
                    int end = tree.nodeEnd[i];
                    if (offset < start || offset > end) continue;

                    int type = tree.nodeType[i];
                    if (type == HtmlSyntaxTree.N_ELEMENT) {
                        String tagName = tree.nodeName[i];
                        if (tagName != null && !tagName.isEmpty()) {
                            // Check if cursor is on the open tag name or close tag name
                            int openTagEnd = start + 1 + tagName.length();
                            if (offset >= start && offset <= openTagEnd) {
                                return createElementHover(snapshot, tagName, start, openTagEnd);
                            }
                            int closeTagIdx = text.toLowerCase(Locale.ROOT).lastIndexOf("</" + tagName.toLowerCase(Locale.ROOT), end);
                            if (closeTagIdx >= 0 && offset >= closeTagIdx && offset <= end) {
                                return createElementHover(snapshot, tagName, closeTagIdx, end);
                            }
                        }
                    } else if (type == HtmlSyntaxTree.N_ATTRIBUTE) {
                        String attrName = tree.nodeName[i];
                        if (attrName != null && !attrName.isEmpty()) {
                            String parentTag = null;
                            int parent = tree.nodeParent[i];
                            if (parent > 0 && parent < tree.nodeCount && tree.nodeType[parent] == HtmlSyntaxTree.N_ELEMENT) {
                                parentTag = tree.nodeName[parent];
                            }

                            int valStart = tree.nodeExtra[i];
                            String attrVal = tree.nodeValue[i];
                            if (attrVal != null && valStart > 0 && offset >= valStart) {
                                String valMd = HtmlDocumentationProvider.getAttributeValueMarkdown(parentTag, attrName, attrVal);
                                if (valMd != null) {
                                    LspRange range = snapshot.toRange(valStart, end);
                                    return new HoverInfo(range, valMd);
                                }
                            }

                            String md = HtmlDocumentationProvider.getAttributeMarkdown(parentTag, attrName);
                            if (md != null) {
                                LspRange range = snapshot.toRange(start, start + attrName.length());
                                return new HoverInfo(range, md);
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        // 3. Fallback scanner for resilient word extraction under cursor
        return fallbackHoverScan(snapshot, text, offset);
    }

    private static HoverInfo createElementHover(TextSnapshot snapshot, String tagName, int start, int end) {
        String md = HtmlDocumentationProvider.getElementMarkdown(tagName);
        if (md == null) {
            md = "### `<" + tagName + ">`\n\nHTML Element\n\n" +
                    "[MDN Reference](https://developer.mozilla.org/en-US/docs/Web/HTML/Element/" + tagName.toLowerCase(Locale.ROOT) + ")";
        }
        LspRange range = snapshot.toRange(start, end);
        return new HoverInfo(range, md);
    }

    private static HoverInfo fallbackHoverScan(TextSnapshot snapshot, String text, int offset) {
        int len = text.length();
        int safeOffset = Math.min(offset, len - 1);
        if (safeOffset < 0) return null;

        // Scan backwards for word boundary
        int s = safeOffset;
        while (s > 0 && Character.isLetterOrDigit(text.charAt(s - 1))) {
            s--;
        }
        // Scan forwards for word boundary
        int e = safeOffset;
        while (e < len && Character.isLetterOrDigit(text.charAt(e))) {
            e++;
        }
        if (s >= e) return null;

        String word = text.substring(s, e).toLowerCase(Locale.ROOT);
        // Check if preceding character is '<' or '</'
        boolean isTag = (s > 0 && text.charAt(s - 1) == '<') ||
                (s > 1 && text.charAt(s - 2) == '<' && text.charAt(s - 1) == '/');

        if (isTag) {
            String md = HtmlDocumentationProvider.getElementMarkdown(word);
            if (md != null) {
                int start = (s > 1 && text.charAt(s - 1) == '/') ? s - 2 : s - 1;
                return new HoverInfo(snapshot.toRange(start, e + 1 <= len && text.charAt(e) == '>' ? e + 1 : e), md);
            }
        }

        return null;
    }
}
