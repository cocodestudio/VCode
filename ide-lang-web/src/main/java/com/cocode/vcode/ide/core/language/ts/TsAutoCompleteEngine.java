package com.cocode.vcode.ide.core.language.ts;

import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.completion.staticdata.TsSpecification;
import com.cocode.vcode.ide.core.language.api.CompletionRanker;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.language.js.CompletionRequestContext;
import com.cocode.vcode.ide.core.language.js.JsAutoCompleteEngine;
import com.cocode.vcode.ide.core.language.js.JsContextScanner;
import com.cocode.vcode.ide.core.language.js.JsKeywords;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.jsdoc.JsDocCompletionProvider;
import com.cocode.vcode.ide.core.language.js.jsdoc.JsDocContextDetector;
import com.cocode.vcode.ide.core.language.treesitter.CstContextResolver;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.presentation.CompletionPresentationNormalizer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Autocomplete engine for TypeScript and TSX files.
 *
 * Backed by {@link TsSpecification} loaded from {@code data/typescript.json} for type-position
 * primitives, utility types, built-in/DOM types, keywords, and comment/triple-slash directives,
 * while delegating member accesses and standard JS expressions to {@link JsAutoCompleteEngine}.
 */
public class TsAutoCompleteEngine extends JsAutoCompleteEngine {

    private static final Pattern TRIPLE_SLASH_DIRECTIVE_PATTERN =
            Pattern.compile("^\\s*///\\s*(?:<[^\\n>]*)?$");
    private static final Pattern COMMENT_TS_DIRECTIVE_PATTERN =
            Pattern.compile("^\\s*//\\s*(@(?:ts[a-z-]*)?)$");

    public TsAutoCompleteEngine() {
        super();
    }

    /**
     * Kept for caller compatibility while the TS engine is pure Java.
     */
    public TsAutoCompleteEngine(Object ignoredContext) {
        this();
    }

    @Override
    protected String getLanguageId() {
        return "typescript";
    }

    @Override
    public String getTriggerCharacters() {
        return ".'\"`/@({*:<$";
    }

    @Override
    public List<CompletionItem> getSuggestions(String fullText, int cursorPos) {
        return getSuggestions(fullText, cursorPos, null);
    }

    @Override
    public List<CompletionItem> getSuggestions(String fullText, int cursorPos, @Nullable CompletionRequestContext requestContext) {
        if (fullText == null || cursorPos < 0 || cursorPos > fullText.length())
            return new ArrayList<>();

        JsDocContextDetector.JsDocContext jsDocCtx = JsDocContextDetector.detect(fullText, cursorPos);
        if (jsDocCtx.kind != JsDocContextDetector.Kind.NONE) {
            ensureDocumentIndexed(fullText, requestContext);
            return JsDocCompletionProvider.provide(
                    fullText, cursorPos, jsDocCtx, getCachedTree(), true,
                    requestContext != null ? requestContext.getLinkedScripts() : null);
        }

        ensureDocumentIndexed(fullText, requestContext);

        boolean isEmbedded = requestContext != null && requestContext.isEmbeddedRegion();
        JsContextScanner.JsContext ctx;
        try (CstLease lease = isEmbedded ? null : acquireActiveCstLease(fullText, "typescript")) {
            ctx = CstContextResolver.resolveJsContextFromLease(lease, fullText, cursorPos, true);
        }

        // 1. Offer TS comment/triple-slash directives inside matching line comments; suppress all others
        if (ctx.type == JsContextScanner.ContextType.STRING_OR_COMMENT) {
            if (ctx.isInsideComment) {
                List<CompletionItem> directives = getDirectiveSuggestions(fullText, cursorPos);
                if (!directives.isEmpty()) {
                    return directives;
                }
            }
            return Collections.emptyList();
        }

        // 2. Import / require module path completion (relative project files or bare npm packages)
        if (ctx.type == JsContextScanner.ContextType.IMPORT_PATH) {
            if (ctx.isRelativeImport) {
                return buildFileCompletions(ctx.importPath);
            } else {
                List<CompletionItem> bare = buildBareImportSuggestions(ctx.importPath);
                if (bare != null && !bare.isEmpty()) return bare;
                return buildFileCompletions(ctx.importPath);
            }
        }

        // 3. Named import and export clause completions
        if (ctx.type == JsContextScanner.ContextType.IMPORT_CLAUSE || ctx.type == JsContextScanner.ContextType.IMPORT_TYPE) {
            List<CompletionItem> importExport = getImportExportSuggestions(fullText, cursorPos, ctx.word);
            if (importExport != null) return importExport;
        }

        // 4. Dot-member access completions (strictly isolated to object members)
        if (ctx.type == JsContextScanner.ContextType.DOT_MEMBER) {
            return super.getSuggestions(fullText, cursorPos, requestContext);
        }

        // 5. TypeScript type annotation, generic type argument, or type assertion positions
        if (ctx.type == JsContextScanner.ContextType.TYPE_ANNOTATION
                || ctx.type == JsContextScanner.ContextType.GENERIC_TYPE
                || ctx.type == JsContextScanner.ContextType.TYPE_ASSERTION) {
            return getTypeAnnotationSuggestions(fullText, cursorPos, ctx.word);
        }

        // 6. Interface or type alias body member positions
        if (ctx.type == JsContextScanner.ContextType.INTERFACE_MEMBER) {
            return Collections.emptyList();
        }

        // 7. Check if cursor is inside an object literal conforming to an interface
        List<CompletionItem> ifaceProps = getInterfacePropertySuggestions(fullText, cursorPos, ctx.word);
        if (ifaceProps != null && !ifaceProps.isEmpty()) {
            return ifaceProps;
        }

        // 8. Event name string completions
        if (ctx.type == JsContextScanner.ContextType.EVENT_NAME) {
            return super.getSuggestions(fullText, cursorPos, requestContext);
        }

        // 9. DOM getElementById ID completions
        if (ctx.type == JsContextScanner.ContextType.GET_ELEMENT_BY_ID) {
            return super.getSuggestions(fullText, cursorPos, requestContext);
        }

        // 10. DOM querySelector CSS selector completions
        if (ctx.type == JsContextScanner.ContextType.DOM_SELECTOR) {
            return super.getSuggestions(fullText, cursorPos, requestContext);
        }

        // 11. Fallback check for type annotation position
        if (isTypeAnnotationPosition(fullText, cursorPos, ctx.word)) {
            return getTypeAnnotationSuggestions(fullText, cursorPos, ctx.word);
        }

        // 12. Lexical scope, globals and keywords
        List<CompletionItem> base = super.getSuggestions(fullText, cursorPos, requestContext);
        if (ctx.word.isEmpty()) return base;

        TsSpecification tsSpec = StaticCompletionLoader.getTsSpecification();
        List<CompletionItem> tsCandidates = new ArrayList<>();
        if (tsSpec != null && !tsSpec.isEmpty()) {
            for (TsSpecification.KeywordEntry entry : tsSpec.keywords) {
                CompletionItem item = new CompletionItem(entry.name, entry.name, "", CompletionItem.Type.KEYWORD, 0);
                CompletionPresentationNormalizer.applyKind(item, "js.keyword");
                if (!entry.description.isEmpty()) {
                    item.setDocumentation(TsSpecification.formatKeywordMarkdown(entry));
                }
                item.setProximityBoost(80);
                item.setReplaceLength(ctx.word.length());
                tsCandidates.add(item);
            }
        } else {
            for (String kw : JsKeywords.TS_KEYWORDS) {
                CompletionItem item = new CompletionItem(kw, kw, "", CompletionItem.Type.KEYWORD, 0);
                CompletionPresentationNormalizer.applyKind(item, "js.keyword");
                item.setProximityBoost(80);
                item.setReplaceLength(ctx.word.length());
                tsCandidates.add(item);
            }
        }

        List<CompletionItem> rankedTsItems = CompletionRanker.filterAndRank(tsCandidates, ctx.word, MAX_SUGGESTIONS);
        Map<String, CompletionItem> dedup = new LinkedHashMap<>();
        for (CompletionItem ci : rankedTsItems) {
            if (ci.getLabel() != null) {
                dedup.put(ci.getLabel(), ci);
            }
        }
        for (CompletionItem ci : base) {
            if (ci.getLabel() == null) continue;
            CompletionItem existing = dedup.get(ci.getLabel());
            if (existing == null) {
                dedup.put(ci.getLabel(), ci);
            } else if (existing.getType() == CompletionItem.Type.KEYWORD) {
                if (ci.getType() == CompletionItem.Type.VALUE) {
                    dedup.put(ci.getLabel(), ci);
                } else if (ci.getType() == CompletionItem.Type.SNIPPET || ci.getSortScore() > existing.getSortScore()) {
                    if (ci.getDocumentation() == null || ci.getDocumentation().isEmpty()) {
                        ci.setDocumentation(existing.getDocumentation());
                    }
                    dedup.put(ci.getLabel(), ci);
                }
            } else if (ci.getSortScore() > existing.getSortScore()) {
                dedup.put(ci.getLabel(), ci);
            }
        }
        List<CompletionItem> result = new ArrayList<>(dedup.values());
        CompletionRanker.sortByRank(result);
        return result.size() > MAX_SUGGESTIONS ? result.subList(0, MAX_SUGGESTIONS) : result;
    }

    /**
     * Checks if the cursor is at a position expecting a type annotation, delegating
     * to {@link JsContextScanner#isTypeAnnotationPosition(String, int, String)}.
     */
    public static boolean isTypeAnnotationPosition(String text, int cursorPos, String word) {
        return JsContextScanner.isTypeAnnotationPosition(text, cursorPos, word);
    }

    private List<CompletionItem> getDirectiveSuggestions(String fullText, int cursorPos) {
        int lineStart = cursorPos;
        while (lineStart > 0 && fullText.charAt(lineStart - 1) != '\n' && fullText.charAt(lineStart - 1) != '\r') {
            lineStart--;
        }
        String lineBefore = fullText.substring(lineStart, cursorPos);
        TsSpecification tsSpec = StaticCompletionLoader.getTsSpecification();
        if (tsSpec == null || tsSpec.isEmpty()) {
            return Collections.emptyList();
        }

        if (TRIPLE_SLASH_DIRECTIVE_PATTERN.matcher(lineBefore).matches()) {
            int tripleSlashStart = lineBefore.indexOf("///");
            int replaceLen = Math.max(0, lineBefore.length() - tripleSlashStart);
            int replaceAfterLen = 0;
            if (cursorPos < fullText.length()) {
                char next = fullText.charAt(cursorPos);
                if (next == '>') {
                    replaceAfterLen = 1;
                } else if (next == '/' && cursorPos + 1 < fullText.length() && fullText.charAt(cursorPos + 1) == '>') {
                    replaceAfterLen = 2;
                }
            }
            List<CompletionItem> items = new ArrayList<>();
            for (TsSpecification.DirectiveEntry entry : tsSpec.directives) {
                if (!"tripleSlash".equals(entry.kind)) continue;
                CompletionItem ci = new CompletionItem(entry.name, entry.snippet, "directive", CompletionItem.Type.SNIPPET, 0);
                ci.setSnippet(true);
                ci.setFilterText(entry.name);
                ci.setDocumentation(TsSpecification.formatDirectiveMarkdown(entry));
                CompletionPresentationNormalizer.applyKind(ci, "ts.directive");
                ci.setProximityBoost(120);
                ci.setReplaceLength(replaceLen);
                ci.setReplaceAfterLength(replaceAfterLen);
                items.add(ci);
            }
            return items;
        }

        Matcher commentMatcher = COMMENT_TS_DIRECTIVE_PATTERN.matcher(lineBefore);
        if (commentMatcher.matches()) {
            String typed = commentMatcher.group(1);
            String lowerTyped = typed.toLowerCase(Locale.ROOT);
            List<CompletionItem> items = new ArrayList<>();
            for (TsSpecification.DirectiveEntry entry : tsSpec.directives) {
                if (!"comment".equals(entry.kind)) continue;
                if (!entry.name.toLowerCase(Locale.ROOT).startsWith(lowerTyped)) continue;
                CompletionItem ci = new CompletionItem(entry.name, entry.snippet, "directive", CompletionItem.Type.SNIPPET, 0);
                ci.setSnippet(true);
                ci.setFilterText(entry.name);
                ci.setDocumentation(TsSpecification.formatDirectiveMarkdown(entry));
                CompletionPresentationNormalizer.applyKind(ci, "ts.directive");
                ci.setProximityBoost("@ts-ignore".equals(entry.name) ? 110 : 120);
                ci.setReplaceLength(typed.length());
                items.add(ci);
            }
            CompletionRanker.sortByRank(items);
            return items;
        }

        return Collections.emptyList();
    }

    private List<CompletionItem> getTypeAnnotationSuggestions(String fullText, int cursorPos, String word) {
        Map<String, CompletionItem> items = new LinkedHashMap<>();

        // Document symbols (interfaces, enums, type aliases, classes)
        JsSyntaxTree tree = getCachedTree();
        if (tree != null) {
            for (int i = 1; i < tree.nodeCount; i++) {
                int id = tree.nodesByOffset != null && i < tree.nodesByOffset.length ? tree.nodesByOffset[i] : i;
                int type = tree.nodeType[id];
                if (type == JsSyntaxTree.N_INTERFACE || type == JsSyntaxTree.N_ENUM ||
                        type == JsSyntaxTree.N_TYPE_ALIAS || type == JsSyntaxTree.N_CLASS_DECL) {
                    String name = tree.nodeName[id];
                    if (name != null && !name.isEmpty() && !items.containsKey(name)) {
                        String kindKey = type == JsSyntaxTree.N_INTERFACE ? "js.interface" :
                                (type == JsSyntaxTree.N_ENUM ? "js.enum" :
                                        (type == JsSyntaxTree.N_TYPE_ALIAS ? "js.type" : "js.class"));
                        CompletionItem ci = new CompletionItem(name, name, "", CompletionItem.Type.VALUE, 0);
                        CompletionPresentationNormalizer.applyKind(ci, kindKey);
                        ci.setProximityBoost(160);
                        ci.setReplaceLength(word.length());
                        items.put(name, ci);
                    }
                }
            }
        }

        // Project-wide symbols from index
        Set<String> projectClasses = WorkspaceIndex.getInstance().getAllClassNames();
        if (projectClasses != null) {
            for (String cls : projectClasses) {
                if (cls != null && !cls.isEmpty() && !items.containsKey(cls)) {
                    CompletionItem ci = new CompletionItem(cls, cls, "", CompletionItem.Type.VALUE, 0);
                    CompletionPresentationNormalizer.applyKind(ci, "js.type");
                    ci.setProximityBoost(120);
                    ci.setReplaceLength(word.length());
                    items.put(cls, ci);
                }
            }
        }

        TsSpecification tsSpec = StaticCompletionLoader.getTsSpecification();
        if (tsSpec != null && !tsSpec.isEmpty()) {
            // Built-in primitives
            for (TsSpecification.PrimitiveTypeEntry prim : tsSpec.primitiveTypes) {
                if (!items.containsKey(prim.name)) {
                    CompletionItem ci = new CompletionItem(prim.name, prim.name, prim.detail, CompletionItem.Type.KEYWORD, 0);
                    CompletionPresentationNormalizer.applyKind(ci, "ts.primitive");
                    ci.setDocumentation(TsSpecification.formatPrimitiveMarkdown(prim));
                    ci.setProximityBoost(100);
                    ci.setReplaceLength(word.length());
                    items.put(prim.name, ci);
                }
            }

            // Utility types with TextMate generic snippet templates
            for (TsSpecification.UtilityTypeEntry util : tsSpec.utilityTypes) {
                if (!items.containsKey(util.name)) {
                    CompletionItem ci = new CompletionItem(util.name, util.snippet, util.signature, CompletionItem.Type.BUILTIN, 0);
                    ci.setSnippet(true);
                    CompletionPresentationNormalizer.applyKind(ci, "ts.utility");
                    ci.setDocumentation(TsSpecification.formatUtilityTypeMarkdown(util));
                    ci.setProximityBoost(80);
                    ci.setReplaceLength(word.length());
                    items.put(util.name, ci);
                }
            }

            // Built-in library and DOM types
            for (TsSpecification.BuiltinTypeEntry builtin : tsSpec.builtinTypes) {
                if (!items.containsKey(builtin.name)) {
                    String insertText = builtin.snippet != null ? builtin.snippet : builtin.name;
                    CompletionItem ci = new CompletionItem(builtin.name, insertText, builtin.detail, CompletionItem.Type.BUILTIN, 0);
                    if (builtin.snippet != null) {
                        ci.setSnippet(true);
                    }
                    CompletionPresentationNormalizer.applyKind(ci, "js.type");
                    ci.setDocumentation(TsSpecification.formatBuiltinTypeMarkdown(builtin));
                    ci.setProximityBoost(60);
                    ci.setReplaceLength(word.length());
                    items.put(builtin.name, ci);
                }
            }
        }

        List<CompletionItem> candidateList = new ArrayList<>(items.values());
        return CompletionRanker.filterAndRank(candidateList, word, MAX_SUGGESTIONS);
    }

    private List<CompletionItem> getInterfacePropertySuggestions(String fullText, int cursorPos, String word) {
        int openBrace = -1;
        int depth = 0;
        for (int i = cursorPos - word.length() - 1; i >= 0; i--) {
            char c = fullText.charAt(i);
            if (c == '}') depth++;
            else if (c == '{') {
                if (depth > 0) depth--;
                else {
                    openBrace = i;
                    break;
                }
            } else if (c == ';') {
                break;
            }
        }
        if (openBrace <= 0) return null;

        int scan = openBrace - 1;
        while (scan >= 0 && Character.isWhitespace(fullText.charAt(scan))) scan--;
        if (scan < 0 || fullText.charAt(scan) != '=') return null;
        scan--;
        while (scan >= 0 && Character.isWhitespace(fullText.charAt(scan))) scan--;
        int typeEnd = scan + 1;
        while (scan >= 0 && (Character.isJavaIdentifierPart(fullText.charAt(scan)) || fullText.charAt(scan) == '<' || fullText.charAt(scan) == '>')) scan--;
        if (scan < 0 || scan >= typeEnd) return null;
        String typeName = fullText.substring(scan + 1, typeEnd).trim();
        int angle = typeName.indexOf('<');
        if (angle >= 0) typeName = typeName.substring(0, angle).trim();
        if (typeName.isEmpty()) return null;

        int beforeType = scan;
        while (beforeType >= 0 && Character.isWhitespace(fullText.charAt(beforeType))) beforeType--;
        if (beforeType < 0 || fullText.charAt(beforeType) != ':') return null;

        JsSyntaxTree tree = getCachedTree();
        if (tree == null) return null;
        int ifaceNode = TsParser.findInterfaceOrType(tree, typeName);
        if (ifaceNode <= 0 || tree.nodeType[ifaceNode] != JsSyntaxTree.N_INTERFACE) return null;

        List<CompletionItem> results = new ArrayList<>();
        String lower = word.toLowerCase();
        int child = tree.nodeChild[ifaceNode];
        while (child > 0 && child < tree.nodeCount) {
            if (tree.nodeType[child] == JsSyntaxTree.N_PROPERTY || tree.nodeType[child] == JsSyntaxTree.N_METHOD) {
                String pName = tree.nodeName[child];
                if (pName != null && !pName.isEmpty()) {
                    String cleanName = pName.endsWith("?") ? pName.substring(0, pName.length() - 1) : pName;
                    if (cleanName.toLowerCase().startsWith(lower)) {
                        String typeAnn = tree.nodeTypeAnn[child];
                        CompletionItem ci = new CompletionItem(cleanName, cleanName + ": $0", "", CompletionItem.Type.VALUE, 0);
                        ci.setSnippet(true);
                        if (typeAnn != null && !typeAnn.isEmpty()) {
                            CompletionPresentationNormalizer.applyInlineAndKind(ci, ": " + typeAnn, "js.property");
                        } else {
                            CompletionPresentationNormalizer.applyKind(ci, "js.property");
                        }
                        ci.setSortScore(120);
                        ci.setReplaceLength(word.length());
                        results.add(ci);
                    }
                }
            }
            child = tree.nodeSibling[child];
        }
        return results;
    }
}
