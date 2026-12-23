package com.cocode.vcode.ide.core.completion.staticdata;

import com.cocode.vcode.ide.core.language.css.CssDefinitions;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Immutable in-memory specification model for CSS properties, values, at-rules,
 * pseudos, functions, colors, system colors, units, descriptors, and media features.
 * Loaded once from assets/data/css.json or the v2_css.bin disk cache.
 */
public final class CssSpecification {

    public static final class PropertyMetadata {
        public final String name;
        public final String description;
        public final String syntax;
        public final String mdnUrl;
        public final String[] values;
        public final boolean acceptsColor;
        public final boolean deprecated;

        public PropertyMetadata(String name,
                                String description,
                                String syntax,
                                String mdnUrl,
                                String[] values,
                                boolean acceptsColor,
                                boolean deprecated) {
            this.name = name != null ? name : "";
            this.description = description != null ? description : "";
            this.syntax = syntax != null ? syntax : "";
            this.mdnUrl = mdnUrl != null ? mdnUrl : "";
            this.values = values != null ? values : new String[0];
            this.acceptsColor = acceptsColor;
            this.deprecated = deprecated;
        }
    }

    public static final class AtRuleMetadata {
        public final String name;
        public final String description;
        public final String mdnUrl;
        public final boolean deprecated;

        public AtRuleMetadata(String name, String description, String mdnUrl, boolean deprecated) {
            this.name = name != null ? name : "";
            this.description = description != null ? description : "";
            this.mdnUrl = mdnUrl != null ? mdnUrl : "";
            this.deprecated = deprecated;
        }
    }

    public static final class PseudoMetadata {
        public final String name;
        public final String description;
        public final String mdnUrl;
        public final boolean isElement;
        public final boolean deprecated;

        public PseudoMetadata(String name,
                              String description,
                              String mdnUrl,
                              boolean isElement,
                              boolean deprecated) {
            this.name = name != null ? name : "";
            this.description = description != null ? description : "";
            this.mdnUrl = mdnUrl != null ? mdnUrl : "";
            this.isElement = isElement;
            this.deprecated = deprecated;
        }
    }

    public static final class FunctionMetadata {
        public final String name;
        public final String signature;
        public final String description;
        public final String mdnUrl;

        public FunctionMetadata(String name, String signature, String description, String mdnUrl) {
            this.name = name != null ? name : "";
            this.signature = signature != null ? signature : "";
            this.description = description != null ? description : "";
            this.mdnUrl = mdnUrl != null ? mdnUrl : "";
        }
    }

    public static final class UnitMetadata {
        public final String name;
        public final String category;
        public final String description;

        public UnitMetadata(String name, String category, String description) {
            this.name = name != null ? name : "";
            this.category = category != null ? category : "";
            this.description = description != null ? description : "";
        }
    }

    public static final class DescriptorMetadata {
        public final String name;
        public final String description;
        public final String[] values;

        public DescriptorMetadata(String name, String description, String[] values) {
            this.name = name != null ? name : "";
            this.description = description != null ? description : "";
            this.values = values != null ? values : new String[0];
        }
    }

    public final StaticCompletionItem[] properties;
    public final Map<String, StaticCompletionItem> propertyMap;
    public final Map<String, PropertyMetadata> propertyMetadataMap;
    public final String[] atRules;
    public final Map<String, AtRuleMetadata> atRuleMetadataMap;
    public final String[] pseudoClasses;
    public final String[] pseudoElements;
    public final Map<String, PseudoMetadata> pseudoMetadataMap;
    public final List<CompletionItem> pseudoItems;
    public final List<CompletionItem> atRuleItems;
    public final String[] colors;
    public final Map<String, String> colorHexMap;
    public final Map<String, String> systemColors;
    public final Map<String, String> systemColorLowerMap;
    public final String[] colorFunctions;
    public final String[] globalFunctions;
    public final Map<String, FunctionMetadata> functionMetadataMap;
    public final Map<String, String> globalValues;
    public final List<UnitMetadata> units;
    public final Map<String, UnitMetadata> unitMap;
    public final Map<String, List<DescriptorMetadata>> descriptorMap;
    public final Map<String, String> valueDocs;
    public final List<String> mediaKeywords;
    public final List<CssDefinitions.MediaFeatureEntry> mediaFeatures;

    /** Backward-compatible constructor for callers/tests omitting the extended metadata maps. */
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
        this(properties, propertyMap, Collections.emptyMap(),
                atRules, Collections.emptyMap(),
                pseudoClasses, pseudoElements, Collections.emptyMap(),
                pseudoItems, atRuleItems,
                colors, colorHexMap,
                Collections.emptyMap(), Collections.emptyMap(),
                colorFunctions, globalFunctions, Collections.emptyMap(),
                Collections.emptyMap(),
                Collections.emptyList(), Collections.emptyMap(),
                Collections.emptyMap(), Collections.emptyMap(),
                mediaKeywords, mediaFeatures);
    }

    public CssSpecification(StaticCompletionItem[] properties,
                            Map<String, StaticCompletionItem> propertyMap,
                            Map<String, PropertyMetadata> propertyMetadataMap,
                            String[] atRules,
                            Map<String, AtRuleMetadata> atRuleMetadataMap,
                            String[] pseudoClasses,
                            String[] pseudoElements,
                            Map<String, PseudoMetadata> pseudoMetadataMap,
                            List<CompletionItem> pseudoItems,
                            List<CompletionItem> atRuleItems,
                            String[] colors,
                            Map<String, String> colorHexMap,
                            Map<String, String> systemColors,
                            Map<String, String> systemColorLowerMap,
                            String[] colorFunctions,
                            String[] globalFunctions,
                            Map<String, FunctionMetadata> functionMetadataMap,
                            Map<String, String> globalValues,
                            List<UnitMetadata> units,
                            Map<String, UnitMetadata> unitMap,
                            Map<String, List<DescriptorMetadata>> descriptorMap,
                            Map<String, String> valueDocs,
                            List<String> mediaKeywords,
                            List<CssDefinitions.MediaFeatureEntry> mediaFeatures) {
        this.properties = properties != null ? properties : new StaticCompletionItem[0];
        this.propertyMap = propertyMap != null ? Collections.unmodifiableMap(propertyMap) : Collections.emptyMap();
        this.propertyMetadataMap = propertyMetadataMap != null ? Collections.unmodifiableMap(propertyMetadataMap) : Collections.emptyMap();
        this.atRules = atRules != null ? atRules : new String[0];
        this.atRuleMetadataMap = atRuleMetadataMap != null ? Collections.unmodifiableMap(atRuleMetadataMap) : Collections.emptyMap();
        this.pseudoClasses = pseudoClasses != null ? pseudoClasses : new String[0];
        this.pseudoElements = pseudoElements != null ? pseudoElements : new String[0];
        this.pseudoMetadataMap = pseudoMetadataMap != null ? Collections.unmodifiableMap(pseudoMetadataMap) : Collections.emptyMap();
        this.pseudoItems = pseudoItems != null ? Collections.unmodifiableList(pseudoItems) : Collections.emptyList();
        this.atRuleItems = atRuleItems != null ? Collections.unmodifiableList(atRuleItems) : Collections.emptyList();
        this.colors = colors != null ? colors : new String[0];
        this.colorHexMap = colorHexMap != null ? Collections.unmodifiableMap(colorHexMap) : Collections.emptyMap();
        this.systemColors = systemColors != null ? Collections.unmodifiableMap(systemColors) : Collections.emptyMap();
        this.systemColorLowerMap = systemColorLowerMap != null ? Collections.unmodifiableMap(systemColorLowerMap) : Collections.emptyMap();
        this.colorFunctions = colorFunctions != null ? colorFunctions : new String[0];
        this.globalFunctions = globalFunctions != null ? globalFunctions : new String[0];
        this.functionMetadataMap = functionMetadataMap != null ? Collections.unmodifiableMap(functionMetadataMap) : Collections.emptyMap();
        this.globalValues = globalValues != null ? Collections.unmodifiableMap(globalValues) : Collections.emptyMap();
        this.units = units != null ? Collections.unmodifiableList(units) : Collections.emptyList();
        this.unitMap = unitMap != null ? Collections.unmodifiableMap(unitMap) : Collections.emptyMap();
        this.descriptorMap = descriptorMap != null ? Collections.unmodifiableMap(descriptorMap) : Collections.emptyMap();
        this.valueDocs = valueDocs != null ? Collections.unmodifiableMap(valueDocs) : Collections.emptyMap();
        this.mediaKeywords = mediaKeywords != null ? Collections.unmodifiableList(mediaKeywords) : Collections.emptyList();
        this.mediaFeatures = mediaFeatures != null ? Collections.unmodifiableList(mediaFeatures) : Collections.emptyList();
    }
}
