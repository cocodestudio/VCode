package com.cocode.vcode.ide.core.language.css;

import com.cocode.vcode.ide.core.completion.staticdata.CssSpecification;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Static definitions of CSS at-rules, pseudo-selectors, media features, units,
 * system colors, global keywords, and at-rule descriptors.
 * Delegates directly to {@link CssSpecification} loaded via {@link StaticCompletionLoader}.
 */
public class CssDefinitions {
    public static final List<CompletionItem> PSEUDO_ITEMS = new CopyOnWriteArrayList<>();
    public static final List<CompletionItem> AT_RULE_ITEMS = new CopyOnWriteArrayList<>();
    public static final List<String> MEDIA_KEYWORDS = new CopyOnWriteArrayList<>();
    public static final List<MediaFeatureEntry> MEDIA_FEATURES = new CopyOnWriteArrayList<>();
    private static volatile CssSpecification lastLoadedSpec;

    static {
        loadCssDefinitions();
    }

    public static synchronized void loadCssDefinitions() {
        CssSpecification spec = StaticCompletionLoader.getCssSpecification();
        if (spec != null && spec == lastLoadedSpec && !PSEUDO_ITEMS.isEmpty()) {
            return;
        }
        PSEUDO_ITEMS.clear();
        AT_RULE_ITEMS.clear();
        MEDIA_KEYWORDS.clear();
        MEDIA_FEATURES.clear();

        if (spec != null) {
            PSEUDO_ITEMS.addAll(spec.pseudoItems);
            AT_RULE_ITEMS.addAll(spec.atRuleItems);
            MEDIA_KEYWORDS.addAll(spec.mediaKeywords);
            MEDIA_FEATURES.addAll(spec.mediaFeatures);
            lastLoadedSpec = spec;
        } else {
            lastLoadedSpec = null;
        }
    }

    public static Map<String, String> getGlobalValues() {
        CssSpecification spec = StaticCompletionLoader.getCssSpecification();
        return spec != null ? spec.globalValues : Collections.emptyMap();
    }

    public static Map<String, String> getSystemColors() {
        CssSpecification spec = StaticCompletionLoader.getCssSpecification();
        return spec != null ? spec.systemColors : Collections.emptyMap();
    }

    public static List<CssSpecification.UnitMetadata> getUnits() {
        CssSpecification spec = StaticCompletionLoader.getCssSpecification();
        return spec != null ? spec.units : Collections.emptyList();
    }

    public static List<CssSpecification.DescriptorMetadata> getDescriptors(String atRuleName) {
        if (atRuleName == null || atRuleName.isEmpty()) return Collections.emptyList();
        String key = atRuleName.trim().toLowerCase(Locale.ROOT);
        if (!key.startsWith("@")) key = "@" + key;
        CssSpecification spec = StaticCompletionLoader.getCssSpecification();
        if (spec == null) return Collections.emptyList();
        List<CssSpecification.DescriptorMetadata> list = spec.descriptorMap.get(key);
        return list != null ? list : Collections.emptyList();
    }

    public static String getValueDocumentation(String propName, String value) {
        return CssDocumentationProvider.getValueMarkdown(propName, value);
    }

    public static String getFunctionDocumentation(String fnName) {
        return CssDocumentationProvider.getFunctionMarkdown(fnName);
    }

    public static class MediaFeatureEntry {
        public final String label;
        public final String insertText;

        public MediaFeatureEntry(String label, String insertText) {
            this.label = label;
            this.insertText = insertText;
        }
    }
}
