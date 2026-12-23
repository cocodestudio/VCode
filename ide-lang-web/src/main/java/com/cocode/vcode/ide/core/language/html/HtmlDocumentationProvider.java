package com.cocode.vcode.ide.core.language.html;

import com.cocode.vcode.ide.core.completion.staticdata.HtmlSpecification;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.completion.staticdata.StreamingCompletionReader;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;

import java.util.Locale;

/**
 * Stateless Markdown documentation formatter for HTML elements, attributes,
 * event handlers, attribute values, and entities backed by {@link HtmlSpecification}.
 */
public final class HtmlDocumentationProvider {

    private HtmlDocumentationProvider() {
    }

    /**
     * Returns Markdown documentation for an HTML or SVG element by tag name.
     */
    public static String getElementMarkdown(String tagName) {
        if (tagName == null || tagName.isEmpty()) return null;
        String lower = tagName.toLowerCase(Locale.ROOT);
        HtmlSpecification spec = StaticCompletionLoader.getHtmlSpecification();
        if (spec != null) {
            HtmlSpecification.TagMetadata meta = spec.tagMetadataMap.get(lower);
            if (meta != null) {
                return formatElementMarkdown(meta);
            }
        }
        return "### `<" + lower + ">`\n\nHTML Element";
    }

    /**
     * Formats Markdown documentation directly from a parsed {@link HtmlSpecification.TagMetadata}.
     */
    public static String formatElementMarkdown(HtmlSpecification.TagMetadata meta) {
        if (meta == null || meta.name.isEmpty()) return null;
        StringBuilder sb = new StringBuilder();
        sb.append("### `<").append(meta.name).append(">`");
        if (meta.isVoid) {
            sb.append(" *(void element)*");
        }
        sb.append("\n\n");
        if (meta.deprecated) {
            sb.append("@deprecated This element is obsolete and should not be used in modern HTML.\n\n");
        } else if (meta.experimental) {
            sb.append("**Experimental:** Availability and specification details may change.\n\n");
        }
        if (!meta.description.isEmpty()) {
            sb.append(meta.description).append("\n\n");
        }
        if (meta.attributes.length > 0) {
            sb.append("**Attributes:** `").append(String.join("`, `", meta.attributes)).append("`\n\n");
        }
        if (!meta.mdnUrl.isEmpty()) {
            sb.append("[MDN Reference](").append(meta.mdnUrl).append(")");
        }
        return sb.toString().trim();
    }

    /**
     * Returns Markdown documentation for an attribute without parent element context.
     */
    public static String getAttributeMarkdown(String attrName) {
        return getAttributeMarkdown(null, attrName);
    }

    /**
     * Returns Markdown documentation for an attribute in the context of its parent element.
     */
    public static String getAttributeMarkdown(String parentTag, String attrName) {
        if (attrName == null || attrName.isEmpty()) return null;
        String lowerAttr = attrName.toLowerCase(Locale.ROOT);
        String lowerTag = parentTag != null ? parentTag.toLowerCase(Locale.ROOT) : null;
        HtmlSpecification spec = StaticCompletionLoader.getHtmlSpecification();

        if (spec != null) {
            StreamingCompletionReader.HtmlAttributeEntry rich = spec.attributeDocMap.get(lowerAttr);
            HtmlSpecification.AttrMetadata globalMeta = spec.globalAttrMetaMap.get(lowerAttr);
            HtmlSpecification.AttrMetadata eventMeta = spec.eventAttrMetaMap.get(lowerAttr);
            boolean deprecated = (globalMeta != null && globalMeta.deprecated)
                    || (eventMeta != null && eventMeta.deprecated);
            boolean isBool = spec.isBooleanAttribute(lowerAttr);

            if (rich != null && rich.documentation != null && !rich.documentation.isEmpty()) {
                String[] values = resolveDisplayValues(spec, lowerTag, lowerAttr, rich.values);
                return formatAttributeMarkdown(attrName, lowerTag, rich.documentation, values, isBool, deprecated);
            }
            if (globalMeta != null && !globalMeta.description.isEmpty()) {
                String[] values = resolveDisplayValues(spec, lowerTag, lowerAttr, null);
                return formatAttributeMarkdown(attrName, null, globalMeta.description, values, isBool, deprecated);
            }
            if (eventMeta != null && !eventMeta.description.isEmpty()) {
                return formatAttributeMarkdown(attrName, null, eventMeta.description, null, false, deprecated);
            }
        }

        if (lowerAttr.startsWith("data-")) {
            return "### `" + attrName + "`\n\n"
                    + "Custom data attribute allowing private page or application data to be exchanged between HTML and scripts.\n\n"
                    + "[MDN Reference](https://developer.mozilla.org/docs/Web/HTML/Global_attributes/data-*)";
        }

        return "### `" + attrName + "`\n\nHTML Attribute";
    }

    /**
     * Returns raw plain-text documentation for a specific attribute value, or {@code null}.
     */
    public static String getAttributeValueDoc(String parentTag, String attrName, String value) {
        if (attrName == null || value == null) return null;
        String cleanVal = value.replace("\"", "").replace("'", "").trim().toLowerCase(Locale.ROOT);
        if (cleanVal.isEmpty()) return null;
        String lowerAttr = attrName.toLowerCase(Locale.ROOT);
        String lowerTag = parentTag != null ? parentTag.toLowerCase(Locale.ROOT) : "";

        HtmlSpecification spec = StaticCompletionLoader.getHtmlSpecification();
        if (spec == null || spec.valueDocs.isEmpty()) return null;

        if (!lowerTag.isEmpty()) {
            String specific = spec.valueDocs.get(lowerTag + "." + lowerAttr + "." + cleanVal);
            if (specific != null && !specific.isEmpty()) return specific;
        }
        String generic = spec.valueDocs.get(lowerAttr + "." + cleanVal);
        return (generic != null && !generic.isEmpty()) ? generic : null;
    }

    /**
     * Returns Markdown documentation for a specific attribute value.
     */
    public static String getAttributeValueMarkdown(String parentTag, String attrName, String value) {
        String doc = getAttributeValueDoc(parentTag, attrName, value);
        if (doc == null) return null;
        String cleanVal = value.replace("\"", "").replace("'", "").trim().toLowerCase(Locale.ROOT);
        return "### `" + cleanVal + "`\n\n" + doc;
    }

    /**
     * Returns Markdown documentation for a named HTML character entity.
     */
    public static String getEntityMarkdown(String entity) {
        if (entity == null || entity.isEmpty()) return null;
        HtmlSpecification spec = StaticCompletionLoader.getHtmlSpecification();
        if (spec == null) return null;
        for (CompletionItem item : spec.entityItems) {
            if (entity.equals(item.getLabel())) {
                String doc = item.getDocumentation();
                if (doc != null && !doc.isEmpty()) {
                    return "### `" + item.getLabel() + "`\n\n" + doc;
                }
            }
        }
        return null;
    }

    private static String[] resolveDisplayValues(HtmlSpecification spec,
                                                 String lowerTag,
                                                 String lowerAttr,
                                                 String[] fallback) {
        if (lowerTag != null && !lowerTag.isEmpty()) {
            String[] scoped = spec.attributeValues.get(lowerTag + "." + lowerAttr);
            if (scoped != null && scoped.length > 0) return scoped;
        }
        String[] generic = spec.attributeValues.get(lowerAttr);
        if (generic != null && generic.length > 0) return generic;
        return fallback;
    }

    private static String formatAttributeMarkdown(String attrName,
                                                  String tag,
                                                  String description,
                                                  String[] values,
                                                  boolean isBool,
                                                  boolean deprecated) {
        StringBuilder sb = new StringBuilder();
        sb.append("### `").append(attrName).append("`");
        if (isBool) {
            sb.append(" *(boolean)*");
        }
        sb.append("\n\n");
        if (deprecated) {
            sb.append("@deprecated This attribute is obsolete or deprecated.\n\n");
        }
        if (tag != null && !tag.isEmpty()) {
            sb.append("**Element:** `<").append(tag).append(">`\n\n");
        }
        sb.append(description).append("\n\n");
        if (values != null && values.length > 0 && values.length <= 24) {
            sb.append("**Values:** `").append(String.join("`, `", values)).append("`\n\n");
        }
        return sb.toString().trim();
    }
}
