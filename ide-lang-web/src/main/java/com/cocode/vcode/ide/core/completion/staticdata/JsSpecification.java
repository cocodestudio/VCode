package com.cocode.vcode.ide.core.completion.staticdata;

import com.cocode.vcode.ide.core.language.js.JsDocumentationProvider;
import com.cocode.vcode.ide.core.language.js.JsStandardLibrary;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Immutable in-memory specification model for JavaScript/TypeScript language keywords,
 * runtime globals, prototype methods, and built-in signatures.
 * Loaded once from assets/data/javascript.json or binary disk cache.
 */
public final class JsSpecification {

    public final StaticCompletionItem[] keywords;
    public final Set<String> keywordSet;
    public final Set<String> globals;
    public final Set<String> nodeGlobals;
    public final Set<String> asyncApis;
    public final String[][] dotMethods;
    public final String[] eventNames;
    public final Map<String, String[]> prototypeMethods;
    public final Map<String, String> chainReturnTypes;
    public final Set<String> promiseFunctions;
    public final Map<String, Map<String, JsStandardLibrary.SignatureInfo>> signaturesByContainer;
    public final Map<String, JsStandardLibrary.SignatureInfo> globalSignatures;
    public final Map<String, JsStandardLibrary.SignatureInfo> prototypeSignaturesByName;
    public final Map<String, String> builtinTypes;
    public final List<StreamingCompletionReader.JsBuiltinEntry> builtins;
    public final Map<String, JsDocumentationProvider.JsDocItem> keywordDocs;
    public final Map<String, JsDocumentationProvider.JsDocItem> globalDocs;
    public final Map<String, JsDocumentationProvider.JsDocItem> memberDocs;

    public JsSpecification(StaticCompletionItem[] keywords,
                           Set<String> keywordSet,
                           Set<String> globals,
                           Set<String> nodeGlobals,
                           Set<String> asyncApis,
                           String[][] dotMethods,
                           String[] eventNames,
                           Map<String, String[]> prototypeMethods,
                           Map<String, String> chainReturnTypes,
                           Set<String> promiseFunctions,
                           Map<String, Map<String, JsStandardLibrary.SignatureInfo>> signaturesByContainer,
                           Map<String, JsStandardLibrary.SignatureInfo> globalSignatures,
                           Map<String, JsStandardLibrary.SignatureInfo> prototypeSignaturesByName,
                           Map<String, String> builtinTypes,
                           List<StreamingCompletionReader.JsBuiltinEntry> builtins) {
        this(keywords, keywordSet, globals, nodeGlobals, asyncApis, dotMethods, eventNames,
                prototypeMethods, chainReturnTypes, promiseFunctions, signaturesByContainer,
                globalSignatures, prototypeSignaturesByName, builtinTypes, builtins,
                null, null, null);
    }

    public JsSpecification(StaticCompletionItem[] keywords,
                           Set<String> keywordSet,
                           Set<String> globals,
                           Set<String> nodeGlobals,
                           Set<String> asyncApis,
                           String[][] dotMethods,
                           String[] eventNames,
                           Map<String, String[]> prototypeMethods,
                           Map<String, String> chainReturnTypes,
                           Set<String> promiseFunctions,
                           Map<String, Map<String, JsStandardLibrary.SignatureInfo>> signaturesByContainer,
                           Map<String, JsStandardLibrary.SignatureInfo> globalSignatures,
                           Map<String, JsStandardLibrary.SignatureInfo> prototypeSignaturesByName,
                           Map<String, String> builtinTypes,
                           List<StreamingCompletionReader.JsBuiltinEntry> builtins,
                           Map<String, JsDocumentationProvider.JsDocItem> keywordDocs,
                           Map<String, JsDocumentationProvider.JsDocItem> globalDocs,
                           Map<String, JsDocumentationProvider.JsDocItem> memberDocs) {
        this.keywords = keywords != null ? keywords : new StaticCompletionItem[0];
        this.keywordSet = keywordSet != null ? Collections.unmodifiableSet(keywordSet) : Collections.emptySet();
        this.globals = globals != null ? Collections.unmodifiableSet(globals) : Collections.emptySet();
        this.nodeGlobals = nodeGlobals != null ? Collections.unmodifiableSet(nodeGlobals) : Collections.emptySet();
        this.asyncApis = asyncApis != null ? Collections.unmodifiableSet(asyncApis) : Collections.emptySet();
        this.dotMethods = dotMethods != null ? dotMethods : new String[0][0];
        this.eventNames = eventNames != null ? eventNames : new String[0];
        this.prototypeMethods = prototypeMethods != null ? Collections.unmodifiableMap(prototypeMethods) : Collections.emptyMap();
        this.chainReturnTypes = chainReturnTypes != null ? Collections.unmodifiableMap(chainReturnTypes) : Collections.emptyMap();
        this.promiseFunctions = promiseFunctions != null ? Collections.unmodifiableSet(promiseFunctions) : Collections.emptySet();
        this.signaturesByContainer = signaturesByContainer != null ? Collections.unmodifiableMap(signaturesByContainer) : Collections.emptyMap();
        this.globalSignatures = globalSignatures != null ? Collections.unmodifiableMap(globalSignatures) : Collections.emptyMap();
        this.prototypeSignaturesByName = prototypeSignaturesByName != null ? Collections.unmodifiableMap(prototypeSignaturesByName) : Collections.emptyMap();
        this.builtinTypes = builtinTypes != null ? Collections.unmodifiableMap(builtinTypes) : Collections.emptyMap();
        this.builtins = builtins != null ? Collections.unmodifiableList(builtins) : Collections.emptyList();
        this.keywordDocs = keywordDocs != null ? Collections.unmodifiableMap(keywordDocs) : Collections.emptyMap();
        this.globalDocs = globalDocs != null ? Collections.unmodifiableMap(globalDocs) : Collections.emptyMap();
        this.memberDocs = memberDocs != null ? Collections.unmodifiableMap(memberDocs) : Collections.emptyMap();
    }
}

