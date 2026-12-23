package com.cocode.vcode.ide.core.language.html;

import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.hover.HtmlHoverProvider;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.Hover;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.servers.HtmlLspServer;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end pure-JVM tests verifying unified HTML completion, ranking,
 * deprecation banners, value docs, hover parity, and embedded region boundaries.
 */
public class HtmlCompletionAndHoverUnificationTest {

    private HtmlAutoCompleteEngine engine;
    private HtmlHoverProvider hoverProvider;
    private HtmlLspServer lspServer;

    @Before
    public void setUp() {
        StaticCompletionLoader.getHtmlSpecification();
        engine = new HtmlAutoCompleteEngine();
        hoverProvider = new HtmlHoverProvider();
        lspServer = new HtmlLspServer();
    }

    @Test
    public void tagScopedAttributeValuesProvideValueDocumentation() {
        List<CompletionItem> scriptTypes = suggestAt("<script type=\"|\"></script>");
        Set<String> scriptLabels = labelsOf(scriptTypes);
        assertTrue(scriptLabels.containsAll(Arrays.asList(
                "module", "importmap", "speculationrules", "text/javascript", "application/json")));
        assertTrue(hasNonEmptyDoc(find(scriptTypes, "importmap")));
        assertTrue(hasNonEmptyDoc(find(scriptTypes, "module")));

        List<CompletionItem> buttonTypes = suggestAt("<button type=\"|\"></button>");
        Set<String> buttonLabels = labelsOf(buttonTypes);
        assertEquals(new HashSet<>(Arrays.asList("button", "submit", "reset")), buttonLabels);
        assertFalse(buttonLabels.contains("email"));
        assertFalse(buttonLabels.contains("checkbox"));

        List<CompletionItem> popovers = suggestAt("<div popover=\"|\"></div>");
        assertTrue(labelsOf(popovers).containsAll(Arrays.asList("auto", "manual", "hint")));
        assertTrue(hasNonEmptyDoc(find(popovers, "hint")));

        List<CompletionItem> hiddens = suggestAt("<div hidden=\"|\"></div>");
        assertTrue(labelsOf(hiddens).containsAll(Arrays.asList("until-found", "hidden")));
        assertTrue(hasNonEmptyDoc(find(hiddens, "until-found")));

        List<CompletionItem> closedBys = suggestAt("<dialog closedby=\"|\"></dialog>");
        assertTrue(labelsOf(closedBys).containsAll(Arrays.asList("any", "closerequest", "none")));
        assertTrue(hasNonEmptyDoc(find(closedBys, "closerequest")));

        List<CompletionItem> actions = suggestAt("<button popovertargetaction=\"|\"></button>");
        assertTrue(labelsOf(actions).containsAll(Arrays.asList("toggle", "show", "hide")));
        assertTrue(hasNonEmptyDoc(find(actions, "toggle")));
    }

    @Test
    public void booleanAndEnumeratedAttributesFormatInsertTextWithoutDuplicates() {
        List<CompletionItem> divAttrs = suggestAt("<div pop|>");
        CompletionItem popover = find(divAttrs, "popover");
        assertNotNull(popover);
        assertFalse("popover must not be classified as bare boolean",
                HtmlDefinitions.isBooleanAttribute("popover"));

        List<CompletionItem> divHidden = suggestAt("<div hid|>");
        CompletionItem hidden = find(divHidden, "hidden");
        assertNotNull(hidden);
        assertFalse("hidden must not be classified as bare boolean",
                HtmlDefinitions.isBooleanAttribute("hidden"));

        List<CompletionItem> btnDisabled = suggestAt("<button dis|>");
        CompletionItem disabled = find(btnDisabled, "disabled");
        assertNotNull(disabled);
        assertEquals("disabled", disabled.getEffectiveInsertText());

        List<CompletionItem> divInert = suggestAt("<div ine|>");
        CompletionItem inert = find(divInert, "inert");
        assertNotNull(inert);
        assertEquals("inert", inert.getEffectiveInsertText());

        List<CompletionItem> divReset = suggestAt("<div head|>");
        CompletionItem headingReset = find(divReset, "headingreset");
        assertNotNull(headingReset);
        assertEquals("headingreset", headingReset.getEffectiveInsertText());

        // Zero duplicate on* handlers inside <div on|>
        List<CompletionItem> events = suggestAt("<div on|>");
        Set<String> seen = new HashSet<>();
        for (CompletionItem ci : events) {
            assertTrue("Duplicate event completion: " + ci.getLabel(), seen.add(ci.getLabel()));
        }
    }

    @Test
    public void rankingPrioritizesTagSpecificAndDemotesDeprecatedItems() {
        List<CompletionItem> imgAttrs = suggestAt("<img |>");
        int srcIdx = indexOf(imgAttrs, "src");
        int altIdx = indexOf(imgAttrs, "alt");
        int loadingIdx = indexOf(imgAttrs, "loading");
        assertTrue("Tag-specific attrs must appear in top slice", srcIdx >= 0 && altIdx >= 0 && loadingIdx >= 0);

        // Compare relative boosts directly against global/ARIA/event items
        List<CompletionItem> ariaItem = suggestAt("<img aria-la|>");
        List<CompletionItem> eventItem = suggestAt("<img oncl|>");
        List<CompletionItem> globalItem = suggestAt("<img tit|>");
        assertTrue(find(imgAttrs, "src").getProximityBoost() > find(globalItem, "title").getProximityBoost());
        assertTrue(find(globalItem, "title").getProximityBoost() > find(ariaItem, "aria-label").getProximityBoost());
        assertTrue(find(ariaItem, "aria-label").getProximityBoost() > find(eventItem, "onclick").getProximityBoost());

        // Non-deprecated tags must rank ahead of deprecated <marquee> on <ma|
        List<CompletionItem> maTags = suggestAt("<ma|");
        int mainIdx = indexOf(maTags, "main");
        int markIdx = indexOf(maTags, "mark");
        int marqueeIdx = indexOf(maTags, "marquee");
        assertTrue(mainIdx >= 0 && markIdx >= 0 && marqueeIdx >= 0);
        assertTrue("main must outrank deprecated marquee", mainIdx < marqueeIdx);
        assertTrue("mark must outrank deprecated marquee", markIdx < marqueeIdx);
        assertTrue(find(maTags, "marquee").getDocumentation().contains("@deprecated"));
    }

    @Test
    public void hoverResolvesElementsAttributesValuesAndCaseVariantsWithoutDuplicateDeprecation() {
        assertElementHover("<dialog></dialog>", 2, "developer.mozilla.org", null);
        assertElementHover("<script></script>", 2, "developer.mozilla.org", null);
        assertElementHover("<linearGradient></linearGradient>", 4, "developer.mozilla.org", null);
        assertElementHover("<marquee></marquee>", 2, "developer.mozilla.org", "@deprecated");
        assertElementHover("<fencedframe></fencedframe>", 3, "developer.mozilla.org", "Experimental");
        assertElementHover("<img src=\"a.png\">", 2, "developer.mozilla.org", "void element");

        // Uppercase HTML and camelCase SVG lookups
        assertElementHover("<DIALOG></DIALOG>", 2, "developer.mozilla.org", null);
        assertSingleDeprecationNotice("<marquee></marquee>", 2);

        String attrsHtml = "<img fetchpriority=\"high\" srcset=\"a.png 1x\">"
                + "<dialog closedby=\"any\"></dialog>"
                + "<button commandfor=\"d\" onclick=\"\" onbeforetoggle=\"\"></button>"
                + "<div writingsuggestions=\"true\" inert popover=\"hint\" aria-description=\"desc\" aria-dropeffect=\"move\"></div>"
                + "<a HREF=\"https://example.com\"></a>"
                + "<svg preserveAspectRatio=\"xMidYMid meet\"></svg>";

        assertHoverContains(attrsHtml, attrsHtml.indexOf("fetchpriority") + 2, "fetchpriority");
        assertHoverContains(attrsHtml, attrsHtml.indexOf("srcset") + 2, "srcset");
        assertHoverContains(attrsHtml, attrsHtml.indexOf("closedby") + 2, "closedby");
        assertHoverContains(attrsHtml, attrsHtml.indexOf("commandfor") + 2, "commandfor");
        assertHoverContains(attrsHtml, attrsHtml.indexOf("writingsuggestions") + 2, "writingsuggestions");
        assertHoverContains(attrsHtml, attrsHtml.indexOf("inert") + 2, "boolean");
        assertHoverContains(attrsHtml, attrsHtml.indexOf("aria-description") + 2, "aria-description");
        assertHoverContains(attrsHtml, attrsHtml.indexOf("onbeforetoggle") + 3, "onbeforetoggle");
        assertHoverContains(attrsHtml, attrsHtml.indexOf("HREF") + 1, "href");
        assertHoverContains(attrsHtml, attrsHtml.indexOf("preserveAspectRatio") + 3, "preserveAspectRatio");

        assertSingleDeprecationNotice(attrsHtml, attrsHtml.indexOf("aria-dropeffect") + 3);

        // Attribute value docs on hover
        String valHtml = "<script type=\"importmap\"></script><div popover=\"hint\"></div><img loading=\"lazy\">";
        assertHoverContains(valHtml, valHtml.indexOf("importmap") + 2, "import map");
        assertHoverContains(valHtml, valHtml.indexOf("hint") + 1, "popover");
        assertHoverContains(valHtml, valHtml.indexOf("lazy") + 1, "Defers loading");
    }

    @Test
    public void embeddedScriptAndStyleBoundariesDoNotLeakHtmlCompletions() {
        List<CompletionItem> cssItems = suggestAt("<style>body { color: |</style>");
        for (CompletionItem ci : cssItems) {
            assertFalse("CSS region leaked HTML tag item: " + ci.getLabel(),
                    ci.getType() == CompletionItem.Type.TAG);
        }

        List<CompletionItem> jsItems = suggestAt("<script type=\"module\">const x = 1; x.|</script>");
        for (CompletionItem ci : jsItems) {
            assertFalse("JS region leaked HTML tag item: " + ci.getLabel(),
                    ci.getType() == CompletionItem.Type.TAG);
        }
    }

    private List<CompletionItem> suggestAt(String snippetWithCursor) {
        int cursor = snippetWithCursor.indexOf('|');
        String text = snippetWithCursor.substring(0, cursor) + snippetWithCursor.substring(cursor + 1);
        return engine.getSuggestions(text, cursor);
    }

    private void assertElementHover(String html, int offset, String mustContain, String extraToken) {
        TextSnapshot snap = new TextSnapshot("file:///test.html", 1, "html", html);
        LspPosition pos = snap.toPosition(offset);
        Hover h1 = hoverProvider.provideHover(snap, pos, null);
        Hover h2 = lspServer.hover(snap, pos);
        assertNotNull(h1);
        assertNotNull(h2);
        assertTrue(h1.getMarkdownContent().contains(mustContain));
        assertTrue(h2.getMarkdownContent().contains(mustContain));
        if (extraToken != null) {
            assertTrue(h1.getMarkdownContent().contains(extraToken));
            assertTrue(h2.getMarkdownContent().contains(extraToken));
        }
    }

    private void assertHoverContains(String html, int offset, String expectedSubstr) {
        TextSnapshot snap = new TextSnapshot("file:///test.html", 1, "html", html);
        LspPosition pos = snap.toPosition(offset);
        Hover h1 = hoverProvider.provideHover(snap, pos, null);
        Hover h2 = lspServer.hover(snap, pos);
        assertNotNull("HtmlHoverProvider returned null at offset " + offset, h1);
        assertNotNull("HtmlLspServer returned null at offset " + offset, h2);
        assertTrue("Expected '" + expectedSubstr + "' in: " + h1.getMarkdownContent(),
                h1.getMarkdownContent().toLowerCase().contains(expectedSubstr.toLowerCase()));
        assertTrue("Expected '" + expectedSubstr + "' in LSP hover: " + h2.getMarkdownContent(),
                h2.getMarkdownContent().toLowerCase().contains(expectedSubstr.toLowerCase()));
    }

    private void assertSingleDeprecationNotice(String html, int offset) {
        TextSnapshot snap = new TextSnapshot("file:///test.html", 1, "html", html);
        LspPosition pos = snap.toPosition(offset);
        String m1 = hoverProvider.provideHover(snap, pos, null).getMarkdownContent();
        String m2 = lspServer.hover(snap, pos).getMarkdownContent();
        assertEquals("Duplicate @deprecated in HtmlHoverProvider: " + m1, 1, countOccurrences(m1, "@deprecated"));
        assertEquals("Duplicate @deprecated in HtmlLspServer: " + m2, 1, countOccurrences(m2, "@deprecated"));
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int idx = 0;
        while ((idx = text.indexOf(needle, idx)) != -1) {
            count++;
            idx += needle.length();
        }
        return count;
    }

    private static Set<String> labelsOf(List<CompletionItem> items) {
        Set<String> labels = new HashSet<>();
        for (CompletionItem ci : items) labels.add(ci.getLabel());
        return labels;
    }

    private static CompletionItem find(List<CompletionItem> items, String label) {
        for (CompletionItem ci : items) {
            if (label.equals(ci.getLabel())) return ci;
        }
        return null;
    }

    private static int indexOf(List<CompletionItem> items, String label) {
        for (int i = 0; i < items.size(); i++) {
            if (label.equals(items.get(i).getLabel())) return i;
        }
        return -1;
    }

    private static boolean hasNonEmptyDoc(CompletionItem item) {
        return item != null && item.getDocumentation() != null && !item.getDocumentation().trim().isEmpty();
    }
}
