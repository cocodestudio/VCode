package com.cocode.vcode.ide.core.service;

import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.language.api.LanguagePlugin;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.index.InvertedSymbolIndex;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.servers.HtmlEmbeddedProjector;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves cross-language definitions and references across HTML attributes,
 * embedded {@code <style>}/{@code <script>} blocks, CSS selectors, and JS DOM lookups.
 */
public final class CrossLanguageNavigationHelper {

    private final DocumentStore documentStore;
    private final LanguageHub languageHub;

    public CrossLanguageNavigationHelper(@NonNull DocumentStore documentStore,
                                         @NonNull LanguageHub languageHub) {
        this.documentStore = documentStore;
        this.languageHub = languageHub;
    }

    @Nullable
    public LspLocation resolveCrossLanguageDefinition(@NonNull TextSnapshot snapshot,
                                                      @NonNull LspPosition pos,
                                                      @Nullable CancellationToken token) {
        String lang = snapshot.getLanguageId();
        int offset = snapshot.toOffset(pos);
        if (offset < 0) {
            return null;
        }

        if ("html".equalsIgnoreCase(lang) || snapshot.getUri().endsWith(".html") || snapshot.getUri().endsWith(".htm")) {
            List<HtmlEmbeddedProjector.EmbeddedRegion> regions =
                    HtmlEmbeddedProjector.findEmbeddedRegions(snapshot.getText());
            HtmlEmbeddedProjector.EmbeddedRegion region = HtmlEmbeddedProjector.getRegionAt(regions, offset);
            if (region != null) {
                if (region.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_CSS) {
                    TextSnapshot vCss = HtmlEmbeddedProjector.createVirtualCssSnapshot(snapshot, regions);
                    if (vCss != null) {
                        LanguagePlugin.DefinitionProvider cssDef = languageHub.getDefinitionProvider("css");
                        if (cssDef != null) {
                            return firstLocation(cssDef.provideDefinition(vCss, pos, token));
                        }
                    }
                } else if (region.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS) {
                    TextSnapshot vJs = HtmlEmbeddedProjector.createVirtualJsSnapshot(snapshot, regions);
                    if (vJs != null) {
                        LanguagePlugin.DefinitionProvider jsDef = languageHub.getDefinitionProvider("javascript");
                        if (jsDef != null) {
                            return firstLocation(jsDef.provideDefinition(vJs, pos, token));
                        }
                    }
                }
            }

            LanguageServiceFacade.HtmlAttrSpan span = findHtmlAttributeAtOffset(snapshot.getText(), offset);
            if (span != null) {
                if ("class".equalsIgnoreCase(span.name)) {
                    String className = extractWordAtOffset(span.value, offset - span.valueOffset);
                    if (className != null && !className.isEmpty()) {
                        return findCssClassDefinition(className);
                    }
                } else if ("id".equalsIgnoreCase(span.name)) {
                    String idValue = span.value.trim();
                    if (!idValue.isEmpty()) {
                        LspLocation jsLoc = findJsIdDefinition(idValue);
                        return jsLoc != null ? jsLoc : findCssIdDefinition(idValue);
                    }
                } else if ("src".equalsIgnoreCase(span.name) || "href".equalsIgnoreCase(span.name)) {
                    return resolveRelativeFileDefinition(snapshot.getUri(), span.value);
                }
            }
        }
        return null;
    }

    @Nullable
    public LspLocation findCssClassDefinition(@NonNull String className) {
        String cleanClass = className.startsWith(".") ? className.substring(1) : className;
        WorkspaceIndexService wis = WorkspaceIndexService.getInstance();
        InvertedSymbolIndex invertedIndex = wis.getInvertedIndex();

        for (String filePath : invertedIndex.findCandidateFiles(cleanClass)) {
            if (filePath.endsWith(".css")) {
                LspLocation loc = findSelectorInFile(filePath, "." + cleanClass);
                if (loc != null) {
                    return loc;
                }
            }
        }
        for (String openUri : documentStore.getOpenUris()) {
            if (openUri.endsWith(".css")) {
                TextSnapshot snap = documentStore.getSnapshot(openUri);
                if (snap != null) {
                    LspLocation loc = findSelectorInDocument(openUri, snap.getText(), "." + cleanClass);
                    if (loc != null) {
                        return loc;
                    }
                }
            }
        }
        for (TextSnapshot doc : wis.getDocuments()) {
            if (doc != null && doc.getUri().endsWith(".css")) {
                LspLocation loc = findSelectorInDocument(doc.getUri(), doc.getText(), "." + cleanClass);
                if (loc != null) {
                    return loc;
                }
            }
        }
        return null;
    }

    @Nullable
    public LspLocation findJsIdDefinition(@NonNull String idValue) {
        String cleanId = idValue.startsWith("#") ? idValue.substring(1) : idValue;
        String[] patterns = new String[]{
                "getElementById(\"" + cleanId + "\")",
                "getElementById('" + cleanId + "')",
                "getElementById(`" + cleanId + "`)"
        };

        WorkspaceIndexService wis = WorkspaceIndexService.getInstance();
        for (String openUri : documentStore.getOpenUris()) {
            if (openUri.endsWith(".js") || openUri.endsWith(".ts")) {
                TextSnapshot snap = documentStore.getSnapshot(openUri);
                if (snap != null) {
                    LspLocation loc = findPatternsInText(openUri, snap.getText(), patterns);
                    if (loc != null) {
                        return loc;
                    }
                }
            }
        }
        for (TextSnapshot doc : wis.getDocuments()) {
            String dUri = doc != null ? doc.getUri() : null;
            if (dUri != null && (dUri.endsWith(".js") || dUri.endsWith(".ts"))) {
                LspLocation loc = findPatternsInText(dUri, doc.getText(), patterns);
                if (loc != null) {
                    return loc;
                }
            }
        }
        return null;
    }

    @Nullable
    public LspLocation findCssIdDefinition(@NonNull String idValue) {
        String cleanId = idValue.startsWith("#") ? idValue.substring(1) : idValue;
        WorkspaceIndexService wis = WorkspaceIndexService.getInstance();
        InvertedSymbolIndex invertedIndex = wis.getInvertedIndex();

        for (String filePath : invertedIndex.findCandidateFiles(cleanId)) {
            if (filePath.endsWith(".css")) {
                LspLocation loc = findSelectorInFile(filePath, "#" + cleanId);
                if (loc != null) {
                    return loc;
                }
            }
        }
        for (String openUri : documentStore.getOpenUris()) {
            if (openUri.endsWith(".css")) {
                TextSnapshot snap = documentStore.getSnapshot(openUri);
                if (snap != null) {
                    LspLocation loc = findSelectorInDocument(openUri, snap.getText(), "#" + cleanId);
                    if (loc != null) {
                        return loc;
                    }
                }
            }
        }
        for (TextSnapshot doc : wis.getDocuments()) {
            if (doc != null && doc.getUri().endsWith(".css")) {
                LspLocation loc = findSelectorInDocument(doc.getUri(), doc.getText(), "#" + cleanId);
                if (loc != null) {
                    return loc;
                }
            }
        }
        return null;
    }

    @NonNull
    public List<LspLocation> resolveCrossLanguageReferences(@NonNull TextSnapshot snapshot,
                                                           @NonNull LspPosition pos,
                                                           @Nullable CancellationToken token) {
        int offset = snapshot.toOffset(pos);
        if (offset < 0) {
            return Collections.emptyList();
        }
        String text = snapshot.getText();
        String lang = snapshot.getLanguageId();
        List<LspLocation> results = new ArrayList<>();

        if ("html".equalsIgnoreCase(lang) || snapshot.getUri().endsWith(".html") || snapshot.getUri().endsWith(".htm")) {
            List<HtmlEmbeddedProjector.EmbeddedRegion> regions = HtmlEmbeddedProjector.findEmbeddedRegions(text);
            HtmlEmbeddedProjector.EmbeddedRegion reg = HtmlEmbeddedProjector.getRegionAt(regions, offset);
            if (reg != null) {
                if (reg.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_CSS) {
                    TextSnapshot vCss = HtmlEmbeddedProjector.createVirtualCssSnapshot(snapshot, regions);
                    if (vCss != null) {
                        LanguagePlugin.ReferencesProvider cssRefs = languageHub.getReferencesProvider("css");
                        if (cssRefs != null) {
                            return cssRefs.provideReferences(vCss, pos, token);
                        }
                    }
                } else if (reg.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS) {
                    TextSnapshot vJs = HtmlEmbeddedProjector.createVirtualJsSnapshot(snapshot, regions);
                    if (vJs != null) {
                        LanguagePlugin.ReferencesProvider jsRefs = languageHub.getReferencesProvider("javascript");
                        if (jsRefs != null) {
                            return jsRefs.provideReferences(vJs, pos, token);
                        }
                    }
                }
            }

            LanguageServiceFacade.HtmlAttrSpan span = findHtmlAttributeAtOffset(text, offset);
            if (span != null) {
                if ("class".equalsIgnoreCase(span.name)) {
                    String className = extractWordAtOffset(span.value, offset - span.valueOffset);
                    if (className != null && !className.isEmpty()) {
                        results.addAll(collectCrossLanguageReferences(className, false));
                    }
                } else if ("id".equalsIgnoreCase(span.name)) {
                    String idValue = span.value.trim();
                    if (!idValue.isEmpty()) {
                        results.addAll(collectCrossLanguageReferences(idValue, true));
                    }
                }
            }
        } else if ("css".equalsIgnoreCase(lang) || snapshot.getUri().endsWith(".css")) {
            String word = extractCssSelectorAtOffset(text, offset);
            if (word != null && !word.isEmpty()) {
                if (word.startsWith(".")) {
                    results.addAll(collectCrossLanguageReferences(word.substring(1), false));
                } else if (word.startsWith("#")) {
                    results.addAll(collectCrossLanguageReferences(word.substring(1), true));
                }
            }
        }
        return results;
    }

    @NonNull
    public List<LspLocation> collectCrossLanguageReferences(@NonNull String name, boolean isId) {
        List<LspLocation> locations = new ArrayList<>();
        String cleanName = name.startsWith(".") || name.startsWith("#") ? name.substring(1) : name;
        if (cleanName.isEmpty()) {
            return locations;
        }

        WorkspaceIndexService wis = WorkspaceIndexService.getInstance();
        Set<String> scannedUris = new HashSet<>();

        for (String uri : documentStore.getOpenUris()) {
            TextSnapshot snap = documentStore.getSnapshot(uri);
            if (snap != null) {
                collectReferencesInText(uri, snap.getText(), cleanName, isId, locations);
                scannedUris.add(uri);
            }
        }

        for (TextSnapshot doc : wis.getDocuments()) {
            String dUri = doc != null ? doc.getUri() : null;
            if (dUri != null && !scannedUris.contains(dUri)) {
                collectReferencesInText(dUri, doc.getText(), cleanName, isId, locations);
                scannedUris.add(dUri);
            }
        }
        return locations;
    }

    @Nullable
    public static LanguageServiceFacade.HtmlAttrSpan findHtmlAttributeAtOffset(String text, int offset) {
        if (text == null || offset < 0 || offset >= text.length()) {
            return null;
        }
        int tagStart = text.lastIndexOf('<', offset);
        if (tagStart < 0) {
            return null;
        }
        int tagEnd = text.indexOf('>', tagStart);
        if (tagEnd < 0) {
            tagEnd = text.length();
        }
        if (offset > tagEnd) {
            return null;
        }

        String tagSub = text.substring(tagStart, tagEnd);
        Pattern attrPattern = Pattern.compile("([a-zA-Z0-9_-]+)\\s*=\\s*([\"'])(.*?)\\2");
        Matcher m = attrPattern.matcher(tagSub);
        while (m.find()) {
            int attrGlobalStart = tagStart + m.start();
            int attrGlobalEnd = tagStart + m.end();
            if (offset >= attrGlobalStart && offset <= attrGlobalEnd) {
                return new LanguageServiceFacade.HtmlAttrSpan(
                        m.group(1), m.group(3), attrGlobalStart, tagStart + m.start(3));
            }
        }
        return null;
    }

    @Nullable
    public static String extractWordAtOffset(String text, int relativeOffset) {
        if (text == null || relativeOffset < 0 || relativeOffset > text.length()) {
            return null;
        }
        int s = Math.min(relativeOffset, Math.max(0, text.length() - 1));
        while (s > 0 && Character.isLetterOrDigit(text.charAt(s - 1))
                || (s > 0 && (text.charAt(s - 1) == '-' || text.charAt(s - 1) == '_'))) {
            s--;
        }
        int e = Math.min(relativeOffset, text.length());
        while (e < text.length() && (Character.isLetterOrDigit(text.charAt(e))
                || text.charAt(e) == '-' || text.charAt(e) == '_')) {
            e++;
        }
        return s < e ? text.substring(s, e) : null;
    }

    @Nullable
    public static String extractCssSelectorAtOffset(String text, int offset) {
        if (text == null || offset < 0 || offset >= text.length()) {
            return null;
        }
        int s = offset;
        while (s > 0 && (Character.isLetterOrDigit(text.charAt(s - 1))
                || text.charAt(s - 1) == '-' || text.charAt(s - 1) == '_')) {
            s--;
        }
        if (s > 0 && (text.charAt(s - 1) == '.' || text.charAt(s - 1) == '#')) {
            s--;
        }
        int e = offset;
        while (e < text.length() && (Character.isLetterOrDigit(text.charAt(e))
                || text.charAt(e) == '-' || text.charAt(e) == '_')) {
            e++;
        }
        return s < e ? text.substring(s, e) : null;
    }

    @Nullable
    public static LspLocation findSelectorInFile(String filePath, String selector) {
        try {
            File f = new File(filePath);
            if (!f.exists() || !f.isFile()) {
                return null;
            }
            byte[] bytes = new byte[(int) f.length()];
            try (FileInputStream fis = new FileInputStream(f)) {
                if (fis.read(bytes) <= 0) {
                    return null;
                }
            }
            return findSelectorInDocument(filePath, new String(bytes, StandardCharsets.UTF_8), selector);
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Nullable
    public static LspLocation findSelectorInDocument(String uri, String content, String selector) {
        if (content == null || selector == null || selector.isEmpty()) {
            return null;
        }
        int idx = content.indexOf(selector);
        if (idx >= 0) {
            int line = getLineAtOffset(content, idx);
            int col = getColumnAtOffset(content, idx);
            return new LspLocation(uri, new LspRange(new LspPosition(line, col),
                    new LspPosition(line, col + selector.length())));
        }
        return null;
    }

    @Nullable
    public static LspLocation findPatternsInText(String uri, String text, String[] patterns) {
        if (text == null || patterns == null) {
            return null;
        }
        for (String pattern : patterns) {
            int idx = text.indexOf(pattern);
            if (idx >= 0) {
                int line = getLineAtOffset(text, idx);
                int col = getColumnAtOffset(text, idx);
                return new LspLocation(uri, new LspRange(new LspPosition(line, col),
                        new LspPosition(line, col + pattern.length())));
            }
        }
        return null;
    }

    @Nullable
    public static LspLocation resolveRelativeFileDefinition(String baseUri, String relativePath) {
        if (baseUri == null || relativePath == null) {
            return null;
        }
        String cleanPath = relativePath.trim().replace("\"", "").replace("'", "");
        if (cleanPath.startsWith("http://") || cleanPath.startsWith("https://")) {
            return null;
        }
        String cleanBase = baseUri.startsWith("file://") ? baseUri.substring(7) : baseUri;
        File parent = new File(cleanBase).getParentFile();
        if (parent != null) {
            File target = new File(parent, cleanPath);
            if (target.exists()) {
                return new LspLocation(target.toURI().toString(),
                        new LspRange(new LspPosition(0, 0), new LspPosition(0, 0)));
            }
        }
        return null;
    }

    private static void collectReferencesInText(String uri, String text, String name, boolean isId, List<LspLocation> out) {
        if (text == null || text.isEmpty()) {
            return;
        }
        int len = text.length();
        if (uri.endsWith(".html") || uri.endsWith(".htm")) {
            String term = isId ? "id=\"" + name + "\"" : name;
            addTextMatches(uri, text, term, len, out);
        } else if (uri.endsWith(".css")) {
            String selector = isId ? "#" + name : "." + name;
            addTextMatches(uri, text, selector, len, out);
        } else if (uri.endsWith(".js") || uri.endsWith(".ts")) {
            String pattern = isId ? "getElementById(\"" + name + "\")" : "." + name;
            addTextMatches(uri, text, pattern, len, out);
        }
    }

    private static void addTextMatches(String uri, String text, String term, int len, List<LspLocation> out) {
        int idx = text.indexOf(term);
        int step = Math.max(1, term.length());
        while (idx >= 0 && idx < len) {
            int startCol = getColumnAtOffset(text, idx);
            int line = getLineAtOffset(text, idx);
            out.add(new LspLocation(uri, new LspRange(new LspPosition(line, startCol),
                    new LspPosition(line, startCol + term.length()))));
            idx = text.indexOf(term, idx + step);
        }
    }

    private static int getLineAtOffset(String text, int offset) {
        int line = 0;
        int safe = Math.min(offset, text.length());
        for (int i = 0; i < safe; i++) {
            if (text.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }

    private static int getColumnAtOffset(String text, int offset) {
        int safe = Math.min(offset, text.length());
        int lastNewline = text.lastIndexOf('\n', safe - 1);
        return lastNewline == -1 ? safe : (safe - 1 - lastNewline);
    }

    @Nullable
    private static LspLocation firstLocation(@Nullable List<LspLocation> locations) {
        return (locations != null && !locations.isEmpty()) ? locations.get(0) : null;
    }
}
