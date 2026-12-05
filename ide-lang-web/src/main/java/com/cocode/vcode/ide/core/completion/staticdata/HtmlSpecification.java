package com.cocode.vcode.ide.core.completion.staticdata;

import com.cocode.vcode.ide.core.lsp.model.CompletionItem;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Immutable in-memory specification model for HTML elements, attributes, and entities.
 * Loaded once from assets/data/html.json or binary disk cache.
 */
public final class HtmlSpecification {

    public final StaticCompletionItem[] tags;
    public final String[] globalAttributes;
    public final String[] globalAttributePrefixes;
    public final List<CompletionItem> globalAttributeItems;
    public final List<CompletionItem> eventAttributeItems;
    public final List<CompletionItem> doctypeItems;
    public final List<CompletionItem> entityItems;
    public final Map<String, String[]> attributeValues;
    public final List<StreamingCompletionReader.HtmlAttributeEntry> attributes;

    public HtmlSpecification(StaticCompletionItem[] tags,
                             String[] globalAttributes,
                             String[] globalAttributePrefixes,
                             List<CompletionItem> globalAttributeItems,
                             List<CompletionItem> eventAttributeItems,
                             List<CompletionItem> doctypeItems,
                             List<CompletionItem> entityItems,
                             Map<String, String[]> attributeValues,
                             List<StreamingCompletionReader.HtmlAttributeEntry> attributes) {
        this.tags = tags != null ? tags : new StaticCompletionItem[0];
        this.globalAttributes = globalAttributes != null ? globalAttributes : new String[0];
        this.globalAttributePrefixes = globalAttributePrefixes != null ? globalAttributePrefixes : new String[0];
        this.globalAttributeItems = globalAttributeItems != null ? Collections.unmodifiableList(globalAttributeItems) : Collections.emptyList();
        this.eventAttributeItems = eventAttributeItems != null ? Collections.unmodifiableList(eventAttributeItems) : Collections.emptyList();
        this.doctypeItems = doctypeItems != null ? Collections.unmodifiableList(doctypeItems) : Collections.emptyList();
        this.entityItems = entityItems != null ? Collections.unmodifiableList(entityItems) : Collections.emptyList();
        this.attributeValues = attributeValues != null ? Collections.unmodifiableMap(attributeValues) : Collections.emptyMap();
        this.attributes = attributes != null ? Collections.unmodifiableList(attributes) : Collections.emptyList();
    }
}

