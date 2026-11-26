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
 * Immutable per-document syntactic and semantic analysis state.
 *
 * Encapsulates the lexical scope hierarchy, inferred variable types, object shape
 * definitions, script mode, and embedded HTML symbol scopes for a specific revision
 * of a document. Thread-safe internal concurrent structures permit progressive,
 * lazy type refinement during dot-completion without causing races or corrupting
 * state across concurrent completion workers.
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
    private final ConcurrentHashMap<String, String> varTypeMap;
    private final ConcurrentHashMap<String, List<String>> bufferObjectShapes;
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

    public JsDocumentAnalysis(@Nullable ScopeTree scopeTree,
                              @NonNull ConcurrentHashMap<String, String> varTypeMap,
                              @NonNull ConcurrentHashMap<String, List<String>> bufferObjectShapes,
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
        this.scopeTree = scopeTree;
        this.varTypeMap = varTypeMap;
        this.bufferObjectShapes = bufferObjectShapes;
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
    }

    @Nullable
    public ScopeTree getScopeTree() {
        return scopeTree;
    }

    @NonNull
    public Map<String, String> getVarTypeMap() {
        return Collections.unmodifiableMap(varTypeMap);
    }

    @NonNull
    ConcurrentHashMap<String, String> getVarTypeMapInternal() {
        return varTypeMap;
    }

    @Nullable
    public String getVarType(@Nullable String name) {
        if (name == null) return null;
        return varTypeMap.get(name);
    }

    public void putVarType(@NonNull String name, @NonNull String type) {
        varTypeMap.put(name, type);
    }

    public void putVarTypeIfAbsent(@NonNull String name, @NonNull String type) {
        varTypeMap.putIfAbsent(name, type);
    }

    @NonNull
    public Map<String, List<String>> getBufferObjectShapes() {
        return Collections.unmodifiableMap(bufferObjectShapes);
    }

    @NonNull
    ConcurrentHashMap<String, List<String>> getBufferObjectShapesInternal() {
        return bufferObjectShapes;
    }

    @Nullable
    public List<String> getBufferObjectShape(@Nullable String objectName) {
        if (objectName == null) return null;
        return bufferObjectShapes.get(objectName);
    }

    public void putBufferObjectShape(@NonNull String objectName, @NonNull List<String> keys) {
        bufferObjectShapes.put(objectName, Collections.unmodifiableList(new ArrayList<>(keys)));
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

