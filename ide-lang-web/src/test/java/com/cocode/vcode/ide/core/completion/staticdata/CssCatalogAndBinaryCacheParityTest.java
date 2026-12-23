package com.cocode.vcode.ide.core.completion.staticdata;

import com.cocode.vcode.ide.core.lsp.model.CompletionItem;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.Arrays;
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
 * Guards data/css.json catalog invariants and verifies exact cold-JSON vs.
 * warm v2_css.bin (v12) round-trip parity across metadata, docs, boosts,
 * and StreamingCompletionReader entries.
 */
public class CssCatalogAndBinaryCacheParityTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private File cacheDir;

    @Before
    public void setUp() throws Exception {
        StaticCompletionLoader.resetForTest();
        cacheDir = tempFolder.newFolder("css_bin_cache");
        StaticCompletionLoader.setCustomCacheDirForTest(cacheDir);
    }

    @After
    public void tearDown() {
        StaticAssetReader.setAssetOverride(StaticCompletionLoader.CSS_DATA_ASSET, null);
        StaticCompletionLoader.resetForTest();
    }

    @Test
    public void catalogSatisfiesSchemaAndContentInvariants() {
        CssSpecification spec = StaticCompletionLoader.getCssSpecification();
        assertNotNull(spec);
        assertEquals(888, spec.properties.length);

        Set<String> seenPropsExact = new HashSet<>();
        Set<String> seenPropsLower = new HashSet<>();
        for (StaticCompletionItem prop : spec.properties) {
            assertTrue("Duplicate exact property: " + prop.label, seenPropsExact.add(prop.label));
            String lower = prop.label.toLowerCase(Locale.ROOT);
            assertTrue("Duplicate case-insensitive property: " + prop.label, seenPropsLower.add(lower));

            CssSpecification.PropertyMetadata meta = spec.propertyMetadataMap.get(lower);
            assertNotNull("Missing PropertyMetadata for " + prop.label, meta);
            assertTrue("Empty or stub description (<30 chars) for " + prop.label + ": " + meta.description,
                    meta.description.trim().length() >= 30);
            assertTrue("Invalid mdnUrl for " + prop.label + ": " + meta.mdnUrl,
                    meta.mdnUrl.startsWith("https://"));

            Set<String> seenValues = new HashSet<>();
            for (String v : meta.values) {
                assertTrue("Duplicate value '" + v + "' in property " + prop.label, seenValues.add(v));
            }
        }

        // Deprecated flags on obsolete standard properties; zoom & -webkit-line-clamp kept unflagged
        for (String obs : Arrays.asList("clip", "word-wrap", "grid-gap", "page-break-before")) {
            CssSpecification.PropertyMetadata meta = spec.propertyMetadataMap.get(obs);
            assertNotNull("Missing obsolete property: " + obs, meta);
            assertTrue(obs + " must be marked deprecated", meta.deprecated);
        }
        assertFalse("zoom must not be deprecated", spec.propertyMetadataMap.get("zoom").deprecated);
        assertFalse("-webkit-line-clamp must not be deprecated",
                spec.propertyMetadataMap.get("-webkit-line-clamp").deprecated);

        // atRuleItems deduplicated 1:1 with atRules, zero generic stubs
        assertEquals(25, spec.atRules.length);
        assertEquals(25, spec.atRuleItems.size());
        Set<String> seenAtRules = new HashSet<>();
        for (CompletionItem ar : spec.atRuleItems) {
            assertTrue("Duplicate atRuleItem: " + ar.getLabel(), seenAtRules.add(ar.getLabel()));
            CssSpecification.AtRuleMetadata meta = spec.atRuleMetadataMap.get(ar.getLabel().toLowerCase(Locale.ROOT));
            assertNotNull("Missing AtRuleMetadata for " + ar.getLabel(), meta);
            assertFalse("Generic At-rule stub for " + ar.getLabel(),
                    meta.description.trim().isEmpty() || "At-rule".equals(meta.description.trim()));
        }

        // pseudos unique, matching pseudoClasses + pseudoElements, zero generic stubs
        assertEquals(206, spec.pseudoItems.size());
        assertEquals(spec.pseudoClasses.length + spec.pseudoElements.length, spec.pseudoItems.size());
        Set<String> seenPseudos = new HashSet<>();
        boolean sawDeprecatedMsPseudo = false;
        Map<String, String> pseudoInsertMap = new HashMap<>();
        for (CompletionItem p : spec.pseudoItems) {
            assertTrue("Duplicate pseudoItem: " + p.getLabel(), seenPseudos.add(p.getLabel()));
            pseudoInsertMap.put(p.getLabel(), p.getInsertText());
            CssSpecification.PseudoMetadata meta = spec.pseudoMetadataMap.get(p.getLabel().toLowerCase(Locale.ROOT));
            assertNotNull("Missing PseudoMetadata for " + p.getLabel(), meta);
            String trimmed = meta.description.trim();
            assertFalse("Generic pseudo stub for " + p.getLabel(),
                    trimmed.isEmpty() || "Pseudo-class".equals(trimmed) || "Pseudo-element".equals(trimmed));
            if (p.getLabel().startsWith(":-ms-") && meta.deprecated) {
                sawDeprecatedMsPseudo = true;
            }
        }
        assertTrue("Expected legacy :-ms-* pseudo to be flagged deprecated", sawDeprecatedMsPseudo);
        assertEquals("nth-child(${1:n})", pseudoInsertMap.get(":nth-child()"));
        assertEquals("has(${1:selector})", pseudoInsertMap.get(":has()"));
        assertEquals("is(${1:selector})", pseudoInsertMap.get(":is()"));
        assertEquals("where(${1:selector})", pseudoInsertMap.get(":where()"));
        assertEquals("not(${1:selector})", pseudoInsertMap.get(":not()"));

        // functionDocs covers 100% of colorFunctions + globalFunctions
        for (String fn : spec.colorFunctions) {
            String key = fn.split("\\(")[0].trim().toLowerCase(Locale.ROOT);
            assertNotNull("Missing functionDocs for color function: " + key, spec.functionMetadataMap.get(key));
        }
        for (String fn : spec.globalFunctions) {
            String key = fn.split("\\(")[0].trim().toLowerCase(Locale.ROOT);
            assertNotNull("Missing functionDocs for global function: " + key, spec.functionMetadataMap.get(key));
        }
        for (String modernFn : Arrays.asList("oklch", "color-mix", "light-dark", "sin", "cos",
                "anchor", "anchor-size", "scroll", "view", "linear", "cubic-bezier", "steps",
                "repeating-conic-gradient", "symbols")) {
            assertNotNull("Missing modern function doc: " + modernFn, spec.functionMetadataMap.get(modernFn));
        }

        // globalValues has all 5 CSS-wide keywords
        assertEquals(new HashSet<>(Arrays.asList("inherit", "initial", "unset", "revert", "revert-layer")),
                spec.globalValues.keySet());

        // systemColors has all 19 CSS Color 4 system colors; colors stays hex-only (150 entries)
        assertEquals(150, spec.colors.length);
        assertEquals(19, spec.systemColors.size());
        for (String sys : Arrays.asList("Canvas", "CanvasText", "AccentColor", "Field", "Highlight")) {
            assertTrue("Missing system color: " + sys, spec.systemColors.containsKey(sys));
        }

        // units includes modern viewport, container, font, and flex units
        for (String u : Arrays.asList("dvh", "svw", "lvh", "cqw", "cqi", "lh", "rlh", "cap", "ic", "fr")) {
            CssSpecification.UnitMetadata um = spec.unitMap.get(u);
            assertNotNull("Missing CSS unit: " + u, um);
            assertFalse("Empty unit category for " + u, um.category.trim().isEmpty());
            assertFalse("Empty unit description for " + u, um.description.trim().isEmpty());
        }

        // descriptors covers all 7 at-rules
        for (String rule : Arrays.asList("@property", "@font-face", "@view-transition",
                "@counter-style", "@page", "@font-palette-values", "@position-try")) {
            List<CssSpecification.DescriptorMetadata> list = spec.descriptorMap.get(rule);
            assertNotNull("Missing descriptors for " + rule, list);
            assertFalse("Empty descriptor list for " + rule, list.isEmpty());
        }

        // valueDocs covers core modern values
        for (String key : Arrays.asList("text-wrap.balance", "overflow.clip", "container-type.inline-size",
                "transition-behavior.allow-discrete", "display.flex", "position.sticky")) {
            String vd = spec.valueDocs.get(key);
            assertNotNull("Missing valueDocs entry: " + key, vd);
            assertFalse("Empty valueDocs entry: " + key, vd.trim().isEmpty());
        }
    }

    @Test
    public void binaryCacheRoundTripMatchesColdJsonLoadExactly() {
        // 1. Cold load from data/css.json and write v2_css.bin synchronously for deterministic verification
        CssSpecification cold = StaticCompletionLoader.getCssSpecification();
        assertNotNull(cold);
        File binFile = new File(cacheDir, "v2_css.bin");
        StaticCompletionLoader.saveCssSpecificationToBinaryCache(binFile, cold);
        assertTrue("v2_css.bin must exist after save", binFile.exists());

        // Capture representative snapshots from cold load
        Map<String, CssSpecification.PropertyMetadata> coldProps = new HashMap<>();
        for (String name : Arrays.asList("display", "text-wrap", "clip", "-webkit-line-clamp")) {
            coldProps.put(name, cold.propertyMetadataMap.get(name));
            assertNotNull(coldProps.get(name));
        }

        Map<String, CssSpecification.AtRuleMetadata> coldAtRules = new HashMap<>();
        for (String ar : Arrays.asList("@layer", "@container", "@property")) {
            coldAtRules.put(ar, cold.atRuleMetadataMap.get(ar));
            assertNotNull(coldAtRules.get(ar));
        }

        Map<String, String> coldAtRuleDocs = new HashMap<>();
        Map<String, Integer> coldAtRuleBoosts = new HashMap<>();
        for (CompletionItem ci : cold.atRuleItems) {
            coldAtRuleDocs.put(ci.getLabel(), ci.getDocumentation());
            coldAtRuleBoosts.put(ci.getLabel(), ci.getProximityBoost());
        }

        Map<String, String> coldPseudoDocs = new HashMap<>();
        Map<String, Integer> coldPseudoBoosts = new HashMap<>();
        Map<String, Boolean> coldPseudoDeprecated = new HashMap<>();
        for (String p : Arrays.asList(":has()", "::backdrop", ":-ms-input-placeholder")) {
            CssSpecification.PseudoMetadata meta = cold.pseudoMetadataMap.get(p);
            assertNotNull("Missing cold PseudoMetadata for " + p, meta);
            coldPseudoDeprecated.put(p, meta.deprecated);
            for (CompletionItem ci : cold.pseudoItems) {
                if (p.equals(ci.getLabel())) {
                    coldPseudoDocs.put(p, ci.getDocumentation());
                    coldPseudoBoosts.put(p, ci.getProximityBoost());
                }
            }
            assertFalse("Cold pseudo doc must not be empty for " + p,
                    coldPseudoDocs.get(p) == null || coldPseudoDocs.get(p).isEmpty());
        }

        Map<String, CssSpecification.FunctionMetadata> coldFns = new HashMap<>();
        for (String fn : Arrays.asList("oklch", "anchor", "cubic-bezier", "calc")) {
            coldFns.put(fn, cold.functionMetadataMap.get(fn));
            assertNotNull(coldFns.get(fn));
        }

        String coldStreamProp = StreamingCompletionReader.getLazyDocumentation("css_prop", "display");
        String coldStreamAtRule = StreamingCompletionReader.getLazyDocumentation("css_at_rule", "@layer");
        String coldStreamPseudo = StreamingCompletionReader.getLazyDocumentation("css_pseudo", ":has()");
        String coldStreamFn = StreamingCompletionReader.getLazyDocumentation("css_fn", "oklch");
        assertNotNull(coldStreamProp);
        assertNotNull(coldStreamAtRule);
        assertNotNull(coldStreamPseudo);
        assertNotNull(coldStreamFn);

        // 2. Wipe in-memory caches (customCacheDirForTest is cleared first, keeping cacheDir/v2_css.bin intact)
        StaticCompletionLoader.resetForTest();
        StaticCompletionLoader.setCustomCacheDirForTest(cacheDir);
        StaticAssetReader.setAssetOverride(StaticCompletionLoader.CSS_DATA_ASSET, "");

        CssSpecification warm = StaticCompletionLoader.getCssSpecification();
        assertNotNull("Warm cache load must succeed without JSON asset", warm);
        assertEquals(cold.properties.length, warm.properties.length);
        assertEquals(cold.atRuleItems.size(), warm.atRuleItems.size());
        assertEquals(cold.pseudoItems.size(), warm.pseudoItems.size());
        assertEquals(cold.colors.length, warm.colors.length);
        assertEquals(cold.systemColors.size(), warm.systemColors.size());
        assertEquals(cold.units.size(), warm.units.size());
        assertEquals(cold.valueDocs.size(), warm.valueDocs.size());

        // Properties parity
        for (Map.Entry<String, CssSpecification.PropertyMetadata> e : coldProps.entrySet()) {
            CssSpecification.PropertyMetadata c = e.getValue();
            CssSpecification.PropertyMetadata w = warm.propertyMetadataMap.get(e.getKey());
            assertNotNull("Warm missing property: " + e.getKey(), w);
            assertEquals(c.description, w.description);
            assertEquals(c.syntax, w.syntax);
            assertEquals(c.mdnUrl, w.mdnUrl);
            assertEquals(c.deprecated, w.deprecated);
            assertEquals(c.acceptsColor, w.acceptsColor);
            assertArrayEquals(c.values, w.values);
        }

        // At-rule metadata + CompletionItem docs/boosts parity
        for (Map.Entry<String, CssSpecification.AtRuleMetadata> e : coldAtRules.entrySet()) {
            CssSpecification.AtRuleMetadata c = e.getValue();
            CssSpecification.AtRuleMetadata w = warm.atRuleMetadataMap.get(e.getKey());
            assertNotNull(w);
            assertEquals(c.description, w.description);
            assertEquals(c.mdnUrl, w.mdnUrl);
            assertEquals(c.deprecated, w.deprecated);
        }
        for (CompletionItem ci : warm.atRuleItems) {
            assertEquals("atRule doc mismatch for " + ci.getLabel(),
                    coldAtRuleDocs.get(ci.getLabel()), ci.getDocumentation());
            assertEquals("atRule boost mismatch for " + ci.getLabel(),
                    coldAtRuleBoosts.get(ci.getLabel()).intValue(), ci.getProximityBoost());
        }

        // Pseudo metadata + CompletionItem docs/boosts parity (guards against v2_css.bin doc-loss regression)
        for (String p : Arrays.asList(":has()", "::backdrop", ":-ms-input-placeholder")) {
            CssSpecification.PseudoMetadata w = warm.pseudoMetadataMap.get(p);
            assertNotNull(w);
            assertEquals(coldPseudoDeprecated.get(p), Boolean.valueOf(w.deprecated));
            for (CompletionItem ci : warm.pseudoItems) {
                if (p.equals(ci.getLabel())) {
                    assertEquals("Warm pseudo doc lost for " + p, coldPseudoDocs.get(p), ci.getDocumentation());
                    assertEquals("Warm pseudo boost mismatch for " + p,
                            coldPseudoBoosts.get(p).intValue(), ci.getProximityBoost());
                }
            }
        }

        // Functions parity
        for (Map.Entry<String, CssSpecification.FunctionMetadata> e : coldFns.entrySet()) {
            CssSpecification.FunctionMetadata c = e.getValue();
            CssSpecification.FunctionMetadata w = warm.functionMetadataMap.get(e.getKey());
            assertNotNull(w);
            assertEquals(c.signature, w.signature);
            assertEquals(c.description, w.description);
            assertEquals(c.mdnUrl, w.mdnUrl);
        }

        // Global values, system colors, units, descriptors, valueDocs parity
        assertEquals(cold.globalValues.get("revert-layer"), warm.globalValues.get("revert-layer"));
        assertEquals(cold.systemColors.get("CanvasText"), warm.systemColors.get("CanvasText"));
        assertEquals(cold.systemColors.get("AccentColor"), warm.systemColors.get("AccentColor"));
        for (String u : Arrays.asList("dvh", "cqi", "rlh")) {
            assertEquals(cold.unitMap.get(u).category, warm.unitMap.get(u).category);
            assertEquals(cold.unitMap.get(u).description, warm.unitMap.get(u).description);
        }
        assertEquals(cold.descriptorMap.get("@property").size(), warm.descriptorMap.get("@property").size());
        assertEquals(cold.descriptorMap.get("@font-face").size(), warm.descriptorMap.get("@font-face").size());
        assertEquals(cold.descriptorMap.get("@view-transition").size(), warm.descriptorMap.get("@view-transition").size());
        assertEquals(cold.valueDocs.get("text-wrap.balance"), warm.valueDocs.get("text-wrap.balance"));
        assertEquals(cold.valueDocs.get("overflow.clip"), warm.valueDocs.get("overflow.clip"));

        // StreamingCompletionReader entries restored on warm reload
        assertEquals(coldStreamProp, StreamingCompletionReader.getLazyDocumentation("css_prop", "display"));
        assertEquals(coldStreamAtRule, StreamingCompletionReader.getLazyDocumentation("css_at_rule", "@layer"));
        assertEquals(coldStreamPseudo, StreamingCompletionReader.getLazyDocumentation("css_pseudo", ":has()"));
        assertEquals(coldStreamFn, StreamingCompletionReader.getLazyDocumentation("css_fn", "oklch"));
    }
}
