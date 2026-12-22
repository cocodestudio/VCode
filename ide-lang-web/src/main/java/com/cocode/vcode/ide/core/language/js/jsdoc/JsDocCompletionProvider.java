package com.cocode.vcode.ide.core.language.js.jsdoc;

import com.cocode.vcode.ide.core.completion.staticdata.JsDocSpec;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.language.api.CompletionRanker;
import com.cocode.vcode.ide.core.language.js.JsLexer;
import com.cocode.vcode.ide.core.language.js.JsParser;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.LinkedScriptSource;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.InsertTextFormat;
import com.cocode.vcode.ide.core.lsp.presentation.CompletionPresentationNormalizer;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.snippet.TextMateSnippetParser;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Data-driven JSDoc completion provider backed by {@code data/jsdoc.json}
 * ({@link StaticCompletionLoader#getJsDocSpecification()}), {@link JsSyntaxTree},
 * and {@link WorkspaceIndex}.
 */
public final class JsDocCompletionProvider {

    private JsDocCompletionProvider() {
    }

    @NonNull
    public static List<CompletionItem> provide(@NonNull String fullText,
                                               int cursorPos,
                                               @NonNull JsDocContextDetector.JsDocContext ctx,
                                               @Nullable JsSyntaxTree tree,
                                               boolean isTypeScript) {
        return provide(fullText, cursorPos, ctx, tree, isTypeScript, null);
    }

    @NonNull
    public static List<CompletionItem> provide(@NonNull String fullText,
                                               int cursorPos,
                                               @NonNull JsDocContextDetector.JsDocContext ctx,
                                               @Nullable JsSyntaxTree tree,
                                               boolean isTypeScript,
                                               @Nullable List<LinkedScriptSource> linkedScripts) {
        if (ctx.kind == JsDocContextDetector.Kind.NONE || ctx.kind == JsDocContextDetector.Kind.PROSE) {
            return Collections.emptyList();
        }

        JsDocSpec spec = StaticCompletionLoader.getJsDocSpecification();
        switch (ctx.kind) {
            case DOC_STUB_TRIGGER:
                return provideDocStub(fullText, cursorPos, ctx, tree, isTypeScript);
            case BLOCK_TAG:
                return provideBlockTags(spec, cursorPos, ctx, isTypeScript);
            case INLINE_TAG:
                return provideInlineTags(spec, fullText, cursorPos, ctx);
            case TAG_KEYWORD_VALUE:
                return provideTagValues(spec, ctx);
            case TYPE_EXPR:
                return provideTypes(spec, fullText, cursorPos, ctx, tree, linkedScripts);
            case PARAM_NAME:
                return provideParamNames(fullText, ctx, tree);
            case TEMPLATE_NAME:
                return provideTemplateNames(fullText, ctx);
            case SYMBOL_LINK:
                return provideSymbolLinks(fullText, cursorPos, ctx, tree, linkedScripts);
            default:
                return Collections.emptyList();
        }
    }

    private static List<CompletionItem> provideDocStub(String fullText,
                                                       int cursorPos,
                                                       JsDocContextDetector.JsDocContext ctx,
                                                       @Nullable JsSyntaxTree tree,
                                                       boolean isTypeScript) {
        String snippet = JsDocStubGenerator.generateSnippet(fullText, ctx.commentEnd, tree, isTypeScript);
        CompletionItem item = new CompletionItem(
                "/** ... */",
                snippet,
                "Generate JSDoc comment",
                CompletionItem.Type.SNIPPET,
                0);
        item.setInsertTextFormat(InsertTextFormat.SNIPPET);
        item.setReplaceLength(Math.max(0, cursorPos - ctx.replaceStartOffset));
        // If "*/" immediately follows cursorPos (e.g. "/**|*/"), consume it to avoid "*/ */"
        if (cursorPos + 2 <= fullText.length() && fullText.startsWith("*/", cursorPos)) {
            item.setReplaceAfterLength(2);
        }
        CompletionPresentationNormalizer.applyKind(item, "js.snippet");
        item.setSortScore(200);
        return Collections.singletonList(item);
    }

    private static List<CompletionItem> provideBlockTags(JsDocSpec spec,
                                                         int cursorPos,
                                                         JsDocContextDetector.JsDocContext ctx,
                                                         boolean isTypeScript) {
        if (spec.blockTags.isEmpty()) {
            return Collections.emptyList();
        }
        String query = ctx.prefix.toLowerCase(Locale.ROOT);
        int replaceLen = Math.max(0, cursorPos - ctx.replaceStartOffset);
        List<CompletionItem> items = new ArrayList<>();

        for (JsDocSpec.TagSpec tag : spec.blockTags) {
            if (!matchesQuery(tag.name, query)) continue;
            String insert = isTypeScript ? tag.tsSnippet : tag.jsSnippet;
            boolean hasSnippet = TextMateSnippetParser.containsSnippetSyntax(insert);
            CompletionItem item = new CompletionItem(
                    tag.name,
                    insert,
                    tag.detail,
                    hasSnippet ? CompletionItem.Type.SNIPPET : CompletionItem.Type.KEYWORD,
                    0);
            item.setInsertTextFormat(hasSnippet ? InsertTextFormat.SNIPPET : InsertTextFormat.PLAIN_TEXT);
            item.setReplaceLength(replaceLen);
            if (!tag.doc.isEmpty()) {
                item.setDocumentation(tag.doc);
            }
            CompletionPresentationNormalizer.applyKind(item, "js.keyword");
            item.setSortScore(tag.priority);
            items.add(item);
        }

        CompletionRanker.sortByRank(items);
        return clampSuggestions(items);
    }

    private static List<CompletionItem> provideInlineTags(JsDocSpec spec,
                                                          String fullText,
                                                          int cursorPos,
                                                          JsDocContextDetector.JsDocContext ctx) {
        if (spec.inlineTags.isEmpty()) {
            return Collections.emptyList();
        }
        String query = ctx.prefix.toLowerCase(Locale.ROOT);
        int replaceLen = Math.max(0, cursorPos - ctx.replaceStartOffset);
        int replaceAfterLen = (cursorPos < fullText.length() && fullText.charAt(cursorPos) == '}') ? 1 : 0;
        List<CompletionItem> items = new ArrayList<>();

        for (JsDocSpec.InlineTagSpec tag : spec.inlineTags) {
            if (!matchesQuery(tag.name, query)) continue;
            CompletionItem item = new CompletionItem(
                    tag.name,
                    tag.snippet,
                    tag.detail,
                    CompletionItem.Type.SNIPPET,
                    0);
            item.setInsertTextFormat(InsertTextFormat.SNIPPET);
            item.setReplaceLength(replaceLen);
            if (replaceAfterLen > 0) {
                item.setReplaceAfterLength(replaceAfterLen);
            }
            if (!tag.doc.isEmpty()) {
                item.setDocumentation(tag.doc);
            }
            CompletionPresentationNormalizer.applyKind(item, "js.snippet");
            item.setSortScore(100);
            items.add(item);
        }
        CompletionRanker.sortByRank(items);
        return clampSuggestions(items);
    }

    private static List<CompletionItem> provideTagValues(JsDocSpec spec, JsDocContextDetector.JsDocContext ctx) {
        List<JsDocSpec.TagValueSpec> values = spec.tagValues.get(ctx.tagName);
        if (values == null || values.isEmpty()) {
            return Collections.emptyList();
        }
        String query = ctx.prefix.toLowerCase(Locale.ROOT);
        List<CompletionItem> items = new ArrayList<>();
        for (JsDocSpec.TagValueSpec val : values) {
            if (!matchesQuery(val.name, query)) continue;
            CompletionItem item = new CompletionItem(
                    val.name,
                    val.name,
                    ctx.tagName,
                    CompletionItem.Type.KEYWORD,
                    0);
            item.setReplaceLength(ctx.prefix.length());
            if (!val.doc.isEmpty()) {
                item.setDocumentation(val.doc);
            }
            CompletionPresentationNormalizer.applyKind(item, "js.keyword");
            item.setSortScore(100);
            items.add(item);
        }
        return clampSuggestions(items);
    }

    private static List<CompletionItem> provideTypes(JsDocSpec spec,
                                                     String fullText,
                                                     int cursorPos,
                                                     JsDocContextDetector.JsDocContext ctx,
                                                     @Nullable JsSyntaxTree tree,
                                                     @Nullable List<LinkedScriptSource> linkedScripts) {
        String query = ctx.prefix.toLowerCase(Locale.ROOT);
        int replaceLen = ctx.prefix.length();
        Map<String, CompletionItem> items = new LinkedHashMap<>();

        // 1. Local @typedef / @callback / @template types
        for (String localType : JsDocContextDetector.extractLocalJsDocTypes(fullText, cursorPos)) {
            if (!matchesQuery(localType, query)) continue;
            if (!items.containsKey(localType)) {
                CompletionItem ci = new CompletionItem(localType, localType, "JSDoc", CompletionItem.Type.VALUE, 0);
                ci.setReplaceLength(replaceLen);
                CompletionPresentationNormalizer.applyKind(ci, "js.type");
                ci.setSortScore(120);
                items.put(localType, ci);
            }
        }

        // 2. Current-file classes, interfaces, type aliases, enums
        if (tree != null) {
            for (int i = 1; i < tree.nodeCount; i++) {
                int id = tree.nodesByOffset != null && i < tree.nodesByOffset.length ? tree.nodesByOffset[i] : i;
                int type = tree.nodeType[id];
                if (type == JsSyntaxTree.N_INTERFACE || type == JsSyntaxTree.N_ENUM
                        || type == JsSyntaxTree.N_TYPE_ALIAS || type == JsSyntaxTree.N_CLASS_DECL) {
                    String name = tree.nodeName[id];
                    if (name != null && !name.isEmpty() && matchesQuery(name, query) && !items.containsKey(name)) {
                        String kindKey = type == JsSyntaxTree.N_INTERFACE ? "js.interface"
                                : (type == JsSyntaxTree.N_ENUM ? "js.enum"
                                : (type == JsSyntaxTree.N_TYPE_ALIAS ? "js.type" : "js.class"));
                        CompletionItem ci = new CompletionItem(name, name, "", CompletionItem.Type.VALUE, 0);
                        ci.setReplaceLength(replaceLen);
                        CompletionPresentationNormalizer.applyKind(ci, kindKey);
                        ci.setSortScore(110);
                        items.put(name, ci);
                    }
                }
            }
        }

        // 3. Linked classic <script src="..."> @typedef / @callback & type declarations
        if (linkedScripts != null && !linkedScripts.isEmpty()) {
            for (int li = linkedScripts.size() - 1; li >= 0; li--) {
                LinkedScriptSource src = linkedScripts.get(li);
                if (src == null || src.getContent().isEmpty()) continue;
                String content = src.getContent();
                String origin = src.getFile().getName();
                for (String linkedType : JsDocContextDetector.extractLocalJsDocTypes(content, content.length())) {
                    if (!matchesQuery(linkedType, query) || items.containsKey(linkedType)) continue;
                    CompletionItem ci = new CompletionItem(linkedType, linkedType, origin, CompletionItem.Type.VALUE, 0);
                    ci.setReplaceLength(replaceLen);
                    CompletionPresentationNormalizer.applyOrigin(ci, null, origin);
                    ci.setSortScore(108);
                    items.put(linkedType, ci);
                }
                addLinkedTreeSymbols(content, origin, query, replaceLen, true, items, 105, 0);
            }
        }

        // 4. Project-wide workspace classes/types
        try {
            Set<String> projectClasses = WorkspaceIndex.getInstance().getAllClassNames();
            if (projectClasses != null) {
                for (String cls : projectClasses) {
                    if (cls != null && !cls.isEmpty() && matchesQuery(cls, query) && !items.containsKey(cls)) {
                        CompletionItem ci = new CompletionItem(cls, cls, "", CompletionItem.Type.VALUE, 0);
                        ci.setReplaceLength(replaceLen);
                        CompletionPresentationNormalizer.applyKind(ci, "js.type");
                        ci.setSortScore(100);
                        items.put(cls, ci);
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        // 4. Data-driven built-in / primitive / utility / web types from jsdoc.json
        for (JsDocSpec.TypeSpec t : spec.types) {
            if (!matchesQuery(t.name, query) || items.containsKey(t.name)) continue;
            boolean hasSnippet = TextMateSnippetParser.containsSnippetSyntax(t.snippet);
            CompletionItem ci = new CompletionItem(
                    t.name,
                    t.snippet,
                    t.detail,
                    hasSnippet ? CompletionItem.Type.SNIPPET : CompletionItem.Type.KEYWORD,
                    0);
            ci.setInsertTextFormat(hasSnippet ? InsertTextFormat.SNIPPET : InsertTextFormat.PLAIN_TEXT);
            ci.setReplaceLength(replaceLen);
            if (!t.doc.isEmpty()) {
                ci.setDocumentation(t.doc);
            }
            String kindKey = "primitive".equals(t.category) ? "ts.primitive" : "ts.utility";
            CompletionPresentationNormalizer.applyKind(ci, kindKey);
            int score = "primitive".equals(t.category) ? 90 : ("utility".equals(t.category) ? 85 : 80);
            ci.setSortScore(score);
            items.put(t.name, ci);
        }

        List<CompletionItem> result = new ArrayList<>(items.values());
        CompletionRanker.sortByRank(result);
        return clampSuggestions(result);
    }

    private static List<CompletionItem> provideParamNames(String fullText,
                                                          JsDocContextDetector.JsDocContext ctx,
                                                          @Nullable JsSyntaxTree tree) {
        JsDocStubGenerator.DeclInfo decl = JsDocStubGenerator.analyzeNextDeclaration(fullText, ctx.commentEnd, tree);
        if (decl == null) {
            return Collections.emptyList();
        }
        String query = ctx.prefix.toLowerCase(Locale.ROOT);
        int replaceLen = ctx.prefix.length();
        List<CompletionItem> items = new ArrayList<>();

        if (!ctx.qualifierPrefix.isEmpty()) {
            List<String> props = decl.destructuredProps.get(ctx.qualifierPrefix);
            if (props != null) {
                for (int i = 0; i < props.size(); i++) {
                    String prop = props.get(i);
                    if (!matchesQuery(prop, query)) continue;
                    CompletionItem ci = new CompletionItem(prop, prop, "property", CompletionItem.Type.VALUE, 0);
                    ci.setReplaceLength(replaceLen);
                    CompletionPresentationNormalizer.applyKind(ci, "js.property");
                    ci.setSortScore(120 - i);
                    items.add(ci);
                }
            }
            return clampSuggestions(items);
        }

        for (int i = 0; i < decl.params.size(); i++) {
            JsDocStubGenerator.ParamInfo p = decl.params.get(i);
            if (ctx.documentedParams.contains(p.name) || !matchesQuery(p.name, query)) continue;
            CompletionItem ci = new CompletionItem(p.name, p.name, p.type, CompletionItem.Type.VALUE, 0);
            ci.setReplaceLength(replaceLen);
            CompletionPresentationNormalizer.applyKind(ci, "js.variable");
            ci.setSortScore(120 - i);
            items.add(ci);
        }
        return clampSuggestions(items);
    }

    private static List<CompletionItem> provideTemplateNames(String fullText,
                                                             JsDocContextDetector.JsDocContext ctx) {
        JsDocStubGenerator.DeclInfo decl = JsDocStubGenerator.analyzeNextDeclaration(fullText, ctx.commentEnd, null);
        if (decl == null || decl.typeParams.isEmpty()) {
            return Collections.emptyList();
        }
        String query = ctx.prefix.toLowerCase(Locale.ROOT);
        int replaceLen = ctx.prefix.length();
        List<CompletionItem> items = new ArrayList<>();
        for (int i = 0; i < decl.typeParams.size(); i++) {
            String tp = decl.typeParams.get(i);
            if (ctx.documentedTemplates.contains(tp) || !matchesQuery(tp, query)) continue;
            CompletionItem ci = new CompletionItem(tp, tp, "type parameter", CompletionItem.Type.VALUE, 0);
            ci.setReplaceLength(replaceLen);
            CompletionPresentationNormalizer.applyKind(ci, "js.type");
            ci.setSortScore(120 - i);
            items.add(ci);
        }
        return clampSuggestions(items);
    }

    private static List<CompletionItem> provideSymbolLinks(String fullText,
                                                           int cursorPos,
                                                           JsDocContextDetector.JsDocContext ctx,
                                                           @Nullable JsSyntaxTree tree,
                                                           @Nullable List<LinkedScriptSource> linkedScripts) {
        String query = ctx.prefix.toLowerCase(Locale.ROOT);
        int replaceLen = ctx.prefix.length();
        boolean typesOnly = "@extends".equals(ctx.tagName) || "@augments".equals(ctx.tagName)
                || "@implements".equals(ctx.tagName);
        Map<String, CompletionItem> items = new LinkedHashMap<>();

        if (!typesOnly) {
            for (String localType : JsDocContextDetector.extractLocalJsDocTypes(fullText, cursorPos)) {
                if (matchesQuery(localType, query) && !items.containsKey(localType)) {
                    CompletionItem ci = new CompletionItem(localType, localType, "JSDoc", CompletionItem.Type.VALUE, 0);
                    ci.setReplaceLength(replaceLen);
                    CompletionPresentationNormalizer.applyKind(ci, "js.type");
                    ci.setSortScore(120);
                    items.put(localType, ci);
                }
            }
        }

        if (tree != null) {
            for (int i = 1; i < tree.nodeCount; i++) {
                int id = tree.nodesByOffset != null && i < tree.nodesByOffset.length ? tree.nodesByOffset[i] : i;
                int type = tree.nodeType[id];
                String name = tree.nodeName[id];
                if (name == null || name.isEmpty()) continue;

                boolean isTypeDecl = type == JsSyntaxTree.N_CLASS_DECL || type == JsSyntaxTree.N_INTERFACE
                        || type == JsSyntaxTree.N_TYPE_ALIAS || type == JsSyntaxTree.N_ENUM;
                boolean isCallableOrVar = type == JsSyntaxTree.N_FUNC_DECL || type == JsSyntaxTree.N_VAR_DECL;
                if (typesOnly && !isTypeDecl) continue;
                if (!isTypeDecl && !isCallableOrVar) continue;

                if (matchesQuery(name, query) && !items.containsKey(name)) {
                    String kindKey = type == JsSyntaxTree.N_FUNC_DECL ? "js.function"
                            : (type == JsSyntaxTree.N_CLASS_DECL ? "js.class"
                            : (type == JsSyntaxTree.N_INTERFACE ? "js.interface" : "js.variable"));
                    CompletionItem ci = new CompletionItem(name, name, "", CompletionItem.Type.VALUE, 0);
                    ci.setReplaceLength(replaceLen);
                    CompletionPresentationNormalizer.applyKind(ci, kindKey);
                    ci.setSortScore(isTypeDecl ? 115 : 105);
                    items.put(name, ci);
                }
            }
        }

        if (linkedScripts != null && !linkedScripts.isEmpty()) {
            for (int li = linkedScripts.size() - 1; li >= 0; li--) {
                LinkedScriptSource src = linkedScripts.get(li);
                if (src == null || src.getContent().isEmpty()) continue;
                String content = src.getContent();
                String origin = src.getFile().getName();
                if (!typesOnly) {
                    for (String linkedType : JsDocContextDetector.extractLocalJsDocTypes(content, content.length())) {
                        if (matchesQuery(linkedType, query) && !items.containsKey(linkedType)) {
                            CompletionItem ci = new CompletionItem(linkedType, linkedType, origin, CompletionItem.Type.VALUE, 0);
                            ci.setReplaceLength(replaceLen);
                            CompletionPresentationNormalizer.applyOrigin(ci, null, origin);
                            ci.setSortScore(112);
                            items.put(linkedType, ci);
                        }
                    }
                }
                addLinkedTreeSymbols(content, origin, query, replaceLen, typesOnly, items, 108, 102);
            }
        }

        try {
            Set<String> projectClasses = WorkspaceIndex.getInstance().getAllClassNames();
            if (projectClasses != null) {
                for (String cls : projectClasses) {
                    if (cls != null && !cls.isEmpty() && matchesQuery(cls, query) && !items.containsKey(cls)) {
                        CompletionItem ci = new CompletionItem(cls, cls, "", CompletionItem.Type.VALUE, 0);
                        ci.setReplaceLength(replaceLen);
                        CompletionPresentationNormalizer.applyKind(ci, "js.class");
                        ci.setSortScore(95);
                        items.put(cls, ci);
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        List<CompletionItem> result = new ArrayList<>(items.values());
        CompletionRanker.sortByRank(result);
        return clampSuggestions(result);
    }

    private static void addLinkedTreeSymbols(@NonNull String content,
                                             @NonNull String origin,
                                             @NonNull String lowerQuery,
                                             int replaceLen,
                                             boolean typesOnly,
                                             @NonNull Map<String, CompletionItem> items,
                                             int typeScore,
                                             int valueScore) {
        JsSyntaxTree linkedTree;
        try {
            linkedTree = JsParser.parseTopLevel(content, JsLexer.tokenize(content));
        } catch (Throwable ignored) {
            return;
        }
        if (linkedTree == null) return;
        for (int i = 1; i < linkedTree.nodeCount; i++) {
            int type = linkedTree.nodeType[i];
            String name = linkedTree.nodeName[i];
            if (name == null || name.isEmpty() || items.containsKey(name)) continue;

            boolean isTypeDecl = type == JsSyntaxTree.N_CLASS_DECL || type == JsSyntaxTree.N_INTERFACE
                    || type == JsSyntaxTree.N_TYPE_ALIAS || type == JsSyntaxTree.N_ENUM;
            boolean isCallableOrVar = type == JsSyntaxTree.N_FUNC_DECL || type == JsSyntaxTree.N_VAR_DECL;
            if (typesOnly && !isTypeDecl) continue;
            if (!isTypeDecl && !isCallableOrVar) continue;
            if (!matchesQuery(name, lowerQuery)) continue;

            CompletionItem ci = new CompletionItem(name, name, origin, CompletionItem.Type.VALUE, 0);
            ci.setReplaceLength(replaceLen);
            CompletionPresentationNormalizer.applyOrigin(ci, null, origin);
            ci.setSortScore(isTypeDecl ? typeScore : valueScore);
            items.put(name, ci);
        }
    }

    private static boolean matchesQuery(String label, String lowerQuery) {
        if (lowerQuery.isEmpty()) return true;
        String lowerLabel = label.toLowerCase(Locale.ROOT);
        if (lowerLabel.startsWith(lowerQuery)) return true;
        return CompletionRanker.computeFuzzyScore(lowerLabel, lowerQuery) > 0;
    }

    private static List<CompletionItem> clampSuggestions(List<CompletionItem> items) {
        if (items.size() > CompletionRanker.DEFAULT_MAX_SUGGESTIONS) {
            return items.subList(0, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
        }
        return items;
    }
}
