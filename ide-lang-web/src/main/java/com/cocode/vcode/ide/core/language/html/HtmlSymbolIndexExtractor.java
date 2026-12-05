package com.cocode.vcode.ide.core.language.html;

import com.cocode.vcode.ide.core.diagnostic.util.TokenStream;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterNativePort;
import com.cocode.vcode.ide.core.language.api.ExtractedFileSymbols;
import com.cocode.vcode.ide.core.language.api.SymbolIndexExtractor;
import com.cocode.vcode.ide.core.language.api.SymbolSyntaxUtils;
import com.cocode.vcode.ide.core.language.css.CssSymbolIndexExtractor;
import com.cocode.vcode.ide.core.language.js.JsLexer;
import com.cocode.vcode.ide.core.language.js.JsParser;
import com.cocode.vcode.ide.core.language.js.JsSymbolIndexExtractor;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.ParseResult;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.language.treesitter.EmbeddedSubTree;
import com.cocode.vcode.ide.core.lsp.SymbolEntry;
import com.cocode.vcode.ide.core.lsp.index.IndexSymbolEntry;
import com.cocode.vcode.ide.core.lsp.index.SymbolKey;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.servers.HtmlEmbeddedProjector;
import com.cocode.vcode.ide.core.platform.VfsUri;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Extracts HTML {@code id}/{@code class} attributes plus embedded {@code <style>} and
 * {@code <script>} symbols (delegating to CSS/JS extractors via {@link HtmlEmbeddedProjector}
 * and active Tree-sitter {@link EmbeddedSubTree}s when available).
 */
public final class HtmlSymbolIndexExtractor implements SymbolIndexExtractor {

    @NonNull
    @Override
    public ExtractedFileSymbols extract(@NonNull VfsUri uri,
                                        @NonNull String relPath,
                                        @NonNull TextSnapshot snapshot,
                                        @Nullable CstLease cst) {
        String text = snapshot.getText();
        if (text.isEmpty()) {
            return ExtractedFileSymbols.EMPTY;
        }
        String cleanRel = relPath.replace('\\', '/');
        String docUri = !snapshot.getUri().isEmpty() ? snapshot.getUri() : uri.getRaw();

        Set<String> htmlIds = new HashSet<>();
        Set<String> htmlClasses = new HashSet<>();
        Set<String> styleClasses = new HashSet<>();
        Set<String> styleIds = new HashSet<>();
        Map<String, String> cssVars = new HashMap<>();
        Map<String, CompletionItem> scriptSymbols = new LinkedHashMap<>();
        List<SymbolEntry> symbolEntries = new ArrayList<>();
        List<IndexSymbolEntry> entries = new ArrayList<>();

        HtmlTokenStream stream = HtmlLexer.tokenize(text);
        boolean hasNativeCst = TreeSitterNativePort.Global.get().isAvailable()
                && cst != null
                && !cst.isClosed()
                && cst.snapshot().getText().length() == text.length();
        // Skip HTML's fallback sub-language JsParser/CssParser pass when native Tree-sitter CSTs are already active.
        ParseResult parseResult = HtmlParser.parse(text, stream, !hasNativeCst);
        HtmlSyntaxTree tree = parseResult != null ? parseResult.htmlTree : null;
        if (tree != null) {
            extractAttributes(docUri, text, cleanRel, tree, htmlIds, htmlClasses, symbolEntries, entries);
        }

        List<HtmlEmbeddedProjector.EmbeddedRegion> regions =
                (text.contains("<style") || text.contains("<script"))
                        ? HtmlEmbeddedProjector.findEmbeddedRegions(text)
                        : Collections.emptyList();

        extractEmbeddedStyles(text, cleanRel, parseResult, regions, styleClasses, styleIds, cssVars, entries);
        htmlClasses.addAll(styleClasses);
        htmlIds.addAll(styleIds);

        List<IndexSymbolEntry> scriptGlobals = extractEmbeddedScripts(
                docUri, text, cleanRel, parseResult, cst, regions, scriptSymbols, symbolEntries, entries);

        return new ExtractedFileSymbols.Builder()
                .entries(entries)
                .symbolEntries(symbolEntries)
                .htmlIds(htmlIds)
                .htmlClasses(htmlClasses)
                .cssClasses(styleClasses)
                .cssIds(styleIds)
                .cssVariables(cssVars)
                .jsSymbols(scriptSymbols)
                .jsGlobals(scriptGlobals)
                .build();
    }

    @NonNull
    public static List<SymbolEntry> extractSymbols(@NonNull TextSnapshot snapshot) {
        if (snapshot.getText().isEmpty()) return Collections.emptyList();
        return new HtmlSymbolIndexExtractor()
                .extract(VfsUri.parse(snapshot.getUri()), snapshot.getUri(), snapshot, null)
                .getSymbolEntries();
    }

    @NonNull
    public static List<IndexSymbolEntry> extractHtmlIndexEntries(@Nullable String text,
                                                                 @Nullable String relativePath,
                                                                 int fileId) {
        if (text == null || text.isEmpty()) return Collections.emptyList();
        String rel = relativePath != null ? relativePath.replace('\\', '/') : "";
        ExtractedFileSymbols bundle = new HtmlSymbolIndexExtractor().extract(
                VfsUri.fromPath(rel), rel, new TextSnapshot(rel, 0, "html", text), null);
        return fileId > 0 ? bundle.entriesWithFileId(fileId) : bundle.getEntries();
    }

    public static void extractEmbeddedStyleSymbolsFromText(@Nullable String html,
                                                           @NonNull Set<String> targetClasses,
                                                           @NonNull Set<String> targetIds,
                                                           @Nullable Map<String, String> targetVars) {
        if (html == null || !html.contains("<style")) return;
        for (HtmlEmbeddedProjector.EmbeddedRegion region : HtmlEmbeddedProjector.findEmbeddedRegions(html)) {
            if (region.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_CSS
                    && region.endOffset > region.startOffset
                    && region.endOffset <= html.length()) {
                String css = html.substring(region.startOffset, region.endOffset);
                CssSymbolIndexExtractor.extractSelectorsFromCssText(css, targetClasses, targetIds, targetVars);
            }
        }
    }

    public static void extractEmbeddedScriptSymbolsFromText(@Nullable String html,
                                                            @NonNull Map<String, CompletionItem> targetSymbols,
                                                            @Nullable String origin) {
        if (html == null || !html.contains("<script")) return;
        for (HtmlEmbeddedProjector.EmbeddedRegion region : HtmlEmbeddedProjector.findEmbeddedRegions(html)) {
            if (region.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS
                    && !region.isModule
                    && region.endOffset > region.startOffset
                    && region.endOffset <= html.length()) {
                String js = html.substring(region.startOffset, region.endOffset);
                JsSymbolIndexExtractor.extractSymbolsFromJsText(js, targetSymbols, origin);
            }
        }
    }

    private static void extractAttributes(@NonNull String docUri,
                                          @NonNull String text,
                                          @NonNull String cleanRel,
                                          @NonNull HtmlSyntaxTree tree,
                                          @NonNull Set<String> htmlIds,
                                          @NonNull Set<String> htmlClasses,
                                          @NonNull List<SymbolEntry> symbolEntries,
                                          @NonNull List<IndexSymbolEntry> entries) {
        Set<String> seenIdsLower = new HashSet<>();
        Set<String> seenClassesLower = new HashSet<>();

        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] != HtmlSyntaxTree.N_ATTRIBUTE) continue;
            String attrName = tree.nodeName[i];
            String rawVal = tree.nodeValue[i];
            if (attrName == null || rawVal == null) continue;

            int attrStart = tree.nodeStart[i];
            int attrEnd = tree.nodeEnd[i];
            int line = SymbolSyntaxUtils.computeLineNumber(text, attrStart);
            int equalsIdx = text.indexOf('=', attrStart);

            if ("id".equalsIgnoreCase(attrName)) {
                String id = SymbolSyntaxUtils.stripQuotes(rawVal).trim();
                if (id.startsWith("#")) id = id.substring(1).trim();
                if (!id.isEmpty() && SymbolSyntaxUtils.isValidHtmlId(id)) {
                    htmlIds.add(id);
                    if (seenIdsLower.add(id.toLowerCase(Locale.ROOT))) {
                        String idKey = !cleanRel.isEmpty()
                                ? SymbolKey.htmlIdScoped(id, cleanRel)
                                : SymbolKey.htmlId(id);
                        entries.add(new IndexSymbolEntry(
                                idKey, id, IndexSymbolEntry.KIND_HTML_ID,
                                IndexSymbolEntry.FLAG_NONE, 0, line, "HTML ID"));
                    }
                    if (equalsIdx != -1 && equalsIdx < attrEnd) {
                        int valOffset = text.indexOf(id, equalsIdx);
                        if (valOffset != -1 && valOffset < attrEnd) {
                            LspPosition pos = SymbolSyntaxUtils.offsetToPosition(text, valOffset);
                            symbolEntries.add(new SymbolEntry(
                                    id, docUri,
                                    new LspRange(pos, new LspPosition(pos.line, pos.character + id.length())),
                                    SymbolEntry.KIND_HTML_ID));
                        }
                    }
                }
            } else if ("class".equalsIgnoreCase(attrName)) {
                String unquoted = SymbolSyntaxUtils.stripQuotes(rawVal);
                int quoteOffset = (equalsIdx != -1) ? text.indexOf(unquoted, equalsIdx) : -1;
                if (quoteOffset == -1 && equalsIdx != -1) quoteOffset = equalsIdx + 1;

                int vLen = unquoted.length();
                int start = 0;
                for (int j = 0; j <= vLen; j++) {
                    if (j == vLen || Character.isWhitespace(unquoted.charAt(j))) {
                        if (j > start) {
                            String cls = unquoted.substring(start, j).trim();
                            if (!cls.isEmpty() && SymbolSyntaxUtils.isValidCssClassName(cls)) {
                                if (htmlClasses.add(cls)) {
                                    entries.add(new IndexSymbolEntry(
                                            SymbolKey.cssClass(cls), cls, IndexSymbolEntry.KIND_CSS_CLASS,
                                            IndexSymbolEntry.FLAG_NONE, 0, line, "CSS Class"));
                                }
                                if (seenClassesLower.add(cls.toLowerCase(Locale.ROOT))) {
                                    entries.add(new IndexSymbolEntry(
                                            SymbolKey.cssClassScoped(cls, cleanRel), cls, IndexSymbolEntry.KIND_CSS_CLASS,
                                            IndexSymbolEntry.FLAG_NONE, 0, line, "CSS Class"));
                                }
                                if (quoteOffset >= 0) {
                                    LspPosition pos = SymbolSyntaxUtils.offsetToPosition(text, quoteOffset + start);
                                    symbolEntries.add(new SymbolEntry(
                                            cls, docUri,
                                            new LspRange(pos, new LspPosition(pos.line, pos.character + cls.length())),
                                            SymbolEntry.KIND_CSS_CLASS));
                                }
                            }
                        }
                        start = j + 1;
                    }
                }
            }
        }
    }

    private static void extractEmbeddedStyles(@NonNull String text,
                                              @NonNull String cleanRel,
                                              @Nullable ParseResult parseResult,
                                              @NonNull List<HtmlEmbeddedProjector.EmbeddedRegion> regions,
                                              @NonNull Set<String> styleClasses,
                                              @NonNull Set<String> styleIds,
                                              @NonNull Map<String, String> cssVars,
                                              @NonNull List<IndexSymbolEntry> entries) {
        if (parseResult != null && parseResult.embeddedResults != null) {
            for (ParseResult.EmbeddedResult emb : parseResult.embeddedResults) {
                if (emb.result != null && emb.result.cssTree != null
                        && emb.startOffset >= 0 && emb.endOffset <= text.length() && emb.endOffset > emb.startOffset) {
                    String cssSlice = text.substring(emb.startOffset, emb.endOffset);
                    CssSymbolIndexExtractor.extractSelectorsFromCssText(cssSlice, styleClasses, styleIds, cssVars);
                }
            }
        }
        for (HtmlEmbeddedProjector.EmbeddedRegion region : regions) {
            if (region.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_CSS
                    && region.endOffset > region.startOffset && region.endOffset <= text.length()) {
                String cssSlice = text.substring(region.startOffset, region.endOffset);
                CssSymbolIndexExtractor.extractSelectorsFromCssText(cssSlice, styleClasses, styleIds, cssVars);
            }
        }
        String fileLabel = cleanRel.contains("/") ? cleanRel.substring(cleanRel.lastIndexOf('/') + 1) : cleanRel;
        entries.addAll(CssSymbolIndexExtractor.buildIndexEntries(cleanRel, fileLabel, 0, styleClasses, styleIds, cssVars));
    }

    @NonNull
    private static List<IndexSymbolEntry> extractEmbeddedScripts(@NonNull String docUri,
                                                                @NonNull String text,
                                                                @NonNull String cleanRel,
                                                                @Nullable ParseResult parseResult,
                                                                @Nullable CstLease cst,
                                                                @NonNull List<HtmlEmbeddedProjector.EmbeddedRegion> regions,
                                                                @NonNull Map<String, CompletionItem> scriptSymbols,
                                                                @NonNull List<SymbolEntry> symbolEntries,
                                                                @NonNull List<IndexSymbolEntry> entries) {
        boolean extractedViaCst = false;
        if (TreeSitterNativePort.Global.get().isAvailable() && cst != null && !cst.isClosed()
                && cst.snapshot().getText().length() == text.length()) {
            for (EmbeddedSubTree emb : cst.embeddedTrees()) {
                if (emb != null && emb.getNativeTreePtr() != 0L
                        && ("javascript".equalsIgnoreCase(emb.getLanguageId())
                        || "js".equalsIgnoreCase(emb.getLanguageId()))) {
                    JsSyntaxTree subTree = new JsSyntaxTree(256);
                    TreeSitterNativePort.Global.get().flattenToSyntaxTree(emb.getNativeTreePtr(), subTree);
                    subTree.buildNodesByOffset();
                    if (subTree.nodeCount > 1) {
                        JsSymbolIndexExtractor.extractSymbolsFromJsTree(subTree, scriptSymbols, "<script>");
                        entries.addAll(JsSymbolIndexExtractor.extractJsIndexEntries(text, cleanRel, 0, 0, subTree));
                        for (SymbolEntry s : JsSymbolIndexExtractor.extractJsSymbolsFromTree(docUri, text, subTree)) {
                            symbolEntries.add(s);
                        }
                        extractedViaCst = true;
                    }
                }
            }
        }

        if (!extractedViaCst) {
            boolean extractedFromEmbeddedResult = false;
            if (parseResult != null && parseResult.embeddedResults != null) {
                for (ParseResult.EmbeddedResult emb : parseResult.embeddedResults) {
                    if (emb != null && emb.result != null && emb.result.tree != null) {
                        int baseLine = SymbolSyntaxUtils.offsetToPosition(text, Math.max(0, emb.startOffset)).line;
                        String snippet = (emb.startOffset >= 0 && emb.endOffset <= text.length() && emb.endOffset > emb.startOffset)
                                ? text.substring(emb.startOffset, emb.endOffset)
                                : text;
                        JsSymbolIndexExtractor.extractSymbolsFromJsTree(emb.result.tree, scriptSymbols, "<script>");
                        entries.addAll(JsSymbolIndexExtractor.extractJsIndexEntries(snippet, cleanRel, 0, baseLine, emb.result.tree));
                        for (SymbolEntry s : JsSymbolIndexExtractor.extractJsSymbolsFromTree(docUri, snippet, emb.result.tree)) {
                            LspPosition start = new LspPosition(s.range.start.line + baseLine, s.range.start.character);
                            LspPosition end = new LspPosition(s.range.end.line + baseLine, s.range.end.character);
                            symbolEntries.add(new SymbolEntry(s.name, s.uri, new LspRange(start, end), s.kind, s.detail));
                        }
                        extractedFromEmbeddedResult = true;
                    }
                }
            }
            if (!extractedFromEmbeddedResult) {
                for (HtmlEmbeddedProjector.EmbeddedRegion region : regions) {
                    if (region.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS
                            && region.endOffset > region.startOffset && region.endOffset <= text.length()) {
                        String snippet = text.substring(region.startOffset, region.endOffset);
                        int baseLine = SymbolSyntaxUtils.offsetToPosition(text, region.startOffset).line;
                        TokenStream jsStream = JsLexer.tokenize(snippet);
                        JsSyntaxTree jsTree = JsParser.parseTopLevel(snippet, jsStream);
                        if (jsTree != null) {
                            if (!region.isModule) {
                                JsSymbolIndexExtractor.extractSymbolsFromJsTree(jsTree, scriptSymbols, "<script>");
                            }
                            entries.addAll(JsSymbolIndexExtractor.extractJsIndexEntries(snippet, cleanRel, 0, baseLine, jsTree));
                            for (SymbolEntry s : JsSymbolIndexExtractor.extractJsSymbolsFromTree(docUri, snippet, jsTree)) {
                                LspPosition start = new LspPosition(s.range.start.line + baseLine, s.range.start.character);
                                LspPosition end = new LspPosition(s.range.end.line + baseLine, s.range.end.character);
                                symbolEntries.add(new SymbolEntry(s.name, s.uri, new LspRange(start, end), s.kind, s.detail));
                            }
                        }
                    }
                }
            }
        }

        List<IndexSymbolEntry> scriptGlobals = new ArrayList<>(scriptSymbols.size());
        for (CompletionItem ci : scriptSymbols.values()) {
            String name = ci.getEffectiveInsertText();
            if (name != null && SymbolSyntaxUtils.isValidJsIdentifier(name)) {
                scriptGlobals.add(new IndexSymbolEntry(
                        SymbolKey.jsGlobal(cleanRel, name), name,
                        IndexSymbolEntry.KIND_JS_GLOBAL, IndexSymbolEntry.FLAG_NONE, 0, 1, "<script>"));
            }
        }
        return scriptGlobals;
    }

    @NonNull
    @Override
    public List<LinkedScriptRef> extractLinkedScriptRefs(@NonNull File htmlFile, @NonNull String content) {
        List<HtmlAutoCompleteEngine.LinkedJsScript> links =
                HtmlAutoCompleteEngine.extractLinkedJsScripts(content, htmlFile);
        if (links.isEmpty()) {
            return Collections.emptyList();
        }
        List<LinkedScriptRef> out = new ArrayList<>(links.size());
        for (HtmlAutoCompleteEngine.LinkedJsScript link : links) {
            if (link != null && link.file != null) {
                out.add(new LinkedScriptRef(link.file, link.isModule));
            }
        }
        return out;
    }
}
