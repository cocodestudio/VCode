package com.cocode.vcode.ide.core.completion.staticdata;

import com.cocode.vcode.ide.core.snippet.TextMateSnippet;
import com.cocode.vcode.ide.core.snippet.TextMateSnippetRegistry;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Verifies schema integrity, asset hygiene, and lookup invariants for Markdown static data
 * ({@code data/markdown.json}, {@code snippets/markdown.json}, {@code data/completion_presentation.json}).
 */
public class MarkdownCatalogAndSpecTest {

    @Before
    public void setUp() {
        StaticCompletionLoader.resetForTest();
        StaticAssetReader.resetForTest();
        TextMateSnippetRegistry.getInstance().clearCache();
    }

    @After
    public void tearDown() {
        StaticCompletionLoader.resetForTest();
        StaticAssetReader.resetForTest();
        TextMateSnippetRegistry.getInstance().clearCache();
    }

    @Test
    public void testMarkdownDataAssetHasZeroRawPipes() throws Exception {
        String raw = readWorkspaceAsset("data/markdown.json");
        assertFalse("data/markdown.json must not contain legacy pipe characters", raw.contains("|"));
    }

    @Test
    public void testMarkdownSpecLoadsAllLegacyAndModernCodeLanguages() {
        MarkdownSpec spec = StaticCompletionLoader.getMarkdownSpec();
        assertNotNull(spec);
        assertFalse("MarkdownSpec must not be empty", spec.isEmpty());

        String[] requiredTags = {
                // All 27 legacy entries
                "html", "css", "javascript", "js", "jsx", "mjs", "cjs",
                "typescript", "ts", "tsx", "json", "markdown", "md",
                "python", "py", "bash", "sh", "shell", "sql", "xml",
                "yaml", "yml", "java", "c", "cpp", "rust", "go",
                // Modern additions
                "kotlin", "kt", "scss", "jsonc", "graphql", "toml",
                "dockerfile", "mermaid", "latex", "diff", "powershell",
                "plaintext", "zig", "svelte", "vue"
        };

        Set<String> seen = new HashSet<>();
        for (MarkdownSpec.CodeLanguageTag tag : spec.getAllCodeLanguageTags()) {
            String lower = tag.tag.toLowerCase();
            assertTrue("Duplicate code language tag/alias: " + tag.tag, seen.add(lower));
            assertFalse("Description must not be empty for " + tag.tag, tag.language.description.isEmpty());
        }

        for (String req : requiredTags) {
            assertNotNull("Missing required code-block language tag: " + req, spec.findCodeLanguage(req));
        }

        MarkdownSpec.CodeLanguage ts = spec.findCodeLanguage("TS");
        assertNotNull(ts);
        assertEquals("typescript", ts.id);

        MarkdownSpec.CodeLanguage yml = spec.findCodeLanguage("yml");
        assertNotNull(yml);
        assertEquals("yaml", yml.id);
    }

    @Test
    public void testGfmAlertsFrontmatterKeysAndEmojis() {
        MarkdownSpec spec = StaticCompletionLoader.getMarkdownSpec();

        // 5 GFM alerts
        assertEquals(5, spec.gfmAlerts.size());
        for (String id : new String[]{"NOTE", "TIP", "IMPORTANT", "WARNING", "CAUTION"}) {
            MarkdownSpec.GfmAlert alert = spec.findGfmAlert(id.toLowerCase());
            assertNotNull("Missing GFM alert: " + id, alert);
            assertFalse(alert.description.isEmpty());
        }

        // 23 unique frontmatter keys
        assertEquals(23, spec.frontmatterKeys.size());
        Set<String> fmKeys = new HashSet<>();
        for (MarkdownSpec.FrontmatterKey fk : spec.frontmatterKeys) {
            assertTrue("Duplicate frontmatter key: " + fk.key, fmKeys.add(fk.key.toLowerCase()));
            assertFalse("Empty type for frontmatter key: " + fk.key, fk.type.isEmpty());
            assertFalse("Empty description for frontmatter key: " + fk.key, fk.description.isEmpty());
            assertFalse("Empty insertText for frontmatter key: " + fk.key, fk.insertText.isEmpty());
        }

        // >= 90 unique emojis with valid glyphs
        assertTrue("Expected >= 90 curated emojis, found " + spec.emojis.size(), spec.emojis.size() >= 90);
        Set<String> shortcodes = new HashSet<>();
        for (MarkdownSpec.EmojiEntry emoji : spec.emojis) {
            assertTrue("Duplicate emoji shortcode: " + emoji.shortcode,
                    shortcodes.add(emoji.shortcode.toLowerCase()));
            assertFalse("Empty glyph for emoji: " + emoji.shortcode, emoji.glyph.trim().isEmpty());
            assertFalse("Empty description for emoji: " + emoji.shortcode, emoji.description.isEmpty());
        }

        MarkdownSpec.EmojiEntry rocketPlain = spec.findEmoji("rocket");
        MarkdownSpec.EmojiEntry rocketColons = spec.findEmoji(":rocket:");
        assertNotNull(rocketPlain);
        assertNotNull(rocketColons);
        assertEquals("🚀", rocketPlain.glyph);
        assertEquals("🚀", rocketColons.glyph);
    }

    @Test
    public void testMarkdownSnippetsFixedAndNoDuplicatePrefixes() {
        List<TextMateSnippet> snippets = TextMateSnippetRegistry.getInstance().getSnippets("markdown");
        assertNotNull(snippets);
        assertFalse(snippets.isEmpty());

        Set<String> prefixes = new HashSet<>();
        TextMateSnippet hr = null;
        TextMateSnippet badge = null;

        for (TextMateSnippet s : snippets) {
            assertTrue("Duplicate snippet prefix: " + s.getPrefix() + " (" + s.getName() + ")",
                    prefixes.add(s.getPrefix()));
            if ("--- Horizontal Rule".equals(s.getName())) hr = s;
            if ("Shields Badge".equals(s.getName())) badge = s;
        }

        assertNotNull("Horizontal Rule snippet missing", hr);
        assertFalse("Horizontal Rule body must not contain literal \\n", hr.getBody().contains("\\n"));
        assertTrue("Horizontal Rule body must contain a real newline", hr.getBody().contains("\n"));

        assertNotNull("Shields Badge snippet missing", badge);
        assertFalse("Shields Badge body must not contain stray )})]", badge.getBody().contains(")})]"));

        for (String expectedPrefix : new String[]{
                "alert-note", "alert-tip", "alert-important", "alert-warning", "alert-caution",
                "footnote", "reflink", "kbd", "math", "mermaid", "frontmatter"
        }) {
            assertTrue("Missing expected snippet prefix: " + expectedPrefix, prefixes.contains(expectedPrefix));
        }
    }

    @Test
    public void testCompletionPresentationContainsAllMarkdownKindLabels() throws Exception {
        String raw = readWorkspaceAsset("data/completion_presentation.json");
        JSONObject root = new JSONObject(raw);
        JSONObject labels = root.getJSONObject("kindLabels");
        for (String key : new String[]{
                "md.language", "md.heading", "md.alert",
                "md.frontmatter", "md.emoji", "md.reference", "md.footnote"
        }) {
            assertTrue("Missing kindLabel in completion_presentation.json: " + key, labels.has(key));
            assertFalse("Empty kindLabel for " + key, labels.getString(key).isEmpty());
        }
    }

    private static String readWorkspaceAsset(String relativePath) throws Exception {
        String[] roots = {"app/src/main/assets", "../app/src/main/assets", "src/main/assets"};
        for (String root : roots) {
            File f = new File(root, relativePath);
            if (f.exists() && f.isFile()) {
                return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            }
        }
        throw new IllegalStateException("Asset not found: " + relativePath);
    }
}
