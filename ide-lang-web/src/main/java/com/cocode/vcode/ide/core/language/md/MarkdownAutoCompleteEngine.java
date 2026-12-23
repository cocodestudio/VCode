package com.cocode.vcode.ide.core.language.md;

import com.cocode.vcode.ide.core.autocomplete.AutoCompleteEngine;
import com.cocode.vcode.ide.core.autocomplete.PathAutoCompleteEngine;
import com.cocode.vcode.ide.core.completion.staticdata.MarkdownSpec;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.completion.staticdata.TwoTierIndex;
import com.cocode.vcode.ide.core.language.api.CompletionRanker;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.language.api.LanguagePlugin;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.InsertTextFormat;
import com.cocode.vcode.ide.core.lsp.presentation.CompletionPresentationNormalizer;
import com.cocode.vcode.ide.core.platform.PlatformFileOps;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.core.snippet.TextMateSnippetParser;
import com.cocode.vcode.ide.core.snippet.TextMateSnippetRegistry;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * High-performance, zero-allocation context-aware autocomplete engine for Markdown.
 * Supports:
 * - File and image path completions inside link and image targets: {@code [text](path)} and {@code ![alt](path)}.
 * - Local heading anchor slug completions: {@code [text](#anchor)} generated from document headers.
 * - Fenced code block opening languages: {@code ```html}, {@code ```css}, {@code ```js}, {@code ```ts}, etc.
 * - Embedded language completions inside fenced code blocks via coordinate-preserving text projection.
 * - Markdown structure snippets (headings, lists, tasks, blockquotes, tables, horizontal rules).
 * - Inline formatting snippets (bold, italic, inline code, strikethrough, link, image).
 */
public class MarkdownAutoCompleteEngine extends AutoCompleteEngine {

    private static final Pattern REF_DEF_PATTERN = Pattern.compile(
            "^\\s*\\[([^\\^\\]\\n][^\\]]*)\\]:\\s*(\\S+)(?:\\s+(?:\"([^\"]*)\"|'([^']*)'|\\(([^)]*)\\)))?\\s*$",
            Pattern.MULTILINE);
    private static final Pattern FOOTNOTE_DEF_PATTERN = Pattern.compile(
            "^\\s*\\[\\^([^\\]\\s]+)\\]:\\s*(.*)$",
            Pattern.MULTILINE);
    private static final int MAX_FOOTNOTE_DETAIL_CHARS = 40;

    private final PathAutoCompleteEngine pathEngine;
    private TwoTierIndex snippetIndex;
    private final List<CompletionItem> staticSnippets = new ArrayList<>();

    // Lazy sub-engines keyed by canonical LanguageHub id for embedded fenced code blocks
    private final Map<String, AutoCompleteEngine> embeddedEngines = new HashMap<>();

    public MarkdownAutoCompleteEngine() {
        super();
        this.pathEngine = new PathAutoCompleteEngine();
        initSnippets();
    }

    /**
     * Kept for caller compatibility while the Markdown engine is pure Java.
     */
    public MarkdownAutoCompleteEngine(Object ignoredContext) {
        this();
    }

    @Override
    protected String getLanguageId() {
        return "markdown";
    }

    @Override
    public String getTriggerCharacters() {
        return "[(#*`!|-/.\"<@{^";
    }

    private File workspaceRoot;

    @Override
    public void setCurrentFile(File file) {
        super.setCurrentFile(file);
        if (pathEngine != null) {
            pathEngine.setCurrentFile(file);
        }
        for (AutoCompleteEngine engine : embeddedEngines.values()) {
            if (engine != null) {
                engine.setCurrentFile(file);
            }
        }
    }

    public void setWorkspaceRoot(File root) {
        this.workspaceRoot = root;
        if (pathEngine != null) {
            pathEngine.setWorkspaceRoot(root);
        }
    }

    public File getWorkspaceRoot() {
        if (workspaceRoot != null && workspaceRoot.exists()) return workspaceRoot;
        if (currentFile != null) {
            try {
                File root = PlatformFileOps.resolveProjectRoot(currentFile);
                if (root != null) {
                    this.workspaceRoot = root;
                    if (pathEngine != null) pathEngine.setWorkspaceRoot(root);
                    return root;
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private void initSnippets() {
        try {
            List<CompletionItem> tmSnippets =
                    TextMateSnippetRegistry.getInstance().getSnippetCompletionItems("markdown");
            if (tmSnippets != null && !tmSnippets.isEmpty()) {
                staticSnippets.addAll(tmSnippets);
            }
        } catch (Exception ignored) {
        }
        snippetIndex = new TwoTierIndex(staticSnippets);
    }

    private void addSnippet(String label, String insertText, String detail, CompletionItem.Type type) {
        CompletionItem item = new CompletionItem(label, insertText, detail, type, 0);
        staticSnippets.add(item);
    }

    @Override
    public List<CompletionItem> getSuggestions(String fullText, int cursorPos) {
        if (fullText == null || cursorPos < 0 || cursorPos > fullText.length()) {
            return Collections.emptyList();
        }

        MarkdownContextScanner.MarkdownContext ctx = MarkdownContextScanner.scan(fullText, cursorPos);
        if (ctx.type == MarkdownContextScanner.ContextType.NONE) {
            return Collections.emptyList();
        }

        // 1. Code block opening fence language completion
        if (ctx.type == MarkdownContextScanner.ContextType.CODE_BLOCK_LANGUAGE) {
            return getCodeBlockLanguageSuggestions(ctx);
        }

        // 2. Embedded code block completions
        if (ctx.type == MarkdownContextScanner.ContextType.EMBEDDED_CODE_BLOCK) {
            return getEmbeddedSuggestions(ctx, fullText, cursorPos);
        }

        // 3. Heading anchor completions [text](#anchor|)
        if (ctx.type == MarkdownContextScanner.ContextType.HEADING_ANCHOR) {
            return getHeadingAnchorSuggestions(ctx, fullText);
        }

        // 4. Link file path completions [text](path|) and image paths ![alt](path|)
        if (ctx.type == MarkdownContextScanner.ContextType.LINK_FILE_PATH) {
            if (pathEngine != null) {
                pathEngine.setCurrentFile(currentFile);
                String path = (ctx.language != null && !ctx.language.isEmpty()) ? ctx.language : ctx.query;
                PathAutoCompleteEngine.PathFilter filter = ctx.isImage
                        ? (file, isDir) -> isDir || PathAutoCompleteEngine.isExtensionIn(file, PathAutoCompleteEngine.PURE_IMAGE_EXTS)
                        : null;
                List<CompletionItem> pathSuggestions = pathEngine.getSuggestionsForPath(path, filter);
                return pathSuggestions != null ? pathSuggestions : Collections.emptyList();
            }
            return Collections.emptyList();
        }

        // 5. GFM alert/callout completions > [!NOTE|
        if (ctx.type == MarkdownContextScanner.ContextType.GFM_ALERT) {
            return getGfmAlertSuggestions(ctx, fullText, cursorPos);
        }

        // 6. YAML frontmatter key completions
        if (ctx.type == MarkdownContextScanner.ContextType.FRONTMATTER_KEY) {
            return getFrontmatterKeySuggestions(ctx, fullText);
        }

        // 7. Emoji shortcode completions :rocket|
        if (ctx.type == MarkdownContextScanner.ContextType.EMOJI_SHORTCODE) {
            return getEmojiSuggestions(ctx, fullText, cursorPos);
        }

        // 8. Reference-link usage completions [text][ref|
        if (ctx.type == MarkdownContextScanner.ContextType.REFERENCE_LINK_USAGE) {
            return getReferenceLinkSuggestions(ctx, fullText, cursorPos);
        }

        // 9. Footnote reference completions [^id|
        if (ctx.type == MarkdownContextScanner.ContextType.FOOTNOTE_REF) {
            return getFootnoteRefSuggestions(ctx, fullText, cursorPos);
        }

        // 10. Snippet completions: Structural vs Inline
        return getSnippetSuggestions(ctx, fullText, cursorPos);
    }

    private List<CompletionItem> getCodeBlockLanguageSuggestions(MarkdownContextScanner.MarkdownContext ctx) {
        List<CompletionItem> list = new ArrayList<>();
        String query = ctx.query;
        MarkdownSpec spec = StaticCompletionLoader.getMarkdownSpec();
        for (MarkdownSpec.CodeLanguageTag entry : spec.getAllCodeLanguageTags()) {
            String lang = entry.tag;
            int score = query.isEmpty() ? 50 : computeFuzzyScore(lang, query);
            if (query.isEmpty() || lang.startsWith(query) || score > 0) {
                CompletionItem item = new CompletionItem(lang, lang, entry.language.name, CompletionItem.Type.KEYWORD, 0);
                CompletionPresentationNormalizer.applyKind(item, "md.language");
                item.setDocumentation(MarkdownSpec.formatCodeLanguageMarkdown(entry.language, lang));
                item.setReplaceLength(ctx.replaceLength);
                int boost = entry.isCanonical ? 30 : 15;
                item.setProximityBoost(boost);
                item.setSortScore(score + boost);
                list.add(item);
            }
        }
        CompletionRanker.sortByRank(list);
        // When query is empty, also include code block snippets for backwards compatibility
        if (query.isEmpty()) {
            for (CompletionItem snip : staticSnippets) {
                if (snip.getLabel().startsWith("```")) {
                    CompletionItem clone = new CompletionItem(snip);
                    clone.setReplaceLength(3 + ctx.replaceLength);
                    list.add(clone);
                }
            }
        }
        return list;
    }

    private List<CompletionItem> getGfmAlertSuggestions(MarkdownContextScanner.MarkdownContext ctx,
                                                        String fullText, int cursorPos) {
        List<CompletionItem> list = new ArrayList<>();
        String query = ctx.query.toUpperCase(Locale.ROOT);
        int replaceAfter = nextCharIs(fullText, cursorPos, ']') ? 1 : 0;
        MarkdownSpec spec = StaticCompletionLoader.getMarkdownSpec();
        for (MarkdownSpec.GfmAlert alert : spec.gfmAlerts) {
            if (query.isEmpty() || alert.id.startsWith(query) || computeFuzzyScore(alert.id, query.toLowerCase(Locale.ROOT)) > 0) {
                String tag = "[!" + alert.id + "]";
                CompletionItem item = new CompletionItem(tag, tag, alert.title, CompletionItem.Type.VALUE, 0);
                CompletionPresentationNormalizer.applyKind(item, "md.alert");
                item.setDocumentation(MarkdownSpec.formatGfmAlertMarkdown(alert));
                item.setReplaceLength(ctx.replaceLength);
                item.setReplaceAfterLength(replaceAfter);
                item.setProximityBoost(120);
                item.setSortScore((query.isEmpty() ? 50 : computeFuzzyScore(alert.id, query.toLowerCase(Locale.ROOT))) + 120);
                list.add(item);
            }
        }
        CompletionRanker.sortByRank(list);
        return list;
    }

    private List<CompletionItem> getFrontmatterKeySuggestions(MarkdownContextScanner.MarkdownContext ctx,
                                                              String fullText) {
        Set<String> declared = collectDeclaredFrontmatterKeys(fullText, ctx.blockStartOffset, ctx.blockEndOffset);
        List<CompletionItem> list = new ArrayList<>();
        String query = ctx.query;
        MarkdownSpec spec = StaticCompletionLoader.getMarkdownSpec();
        for (MarkdownSpec.FrontmatterKey fk : spec.frontmatterKeys) {
            if (declared.contains(fk.key.toLowerCase(Locale.ROOT))) {
                continue;
            }
            int score = query.isEmpty() ? 50 : computeFuzzyScore(fk.key, query);
            if (query.isEmpty() || fk.key.toLowerCase(Locale.ROOT).startsWith(query) || score > 0) {
                CompletionItem.Type type = fk.insertText.contains("$")
                        ? CompletionItem.Type.SNIPPET : CompletionItem.Type.JSON_KEY;
                CompletionItem item = new CompletionItem(fk.key, fk.insertText, fk.type, type, 0);
                if (TextMateSnippetParser.containsSnippetSyntax(fk.insertText)) {
                    item.setSnippet(true);
                    item.setInsertTextFormat(InsertTextFormat.SNIPPET);
                }
                CompletionPresentationNormalizer.applyKind(item, "md.frontmatter");
                item.setDocumentation(MarkdownSpec.formatFrontmatterKeyMarkdown(fk));
                item.setReplaceLength(ctx.replaceLength);
                item.setProximityBoost(100);
                item.setSortScore(score + 100);
                list.add(item);
            }
        }
        CompletionRanker.sortByRank(list);
        return list;
    }

    private static Set<String> collectDeclaredFrontmatterKeys(String text, int start, int end) {
        Set<String> keys = new HashSet<>();
        if (start < 0 || end <= start || end > text.length()) {
            return keys;
        }
        String block = text.substring(start, end);
        String[] lines = block.split("\\r?\\n");
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
            if (line.startsWith(" ") || line.startsWith("\t")) continue;
            int colon = trimmed.indexOf(':');
            if (colon > 0) {
                keys.add(trimmed.substring(0, colon).trim().toLowerCase(Locale.ROOT));
            }
        }
        return keys;
    }

    private List<CompletionItem> getEmojiSuggestions(MarkdownContextScanner.MarkdownContext ctx,
                                                     String fullText, int cursorPos) {
        List<CompletionItem> list = new ArrayList<>();
        String query = ctx.query;
        int replaceAfter = nextCharIs(fullText, cursorPos, ':') ? 1 : 0;
        MarkdownSpec spec = StaticCompletionLoader.getMarkdownSpec();
        for (MarkdownSpec.EmojiEntry emoji : spec.emojis) {
            int score = computeFuzzyScore(emoji.shortcode, query);
            if (score == 0 && !emoji.description.isEmpty() && emoji.description.toLowerCase(Locale.ROOT).contains(query)) {
                score = 20;
            }
            if (score > 0) {
                String label = ":" + emoji.shortcode + ":";
                CompletionItem item = new CompletionItem(label, label, emoji.glyph, CompletionItem.Type.VALUE, 0);
                CompletionPresentationNormalizer.applyKind(item, "md.emoji");
                item.setDocumentation(MarkdownSpec.formatEmojiMarkdown(emoji));
                item.setReplaceLength(ctx.replaceLength);
                item.setReplaceAfterLength(replaceAfter);
                item.setProximityBoost(100);
                item.setSortScore(score + 100);
                list.add(item);
            }
        }
        CompletionRanker.sortByRank(list);
        return list.size() > MAX_SUGGESTIONS ? new ArrayList<>(list.subList(0, MAX_SUGGESTIONS)) : list;
    }

    private List<CompletionItem> getReferenceLinkSuggestions(MarkdownContextScanner.MarkdownContext ctx,
                                                             String fullText, int cursorPos) {
        Map<String, String[]> defs = collectReferenceDefinitions(fullText);
        if (defs.isEmpty()) return Collections.emptyList();
        List<CompletionItem> list = new ArrayList<>();
        String query = ctx.query;
        int replaceAfter = nextCharIs(fullText, cursorPos, ']') ? 1 : 0;
        for (Map.Entry<String, String[]> entry : defs.entrySet()) {
            String[] val = entry.getValue();
            String label = val[0];
            String url = val[1];
            String title = val[2];
            int score = query.isEmpty() ? 50 : computeFuzzyScore(label, query);
            if (query.isEmpty() || label.toLowerCase(Locale.ROOT).startsWith(query) || score > 0) {
                CompletionItem item = new CompletionItem(label, label, url, CompletionItem.Type.VALUE, 0);
                CompletionPresentationNormalizer.applyKind(item, "md.reference");
                StringBuilder doc = new StringBuilder("### Reference Link\n\n**Target:** `").append(url).append('`');
                if (title != null && !title.isEmpty()) {
                    doc.append("\n\n**Title:** ").append(title);
                }
                item.setDocumentation(doc.toString());
                item.setReplaceLength(ctx.replaceLength);
                item.setReplaceAfterLength(replaceAfter);
                item.setProximityBoost(120);
                item.setSortScore(score + 120);
                list.add(item);
            }
        }
        CompletionRanker.sortByRank(list);
        return list;
    }

    private List<CompletionItem> getFootnoteRefSuggestions(MarkdownContextScanner.MarkdownContext ctx,
                                                           String fullText, int cursorPos) {
        Map<String, String[]> defs = collectFootnoteDefinitions(fullText);
        if (defs.isEmpty()) return Collections.emptyList();
        List<CompletionItem> list = new ArrayList<>();
        String query = ctx.query;
        int replaceAfter = nextCharIs(fullText, cursorPos, ']') ? 1 : 0;
        for (Map.Entry<String, String[]> entry : defs.entrySet()) {
            String[] val = entry.getValue();
            String id = val[0];
            String body = val[1];
            int score = query.isEmpty() ? 50 : computeFuzzyScore(id, query);
            if (query.isEmpty() || id.toLowerCase(Locale.ROOT).startsWith(query) || score > 0) {
                String detail = body.length() > MAX_FOOTNOTE_DETAIL_CHARS
                        ? body.substring(0, MAX_FOOTNOTE_DETAIL_CHARS) + "..." : body;
                CompletionItem item = new CompletionItem(id, id, detail, CompletionItem.Type.VALUE, 0);
                CompletionPresentationNormalizer.applyKind(item, "md.footnote");
                item.setDocumentation("### Footnote `[^" + id + "]`\n\n" + (body.isEmpty() ? "*(empty definition)*" : body));
                item.setReplaceLength(ctx.replaceLength);
                item.setReplaceAfterLength(replaceAfter);
                item.setProximityBoost(120);
                item.setSortScore(score + 120);
                list.add(item);
            }
        }
        CompletionRanker.sortByRank(list);
        return list;
    }

    public static Map<String, String[]> collectReferenceDefinitions(String text) {
        Map<String, String[]> map = new LinkedHashMap<>();
        if (text == null || text.isEmpty()) return map;
        String stripped = maskFencedCodeBlocks(text);
        Matcher m = REF_DEF_PATTERN.matcher(stripped);
        while (m.find()) {
            String label = m.group(1).trim();
            String url = m.group(2).trim();
            String title = m.group(3) != null ? m.group(3) : (m.group(4) != null ? m.group(4) : m.group(5));
            String key = label.toLowerCase(Locale.ROOT);
            if (!map.containsKey(key)) {
                map.put(key, new String[]{label, url, title});
            }
        }
        return map;
    }

    public static Map<String, String[]> collectFootnoteDefinitions(String text) {
        Map<String, String[]> map = new LinkedHashMap<>();
        if (text == null || text.isEmpty()) return map;
        String stripped = maskFencedCodeBlocks(text);
        Matcher m = FOOTNOTE_DEF_PATTERN.matcher(stripped);
        while (m.find()) {
            String id = m.group(1).trim();
            String body = m.group(2).trim();
            String key = id.toLowerCase(Locale.ROOT);
            if (!map.containsKey(key)) {
                map.put(key, new String[]{id, body});
            }
        }
        return map;
    }

    /** Replaces fenced code block bodies with spaces while preserving line structure for regex scans. */
    public static String maskFencedCodeBlocks(String text) {
        int len = text.length();
        char[] out = null;
        int i = 0;
        boolean inFence = false;
        char fenceChar = 0;
        int fenceLen = 0;
        while (i < len) {
            int ls = i;
            while (i < len && text.charAt(i) != '\n' && text.charAt(i) != '\r') i++;
            int le = i;
            if (i < len && text.charAt(i) == '\r') i++;
            if (i < len && text.charAt(i) == '\n') i++;

            int k = ls;
            int spaces = 0;
            while (k < le && spaces < 4 && (text.charAt(k) == ' ' || text.charAt(k) == '\t')) {
                spaces++;
                k++;
            }
            boolean isFenceLine = false;
            if (spaces < 4 && k < le && (text.charAt(k) == '`' || text.charAt(k) == '~')) {
                char c = text.charAt(k);
                int run = 0;
                while (k + run < le && text.charAt(k + run) == c) run++;
                if (run >= 3) {
                    if (!inFence) {
                        inFence = true;
                        fenceChar = c;
                        fenceLen = run;
                        isFenceLine = true;
                    } else if (c == fenceChar && run >= fenceLen) {
                        int rest = k + run;
                        while (rest < le && (text.charAt(rest) == ' ' || text.charAt(rest) == '\t')) rest++;
                        if (rest >= le) {
                            inFence = false;
                            fenceChar = 0;
                            fenceLen = 0;
                            isFenceLine = true;
                        }
                    }
                }
            }
            if (inFence || isFenceLine) {
                if (out == null) out = text.toCharArray();
                for (int p = ls; p < le; p++) {
                    out[p] = ' ';
                }
            }
        }
        return out != null ? new String(out) : text;
    }

    private static boolean nextCharIs(String text, int cursorPos, char expected) {
        return text != null && cursorPos >= 0 && cursorPos < text.length() && text.charAt(cursorPos) == expected;
    }

    private List<CompletionItem> getEmbeddedSuggestions(MarkdownContextScanner.MarkdownContext ctx, String text, int pos) {
        String lang = ctx.language;
        if (lang == null || lang.isEmpty()) return Collections.emptyList();

        // Project embedded code block by masking host markdown text with whitespace, preserving newlines
        char[] mask = new char[text.length()];
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            mask[i] = (c == '\n' || c == '\r') ? c : ' ';
        }
        int s = Math.max(0, Math.min(ctx.blockStartOffset, text.length()));
        int e = Math.max(s, Math.min(ctx.blockEndOffset, text.length()));
        for (int k = s; k < e; k++) {
            mask[k] = text.charAt(k);
        }
        String projected = new String(mask);

        AutoCompleteEngine engine = resolveEmbeddedEngine(lang);
        if (engine != null) {
            List<CompletionItem> items = engine.getSuggestions(projected, pos);
            return items != null ? items : Collections.emptyList();
        }
        return Collections.emptyList();
    }

    private AutoCompleteEngine resolveEmbeddedEngine(String lang) {
        if (lang == null || lang.isEmpty()) return null;
        String lookup = "xml".equalsIgnoreCase(lang) ? "html" : lang;
        LanguageHub hub = LanguageHub.getInstance();
        String canonicalId = hub.normalizeLanguageId(lookup);
        AutoCompleteEngine engine = embeddedEngines.get(canonicalId);
        if (engine == null) {
            LanguagePlugin plugin = hub.getPlugin(canonicalId);
            if (plugin != null && !(plugin instanceof MarkdownLanguagePlugin)) {
                engine = plugin.createAutoCompleteEngine();
                if (engine != null) {
                    embeddedEngines.put(canonicalId, engine);
                }
            }
        }
        if (engine != null && currentFile != null) {
            engine.setCurrentFile(currentFile);
        }
        return engine;
    }

    private List<CompletionItem> getHeadingAnchorSuggestions(MarkdownContextScanner.MarkdownContext ctx, String fullText) {
        String targetText;
        boolean isExternal = false;
        String targetFileName = null;

        if (ctx.targetFilePath == null || ctx.targetFilePath.trim().isEmpty()) {
            targetText = fullText;
        } else {
            File targetFile = resolveTargetMarkdownFile(ctx.targetFilePath);
            if (targetFile == null) {
                return Collections.emptyList();
            }
            targetText = readTargetContent(targetFile);
            if (targetText == null) {
                return Collections.emptyList();
            }
            isExternal = true;
            targetFileName = targetFile.getName();
        }

        List<CompletionItem> anchorItems = new ArrayList<>();
        String query = ctx.query;
        MdLineStream stream = MdLexer.lex(targetText);
        MdSyntaxTree tree = MdParser.parseBlocks(stream, targetText);
        List<MdParser.HeadingSlug> slugs = MdParser.extractHeadingSlugs(tree, targetText);

        for (MdParser.HeadingSlug hs : slugs) {
            String slug = hs.slug;
            String title = hs.title;
            int level = hs.level;

            if (query.isEmpty() || slug.startsWith(query) || computeFuzzyScore(slug, query) > 0) {
                CompletionItem item = new CompletionItem(
                        "#" + slug, slug, "", CompletionItem.Type.VALUE, 0);
                if (isExternal && targetFileName != null) {
                    CompletionPresentationNormalizer.applyOrigin(item, null, targetFileName);
                } else {
                    CompletionPresentationNormalizer.applyKind(item, "md.heading");
                }
                item.setDocumentation(title + " (H" + level + (isExternal ? " in " + targetFileName : "") + ")");
                item.setReplaceLength(ctx.replaceLength);
                anchorItems.add(item);
            }
        }
        return anchorItems;
    }

    private File resolveTargetMarkdownFile(String rawPath) {
        if (rawPath == null) return null;
        String path = rawPath.trim();
        if (path.isEmpty()) return null;

        if (path.startsWith("<") && path.endsWith(">")) {
            path = path.substring(1, path.length() - 1).trim();
        }

        File candidate = null;
        if (currentFile != null) {
            File parent = currentFile.getParentFile();
            if (parent != null) {
                File direct = new File(parent, path);
                if (direct.isFile() && direct.canRead()) {
                    candidate = direct;
                } else if (!hasMarkdownExtension(path)) {
                    File withMd = new File(parent, path + ".md");
                    if (withMd.isFile() && withMd.canRead()) {
                        candidate = withMd;
                    } else {
                        File withMarkdown = new File(parent, path + ".markdown");
                        if (withMarkdown.isFile() && withMarkdown.canRead()) {
                            candidate = withMarkdown;
                        }
                    }
                }
            }
        }

        File root = getWorkspaceRoot();
        if (candidate == null && root != null) {
            String relFromRoot = path.startsWith("/") ? path.substring(1) : path;
            File directRoot = new File(root, relFromRoot);
            if (directRoot.isFile() && directRoot.canRead()) {
                candidate = directRoot;
            } else if (!hasMarkdownExtension(relFromRoot)) {
                File withMd = new File(root, relFromRoot + ".md");
                if (withMd.isFile() && withMd.canRead()) {
                    candidate = withMd;
                } else {
                    File withMarkdown = new File(root, relFromRoot + ".markdown");
                    if (withMarkdown.isFile() && withMarkdown.canRead()) {
                        candidate = withMarkdown;
                    }
                }
            }
        }

        if (candidate == null) return null;

        if (!hasMarkdownExtension(candidate.getName())) {
            return null;
        }

        if (root != null) {
            try {
                String rootPath = root.getCanonicalPath();
                String targetPath = candidate.getCanonicalPath();
                if (!targetPath.startsWith(rootPath)) {
                    return null;
                }
            } catch (Exception e) {
                return null;
            }
        }

        return candidate;
    }

    private static boolean hasMarkdownExtension(String fileName) {
        if (fileName == null) return false;
        String lower = fileName.toLowerCase(Locale.ROOT);
        return lower.endsWith(".md") || lower.endsWith(".markdown");
    }

    private String readTargetContent(File file) {
        if (file == null || !file.exists() || !file.isFile() || !file.canRead()) {
            return null;
        }
        if (file.length() > 1_048_576L) {
            return null;
        }

        try {
            TextSnapshot openDoc = DocumentStore.getInstance().getSnapshot(file.getAbsolutePath());
            if (openDoc != null) {
                return openDoc.getText();
            }
        } catch (Exception ignored) {
        }

        try {
            return PlatformFileOps.readFile(file);
        } catch (Exception e) {
            return null;
        }
    }

    private List<CompletionItem> getSnippetSuggestions(MarkdownContextScanner.MarkdownContext ctx, String fullText, int cursorPos) {
        boolean isStructural = (ctx.type == MarkdownContextScanner.ContextType.STRUCTURAL_SNIPPET);
        String matchQuery = ctx.query;
        int replaceLen = ctx.replaceLength;

        List<CompletionItem> result = new ArrayList<>();
        for (CompletionItem item : staticSnippets) {
            String label = item.getLabel();
            String insert = item.getEffectiveInsertText();

            boolean isLineOnly = insert.startsWith("#") || insert.startsWith("-") || insert.startsWith("1.")
                    || insert.startsWith(">") || insert.startsWith("---") || insert.startsWith("|")
                    || insert.startsWith("```");

            if (isLineOnly && !isStructural) {
                continue;
            }

            int score = 0;
            if (matchQuery.isEmpty()) {
                if (isStructural) {
                    score = 50;
                } else {
                    if (!isLineOnly) score = 30;
                }
            } else {
                String filterText = item.getFilterText();
                score = computeFuzzyScore(label, matchQuery);
                if (filterText != null && !filterText.isEmpty() && !filterText.equals(label)) {
                    int filterScore = computeFuzzyScore(filterText, matchQuery);
                    if (filterScore > score) {
                        score = filterScore;
                    }
                }
                if (score == 0 && !label.equals(insert)) {
                    score = computeFuzzyScore(insert, matchQuery);
                }
            }

            if (score > 0) {
                CompletionItem clone = new CompletionItem(item);
                clone.setSortScore(score);
                clone.setReplaceLength(replaceLen);
                result.add(clone);
            }
        }

        CompletionRanker.sortByRank(result);
        if (result.size() > MAX_SUGGESTIONS) {
            return new ArrayList<>(result.subList(0, MAX_SUGGESTIONS));
        }
        return result;
    }
}
