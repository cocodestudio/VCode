package com.cocode.vcode.ide.core.language.html;

import com.cocode.vcode.ide.core.autocomplete.AutoCompleteEngine;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterNativePort;
import com.cocode.vcode.ide.core.autocomplete.EmmetParser;
import com.cocode.vcode.ide.core.autocomplete.PathAutoCompleteEngine;
import com.cocode.vcode.ide.core.completion.staticdata.TwoTierIndex;
import com.cocode.vcode.ide.core.language.css.CssAutoCompleteEngine;
import com.cocode.vcode.ide.core.language.js.CompletionRequestContext;
import com.cocode.vcode.ide.core.language.js.JsAutoCompleteEngine;
import com.cocode.vcode.ide.core.language.treesitter.CstContextResolver;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterNativePort;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.presentation.CompletionPresentationNormalizer;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Context-aware completion engine for HTML source code.
 *
 * <p>Features:
 * <ul>
 *   <li>Fuzzy scoring via {@link AutoCompleteEngine#fuzzyFilter}</li>
 *   <li>Tag completions with self-closing awareness (void elements get {@code />})</li>
 *   <li>Attribute completions per tag + global HTML attributes</li>
 *   <li>Attribute-value enumerations (e.g., {@code type="…"} → text, email, checkbox…)</li>
 *   <li>Inline {@code style="…"} delegates to {@link CssAutoCompleteEngine}</li>
 *   <li>Inline {@code on*="…"} event-handler attributes delegate to {@link JsAutoCompleteEngine}</li>
 *   <li>Embedded {@code <style>} and {@code <script>} block delegation</li>
 *   <li>File-path completions for {@code src}, {@code href}, {@code action}, {@code data} attributes</li>
 *   <li>Emmet expansion with cursor positioning</li>
 *   <li>Closing-tag auto-suggestion on {@code </}</li>
 * </ul>
 */
public class HtmlAutoCompleteEngine extends AutoCompleteEngine {

    // Patterns removed in favor of high-performance State Machine parser

    // Instance state
    private TwoTierIndex tagIndex;
    private final List<CompletionItem> tagItems = new ArrayList<>();
    private final HtmlTagParser tagParser = new HtmlTagParser();
    private final Map<String, List<CompletionItem>> attrMap = new HashMap<>();

    private final PathAutoCompleteEngine pathEngine;
    private final HtmlEmbeddedCompletionRouter embeddedRouter;
    private File currentFile;
    private String htmlBoilerplate;

    public HtmlAutoCompleteEngine() {
        super();
        loadTags();
        CssAutoCompleteEngine cssEngine = new CssAutoCompleteEngine();
        JsAutoCompleteEngine jsEngine = new JsAutoCompleteEngine();
        this.embeddedRouter = new HtmlEmbeddedCompletionRouter(cssEngine, jsEngine);
        this.pathEngine = new PathAutoCompleteEngine();
    }

    /**
     * Kept for caller compatibility while the HTML engine is pure Java.
     */
    public HtmlAutoCompleteEngine(Object ignoredContext) {
        this();
    }

    @Override
    protected String getLanguageId() {
        return "html";
    }

    @Override
    public String getTriggerCharacters() {
        return "<'/\"!=:@-.*+^#&";
    }

    @Override
    public void setCurrentFile(File file) {
        super.setCurrentFile(file);
        this.currentFile = file;
        if (pathEngine != null) {
            pathEngine.setCurrentFile(file);
        }
        embeddedRouter.setCurrentFile(file);
    }

    // Tag loading

    /**
     * Initialises HTML tag completions and per-tag attribute lists from shared static registries.
     */
    private void loadTags() {
        tagItems.clear();
        tagItems.addAll(com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader.getHtmlTagCompletionItems());
        try {
            List<CompletionItem> snippets = com.cocode.vcode.ide.core.snippet.TextMateSnippetRegistry.getInstance().getSnippetCompletionItems("html");
            if (snippets != null && !snippets.isEmpty()) {
                tagItems.addAll(snippets);
            }
        } catch (Exception ignored) {
        }
        tagIndex = new TwoTierIndex(tagItems);
        attrMap.clear();
        attrMap.putAll(com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader.getHtmlTagAttributeMap());
        htmlBoilerplate = com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader.getHtmlBoilerplate();
    }

    // Main entry point
    @Override
    public List<CompletionItem> getSuggestions(String fullText, int cursorPos) {
        if (fullText == null || cursorPos < 0 || cursorPos > fullText.length()) {
            return new ArrayList<>();
        }

        String lineBefore = getLineBeforeCursor(fullText, cursorPos);
        String trimmed = lineBefore.trim();
        String word = getWordBeforeCursor(fullText, cursorPos);

        // 1. Embedded <script>...</script> and <style>...</style> delegation MUST run first,
        // before HTML '>', comment, DOCTYPE, or entity checks can intercept embedded syntax.
        HtmlTagParser.HtmlContext cstHtmlCtx = null;
        try (CstLease lease = acquireActiveCstLease(fullText, "html")) {
            List<CompletionItem> embeddedItems = embeddedRouter.tryEmbeddedRegionCompletions(fullText, cursorPos, lineBefore, lease);
            if (embeddedItems != null) {
                return embeddedItems;
            }
            if (lease != null && lease.nativeTreePtr() != 0L && TreeSitterNativePort.Global.get().isAvailable()) {
                cstHtmlCtx = CstContextResolver.resolveHtmlContextFromLease(lease, fullText, cursorPos);
            }
        }

        // 2. Suppress inside HTML comments (checked before inline attributes and other HTML triggers)
        if (isInsideComment(fullText, cursorPos)) {
            return new ArrayList<>();
        }
        HtmlTagParser.HtmlContext ctx = (cstHtmlCtx != null)
                ? cstHtmlCtx
                : HtmlTagParser.parseContext(fullText, cursorPos);
        if (ctx.isInsideComment) {
            return Collections.emptyList();
        }

        // 3. Inline style="..." and on*="..." attributes delegate immediately before '>' or '&' checks
        List<CompletionItem> inlineItems = embeddedRouter.tryInlineAttributeDelegation(fullText, ctx);
        if (inlineItems != null) {
            return inlineItems;
        }

        // Tag closure '>': directly after typing '>', suppress completion popup for HTML tags
        if (lineBefore.endsWith(">")) {
            return Collections.emptyList();
        }

        // DOCTYPE completions (e.g. <!DOCTYPE html> or comment boilerplate)
        int lastLt = lineBefore.lastIndexOf('<');
        if (lastLt >= 0 && (trimmed.startsWith("<!") || trimmed.startsWith("<!--"))) {
            String prefix = lineBefore.substring(lastLt);
            List<CompletionItem> doctypeResults = fuzzyFilter(HtmlDefinitions.getDoctypeItems(), prefix);
            if (!doctypeResults.isEmpty()) {
                List<CompletionItem> out = new ArrayList<>();
                for (CompletionItem ci : doctypeResults) {
                    CompletionItem copy = new CompletionItem(ci);
                    copy.setReplaceLength(prefix.length());
                    out.add(copy);
                }
                return out;
            }
        }

        // HTML entity completions when typing '&'
        if (!lineBefore.isEmpty()) {
            int ampIdx = lineBefore.lastIndexOf('&');
            if (ampIdx >= 0) {
                String afterAmp = lineBefore.substring(ampIdx + 1);
                if (!afterAmp.contains(";") && !afterAmp.contains(" ") && afterAmp.length() <= 10) {
                    boolean insideCode = (("script".equalsIgnoreCase(ctx.unclosedTag) || "style".equalsIgnoreCase(ctx.unclosedTag)))
                            || (ctx.isInsideAttributeValue && ctx.currentAttributeName != null &&
                            (ctx.currentAttributeName.startsWith("on") || "style".equalsIgnoreCase(ctx.currentAttributeName)));
                    if (!insideCode) {
                        String entityFilter = "&" + afterAmp;
                        List<CompletionItem> entityResults = fuzzyFilter(HtmlDefinitions.getEntityItems(), entityFilter);
                        if (!entityResults.isEmpty()) {
                            List<CompletionItem> out = new ArrayList<>();
                            for (CompletionItem ci : entityResults) {
                                CompletionItem copy = new CompletionItem(ci);
                                copy.setReplaceLength(entityFilter.length());
                                out.add(copy);
                            }
                            return out;
                        }
                    }
                }
            }
        }

        // 7. Closing Tag Context (Explicitly typing "</")
        // Guarded: only triggers if cursor is typing directly after "</"
        int lastCloseTagIdx = lineBefore.lastIndexOf("</");
        if (ctx.isInsideCloseTag || (lastCloseTagIdx != -1 && isDirectlyAfterCloseTag(lineBefore, lastCloseTagIdx))) {
            if (lastCloseTagIdx != -1) {
                String afterSlash = lineBefore.substring(lastCloseTagIdx + 2);
                boolean validTagChars = true;
                for (int i = 0; i < afterSlash.length(); i++) {
                    char ch = afterSlash.charAt(i);
                    if (!Character.isLetterOrDigit(ch) && ch != '-' && ch != '_') {
                        validTagChars = false;
                        break;
                    }
                }
                if (validTagChars) {
                    List<String> unclosedTags = new ArrayList<>(ctx.openTags);
                    if (unclosedTags.isEmpty() && ctx.unclosedTag != null && !ctx.unclosedTag.isEmpty()) {
                        unclosedTags.add(ctx.unclosedTag);
                    }
                    if (unclosedTags.isEmpty()) {
                        try {
                            HtmlTokenStream tokens = HtmlLexer.tokenize(fullText);
                            com.cocode.vcode.ide.core.language.js.ParseResult parseRes = HtmlParser.parse(fullText, tokens);
                            int elem = parseRes.htmlTree.getEnclosingElement(cursorPos);
                            while (elem > 0 && elem < parseRes.htmlTree.nodeCount) {
                                if (parseRes.htmlTree.nodeType[elem] == HtmlSyntaxTree.N_ELEMENT && parseRes.htmlTree.nodeName[elem] != null) {
                                    String name = parseRes.htmlTree.nodeName[elem];
                                    if (!unclosedTags.contains(name)) {
                                        unclosedTags.add(name);
                                    }
                                }
                                elem = parseRes.htmlTree.nodeParent[elem];
                            }
                        } catch (Exception ignored) {
                        }
                    }

                    if (!unclosedTags.isEmpty()) {
                        List<CompletionItem> result = new ArrayList<>();
                        for (String unclosedTag : unclosedTags) {
                            if (afterSlash.isEmpty() || unclosedTag.toLowerCase().startsWith(afterSlash.toLowerCase())) {
                                CompletionItem ci = new CompletionItem(
                                        "</" + unclosedTag + ">",
                                        "</" + unclosedTag + ">",
                                        "",
                                        CompletionItem.Type.TAG, 0);
                                CompletionPresentationNormalizer.applyKind(ci, "html.closeTag");
                                ci.setReplaceLength(2 + afterSlash.length());
                                result.add(ci);
                            }
                        }
                        if (!result.isEmpty()) {
                            return result;
                        }
                    }
                }
            }
            return Collections.emptyList();
        }

        // 8. Inside Open Tag Context
        if (ctx.isInsideOpenTag) {
            // 8a. Attribute Value position
            if (ctx.isInsideAttributeValue && ctx.currentAttributeName != null) {
                String attrName = ctx.currentAttributeName;
                String typedValue = ctx.currentAttributeValue != null ? ctx.currentAttributeValue : "";

                // File path attributes
                if (attrName.equals("src") || attrName.equals("href") || attrName.equals("action") ||
                        attrName.equals("formaction") || attrName.equals("poster") || attrName.equals("data") ||
                        attrName.equals("cite") || attrName.equals("manifest") || attrName.equals("srcset")) {
                    String pathQuery = getPathQuery(typedValue, attrName);
                    String parentTag = resolveEnclosingParentTag(ctx, fullText, cursorPos);
                    String linkRel = "link".equals(ctx.currentTagName)
                            ? extractAttributeFromCurrentTag(fullText, cursorPos, "rel") : null;
                    return getFileSuggestions(pathQuery, ctx.currentTagName, attrName, parentTag, linkRel);
                }

                int lastSpace = typedValue.lastIndexOf(' ');
                String attrWord = lastSpace != -1 ? typedValue.substring(lastSpace + 1) : typedValue;

                // class="..."
                if ("class".equals(attrName)) {
                    List<CompletionItem> classSource = new ArrayList<>(embeddedRouter.getCachedHtmlClassItems(fullText));
                    if (currentFile == null) {
                        appendWorkspaceSelectors(classSource, WorkspaceIndex.getInstance().getCssClassItems(), '.');
                    }
                    if (!classSource.isEmpty()) {
                        int lastWs = -1;
                        for (int i = typedValue.length() - 1; i >= 0; i--) {
                            if (Character.isWhitespace(typedValue.charAt(i))) {
                                lastWs = i;
                                break;
                            }
                        }
                        String activePrefix = lastWs != -1 ? typedValue.substring(lastWs + 1) : typedValue;

                        Set<String> alreadyChosen = new HashSet<>();
                        String[] tokens = typedValue.split("\\s+");
                        for (String t : tokens) {
                            if (!t.isEmpty()) alreadyChosen.add(t.toLowerCase(Locale.ROOT));
                        }
                        alreadyChosen.remove(activePrefix.toLowerCase(Locale.ROOT));

                        List<CompletionItem> candidates = new ArrayList<>();
                        for (CompletionItem ci : classSource) {
                            if (!alreadyChosen.contains(ci.getLabel().toLowerCase(Locale.ROOT))) {
                                CompletionItem copy = new CompletionItem(ci);
                                copy.setReplaceLength(activePrefix.length());
                                candidates.add(copy);
                            }
                        }

                        return fuzzyFilter(candidates, activePrefix);
                    }
                    return Collections.emptyList();
                }

                // id="..."
                if ("id".equals(attrName)) {
                    List<CompletionItem> idSource = new ArrayList<>(embeddedRouter.getCachedHtmlIdItems(fullText));
                    if (currentFile == null) {
                        appendWorkspaceSelectors(idSource, WorkspaceIndex.getInstance().getCssIdItems(), '#');
                    }
                    if (!idSource.isEmpty()) {
                        List<CompletionItem> res = fuzzyFilter(idSource, attrWord);
                        for (CompletionItem ci : res) {
                            ci.setReplaceLength(attrWord.length());
                        }
                        return res;
                    }
                    return Collections.emptyList();
                }

                // Known attribute values
                String[] values = HtmlDefinitions.getAttributeValues(ctx.currentTagName, attrName);
                if (values != null) {
                    boolean isMultiValue = "rel".equals(attrName) || "sandbox".equals(attrName)
                            || "autocomplete".equals(attrName) || "part".equals(attrName)
                            || "aria-haspopup".equals(attrName) || "role".equals(attrName);

                    String filterWord = typedValue;
                    Set<String> alreadyChosen = new HashSet<>();
                    if (isMultiValue) {
                        String[] tokens = typedValue.split("\\s+");
                        for (String t : tokens) {
                            if (!t.isEmpty()) alreadyChosen.add(t.toLowerCase());
                        }
                        if (lastSpace != -1) {
                            filterWord = typedValue.substring(lastSpace + 1);
                        }
                        alreadyChosen.remove(filterWord.toLowerCase());
                    }

                    List<CompletionItem> valItems = new ArrayList<>();
                    for (String v : values) {
                        if (isMultiValue && alreadyChosen.contains(v.toLowerCase())) continue;
                        String insertText = v;
                        if (!ctx.isQuotedAttributeValue && lastSpace == -1) {
                            insertText = "\"" + v + "\"";
                        }
                        CompletionItem ci = new CompletionItem(v, insertText, "",
                                CompletionItem.Type.VALUE, 0);
                        CompletionPresentationNormalizer.applyOrigin(ci, null, attrName);
                        String valDoc = HtmlDefinitions.getValueDocumentation(ctx.currentTagName, attrName, v);
                        if (valDoc != null && !valDoc.isEmpty()) {
                            ci.setDocumentation(valDoc);
                        }
                        ci.setReplaceLength(filterWord.length());
                        valItems.add(ci);
                    }
                    return fuzzyFilter(valItems, filterWord);
                }

                // In attribute values, tag names and attributes are forbidden
                return Collections.emptyList();
            }

            // 8b. Opening Tag Name position (typing directly after '<')
            if (ctx.isTypingTagName) {
                String tagPrefix = extractHtmlTagNamePrefix(fullText, cursorPos);
                List<CompletionItem> tagMatches = tagIndex != null ? tagIndex.filter(tagPrefix, MAX_SUGGESTIONS) : Collections.emptyList();
                if (tagMatches.isEmpty()) {
                    tagMatches = fuzzyFilter(tagItems, tagPrefix);
                }
                boolean hasLtBefore = lineBefore.lastIndexOf('<') >= 0 &&
                        lineBefore.lastIndexOf('<') == lineBefore.length() - tagPrefix.length() - 1;
                List<CompletionItem> out = new ArrayList<>(tagMatches.size());
                for (CompletionItem ci : tagMatches) {
                    CompletionItem copy = new CompletionItem(ci);
                    int rLen = (hasLtBefore && copy.getInsertText().startsWith("<")) ? (tagPrefix.length() + 1) : tagPrefix.length();
                    copy.setReplaceLength(rLen);
                    out.add(copy);
                }
                // Keep non-deprecated tags ahead of deprecated tags even on TwoTierIndex alphabetical prefix hits.
                out.sort((a, b) -> Integer.compare(b.getProximityBoost(), a.getProximityBoost()));
                return out;
            }

            // 8c. Attribute Name position (inside open tag, past tag name, before '=')
            com.cocode.vcode.ide.core.completion.staticdata.HtmlStaticCompletionDispatcher.Position pos =
                    com.cocode.vcode.ide.core.completion.staticdata.HtmlStaticCompletionDispatcher.detectPosition(fullText, cursorPos);
            List<CompletionItem> attrItems = com.cocode.vcode.ide.core.completion.staticdata.HtmlStaticCompletionDispatcher.buildCompletions(
                    pos == com.cocode.vcode.ide.core.completion.staticdata.HtmlStaticCompletionDispatcher.Position.ATTRIBUTE_NAME ? pos :
                            com.cocode.vcode.ide.core.completion.staticdata.HtmlStaticCompletionDispatcher.Position.ATTRIBUTE_NAME,
                    fullText, cursorPos);
            String attrPrefix = extractHtmlAttributePrefix(fullText, cursorPos);
            List<CompletionItem> filteredAttrs = fuzzyFilter(attrItems, attrPrefix);
            List<CompletionItem> outAttrs = new ArrayList<>(filteredAttrs.size());
            for (CompletionItem ci : filteredAttrs) {
                CompletionItem copy = new CompletionItem(ci);
                copy.setReplaceLength(attrPrefix.length());
                outAttrs.add(copy);
            }
            if (attrPrefix.isEmpty()) {
                outAttrs.sort((a, b) -> Integer.compare(b.getProximityBoost(), a.getProximityBoost()));
            }
            return outAttrs;
        }

        // 9. Text Content position (between tags, on blank lines, or outside tags)
        // Check Emmet first
        boolean inEmmetBraces = isInsideEmmetBraces(lineBefore);
        boolean inEmmetBrackets = isInsideEmmetBrackets(lineBefore);

        String emmetAbbr = getEmmetAbbreviationBeforeCursor(fullText, cursorPos);
        if (!inEmmetBraces && !inEmmetBrackets && emmetAbbr != null && !emmetAbbr.isEmpty() && !emmetAbbr.contains("<")) {
            String expanded = EmmetParser.expandHtml(emmetAbbr, htmlBoilerplate);
            if (expanded != null) {
                boolean isComplex = emmetAbbr.contains(".") || emmetAbbr.contains("#")
                        || emmetAbbr.contains(">") || emmetAbbr.contains("*")
                        || emmetAbbr.contains("+") || emmetAbbr.contains("^")
                        || emmetAbbr.contains("(") || emmetAbbr.contains("{")
                        || emmetAbbr.contains("[") || emmetAbbr.contains("]")
                        || emmetAbbr.contains(":")
                        || emmetAbbr.equals("!")
                        || emmetAbbr.startsWith("lorem")
                        || EmmetParser.isHtmlAlias(emmetAbbr);

                if (isComplex) {
                    CompletionItem emmetItem = new CompletionItem(emmetAbbr, expanded,
                            "", CompletionItem.Type.SNIPPET, 0);
                    CompletionPresentationNormalizer.applyKind(emmetItem, "emmet");
                    emmetItem.setReplaceLength(emmetAbbr.length());

                    if (cursorPos < fullText.length()) {
                        char nextChar = fullText.charAt(cursorPos);
                        if (nextChar == '}' && emmetAbbr.contains("{")) {
                            emmetItem.setReplaceAfterLength(1);
                        } else if (nextChar == ']' && emmetAbbr.contains("[")) {
                            emmetItem.setReplaceAfterLength(1);
                        }
                    }

                    List<CompletionItem> res = new ArrayList<>();
                    res.add(emmetItem);
                    return res;
                }
            }
        }

        // Candidate Emmet inside braces or brackets
        if (inEmmetBraces) {
            int braceIdx = lineBefore.lastIndexOf('{');
            if (braceIdx >= 0) {
                int prefixEnd = Math.max(0, cursorPos - (lineBefore.length() - braceIdx));
                String prefix = (prefixEnd > 0) ? getEmmetAbbreviationBeforeCursor(fullText, prefixEnd) : "";
                String inside = lineBefore.substring(braceIdx + 1);
                String candidateAbbr = prefix + "{" + inside + "}";
                if (!candidateAbbr.contains("<")) {
                    String expanded = EmmetParser.expandHtml(candidateAbbr, htmlBoilerplate);
                    if (expanded != null) {
                        CompletionItem emmetItem = new CompletionItem(candidateAbbr, expanded,
                                "", CompletionItem.Type.SNIPPET, 0);
                        CompletionPresentationNormalizer.applyKind(emmetItem, "emmet");
                        emmetItem.setReplaceLength(prefix.length() + 1 + inside.length());
                        int replaceAfter = (cursorPos < fullText.length() && fullText.charAt(cursorPos) == '}') ? 1 : 0;
                        emmetItem.setReplaceAfterLength(replaceAfter);

                        List<CompletionItem> res = new ArrayList<>();
                        res.add(emmetItem);
                        return res;
                    }
                }
            }
            return Collections.emptyList();
        } else if (inEmmetBrackets) {
            int bracketIdx = lineBefore.lastIndexOf('[');
            if (bracketIdx >= 0 && !lineBefore.substring(bracketIdx).contains("]")) {
                int prefixEnd = Math.max(0, cursorPos - (lineBefore.length() - bracketIdx));
                String prefix = (prefixEnd > 0) ? getEmmetAbbreviationBeforeCursor(fullText, prefixEnd) : "";
                String inside = lineBefore.substring(bracketIdx + 1);
                String candidateAbbr = prefix + "[" + inside + "]";
                if (!candidateAbbr.contains("<")) {
                    String expanded = EmmetParser.expandHtml(candidateAbbr, htmlBoilerplate);
                    if (expanded != null) {
                        CompletionItem emmetItem = new CompletionItem(candidateAbbr, expanded,
                                "", CompletionItem.Type.SNIPPET, 0);
                        CompletionPresentationNormalizer.applyKind(emmetItem, "emmet");
                        emmetItem.setReplaceLength(prefix.length() + 1 + inside.length());
                        int replaceAfter = (cursorPos < fullText.length() && fullText.charAt(cursorPos) == ']') ? 1 : 0;
                        emmetItem.setReplaceAfterLength(replaceAfter);

                        List<CompletionItem> res = new ArrayList<>();
                        res.add(emmetItem);
                        return res;
                    }
                }
            }
            return Collections.emptyList();
        }

        // Bare HTML tag suggestions in Text Content (e.g. typing "div" or "p" on blank line or after indent)
        if (word != null && !word.isEmpty()) {
            List<CompletionItem> tagMatches = tagIndex != null ? tagIndex.filter(word, MAX_SUGGESTIONS) : Collections.emptyList();
            if (tagMatches.isEmpty()) {
                tagMatches = fuzzyFilter(tagItems, word);
            }
            List<CompletionItem> outTags = new ArrayList<>(tagMatches.size());
            for (CompletionItem ci : tagMatches) {
                CompletionItem copy = new CompletionItem(ci);
                copy.setReplaceLength(word.length());
                outTags.add(copy);
            }
            return outTags;
        }

        return Collections.emptyList();
    }

    private static boolean isDirectlyAfterCloseTag(String lineBefore, int lastCloseTagIdx) {
        if (lastCloseTagIdx < 0 || lastCloseTagIdx + 2 > lineBefore.length()) return false;
        String after = lineBefore.substring(lastCloseTagIdx + 2);
        for (int i = 0; i < after.length(); i++) {
            char c = after.charAt(i);
            if (!Character.isLetterOrDigit(c) && c != '-' && c != '_') {
                return false;
            }
        }
        return true;
    }

    private String getPathQuery(String typedValue, String attrName) {
        String pathQuery = typedValue;
        if (attrName.equals("srcset")) {
            // In srcset, URLs can be separated by commas and spaces. We only want the last token.
            int lastComma = pathQuery.lastIndexOf(',');
            if (lastComma != -1) {
                pathQuery = pathQuery.substring(lastComma + 1).trim();
            }
            int lastSpace = pathQuery.lastIndexOf(' ');
            if (lastSpace != -1) {
                pathQuery = pathQuery.substring(lastSpace + 1);
            }
        }
        return pathQuery;
    }

    // Emmet brace and bracket detection

    /**
     * Returns true if the cursor is inside unmatched curly braces on the current line.
     * This indicates the user is typing Emmet text content like {@code a{Click me|}}
     * and we should NOT show HTML tag suggestions for the words inside.
     */
    private boolean isInsideEmmetBraces(String lineBefore) {
        int depth = 0;
        boolean inQuote = false;
        char quoteChar = 0;
        for (int i = 0; i < lineBefore.length(); i++) {
            char c = lineBefore.charAt(i);
            if (inQuote) {
                if (c == quoteChar && (i == 0 || lineBefore.charAt(i - 1) != '\\')) {
                    inQuote = false;
                }
            } else {
                if (c == '"' || c == '\'') {
                    inQuote = true;
                    quoteChar = c;
                } else if (c == '{') {
                    depth++;
                } else if (c == '}') {
                    depth--;
                }
            }
        }
        return depth > 0;
    }

    /**
     * Returns true if the cursor is inside unmatched square brackets on the current line.
     * This indicates the user is typing Emmet attribute content like {@code a[href="#|"]}
     * and we should not show HTML tag suggestions or match inner words as Emmet expressions.
     */
    private boolean isInsideEmmetBrackets(String lineBefore) {
        int depth = 0;
        boolean inQuote = false;
        char quoteChar = 0;
        for (int i = 0; i < lineBefore.length(); i++) {
            char c = lineBefore.charAt(i);
            if (inQuote) {
                if (c == quoteChar && (i == 0 || lineBefore.charAt(i - 1) != '\\')) {
                    inQuote = false;
                }
            } else {
                if (c == '"' || c == '\'') {
                    inQuote = true;
                    quoteChar = c;
                } else if (c == '[') {
                    depth++;
                } else if (c == ']') {
                    depth--;
                }
            }
        }
        return depth > 0;
    }

    // File / folder path suggestions

    /**
     * Provides file and folder path completions for path-bearing attributes
     * (src, href, action…). Shows directory contents when a slash is
     * present; otherwise searches from project root.
     */
    private List<CompletionItem> getFileSuggestions(String typedPath, String tagName, String attrName,
                                                    @Nullable String parentTag, @Nullable String linkRel) {
        if (pathEngine == null) return Collections.emptyList();
        pathEngine.setCurrentFile(currentFile);
        return pathEngine.getSuggestionsForPath(typedPath, new PathAutoCompleteEngine.PathFilter() {
            @Override
            public boolean isAllowed(File f, boolean isDirectory) {
                return isFileAllowed(f, tagName, attrName, parentTag, linkRel);
            }

            @Override
            public int getPriority(File f, boolean isDirectory) {
                return isDirectory ? 10 : 5;
            }
        });
    }

    @Nullable
    private String resolveEnclosingParentTag(HtmlTagParser.HtmlContext ctx, String fullText, int cursorPos) {
        if (ctx != null && ctx.openTags != null && !ctx.openTags.isEmpty()) {
            // openTags head/tail order depends on parser push; scan nearest enclosing container tag.
            for (int i = ctx.openTags.size() - 1; i >= 0; i--) {
                String t = ctx.openTags.get(i);
                if ("audio".equals(t) || "video".equals(t) || "picture".equals(t)) {
                    return t;
                }
            }
            for (String t : ctx.openTags) {
                if ("audio".equals(t) || "video".equals(t) || "picture".equals(t)) {
                    return t;
                }
            }
        }
        if (fullText == null || cursorPos <= 0) return null;
        int searchLimit = Math.max(0, cursorPos - 2000);
        int lastAudio = fullText.lastIndexOf("<audio", cursorPos);
        int closeAudio = fullText.lastIndexOf("</audio>", cursorPos);
        if (lastAudio > Math.max(searchLimit - 1, closeAudio)) return "audio";
        int lastVideo = fullText.lastIndexOf("<video", cursorPos);
        int closeVideo = fullText.lastIndexOf("</video>", cursorPos);
        if (lastVideo > Math.max(searchLimit - 1, closeVideo)) return "video";
        int lastPicture = fullText.lastIndexOf("<picture", cursorPos);
        int closePicture = fullText.lastIndexOf("</picture>", cursorPos);
        if (lastPicture > Math.max(searchLimit - 1, closePicture)) return "picture";
        return null;
    }

    @Nullable
    private static String extractAttributeFromCurrentTag(String fullText, int cursorPos, String attrName) {
        if (fullText == null || cursorPos <= 0) return null;
        int lt = fullText.lastIndexOf('<', cursorPos - 1);
        if (lt < 0) return null;
        String tagHeader = fullText.substring(lt, cursorPos);
        String needle = attrName.toLowerCase(Locale.ROOT) + "=";
        String lower = tagHeader.toLowerCase(Locale.ROOT);
        int idx = lower.indexOf(needle);
        if (idx < 0) return null;
        int vStart = idx + needle.length();
        while (vStart < tagHeader.length() && Character.isWhitespace(tagHeader.charAt(vStart))) vStart++;
        if (vStart >= tagHeader.length()) return null;
        char q = tagHeader.charAt(vStart);
        if (q == '"' || q == '\'') {
            int vEnd = tagHeader.indexOf(q, vStart + 1);
            if (vEnd > vStart + 1) return tagHeader.substring(vStart + 1, vEnd).trim().toLowerCase(Locale.ROOT);
        }
        return null;
    }

    private boolean isFileAllowed(File f, String tagName, String attrName,
                                  @Nullable String parentTag, @Nullable String linkRel) {
        if (f.isDirectory()) return true; // Always allow traversing directories
        String name = f.getName().toLowerCase(Locale.ROOT);

        if ("img".equals(tagName) || "poster".equals(attrName) || "srcset".equals(attrName)) {
            return PathAutoCompleteEngine.isExtensionIn(f, PathAutoCompleteEngine.PURE_IMAGE_EXTS);
        }
        if ("script".equals(tagName)) {
            return PathAutoCompleteEngine.isExtensionIn(f, PathAutoCompleteEngine.SCRIPT_EXTS);
        }
        if ("link".equals(tagName) && "href".equals(attrName)) {
            if (linkRel != null && !linkRel.isEmpty()) {
                if (linkRel.contains("stylesheet")) {
                    return name.endsWith(".css") || name.endsWith(".scss") || name.endsWith(".less");
                }
                if (linkRel.contains("icon")) {
                    return PathAutoCompleteEngine.isExtensionIn(f, PathAutoCompleteEngine.PURE_IMAGE_EXTS);
                }
                if (linkRel.contains("manifest")) {
                    return name.endsWith(".json") || name.endsWith(".webmanifest");
                }
            }
            return name.endsWith(".css") || name.endsWith(".scss") || name.endsWith(".less")
                    || PathAutoCompleteEngine.isExtensionIn(f, PathAutoCompleteEngine.PURE_IMAGE_EXTS)
                    || name.endsWith(".json") || name.endsWith(".webmanifest")
                    || name.endsWith(".woff") || name.endsWith(".woff2") || name.endsWith(".ttf")
                    || name.endsWith(".otf") || name.endsWith(".eot") || name.endsWith(".xml");
        }
        if ("audio".equals(tagName)) {
            return PathAutoCompleteEngine.isExtensionIn(f, PathAutoCompleteEngine.AUDIO_EXTS);
        }
        if ("video".equals(tagName) && "src".equals(attrName)) {
            return PathAutoCompleteEngine.isExtensionIn(f, PathAutoCompleteEngine.VIDEO_EXTS);
        }
        if ("source".equals(tagName)) {
            if ("audio".equals(parentTag)) {
                return PathAutoCompleteEngine.isExtensionIn(f, PathAutoCompleteEngine.AUDIO_EXTS);
            }
            if ("video".equals(parentTag)) {
                return PathAutoCompleteEngine.isExtensionIn(f, PathAutoCompleteEngine.VIDEO_EXTS);
            }
            if ("picture".equals(parentTag)) {
                return PathAutoCompleteEngine.isExtensionIn(f, PathAutoCompleteEngine.PURE_IMAGE_EXTS);
            }
            return PathAutoCompleteEngine.isExtensionIn(f, PathAutoCompleteEngine.PURE_IMAGE_EXTS)
                    || PathAutoCompleteEngine.isExtensionIn(f, PathAutoCompleteEngine.AUDIO_EXTS)
                    || PathAutoCompleteEngine.isExtensionIn(f, PathAutoCompleteEngine.VIDEO_EXTS);
        }
        if ("track".equals(tagName)) {
            return PathAutoCompleteEngine.isExtensionIn(f, PathAutoCompleteEngine.TRACK_EXTS);
        }
        if ("html".equals(tagName) && "manifest".equals(attrName)) {
            return name.endsWith(".json") || name.endsWith(".webmanifest");
        }
        if ("form".equals(tagName) || "action".equals(attrName) || "formaction".equals(attrName)) {
            return name.endsWith(".php") || name.endsWith(".html") || name.endsWith(".htm") || name.endsWith(".js");
        }
        // For other generic tags (like <a>, <iframe>), allow everything
        return true;
    }

    public static void extractHtmlDocumentIds(String html, Map<String, String> idOrigins) {
        HtmlEmbeddedCompletionRouter.extractHtmlDocumentIds(html, idOrigins);
    }

    public static void extractHtmlDocumentClasses(String html, Map<String, String> classOrigins) {
        HtmlEmbeddedCompletionRouter.extractHtmlDocumentClasses(html, classOrigins);
    }

    /**
     * Metadata for a linked script tag extracted from HTML, tracking its target file and module mode.
     */
    public static final class LinkedJsScript {
        public final File file;
        public final boolean isModule;
        public final boolean isTypeScript;

        public LinkedJsScript(File file, boolean isModule) {
            this(file, isModule, false);
        }

        public LinkedJsScript(File file, boolean isModule, boolean isTypeScript) {
            this.file = file;
            this.isModule = isModule;
            this.isTypeScript = isTypeScript;
        }
    }

    public static List<File> extractLinkedCssFiles(String html, File currentHtmlFile) {
        return HtmlEmbeddedCompletionRouter.extractLinkedCssFiles(html, currentHtmlFile);
    }

    public static String extractAttributeValue(String tagContent, String attrName) {
        return HtmlEmbeddedCompletionRouter.extractAttributeValue(tagContent, attrName);
    }

    public CompletionRequestContext buildEmbeddedJsContext(String fullText,
                                                           boolean classicScriptMode,
                                                           @Nullable String normalizedUri,
                                                           int docVersion) {
        return embeddedRouter.buildEmbeddedJsContext(fullText, classicScriptMode, normalizedUri, docVersion);
    }

    public static List<File> extractLinkedJsFiles(String html, File currentHtmlFile) {
        return HtmlEmbeddedCompletionRouter.extractLinkedJsFiles(html, currentHtmlFile);
    }

    public static List<LinkedJsScript> extractLinkedJsScripts(String html, File currentHtmlFile) {
        return HtmlEmbeddedCompletionRouter.extractLinkedJsScripts(html, currentHtmlFile);
    }

    public static boolean isJavaScriptType(String type) {
        return HtmlEmbeddedCompletionRouter.isJavaScriptType(type);
    }

    /**
     * Extracts the tag-name prefix directly preceding the cursor, scanning backward over
     * valid tag characters [a-zA-Z0-9_:-] and verifying that the tag begins with a letter immediately after '<'.
     */
    public static String extractHtmlTagNamePrefix(String fullText, int cursorPos) {
        if (fullText == null || cursorPos <= 0 || cursorPos > fullText.length()) {
            return "";
        }
        int i = cursorPos;
        while (i > 0) {
            char c = fullText.charAt(i - 1);
            if (isHtmlIdentifierChar(c)) {
                i--;
            } else {
                break;
            }
        }
        if (i > 0 && fullText.charAt(i - 1) == '<') {
            String candidate = fullText.substring(i, cursorPos);
            if (!candidate.isEmpty() && Character.isLetter(candidate.charAt(0))) {
                return candidate;
            }
        }
        return fullText.substring(i, cursorPos);
    }

    /**
     * Extracts the attribute-name prefix preceding the cursor, scanning backward over
     * valid attribute characters [a-zA-Z0-9_:-].
     */
    public static String extractHtmlAttributePrefix(String fullText, int cursorPos) {
        if (fullText == null || cursorPos <= 0 || cursorPos > fullText.length()) {
            return "";
        }
        int i = cursorPos;
        while (i > 0) {
            char c = fullText.charAt(i - 1);
            if (isHtmlIdentifierChar(c)) {
                i--;
            } else {
                break;
            }
        }
        return fullText.substring(i, cursorPos);
    }

    private static boolean isHtmlIdentifierChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '-' || c == ':';
    }

    // Untitled HTML buffers have no file path to resolve <link> tags against, so fall back to workspace selectors.
    private static void appendWorkspaceSelectors(
            List<CompletionItem> target,
            List<CompletionItem> workspaceItems,
            char selectorPrefix) {
        if (workspaceItems == null || workspaceItems.isEmpty()) {
            return;
        }
        Set<String> seen = new HashSet<>();
        for (CompletionItem existing : target) {
            seen.add(existing.getLabel().toLowerCase(Locale.ROOT));
        }
        for (CompletionItem ci : workspaceItems) {
            String label = ci.getLabel();
            String clean = (!label.isEmpty() && label.charAt(0) == selectorPrefix)
                    ? label.substring(1) : label;
            if (seen.add(clean.toLowerCase(Locale.ROOT))) {
                target.add(ci);
            }
        }
    }
}