package com.cocode.vcode.ide.core.language.md;

import com.cocode.vcode.ide.core.completion.staticdata.MarkdownSpec;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Documentation provider for Markdown hover targets: images, links, reference links,
 * footnotes, headings, fenced code blocks, GFM alerts, YAML frontmatter keys, and emoji shortcodes.
 * Ordinary prose words return {@code null}.
 */
public final class MarkdownDocumentationProvider {

    private static final Pattern LINK_PATTERN = Pattern.compile("(?<!!)\\[([^\\]]+)\\]\\(([^)]+)\\)");
    private static final Pattern IMAGE_PATTERN = Pattern.compile("!\\[([^\\]]*)\\]\\(([^)]+)\\)");
    private static final Pattern REF_USAGE_PATTERN = Pattern.compile("(?<!!)\\[([^\\]\\n]+)\\]\\[([^\\]\\n]+)\\]");
    private static final Pattern FOOTNOTE_USAGE_PATTERN = Pattern.compile("\\[\\^([^\\]\\s]+)\\](?!:)");
    private static final Pattern EMOJI_PATTERN = Pattern.compile(":([a-zA-Z0-9_+-]+):");
    private static final Pattern GFM_ALERT_PATTERN = Pattern.compile("^\\s*>\\s*\\[!([A-Za-z]+)\\]");

    private MarkdownDocumentationProvider() {}

    /**
     * Resolves hover documentation for Markdown syntax at the specified UTF-16 offset.
     */
    public static String getMarkdownDoc(String text, int offset) {
        if (text == null || offset < 0 || offset > text.length()) return null;

        int lineStart = offset;
        while (lineStart > 0 && text.charAt(lineStart - 1) != '\n' && text.charAt(lineStart - 1) != '\r') {
            lineStart--;
        }
        int lineEnd = offset;
        while (lineEnd < text.length() && text.charAt(lineEnd) != '\n' && text.charAt(lineEnd) != '\r') {
            lineEnd++;
        }
        String line = text.substring(lineStart, lineEnd);

        // 1. YAML frontmatter key hover (top-of-file --- ... --- only)
        int[] fmBounds = MarkdownContextScanner.findFrontmatterBounds(text);
        if (fmBounds != null && offset >= fmBounds[0] && offset <= fmBounds[1]) {
            return resolveFrontmatterHover(line, offset - lineStart);
        }

        // 2. Fenced code block state (supports ``` and ~~~; suppresses hover on closing fences and inside body)
        FenceLineState fenceState = inspectFenceStateAtLine(text, lineStart, lineEnd);
        if (fenceState == FenceLineState.CLOSING || fenceState == FenceLineState.BODY) {
            return null;
        }
        if (fenceState == FenceLineState.OPENING) {
            return resolveOpeningFenceHover(line);
        }

        // 3. Inline code spans suppress non-fence hover
        if (MarkdownContextScanner.isInsideInlineCodeSpan(text, lineStart, offset)) {
            return null;
        }

        // 4. Image ![alt](url)
        Matcher imgMatcher = IMAGE_PATTERN.matcher(line);
        while (imgMatcher.find()) {
            int col = offset - lineStart;
            if (col >= imgMatcher.start() && col <= imgMatcher.end()) {
                String alt = imgMatcher.group(1);
                String url = imgMatcher.group(2);
                StringBuilder sb = new StringBuilder("### Markdown Image\n\n");
                sb.append("**Source:** `").append(url).append("`\n\n");
                if (alt != null && !alt.isEmpty()) {
                    sb.append("**Alt Text:** ").append(alt).append("\n\n");
                }
                return sb.toString().trim();
            }
        }

        // 5. Inline link [text](url)
        Matcher linkMatcher = LINK_PATTERN.matcher(line);
        while (linkMatcher.find()) {
            int col = offset - lineStart;
            if (col >= linkMatcher.start() && col <= linkMatcher.end()) {
                String label = linkMatcher.group(1);
                String url = linkMatcher.group(2);
                StringBuilder sb = new StringBuilder("### Markdown Link\n\n");
                sb.append("**Target:** `").append(url).append("`\n\n");
                sb.append("**Text:** ").append(label).append("\n\n");
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    sb.append("[Open Link](").append(url).append(")");
                }
                return sb.toString().trim();
            }
        }

        // 6. Footnote usage [^id]
        Matcher fnMatcher = FOOTNOTE_USAGE_PATTERN.matcher(line);
        while (fnMatcher.find()) {
            int col = offset - lineStart;
            if (col >= fnMatcher.start() && col <= fnMatcher.end()) {
                String id = fnMatcher.group(1).trim();
                Map<String, String[]> defs = MarkdownAutoCompleteEngine.collectFootnoteDefinitions(text);
                String[] def = defs.get(id.toLowerCase(Locale.ROOT));
                if (def != null) {
                    return "### Footnote `[^" + def[0] + "]`\n\n"
                            + (def[1].isEmpty() ? "*(empty definition)*" : def[1]);
                }
                return null;
            }
        }

        // 7. Reference-link usage [text][ref] (case-insensitive lookup per CommonMark)
        Matcher refMatcher = REF_USAGE_PATTERN.matcher(line);
        while (refMatcher.find()) {
            int col = offset - lineStart;
            if (col >= refMatcher.start() && col <= refMatcher.end()) {
                String label = refMatcher.group(1).trim();
                String ref = refMatcher.group(2).trim();
                Map<String, String[]> defs = MarkdownAutoCompleteEngine.collectReferenceDefinitions(text);
                String[] def = defs.get(ref.toLowerCase(Locale.ROOT));
                if (def != null) {
                    StringBuilder sb = new StringBuilder("### Reference Link\n\n");
                    sb.append("**Label:** ").append(label).append("\n\n");
                    sb.append("**Reference:** `[").append(def[0]).append("]`\n\n");
                    sb.append("**Target:** `").append(def[1]).append('`');
                    if (def[2] != null && !def[2].isEmpty()) {
                        sb.append("\n\n**Title:** ").append(def[2]);
                    }
                    return sb.toString();
                }
                return null;
            }
        }

        // 8. Emoji shortcode :rocket:
        Matcher emojiMatcher = EMOJI_PATTERN.matcher(line);
        while (emojiMatcher.find()) {
            int col = offset - lineStart;
            if (col >= emojiMatcher.start() && col <= emojiMatcher.end()) {
                int s = emojiMatcher.start();
                if (s > 0 && !Character.isWhitespace(line.charAt(s - 1))) {
                    continue;
                }
                if (MarkdownContextScanner.isInsideInlineCodeSpan(text, lineStart, lineStart + s)) {
                    continue;
                }
                MarkdownSpec.EmojiEntry emoji = StaticCompletionLoader.getMarkdownSpec().findEmoji(emojiMatcher.group(1));
                if (emoji != null) {
                    return MarkdownSpec.formatEmojiMarkdown(emoji);
                }
            }
        }

        // 9. Headings (# Title) using MdParser.extractHeadingSlugs for exact GFM slug & duplicate suffix
        String trimmed = line.trim();
        if (trimmed.startsWith("#")) {
            int level = 0;
            while (level < trimmed.length() && trimmed.charAt(level) == '#') level++;
            if (level <= 6 && level < trimmed.length() && Character.isWhitespace(trimmed.charAt(level))) {
                String title = trimmed.substring(level).trim();
                String slug = resolveHeadingSlugForLine(text, lineStart, title);
                return "### Heading " + level + "\n\n" + title + "\n\n**Anchor:** `#" + slug + "`";
            }
        }

        // 10. GFM alert/callout (> [!NOTE], > [!TIP], ...) before generic blockquote
        Matcher alertMatcher = GFM_ALERT_PATTERN.matcher(line);
        if (alertMatcher.find()) {
            MarkdownSpec.GfmAlert alert = StaticCompletionLoader.getMarkdownSpec().findGfmAlert(alertMatcher.group(1));
            if (alert != null) {
                return MarkdownSpec.formatGfmAlertMarkdown(alert);
            }
        }

        // 11. Generic Blockquote (> quote)
        if (trimmed.startsWith(">")) {
            return "### Blockquote\n\nIndicates that the enclosed text is an extended quotation.";
        }

        return null;
    }

    private static String resolveFrontmatterHover(String line, int col) {
        String trimmed = line.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("#")) {
            return null;
        }
        int colon = line.indexOf(':');
        if (colon <= 0 || col > colon) {
            return null;
        }
        String key = line.substring(0, colon).trim();
        MarkdownSpec.FrontmatterKey fm = StaticCompletionLoader.getMarkdownSpec().findFrontmatterKey(key);
        return fm != null ? MarkdownSpec.formatFrontmatterKeyMarkdown(fm) : null;
    }

    private static String resolveOpeningFenceHover(String line) {
        int i = 0;
        int len = line.length();
        while (i < len && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) i++;
        if (i >= len) return null;
        char ch = line.charAt(i);
        while (i < len && line.charAt(i) == ch) i++;
        while (i < len && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) i++;
        int langEnd = i;
        while (langEnd < len && !Character.isWhitespace(line.charAt(langEnd))) langEnd++;
        String lang = (langEnd > i) ? line.substring(i, langEnd).trim() : "";
        if (lang.isEmpty()) {
            return "### Code Block\n\nFenced code block";
        }
        MarkdownSpec.CodeLanguage entry = StaticCompletionLoader.getMarkdownSpec().findCodeLanguage(lang);
        if (entry != null) {
            return MarkdownSpec.formatCodeLanguageMarkdown(entry, lang);
        }
        return "### Code Block\n\nLanguage: `" + lang + "`";
    }

    private static String resolveHeadingSlugForLine(String text, int lineStart, String fallbackTitle) {
        MdLineStream stream = MdLexer.lex(text);
        MdSyntaxTree tree = MdParser.parseBlocks(stream, text);
        List<MdParser.HeadingSlug> slugs = MdParser.extractHeadingSlugs(tree, text);
        for (MdParser.HeadingSlug hs : slugs) {
            if (hs.startOffset == lineStart) {
                return hs.slug;
            }
        }
        return MdParser.toSlug(fallbackTitle);
    }

    private enum FenceLineState {
        OUTSIDE,
        OPENING,
        BODY,
        CLOSING
    }

    private static FenceLineState inspectFenceStateAtLine(String text, int targetLineStart, int targetLineEnd) {
        int len = text.length();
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

            FenceLineState lineState = inFence ? FenceLineState.BODY : FenceLineState.OUTSIDE;
            if (spaces < 4 && k < le && (text.charAt(k) == '`' || text.charAt(k) == '~')) {
                char c = text.charAt(k);
                int run = 0;
                while (k + run < le && text.charAt(k + run) == c) run++;
                if (run >= 3) {
                    if (!inFence) {
                        inFence = true;
                        fenceChar = c;
                        fenceLen = run;
                        lineState = FenceLineState.OPENING;
                    } else if (c == fenceChar && run >= fenceLen) {
                        int rest = k + run;
                        while (rest < le && (text.charAt(rest) == ' ' || text.charAt(rest) == '\t')) rest++;
                        if (rest >= le) {
                            inFence = false;
                            fenceChar = 0;
                            fenceLen = 0;
                            lineState = FenceLineState.CLOSING;
                        }
                    }
                }
            }

            if (ls == targetLineStart) {
                return lineState;
            }
            if (ls > targetLineEnd) {
                break;
            }
        }
        return inFence ? FenceLineState.BODY : FenceLineState.OUTSIDE;
    }
}
