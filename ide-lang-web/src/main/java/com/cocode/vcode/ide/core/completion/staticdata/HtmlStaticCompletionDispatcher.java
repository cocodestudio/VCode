package com.cocode.vcode.ide.core.completion.staticdata;

import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.presentation.CompletionPresentationNormalizer;

import java.util.ArrayList;
import java.util.List;

/**
 * HTML completion position dispatcher.
 *
 * <p>Decides which static-completion subset (tag names, attribute
 * names, closing tags) is appropriate for the cursor's current
 * position inside an HTML document. Pure text + token analysis
 * — no per-keystroke re-parse.
 *
 * <p>Position rules:
 * <ul>
 *   <li><b>Tag-name position</b>: cursor sits right after
 *       {@code <} (and not after {@code </}) — offer all tag
 *       labels from {@code html_tags.json}.</li>
 *   <li><b>Attribute-name position</b>: cursor sits inside
 *       an open tag, after a tag name or after another attribute,
 *       before {@code =} — offer that tag's {@code attributes}
 *       plus global attributes/prefixes, minus any
 *       attribute already present on this tag instance.</li>
 *   <li><b>Closing-tag position</b>: cursor sits right
 *       after {@code </} — the AST (open-tag ancestry) is the
 *       sole source. Static data is not consulted here.</li>
 *   <li><b>None of the above</b>: return empty. Tag-attribute-value
 *       positions and content positions are out of scope for
 *       static completions.</li>
 * </ul>
 */
public final class HtmlStaticCompletionDispatcher {

    /**
     * Build the static completion list for the cursor's current
     * position.
     *
     * <p>For {@link Position#TAG_NAME}: one
     * {@link CompletionItem} per tag from
     * {@link StaticCompletionLoader#getHtmlTags()}, with the
     * tag's snippet applied through
     * TextMate snippet parsing.
     */
    private static volatile List<CompletionItem> CACHED_TAG_COMPLETIONS = null;
    private static volatile List<CompletionItem> CACHED_GLOBAL_ATTRS = null;
    private static volatile List<CompletionItem> CACHED_GLOBAL_PREFIXES = null;
    private static volatile java.util.Map<String, List<CompletionItem>> CACHED_TAG_ATTRS = null;
    private HtmlStaticCompletionDispatcher() {
    }

    /**
     * Detect the cursor's position within an HTML source.
     */
    public static Position detectPosition(String source, int cursor) {
        if (source == null || cursor < 0 || cursor > source.length()) return Position.NONE;
        int lastLt = -1, lastGt = -1;
        for (int i = cursor - 1; i >= 0; i--) {
            char c = source.charAt(i);
            if (c == '<') {
                lastLt = i;
                break;
            }
            if (c == '>') {
                lastGt = i;
                break;
            }
        }
        if (lastLt < 0) return Position.NONE;
        if (lastGt > lastLt) return Position.NONE;
        if (lastLt + 1 < source.length() && source.charAt(lastLt + 1) == '/') {
            return Position.CLOSING_TAG;
        }
        // Walk forward from '<' to the cursor, tracking whether
        // we're inside an attribute VALUE. Attribute-name position
        // is "outside any value, past the tag name". A '="..."'
        // sequence is a value; once we exit it (closing quote or
        // unquoted value ends at whitespace/'>'), we're back in
        // attribute-name position.
        int i = lastLt + 1;
        // Skip the tag name.
        while (i < cursor) {
            char c = source.charAt(i);
            if (Character.isWhitespace(c) || c == '/' || c == '>') break;
            i++;
        }
        if (i >= cursor) {
            // Cursor is still inside the tag name.
            return Position.TAG_NAME;
        }
        // Walk the attribute list. State: inName | inValue.
        boolean inValue = false;
        char quote = 0;
        while (i < cursor) {
            char c = source.charAt(i);
            if (inValue) {
                if (quote != 0) {
                    if (c == quote) {
                        inValue = false;
                        quote = 0;
                    }
                } else {
                    if (Character.isWhitespace(c) || c == '>' || c == '/') {
                        inValue = false;
                    }
                }
                i++;
                continue;
            }
            // inName
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if (c == '/' || c == '>') {
                i++;
                continue;
            }
            // Start of an attribute. Read its name.
            int attrStart = i;
            while (i < cursor) {
                char d = source.charAt(i);
                if (Character.isWhitespace(d) || d == '=' || d == '>' || d == '/') break;
                i++;
            }
            if (i >= cursor) {
                // Cursor is inside the attribute name (or right at
                // its end). Attribute-name position.
                return Position.ATTRIBUTE_NAME;
            }
            // Skip past '=' and value.
            boolean hasEquals = false;
            while (i < cursor && (Character.isWhitespace(source.charAt(i)) || source.charAt(i) == '=')) {
                if (source.charAt(i) == '=') hasEquals = true;
                i++;
            }
            if (i >= cursor) {
                if (hasEquals) {
                    // Cursor is at or after '=' -> value position, not attribute name
                    return Position.NONE;
                }
                return Position.ATTRIBUTE_NAME;
            }
            char v = source.charAt(i);
            if (v == '"' || v == '\'') {
                inValue = true;
                quote = v;
                i++;
            } else {
                inValue = true;
                quote = 0;
            }
        }
        // Cursor is past all attributes. If we ended in a value,
        // it's value position; otherwise attribute-name position.
        if (inValue) return Position.NONE;
        return Position.ATTRIBUTE_NAME;
    }

    /**
     * Resolve the tag name that opens the tag the cursor is
     * currently inside. Returns the lowercased tag name, or
     * {@code null} if the cursor is not inside an open tag.
     */
    public static String resolveOpenTagName(String source, int cursor) {
        if (source == null || cursor < 0 || cursor > source.length()) return null;
        int lastLt = -1;
        for (int i = cursor - 1; i >= 0; i--) {
            char c = source.charAt(i);
            if (c == '<') {
                lastLt = i;
                break;
            }
            if (c == '>') return null;
        }
        if (lastLt < 0) return null;
        // The tag name is the sequence of name characters
        // immediately after the '<'. Read until the first
        // whitespace, '/', or '>'.
        int i = lastLt + 1;
        if (i < source.length() && source.charAt(i) == '/') return null; // closing
        int nameStart = i;
        while (i < source.length()) {
            char c = source.charAt(i);
            if (Character.isWhitespace(c) || c == '/' || c == '>') break;
            i++;
        }
        if (i == nameStart) return null;
        return source.substring(nameStart, i).toLowerCase();
    }

    public static boolean isHtmlBooleanAttribute(String attr) {
        return com.cocode.vcode.ide.core.language.html.HtmlDefinitions.isBooleanAttribute(attr);
    }

    private static CompletionItem findDefinitionAttr(String name) {
        if (name == null) return null;
        for (CompletionItem ci : com.cocode.vcode.ide.core.language.html.HtmlDefinitions.getGlobalAttrs()) {
            if (ci.getLabel().equalsIgnoreCase(name)) {
                return ci;
            }
        }
        return null;
    }

    public static void clearCachesForTest() {
        CACHED_TAG_COMPLETIONS = null;
        CACHED_GLOBAL_ATTRS = null;
        CACHED_GLOBAL_PREFIXES = null;
        CACHED_TAG_ATTRS = null;
        com.cocode.vcode.ide.core.language.html.HtmlDefinitions.resetForTest();
    }

    private static void initHtmlCaches() {
        if (CACHED_TAG_COMPLETIONS != null) return;

        List<CompletionItem> tags = new ArrayList<>();
        java.util.Map<String, List<CompletionItem>> attrs = new java.util.HashMap<>();

        HtmlSpecification spec = StaticCompletionLoader.getHtmlSpecification();

        for (StaticCompletionItem t : StaticCompletionLoader.getHtmlTags()) {
            String insert = t.insertText;
            int cursorOffset = 0;
            if (insert != null && insert.indexOf('|') >= 0) {
                int pipe = insert.indexOf('|');
                cursorOffset = pipe;
                insert = insert.substring(0, pipe) + insert.substring(pipe + 1);
            }
            CompletionItem tagItem = new CompletionItem(t.label, insert, "", CompletionItem.Type.TAG, cursorOffset);
            CompletionPresentationNormalizer.applyKind(tagItem, "html.tag");
            HtmlSpecification.TagMetadata tagMeta = spec != null
                    ? spec.tagMetadataMap.get(t.label.toLowerCase(java.util.Locale.ROOT))
                    : null;
            if (tagMeta != null && tagMeta.deprecated) {
                tagItem.setProximityBoost(-1000);
                tagItem.setSortScore(-1000);
            }
            String doc = com.cocode.vcode.ide.core.language.html.HtmlDocumentationProvider.formatElementMarkdown(tagMeta);
            if (doc == null || doc.isEmpty()) {
                doc = StreamingCompletionReader.getLazyDocumentation("html", t.label);
            }
            if (doc == null || doc.isEmpty()) {
                doc = t.detail;
            }
            if (doc != null && !doc.isEmpty()) {
                tagItem.setDocumentation(doc);
            }
            tags.add(tagItem);

            if (t.attributes != null) {
                List<CompletionItem> tagAttrs = new ArrayList<>();
                for (String a : t.attributes) {
                    CompletionItem def = findDefinitionAttr(a);
                    CompletionItem attrItem;
                    boolean isBool = isHtmlBooleanAttribute(a);
                    if (def != null) {
                        attrItem = new CompletionItem(def);
                    } else if (isBool) {
                        attrItem = new CompletionItem(a, a, "", CompletionItem.Type.ATTRIBUTE, 0);
                        CompletionPresentationNormalizer.applyKind(attrItem, "html.booleanAttribute");
                    } else {
                        attrItem = new CompletionItem(a, a + "=\"\"", "", CompletionItem.Type.ATTRIBUTE, a.length() + 2);
                        CompletionPresentationNormalizer.applyKind(attrItem, "html.attribute");
                    }
                    int boost = spec != null && spec.isDeprecatedAttribute(a) ? -1000 : 100;
                    attrItem.setProximityBoost(boost);
                    attrItem.setSortScore(boost);
                    String aDoc = com.cocode.vcode.ide.core.language.html.HtmlDocumentationProvider.getAttributeMarkdown(t.label, a);
                    if (aDoc == null || aDoc.isEmpty()) {
                        aDoc = StreamingCompletionReader.getLazyDocumentation("html_attr", a);
                    }
                    if (aDoc != null && !aDoc.isEmpty()) {
                        attrItem.setDocumentation(aDoc);
                    }
                    tagAttrs.add(attrItem);
                }
                attrs.put(t.label.toLowerCase(java.util.Locale.ROOT), tagAttrs);
            }
        }
        CACHED_TAG_ATTRS = attrs;
        CACHED_TAG_COMPLETIONS = tags;

        List<CompletionItem> globals = new ArrayList<>();
        java.util.Set<String> globalNames = new java.util.HashSet<>();

        for (CompletionItem ci : com.cocode.vcode.ide.core.language.html.HtmlDefinitions.getGlobalAttrs()) {
            CompletionItem copy = new CompletionItem(ci);
            String lower = copy.getLabel().toLowerCase(java.util.Locale.ROOT);
            if (spec != null && spec.isDeprecatedAttribute(lower)) {
                copy.setProximityBoost(-1000);
                copy.setSortScore(-1000);
            } else if (lower.startsWith("on")) {
                copy.setProximityBoost(10);
                copy.setSortScore(10);
            } else if (lower.startsWith("aria-")) {
                copy.setProximityBoost(20);
                copy.setSortScore(20);
            } else {
                copy.setProximityBoost(50);
                copy.setSortScore(50);
            }
            globals.add(copy);
            globalNames.add(lower);
        }
        for (String a : StaticCompletionLoader.getHtmlGlobalAttributes()) {
            String lower = a.toLowerCase(java.util.Locale.ROOT);
            if (globalNames.add(lower)) {
                boolean isBool = isHtmlBooleanAttribute(a);
                String insert = isBool ? a : a + "=\"\"";
                int cursorOffset = isBool ? 0 : a.length() + 2;
                CompletionItem gItem = new CompletionItem(a, insert, "", CompletionItem.Type.ATTRIBUTE, cursorOffset);
                CompletionPresentationNormalizer.applyKind(gItem, "html.globalAttribute");
                if (spec != null && spec.isDeprecatedAttribute(lower)) {
                    gItem.setProximityBoost(-1000);
                    gItem.setSortScore(-1000);
                } else if (lower.startsWith("aria-")) {
                    gItem.setProximityBoost(20);
                    gItem.setSortScore(20);
                } else {
                    gItem.setProximityBoost(50);
                    gItem.setSortScore(50);
                }
                String gDoc = com.cocode.vcode.ide.core.language.html.HtmlDocumentationProvider.getAttributeMarkdown(null, a);
                if (gDoc == null || gDoc.isEmpty()) {
                    gDoc = StreamingCompletionReader.getLazyDocumentation("html_attr", a);
                }
                if (gDoc != null && !gDoc.isEmpty()) {
                    gItem.setDocumentation(gDoc);
                }
                globals.add(gItem);
            }
        }
        CACHED_GLOBAL_ATTRS = globals;

        List<CompletionItem> prefixes = new ArrayList<>();
        for (String p : StaticCompletionLoader.getHtmlGlobalAttributePrefixes()) {
            CompletionItem pfxItem = new CompletionItem(p, p + "=\"\"", "", CompletionItem.Type.ATTRIBUTE, p.length() + 2);
            CompletionPresentationNormalizer.applyKind(pfxItem, "html.globalAttribute");
            pfxItem.setDocumentation("Custom or ARIA HTML attribute prefix (" + p + ")");
            prefixes.add(pfxItem);
        }
        CACHED_GLOBAL_PREFIXES = prefixes;
    }

    /**
     * Build the static completion list for the cursor's current
     * position.
     *
     * <p>For {@link Position#TAG_NAME}: one
     * {@link CompletionItem} per tag from
     * {@link StaticCompletionLoader#getHtmlTags()}, with the
     * tag's snippet applied through
     * TextMate snippet parsing.
     */
    public static List<CompletionItem> buildCompletions(Position position, String source, int cursor) {
        if (position == Position.NONE || position == Position.CLOSING_TAG) return new ArrayList<>();
        initHtmlCaches();
        if (position == Position.TAG_NAME) {
            return new ArrayList<>(CACHED_TAG_COMPLETIONS);
        }
        if (position == Position.ATTRIBUTE_NAME) {
            List<CompletionItem> out = new ArrayList<>();
            // resolve the tag, merge its attributes with
            // global attrs/prefixes, exclude attributes already
            // present on this tag instance.
            String tag = resolveOpenTagName(source, cursor);
            java.util.Set<String> alreadyPresent = collectAttributesOnTag(source, cursor);
            java.util.Set<String> seen = new java.util.HashSet<>(alreadyPresent);
            if (tag != null) {
                List<CompletionItem> tagAttrs = CACHED_TAG_ATTRS.get(tag.toLowerCase());
                if (tagAttrs != null) {
                    for (CompletionItem ci : tagAttrs) {
                        if (seen.add(ci.getLabel().toLowerCase())) {
                            out.add(ci);
                        }
                    }
                }
            }
            // Global attributes.
            for (CompletionItem ci : CACHED_GLOBAL_ATTRS) {
                if (seen.add(ci.getLabel().toLowerCase())) {
                    out.add(ci);
                }
            }
            // Prefix-only — emit the prefix as a completion so the
            // user can type `data-` and the editor expands to
            // `data-` with a value placeholder.
            for (CompletionItem ci : CACHED_GLOBAL_PREFIXES) {
                if (seen.add(ci.getLabel().toLowerCase())) {
                    out.add(ci);
                }
            }
            return out;
        }
        return new ArrayList<>();
    }

    /**
     * Walk the open tag's attribute list and return the set of
     * attribute names already present (so we don't suggest
     * duplicates). Returns an empty set if no attributes are
     * present.
     */
    private static java.util.Set<String> collectAttributesOnTag(String source, int cursor) {
        java.util.Set<String> out = new java.util.HashSet<>();
        if (source == null) return out;
        int lastLt = -1;
        for (int i = cursor - 1; i >= 0; i--) {
            char c = source.charAt(i);
            if (c == '<') {
                lastLt = i;
                break;
            }
            if (c == '>') return out;
        }
        if (lastLt < 0) return out;

        // Find the tag name
        int nameEnd = lastLt + 1;
        if (nameEnd < source.length() && (source.charAt(nameEnd) == '/' || source.charAt(nameEnd) == '!')) {
            return out;
        }
        while (nameEnd < source.length()) {
            char c = source.charAt(nameEnd);
            if (Character.isWhitespace(c) || c == '/' || c == '>') break;
            nameEnd++;
        }

        // Find the tag end (first unquoted '>')
        int tagEnd = source.length();
        boolean inQuote = false;
        char q = 0;
        for (int j = nameEnd; j < source.length(); j++) {
            char c = source.charAt(j);
            if (inQuote) {
                if (c == q) inQuote = false;
            } else {
                if (c == '"' || c == '\'') {
                    inQuote = true;
                    q = c;
                } else if (c == '>') {
                    tagEnd = j;
                    break;
                } else if (c == '<') {
                    tagEnd = j;
                    break;
                }
            }
        }

        int i = nameEnd;
        while (i < tagEnd) {
            while (i < tagEnd && Character.isWhitespace(source.charAt(i))) i++;
            if (i >= tagEnd || source.charAt(i) == '>' || source.charAt(i) == '/') break;

            int attrStart = i;
            while (i < tagEnd) {
                char c = source.charAt(i);
                if (Character.isWhitespace(c) || c == '=' || c == '>' || c == '/') break;
                i++;
            }
            int attrEnd = i;
            String attrName = source.substring(attrStart, attrEnd);

            // Skip past '=' and value
            while (i < tagEnd && (Character.isWhitespace(source.charAt(i)) || source.charAt(i) == '='))
                i++;
            if (i < tagEnd && (source.charAt(i) == '"' || source.charAt(i) == '\'')) {
                char quote = source.charAt(i);
                i++;
                while (i < tagEnd && source.charAt(i) != quote) i++;
                if (i < tagEnd) i++;
            } else {
                while (i < tagEnd && !Character.isWhitespace(source.charAt(i)) && source.charAt(i) != '>')
                    i++;
            }

            // If the cursor is currently inside or right at the end of this attribute name,
            // the user is currently typing/editing it — do not mark it as already present.
            if (cursor >= attrStart && cursor <= attrEnd) {
                continue;
            }
            if (!attrName.isEmpty()) {
                out.add(attrName.toLowerCase());
            }
        }
        return out;
    }

    public enum Position {
        TAG_NAME,
        ATTRIBUTE_NAME,
        CLOSING_TAG,
        NONE
    }
}
