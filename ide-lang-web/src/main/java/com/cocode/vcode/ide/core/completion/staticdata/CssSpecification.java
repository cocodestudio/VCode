package com.cocode.vcode.ide.core.completion.staticdata;

import com.cocode.vcode.ide.core.language.css.CssDefinitions;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Immutable in-memory specification model for CSS properties, values, at-rules, and colors.
 * Loaded once from assets/data/css.json or binary disk cache.
 */
public final class CssSpecification {

    public final StaticCompletionItem[] properties;
    public final Map<String, StaticCompletionItem> propertyMap;
    public final String[] atRules;
    public final String[] pseudoClasses;
    public final String[] pseudoElements;
    public final List<CompletionItem> pseudoItems;
    public final List<CompletionItem> atRuleItems;
    public final String[] colors;
    public final Map<String, String> colorHexMap;
    public final String[] colorFunctions;
    public final String[] globalFunctions;
    public final List<String> mediaKeywords;
    public final List<CssDefinitions.MediaFeatureEntry> mediaFeatures;

    public CssSpecification(StaticCompletionItem[] properties,
                            Map<String, StaticCompletionItem> propertyMap,
                            String[] atRules,
                            String[] pseudoClasses,
                            String[] pseudoElements,
                            List<CompletionItem> pseudoItems,
                            List<CompletionItem> atRuleItems,
                            String[] colors,
                            Map<String, String> colorHexMap,
                            String[] colorFunctions,
                            String[] globalFunctions,
                            List<String> mediaKeywords,
                            List<CssDefinitions.MediaFeatureEntry> mediaFeatures) {
        this.properties = properties != null ? properties : new StaticCompletionItem[0];
        this.propertyMap = propertyMap != null ? Collections.unmodifiableMap(propertyMap) : Collections.emptyMap();
        this.atRules = atRules != null ? atRules : new String[0];
        this.pseudoClasses = pseudoClasses != null ? pseudoClasses : new String[0];
        this.pseudoElements = pseudoElements != null ? pseudoElements : new String[0];
        this.pseudoItems = pseudoItems != null ? Collections.unmodifiableList(pseudoItems) : Collections.emptyList();
        this.atRuleItems = atRuleItems != null ? Collections.unmodifiableList(atRuleItems) : Collections.emptyList();
        this.colors = colors != null ? colors : new String[0];
        this.colorHexMap = colorHexMap != null ? Collections.unmodifiableMap(colorHexMap) : Collections.emptyMap();
        this.colorFunctions = colorFunctions != null ? colorFunctions : new String[0];
        this.globalFunctions = globalFunctions != null ? globalFunctions : new String[0];
        this.mediaKeywords = mediaKeywords != null ? Collections.unmodifiableList(mediaKeywords) : Collections.emptyList();
        this.mediaFeatures = mediaFeatures != null ? Collections.unmodifiableList(mediaFeatures) : Collections.emptyList();
    }
}

