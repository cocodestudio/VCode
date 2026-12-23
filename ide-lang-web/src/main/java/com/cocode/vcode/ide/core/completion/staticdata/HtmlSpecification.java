package com.cocode.vcode.ide.core.completion.staticdata;

import com.cocode.vcode.ide.core.lsp.model.CompletionItem;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Immutable in-memory specification model for HTML elements, attributes, events, values, and entities.
 * Loaded once from assets/data/html.json or its versioned binary disk cache (v2_html.bin).
 */
public final class HtmlSpecification {

    /**
     * Parsed metadata for a single HTML/SVG element from data/html.json.
     */
    public static final class TagMetadata {
        public final String name;
        public final boolean isVoid;
        public final String description;
        public final String mdnUrl;
        public final boolean deprecated;
        public final boolean experimental;
        public final String[] attributes;
        public final String snippet;

        public TagMetadata(String name,
                           boolean isVoid,
                           String description,
                           String mdnUrl,
                           boolean deprecated,
                           boolean experimental,
                           String[] attributes,
                           String snippet) {
            this.name = name != null ? name : "";
            this.isVoid = isVoid;
            this.description = description != null ? description : "";
            this.mdnUrl = mdnUrl != null ? mdnUrl : "";
            this.deprecated = deprecated;
            this.experimental = experimental;
            this.attributes = attributes != null ? attributes : new String[0];
            this.snippet = snippet != null ? snippet : "";
        }
    }

    /**
     * Parsed metadata for a global, ARIA, or event attribute entry from data/html.json.
     */
    public static final class AttrMetadata {
        public final String name;
        public final String description;
        public final String insertText;
        public final boolean deprecated;
        public final boolean isAria;

        public AttrMetadata(String name,
                            String description,
                            String insertText,
                            boolean deprecated,
                            boolean isAria) {
            this.name = name != null ? name : "";
            this.description = description != null ? description : "";
            this.insertText = insertText != null ? insertText : "";
            this.deprecated = deprecated;
            this.isAria = isAria;
        }
    }

    public final StaticCompletionItem[] tags;
    public final String[] globalAttributes;
    public final String[] globalAttributePrefixes;
    public final List<CompletionItem> globalAttributeItems;
    public final List<CompletionItem> eventAttributeItems;
    public final List<CompletionItem> doctypeItems;
    public final List<CompletionItem> entityItems;
    public final Map<String, String[]> attributeValues;
    public final List<StreamingCompletionReader.HtmlAttributeEntry> attributes;

    // Extended unified catalog metadata populated from data/html.json and v2_html.bin (v11+)
    public final Set<String> booleanAttributes;
    public final Map<String, String> valueDocs;
    public final Map<String, TagMetadata> tagMetadataMap;
    public final Map<String, AttrMetadata> globalAttrMetaMap;
    public final Map<String, AttrMetadata> eventAttrMetaMap;
    public final Map<String, StreamingCompletionReader.HtmlAttributeEntry> attributeDocMap;

    public HtmlSpecification(StaticCompletionItem[] tags,
                             String[] globalAttributes,
                             String[] globalAttributePrefixes,
                             List<CompletionItem> globalAttributeItems,
                             List<CompletionItem> eventAttributeItems,
                             List<CompletionItem> doctypeItems,
                             List<CompletionItem> entityItems,
                             Map<String, String[]> attributeValues,
                             List<StreamingCompletionReader.HtmlAttributeEntry> attributes) {
        this(tags, globalAttributes, globalAttributePrefixes, globalAttributeItems,
                eventAttributeItems, doctypeItems, entityItems, attributeValues, attributes,
                Collections.emptySet(), Collections.emptyMap(), Collections.emptyMap(),
                Collections.emptyMap(), Collections.emptyMap());
    }

    public HtmlSpecification(StaticCompletionItem[] tags,
                             String[] globalAttributes,
                             String[] globalAttributePrefixes,
                             List<CompletionItem> globalAttributeItems,
                             List<CompletionItem> eventAttributeItems,
                             List<CompletionItem> doctypeItems,
                             List<CompletionItem> entityItems,
                             Map<String, String[]> attributeValues,
                             List<StreamingCompletionReader.HtmlAttributeEntry> attributes,
                             Set<String> booleanAttributes,
                             Map<String, String> valueDocs,
                             Map<String, TagMetadata> tagMetadataMap,
                             Map<String, AttrMetadata> globalAttrMetaMap,
                             Map<String, AttrMetadata> eventAttrMetaMap) {
        this.tags = tags != null ? tags : new StaticCompletionItem[0];
        this.globalAttributes = globalAttributes != null ? globalAttributes : new String[0];
        this.globalAttributePrefixes = globalAttributePrefixes != null ? globalAttributePrefixes : new String[0];
        this.globalAttributeItems = globalAttributeItems != null ? Collections.unmodifiableList(globalAttributeItems) : Collections.emptyList();
        this.eventAttributeItems = eventAttributeItems != null ? Collections.unmodifiableList(eventAttributeItems) : Collections.emptyList();
        this.doctypeItems = doctypeItems != null ? Collections.unmodifiableList(doctypeItems) : Collections.emptyList();
        this.entityItems = entityItems != null ? Collections.unmodifiableList(entityItems) : Collections.emptyList();
        this.attributeValues = attributeValues != null ? Collections.unmodifiableMap(attributeValues) : Collections.emptyMap();
        this.attributes = attributes != null ? Collections.unmodifiableList(attributes) : Collections.emptyList();

        Set<String> bools = new LinkedHashSet<>();
        if (booleanAttributes != null) {
            for (String b : booleanAttributes) {
                if (b != null && !b.isEmpty()) {
                    bools.add(b.toLowerCase(Locale.ROOT));
                }
            }
        }
        this.booleanAttributes = Collections.unmodifiableSet(bools);
        this.valueDocs = valueDocs != null ? Collections.unmodifiableMap(new LinkedHashMap<>(valueDocs)) : Collections.emptyMap();
        this.tagMetadataMap = tagMetadataMap != null ? Collections.unmodifiableMap(new LinkedHashMap<>(tagMetadataMap)) : Collections.emptyMap();
        this.globalAttrMetaMap = globalAttrMetaMap != null ? Collections.unmodifiableMap(new LinkedHashMap<>(globalAttrMetaMap)) : Collections.emptyMap();
        this.eventAttrMetaMap = eventAttrMetaMap != null ? Collections.unmodifiableMap(new LinkedHashMap<>(eventAttrMetaMap)) : Collections.emptyMap();

        Map<String, StreamingCompletionReader.HtmlAttributeEntry> docMap = new LinkedHashMap<>();
        if (attributes != null) {
            for (StreamingCompletionReader.HtmlAttributeEntry entry : attributes) {
                if (entry != null && entry.attribute != null && !entry.attribute.isEmpty()) {
                    docMap.put(entry.attribute.toLowerCase(Locale.ROOT), entry);
                }
            }
        }
        this.attributeDocMap = Collections.unmodifiableMap(docMap);
    }

    public boolean isBooleanAttribute(String attrName) {
        return attrName != null && booleanAttributes.contains(attrName.toLowerCase(Locale.ROOT));
    }

    public boolean isDeprecatedTag(String tagName) {
        if (tagName == null) return false;
        TagMetadata meta = tagMetadataMap.get(tagName.toLowerCase(Locale.ROOT));
        return meta != null && meta.deprecated;
    }

    public boolean isDeprecatedAttribute(String attrName) {
        if (attrName == null) return false;
        String lower = attrName.toLowerCase(Locale.ROOT);
        AttrMetadata gm = globalAttrMetaMap.get(lower);
        if (gm != null && gm.deprecated) return true;
        AttrMetadata em = eventAttrMetaMap.get(lower);
        return em != null && em.deprecated;
    }
}
