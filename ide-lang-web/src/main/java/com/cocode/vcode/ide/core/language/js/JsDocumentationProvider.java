package com.cocode.vcode.ide.core.language.js;

import com.cocode.vcode.ide.core.completion.staticdata.JsSpecification;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.completion.staticdata.TsSpecification;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Documentation provider for JavaScript and TypeScript standard library,
 * DOM interfaces, keywords, and global APIs shown in hover popups.
 * Backed by the unified {@link JsSpecification} loaded from {@code assets/data/javascript.json}
 * and its binary disk cache.
 */
public final class JsDocumentationProvider {

    public static final class JsDocItem {
        public final String signature;
        public final String description;
        public final String[] params;
        public final String returns;
        public final String mdnUrl;
        public final boolean deprecated;

        public JsDocItem(String signature, String description, String[] params, String returns, String mdnUrl) {
            this(signature, description, params, returns, mdnUrl, false);
        }

        public JsDocItem(String signature, String description, String[] params, String returns, String mdnUrl, boolean deprecated) {
            this.signature = signature;
            this.description = description;
            this.params = params != null ? params : new String[0];
            this.returns = returns;
            this.mdnUrl = mdnUrl;
            this.deprecated = deprecated;
        }

        public String toMarkdown(String language) {
            return formatMarkdown(language, signature, description, params, returns, mdnUrl, deprecated);
        }
    }

    private static final String[] PREFERRED_CONTAINERS = new String[]{
            "Array", "String", "Object", "Element", "Document", "DOMTokenList",
            "Storage", "Promise", "Date", "Map", "Set", "Event", "Iterator", "AbortSignal"
    };

    private JsDocumentationProvider() {}

    private static String formatMarkdown(String language,
                                         String signature,
                                         String description,
                                         String[] params,
                                         String returns,
                                         String mdnUrl,
                                         boolean deprecated) {
        StringBuilder sb = new StringBuilder();
        if (signature != null && !signature.isEmpty()) {
            sb.append("```").append(language != null ? language : "typescript").append("\n");
            sb.append(signature).append("\n```\n\n");
        }
        if (deprecated) {
            sb.append("@deprecated\n\n");
        }
        if (description != null && !description.isEmpty()) {
            sb.append(description).append("\n\n");
        }
        if (params != null && params.length > 0) {
            sb.append("**Parameters:**\n");
            for (String p : params) {
                sb.append("• `").append(p).append("`\n");
            }
            sb.append("\n");
        }
        if (returns != null && !returns.isEmpty()) {
            sb.append("**Returns:** ").append(returns).append("\n\n");
        }
        if (mdnUrl != null && !mdnUrl.isEmpty()) {
            sb.append("[MDN Reference](").append(mdnUrl).append(")");
        }
        return sb.toString().trim();
    }

    private static List<String> getSearchContainers(JsSpecification spec) {
        Set<String> ordered = new LinkedHashSet<>();
        Collections.addAll(ordered, PREFERRED_CONTAINERS);
        if (spec != null) {
            for (String key : spec.lspPropertiesByContainer.keySet()) {
                if (!key.startsWith("__")) ordered.add(key);
            }
            for (String key : spec.signaturesByContainer.keySet()) {
                if (!key.startsWith("__")) ordered.add(key);
            }
            for (String key : spec.prototypeMethods.keySet()) {
                ordered.add(key);
            }
        }
        return new ArrayList<>(ordered);
    }

    private static String normalizeReceiverAlias(String receiver) {
        if ("doc".equals(receiver)) return "document";
        if ("win".equals(receiver)) return "window";
        if ("el".equals(receiver) || "element".equals(receiver) || "node".equals(receiver)) return "Element";
        if ("classList".equals(receiver)) return "DOMTokenList";
        return receiver;
    }

    /**
     * Resolves documentation for a member access (e.g. "document.getElementById", "arr.map", "console.log", "document.body").
     */
    public static String resolveMemberDoc(String receiver, String member, String language) {
        if (member == null || member.isEmpty()) return null;

        JsSpecification spec = StaticCompletionLoader.getJsSpecification();
        Map<String, JsDocItem> members = spec != null ? spec.memberDocs : Collections.emptyMap();
        Map<String, JsDocItem> globals = spec != null ? spec.globalDocs : Collections.emptyMap();

        // 1. Direct container lookup (including aliases and lspMembers properties)
        if (receiver != null && !receiver.isEmpty()) {
            String normalized = normalizeReceiverAlias(receiver);
            JsDocItem item = members.get(receiver + "." + member);
            if (item == null && !normalized.equals(receiver)) {
                item = members.get(normalized + "." + member);
            }
            if (item != null) {
                boolean dep = item.deprecated || (spec != null && (spec.isDeprecatedMember(receiver, member) || spec.isDeprecatedMember(normalized, member)));
                return formatMarkdown(language, item.signature, item.description, item.params, item.returns, item.mdnUrl, dep);
            }

            if (spec != null) {
                JsSpecification.PropertyMemberInfo prop = spec.getLspProperty(receiver, member);
                if (prop == null && !normalized.equals(receiver)) {
                    prop = spec.getLspProperty(normalized, member);
                }
                if (prop != null && !prop.doc.isEmpty()) {
                    String sig = prop.detail.isEmpty() ? normalized + "." + prop.name : normalized + "." + prop.name + ": " + prop.detail;
                    boolean dep = prop.deprecated || spec.isDeprecatedMember(normalized, member);
                    return formatMarkdown(language, sig, prop.doc, null, null, null, dep);
                }
            }
        }

        // 2. Dynamic lookup across all containers in JsSpecification
        for (String container : getSearchContainers(spec)) {
            JsDocItem item = members.get(container + "." + member);
            if (item != null) {
                boolean dep = item.deprecated || (spec != null && spec.isDeprecatedMember(container, member));
                return formatMarkdown(language, item.signature, item.description, item.params, item.returns, item.mdnUrl, dep);
            }
            if (spec != null) {
                JsSpecification.PropertyMemberInfo prop = spec.getLspProperty(container, member);
                if (prop != null && !prop.doc.isEmpty()) {
                    String sig = prop.detail.isEmpty() ? container + "." + prop.name : container + "." + prop.name + ": " + prop.detail;
                    boolean dep = prop.deprecated || spec.isDeprecatedMember(container, member);
                    return formatMarkdown(language, sig, prop.doc, null, null, null, dep);
                }
            }
        }

        // 3. Fallback to global signature
        JsDocItem globalItem = globals.get(member);
        if (globalItem != null) {
            boolean dep = globalItem.deprecated || (spec != null && spec.isDeprecatedGlobal(member));
            return formatMarkdown(language, globalItem.signature, globalItem.description, globalItem.params, globalItem.returns, globalItem.mdnUrl, dep);
        }

        return null;
    }

    /**
     * Resolves documentation for a JS/TS keyword, primitive, utility, or built-in type.
     * Consults {@link TsSpecification} first when {@code language} is {@code "typescript"}.
     */
    public static String resolveKeywordDoc(String word, String language) {
        if (word == null || word.isEmpty()) return null;
        if ("typescript".equals(language)) {
            String tsDoc = resolveTsDoc(word);
            if (tsDoc != null) return tsDoc;
        }
        JsSpecification spec = StaticCompletionLoader.getJsSpecification();
        if (spec != null) {
            JsDocItem kw = spec.keywordDocs.get(word);
            if (kw != null) return kw.toMarkdown(language);
        }
        return null;
    }

    /**
     * Resolves documentation for a standalone identifier (global function, object, constructor, or keyword).
     */
    public static String resolveIdentifierDoc(String word, String language) {
        if (word == null || word.isEmpty()) return null;

        if ("typescript".equals(language)) {
            String tsDoc = resolveTsDoc(word);
            if (tsDoc != null) return tsDoc;
        }

        JsSpecification spec = StaticCompletionLoader.getJsSpecification();
        if (spec != null) {
            JsDocItem kw = spec.keywordDocs.get(word);
            if (kw != null) return kw.toMarkdown(language);

            JsDocItem global = spec.globalDocs.get(word);
            if (global != null) {
                boolean dep = global.deprecated || spec.isDeprecatedGlobal(word);
                return formatMarkdown(language, global.signature, global.description, global.params, global.returns, global.mdnUrl, dep);
            }
        }

        // 3. Builtin member without receiver (e.g. "getElementById" or "log")
        return resolveMemberDoc(null, word, language);
    }

    private static String resolveTsDoc(String word) {
        TsSpecification tsSpec = StaticCompletionLoader.getTsSpecification();
        if (tsSpec == null || tsSpec.isEmpty()) {
            return null;
        }
        TsSpecification.KeywordEntry kw = tsSpec.findKeyword(word);
        if (kw != null) {
            return TsSpecification.formatKeywordMarkdown(kw);
        }
        TsSpecification.PrimitiveTypeEntry prim = tsSpec.findPrimitiveType(word);
        if (prim != null) {
            return TsSpecification.formatPrimitiveMarkdown(prim);
        }
        TsSpecification.UtilityTypeEntry util = tsSpec.findUtilityType(word);
        if (util != null) {
            return TsSpecification.formatUtilityTypeMarkdown(util);
        }
        TsSpecification.BuiltinTypeEntry builtin = tsSpec.findBuiltinType(word);
        if (builtin != null) {
            return TsSpecification.formatBuiltinTypeMarkdown(builtin);
        }
        return null;
    }
}
