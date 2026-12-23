package com.cocode.vcode.ide.core.language.html;

import com.cocode.vcode.ide.core.completion.staticdata.HtmlSpecification;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;


import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Static definitions of HTML tags, attributes, event handlers, and entities.
 * Delegates to unified {@link HtmlSpecification} loaded via {@link StaticCompletionLoader}.
 */
public class HtmlDefinitions {
    public static final List<CompletionItem> GLOBAL_ATTRS = new CopyOnWriteArrayList<>();
    public static final List<CompletionItem> EVENT_ATTRS = new CopyOnWriteArrayList<>();
    public static final List<CompletionItem> DOCTYPE_ITEMS = new CopyOnWriteArrayList<>();
    public static final List<CompletionItem> ENTITY_ITEMS = new CopyOnWriteArrayList<>();
    public static final Map<String, String[]> ATTR_VALUES = new ConcurrentHashMap<>();
    private static final Object LOCK = new Object();
    private static volatile boolean initialized = false;

    public static void ensureLoaded() {
        if (!initialized) {
            synchronized (LOCK) {
                if (!initialized) {
                    loadHtmlDefinitions();
                    initialized = true;
                }
            }
        }
    }

    public static void resetForTest() {
        synchronized (LOCK) {
            initialized = false;
            GLOBAL_ATTRS.clear();
            EVENT_ATTRS.clear();
            DOCTYPE_ITEMS.clear();
            ENTITY_ITEMS.clear();
            ATTR_VALUES.clear();
        }
    }

    public static List<CompletionItem> getGlobalAttrs() {
        ensureLoaded();
        return GLOBAL_ATTRS;
    }

    public static List<CompletionItem> getEventAttrs() {
        ensureLoaded();
        return EVENT_ATTRS;
    }

    public static List<CompletionItem> getDoctypeItems() {
        ensureLoaded();
        return DOCTYPE_ITEMS;
    }

    public static List<CompletionItem> getEntityItems() {
        ensureLoaded();
        return ENTITY_ITEMS;
    }

    public static String[] getAttributeValues(String attrName) {
        return getAttributeValues(null, attrName);
    }

    public static String[] getAttributeValues(String tagName, String attrName) {
        ensureLoaded();
        if (attrName == null) return null;
        String lowerAttr = attrName.toLowerCase(java.util.Locale.ROOT);
        if (tagName != null && !tagName.isEmpty()) {
            String[] scoped = ATTR_VALUES.get(tagName.toLowerCase(java.util.Locale.ROOT) + "." + lowerAttr);
            if (scoped != null) {
                return scoped;
            }
        }
        return ATTR_VALUES.get(lowerAttr);
    }

    public static String getValueDocumentation(String tagName, String attrName, String value) {
        ensureLoaded();
        return HtmlDocumentationProvider.getAttributeValueDoc(tagName, attrName, value);
    }

    public static boolean isBooleanAttribute(String attrName) {
        ensureLoaded();
        HtmlSpecification spec = StaticCompletionLoader.getHtmlSpecification();
        return spec != null && spec.isBooleanAttribute(attrName);
    }

    public static void loadHtmlDefinitions() {
        synchronized (LOCK) {
            GLOBAL_ATTRS.clear();
            EVENT_ATTRS.clear();
            DOCTYPE_ITEMS.clear();
            ENTITY_ITEMS.clear();
            ATTR_VALUES.clear();

            HtmlSpecification spec = StaticCompletionLoader.getHtmlSpecification();
            if (spec != null) {
                GLOBAL_ATTRS.addAll(spec.globalAttributeItems);
                GLOBAL_ATTRS.addAll(spec.eventAttributeItems);
                EVENT_ATTRS.addAll(spec.eventAttributeItems);
                DOCTYPE_ITEMS.addAll(spec.doctypeItems);
                ENTITY_ITEMS.addAll(spec.entityItems);
                ATTR_VALUES.putAll(spec.attributeValues);
            }
            initialized = true;
        }
    }
}
