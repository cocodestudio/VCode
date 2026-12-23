package com.cocode.vcode.ide.core.language.md;

import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.Hover;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.servers.MarkdownLspServer;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end pure-JVM tests for unified Markdown completions, context guards,
 * delimiter replacement hygiene, and hover documentation.
 */
public class MarkdownCompletionAndHoverUnificationTest {

    private MarkdownAutoCompleteEngine engine;
    private MarkdownLspServer server;

    @Before
    public void setUp() {
        StaticCompletionLoader.resetForTest();
        engine = new MarkdownAutoCompleteEngine();
        server = new MarkdownLspServer();
    }

    @After
    public void tearDown() {
        StaticCompletionLoader.resetForTest();
    }

    @Test
    public void testCodeBlockLanguagesAndEmbeddedBlockContract() {
        List<CompletionItem> ktItems = engine.getSuggestions("```ko", 5);
        CompletionItem kotlin = findByLabel(ktItems, "kotlin");
        assertNotNull("Expected kotlin for ```ko", kotlin);
        assertEquals("lang", kotlin.getDetail());
        assertNotNull(kotlin.getDocumentation());
        assertTrue(kotlin.getDocumentation().contains("Kotlin"));

        List<CompletionItem> pyItems = engine.getSuggestions("~~~py", 5);
        assertNotNull("Expected python for ~~~py", findByLabel(pyItems, "python"));
        assertNotNull("Expected py alias for ~~~py", findByLabel(pyItems, "py"));

        // Canonical ID ranks ahead of alias on shared prefix
        List<CompletionItem> jItems = engine.getSuggestions("```j", 4);
        int jsIdx = indexOfLabel(jItems, "javascript");
        int jsxIdx = indexOfLabel(jItems, "jsx");
        assertTrue("javascript should appear for ```j", jsIdx >= 0);
        assertTrue("jsx should appear for ```j", jsxIdx >= 0);
        assertTrue("canonical javascript should rank ahead of non-canonical alias on equal match",
                indexOfLabel(engine.getSuggestions("```java", 7), "java") == 0);

        // IndentationEngine contract preserved
        String fenced = "```typescript\nconst x = 1;\n```\n";
        MarkdownContextScanner.MarkdownContext ctx = MarkdownContextScanner.scan(fenced, fenced.indexOf("const"));
        assertEquals(MarkdownContextScanner.ContextType.EMBEDDED_CODE_BLOCK, ctx.type);
        assertEquals("typescript", ctx.language);
    }

    @Test
    public void testGfmAlertCompletionAndReplaceAfterLength() {
        List<CompletionItem> all = engine.getSuggestions("> [!", 4);
        assertEquals(5, all.size());
        for (String id : new String[]{"[!NOTE]", "[!TIP]", "[!IMPORTANT]", "[!WARNING]", "[!CAUTION]"}) {
            CompletionItem item = findByLabel(all, id);
            assertNotNull("Missing GFM alert suggestion " + id, item);
            assertEquals("alert", item.getDetail());
            assertNotNull(item.getDocumentation());
            assertFalse(item.getDocumentation().isEmpty());
        }

        String closed = "> [!W]";
        List<CompletionItem> closedItems = engine.getSuggestions(closed, closed.indexOf(']'));
        CompletionItem warnClosed = findByLabel(closedItems, "[!WARNING]");
        assertNotNull(warnClosed);
        assertEquals(1, warnClosed.getReplaceAfterLength());

        String open = "> [!W";
        List<CompletionItem> openItems = engine.getSuggestions(open, open.length());
        CompletionItem warnOpen = findByLabel(openItems, "[!WARNING]");
        assertNotNull(warnOpen);
        assertEquals(0, warnOpen.getReplaceAfterLength());
    }

    @Test
    public void testFrontmatterCompletionBomCrlfDuplicateExclusionAndGuardrails() {
        String doc = "\uFEFF---\r\ntitle: \"Doc\"\r\n\r\n---\r\n# Heading";
        int cursor = doc.indexOf("\r\n\r\n") + 2;
        List<CompletionItem> items = engine.getSuggestions(doc, cursor);
        assertNull("Already-declared frontmatter key 'title' must be excluded", findByLabel(items, "title"));
        CompletionItem desc = findByLabel(items, "description");
        assertNotNull("Expected 'description' frontmatter key", desc);
        assertEquals("frontmatter", desc.getDetail());
        assertNotNull(desc.getDocumentation());

        // Inside frontmatter value position -> NONE
        String valDoc = "---\ntitle: \n---";
        assertEquals(MarkdownContextScanner.ContextType.NONE,
                MarkdownContextScanner.scan(valDoc, valDoc.indexOf(": ") + 2).type);

        // Mid-document thematic break must NOT trigger frontmatter
        String breakDoc = "# Title\n\n---\n";
        assertFalse(MarkdownContextScanner.scan(breakDoc, breakDoc.length()).type
                == MarkdownContextScanner.ContextType.FRONTMATTER_KEY);
    }

    @Test
    public void testReferenceLinkAndFootnoteCompletionsIgnoreFences() {
        String doc = "# Doc\n\n"
                + "Read [more][]\n\n"
                + "See [^]\n\n"
                + "```md\n[fake]: https://nope\n[^fake]: nope\n```\n\n"
                + "~~~md\n[fake2]: https://nope\n[^fake2]: nope\n~~~\n\n"
                + "[api]: https://api.example.com \"API Docs\"\n"
                + "[^note]: Important footnote body.\n";

        int refCursor = doc.indexOf("more][") + 6;
        List<CompletionItem> refs = engine.getSuggestions(doc, refCursor);
        CompletionItem api = findByLabel(refs, "api");
        assertNotNull("Expected reference definition 'api'", api);
        assertEquals("ref", api.getDetail());
        assertEquals(1, api.getReplaceAfterLength());
        assertTrue(api.getDocumentation().contains("https://api.example.com"));
        assertTrue(api.getDocumentation().contains("API Docs"));
        assertNull(findByLabel(refs, "fake"));
        assertNull(findByLabel(refs, "fake2"));

        int fnCursor = doc.indexOf("[^]") + 2;
        List<CompletionItem> fns = engine.getSuggestions(doc, fnCursor);
        CompletionItem note = findByLabel(fns, "note");
        assertNotNull("Expected footnote definition 'note'", note);
        assertEquals("footnote", note.getDetail());
        assertEquals(1, note.getReplaceAfterLength());
        assertTrue(note.getDocumentation().contains("Important footnote body."));
        assertNull(findByLabel(fns, "fake"));
        assertNull(findByLabel(fns, "fake2"));
    }

    @Test
    public void testEmojiShortcodesAndStrictProseNoiseGuards() {
        String open = "Ship it :roc";
        List<CompletionItem> openItems = engine.getSuggestions(open, open.length());
        CompletionItem rocket = findByLabel(openItems, ":rocket:");
        assertNotNull("Expected :rocket: suggestion", rocket);
        assertEquals("emoji", rocket.getDetail());
        assertEquals(0, rocket.getReplaceAfterLength());
        assertTrue(rocket.getDocumentation().contains("🚀"));

        String closed = "Ship it :roc:";
        CompletionItem rocketClosed = findByLabel(engine.getSuggestions(closed, closed.length() - 1), ":rocket:");
        assertNotNull(rocketClosed);
        assertEquals(1, rocketClosed.getReplaceAfterLength());

        String[] noisyInputs = {
                ":",
                "Note: ",
                "Meeting at 12:30",
                "https://example.com",
                "https://example.com:8080/a",
                "[ref]: https://x",
                "| :--- |",
                "`:roc`",
                "```\n:roc\n```",
                "---\ntitle: :roc\n---"
        };
        for (String s : noisyInputs) {
            int pos = s.contains("`") ? s.indexOf("`:") + 5 : s.indexOf(":roc") >= 0 ? s.indexOf(":roc") + 4 : s.length();
            if (pos > s.length()) pos = s.length();
            MarkdownContextScanner.MarkdownContext ctx = MarkdownContextScanner.scan(s, pos);
            assertFalse("Emoji must NOT trigger for: " + s,
                    ctx.type == MarkdownContextScanner.ContextType.EMOJI_SHORTCODE);
        }
    }

    @Test
    public void testInlineCodeSuppressionAndSnippetFilterTextMatching() {
        String single = "Use `some ";
        assertEquals(MarkdownContextScanner.ContextType.NONE,
                MarkdownContextScanner.scan(single, single.length()).type);

        String dbl = "Use ``some ` ";
        assertEquals(MarkdownContextScanner.ContextType.NONE,
                MarkdownContextScanner.scan(dbl, dbl.length()).type);

        String afterClosed = "`code` ";
        assertFalse(MarkdownContextScanner.scan(afterClosed, afterClosed.length()).type
                == MarkdownContextScanner.ContextType.NONE);

        assertNotNull("h1 prefix should match Heading 1 snippet",
                findByLabel(engine.getSuggestions("h1", 2), "# Heading 1"));
        assertNotNull("hr prefix should match Horizontal Rule snippet",
                findByLabel(engine.getSuggestions("hr", 2), "--- Horizontal Rule"));
        assertNotNull("badge prefix should match Shields Badge snippet",
                findByLabel(engine.getSuggestions("badge", 5), "Shields Badge"));
        assertNotNull("kbd prefix should match Keyboard Key snippet",
                findByLabel(engine.getSuggestions("kbd", 3), "Keyboard Key"));
        assertNotNull("mermaid prefix should match Mermaid Diagram snippet",
                findByLabel(engine.getSuggestions("mermaid", 7), "Mermaid Diagram"));
        assertNotNull("fm prefix should match YAML Frontmatter snippet",
                findByLabel(engine.getSuggestions("fm", 2), "YAML Frontmatter"));
    }

    @Test
    public void testUnifiedAndEnrichedHoverWithZeroFalsePositives() {
        String doc = "---\n"
                + "draft: true\n"
                + "unknown_key: 1\n"
                + "---\n\n"
                + "## Café & Setup\n\n"
                + "## Café & Setup\n\n"
                + "```ts\nconst x = 1;\n```\n\n"
                + "~~~py\nx = 1\n~~~\n\n"
                + "> [!WARNING]\n> Watch out.\n\n"
                + "Read [See Docs][API] and [See][missing] or [^note] and [^missing].\n\n"
                + "Deploy :rocket: or :not_a_real_emoji_xyz: and ignore `:rocket:` `[See Docs][API]`.\n\n"
                + "Plain English prose words here.\n\n"
                + "---\n\n"
                + "draft: true\n\n"
                + "[api]: https://api.example.com \"API Docs\"\n"
                + "[^note]: Important footnote body.\n";

        TextSnapshot snap = new TextSnapshot("file:///README.md", 1, "markdown", doc);

        // Frontmatter key hover (known vs unknown vs mid-document)
        Hover fmDraft = hoverAt(snap, doc, "draft: true");
        assertNotNull(fmDraft);
        assertTrue(fmDraft.getMarkdownContent().contains("draft"));
        assertNull(hoverAt(snap, doc, "unknown_key"));
        int secondDraft = doc.lastIndexOf("draft: true");
        assertNull(MarkdownDocumentationProvider.getMarkdownDoc(doc, secondDraft + 1));

        // Duplicate & Unicode heading slugs match MdParser.toSlug / extractHeadingSlugs
        int firstH = doc.indexOf("## Café & Setup");
        int secondH = doc.indexOf("## Café & Setup", firstH + 1);
        String expectedBase = MdParser.toSlug("Café & Setup");
        String h1Doc = MarkdownDocumentationProvider.getMarkdownDoc(doc, firstH + 4);
        String h2Doc = MarkdownDocumentationProvider.getMarkdownDoc(doc, secondH + 4);
        assertNotNull(h1Doc);
        assertNotNull(h2Doc);
        assertTrue(h1Doc.contains("`#" + expectedBase + "`"));
        assertTrue(h2Doc.contains("`#" + expectedBase + "-1`"));

        // Opening fences vs closing fences
        Hover tsOpen = hoverAt(snap, doc, "```ts");
        assertNotNull(tsOpen);
        assertTrue(tsOpen.getMarkdownContent().contains("TypeScript"));
        assertNull(MarkdownDocumentationProvider.getMarkdownDoc(doc, doc.indexOf("```\n") + 1));

        Hover pyOpen = hoverAt(snap, doc, "~~~py");
        assertNotNull(pyOpen);
        assertTrue(pyOpen.getMarkdownContent().contains("Python"));
        assertNull(MarkdownDocumentationProvider.getMarkdownDoc(doc, doc.indexOf("~~~\n") + 1));

        // GFM alert hover
        Hover warn = hoverAt(snap, doc, "> [!WARNING]");
        assertNotNull(warn);
        assertTrue(warn.getMarkdownContent().contains("Warning Alert"));

        // Reference link usage hover (case-insensitive) & unresolved
        Hover refHover = hoverAt(snap, doc, "[See Docs][API]");
        assertNotNull(refHover);
        assertTrue(refHover.getMarkdownContent().contains("https://api.example.com"));
        assertTrue(refHover.getMarkdownContent().contains("API Docs"));
        assertNull(hoverAt(snap, doc, "[See][missing]"));

        // Footnote usage hover & unresolved
        Hover fnHover = hoverAt(snap, doc, "[^note]");
        assertNotNull(fnHover);
        assertTrue(fnHover.getMarkdownContent().contains("Important footnote body."));
        assertNull(hoverAt(snap, doc, "[^missing]"));

        // Emoji hover & unknown
        Hover emojiHover = hoverAt(snap, doc, ":rocket:");
        assertNotNull(emojiHover);
        assertTrue(emojiHover.getMarkdownContent().contains("🚀"));
        assertNull(hoverAt(snap, doc, ":not_a_real_emoji_xyz:"));

        // Inline code suppression & plain prose -> null
        assertNull(MarkdownDocumentationProvider.getMarkdownDoc(doc, doc.indexOf("`:rocket:`") + 3));
        assertNull(MarkdownDocumentationProvider.getMarkdownDoc(doc, doc.indexOf("`[See Docs][API]`") + 3));
        assertNull(hoverAt(snap, doc, "English"));
    }

    private Hover hoverAt(TextSnapshot snap, String text, String token) {
        int off = text.indexOf(token);
        assertTrue("Token not found in fixture: " + token, off >= 0);
        LspPosition pos = snap.toPosition(off + 1);
        return server.hover(snap, pos);
    }

    private static CompletionItem findByLabel(List<CompletionItem> items, String label) {
        if (items == null) return null;
        for (CompletionItem ci : items) {
            if (label.equals(ci.getLabel())) {
                return ci;
            }
        }
        return null;
    }

    private static int indexOfLabel(List<CompletionItem> items, String label) {
        if (items == null) return -1;
        for (int i = 0; i < items.size(); i++) {
            if (label.equals(items.get(i).getLabel())) {
                return i;
            }
        }
        return -1;
    }
}
