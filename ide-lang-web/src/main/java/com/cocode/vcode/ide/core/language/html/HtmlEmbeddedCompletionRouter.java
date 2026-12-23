package com.cocode.vcode.ide.core.language.html;

import com.cocode.vcode.ide.core.language.api.CompletionRanker;
import com.cocode.vcode.ide.core.language.api.SymbolSyntaxUtils;
import com.cocode.vcode.ide.core.language.css.CssAutoCompleteEngine;
import com.cocode.vcode.ide.core.language.js.CompletionRequestContext;
import com.cocode.vcode.ide.core.language.js.JsAutoCompleteEngine;
import com.cocode.vcode.ide.core.language.js.JsSymbolIndexExtractor;
import com.cocode.vcode.ide.core.language.js.LinkedScriptSource;
import com.cocode.vcode.ide.core.language.ts.TsAutoCompleteEngine;
import com.cocode.vcode.ide.core.language.treesitter.CstContextResolver;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.presentation.CompletionPresentationNormalizer;
import com.cocode.vcode.ide.core.platform.PlatformFileOps;
import com.cocode.vcode.ide.core.lsp.servers.HtmlEmbeddedProjector;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.utils.ColorParser;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Coordinates embedded {@code <style>}, {@code <script>}, inline {@code style="..."},
 * and inline {@code on*="..."} completion delegation for {@link HtmlAutoCompleteEngine},
 * including linked stylesheet/script symbol caching.
 */
public final class HtmlEmbeddedCompletionRouter {

    private final CssAutoCompleteEngine cssEngine;
    private final JsAutoCompleteEngine jsEngine;
    private TsAutoCompleteEngine tsEngine;
    private File currentFile;

    private final List<CompletionItem> cachedHtmlClassItems = new ArrayList<>();
    private final List<CompletionItem> cachedHtmlIdItems = new ArrayList<>();
    private final List<CompletionItem> cachedHtmlCssVariables = new ArrayList<>();
    private int lastHtmlSelectorsHash = 0;

    private final List<CompletionItem> cachedHtmlJsSymbols = new ArrayList<>();
    private final List<LinkedScriptSource> cachedLinkedScripts = new ArrayList<>();
    private int cachedLinkedScriptsFingerprint = 0;
    private int lastHtmlJsHash = 0;
    private String lastHtmlJsPath = null;

    public HtmlEmbeddedCompletionRouter(CssAutoCompleteEngine cssEngine, JsAutoCompleteEngine jsEngine) {
        this.cssEngine = cssEngine;
        this.jsEngine = jsEngine;
    }

    public void setCurrentFile(@Nullable File file) {
        this.currentFile = file;
        this.lastHtmlSelectorsHash = 0;
        this.lastHtmlJsHash = 0;
        this.cachedLinkedScripts.clear();
        this.cachedLinkedScriptsFingerprint = 0;
        cssEngine.setCurrentFile(file);
        jsEngine.setCurrentFile(file);
        if (tsEngine != null) {
            tsEngine.setCurrentFile(file);
            tsEngine.setScopedHtmlSymbols(null);
            tsEngine.setScopedHtmlIdsAndClasses(null, null);
            tsEngine.setClassicScriptMode(false);
        }
        cssEngine.setScopedHtmlSelectors(null, null);
        cssEngine.setScopedCustomProperties(null);
        jsEngine.setScopedHtmlSymbols(null);
        jsEngine.setScopedHtmlIdsAndClasses(null, null);
        jsEngine.setClassicScriptMode(false);
    }

    @Nullable
    public List<CompletionItem> tryEmbeddedRegionCompletions(String fullText,
                                                             int cursorPos,
                                                             String lineBefore,
                                                             @Nullable CstLease lease) {
        List<HtmlEmbeddedProjector.EmbeddedRegion> embeddedRegions = HtmlEmbeddedProjector.findEmbeddedRegions(fullText);
        HtmlEmbeddedProjector.EmbeddedRegion activeRegion = HtmlEmbeddedProjector.getRegionAt(embeddedRegions, cursorPos);
        if (activeRegion == null && lease != null) {
            String cstTag = CstContextResolver.findEmbeddedElementTagFromLease(lease, fullText, cursorPos);
            if ("style".equals(cstTag)) {
                activeRegion = findFallbackEmbeddedRegion(fullText, cursorPos, "style", HtmlEmbeddedProjector.EmbeddedRegion.TYPE_CSS);
            } else if ("script".equals(cstTag)) {
                activeRegion = findFallbackEmbeddedRegion(fullText, cursorPos, "script", HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS);
            }
        }
        if (activeRegion == null || isTypingRawBlockCloseTag(lineBefore, activeRegion.tag)) {
            return null;
        }

        ensureHtmlSelectorsResolved(fullText);
        ensureHtmlJsSymbolsResolved(fullText);

        if (activeRegion.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_CSS) {
            String vCss = HtmlEmbeddedProjector.projectVirtualText(fullText, embeddedRegions, HtmlEmbeddedProjector.EmbeddedRegion.TYPE_CSS);
            if (vCss == null) {
                vCss = HtmlEmbeddedProjector.projectVirtualText(fullText, activeRegion);
            }
            if (vCss != null) {
                cssEngine.setScopedHtmlSelectors(cachedHtmlClassItems, cachedHtmlIdItems);
                if (!cachedHtmlCssVariables.isEmpty()) {
                    cssEngine.setScopedCustomProperties(cachedHtmlCssVariables);
                }
                return cssEngine.getSuggestions(vCss, cursorPos);
            }
        } else if (activeRegion.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS) {
            String vJs = activeRegion.isModule
                    ? HtmlEmbeddedProjector.projectVirtualText(fullText, activeRegion)
                    : HtmlEmbeddedProjector.projectVirtualText(fullText, embeddedRegions, HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS, activeRegion);
            if (vJs == null) {
                vJs = HtmlEmbeddedProjector.projectVirtualText(fullText, activeRegion);
            }
            if (vJs != null) {
                CompletionRequestContext reqCtx = buildEmbeddedJsContext(fullText, !activeRegion.isModule, null, 0);
                if (activeRegion.isTypeScript) {
                    return getOrCreateTsEngine().getSuggestions(vJs, cursorPos, reqCtx);
                }
                return jsEngine.getSuggestions(vJs, cursorPos, reqCtx);
            }
        }
        return null;
    }

    private TsAutoCompleteEngine getOrCreateTsEngine() {
        if (tsEngine == null) {
            tsEngine = new TsAutoCompleteEngine();
            tsEngine.setCurrentFile(currentFile);
        }
        return tsEngine;
    }

    @Nullable
    public List<CompletionItem> tryInlineAttributeDelegation(String fullText, HtmlTagParser.HtmlContext ctx) {
        if (!ctx.isInsideOpenTag || !ctx.isInsideAttributeValue || ctx.currentAttributeName == null) {
            return null;
        }
        String attrName = ctx.currentAttributeName;
        if ("style".equals(attrName)) {
            String typedValue = ctx.currentAttributeValue != null ? ctx.currentAttributeValue : "";
            ensureHtmlSelectorsResolved(fullText);
            cssEngine.setScopedHtmlSelectors(cachedHtmlClassItems, cachedHtmlIdItems);
            if (!cachedHtmlCssVariables.isEmpty()) {
                cssEngine.setScopedCustomProperties(cachedHtmlCssVariables);
            }
            return cssEngine.getSuggestions(typedValue, typedValue.length(), true);
        }
        if (attrName.startsWith("on")) {
            String typedValue = ctx.currentAttributeValue != null ? ctx.currentAttributeValue : "";
            ensureHtmlSelectorsResolved(fullText);
            ensureHtmlJsSymbolsResolved(fullText);
            CompletionRequestContext reqCtx = new CompletionRequestContext.Builder()
                    .currentFile(currentFile)
                    .classicScriptMode(true)
                    .scopedHtmlSymbols(new ArrayList<>(cachedHtmlJsSymbols))
                    .scopedHtmlIds(new ArrayList<>(cachedHtmlIdItems))
                    .scopedHtmlClasses(new ArrayList<>(cachedHtmlClassItems))
                    .linkedScripts(new ArrayList<>(cachedLinkedScripts))
                    .linkedScriptsFingerprint(cachedLinkedScriptsFingerprint)
                    .build();
            List<CompletionItem> jsItems = new ArrayList<>(jsEngine.getSuggestions(typedValue, typedValue.length(), reqCtx));
            // Do not pollute dot-member accesses inside inline event handlers (e.g. onclick="fn(event.|)")
            // with HTML element IDs.
            if (isDotMemberContext(typedValue)) {
                return jsItems;
            }
            String eventWord = extractTailWord(typedValue);
            Set<String> seen = new HashSet<>();
            for (CompletionItem ci : jsItems) {
                seen.add(ci.getLabel());
            }
            List<CompletionItem> idCandidates = new ArrayList<>();
            for (CompletionItem idItem : cachedHtmlIdItems) {
                if (seen.add(idItem.getLabel())) {
                    CompletionItem copy = new CompletionItem(idItem.getLabel(), idItem.getEffectiveInsertText(),
                            "", CompletionItem.Type.VALUE, 0);
                    CompletionPresentationNormalizer.applyOrigin(copy, null, "#" + idItem.getLabel());
                    copy.setReplaceLength(eventWord.length());
                    copy.setProximityBoost(95);
                    idCandidates.add(copy);
                }
            }
            if (!idCandidates.isEmpty()) {
                jsItems.addAll(CompletionRanker.filterAndRank(idCandidates, eventWord));
            }
            return jsItems;
        }
        return null;
    }

    public List<CompletionItem> getCachedHtmlClassItems(String fullText) {
        ensureHtmlSelectorsResolved(fullText);
        return cachedHtmlClassItems;
    }

    public List<CompletionItem> getCachedHtmlIdItems(String fullText) {
        ensureHtmlSelectorsResolved(fullText);
        return cachedHtmlIdItems;
    }

    public CompletionRequestContext buildEmbeddedJsContext(String fullText,
                                                           boolean classicScriptMode,
                                                           @Nullable String normalizedUri,
                                                           int docVersion) {
        ensureHtmlSelectorsResolved(fullText);
        if (classicScriptMode) {
            ensureHtmlJsSymbolsResolved(fullText);
        }
        return new CompletionRequestContext.Builder()
                .normalizedUri(normalizedUri)
                .docVersion(docVersion)
                .currentFile(currentFile)
                .classicScriptMode(classicScriptMode)
                .scopedHtmlSymbols(classicScriptMode ? new ArrayList<>(cachedHtmlJsSymbols) : Collections.emptyList())
                .scopedHtmlIds(new ArrayList<>(cachedHtmlIdItems))
                .scopedHtmlClasses(new ArrayList<>(cachedHtmlClassItems))
                .linkedScripts(classicScriptMode ? new ArrayList<>(cachedLinkedScripts) : Collections.emptyList())
                .linkedScriptsFingerprint(classicScriptMode ? cachedLinkedScriptsFingerprint : 0)
                .embeddedRegion(true)
                .build();
    }

    public void ensureHtmlSelectorsResolved(String fullText) {
        if (fullText == null) {
            return;
        }
        int docHash = fullText.hashCode();
        if (docHash == lastHtmlSelectorsHash) {
            return;
        }
        lastHtmlSelectorsHash = docHash;
        cachedHtmlClassItems.clear();
        cachedHtmlIdItems.clear();
        cachedHtmlCssVariables.clear();

        Map<String, String> classOrigins = new LinkedHashMap<>();
        Map<String, String> idOrigins = new LinkedHashMap<>();
        Map<String, String> varOrigins = new LinkedHashMap<>();
        Set<String> visitedFiles = new HashSet<>();

        List<File> linkedFiles = extractLinkedCssFiles(fullText, currentFile);
        for (File linkedFile : linkedFiles) {
            String fileName = linkedFile.getName();
            Set<String> fClasses = new LinkedHashSet<>();
            Set<String> fIds = new LinkedHashSet<>();
            Map<String, String> fVars = new LinkedHashMap<>();
            WorkspaceIndex.getInstance().collectCssSelectorsRecursively(linkedFile, fClasses, fIds, fVars, visitedFiles);
            for (String c : fClasses) {
                if (!classOrigins.containsKey(c)) {
                    classOrigins.put(c, fileName);
                }
            }
            for (String id : fIds) {
                if (!idOrigins.containsKey(id)) {
                    idOrigins.put(id, fileName);
                }
            }
            for (Map.Entry<String, String> v : fVars.entrySet()) {
                if (!varOrigins.containsKey(v.getKey())) {
                    varOrigins.put(v.getKey(),
                            (v.getValue() != null && !v.getValue().isEmpty())
                                    ? v.getValue() + " (" + fileName + ")" : fileName);
                }
            }
        }

        Set<String> styleClasses = new LinkedHashSet<>();
        Set<String> styleIds = new LinkedHashSet<>();
        Map<String, String> styleVars = new LinkedHashMap<>();
        HtmlSymbolIndexExtractor.extractEmbeddedStyleSymbolsFromText(fullText, styleClasses, styleIds, styleVars);

        for (String c : styleClasses) {
            String prev = classOrigins.get(c);
            classOrigins.put(c, prev != null ? "<style>, " + prev : "<style>");
        }
        for (String id : styleIds) {
            String prev = idOrigins.get(id);
            idOrigins.put(id, prev != null ? "<style>, " + prev : "<style>");
        }
        for (Map.Entry<String, String> v : styleVars.entrySet()) {
            String prev = varOrigins.get(v.getKey());
            if (prev != null) {
                varOrigins.put(v.getKey(), "<style>, " + prev);
            } else {
                varOrigins.put(v.getKey(),
                        (v.getValue() != null && !v.getValue().isEmpty())
                                ? v.getValue() + " (<style>)" : "<style>");
            }
        }

        extractHtmlDocumentIds(fullText, idOrigins);
        extractHtmlDocumentClasses(fullText, classOrigins);

        for (Map.Entry<String, String> entry : classOrigins.entrySet()) {
            CompletionItem item = new CompletionItem(entry.getKey(), entry.getKey(), entry.getValue(), CompletionItem.Type.CSS_VALUE, 0);
            CompletionPresentationNormalizer.applyOrigin(item, null, entry.getValue());
            cachedHtmlClassItems.add(item);
        }
        for (Map.Entry<String, String> entry : idOrigins.entrySet()) {
            CompletionItem item = new CompletionItem(entry.getKey(), entry.getKey(), entry.getValue(), CompletionItem.Type.CSS_VALUE, 0);
            CompletionPresentationNormalizer.applyOrigin(item, null, entry.getValue());
            cachedHtmlIdItems.add(item);
        }
        for (Map.Entry<String, String> entry : varOrigins.entrySet()) {
            String raw = entry.getValue();
            CompletionItem item = new CompletionItem(entry.getKey(), entry.getKey(), raw, CompletionItem.Type.CSS_PROPERTY, 0);
            String colorCandidate = extractCssVarValueCandidate(raw);
            if (colorCandidate != null) {
                Integer parsed = ColorParser.parse(colorCandidate);
                if (parsed != null) {
                    item.setCustomColor(parsed);
                }
            }
            if (raw != null && !raw.isEmpty()) {
                CompletionPresentationNormalizer.applyOrigin(item, null, raw);
            } else {
                CompletionPresentationNormalizer.applyKind(item, "css.customProperty");
            }
            cachedHtmlCssVariables.add(item);
        }
    }

    @Nullable
    private static String extractCssVarValueCandidate(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) return null;
        int parenIdx = raw.lastIndexOf(" (");
        String head = parenIdx > 0 ? raw.substring(0, parenIdx).trim() : raw.trim();
        return head.isEmpty() ? null : head;
    }

    private void ensureHtmlJsSymbolsResolved(String fullText) {
        if (fullText == null) {
            return;
        }
        List<HtmlAutoCompleteEngine.LinkedJsScript> linkedScriptRefs = extractLinkedJsScripts(fullText, currentFile);
        List<LinkedScriptSource> liveClassicSources = new ArrayList<>();
        Set<String> seenCanonical = new HashSet<>();
        WorkspaceIndex index = WorkspaceIndex.getInstance();
        for (HtmlAutoCompleteEngine.LinkedJsScript ref : linkedScriptRefs) {
            if (ref == null || ref.isModule || ref.file == null) {
                continue;
            }
            if (liveClassicSources.size() >= LinkedScriptSource.MAX_LINKED_SCRIPTS) {
                break;
            }
            String canonPath;
            try {
                canonPath = ref.file.getCanonicalPath();
            } catch (Exception e) {
                canonPath = ref.file.getAbsolutePath();
            }
            if (!seenCanonical.add(canonPath)) {
                continue;
            }
            // Read live open editor buffer first so unsaved edits invalidate caches immediately.
            String text = index.readLiveOrDiskText(ref.file);
            if (text == null || text.isEmpty() || text.length() > LinkedScriptSource.MAX_LINKED_SCRIPT_BYTES) {
                continue;
            }
            String lowerName = ref.file.getName().toLowerCase(Locale.ROOT);
            boolean isTs = ref.isTypeScript || lowerName.endsWith(".ts") || lowerName.endsWith(".tsx");
            liveClassicSources.add(new LinkedScriptSource(canonPath, ref.file, text, isTs));
        }

        int linkedFingerprint = LinkedScriptSource.computeFingerprint(liveClassicSources);
        int docHash = 31 * fullText.hashCode() + linkedFingerprint;
        String filePath = currentFile != null ? currentFile.getAbsolutePath() : null;
        if (docHash == lastHtmlJsHash
                && (filePath == null ? lastHtmlJsPath == null : filePath.equals(lastHtmlJsPath))) {
            return;
        }
        lastHtmlJsHash = docHash;
        lastHtmlJsPath = filePath;
        cachedLinkedScripts.clear();
        cachedLinkedScripts.addAll(liveClassicSources);
        cachedLinkedScriptsFingerprint = linkedFingerprint;
        cachedHtmlJsSymbols.clear();

        Map<String, CompletionItem> combinedSymbols = new LinkedHashMap<>();
        Set<String> visitedFiles = new HashSet<>();
        for (LinkedScriptSource src : liveClassicSources) {
            JsSymbolIndexExtractor.extractSymbolsFromJsText(src.getContent(), combinedSymbols, src.getFile().getName());
            index.collectJsSymbolsRecursively(src.getFile(), combinedSymbols, visitedFiles);
        }
        extractEmbeddedScriptSymbols(fullText, combinedSymbols);

        cachedHtmlJsSymbols.addAll(combinedSymbols.values());
        jsEngine.setScopedHtmlSymbols(cachedHtmlJsSymbols);
        jsEngine.setScopedHtmlIdsAndClasses(cachedHtmlIdItems, cachedHtmlClassItems);
    }

    public static void extractHtmlDocumentIds(String html, Map<String, String> idOrigins) {
        if (html == null || !html.contains("id")) {
            return;
        }
        int len = html.length();
        int p = 0;
        while (p < len) {
            if (html.startsWith("<!--", p)) {
                int end = html.indexOf("-->", p + 4);
                p = (end == -1) ? len : end + 3;
                continue;
            }
            if (html.charAt(p) == '<') {
                int tagEnd = html.indexOf('>', p + 1);
                if (tagEnd == -1) {
                    break;
                }
                String tag = html.substring(p, tagEnd);
                String idVal = extractAttributeValue(tag, "id");
                if (idVal != null && !idVal.trim().isEmpty() && SymbolSyntaxUtils.isValidHtmlId(idVal.trim())) {
                    String cleanId = idVal.trim();
                    String prev = idOrigins.get(cleanId);
                    if (prev != null) {
                        if (!prev.contains("HTML")) {
                            idOrigins.put(cleanId, prev + ", HTML");
                        }
                    } else {
                        idOrigins.put(cleanId, "HTML");
                    }
                }
                p = tagEnd + 1;
                continue;
            }
            p++;
        }
    }

    public static void extractHtmlDocumentClasses(String html, Map<String, String> classOrigins) {
        if (html == null || !html.contains("class")) {
            return;
        }
        int len = html.length();
        int p = 0;
        while (p < len) {
            if (html.startsWith("<!--", p)) {
                int end = html.indexOf("-->", p + 4);
                p = (end == -1) ? len : end + 3;
                continue;
            }
            if (html.charAt(p) == '<') {
                int tagEnd = html.indexOf('>', p + 1);
                if (tagEnd == -1) {
                    break;
                }
                String tag = html.substring(p, tagEnd);
                String classVal = extractAttributeValue(tag, "class");
                if (classVal != null && !classVal.trim().isEmpty()) {
                    for (String token : classVal.split("\\s+")) {
                        String clean = token.trim();
                        if (clean.startsWith(".")) {
                            clean = clean.substring(1);
                        }
                        if (!clean.isEmpty() && SymbolSyntaxUtils.isValidCssClassName(clean)) {
                            String prev = classOrigins.get(clean);
                            if (prev != null) {
                                if (!prev.contains("HTML")) {
                                    classOrigins.put(clean, prev + ", HTML");
                                }
                            } else {
                                classOrigins.put(clean, "HTML");
                            }
                        }
                    }
                }
                p = tagEnd + 1;
                continue;
            }
            p++;
        }
    }

    public static List<File> extractLinkedCssFiles(String html, File currentHtmlFile) {
        if (html == null || html.isEmpty()) {
            return Collections.emptyList();
        }
        List<File> files = new ArrayList<>();
        Set<String> seenPaths = new HashSet<>();
        File parentDir = currentHtmlFile != null ? currentHtmlFile.getParentFile() : null;

        int len = html.length();
        int p = 0;
        while (p < len) {
            if (html.startsWith("<!--", p)) {
                int end = html.indexOf("-->", p + 4);
                p = (end == -1) ? len : end + 3;
                continue;
            }
            if (matchesOpenTagName(html, p, "link")) {
                int tagEnd = html.indexOf('>', p + 5);
                if (tagEnd == -1) {
                    tagEnd = len;
                }
                String tagContent = html.substring(p, tagEnd);
                String rel = extractAttributeValue(tagContent, "rel");
                String as = extractAttributeValue(tagContent, "as");
                String type = extractAttributeValue(tagContent, "type");
                boolean isStylesheet = (rel != null && rel.toLowerCase(Locale.ROOT).contains("stylesheet"))
                        || "style".equalsIgnoreCase(as)
                        || "text/css".equalsIgnoreCase(type);
                if (isStylesheet) {
                    File resolved = resolveLocalResource(extractAttributeValue(tagContent, "href"), currentHtmlFile, parentDir);
                    if (resolved != null && seenPaths.add(resolved.getAbsolutePath())) {
                        files.add(resolved);
                    }
                }
                p = (tagEnd < len) ? tagEnd + 1 : len;
                continue;
            }
            p++;
        }
        return files;
    }

    public static List<File> extractLinkedJsFiles(String html, File currentHtmlFile) {
        List<HtmlAutoCompleteEngine.LinkedJsScript> scripts = extractLinkedJsScripts(html, currentHtmlFile);
        if (scripts.isEmpty()) {
            return Collections.emptyList();
        }
        List<File> files = new ArrayList<>(scripts.size());
        Set<String> seenPaths = new HashSet<>();
        for (HtmlAutoCompleteEngine.LinkedJsScript script : scripts) {
            if (seenPaths.add(script.file.getAbsolutePath())) {
                files.add(script.file);
            }
        }
        return files;
    }

    public static List<HtmlAutoCompleteEngine.LinkedJsScript> extractLinkedJsScripts(String html, File currentHtmlFile) {
        if (html == null || html.isEmpty()) {
            return Collections.emptyList();
        }
        List<HtmlAutoCompleteEngine.LinkedJsScript> scripts = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        File parentDir = currentHtmlFile != null ? currentHtmlFile.getParentFile() : null;

        int len = html.length();
        int p = 0;
        while (p < len) {
            if (html.startsWith("<!--", p)) {
                int end = html.indexOf("-->", p + 4);
                p = (end == -1) ? len : end + 3;
                continue;
            }
            if (matchesOpenTagName(html, p, "script")) {
                int tagEnd = html.indexOf('>', p + 7);
                if (tagEnd == -1) {
                    tagEnd = len;
                }
                String tagContent = html.substring(p, tagEnd);
                String src = extractAttributeValue(tagContent, "src");
                if (src != null && !src.trim().isEmpty()) {
                    String type = extractAttributeValue(tagContent, "type");
                    String lang = extractAttributeValue(tagContent, "lang");
                    boolean isTs = isTypeScriptScriptTag(type, lang);
                    if (isTs || isJavaScriptType(type)) {
                        boolean isModule = type != null && "module".equalsIgnoreCase(type.trim());
                        File resolved = resolveLocalResource(src, currentHtmlFile, parentDir);
                        if (resolved != null && seen.add(resolved.getAbsolutePath() + "#" + isModule)) {
                            scripts.add(new HtmlAutoCompleteEngine.LinkedJsScript(resolved, isModule, isTs));
                        }
                    }
                }
                p = (tagEnd < len) ? tagEnd + 1 : len;
                continue;
            }
            p++;
        }
        return scripts;
    }

    public static boolean isJavaScriptType(String type) {
        if (type == null || type.trim().isEmpty()) {
            return true;
        }
        String t = type.trim().toLowerCase(Locale.ROOT);
        return t.equals("text/javascript") || t.equals("application/javascript")
                || t.equals("module") || t.equals("text/ecmascript")
                || t.equals("application/ecmascript") || t.equals("javascript")
                || t.equals("text/typescript") || t.equals("application/typescript");
    }

    public static boolean isTypeScriptScriptTag(@Nullable String type, @Nullable String lang) {
        if (lang != null) {
            String l = lang.trim().toLowerCase(Locale.ROOT);
            if ("ts".equals(l) || "tsx".equals(l) || "typescript".equals(l)) {
                return true;
            }
        }
        if (type != null) {
            String t = type.trim().toLowerCase(Locale.ROOT);
            if ("text/typescript".equals(t) || "application/typescript".equals(t)) {
                return true;
            }
        }
        return false;
    }

    public static String extractAttributeValue(String tagContent, String attrName) {
        if (tagContent == null || attrName == null) {
            return null;
        }
        int len = tagContent.length();
        int nameLen = attrName.length();
        int p = 0;
        while (p < len) {
            int idx = indexOfIgnoreCase(tagContent, attrName, p);
            if (idx == -1) {
                break;
            }
            if (idx > 0) {
                char before = tagContent.charAt(idx - 1);
                if (!Character.isWhitespace(before) && before != '<') {
                    p = idx + nameLen;
                    continue;
                }
            }
            int after = idx + nameLen;
            while (after < len && Character.isWhitespace(tagContent.charAt(after))) {
                after++;
            }
            if (after < len && tagContent.charAt(after) == '=') {
                after++;
                while (after < len && Character.isWhitespace(tagContent.charAt(after))) {
                    after++;
                }
                if (after < len) {
                    char quote = tagContent.charAt(after);
                    if (quote == '"' || quote == '\'') {
                        int valEnd = tagContent.indexOf(quote, after + 1);
                        return valEnd != -1
                                ? tagContent.substring(after + 1, valEnd)
                                : tagContent.substring(after + 1);
                    }
                    int valEnd = after;
                    while (valEnd < len && !Character.isWhitespace(tagContent.charAt(valEnd))
                            && tagContent.charAt(valEnd) != '>' && tagContent.charAt(valEnd) != '/') {
                        valEnd++;
                    }
                    return tagContent.substring(after, valEnd);
                }
            }
            p = idx + nameLen;
        }
        return null;
    }

    private static void extractEmbeddedScriptSymbols(String html, Map<String, CompletionItem> targetSymbols) {
        if (html == null || !html.contains("<script")) {
            return;
        }
        int len = html.length();
        int p = 0;
        while (p < len) {
            if (html.startsWith("<!--", p)) {
                int end = html.indexOf("-->", p + 4);
                p = (end == -1) ? len : end + 3;
                continue;
            }
            if (matchesOpenTagName(html, p, "script")) {
                int tagEnd = html.indexOf('>', p + 7);
                if (tagEnd == -1) {
                    break;
                }
                String tagContent = html.substring(p, tagEnd);
                String src = extractAttributeValue(tagContent, "src");
                if (src == null || src.trim().isEmpty()) {
                    String type = extractAttributeValue(tagContent, "type");
                    boolean isModule = type != null && "module".equalsIgnoreCase(type.trim());
                    if (isJavaScriptType(type) && !isModule) {
                        int contentStart = tagEnd + 1;
                        int closeIdx = indexOfIgnoreCase(html, "</script", contentStart);
                        if (closeIdx > contentStart) {
                            JsSymbolIndexExtractor.extractSymbolsFromJsText(
                                    html.substring(contentStart, closeIdx), targetSymbols, "<script>");
                        }
                    }
                }
                p = tagEnd + 1;
                continue;
            }
            p++;
        }
    }

    private static boolean isTypingRawBlockCloseTag(String lineBefore, String rawTag) {
        if (lineBefore == null || rawTag == null) {
            return false;
        }
        int closeIdx = lineBefore.lastIndexOf("</");
        if (closeIdx < 0) {
            return false;
        }
        String afterSlash = lineBefore.substring(closeIdx + 2);
        if (!afterSlash.isEmpty() && !rawTag.toLowerCase(Locale.ROOT).startsWith(afterSlash.toLowerCase(Locale.ROOT))) {
            return false;
        }
        boolean inSingle = false;
        boolean inDouble = false;
        boolean inBacktick = false;
        boolean escaped = false;
        for (int i = 0; i < closeIdx; i++) {
            char c = lineBefore.charAt(i);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (c == '\\') {
                escaped = true;
                continue;
            }
            if (c == '\'' && !inDouble && !inBacktick) {
                inSingle = !inSingle;
            } else if (c == '"' && !inSingle && !inBacktick) {
                inDouble = !inDouble;
            } else if (c == '`' && !inSingle && !inDouble) {
                inBacktick = !inBacktick;
            }
        }
        return !inSingle && !inDouble && !inBacktick;
    }

    private static HtmlEmbeddedProjector.EmbeddedRegion findFallbackEmbeddedRegion(
            String html, int cursorPos, String tag, int regionType) {
        if (html == null || cursorPos < 0) {
            return null;
        }
        String needle = "<" + tag;
        String lowerHtml = html.toLowerCase(Locale.ROOT);
        int openStart = -1;
        int searchFrom = cursorPos;
        while (searchFrom >= 0) {
            int candidate = lowerHtml.lastIndexOf(needle, searchFrom);
            if (candidate < 0) {
                return null;
            }
            int afterName = candidate + needle.length();
            if (afterName == html.length()
                    || Character.isWhitespace(html.charAt(afterName))
                    || html.charAt(afterName) == '>') {
                openStart = candidate;
                break;
            }
            searchFrom = candidate - 1;
        }
        if (openStart < 0) {
            return null;
        }
        int openEnd = html.indexOf('>', openStart + needle.length());
        if (openEnd < 0 || cursorPos <= openEnd) {
            return null;
        }
        String openTag = html.substring(openStart, openEnd + 1);
        if ("script".equals(tag)) {
            if (extractAttributeValue(openTag, "src") != null) {
                return null;
            }
            String type = extractAttributeValue(openTag, "type");
            if (!isJavaScriptType(type)) {
                return null;
            }
            boolean isModule = type != null && "module".equalsIgnoreCase(type.trim());
            int closeIdx = indexOfIgnoreCase(html, "</script", openEnd + 1);
            int endOffset = (closeIdx != -1) ? closeIdx : html.length();
            if (cursorPos <= endOffset) {
                return new HtmlEmbeddedProjector.EmbeddedRegion(regionType, openEnd + 1, endOffset, tag, isModule);
            }
            return null;
        }
        int closeIdx = indexOfIgnoreCase(html, "</style", openEnd + 1);
        int endOffset = (closeIdx != -1) ? closeIdx : html.length();
        if (cursorPos <= endOffset) {
            return new HtmlEmbeddedProjector.EmbeddedRegion(regionType, openEnd + 1, endOffset, tag, false);
        }
        return null;
    }

    @Nullable
    private static File resolveLocalResource(@Nullable String rawPath,
                                             @Nullable File currentHtmlFile,
                                             @Nullable File parentDir) {
        if (rawPath == null || rawPath.trim().isEmpty()) {
            return null;
        }
        String path = rawPath;
        int q = path.indexOf('?');
        if (q != -1) {
            path = path.substring(0, q);
        }
        int h = path.indexOf('#');
        if (h != -1) {
            path = path.substring(0, h);
        }
        path = path.trim();
        if (path.isEmpty() || path.startsWith("http://") || path.startsWith("https://")
                || path.startsWith("//") || path.startsWith("data:")
                || path.startsWith("javascript:") || path.startsWith("#")) {
            return null;
        }

        File resolved;
        if (path.startsWith("/")) {
            File root = currentHtmlFile != null ? PlatformFileOps.resolveProjectRoot(currentHtmlFile) : null;
            resolved = new File(root != null ? root : parentDir, path.substring(1));
        } else if (parentDir != null) {
            resolved = new File(parentDir, path);
        } else {
            resolved = new File(path);
        }
        try {
            return resolved.getCanonicalFile();
        } catch (Exception e) {
            return resolved.getAbsoluteFile();
        }
    }

    private static boolean matchesOpenTagName(String html, int pos, String tagName) {
        int tagLen = tagName.length();
        int len = html.length();
        if (pos + 1 + tagLen >= len || html.charAt(pos) != '<') {
            return false;
        }
        if (!html.regionMatches(true, pos + 1, tagName, 0, tagLen)) {
            return false;
        }
        char after = html.charAt(pos + 1 + tagLen);
        return Character.isWhitespace(after) || after == '/' || after == '>';
    }

    private static boolean isDotMemberContext(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        int i = text.length() - 1;
        while (i >= 0) {
            char c = text.charAt(i);
            if (Character.isLetterOrDigit(c) || c == '_' || c == '$') {
                i--;
            } else {
                break;
            }
        }
        while (i >= 0 && Character.isWhitespace(text.charAt(i))) {
            i--;
        }
        return i >= 0 && text.charAt(i) == '.' && !(i > 0 && text.charAt(i - 1) == '.');
    }

    private static String extractTailWord(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        int i = text.length();
        while (i > 0) {
            char c = text.charAt(i - 1);
            if (Character.isLetterOrDigit(c) || c == '_' || c == '-' || c == '$') {
                i--;
            } else {
                break;
            }
        }
        return text.substring(i);
    }

    private static int indexOfIgnoreCase(String haystack, String needle, int from) {
        if (haystack == null || needle == null) {
            return -1;
        }
        int hLen = haystack.length();
        int nLen = needle.length();
        if (from >= hLen || nLen == 0) {
            return -1;
        }
        for (int i = Math.max(0, from); i <= hLen - nLen; i++) {
            if (haystack.regionMatches(true, i, needle, 0, nLen)) {
                return i;
            }
        }
        return -1;
    }
}
