package com.cocode.vcode.ide.core.lsp.servers;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Projects embedded CSS (<style>) and JS (<script>) regions from an HTML document
 * into virtual sub-documents with 1:1 coordinate alignment.
 *
 * <p>By replacing all host HTML regions with spaces (while strictly preserving newlines
 * and carriage returns), the virtual documents maintain identical byte lengths, line numbers,
 * and column offsets. Sub-servers can parse and lint these blocks directly without requiring
 * coordinate back-translation.</p>
 */
public final class HtmlEmbeddedProjector {

    private HtmlEmbeddedProjector() {
    }

    public static class EmbeddedRegion {
        public static final int TYPE_CSS = 1;
        public static final int TYPE_JS = 2;
        public static final int TYPE_JSON = 3;

        public final int type;
        public final int startOffset;
        public final int endOffset;
        public final String tag;
        public final boolean isModule;
        public final boolean isTypeScript;

        public EmbeddedRegion(int type, int startOffset, int endOffset, String tag) {
            this(type, startOffset, endOffset, tag, false, false);
        }

        public EmbeddedRegion(int type, int startOffset, int endOffset, String tag, boolean isModule) {
            this(type, startOffset, endOffset, tag, isModule, false);
        }

        public EmbeddedRegion(int type, int startOffset, int endOffset, String tag, boolean isModule, boolean isTypeScript) {
            this.type = type;
            this.startOffset = startOffset;
            this.endOffset = endOffset;
            this.tag = tag;
            this.isModule = isModule;
            this.isTypeScript = isTypeScript;
        }

        public boolean contains(int offset) {
            return offset >= startOffset && offset <= endOffset;
        }
    }

    /**
     * Finds all embedded <style> and non-external <script> blocks within the HTML source
     * using a single-pass scanner that preserves exact document order and skips HTML comments.
     */
    public static List<EmbeddedRegion> findEmbeddedRegions(String html) {
        if (html == null || html.isEmpty()) return Collections.emptyList();

        List<EmbeddedRegion> regions = new ArrayList<>();
        int len = html.length();
        int p = 0;

        while (p < len) {
            // 1. Skip HTML comments <!-- ... -->
            if (p + 3 < len && html.charAt(p) == '<' && html.charAt(p + 1) == '!'
                    && html.charAt(p + 2) == '-' && html.charAt(p + 3) == '-') {
                int commentEnd = html.indexOf("-->", p + 4);
                p = (commentEnd == -1) ? len : commentEnd + 3;
                continue;
            }

            // 2. Detect tag opening '<'
            if (html.charAt(p) == '<') {
                if (matchesTagStart(html, p, "script")) {
                    int openTagEnd = findTagEnd(html, p + 7);
                    if (openTagEnd == -1) {
                        break;
                    }
                    String openTag = html.substring(p, openTagEnd + 1);
                    if (!hasAttribute(openTag, "src") && isValidScriptType(openTag)) {
                        String scriptType = getAttributeValue(openTag, "type");
                        boolean isJson = isJsonScriptType(scriptType);
                        boolean isTs = !isJson && isTsScriptOpenTag(openTag);
                        boolean isModule = !isJson && scriptType != null && "module".equalsIgnoreCase(scriptType.trim());
                        int contentStart = openTagEnd + 1;
                        int closeTag = indexOfIgnoreCase(html, "</script", contentStart);
                        int contentEnd = (closeTag != -1) ? closeTag : len;
                        regions.add(new EmbeddedRegion(
                                isJson ? EmbeddedRegion.TYPE_JSON : EmbeddedRegion.TYPE_JS,
                                contentStart, contentEnd, "script", isModule, isTs));
                        if (closeTag != -1) {
                            int closeTagEnd = html.indexOf('>', closeTag + 8);
                            p = (closeTagEnd != -1) ? closeTagEnd + 1 : len;
                            continue;
                        } else {
                            p = len;
                            break;
                        }
                    } else {
                        // External script or non-JS template; skip past its closing tag if present
                        int closeTag = indexOfIgnoreCase(html, "</script", openTagEnd + 1);
                        if (closeTag != -1) {
                            int closeTagEnd = html.indexOf('>', closeTag + 8);
                            p = (closeTagEnd != -1) ? closeTagEnd + 1 : len;
                            continue;
                        } else {
                            p = openTagEnd + 1;
                            continue;
                        }
                    }
                } else if (matchesTagStart(html, p, "style")) {
                    int openTagEnd = findTagEnd(html, p + 6);
                    if (openTagEnd == -1) {
                        break;
                    }
                    String openTag = html.substring(p, openTagEnd + 1);
                    if (isValidStyleType(openTag)) {
                        int contentStart = openTagEnd + 1;
                        int closeTag = indexOfIgnoreCase(html, "</style", contentStart);
                        int contentEnd = (closeTag != -1) ? closeTag : len;
                        regions.add(new EmbeddedRegion(EmbeddedRegion.TYPE_CSS, contentStart, contentEnd, "style"));
                        if (closeTag != -1) {
                            int closeTagEnd = html.indexOf('>', closeTag + 7);
                            p = (closeTagEnd != -1) ? closeTagEnd + 1 : len;
                            continue;
                        } else {
                            p = len;
                            break;
                        }
                    } else {
                        int closeTag = indexOfIgnoreCase(html, "</style", openTagEnd + 1);
                        if (closeTag != -1) {
                            int closeTagEnd = html.indexOf('>', closeTag + 7);
                            p = (closeTagEnd != -1) ? closeTagEnd + 1 : len;
                            continue;
                        } else {
                            p = openTagEnd + 1;
                            continue;
                        }
                    }
                }
            }
            p++;
        }

        return regions;
    }

    private static boolean matchesTagStart(String html, int offset, String tag) {
        int tagLen = tag.length();
        if (offset + 1 + tagLen > html.length()) return false;
        for (int i = 0; i < tagLen; i++) {
            char c1 = html.charAt(offset + 1 + i);
            char c2 = tag.charAt(i);
            if (Character.toLowerCase(c1) != Character.toLowerCase(c2)) {
                return false;
            }
        }
        if (offset + 1 + tagLen < html.length()) {
            char next = html.charAt(offset + 1 + tagLen);
            return Character.isWhitespace(next) || next == '>' || next == '/';
        }
        return true;
    }

    private static int findTagEnd(String html, int startPos) {
        int len = html.length();
        boolean inSingleQuote = false;
        boolean inDoubleQuote = false;
        for (int i = startPos; i < len; i++) {
            char c = html.charAt(i);
            if (c == '\'' && !inDoubleQuote) {
                inSingleQuote = !inSingleQuote;
            } else if (c == '"' && !inSingleQuote) {
                inDoubleQuote = !inDoubleQuote;
            } else if (c == '>' && !inSingleQuote && !inDoubleQuote) {
                return i;
            }
        }
        return -1;
    }

    private static boolean hasAttribute(String tagStr, String attrName) {
        String val = getAttributeValue(tagStr, attrName);
        if (val != null) return true;
        // Check for boolean attribute without equals sign (e.g. async, defer)
        return containsAttributeName(tagStr, attrName);
    }

    private static boolean containsAttributeName(String tagStr, String attrName) {
        if (tagStr == null || attrName == null) return false;
        int len = tagStr.length();
        int nameLen = attrName.length();
        int i = 0;
        while (i < len) {
            int idx = indexOfIgnoreCase(tagStr, attrName, i);
            if (idx == -1) break;
            boolean leftOk = (idx == 0 || Character.isWhitespace(tagStr.charAt(idx - 1)));
            int end = idx + nameLen;
            boolean rightOk = (end >= len || Character.isWhitespace(tagStr.charAt(end))
                    || tagStr.charAt(end) == '=' || tagStr.charAt(end) == '>' || tagStr.charAt(end) == '/');
            if (leftOk && rightOk) {
                return true;
            }
            i = end;
        }
        return false;
    }

    private static String getAttributeValue(String tagStr, String attrName) {
        if (tagStr == null || attrName == null) return null;
        int len = tagStr.length();
        int nameLen = attrName.length();
        int i = 0;
        while (i < len) {
            int idx = indexOfIgnoreCase(tagStr, attrName, i);
            if (idx == -1) break;
            boolean leftOk = (idx == 0 || Character.isWhitespace(tagStr.charAt(idx - 1)));
            int end = idx + nameLen;
            int p = end;
            while (p < len && Character.isWhitespace(tagStr.charAt(p))) p++;
            if (leftOk && p < len && tagStr.charAt(p) == '=') {
                p++;
                while (p < len && Character.isWhitespace(tagStr.charAt(p))) p++;
                if (p < len) {
                    char quote = tagStr.charAt(p);
                    if (quote == '"' || quote == '\'') {
                        int valStart = p + 1;
                        int valEnd = tagStr.indexOf(quote, valStart);
                        if (valEnd == -1) valEnd = len;
                        return tagStr.substring(valStart, valEnd);
                    } else {
                        int valStart = p;
                        int valEnd = p;
                        while (valEnd < len && !Character.isWhitespace(tagStr.charAt(valEnd)) && tagStr.charAt(valEnd) != '>') {
                            valEnd++;
                        }
                        return tagStr.substring(valStart, valEnd);
                    }
                }
            }
            i = end;
        }
        return null;
    }

    private static boolean isValidScriptType(String openTag) {
        if (isTsScriptOpenTag(openTag)) return true;
        String type = getAttributeValue(openTag, "type");
        if (type == null) return true;
        type = type.trim().toLowerCase();
        if (type.isEmpty()) return true;
        return type.equals("text/javascript")
                || type.equals("application/javascript")
                || type.equals("text/ecmascript")
                || type.equals("application/ecmascript")
                || type.equals("javascript")
                || type.equals("module")
                || isJsonScriptType(type);
    }

    private static boolean isTsScriptOpenTag(String openTag) {
        String lang = getAttributeValue(openTag, "lang");
        if (lang != null) {
            String l = lang.trim().toLowerCase();
            if ("ts".equals(l) || "tsx".equals(l) || "typescript".equals(l)) {
                return true;
            }
        }
        String type = getAttributeValue(openTag, "type");
        if (type != null) {
            String t = type.trim().toLowerCase();
            if ("text/typescript".equals(t) || "application/typescript".equals(t)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isJsonScriptType(@Nullable String rawType) {
        if (rawType == null) return false;
        String type = rawType.trim().toLowerCase();
        return type.equals("application/json")
                || type.equals("application/ld+json")
                || type.equals("importmap")
                || type.equals("speculationrules");
    }

    private static boolean isValidStyleType(String openTag) {
        String type = getAttributeValue(openTag, "type");
        if (type == null) return true;
        type = type.trim().toLowerCase();
        if (type.isEmpty()) return true;
        return type.equals("text/css");
    }

    private static int indexOfIgnoreCase(String src, String target, int fromIndex) {
        if (src == null || target == null) return -1;
        int targetLen = target.length();
        int max = src.length() - targetLen;
        for (int i = Math.max(0, fromIndex); i <= max; i++) {
            if (src.regionMatches(true, i, target, 0, targetLen)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Projects HTML source into a space-padded virtual string for the requested embedded region.
     * When projecting JavaScript (TYPE_JS) for a classic (non-module) &lt;script&gt; region,
     * copies the character bodies of ALL inline classic &lt;script&gt; regions (without src and
     * without type="module") into the whitespace-masked buffer at their exact host offsets,
     * while masking HTML markup and &lt;style&gt; regions with ' ' (preserving \n and \r).
     *
     * @param html source HTML text
     * @param region specific embedded region
     * @return projected virtual document string
     */
    @Nullable
    public static String projectVirtualText(@Nullable String html, @Nullable EmbeddedRegion region) {
        if (region == null) return null;
        if (html != null && !html.isEmpty()) {
            if (region.type == EmbeddedRegion.TYPE_JS && !region.isModule) {
                List<EmbeddedRegion> docRegions = findEmbeddedRegions(html);
                List<EmbeddedRegion> classicScripts = new ArrayList<>();
                for (EmbeddedRegion r : docRegions) {
                    if (r.type == EmbeddedRegion.TYPE_JS && !r.isModule) {
                        classicScripts.add(r);
                    }
                }
                if (!classicScripts.isEmpty()) {
                    return projectVirtualText(html, classicScripts, EmbeddedRegion.TYPE_JS);
                }
            } else if (region.type == EmbeddedRegion.TYPE_CSS) {
                List<EmbeddedRegion> docRegions = findEmbeddedRegions(html);
                List<EmbeddedRegion> allCss = new ArrayList<>();
                for (EmbeddedRegion r : docRegions) {
                    if (r.type == EmbeddedRegion.TYPE_CSS) {
                        allCss.add(r);
                    }
                }
                if (!allCss.isEmpty()) {
                    return projectVirtualText(html, allCss, EmbeddedRegion.TYPE_CSS);
                }
            }
        }
        return projectVirtualText(html, Collections.singletonList(region), region.type);
    }

    /**
     * Projects HTML source into a space-padded virtual string for the requested embedded type.
     * All characters outside the requested embedded blocks are replaced with whitespace (' '),
     * preserving all newlines (\n and \r) to maintain 1:1 line and column coordinate alignment.
     * When projecting JavaScript (TYPE_JS) for classic scripts, copies the character bodies of
     * ALL inline classic &lt;script&gt; regions (without src and without type="module").
     *
     * @param html source HTML text
     * @param regions detected embedded regions (style/script)
     * @param targetType EmbeddedRegion.TYPE_CSS or EmbeddedRegion.TYPE_JS
     * @return projected virtual document string, or null if no regions of the target type exist
     */
    @Nullable
    public static String projectVirtualText(@Nullable String html, @Nullable List<EmbeddedRegion> regions, int targetType) {
        return projectVirtualText(html, regions, targetType, null);
    }

    /**
     * Projects HTML source into a space-padded virtual string for the requested embedded type,
     * preserving 1:1 line, column, and UTF-16 offset alignment.
     *
     * <p>For classic JS regions, performs offset-preserving lexical balance repair on sibling
     * (non-active) blocks so an unclosed quote, block comment, or delimiter in an earlier
     * {@code <script>} cannot swallow or corrupt completions inside {@code activeRegion}.
     */
    @Nullable
    public static String projectVirtualText(@Nullable String html,
                                            @Nullable List<EmbeddedRegion> regions,
                                            int targetType,
                                            @Nullable EmbeddedRegion activeRegion) {
        if (html == null || html.isEmpty()) return null;
        char[] mask = new char[html.length()];
        for (int i = 0; i < html.length(); i++) {
            char c = html.charAt(i);
            mask[i] = (c == '\n' || c == '\r') ? c : ' ';
        }

        boolean hasRegion = false;
        if (regions != null) {
            boolean hasClassicScript = false;
            boolean hasCss = false;
            if (targetType == EmbeddedRegion.TYPE_JS) {
                for (EmbeddedRegion r : regions) {
                    if (r.type == EmbeddedRegion.TYPE_JS && !r.isModule) {
                        hasClassicScript = true;
                        break;
                    }
                }
            } else if (targetType == EmbeddedRegion.TYPE_CSS) {
                for (EmbeddedRegion r : regions) {
                    if (r.type == EmbeddedRegion.TYPE_CSS) {
                        hasCss = true;
                        break;
                    }
                }
            }

            List<EmbeddedRegion> effectiveRegions = regions;
            if (targetType == EmbeddedRegion.TYPE_JS && hasClassicScript) {
                List<EmbeddedRegion> docRegions = findEmbeddedRegions(html);
                List<EmbeddedRegion> allClassic = new ArrayList<>();
                for (EmbeddedRegion r : docRegions) {
                    if (r.type == EmbeddedRegion.TYPE_JS && !r.isModule) {
                        allClassic.add(r);
                    }
                }
                if (!allClassic.isEmpty()) {
                    effectiveRegions = allClassic;
                }
            } else if (targetType == EmbeddedRegion.TYPE_CSS && hasCss) {
                List<EmbeddedRegion> docRegions = findEmbeddedRegions(html);
                List<EmbeddedRegion> allCss = new ArrayList<>();
                for (EmbeddedRegion r : docRegions) {
                    if (r.type == EmbeddedRegion.TYPE_CSS) {
                        allCss.add(r);
                    }
                }
                if (!allCss.isEmpty()) {
                    effectiveRegions = allCss;
                }
            }

            int count = effectiveRegions.size();
            for (int ri = 0; ri < count; ri++) {
                EmbeddedRegion r = effectiveRegions.get(ri);
                if (r.type != targetType) continue;

                int s = Math.max(0, Math.min(r.startOffset, html.length()));
                int e = Math.max(s, Math.min(r.endOffset, html.length()));
                boolean isActive = activeRegion != null
                        && r.startOffset == activeRegion.startOffset
                        && r.endOffset == activeRegion.endOffset;

                if (targetType == EmbeddedRegion.TYPE_JS && !r.isModule && !isActive && count > 1) {
                    // Find start of next projected classic JS region to measure available blank gap.
                    int nextStart = mask.length;
                    for (int nj = ri + 1; nj < count; nj++) {
                        EmbeddedRegion next = effectiveRegions.get(nj);
                        if (next.type == EmbeddedRegion.TYPE_JS && !next.isModule) {
                            nextStart = Math.max(e, Math.min(next.startOffset, mask.length));
                            break;
                        }
                    }

                    String repair = computeClosingRepair(html, s, e);
                    if (repair == null || !writeRepairIntoGap(mask, e, nextStart, repair)) {
                        // Unrecoverable imbalance in this sibling block: keep it blanked so it cannot
                        // swallow or corrupt completions in the active script block.
                        continue;
                    }
                    for (int k = s; k < e; k++) {
                        mask[k] = html.charAt(k);
                    }
                    hasRegion = true;
                    continue;
                }

                for (int k = s; k < e; k++) {
                    mask[k] = html.charAt(k);
                }
                if (s <= e) {
                    hasRegion = true;
                }

                // For classic scripts, write ';' right at r.endOffset (pointing to '<' of </script>),
                // strictly outside the script body [r.startOffset, r.endOffset), to prevent ASI / statement bleed
                // across multi-script blocks without shifting a single line, column, or UTF-16 index.
                if (targetType == EmbeddedRegion.TYPE_JS && !r.isModule) {
                    if (r.endOffset < mask.length && mask[r.endOffset] == ' ') {
                        mask[r.endOffset] = ';';
                    }
                }
            }
        }
        return hasRegion ? new String(mask) : null;
    }

    private static final int MAX_REPAIR_DELIMITERS = 8;

    /**
     * Scans a classic JS region for unclosed block comments, strings, template literals,
     * and up to {@value #MAX_REPAIR_DELIMITERS} unclosed delimiters ({@code {}, (), []}).
     * Returns the minimal closing sequence ending with {@code ';'}, or {@code null} if
     * the imbalance exceeds the repair cap.
     */
    @Nullable
    private static String computeClosingRepair(@NonNull String html, int start, int end) {
        char[] stack = new char[MAX_REPAIR_DELIMITERS];
        int top = 0;
        boolean inLineComment = false;
        boolean inBlockComment = false;
        char inQuote = 0;
        boolean escaped = false;

        for (int i = start; i < end; i++) {
            char c = html.charAt(i);
            if (inLineComment) {
                if (c == '\n' || c == '\r') {
                    inLineComment = false;
                }
                continue;
            }
            if (inBlockComment) {
                if (c == '*' && i + 1 < end && html.charAt(i + 1) == '/') {
                    inBlockComment = false;
                    i++;
                }
                continue;
            }
            if (inQuote != 0) {
                if (escaped) {
                    escaped = false;
                    continue;
                }
                if (c == '\\') {
                    escaped = true;
                    continue;
                }
                if (c == inQuote) {
                    inQuote = 0;
                }
                continue;
            }

            if (c == '/' && i + 1 < end) {
                char next = html.charAt(i + 1);
                if (next == '/') {
                    inLineComment = true;
                    i++;
                    continue;
                }
                if (next == '*') {
                    inBlockComment = true;
                    i++;
                    continue;
                }
            }
            if (c == '\'' || c == '"' || c == '`') {
                inQuote = c;
                continue;
            }
            if (c == '{' || c == '(' || c == '[') {
                if (top >= MAX_REPAIR_DELIMITERS) {
                    return null;
                }
                stack[top++] = c;
            } else if (c == '}' || c == ')' || c == ']') {
                if (top > 0) {
                    char expected = (stack[top - 1] == '{') ? '}' : (stack[top - 1] == '(' ? ')' : ']');
                    if (c == expected) {
                        top--;
                    }
                }
            }
        }

        if (!inBlockComment && inQuote == 0 && top == 0) {
            return ";";
        }
        StringBuilder sb = new StringBuilder(top + 4);
        if (inBlockComment) {
            sb.append("*/");
        }
        if (inQuote != 0) {
            sb.append(inQuote);
        }
        for (int i = top - 1; i >= 0; i--) {
            char open = stack[i];
            sb.append(open == '{' ? '}' : (open == '(' ? ')' : ']'));
        }
        sb.append(';');
        return sb.toString();
    }

    /**
     * Writes {@code repair} into blank {@code ' '} slots in {@code mask[gapStart..gapEnd)}
     * without overwriting newlines or carriage returns. Returns {@code false} (with no
     * partial mutation) if there are not enough free spaces in the gap.
     */
    private static boolean writeRepairIntoGap(char[] mask, int gapStart, int gapEnd, @NonNull String repair) {
        int needed = repair.length();
        int available = 0;
        for (int i = gapStart; i < gapEnd && available < needed; i++) {
            if (mask[i] == ' ') {
                available++;
            }
        }
        if (available < needed) {
            return false;
        }
        int written = 0;
        for (int i = gapStart; i < gapEnd && written < needed; i++) {
            if (mask[i] == ' ') {
                mask[i] = repair.charAt(written++);
            }
        }
        return true;
    }

    /**
     * Builds a virtual CSS TextSnapshot where all characters outside <style> blocks are replaced
     * with whitespace, preserving line and column coordinates 1:1.
     */
    @Nullable
    public static TextSnapshot createVirtualCssSnapshot(@NonNull TextSnapshot htmlSnapshot, @Nullable List<EmbeddedRegion> regions) {
        String virtualText = projectVirtualText(htmlSnapshot.getText(), regions, EmbeddedRegion.TYPE_CSS);
        if (virtualText == null) return null;
        String hostUri = htmlSnapshot.getHostUri();
        return new TextSnapshot(hostUri + "#vcode-embedded.css", hostUri, htmlSnapshot.getVersion(), "css", virtualText, null);
    }

    /**
     * Builds a virtual JS TextSnapshot where all characters outside <script> blocks are replaced
     * with whitespace, preserving line and column coordinates 1:1.
     */
    @Nullable
    public static TextSnapshot createVirtualJsSnapshot(@NonNull TextSnapshot htmlSnapshot, @Nullable List<EmbeddedRegion> regions) {
        String virtualText = projectVirtualText(htmlSnapshot.getText(), regions, EmbeddedRegion.TYPE_JS);
        if (virtualText == null) return null;
        String hostUri = htmlSnapshot.getHostUri();
        return new TextSnapshot(hostUri + "#vcode-embedded.js", hostUri, htmlSnapshot.getVersion(), "javascript", virtualText, null);
    }

    /**
     * Builds a virtual JS TextSnapshot scoped to the active region: classic scripts share
     * all inline classic &lt;script&gt; blocks, while module scripts stay isolated to {@code activeRegion}.
     */
    @Nullable
    public static TextSnapshot createVirtualJsSnapshot(@NonNull TextSnapshot htmlSnapshot,
                                                       @Nullable List<EmbeddedRegion> regions,
                                                       @Nullable EmbeddedRegion activeRegion) {
        if (activeRegion != null && activeRegion.isModule) {
            String virtualText = projectVirtualText(htmlSnapshot.getText(), activeRegion);
            if (virtualText == null) return null;
            String hostUri = htmlSnapshot.getHostUri();
            return new TextSnapshot(
                    hostUri + "#vcode-embedded-module-" + activeRegion.startOffset + ".js",
                    hostUri,
                    htmlSnapshot.getVersion(),
                    "javascript",
                    virtualText,
                    null);
        }
        return createVirtualJsSnapshot(htmlSnapshot, regions);
    }

    /**
     * Builds a virtual JSON TextSnapshot for an embedded &lt;script type="application/json"&gt; region.
     */
    @Nullable
    public static TextSnapshot createVirtualJsonSnapshot(@NonNull TextSnapshot htmlSnapshot,
                                                         @Nullable EmbeddedRegion jsonRegion) {
        if (jsonRegion == null || jsonRegion.type != EmbeddedRegion.TYPE_JSON) return null;
        String virtualText = projectVirtualText(htmlSnapshot.getText(), jsonRegion);
        if (virtualText == null) return null;
        String hostUri = htmlSnapshot.getHostUri();
        return new TextSnapshot(
                hostUri + "#vcode-embedded-" + jsonRegion.startOffset + ".json",
                hostUri,
                htmlSnapshot.getVersion(),
                "json",
                virtualText,
                null);
    }

    /**
     * Returns the embedded region enclosing the given flat offset, or null if outside.
     */
    public static EmbeddedRegion getRegionAt(List<EmbeddedRegion> regions, int offset) {
        if (regions == null || offset < 0) return null;
        for (EmbeddedRegion r : regions) {
            if (r.contains(offset)) {
                return r;
            }
        }
        return null;
    }

    /**
     * Validates whether a problem offset falls strictly inside an embedded region of the specified type.
     */
    public static boolean isInsideRegion(Problem problem, TextSnapshot doc, List<EmbeddedRegion> regions, int type) {
        if (problem == null || doc == null || regions == null) return false;
        int line = problem.getLine() - 1;
        int col = problem.getColumn() - 1;
        int offset = doc.toOffset(new LspPosition(line, col));
        if (offset < 0) return false;
        for (EmbeddedRegion r : regions) {
            if (r.type == type && r.contains(offset)) {
                return true;
            }
        }
        return false;
    }
}
