package com.cocode.vcode.ide.core.language.js;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.diagnostic.util.TokenStream;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Immutable per-document syntactic and semantic analysis snapshot.
 *
 * Encapsulates the lexical scope hierarchy, inferred variable types, object shape
 * definitions, script mode, and embedded HTML symbol scopes for a specific revision
 * of a document. All collections are sealed at construction and verified via
 * {@link #freeze()} / {@link #isFrozen()} before cache publication so concurrent
 * completion workers can never mutate published state.
 */
public final class JsDocumentAnalysis {

    public static final JsDocumentAnalysis EMPTY = new JsDocumentAnalysis(
            null,
            new ConcurrentHashMap<>(),
            new ConcurrentHashMap<>(),
            false,
            Collections.emptyList(),
            Collections.emptyList(),
            Collections.emptyList(),
            null,
            null,
            Collections.emptyMap(),
            Collections.emptyList(),
            0,
            0
    );

    private final ScopeTree scopeTree;
    private final Map<String, String> varTypeMap;
    private final Map<String, List<String>> bufferObjectShapes;
    private final boolean classicScriptMode;
    private final List<CompletionItem> scopedHtmlSymbols;
    private final List<CompletionItem> scopedHtmlIds;
    private final List<CompletionItem> scopedHtmlClasses;
    private final JsSyntaxTree syntaxTree;
    private final TokenStream tokens;
    private final Map<String, CompletionItem> bufferDeclarations;
    private final List<CompletionItem> genericSymbols;
    private final int textHash;
    private final int textLength;
    private final List<JsDocumentAnalysis> linkedAnalyses;
    private final int linkedScriptsFingerprint;
    @Nullable
    private final String sourceText;
    private volatile boolean frozen;

    public JsDocumentAnalysis(@Nullable ScopeTree scopeTree,
                              @NonNull Map<String, String> varTypeMap,
                              @NonNull Map<String, List<String>> bufferObjectShapes,
                              boolean classicScriptMode,
                              @Nullable List<CompletionItem> scopedHtmlSymbols,
                              @Nullable List<CompletionItem> scopedHtmlIds,
                              @Nullable List<CompletionItem> scopedHtmlClasses,
                              @Nullable JsSyntaxTree syntaxTree,
                              @Nullable TokenStream tokens,
                              @Nullable Map<String, CompletionItem> bufferDeclarations,
                              @Nullable List<CompletionItem> genericSymbols,
                              int textHash,
                              int textLength) {
        this(scopeTree, varTypeMap, bufferObjectShapes, classicScriptMode,
                scopedHtmlSymbols, scopedHtmlIds, scopedHtmlClasses,
                syntaxTree, tokens, bufferDeclarations, genericSymbols,
                textHash, textLength, null, 0, null);
    }

    public JsDocumentAnalysis(@Nullable ScopeTree scopeTree,
                              @NonNull Map<String, String> varTypeMap,
                              @NonNull Map<String, List<String>> bufferObjectShapes,
                              boolean classicScriptMode,
                              @Nullable List<CompletionItem> scopedHtmlSymbols,
                              @Nullable List<CompletionItem> scopedHtmlIds,
                              @Nullable List<CompletionItem> scopedHtmlClasses,
                              @Nullable JsSyntaxTree syntaxTree,
                              @Nullable TokenStream tokens,
                              @Nullable Map<String, CompletionItem> bufferDeclarations,
                              @Nullable List<CompletionItem> genericSymbols,
                              int textHash,
                              int textLength,
                              @Nullable List<JsDocumentAnalysis> linkedAnalyses,
                              int linkedScriptsFingerprint,
                              @Nullable String sourceText) {
        this.scopeTree = scopeTree;
        this.varTypeMap = Collections.unmodifiableMap(new ConcurrentHashMap<>(varTypeMap));
        Map<String, List<String>> sealedShapes = new ConcurrentHashMap<>();
        for (Map.Entry<String, List<String>> entry : bufferObjectShapes.entrySet()) {
            List<String> keys = entry.getValue();
            if (keys != null) {
                sealedShapes.put(entry.getKey(), Collections.unmodifiableList(new ArrayList<>(keys)));
            }
        }
        this.bufferObjectShapes = Collections.unmodifiableMap(sealedShapes);
        this.classicScriptMode = classicScriptMode;
        this.scopedHtmlSymbols = scopedHtmlSymbols != null
                ? Collections.unmodifiableList(new ArrayList<>(scopedHtmlSymbols))
                : Collections.emptyList();
        this.scopedHtmlIds = scopedHtmlIds != null
                ? Collections.unmodifiableList(new ArrayList<>(scopedHtmlIds))
                : Collections.emptyList();
        this.scopedHtmlClasses = scopedHtmlClasses != null
                ? Collections.unmodifiableList(new ArrayList<>(scopedHtmlClasses))
                : Collections.emptyList();
        this.syntaxTree = syntaxTree;
        this.tokens = tokens;
        this.bufferDeclarations = bufferDeclarations != null
                ? Collections.unmodifiableMap(new LinkedHashMap<>(bufferDeclarations))
                : Collections.emptyMap();
        this.genericSymbols = genericSymbols != null
                ? Collections.unmodifiableList(new ArrayList<>(genericSymbols))
                : Collections.emptyList();
        this.textHash = textHash;
        this.textLength = textLength;
        this.linkedAnalyses = linkedAnalyses != null && !linkedAnalyses.isEmpty()
                ? Collections.unmodifiableList(new ArrayList<>(linkedAnalyses))
                : Collections.emptyList();
        this.linkedScriptsFingerprint = linkedScriptsFingerprint;
        this.sourceText = sourceText;
        this.frozen = true;
    }

    /**
     * Explicitly seals this analysis snapshot prior to cache publication. Idempotent because
     * all backing collections are copied and wrapped as unmodifiable on construction.
     */
    @NonNull
    public JsDocumentAnalysis freeze() {
        this.frozen = true;
        return this;
    }

    public boolean isFrozen() {
        return frozen;
    }

    @Nullable
    public ScopeTree getScopeTree() {
        return scopeTree;
    }

    @NonNull
    public Map<String, String> getVarTypeMap() {
        return varTypeMap;
    }

    @Nullable
    public String getVarType(@Nullable String name) {
        if (name == null) return null;
        return varTypeMap.get(name);
    }

    @NonNull
    public Map<String, List<String>> getBufferObjectShapes() {
        return bufferObjectShapes;
    }

    @Nullable
    public List<String> getBufferObjectShape(@Nullable String objectName) {
        if (objectName == null) return null;
        return bufferObjectShapes.get(objectName);
    }

    public boolean isClassicScriptMode() {
        return classicScriptMode;
    }

    @NonNull
    public List<CompletionItem> getScopedHtmlSymbols() {
        return scopedHtmlSymbols;
    }

    @NonNull
    public List<CompletionItem> getScopedHtmlIds() {
        return scopedHtmlIds;
    }

    @NonNull
    public List<CompletionItem> getScopedHtmlClasses() {
        return scopedHtmlClasses;
    }

    public boolean isScopedHtmlId(@Nullable String token) {
        if (token == null || scopedHtmlIds.isEmpty()) return false;
        for (CompletionItem ci : scopedHtmlIds) {
            if (token.equals(ci.getLabel())) {
                return true;
            }
        }
        return false;
    }

    @Nullable
    public JsSyntaxTree getSyntaxTree() {
        return syntaxTree;
    }

    @Nullable
    public TokenStream getTokens() {
        return tokens;
    }

    @NonNull
    public Map<String, CompletionItem> getBufferDeclarations() {
        return bufferDeclarations;
    }

    @NonNull
    public List<CompletionItem> getGenericSymbols() {
        return genericSymbols;
    }

    public int getTextHash() {
        return textHash;
    }

    public int getTextLength() {
        return textLength;
    }

    @NonNull
    public List<JsDocumentAnalysis> getLinkedAnalyses() {
        return linkedAnalyses;
    }

    public int getLinkedScriptsFingerprint() {
        return linkedScriptsFingerprint;
    }

    @Nullable
    public String getSourceText() {
        return sourceText;
    }

    /**
     * Checks whether {@code name} is declared as a top-level binding in any linked classic script.
     */
    public boolean isDeclaredInLinkedScripts(@Nullable String name) {
        if (name == null || name.isEmpty() || linkedAnalyses.isEmpty()) return false;
        for (int i = linkedAnalyses.size() - 1; i >= 0; i--) {
            JsDocumentAnalysis la = linkedAnalyses.get(i);
            if (la == null) continue;
            if (la.varTypeMap.containsKey(name)
                    || la.bufferObjectShapes.containsKey(name)
                    || la.bufferDeclarations.containsKey(name)) {
                return true;
            }
            if (la.scopeTree != null && la.scopeTree.symbols.containsKey(name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns the linked classic script analysis that declares {@code name} most recently
     * (reverse document order, matching classic browser script shadowing semantics).
     */
    @Nullable
    public JsDocumentAnalysis findLinkedAnalysisDeclaring(@Nullable String name) {
        if (name == null || name.isEmpty() || linkedAnalyses.isEmpty()) return null;
        for (int i = linkedAnalyses.size() - 1; i >= 0; i--) {
            JsDocumentAnalysis la = linkedAnalyses.get(i);
            if (la == null) continue;
            if (la.syntaxTree != null && la.scopeTree != null) {
                int[] resolved = la.scopeTree.lookupSymbol(name, 0);
                if (resolved != null && resolved[1] > 0) {
                    return la;
                }
            }
            if (la.varTypeMap.containsKey(name)
                    || la.bufferObjectShapes.containsKey(name)
                    || la.bufferDeclarations.containsKey(name)) {
                return la;
            }
        }
        return null;
    }

    /**
     * Verifies that this analysis matches the given source text in length and computed hash.
     */
    public boolean matchesSource(@Nullable String text) {
        if (text == null) return false;
        if (this.textLength != text.length()) return false;
        int hash = text.hashCode() ^ (text.length() << 16);
        return this.textHash == hash;
    }
}

