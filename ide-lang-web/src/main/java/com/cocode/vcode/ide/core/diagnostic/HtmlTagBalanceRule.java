package com.cocode.vcode.ide.core.diagnostic;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.diagnostic.util.KnownElements;
import com.cocode.vcode.ide.core.language.html.HtmlSyntaxTree;
import com.cocode.vcode.ide.core.language.js.ParseResult;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.index.IndexedParseState;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity;
import com.cocode.vcode.ide.core.vfs.VirtualFile;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Diagnostic rule detecting unclosed and mismatched HTML tags.
 * Validates document tag balance using AST error recovery and a streaming tag stack.
 */
public class HtmlTagBalanceRule implements DiagnosticRule {

    public static final String ID = "html-tag-balance";

    private static final Set<String> OPTIONAL_CLOSING_TAGS = new HashSet<>(Arrays.asList(
            "p", "li", "tr", "td", "th", "dt", "dd", "option", "optgroup", "rt", "rp"
    ));

    @NonNull
    @Override
    public String getId() {
        return ID;
    }

    @NonNull
    @Override
    public String[] getSupportedLanguages() {
        return new String[]{"html"};
    }

    @NonNull
    @Override
    public DiagnosticLane getLane() {
        return DiagnosticLane.SLOW;
    }

    @Override
    public void check(@NonNull VirtualFile file,
                      @NonNull IndexedParseState state,
                      @NonNull DiagnosticCollector out,
                      @Nullable CancellationToken token) {
        if (!(state instanceof ParseResult)) return;
        ParseResult parse = (ParseResult) state;
        String text = parse.source;
        if (text == null || text.trim().isEmpty()) return;

        KnownElements.ensureLoaded();

        Set<Integer> reportedOffsets = new HashSet<>();

        // 1. Inspect HtmlSyntaxTree unclosed error nodes
        if (parse.htmlTree != null) {
            HtmlSyntaxTree tree = parse.htmlTree;
            for (int i = 1; i < tree.nodeCount; i++) {
                if (token != null && token.isCancelled()) return;
                if (tree.nodeType[i] == HtmlSyntaxTree.N_ERROR && "Unclosed".equals(tree.nodeValue[i])) {
                    String tagName = tree.nodeName[i];
                    if (tagName != null && OPTIONAL_CLOSING_TAGS.contains(tagName.toLowerCase())) {
                        continue;
                    }
                    int start = tree.nodeStart[i];
                    int end = tree.nodeEnd[i] > start ? tree.nodeEnd[i] : Math.min(text.length(), start + (tagName != null ? tagName.length() + 2 : 5));
                    reportedOffsets.add(start);

                    Map<String, Object> data = new HashMap<>();
                    data.put("tag", tagName != null ? tagName : "");
                    data.put("unclosed", true);

                    out.report(new Diagnostic(
                            SyntaxErrorRule.toRange(text, start, end),
                            DiagnosticSeverity.ERROR,
                            "HTML_UNCLOSED_TAG",
                            "html",
                            "Unclosed tag '<" + (tagName != null ? tagName : "") + ">'",
                            null,
                            data
                    ));
                }
            }
        }

        // 2. Streaming tag parser for unclosed tags at EOF or syntax boundaries
        Deque<TagEntry> stack = new ArrayDeque<>();
        int len = text.length();
        int i = 0;

        while (i < len) {
            if (token != null && token.isCancelled()) return;

            if (text.charAt(i) == '<') {
                int tagStart = i;
                if (i + 1 < len && text.charAt(i + 1) == '!') {
                    // Comment or doctype
                    if (text.startsWith("<!--", i)) {
                        int cEnd = text.indexOf("-->", i + 4);
                        i = cEnd != -1 ? cEnd + 3 : len;
                        continue;
                    } else {
                        int dEnd = text.indexOf('>', i + 2);
                        i = dEnd != -1 ? dEnd + 1 : len;
                        continue;
                    }
                }

                boolean isClosing = (i + 1 < len && text.charAt(i + 1) == '/');
                int nameStart = isClosing ? i + 2 : i + 1;
                while (nameStart < len && Character.isWhitespace(text.charAt(nameStart))) nameStart++;

                int nameEnd = nameStart;
                while (nameEnd < len) {
                    char c = text.charAt(nameEnd);
                    if (Character.isLetterOrDigit(c) || c == '-' || c == '_' || c == ':') {
                        nameEnd++;
                    } else {
                        break;
                    }
                }

                if (nameEnd > nameStart) {
                    String tagName = text.substring(nameStart, nameEnd).toLowerCase();
                    int tagEnd = text.indexOf('>', nameEnd);
                    int tagCloseOffset = (tagEnd != -1) ? tagEnd + 1 : len;

                    boolean isSelfClosing = false;
                    if (tagEnd > 0 && text.charAt(tagEnd - 1) == '/') {
                        isSelfClosing = true;
                    }
                    if (KnownElements.VOID_ELEMENTS.contains(tagName)) {
                        isSelfClosing = true;
                    }

                    if (isClosing) {
                        // Match against open tags on the stack
                        TagEntry matched = null;
                        for (TagEntry open : stack) {
                            if (open.tagName.equals(tagName)) {
                                matched = open;
                                break;
                            }
                        }

                        if (matched != null) {
                            while (!stack.isEmpty()) {
                                TagEntry top = stack.pop();
                                if (top == matched) {
                                    break;
                                }
                                // Intermediate tags that were skipped and not optional
                                if (!OPTIONAL_CLOSING_TAGS.contains(top.tagName) && !reportedOffsets.contains(top.startOffset)) {
                                    reportedOffsets.add(top.startOffset);
                                    Map<String, Object> data = new HashMap<>();
                                    data.put("tag", top.tagName);
                                    data.put("unclosed", true);

                                    out.report(new Diagnostic(
                                            SyntaxErrorRule.toRange(text, top.startOffset, top.endOffset),
                                            DiagnosticSeverity.ERROR,
                                            "HTML_UNCLOSED_TAG",
                                            "html",
                                            "Unclosed tag '<" + top.tagName + ">'",
                                            null,
                                            data
                                    ));
                                }
                            }
                        }
                    } else if (!isSelfClosing) {
                        stack.push(new TagEntry(tagName, tagStart, tagCloseOffset));
                    }

                    i = tagCloseOffset;
                    continue;
                }
            }
            i++;
        }

        // Check unclosed tags remaining on the stack at EOF
        while (!stack.isEmpty()) {
            TagEntry top = stack.pop();
            if (!OPTIONAL_CLOSING_TAGS.contains(top.tagName) && !reportedOffsets.contains(top.startOffset)) {
                reportedOffsets.add(top.startOffset);
                Map<String, Object> data = new HashMap<>();
                data.put("tag", top.tagName);
                data.put("unclosed", true);

                out.report(new Diagnostic(
                        SyntaxErrorRule.toRange(text, top.startOffset, top.endOffset),
                        DiagnosticSeverity.ERROR,
                        "HTML_UNCLOSED_TAG",
                        "html",
                        "Unclosed tag '<" + top.tagName + ">'",
                        null,
                        data
                ));
            }
        }
    }

    private static final class TagEntry {
        final String tagName;
        final int startOffset;
        final int endOffset;

        TagEntry(String tagName, int startOffset, int endOffset) {
            this.tagName = tagName;
            this.startOffset = startOffset;
            this.endOffset = endOffset;
        }
    }
}
