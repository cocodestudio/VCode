package com.cocode.vcode.ide.core.hover;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterNativePort;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.diagnostic.util.KnownElements;
import com.cocode.vcode.ide.core.language.api.LanguagePlugin;
import com.cocode.vcode.ide.core.language.html.HtmlDocumentationProvider;
import com.cocode.vcode.ide.core.language.html.HtmlLexer;
import com.cocode.vcode.ide.core.language.html.HtmlParser;
import com.cocode.vcode.ide.core.language.html.HtmlSyntaxTree;
import com.cocode.vcode.ide.core.language.html.HtmlTokenStream;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.model.Hover;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.servers.HtmlEmbeddedProjector;
import com.cocode.vcode.ide.core.lsp.servers.JsLspServer;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.language.treesitter.CstNode;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterCursor;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.util.List;
import java.util.Locale;

/**
 * Rich documentation hover provider for HTML documents.
 * Resolves element tags, attributes, and embedded CSS and JavaScript regions with 1:1 coordinates.
 */
public final class HtmlHoverProvider implements LanguagePlugin.HoverProvider {

    private final CssHoverProvider cssHoverProvider = new CssHoverProvider();

    @Nullable
    @Override
    public Hover provideHover(@NonNull TextSnapshot snapshot,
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
                    return jsServer.hover(vJs, position);
                }
            }
        }

        // 2. Fast-path: query cached native Tree-sitter CST
        if (TreeSitterNativePort.Global.get().isAvailable()) {
            try (CstLease lease = LanguageServiceFacade.getInstance().acquireLatestCstLease(snapshot.getUri())) {
                if (lease != null && !lease.isClosed() && lease.nativeTreePtr() != 0L) {
                    TreeSitterCursor cursor = TreeSitterCursor.fromLease(lease);
                    CstNode node = cursor.getNodeAt(offset);
                    if (node != null) {
                        Hover hover = resolveCstHtmlHover(snapshot, text, offset, cursor, node);
                        if (hover != null) {
                            return hover;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        // Fallback: Parse HTML syntax tree to resolve tags and attributes under caret
        try {
            HtmlTokenStream stream = HtmlLexer.tokenize(text);
            com.cocode.vcode.ide.core.language.js.ParseResult result = HtmlParser.parse(text, stream);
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
                            if (valAttrCheck(valMd)) {
                                LspRange range = snapshot.toRange(valStart, end);
                                return new Hover(range, valMd);
                            }
                        }

                        String md = HtmlDocumentationProvider.getAttributeMarkdown(parentTag, attrName);
                        if (md != null) {
                            md = appendDeprecationIfMissing(md, attrName);
                            LspRange range = snapshot.toRange(start, start + attrName.length());
                            return new Hover(range, md);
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

private static boolean valAttrCheck(String valMd) {
    return valMd != null;
}

private static Hover createElementHover(TextSnapshot snapshot, String tagName, int start, int end) {
    String md = HtmlDocumentationProvider.getElementMarkdown(tagName);
    if (md == null) {
        md = "### `<" + tagName + ">`\n\nHTML Element\n\n" +
                "[MDN Reference](https://developer.mozilla.org/en-US/docs/Web/HTML/Element/" + tagName.toLowerCase(Locale.ROOT) + ")";
    }
    LspRange range = snapshot.toRange(start, end);
    return new Hover(range, md);
}

private static Hover fallbackHoverScan(TextSnapshot snapshot, String text, int offset) {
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
            return new Hover(snapshot.toRange(start, e + 1 <= len && text.charAt(e) == '>' ? e + 1 : e), md);
        }
    }

    return null;
}

private static Hover resolveCstHtmlHover(TextSnapshot snapshot,
                                         String text,
                                         int offset,
                                         TreeSitterCursor cursor,
                                         CstNode node) {
    String nodeType = node.getType();

    // 1. Tag name hovered directly
    if ("tag_name".equals(nodeType)) {
        String tagName = cursor.getNodeText(node);
        if (tagName == null || tagName.isEmpty()) {
            tagName = text.substring(node.getStartByte(), node.getEndByte());
        }
        return createElementHover(snapshot, tagName, node.getStartByte(), node.getEndByte());
    }

    // 2. Attribute name hovered
    if ("attribute_name".equals(nodeType)) {
        String attrName = cursor.getNodeText(node);
        if (attrName == null || attrName.isEmpty()) {
            attrName = text.substring(node.getStartByte(), node.getEndByte());
        }
        String parentTag = findParentTagFromText(text, node.getStartByte());
        String md = HtmlDocumentationProvider.getAttributeMarkdown(parentTag, attrName);
        if (md != null) {
            md = appendDeprecationIfMissing(md, attrName);
            LspRange range = snapshot.toRange(node.getStartByte(), node.getEndByte());
            return new Hover(range, md);
        }
    }

    // 3. Attribute value hovered
    if ("attribute_value".equals(nodeType) || "quoted_attribute_value".equals(nodeType)) {
        int s = node.getStartByte();
        int e = node.getEndByte();
        String rawVal = cursor.getNodeText(node);
        if (rawVal == null || rawVal.isEmpty()) {
            rawVal = text.substring(s, e);
        }
        String attrVal = rawVal;
        if ((rawVal.startsWith("\"") && rawVal.endsWith("\"")) || (rawVal.startsWith("'") && rawVal.endsWith("'"))) {
            if (rawVal.length() >= 2) {
                attrVal = rawVal.substring(1, rawVal.length() - 1);
                s++;
                e--;
            }
        }
        String parentTag = findParentTagFromText(text, node.getStartByte());
        String attrName = findAttributeNameBeforeOffset(text, node.getStartByte());
        String valMd = HtmlDocumentationProvider.getAttributeValueMarkdown(parentTag, attrName, attrVal);
        if (valMd != null) {
            LspRange range = snapshot.toRange(s, e);
            return new Hover(range, valMd);
        }
        if (attrName != null) {
            String md = HtmlDocumentationProvider.getAttributeMarkdown(parentTag, attrName);
            if (md != null) {
                LspRange range = snapshot.toRange(s, e);
                return new Hover(range, md);
            }
        }
    }

        // 4. Cursor on start_tag or end_tag boundary containing tag name
        if ("start_tag".equals(nodeType) || "self_closing_tag".equals(nodeType) || "end_tag".equals(nodeType)) {
            int open = text.indexOf('<', node.getStartByte());
            if (open >= 0 && open <= offset) {
                int tStart = open + 1;
                if (tStart < text.length() && text.charAt(tStart) == '/') {
                    tStart++;
                }
                int tEnd = tStart;
                while (tEnd < text.length() && (Character.isLetterOrDigit(text.charAt(tEnd)) || text.charAt(tEnd) == '-')) {
                    tEnd++;
                }
                if (offset >= tStart && offset <= tEnd) {
                    String tagName = text.substring(tStart, tEnd);
                    return createElementHover(snapshot, tagName, tStart, tEnd);
                }
            }
        }

        return null;
    }

    private static String appendDeprecationIfMissing(String md, String attrName) {
        if (md == null || attrName == null || md.contains("@deprecated")) {
            return md;
        }
        String deprecated = KnownElements.DEPRECATED_ATTRIBUTES.get(attrName.toLowerCase(Locale.ROOT));
        if (deprecated != null) {
            return md + "\n\n@deprecated " + deprecated;
        }
        return md;
    }

    private static String findParentTagFromText(String text, int offset) {
        int open = text.lastIndexOf('<', offset);
        if (open >= 0) {
            int i = open + 1;
            if (i < text.length() && text.charAt(i) == '/') {
                i++;
            }
            int start = i;
            while (i < text.length() && (Character.isLetterOrDigit(text.charAt(i)) || text.charAt(i) == '-')) {
                i++;
            }
            if (i > start) {
                return text.substring(start, i);
            }
        }
        return null;
    }

    private static String findAttributeNameBeforeOffset(String text, int offset) {
        int eq = text.lastIndexOf('=', offset);
        if (eq >= 0) {
            int e = eq;
            while (e > 0 && Character.isWhitespace(text.charAt(e - 1))) e--;
            int s = e;
            while (s > 0 && (Character.isLetterOrDigit(text.charAt(s - 1)) || text.charAt(s - 1) == '-' || text.charAt(s - 1) == ':')) {
                s--;
            }
            if (e > s) {
                return text.substring(s, e);
            }
        }
        return null;
    }
}