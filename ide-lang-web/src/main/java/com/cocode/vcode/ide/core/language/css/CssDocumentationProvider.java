package com.cocode.vcode.ide.core.language.css;

import com.cocode.vcode.ide.core.completion.staticdata.CssSpecification;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionItem;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;

import java.util.List;
import java.util.Locale;

/**
 * Stateless Markdown documentation formatter for CSS properties, at-rules,
 * pseudo-classes, pseudo-elements, functions, values, colors, units, and descriptors.
 * All data originates from {@link CssSpecification} loaded from {@code assets/data/css.json}.
 */
public final class CssDocumentationProvider {

    private static final int MAX_INLINE_VALUES = 10;

    private CssDocumentationProvider() {
    }

    /**
     * Returns Markdown documentation for a CSS property, or {@code null} when unknown.
     */
    public static String getPropertyMarkdown(String propName) {
        if (propName == null || propName.isEmpty()) return null;
        String key = propName.trim().toLowerCase(Locale.ROOT);
        CssSpecification spec = StaticCompletionLoader.getCssSpecification();
        if (spec == null) return null;

        CssSpecification.PropertyMetadata meta = spec.propertyMetadataMap.get(key);
        if (meta != null) {
            return formatPropertyMarkdown(meta);
        }

        StaticCompletionItem item = spec.propertyMap.get(key);
        if (item != null) {
            return formatPropertyMarkdown(new CssSpecification.PropertyMetadata(
                    item.label, item.detail, "", "", item.values, item.acceptsColor, false));
        }
        return null;
    }

    /**
     * Formats Markdown documentation directly from a {@link CssSpecification.PropertyMetadata}.
     */
    public static String formatPropertyMarkdown(CssSpecification.PropertyMetadata meta) {
        if (meta == null || meta.name.isEmpty()) return null;
        StringBuilder sb = new StringBuilder();
        sb.append("### `").append(meta.name).append("`\n\n");
        if (!meta.syntax.isEmpty()) {
            sb.append("```css\n").append(meta.name).append(": ").append(meta.syntax).append(";\n```\n\n");
        }
        if (meta.deprecated) {
            sb.append("@deprecated This property is obsolete or legacy; prefer the modern standard equivalent.\n\n");
        }
        if (!meta.description.isEmpty()) {
            sb.append(meta.description).append("\n\n");
        }
        if (meta.values != null && meta.values.length > 0) {
            int limit = Math.min(meta.values.length, MAX_INLINE_VALUES);
            sb.append("**Values:** ");
            for (int i = 0; i < limit; i++) {
                if (i > 0) sb.append(", ");
                sb.append('`').append(meta.values[i]).append('`');
            }
            if (meta.values.length > limit) {
                sb.append(", ...");
            }
            sb.append("\n\n");
        }
        if (!meta.mdnUrl.isEmpty()) {
            sb.append("[MDN Reference](").append(meta.mdnUrl).append(")");
        }
        return sb.toString().trim();
    }

    /**
     * Returns Markdown documentation for a CSS pseudo-class or pseudo-element, or {@code null}.
     */
    public static String getPseudoMarkdown(String pseudoName) {
        if (pseudoName == null || pseudoName.isEmpty()) return null;
        String clean = pseudoName.trim().toLowerCase(Locale.ROOT);
        CssSpecification spec = StaticCompletionLoader.getCssSpecification();
        if (spec == null) return null;

        CssSpecification.PseudoMetadata meta = findPseudo(spec, clean);
        if (meta == null && !clean.startsWith(":")) {
            meta = findPseudo(spec, ":" + clean);
        }
        if (meta == null && !clean.startsWith("::")) {
            meta = findPseudo(spec, "::" + clean.replaceFirst("^:+", ""));
        }
        return formatPseudoMarkdown(meta);
    }

    public static String getPseudoClassMarkdown(String pseudoName) {
        if (pseudoName == null || pseudoName.isEmpty()) return null;
        String clean = pseudoName.trim().toLowerCase(Locale.ROOT);
        if (!clean.startsWith(":")) clean = ":" + clean;
        if (clean.startsWith("::")) clean = clean.substring(1);
        CssSpecification spec = StaticCompletionLoader.getCssSpecification();
        return spec != null ? formatPseudoMarkdown(findPseudo(spec, clean)) : null;
    }

    public static String getPseudoElementMarkdown(String pseudoName) {
        if (pseudoName == null || pseudoName.isEmpty()) return null;
        String clean = pseudoName.trim().toLowerCase(Locale.ROOT);
        if (!clean.startsWith("::")) {
            clean = clean.startsWith(":") ? ":" + clean : "::" + clean;
        }
        CssSpecification spec = StaticCompletionLoader.getCssSpecification();
        return spec != null ? formatPseudoMarkdown(findPseudo(spec, clean)) : null;
    }

    public static String formatPseudoMarkdown(CssSpecification.PseudoMetadata meta) {
        if (meta == null || meta.name.isEmpty()) return null;
        StringBuilder sb = new StringBuilder();
        sb.append("### `").append(meta.name).append("`\n\n");
        if (meta.deprecated) {
            sb.append("@deprecated This pseudo-selector is obsolete or non-standard.\n\n");
        }
        if (!meta.description.isEmpty()) {
            sb.append(meta.description).append("\n\n");
        }
        if (!meta.mdnUrl.isEmpty()) {
            sb.append("[MDN Reference](").append(meta.mdnUrl).append(")");
        }
        return sb.toString().trim();
    }

    /**
     * Returns Markdown documentation for a CSS at-rule (e.g. {@code @media}), or {@code null}.
     */
    public static String getAtRuleMarkdown(String atRuleName) {
        if (atRuleName == null || atRuleName.isEmpty()) return null;
        String clean = atRuleName.trim().toLowerCase(Locale.ROOT);
        if (!clean.startsWith("@")) clean = "@" + clean;
        CssSpecification spec = StaticCompletionLoader.getCssSpecification();
        if (spec == null) return null;
        return formatAtRuleMarkdown(spec.atRuleMetadataMap.get(clean));
    }

    public static String formatAtRuleMarkdown(CssSpecification.AtRuleMetadata meta) {
        if (meta == null || meta.name.isEmpty()) return null;
        StringBuilder sb = new StringBuilder();
        sb.append("### `").append(meta.name).append("`\n\n");
        if (meta.deprecated) {
            sb.append("@deprecated This at-rule is obsolete or legacy.\n\n");
        }
        if (!meta.description.isEmpty()) {
            sb.append(meta.description).append("\n\n");
        }
        if (!meta.mdnUrl.isEmpty()) {
            sb.append("[MDN Reference](").append(meta.mdnUrl).append(")");
        }
        return sb.toString().trim();
    }

    /**
     * Returns Markdown documentation for a CSS function (e.g. {@code calc()}, {@code oklch}), or {@code null}.
     */
    public static String getFunctionMarkdown(String funcName) {
        if (funcName == null || funcName.isEmpty()) return null;
        String clean = funcName.trim().toLowerCase(Locale.ROOT);
        int open = clean.indexOf('(');
        if (open > 0) clean = clean.substring(0, open);
        CssSpecification spec = StaticCompletionLoader.getCssSpecification();
        if (spec == null) return null;
        return formatFunctionMarkdown(spec.functionMetadataMap.get(clean));
    }

    public static String formatFunctionMarkdown(CssSpecification.FunctionMetadata meta) {
        if (meta == null || meta.name.isEmpty()) return null;
        StringBuilder sb = new StringBuilder();
        sb.append("### `").append(meta.name).append("()`\n\n");
        if (!meta.signature.isEmpty()) {
            sb.append("```css\n").append(meta.signature).append("\n```\n\n");
        }
        if (!meta.description.isEmpty()) {
            sb.append(meta.description).append("\n\n");
        }
        if (!meta.mdnUrl.isEmpty()) {
            sb.append("[MDN Reference](").append(meta.mdnUrl).append(")");
        }
        return sb.toString().trim();
    }

    /**
     * Returns Markdown documentation for a CSS property value keyword or CSS-wide keyword.
     */
    public static String getValueMarkdown(String propertyName, String value) {
        if (value == null || value.isEmpty()) return null;
        String valLow = value.trim().toLowerCase(Locale.ROOT);
        CssSpecification spec = StaticCompletionLoader.getCssSpecification();
        if (spec == null) return null;

        if (propertyName != null && !propertyName.isEmpty()) {
            String propLow = propertyName.trim().toLowerCase(Locale.ROOT);
            String desc = spec.valueDocs.get(propLow + "." + valLow);
            if (desc != null && !desc.isEmpty()) {
                return "### `" + value.trim() + "`\n\n" + desc;
            }
        }
        String globalDesc = spec.globalValues.get(valLow);
        if (globalDesc != null && !globalDesc.isEmpty()) {
            return "### `" + value.trim() + "`\n\n" + globalDesc;
        }
        String bareDesc = spec.valueDocs.get(valLow);
        if (bareDesc != null && !bareDesc.isEmpty()) {
            return "### `" + value.trim() + "`\n\n" + bareDesc;
        }
        return null;
    }

    /**
     * Returns Markdown documentation for a named CSS color or CSS Color 4 system color.
     */
    public static String getColorMarkdown(String colorName) {
        if (colorName == null || colorName.isEmpty()) return null;
        String low = colorName.trim().toLowerCase(Locale.ROOT);
        CssSpecification spec = StaticCompletionLoader.getCssSpecification();
        if (spec == null) return null;

        String hex = spec.colorHexMap.get(low);
        if (hex != null && !hex.isEmpty()) {
            if (hex.startsWith("#")) {
                return "### `" + colorName.trim() + "`\n\nNamed CSS color (`" + hex + "`).";
            }
            return "### `" + colorName.trim() + "`\n\nCSS color keyword (`" + hex + "`).";
        }
        String sysDesc = spec.systemColorLowerMap.get(low);
        if (sysDesc != null && !sysDesc.isEmpty()) {
            return "### `" + colorName.trim() + "`\n\nCSS Color 4 system color: " + sysDesc;
        }
        return null;
    }

    /**
     * Returns Markdown documentation for a CSS unit (e.g. {@code dvh}, {@code cqi}, {@code rem}).
     */
    public static String getUnitMarkdown(String unitName) {
        if (unitName == null || unitName.isEmpty()) return null;
        CssSpecification spec = StaticCompletionLoader.getCssSpecification();
        if (spec == null) return null;
        CssSpecification.UnitMetadata meta = spec.unitMap.get(unitName.trim().toLowerCase(Locale.ROOT));
        if (meta == null) return null;
        return "### `" + meta.name + "` *(" + meta.category + " unit)*\n\n" + meta.description;
    }

    /**
     * Returns Markdown documentation for an at-rule descriptor (e.g. {@code @font-face} / {@code font-display}).
     */
    public static String getDescriptorMarkdown(String atRuleName, String descriptorName) {
        if (atRuleName == null || descriptorName == null || descriptorName.isEmpty()) return null;
        String ruleLow = atRuleName.trim().toLowerCase(Locale.ROOT);
        if (!ruleLow.startsWith("@")) ruleLow = "@" + ruleLow;
        String descLow = descriptorName.trim().toLowerCase(Locale.ROOT);
        CssSpecification spec = StaticCompletionLoader.getCssSpecification();
        if (spec == null) return null;
        List<CssSpecification.DescriptorMetadata> list = spec.descriptorMap.get(ruleLow);
        if (list == null) return null;
        for (CssSpecification.DescriptorMetadata dm : list) {
            if (dm.name.equalsIgnoreCase(descLow)) {
                StringBuilder sb = new StringBuilder();
                sb.append("### `").append(dm.name).append("` *(").append(ruleLow).append(" descriptor)*\n\n");
                if (!dm.description.isEmpty()) {
                    sb.append(dm.description).append("\n\n");
                }
                if (dm.values != null && dm.values.length > 0) {
                    sb.append("**Values:** `").append(String.join("`, `", dm.values)).append("`");
                }
                return sb.toString().trim();
            }
        }
        return null;
    }

    /**
     * Evaluates a CSS token or word at hover position and returns matching documentation, or {@code null}.
     */
    public static String getDocForToken(String word) {
        if (word == null || word.isEmpty()) return null;
        String clean = word.trim();

        if (clean.startsWith("::")) {
            return getPseudoElementMarkdown(clean);
        }
        if (clean.startsWith(":")) {
            return getPseudoClassMarkdown(clean);
        }
        if (clean.startsWith("@")) {
            return getAtRuleMarkdown(clean);
        }
        if (clean.endsWith("(") || clean.endsWith("()")) {
            return getFunctionMarkdown(clean);
        }
        if (clean.startsWith(".")) {
            return "### `" + clean + "`\n\nClass selector. Matches elements whose `class` attribute includes `"
                    + clean.substring(1) + "`.\n\n[MDN Reference](https://developer.mozilla.org/docs/Web/CSS/Class_selectors)";
        }
        if (clean.startsWith("#")) {
            return "### `" + clean + "`\n\nID selector. Matches the element whose `id` attribute equals `"
                    + clean.substring(1) + "`.\n\n[MDN Reference](https://developer.mozilla.org/docs/Web/CSS/ID_selectors)";
        }

        String md = getPropertyMarkdown(clean);
        if (md != null) return md;
        md = getFunctionMarkdown(clean);
        if (md != null) return md;
        md = getValueMarkdown(null, clean);
        if (md != null) return md;
        md = getColorMarkdown(clean);
        if (md != null) return md;
        md = getUnitMarkdown(clean);
        if (md != null) return md;
        return null;
    }

    private static CssSpecification.PseudoMetadata findPseudo(CssSpecification spec, String normalized) {
        CssSpecification.PseudoMetadata meta = spec.pseudoMetadataMap.get(normalized);
        if (meta != null) return meta;
        int paren = normalized.indexOf('(');
        if (paren > 0) {
            String base = normalized.substring(0, paren);
            meta = spec.pseudoMetadataMap.get(base + "()");
            if (meta != null) return meta;
            return spec.pseudoMetadataMap.get(base);
        }
        if (!normalized.endsWith("()")) {
            return spec.pseudoMetadataMap.get(normalized + "()");
        }
        return null;
    }
}
