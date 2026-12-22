package com.cocode.vcode.ide.core.language.js;

import com.cocode.vcode.ide.core.autocomplete.AutoCompleteEngine;
import com.cocode.vcode.ide.core.autocomplete.PathAutoCompleteEngine;
import com.cocode.vcode.ide.core.completion.staticdata.JsStaticCompletionDispatcher;
import com.cocode.vcode.ide.core.language.js.completion.JsBuiltinMemberCatalog;
import com.cocode.vcode.ide.core.language.js.completion.JsChainResolver;
import com.cocode.vcode.ide.core.language.js.completion.JsClassMemberResolver;
import com.cocode.vcode.ide.core.language.js.completion.JsImportCompletionProvider;
import com.cocode.vcode.ide.core.language.js.completion.JsMemberChainResolver;
import com.cocode.vcode.ide.core.language.js.completion.JsMemberCompletionProvider;
import com.cocode.vcode.ide.core.language.js.completion.JsScopeCompletionProvider;
import com.cocode.vcode.ide.core.language.js.completion.JsSemanticModelBuilder;
import com.cocode.vcode.ide.core.language.js.completion.JsTypeGuardAndAstResolver;
import com.cocode.vcode.ide.core.language.js.jsdoc.JsDocCompletionProvider;
import com.cocode.vcode.ide.core.language.js.jsdoc.JsDocContextDetector;
import com.cocode.vcode.ide.core.language.treesitter.CstContextResolver;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.presentation.CompletionPresentationNormalizer;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.snippet.TextMateSnippetRegistry;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Context-aware code completion orchestrator for JavaScript and TypeScript.
 *
 * <p>Delegates semantic indexing, import resolution, dot-member inference, and scope/DOM
 * completion to focused modules under {@code core.language.js.completion} while keeping
 * {@link AutoCompleteEngine} integration and thread-safe request state intact.
 */
public class JsAutoCompleteEngine extends AutoCompleteEngine {

    public static final Map<String, String> BuiltinTypeTable = JsBuiltinMemberCatalog.BUILTIN_TYPE_TABLE;

    private final List<CompletionItem> builtinItems = new ArrayList<>();
    private final ThreadLocal<JsDocumentAnalysis> currentAnalysis = new ThreadLocal<>();
    private volatile JsDocumentAnalysis lastAnalysis = JsDocumentAnalysis.EMPTY;

    private final ThreadLocal<List<CompletionItem>> threadScopedHtmlSymbols = new ThreadLocal<>();
    private final ThreadLocal<List<CompletionItem>> threadScopedHtmlIds = new ThreadLocal<>();
    private final ThreadLocal<List<CompletionItem>> threadScopedHtmlClasses = new ThreadLocal<>();
    private final ThreadLocal<Boolean> threadClassicScriptMode = new ThreadLocal<>();

    private final JsSemanticModelBuilder semanticModelBuilder = new JsSemanticModelBuilder();
    private final JsImportCompletionProvider importProvider = new JsImportCompletionProvider();
    private final JsMemberCompletionProvider memberProvider = new JsMemberCompletionProvider();
    private final JsScopeCompletionProvider scopeProvider = new JsScopeCompletionProvider();

    private PathAutoCompleteEngine pathEngine;
    private File workspaceRoot;

    public JsAutoCompleteEngine() {
        super();
        if (BuiltinTypeTable.isEmpty()) {
            loadBuiltinTypeTable();
        }
        loadKeywords();
    }

    /**
     * Kept for caller compatibility while the JS engine is pure Java.
     */
    public JsAutoCompleteEngine(Object ignoredContext) {
        this();
    }

    protected String getLanguageId() {
        return "javascript";
    }

    @Override
    public String getTriggerCharacters() {
        return ".'\"`/@({*:<$";
    }

    @NonNull
    public JsDocumentAnalysis getCurrentAnalysis() {
        JsDocumentAnalysis analysis = currentAnalysis.get();
        if (analysis != null) return analysis;
        return lastAnalysis != null ? lastAnalysis : JsDocumentAnalysis.EMPTY;
    }

    public void setScopedHtmlSymbols(@Nullable List<CompletionItem> symbols) {
        this.threadScopedHtmlSymbols.set(symbols != null ? Collections.unmodifiableList(new ArrayList<>(symbols)) : null);
    }

    public void setScopedHtmlIdsAndClasses(@Nullable List<CompletionItem> ids, @Nullable List<CompletionItem> classes) {
        this.threadScopedHtmlIds.set(ids != null ? Collections.unmodifiableList(new ArrayList<>(ids)) : null);
        this.threadScopedHtmlClasses.set(classes != null ? Collections.unmodifiableList(new ArrayList<>(classes)) : null);
    }

    public void setClassicScriptMode(boolean classicScriptMode) {
        this.threadClassicScriptMode.set(classicScriptMode);
    }

    public boolean isClassicScriptMode() {
        JsDocumentAnalysis analysis = currentAnalysis.get();
        if (analysis != null) return analysis.isClassicScriptMode();
        Boolean b = threadClassicScriptMode.get();
        return b != null && b;
    }

    public static synchronized void loadBuiltinTypeTable() {
        JsBuiltinMemberCatalog.loadBuiltinTypeTable();
    }

    public static synchronized void resetForTest() {
        JsBuiltinMemberCatalog.resetForTest();
        JsSemanticModelBuilder.clearAnalysisCache();
    }

    public static String getBuiltinType(String lookupType, String memberName) {
        return JsBuiltinMemberCatalog.getBuiltinType(lookupType, memberName);
    }

    public static String camelToKebabCase(String camel) {
        return JsBuiltinMemberCatalog.camelToKebabCase(camel);
    }

    public static String kebabToCamelCase(String kebab) {
        return JsBuiltinMemberCatalog.kebabToCamelCase(kebab);
    }

    public static List<CompletionItem> getCssStyleItems() {
        return JsBuiltinMemberCatalog.getCssStyleItems();
    }

    private PathAutoCompleteEngine getPathEngine() {
        if (pathEngine == null) {
            pathEngine = new PathAutoCompleteEngine();
            pathEngine.setWorkspaceRoot(workspaceRoot);
            pathEngine.setCurrentFile(currentFile);
        }
        return pathEngine;
    }

    @Override
    public void setCurrentFile(File file) {
        super.setCurrentFile(file);
        if (pathEngine != null) pathEngine.setCurrentFile(file);
    }

    public void setWorkspaceRoot(File root) {
        this.workspaceRoot = root;
        if (pathEngine != null) pathEngine.setWorkspaceRoot(root);
    }

    private void loadKeywords() {
        try {
            List<CompletionItem> items = JsStaticCompletionDispatcher.buildCompletions();
            if (items != null && !items.isEmpty()) builtinItems.addAll(items);
        } catch (Exception ignored) {
        }
        if (builtinItems.isEmpty()) {
            JsKeywords.ensureLoaded();
            for (String kw : JsKeywords.JS_KEYWORDS) {
                CompletionItem kwItem = new CompletionItem(kw, kw, "", CompletionItem.Type.KEYWORD, 0);
                CompletionPresentationNormalizer.applyKind(kwItem, "js.keyword");
                builtinItems.add(kwItem);
            }
            for (String b : JsKeywords.JS_BUILTINS) {
                CompletionItem bItem = new CompletionItem(b, b, "", CompletionItem.Type.BUILTIN, 0);
                CompletionPresentationNormalizer.applyKind(bItem, "js.builtin");
                builtinItems.add(bItem);
            }
        }
        try {
            List<CompletionItem> snippets = TextMateSnippetRegistry.getInstance().getSnippetCompletionItems(getLanguageId());
            if (snippets != null && !snippets.isEmpty()) builtinItems.addAll(snippets);
            if ("typescript".equals(getLanguageId())) {
                List<CompletionItem> jsSnippets = TextMateSnippetRegistry.getInstance().getSnippetCompletionItems("javascript");
                if (jsSnippets != null && !jsSnippets.isEmpty()) {
                    Set<String> existingLabels = new HashSet<>();
                    for (CompletionItem item : builtinItems) existingLabels.add(item.getLabel());
                    for (CompletionItem item : jsSnippets) {
                        if (existingLabels.add(item.getLabel())) builtinItems.add(item);
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    public List<CompletionItem> getSuggestions(String fullText, int cursorPos) {
        return getSuggestions(fullText, cursorPos, null);
    }

    public List<CompletionItem> getSuggestions(String fullText, int cursorPos, @Nullable CompletionRequestContext requestContext) {
        if (fullText == null || fullText.isEmpty()) return new ArrayList<>();
        JsDocumentAnalysis analysis = ensureDocumentIndexed(fullText, requestContext);
        currentAnalysis.set(analysis);
        try {
            return computeSuggestionsInternal(fullText, cursorPos, requestContext, analysis);
        } finally {
            currentAnalysis.remove();
        }
    }

    private List<CompletionItem> computeSuggestionsInternal(
            String fullText,
            int cursorPos,
            @Nullable CompletionRequestContext requestContext,
            @NonNull JsDocumentAnalysis analysis) {
        if (cursorPos < 0 || cursorPos > fullText.length()) return new ArrayList<>();

        String langId = getLanguageId();
        boolean isTs = "typescript".equals(langId);
        JsDocContextDetector.JsDocContext jsDocCtx = JsDocContextDetector.detect(fullText, cursorPos);
        if (jsDocCtx.kind != JsDocContextDetector.Kind.NONE) {
            return JsDocCompletionProvider.provide(
                    fullText, cursorPos, jsDocCtx, analysis.getSyntaxTree(), isTs,
                    requestContext != null ? requestContext.getLinkedScripts() : null);
        }

        boolean isEmbedded = requestContext != null && requestContext.isEmbeddedRegion();
        JsContextScanner.JsContext ctx;
        try (CstLease lease = isEmbedded ? null : acquireActiveCstLease(fullText, langId)) {
            ctx = CstContextResolver.resolveJsContextFromLease(lease, fullText, cursorPos, isTs);
        }

        if (isInsideComment(fullText, cursorPos) || ctx.type == JsContextScanner.ContextType.STRING_OR_COMMENT || ctx.isInsideComment) {
            return Collections.emptyList();
        }

        if (ctx.type == JsContextScanner.ContextType.IMPORT_PATH) {
            List<CompletionItem> catalogCompletions = buildCatalogPathCompletions(ctx.importPath);
            if (catalogCompletions != null && !catalogCompletions.isEmpty()) return catalogCompletions;
            if (ctx.isRelativeImport || ctx.importPath.isEmpty() || ctx.importPath.startsWith("./")) {
                List<CompletionItem> fileCompletions = buildFileCompletions(ctx.importPath);
                if (fileCompletions != null && !fileCompletions.isEmpty()) return fileCompletions;
            }
            return buildBareImportSuggestions(ctx.importPath);
        }

        if (ctx.type == JsContextScanner.ContextType.IMPORT_CLAUSE || ctx.type == JsContextScanner.ContextType.IMPORT_TYPE) {
            List<CompletionItem> importExport = getImportExportSuggestions(fullText, cursorPos, ctx.word);
            if (importExport != null) return importExport;
        }

        if (ctx.type == JsContextScanner.ContextType.EVENT_NAME) {
            return scopeProvider.getEventNameSuggestions(ctx.word);
        }

        if (ctx.type == JsContextScanner.ContextType.GET_ELEMENT_BY_ID) {
            return scopeProvider.getDomIdSuggestions(analysis, threadScopedHtmlIds.get(), ctx.word);
        }

        if (ctx.type == JsContextScanner.ContextType.DOM_CLASS_NAME) {
            return scopeProvider.getDomClassSuggestions(analysis, threadScopedHtmlClasses.get(), ctx.word);
        }

        if (ctx.type == JsContextScanner.ContextType.DOM_SELECTOR) {
            return scopeProvider.getDomSelectorSuggestions(
                    analysis, threadScopedHtmlIds.get(), threadScopedHtmlClasses.get(), ctx.word);
        }

        if (ctx.type == JsContextScanner.ContextType.DOT_MEMBER) {
            List<CompletionItem> members = memberProvider.getMemberCompletions(
                    fullText, ctx.dotOffset, ctx.word, ctx.receiverExpression, analysis, currentFile);
            return members != null ? members : Collections.emptyList();
        }

        List<CompletionItem> objKeys = scopeProvider.getObjectLiteralSuggestions(fullText, cursorPos, ctx.word, analysis);
        if (objKeys != null) return objKeys;

        if (ctx.word.isEmpty() && cursorPos > 0 && fullText.charAt(cursorPos - 1) == '(') {
            return Collections.emptyList();
        }

        String word = ctx.word;
        int checkDot = skipWhitespaceAndCommentsBack(fullText, cursorPos - word.length() - 1);
        if (checkDot >= 0 && fullText.charAt(checkDot) == '.'
                && !(checkDot >= 2 && fullText.charAt(checkDot - 1) == '.' && fullText.charAt(checkDot - 2) == '.')) {
            List<CompletionItem> members = memberProvider.getMemberCompletions(
                    fullText, checkDot, word, null, analysis, currentFile);
            return members != null ? members : Collections.emptyList();
        }

        return scopeProvider.getScopeAndGlobalSuggestions(
                fullText, cursorPos, word, langId, currentFile, requestContext, analysis, builtinItems);
    }

    protected List<CompletionItem> getImportExportSuggestions(String fullText, int cursorPos, String word) {
        return importProvider.getImportExportSuggestions(fullText, cursorPos, word, currentFile);
    }

    protected List<CompletionItem> buildBareImportSuggestions(String typedPath) {
        return importProvider.buildBareImportSuggestions(typedPath, currentFile, workspaceRoot);
    }

    protected List<CompletionItem> buildCatalogPathCompletions(String typedPath) {
        return importProvider.buildCatalogPathCompletions(typedPath, currentFile);
    }

    protected List<CompletionItem> buildFileCompletions(String typedPath) {
        return getPathEngine().getSuggestionsForPath(
                typedPath,
                (f, isDirectory) -> isDirectory
                        || JsImportCompletionProvider.isImportableFile(f.getName())
                        || (typedPath != null && typedPath.isEmpty()));
    }

    public static int skipWhitespaceAndCommentsBack(String text, int i) {
        return JsChainResolver.skipWhitespaceAndCommentsBack(text, i);
    }

    public static int findLineCommentOnLine(String text, int lineStart, int maxPos) {
        return JsChainResolver.findLineCommentOnLine(text, lineStart, maxPos);
    }

    public static String resolveAnalysisCacheKey(
            String text,
            @Nullable CompletionRequestContext requestContext,
            @Nullable File currentFile) {
        return JsSemanticModelBuilder.resolveAnalysisCacheKey(text, requestContext, currentFile);
    }

    public static void clearAnalysisCache() {
        JsSemanticModelBuilder.clearAnalysisCache();
    }

    protected void ensureDocumentIndexed(String text) {
        ensureDocumentIndexed(text, null);
    }

    public JsDocumentAnalysis ensureDocumentIndexed(String text, @Nullable CompletionRequestContext requestContext) {
        boolean isEmbedded = requestContext != null && requestContext.isEmbeddedRegion();
        JsDocumentAnalysis analysis = semanticModelBuilder.ensureDocumentIndexed(
                text, requestContext, currentFile, isClassicScriptMode(),
                threadScopedHtmlSymbols.get(), threadScopedHtmlIds.get(), threadScopedHtmlClasses.get(),
                builtinItems, src -> isEmbedded ? null : acquireActiveCstLease(src, getLanguageId()));
        lastAnalysis = analysis;
        return analysis;
    }

    public JsDocumentAnalysis buildDocumentAnalysis(String text, @Nullable CompletionRequestContext requestContext) {
        boolean isEmbedded = requestContext != null && requestContext.isEmbeddedRegion();
        return semanticModelBuilder.buildDocumentAnalysis(
                text, requestContext, currentFile, isClassicScriptMode(),
                threadScopedHtmlSymbols.get(), threadScopedHtmlIds.get(), threadScopedHtmlClasses.get(),
                builtinItems, src -> isEmbedded ? null : acquireActiveCstLease(src, getLanguageId()));
    }

    public JsSyntaxTree getCachedTree() {
        return getCurrentAnalysis().getSyntaxTree();
    }

    public ScopeTree getCachedScopeTree() {
        return getCurrentAnalysis().getScopeTree();
    }

    public static Map<String, String> extractObjectTypePropertyMap(String text) {
        return JsTypeGuardAndAstResolver.extractObjectTypePropertyMap(text);
    }

    public static String normalizeTypeScriptType(String typeAnn) {
        return JsTypeGuardAndAstResolver.normalizeTypeScriptType(typeAnn);
    }

    public static List<String> splitTopLevelCommas(String text) {
        return JsTypeGuardAndAstResolver.splitTopLevelCommas(text);
    }

    public List<CompletionItem> getEnumMembers(JsSyntaxTree tree, int enumNodeId, String word) {
        return JsClassMemberResolver.getEnumMembers(tree, enumNodeId, word);
    }

    public List<CompletionItem> getInterfaceMembers(JsSyntaxTree tree, int ifaceNodeId, String word) {
        return JsClassMemberResolver.getInterfaceMembers(tree, ifaceNodeId, word);
    }

    public List<CompletionItem> getTypeMembers(JsSyntaxTree tree, String typeName, String word) {
        return JsMemberChainResolver.getTypeMembers(tree, typeName, word);
    }
}
