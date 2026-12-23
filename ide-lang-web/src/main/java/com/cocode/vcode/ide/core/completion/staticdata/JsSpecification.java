package com.cocode.vcode.ide.core.completion.staticdata;

import com.cocode.vcode.ide.core.language.js.JsDocumentationProvider;
import com.cocode.vcode.ide.core.language.js.JsStandardLibrary;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Immutable in-memory specification model for JavaScript/TypeScript language keywords,
 * runtime globals, prototype methods, properties, and built-in signatures.
 * Loaded once from assets/data/javascript.json or binary disk cache.
 */
public final class JsSpecification {

    /**
     * Metadata for a non-callable property member loaded from {@code lspMembers} ({@code kind: "prop"}).
     * Kept separate from {@link #signaturesByContainer} so signature help never treats properties as functions.
     */
    public static final class PropertyMemberInfo {
        public final String name;
        public final String detail;
        public final String doc;
        public final String snippetTemplate;
        public final boolean deprecated;

        public PropertyMemberInfo(String name, String detail, String doc, String snippetTemplate, boolean deprecated) {
            this.name = name != null ? name : "";
            this.detail = detail != null ? detail : "";
            this.doc = doc != null ? doc : "";
            this.snippetTemplate = snippetTemplate != null && !snippetTemplate.isEmpty() ? snippetTemplate : this.name;
            this.deprecated = deprecated;
        }
    }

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
    public final Map<String, Map<String, PropertyMemberInfo>> lspPropertiesByContainer;
    public final Map<String, JsStandardLibrary.SignatureInfo> globalSignatures;
    public final Map<String, JsStandardLibrary.SignatureInfo> prototypeSignaturesByName;
    public final Map<String, String> builtinTypes;
    public final List<StreamingCompletionReader.JsBuiltinEntry> builtins;
    public final Map<String, JsDocumentationProvider.JsDocItem> keywordDocs;
    public final Map<String, JsDocumentationProvider.JsDocItem> globalDocs;
    public final Map<String, JsDocumentationProvider.JsDocItem> memberDocs;
    public final Set<String> deprecatedGlobals;
    public final Set<String> deprecatedMembers;
    public final Set<String> propertyMemberNames;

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
                null, null, null, null, null, null, null);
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
        this(keywords, keywordSet, globals, nodeGlobals, asyncApis, dotMethods, eventNames,
                prototypeMethods, chainReturnTypes, promiseFunctions, signaturesByContainer,
                globalSignatures, prototypeSignaturesByName, builtinTypes, builtins,
                keywordDocs, globalDocs, memberDocs, null, null, null, null);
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
                           Map<String, JsDocumentationProvider.JsDocItem> memberDocs,
                           Map<String, Map<String, PropertyMemberInfo>> lspPropertiesByContainer,
                           Set<String> deprecatedGlobals,
                           Set<String> deprecatedMembers,
                           Set<String> propertyMemberNames) {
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
        this.lspPropertiesByContainer = lspPropertiesByContainer != null ? Collections.unmodifiableMap(lspPropertiesByContainer) : Collections.emptyMap();
        this.globalSignatures = globalSignatures != null ? Collections.unmodifiableMap(globalSignatures) : Collections.emptyMap();
        this.prototypeSignaturesByName = prototypeSignaturesByName != null ? Collections.unmodifiableMap(prototypeSignaturesByName) : Collections.emptyMap();
        this.builtinTypes = builtinTypes != null ? Collections.unmodifiableMap(builtinTypes) : Collections.emptyMap();
        this.builtins = builtins != null ? Collections.unmodifiableList(builtins) : Collections.emptyList();
        this.keywordDocs = keywordDocs != null ? Collections.unmodifiableMap(keywordDocs) : Collections.emptyMap();
        this.globalDocs = globalDocs != null ? Collections.unmodifiableMap(globalDocs) : Collections.emptyMap();
        this.memberDocs = memberDocs != null ? Collections.unmodifiableMap(memberDocs) : Collections.emptyMap();
        this.deprecatedGlobals = deprecatedGlobals != null ? Collections.unmodifiableSet(deprecatedGlobals) : Collections.emptySet();
        this.deprecatedMembers = deprecatedMembers != null ? Collections.unmodifiableSet(deprecatedMembers) : Collections.emptySet();
        if (propertyMemberNames != null) {
            this.propertyMemberNames = Collections.unmodifiableSet(propertyMemberNames);
        } else {
            Set<String> derived = new HashSet<>();
            for (Map<String, PropertyMemberInfo> props : this.lspPropertiesByContainer.values()) {
                if (props != null) derived.addAll(props.keySet());
            }
            this.propertyMemberNames = Collections.unmodifiableSet(derived);
        }
    }

    public PropertyMemberInfo getLspProperty(String container, String memberName) {
        if (container == null || memberName == null) return null;
        Map<String, PropertyMemberInfo> map = lspPropertiesByContainer.get(container);
        if (map != null && map.containsKey(memberName)) {
            return map.get(memberName);
        }
        String protoKey = "__" + container.toLowerCase(Locale.ROOT) + "__";
        map = lspPropertiesByContainer.get(protoKey);
        return map != null ? map.get(memberName) : null;
    }

    public boolean isKnownPropertyMember(String container, String memberName) {
        if (memberName == null || memberName.isEmpty()) return false;
        if (container != null && !container.isEmpty() && getLspProperty(container, memberName) != null) {
            return true;
        }
        return false;
    }

    public boolean isKnownPropertyName(String memberName) {
        return memberName != null && propertyMemberNames.contains(memberName);
    }

    public boolean isDeprecatedGlobal(String name) {
        if (name == null || name.isEmpty()) return false;
        if (deprecatedGlobals.contains(name)) return true;
        JsDocumentationProvider.JsDocItem doc = globalDocs.get(name);
        return doc != null && doc.deprecated;
    }

    public boolean isDeprecatedMember(String container, String memberName) {
        if (memberName == null || memberName.isEmpty()) return false;
        if (container != null && !container.isEmpty()) {
            String key = container + "." + memberName;
            if (deprecatedMembers.contains(key)) return true;
            JsDocumentationProvider.JsDocItem doc = memberDocs.get(key);
            if (doc != null && doc.deprecated) return true;
            PropertyMemberInfo prop = getLspProperty(container, memberName);
            if (prop != null && prop.deprecated) return true;
        }
        return false;
    }

    public JsStandardLibrary.SignatureInfo getPrototypeSignature(String container, String memberName) {
        if (container == null || memberName == null) return null;
        Map<String, JsStandardLibrary.SignatureInfo> cMap = signaturesByContainer.get(container);
        if (cMap != null && cMap.containsKey(memberName)) {
            return cMap.get(memberName);
        }
        String protoKey = "__" + container.toLowerCase(Locale.ROOT) + "__";
        cMap = signaturesByContainer.get(protoKey);
        return cMap != null ? cMap.get(memberName) : null;
    }
}

