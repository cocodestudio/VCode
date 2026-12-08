package com.cocode.vcode.ide.core.language.js;

import com.cocode.vcode.ide.core.completion.staticdata.JsSpecification;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;

import java.util.Collections;
import java.util.Map;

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

        public JsDocItem(String signature, String description, String[] params, String returns, String mdnUrl) {
            this.signature = signature;
            this.description = description;
            this.params = params != null ? params : new String[0];
            this.returns = returns;
            this.mdnUrl = mdnUrl;
        }

        public String toMarkdown(String language) {
            StringBuilder sb = new StringBuilder();
            sb.append("```").append(language != null ? language : "typescript").append("\n");
            sb.append(signature).append("\n```\n\n");
            sb.append(description).append("\n\n");
            if (params.length > 0) {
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
    }

    private static final String[] PROTOTYPE_CONTAINERS = new String[]{
            "Array", "String", "Object", "Element", "Document", "DOMTokenList",
            "Storage", "Promise", "Date", "Map", "Set", "Event"
    };

    private JsDocumentationProvider() {}

    /**
     * Resolves documentation for a member access (e.g. "document.getElementById", "arr.map", "console.log").
     */
    public static String resolveMemberDoc(String receiver, String member, String language) {
        if (member == null || member.isEmpty()) return null;

        JsSpecification spec = StaticCompletionLoader.getJsSpecification();
        Map<String, JsDocItem> members = spec != null ? spec.memberDocs : Collections.emptyMap();
        Map<String, JsDocItem> globals = spec != null ? spec.globalDocs : Collections.emptyMap();

        // 1. Direct container lookup (e.g. "document.getElementById", "console.log")
        if (receiver != null && !receiver.isEmpty()) {
            JsDocItem item = members.get(receiver + "." + member);
            if (item != null) return item.toMarkdown(language);

            // Normalize common receiver aliases (e.g. "doc" -> "document", "win" -> "window")
            if ("doc".equals(receiver)) {
                item = members.get("document." + member);
                if (item != null) return item.toMarkdown(language);
            }
            if ("win".equals(receiver)) {
                item = members.get("window." + member);
                if (item != null) return item.toMarkdown(language);
            }
            if ("el".equals(receiver) || "element".equals(receiver) || "node".equals(receiver)) {
                item = members.get("Element." + member);
                if (item != null) return item.toMarkdown(language);
            }
            if ("classList".equals(receiver)) {
                item = members.get("DOMTokenList." + member);
                if (item != null) return item.toMarkdown(language);
            }
        }

        // 2. Member lookup across prototype containers
        for (String container : PROTOTYPE_CONTAINERS) {
            JsDocItem item = members.get(container + "." + member);
            if (item != null) return item.toMarkdown(language);
        }

        // 3. Fallback to global signature
        JsDocItem globalItem = globals.get(member);
        if (globalItem != null) return globalItem.toMarkdown(language);

        return null;
    }

    /**
     * Resolves documentation for a JS/TS keyword or utility type.
     */
    public static String resolveKeywordDoc(String word, String language) {
        if (word == null || word.isEmpty()) return null;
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

        JsSpecification spec = StaticCompletionLoader.getJsSpecification();
        if (spec != null) {
            JsDocItem kw = spec.keywordDocs.get(word);
            if (kw != null) return kw.toMarkdown(language);

            JsDocItem global = spec.globalDocs.get(word);
            if (global != null) return global.toMarkdown(language);
        }

        // 3. Builtin member without receiver (e.g. "getElementById" or "log")
        return resolveMemberDoc(null, word, language);
    }
}
