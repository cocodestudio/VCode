package com.cocode.vcode.ide.core.language.css;

import com.cocode.vcode.ide.core.completion.staticdata.CssSpecification;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;

import java.util.ArrayList;
import java.util.List;

/**
 * Static definitions of CSS properties, at-rules, pseudo-classes, pseudo-elements, and units.
 * Delegates to unified {@link CssSpecification} loaded via {@link StaticCompletionLoader}.
 */
public class CssDefinitions {
    public static final List<CompletionItem> PSEUDO_ITEMS = new ArrayList<>();
    public static final List<CompletionItem> AT_RULE_ITEMS = new ArrayList<>();
    public static final List<String> MEDIA_KEYWORDS = new ArrayList<>();
    public static final List<MediaFeatureEntry> MEDIA_FEATURES = new ArrayList<>();

    static {
        loadCssDefinitions();
    }

    public static synchronized void loadCssDefinitions() {
        PSEUDO_ITEMS.clear();
        AT_RULE_ITEMS.clear();
        MEDIA_KEYWORDS.clear();
        MEDIA_FEATURES.clear();

        CssSpecification spec = StaticCompletionLoader.getCssSpecification();
        if (spec != null) {
            PSEUDO_ITEMS.addAll(spec.pseudoItems);
            AT_RULE_ITEMS.addAll(spec.atRuleItems);
            MEDIA_KEYWORDS.addAll(spec.mediaKeywords);
            MEDIA_FEATURES.addAll(spec.mediaFeatures);
        }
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
