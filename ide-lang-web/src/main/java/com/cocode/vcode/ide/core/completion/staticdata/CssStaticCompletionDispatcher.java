package com.cocode.vcode.ide.core.completion.staticdata;

import com.cocode.vcode.ide.core.language.css.CssSyntaxTree;
import com.cocode.vcode.ide.core.language.css.CssTokenStream;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.presentation.CompletionPresentationNormalizer;
import com.cocode.vcode.ide.utils.ColorParser;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * CSS completion position dispatcher.
 *
 * <p>Decides which static-completion subset (property names,
 * property values, colors, global functions) is appropriate for
 * the cursor's current position inside a CSS rule body. The decision
 * is made purely from the source text + the {@link CssTokenStream}
 * + a tiny AST walk — no per-keystroke re-parse is needed beyond
 * what the pipeline already produces.
 *
 * <p>Position rules:
 * <ul>
 *   <li><b>Property-name position</b>: cursor sits between the
 *       start of a declaration (right after a {@code {} or {@code ;})
 *       and the {@code :} that introduces a value. Offer exactly the
 *       property labels from {@code css_properties.json}.</li>
 *   <li><b>Property-value position</b>: cursor sits after the
 *       {@code :} of a specific declaration. Look up the property
 *       in the static map and offer its {@code values} plus
 *       {@code global_functions}; if the property is color-accepting,
 *       also merge {@code colors} + {@code color_functions}.</li>
 *   <li><b>Unknown-property fallback</b>: when the property name
 *       doesn't appear in the static map, offer
 *       {@code global_functions} only.</li>
 *   <li><b>Not in a rule body</b>: return empty. The selector /
 *       at-rule / outside-of-any-rule positions are out of scope for
 *       static completions.</li>
 * </ul>
 */
public final class CssStaticCompletionDispatcher {

    /**
     * Build the static completion list for the cursor's current
     * position. Returns an empty list for {@link Position#NONE}.
     *
     * <p>For {@link Position#PROPERTY_NAME}: returns one
     * {@link CompletionItem} per property in
     * {@link StaticCompletionLoader#getCssProperties()}.
     *
     * <p>For {@link Position#PROPERTY_VALUE}: resolves
     * the declaration's property name, looks it up, and merges:
     * <ul>
     *   <li>the property's {@code values} array</li>
     *   <li>{@code global_functions} always</li>
     *   <li>{@code colors} + {@code color_functions} when
     *       {@code acceptsColor} is true</li>
     *   <li>unknown property: {@code global_functions} only</li>
     * </ul>
     *
     * <p>This method produces {@link CompletionItem}s from
     * {@link StaticCompletionItem}s; the conversion is the one
     * place where strings are concatenated (the insertText), so
     * the per-call allocation is bounded.
     */
    private static volatile List<CompletionItem> CACHED_PROP_NAMES = null;
    private static volatile List<CompletionItem> CACHED_GLOBAL_FUNCS = null;
    private static volatile List<CompletionItem> CACHED_COLORS = null;
    private static volatile List<CompletionItem> CACHED_COLOR_FUNCS = null;
    private static volatile java.util.Map<String, List<CompletionItem>> CACHED_PROP_VALUES = null;
    private CssStaticCompletionDispatcher() {
    }

    /**
     * Detect the cursor's position within a CSS source.
     *
     * @param source the full CSS source text
     * @param tokens the token stream for {@code source}
     * @param tree   the parsed CSS syntax tree (may be {@code null};
     *               the detector falls back to text-only heuristics)
     * @param cursor 0-based source offset of the cursor
     * @return the resolved {@link Position}
     */
    public static Position detectPosition(String source, CssTokenStream tokens,
                                          CssSyntaxTree tree, int cursor) {
        if (source == null || cursor < 0 || cursor > source.length()) return Position.NONE;
        com.cocode.vcode.ide.core.language.css.CssContextScanner.CssContext ctx =
                com.cocode.vcode.ide.core.language.css.CssContextScanner.scan(source, cursor, false);
        if (ctx.type == com.cocode.vcode.ide.core.language.css.CssContextScanner.ContextType.PROPERTY_NAME) {
            return Position.PROPERTY_NAME;
        }
        if (ctx.type == com.cocode.vcode.ide.core.language.css.CssContextScanner.ContextType.PROPERTY_VALUE) {
            return Position.PROPERTY_VALUE;
        }
        return Position.NONE;
    }

    /**
     * Resolve the property name of the declaration the cursor is
     * currently inside. Returns the property name (trimmed) if
     * found, or {@code null} if not in a value position.
     */
    public static String resolvePropertyName(String source, CssTokenStream tokens, int cursor) {
        if (source == null || cursor < 0 || cursor > source.length()) return null;
        com.cocode.vcode.ide.core.language.css.CssContextScanner.CssContext ctx =
                com.cocode.vcode.ide.core.language.css.CssContextScanner.scan(source, cursor, false);
        return ctx.propertyName;
    }

    public static void clearCachesForTest() {
        CACHED_PROP_NAMES = null;
        CACHED_GLOBAL_FUNCS = null;
        CACHED_COLORS = null;
        CACHED_COLOR_FUNCS = null;
        CACHED_PROP_VALUES = null;
    }

    private static void initCssCaches() {
        if (CACHED_PROP_NAMES != null) return;

        List<CompletionItem> names = new ArrayList<>();
        java.util.Map<String, List<CompletionItem>> vals = new java.util.HashMap<>();
        CssSpecification spec = StaticCompletionLoader.getCssSpecification();
        for (StaticCompletionItem p : StaticCompletionLoader.getCssProperties()) {
            CompletionItem pItem = new CompletionItem(p.label, p.label, "", CompletionItem.Type.CSS_PROPERTY, 0);
            CompletionPresentationNormalizer.applyKind(pItem, "css.property");
            CssSpecification.PropertyMetadata meta = spec != null
                    ? spec.propertyMetadataMap.get(p.label.toLowerCase(java.util.Locale.ROOT))
                    : null;
            if (meta != null && meta.deprecated) {
                pItem.setProximityBoost(-1000);
            } else if (p.label.startsWith("-")) {
                pItem.setProximityBoost(-500);
            }
            String doc = meta != null
                    ? com.cocode.vcode.ide.core.language.css.CssDocumentationProvider.formatPropertyMarkdown(meta)
                    : com.cocode.vcode.ide.core.language.css.CssDocumentationProvider.getPropertyMarkdown(p.label);
            if (doc == null || doc.isEmpty()) {
                doc = StreamingCompletionReader.getLazyDocumentation("css_prop", p.label);
            }
            if (doc == null || doc.isEmpty()) {
                doc = p.detail;
            }
            if (doc != null && !doc.isEmpty()) {
                pItem.setDocumentation(doc);
            }
            names.add(pItem);
            if (p.values != null) {
                List<CompletionItem> pVals = new ArrayList<>();
                for (String v : p.values) {
                    CompletionItem vItem = new CompletionItem(v, v, "", CompletionItem.Type.CSS_VALUE, 0);
                    CompletionPresentationNormalizer.applyKind(vItem, "css.value");
                    String vDoc = com.cocode.vcode.ide.core.language.css.CssDocumentationProvider.getValueMarkdown(p.label, v);
                    if (vDoc != null && !vDoc.isEmpty()) {
                        vItem.setDocumentation(vDoc);
                    }
                    pVals.add(vItem);
                }
                vals.put(p.label, pVals);
            }
        }
        CACHED_PROP_VALUES = vals;
        CACHED_PROP_NAMES = names;

        List<CompletionItem> gFuncs = new ArrayList<>();
        for (String f : StaticCompletionLoader.getCssGlobalFunctions()) {
            String label = f;
            if (f != null && f.contains("$")) {
                int p = f.indexOf('(');
                label = p > 0 ? f.substring(0, p) + "()" : com.cocode.vcode.ide.core.snippet.TextMateSnippetParser.renderPlain(f);
            }
            CompletionItem fItem = new CompletionItem(label, f, "", CompletionItem.Type.CSS_VALUE, 0);
            CompletionPresentationNormalizer.applyKind(fItem, "css.function");
            String doc = com.cocode.vcode.ide.core.language.css.CssDocumentationProvider.getFunctionMarkdown(label);
            if (doc != null && !doc.isEmpty()) {
                fItem.setDocumentation(doc);
            }
            gFuncs.add(fItem);
        }
        CACHED_GLOBAL_FUNCS = gFuncs;

        java.util.Map<String, String> colorHexMap = StaticCompletionLoader.getCssSpecification().colorHexMap;
        java.util.Map<String, String> systemColors = StaticCompletionLoader.getCssSpecification().systemColors;
        List<CompletionItem> colors = new ArrayList<>();
        for (String c : StaticCompletionLoader.getCssColors()) {
            CompletionItem cItem = new CompletionItem(c, c, "", CompletionItem.Type.CSS_VALUE, 0);
            String hex = colorHexMap.get(c.toLowerCase(java.util.Locale.ROOT));
            if (hex != null && hex.startsWith("#")) {
                CompletionPresentationNormalizer.applyOrigin(cItem, null, hex);
                Integer parsed = ColorParser.parse(hex);
                if (parsed != null) {
                    cItem.setCustomColor(parsed);
                }
            } else {
                CompletionPresentationNormalizer.applyKind(cItem, "css.color");
                Integer parsed = ColorParser.parse(hex != null ? hex : c);
                if (parsed != null) {
                    cItem.setCustomColor(parsed);
                }
            }
            String cDoc = com.cocode.vcode.ide.core.language.css.CssDocumentationProvider.getColorMarkdown(c);
            if (cDoc != null && !cDoc.isEmpty()) {
                cItem.setDocumentation(cDoc);
            }
            colors.add(cItem);
        }
        for (java.util.Map.Entry<String, String> sys : systemColors.entrySet()) {
            CompletionItem sysItem = new CompletionItem(sys.getKey(), sys.getKey(), "", CompletionItem.Type.CSS_VALUE, 0);
            CompletionPresentationNormalizer.applyKind(sysItem, "css.color");
            sysItem.setProximityBoost(-50);
            String cDoc = com.cocode.vcode.ide.core.language.css.CssDocumentationProvider.getColorMarkdown(sys.getKey());
            if (cDoc != null && !cDoc.isEmpty()) {
                sysItem.setDocumentation(cDoc);
            }
            colors.add(sysItem);
        }
        CACHED_COLORS = colors;

        List<CompletionItem> cFuncs = new ArrayList<>();
        for (String cf : StaticCompletionLoader.getCssColorFunctions()) {
            String label = cf;
            if (cf != null && cf.contains("$")) {
                int p = cf.indexOf('(');
                label = p > 0 ? cf.substring(0, p) + "()" : com.cocode.vcode.ide.core.snippet.TextMateSnippetParser.renderPlain(cf);
            }
            CompletionItem cfItem = new CompletionItem(label, cf, "", CompletionItem.Type.CSS_VALUE, 0);
            CompletionPresentationNormalizer.applyKind(cfItem, "css.function");
            String doc = com.cocode.vcode.ide.core.language.css.CssDocumentationProvider.getFunctionMarkdown(label);
            if (doc != null && !doc.isEmpty()) {
                cfItem.setDocumentation(doc);
            }
            cFuncs.add(cfItem);
        }
        CACHED_COLOR_FUNCS = cFuncs;
    }

    /**
     * Build the static completion list for the cursor's current
     * position. Returns an empty list for {@link Position#NONE}.
     */
    public static List<CompletionItem> buildCompletions(Position position,
                                                        String source,
                                                        int cursor) {
        if (position == Position.NONE) return new ArrayList<>();
        initCssCaches();
        if (position == Position.PROPERTY_NAME) {
            return new ArrayList<>(CACHED_PROP_NAMES);
        }
        // PROPERTY_VALUE
        List<CompletionItem> out = new ArrayList<>();
        String propName = resolvePropertyName(source, null, cursor);
        StaticCompletionItem prop = StaticCompletionLoader.getCssProperty(propName);
        Set<String> seen = new HashSet<>();

        if (prop != null) {
            List<CompletionItem> pVals = CACHED_PROP_VALUES.get(prop.label);
            if (pVals != null) {
                for (CompletionItem ci : pVals) {
                    if (seen.add(ci.getLabel())) out.add(ci);
                }
            }
        }
        // Always offer global functions.
        for (CompletionItem ci : CACHED_GLOBAL_FUNCS) {
            if (seen.add(ci.getLabel())) out.add(ci);
        }
        // Color-accepting properties get colors + color_functions
        if (prop != null && prop.acceptsColor) {
            for (CompletionItem ci : CACHED_COLORS) {
                if (seen.add(ci.getLabel())) out.add(ci);
            }
            for (CompletionItem ci : CACHED_COLOR_FUNCS) {
                if (seen.add(ci.getLabel())) out.add(ci);
            }
        }
        return out;
    }

    /**
     * Resolved cursor position within a CSS rule.
     */
    public enum Position {
        /**
         * Cursor is in property-name position (before {@code :}).
         */
        PROPERTY_NAME,
        /**
         * Cursor is in property-value position (after {@code :}).
         */
        PROPERTY_VALUE,
        /**
         * Cursor is not inside a rule body's declaration.
         */
        NONE
    }
}
