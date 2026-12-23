package com.cocode.vcode.ide.core.completion.staticdata;

import com.cocode.vcode.ide.core.lsp.model.CompletionItem;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Guards data/html.json catalog invariants and verifies exact cold-JSON vs.
 * warm v2_html.bin round-trip parity across metadata, docs, and StreamingCompletionReader.
 */
public class HtmlCatalogAndBinaryCacheParityTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private File cacheDir;

    @Before
    public void setUp() throws Exception {
        StaticCompletionLoader.resetForTest();
        cacheDir = tempFolder.newFolder("html_bin_cache");
        StaticCompletionLoader.setCustomCacheDirForTest(cacheDir);
    }

    @After
    public void tearDown() {
        StaticAssetReader.setAssetOverride(StaticCompletionLoader.HTML_DATA_ASSET, null);
        StaticCompletionLoader.resetForTest();
    }

    @Test
    public void catalogSatisfiesSchemaAndContentInvariants() {
        HtmlSpecification spec = StaticCompletionLoader.getHtmlSpecification();
        assertNotNull(spec);
        assertEquals(167, spec.tags.length);

        Set<String> seenTagsLower = new HashSet<>();
        Set<String> voidTags = new HashSet<>();
        for (StaticCompletionItem tag : spec.tags) {
            String lower = tag.label.toLowerCase(Locale.ROOT);
            assertTrue("Case-insensitive duplicate tag: " + tag.label, seenTagsLower.add(lower));
            if (tag.selfClosing) {
                voidTags.add(lower);
            }

            HtmlSpecification.TagMetadata meta = spec.tagMetadataMap.get(lower);
            assertNotNull("Missing TagMetadata for " + tag.label, meta);
            assertTrue("Short description for <" + tag.label + ">: " + meta.description,
                    meta.description.trim().length() >= 30);
            assertFalse("Missing mdnUrl for <" + tag.label + ">", meta.mdnUrl.trim().isEmpty());
            assertFalse("Missing snippet for <" + tag.label + ">", meta.snippet.trim().isEmpty());

            Set<String> seenTagAttrs = new HashSet<>();
            for (String attr : meta.attributes) {
                assertTrue("Duplicate attr '" + attr + "' on <" + tag.label + ">", seenTagAttrs.add(attr));
            }
        }

        // Canonical camelCase SVG tags present; lowercase duplicates absent
        assertTrue(hasExactTagName(spec, "clipPath"));
        assertTrue(hasExactTagName(spec, "foreignObject"));
        assertTrue(hasExactTagName(spec, "linearGradient"));
        assertTrue(hasExactTagName(spec, "radialGradient"));
        assertFalse(hasExactTagName(spec, "clippath"));
        assertFalse(hasExactTagName(spec, "foreignobject"));
        assertFalse(hasExactTagName(spec, "lineargradient"));
        assertFalse(hasExactTagName(spec, "radialgradient"));

        // Exact 13 WHATWG void elements (no obsolete param)
        Set<String> expectedVoid = new HashSet<>(Arrays.asList(
                "area", "base", "br", "col", "embed", "hr", "img",
                "input", "link", "meta", "source", "track", "wbr"
        ));
        assertEquals(expectedVoid, voidTags);
        assertFalse(voidTags.contains("param"));

        // Zero overlap between globalAttributes and eventAttributes; zero on* in globalAttributes
        Set<String> globalNames = new HashSet<>();
        for (CompletionItem g : spec.globalAttributeItems) {
            String lower = g.getLabel().toLowerCase(Locale.ROOT);
            assertTrue("Duplicate global attr: " + g.getLabel(), globalNames.add(lower));
            assertFalse("Event handler leaked into globalAttributes: " + g.getLabel(), lower.startsWith("on"));
            assertTrue("Short global desc for " + g.getLabel(), g.getDocumentation().trim().length() >= 15);
        }

        Set<String> eventNames = new HashSet<>();
        for (CompletionItem e : spec.eventAttributeItems) {
            String lower = e.getLabel().toLowerCase(Locale.ROOT);
            assertTrue("Duplicate event attr: " + e.getLabel(), eventNames.add(lower));
            assertTrue("Short event desc for " + e.getLabel(), e.getDocumentation().trim().length() >= 15);
        }
        assertTrue("Overlap between global and event attrs", Collections.disjoint(globalNames, eventNames));

        // Unique entities and attributes catalog entries
        Set<String> entityNames = new HashSet<>();
        for (CompletionItem ent : spec.entityItems) {
            assertTrue("Duplicate entity: " + ent.getLabel(), entityNames.add(ent.getLabel()));
        }
        assertTrue("Expected >= 100 entities", spec.entityItems.size() >= 100);
        assertEquals(spec.attributes.size(), spec.attributeDocMap.size());

        // Boolean attributes exclude enumerated-with-shorthand popover/hidden
        assertFalse(spec.isBooleanAttribute("popover"));
        assertFalse(spec.isBooleanAttribute("hidden"));
        for (String b : Arrays.asList("disabled", "inert", "headingreset", "novalidate", "required", "readonly")) {
            assertTrue("Expected boolean attr: " + b, spec.isBooleanAttribute(b));
        }

        // Modern additions & flags
        for (String g : Arrays.asList(
                "writingsuggestions", "headingoffset", "headingreset",
                "aria-braillelabel", "aria-brailleroledescription",
                "aria-colindextext", "aria-description", "aria-rowindextext")) {
            assertTrue("Missing global/ARIA attr: " + g, globalNames.contains(g));
        }
        assertTrue(spec.isDeprecatedTag("marquee"));
        assertTrue(spec.isDeprecatedTag("font"));
        assertTrue(spec.isDeprecatedTag("acronym"));
        assertTrue(spec.isDeprecatedAttribute("aria-dropeffect"));
        assertTrue(spec.isDeprecatedAttribute("aria-grabbed"));
        assertTrue(spec.tagMetadataMap.get("fencedframe").experimental);
        assertTrue(spec.tagMetadataMap.get("portal").experimental);
        assertTrue(spec.tagMetadataMap.get("selectedcontent").experimental);

        for (String ev : Arrays.asList("onbeforetoggle", "oncommand", "onscrollend", "onformdata", "onselectionchange")) {
            assertTrue("Missing modern event: " + ev, eventNames.contains(ev));
        }

        // Tag-scoped attribute values & modern enums
        List<String> scriptTypes = Arrays.asList(spec.attributeValues.get("script.type"));
        assertTrue(scriptTypes.contains("importmap"));
        assertTrue(scriptTypes.contains("speculationrules"));
        assertEquals(22, spec.attributeValues.get("input.type").length);
        assertFalse(Arrays.asList(spec.attributeValues.get("input.type")).contains("datetime"));
        assertTrue(Arrays.asList(spec.attributeValues.get("hidden")).contains("until-found"));
        assertTrue(Arrays.asList(spec.attributeValues.get("popover")).contains("hint"));
        assertNotNull(spec.attributeValues.get("popovertargetaction"));
        assertNotNull(spec.attributeValues.get("command"));
        assertNotNull(spec.attributeValues.get("closedby"));
        assertNotNull(spec.attributeValues.get("blocking"));
        assertEquals(3, spec.attributeValues.get("button.type").length);
        assertEquals(3, spec.attributeValues.get("form.method").length);
    }

    @Test
    public void binaryCacheRoundTripPreservesFullParityWithoutJsonAccess() {
        // 1. Cold parse from data/html.json
        HtmlSpecification cold = StaticCompletionLoader.getHtmlSpecification();
        assertNotNull(cold);
        assertTrue(cold.tags.length > 0);

        File binFile = new File(cacheDir, "v2_html.bin");
        StaticCompletionLoader.saveHtmlSpecificationToBinaryCache(binFile, cold);
        assertTrue("v2_html.bin must be written", binFile.exists() && binFile.length() > 0);

        // Snapshot representative entries across every section
        Map<String, HtmlSpecification.TagMetadata> coldTags = new HashMap<>();
        for (String name : Arrays.asList("div", "img", "script", "marquee", "fencedframe", "lineargradient")) {
            coldTags.put(name, cold.tagMetadataMap.get(name));
        }
        Map<String, String> coldGlobalDocs = indexDocs(cold.globalAttributeItems);
        Map<String, String> coldEventDocs = indexDocs(cold.eventAttributeItems);
        Map<String, String> coldDoctypeDocs = indexDocs(cold.doctypeItems);
        Map<String, String> coldEntityDocs = indexDocs(cold.entityItems);
        Map<String, String> coldRichAttrs = new HashMap<>();
        for (String attr : Arrays.asList("href", "srcset", "closedby", "commandfor", "integrity")) {
            coldRichAttrs.put(attr, cold.attributeDocMap.get(attr).documentation);
        }

        // 2. Wipe in-memory caches and poison data/html.json so warm load MUST use v2_html.bin
        StaticCompletionLoader.resetForTest();
        StaticCompletionLoader.setCustomCacheDirForTest(cacheDir);
        StaticAssetReader.setAssetOverride(StaticCompletionLoader.HTML_DATA_ASSET, "");

        HtmlSpecification warm = StaticCompletionLoader.getHtmlSpecification();
        assertNotNull(warm);
        assertEquals(cold.tags.length, warm.tags.length);
        assertEquals(cold.booleanAttributes, warm.booleanAttributes);
        assertEquals(cold.valueDocs, warm.valueDocs);
        assertEquals(cold.attributeDocMap.size(), warm.attributeDocMap.size());

        for (Map.Entry<String, HtmlSpecification.TagMetadata> e : coldTags.entrySet()) {
            HtmlSpecification.TagMetadata wm = warm.tagMetadataMap.get(e.getKey());
            assertNotNull("Warm cache missing TagMetadata: " + e.getKey(), wm);
            assertEquals(e.getValue().name, wm.name);
            assertEquals(e.getValue().isVoid, wm.isVoid);
            assertEquals(e.getValue().description, wm.description);
            assertEquals(e.getValue().mdnUrl, wm.mdnUrl);
            assertEquals(e.getValue().deprecated, wm.deprecated);
            assertEquals(e.getValue().experimental, wm.experimental);
            assertArrayEquals(e.getValue().attributes, wm.attributes);
        }

        assertEquals(coldGlobalDocs, indexDocs(warm.globalAttributeItems));
        assertEquals(coldEventDocs, indexDocs(warm.eventAttributeItems));
        assertEquals(coldDoctypeDocs, indexDocs(warm.doctypeItems));
        assertEquals(coldEntityDocs, indexDocs(warm.entityItems));

        for (String attr : Arrays.asList("popover", "writingsuggestions", "aria-description", "aria-dropeffect")) {
            assertEquals(cold.isDeprecatedAttribute(attr), warm.isDeprecatedAttribute(attr));
        }

        for (Map.Entry<String, String> e : coldRichAttrs.entrySet()) {
            assertEquals(e.getValue(), warm.attributeDocMap.get(e.getKey()).documentation);
        }

        // Verify StreamingCompletionReader was repopulated on warm load
        assertEquals(coldRichAttrs.get("closedby"), StreamingCompletionReader.getLazyDocumentation("html_attr", "closedby"));
        assertEquals(coldEventDocs.get("onbeforetoggle"), StreamingCompletionReader.getLazyDocumentation("html_attr", "onbeforetoggle"));
        assertEquals(coldTags.get("script").description, StreamingCompletionReader.getLazyDocumentation("html", "script"));

        // Verify key valueDocs & attributeValues survived round-trip
        assertArrayEquals(cold.attributeValues.get("script.type"), warm.attributeValues.get("script.type"));
        assertArrayEquals(cold.attributeValues.get("popover"), warm.attributeValues.get("popover"));
        assertArrayEquals(cold.attributeValues.get("hidden"), warm.attributeValues.get("hidden"));
        assertEquals(cold.valueDocs.get("script.type.importmap"), warm.valueDocs.get("script.type.importmap"));
        assertEquals(cold.valueDocs.get("popover.hint"), warm.valueDocs.get("popover.hint"));
        assertEquals(cold.valueDocs.get("hidden.until-found"), warm.valueDocs.get("hidden.until-found"));
        assertEquals(cold.valueDocs.get("loading.lazy"), warm.valueDocs.get("loading.lazy"));
        assertNotNull(coldEntityDocs.get("&nbsp;"));
        assertNotNull(coldEntityDocs.get("&mdash;"));
        assertNotNull(coldEntityDocs.get("&Omega;"));
    }

    private static boolean hasExactTagName(HtmlSpecification spec, String exact) {
        for (StaticCompletionItem item : spec.tags) {
            if (exact.equals(item.label)) return true;
        }
        return false;
    }

    private static Map<String, String> indexDocs(List<CompletionItem> items) {
        Map<String, String> map = new HashMap<>();
        for (CompletionItem ci : items) {
            map.put(ci.getLabel(), ci.getDocumentation());
        }
        return map;
    }
}
