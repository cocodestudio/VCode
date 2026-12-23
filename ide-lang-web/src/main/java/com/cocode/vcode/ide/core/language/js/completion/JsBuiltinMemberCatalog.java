package com.cocode.vcode.ide.core.language.js.completion;

import com.cocode.vcode.ide.core.completion.staticdata.JsSpecification;
import com.cocode.vcode.ide.core.completion.staticdata.StaticAssetReader;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionItem;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.completion.staticdata.StreamingCompletionReader;
import com.cocode.vcode.ide.core.language.api.CompletionRanker;
import com.cocode.vcode.ide.core.language.css.CssDocumentationProvider;
import com.cocode.vcode.ide.core.language.js.JsDocumentationProvider;
import com.cocode.vcode.ide.core.language.js.JsStandardLibrary;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.InsertTextFormat;
import com.cocode.vcode.ide.core.lsp.presentation.CompletionPresentationNormalizer;
import com.cocode.vcode.ide.core.snippet.TextMateSnippetParser;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Shared built-in member metadata, CSS style declaration properties, event members,
 * and standard library member-item builders for JS/TS completion.
 */
public final class JsBuiltinMemberCatalog {

    public static final Map<String, String> BUILTIN_TYPE_TABLE = new HashMap<>();

    static {
        loadBuiltinTypeTable();
    }

    // Fallback DOM/Event property names not yet modeled as lspMembers/prototypes entries in javascript.json.
    public static final Set<String> KNOWN_PROPERTY_NAMES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "classList", "style", "dataset", "innerHTML", "outerHTML", "textContent", "innerText", "outerText",
            "id", "className", "tagName", "localName", "parentElement", "parentNode", "children", "childNodes",
            "childElementCount", "firstChild", "lastChild", "firstElementChild", "lastElementChild",
            "nextSibling", "previousSibling", "nextElementSibling", "previousElementSibling",
            "offsetWidth", "offsetHeight", "offsetTop", "offsetLeft", "offsetParent", "clientWidth", "clientHeight",
            "clientTop", "clientLeft", "scrollWidth", "scrollHeight", "scrollTop", "scrollLeft", "hidden",
            "isConnected", "slot", "assignedSlot", "value", "type", "checked", "disabled", "readOnly", "name",
            "form", "min", "max", "step", "placeholder", "required", "maxLength", "minLength", "currentTime",
            "duration", "paused", "muted", "volume", "src", "playbackRate",
            "ok", "status", "statusText", "headers", "url", "redirected",
            "target", "currentTarget", "bubbles", "cancelable", "composed", "timeStamp", "isTrusted",
            "defaultPrevented", "eventPhase", "clientX", "clientY", "pageX", "pageY", "key", "code", "keyCode",
            "altKey", "ctrlKey", "shiftKey", "metaKey", "repeat", "href", "origin", "protocol", "host", "hostname",
            "port", "pathname", "search", "searchParams", "hash"
    )));

    private static volatile List<CompletionItem> cachedCssStyleItems = null;

    private JsBuiltinMemberCatalog() {
    }

    /**
     * Loads built-in member-to-type mappings from override JSON assets or {@link JsSpecification}.
     */
    public static synchronized void loadBuiltinTypeTable() {
        BUILTIN_TYPE_TABLE.clear();
        if (StaticAssetReader.hasAssetOverride("types/builtin_types.json")) {
            String json = StaticAssetReader.readAsset("types/builtin_types.json");
            if (json != null && !json.isEmpty()) {
                try {
                    JSONObject root = new JSONObject(json);
                    Iterator<String> keys = root.keys();
                    while (keys.hasNext()) {
                        String key = keys.next();
                        Object val = root.get(key);
                        if (val instanceof JSONObject) {
                            JSONObject methods = (JSONObject) val;
                            Iterator<String> methodKeys = methods.keys();
                            while (methodKeys.hasNext()) {
                                String method = methodKeys.next();
                                BUILTIN_TYPE_TABLE.put(key + "." + method, methods.getString(method));
                            }
                        } else if (val instanceof String) {
                            BUILTIN_TYPE_TABLE.put(key, (String) val);
                        }
                    }
                } catch (Exception ignored) {
                }
                return;
            }
        }

        JsSpecification spec = StaticCompletionLoader.getJsSpecification();
        if (spec != null && !spec.builtinTypes.isEmpty()) {
            BUILTIN_TYPE_TABLE.putAll(spec.builtinTypes);
        }
    }

    public static synchronized void resetForTest() {
        cachedCssStyleItems = null;
        BUILTIN_TYPE_TABLE.clear();
    }

    public static String getBuiltinType(String lookupType, String memberName) {
        if (BUILTIN_TYPE_TABLE.isEmpty()) {
            loadBuiltinTypeTable();
        }
        return BUILTIN_TYPE_TABLE.get(lookupType + "." + memberName);
    }

    public static String getBaseMemberName(String label) {
        if (label == null) return "";
        int paren = label.indexOf('(');
        return (paren >= 0 ? label.substring(0, paren) : label).trim();
    }

    public static boolean isContextualIdentifierName(String name) {
        if (name == null) return false;
        switch (name) {
            case "type":
            case "from":
            case "as":
            case "of":
            case "get":
            case "set":
            case "async":
            case "target":
            case "status":
            case "name":
            case "event":
            case "length":
            case "style":
            case "fetch":
                return true;
            default:
                return false;
        }
    }

    public static boolean isIgnoredClassMember(String name) {
        if (name == null || name.isEmpty()) return true;
        return "constructor".equals(name) || "prototype".equals(name) || "function".equals(name);
    }

    public static boolean isArrowIdentity(String args) {
        if (args == null) return false;
        int arrowIdx = args.indexOf("=>");
        if (arrowIdx == -1) return false;
        String after = args.substring(arrowIdx + 2).trim();
        if (after.isEmpty()) return false;
        for (int i = 0; i < after.length(); i++) {
            char c = after.charAt(i);
            if (i == 0) {
                if (!Character.isLetter(c) && c != '_' && c != '$') return false;
            } else if (!Character.isLetterOrDigit(c) && c != '_' && c != '$') {
                return false;
            }
        }
        return true;
    }

    public static String camelToKebabCase(String camel) {
        if (camel == null || camel.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < camel.length(); i++) {
            char c = camel.charAt(i);
            if (Character.isUpperCase(c)) {
                sb.append('-').append(Character.toLowerCase(c));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    public static String kebabToCamelCase(String kebab) {
        if (kebab == null || kebab.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        boolean upperNext = false;
        for (int i = 0; i < kebab.length(); i++) {
            char c = kebab.charAt(i);
            if (c == '-') {
                upperNext = true;
            } else if (upperNext) {
                sb.append(Character.toUpperCase(c));
                upperNext = false;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    public static List<CompletionItem> getCssStyleItems() {
        if (cachedCssStyleItems != null) {
            return cachedCssStyleItems;
        }
        synchronized (JsBuiltinMemberCatalog.class) {
            if (cachedCssStyleItems != null) return cachedCssStyleItems;
            List<CompletionItem> items = new ArrayList<>();
            String[] methods = {"setProperty", "getPropertyValue", "removeProperty", "item"};
            for (String m : methods) {
                CompletionItem ci = new CompletionItem(m, m + "()", "", CompletionItem.Type.FUNCTION, m.length() + 1);
                CompletionPresentationNormalizer.applyOrigin(ci, "()", "CSSStyle");
                ci.setProximityBoost(160);
                items.add(ci);
            }
            CompletionItem cssText = new CompletionItem("cssText", "cssText", "", CompletionItem.Type.VALUE, 0);
            CompletionPresentationNormalizer.applyOrigin(cssText, null, "CSSStyle");
            cssText.setProximityBoost(160);
            items.add(cssText);
            CompletionItem len = new CompletionItem("length", "length", "", CompletionItem.Type.VALUE, 0);
            CompletionPresentationNormalizer.applyOrigin(len, null, "CSSStyle");
            len.setProximityBoost(160);
            items.add(len);

            Set<String> seen = new HashSet<>();
            Collections.addAll(seen, "setProperty", "getPropertyValue", "removeProperty", "item", "cssText", "length");

            String[] commonProps = {
                    "backgroundColor", "color", "display", "flexDirection", "justifyContent", "alignItems",
                    "zIndex", "opacity", "transform", "margin", "padding", "width", "height", "fontSize",
                    "fontWeight", "border", "borderRadius", "boxShadow", "cursor", "overflow", "position",
                    "top", "bottom", "left", "right", "textAlign", "lineHeight", "visibility", "whiteSpace"
            };
            for (String p : commonProps) {
                if (seen.add(p)) {
                    CompletionItem ci = new CompletionItem(p, p, "", CompletionItem.Type.VALUE, 0);
                    CompletionPresentationNormalizer.applyOrigin(ci, null, "CSSStyle");
                    ci.setProximityBoost(150);
                    String doc = CssDocumentationProvider.getPropertyMarkdown(camelToKebabCase(p));
                    if (doc != null && !doc.isEmpty()) {
                        ci.setDocumentation(doc);
                    }
                    items.add(ci);
                }
            }

            StaticCompletionItem[] cssProps = StaticCompletionLoader.getCssProperties();
            if (cssProps != null && cssProps.length > 0) {
                for (StaticCompletionItem item : cssProps) {
                    if (item != null && item.label != null && !item.label.isEmpty() && !item.label.startsWith("-")) {
                        String camel = kebabToCamelCase(item.label);
                        if (seen.add(camel)) {
                            CompletionItem ci = new CompletionItem(camel, camel, "", CompletionItem.Type.VALUE, 0);
                            CompletionPresentationNormalizer.applyOrigin(ci, null, "CSSStyle");
                            ci.setProximityBoost(140);
                            String doc = CssDocumentationProvider.getPropertyMarkdown(item.label);
                            if (doc == null || doc.isEmpty()) {
                                doc = item.detail;
                            }
                            if (doc != null && !doc.isEmpty()) {
                                ci.setDocumentation(doc);
                            }
                            items.add(ci);
                        }
                    }
                }
            }
            cachedCssStyleItems = Collections.unmodifiableList(items);
            return cachedCssStyleItems;
        }
    }

    public static List<CompletionItem> buildEventMembers(String typeName, String word) {
        List<CompletionItem> items = new ArrayList<>();
        String subtype = "";
        if (typeName != null && typeName.startsWith("@DOM_EVENT:")) {
            subtype = typeName.substring(11);
        }

        // Base DOM Event properties shared across all event types
        List<String> props = new ArrayList<>();
        addUniqueStrings(props, "target", "currentTarget", "type", "bubbles", "cancelable",
                "composed", "timeStamp", "isTrusted", "defaultPrevented", "eventPhase", "srcElement");

        boolean isAllGeneric = subtype.isEmpty() || "Event".equalsIgnoreCase(subtype);
        if ("PointerEvent".equalsIgnoreCase(subtype) || "MouseEvent".equalsIgnoreCase(subtype) || isAllGeneric) {
            addUniqueStrings(props, "clientX", "clientY", "screenX", "screenY", "pageX", "pageY",
                    "offsetX", "offsetY", "movementX", "movementY", "button", "buttons",
                    "relatedTarget", "altKey", "ctrlKey", "shiftKey", "metaKey");
        }
        if ("PointerEvent".equalsIgnoreCase(subtype)) {
            addUniqueStrings(props, "pointerId", "pointerType", "pressure", "width", "height", "isPrimary");
        }
        if ("KeyboardEvent".equalsIgnoreCase(subtype) || isAllGeneric) {
            addUniqueStrings(props, "key", "code", "keyCode", "which", "repeat", "location",
                    "isComposing", "altKey", "ctrlKey", "shiftKey", "metaKey");
        }
        if ("InputEvent".equalsIgnoreCase(subtype)) {
            addUniqueStrings(props, "data", "inputType", "isComposing", "dataTransfer");
        }
        if ("SubmitEvent".equalsIgnoreCase(subtype)) {
            addUniqueStrings(props, "submitter");
        }
        if ("FocusEvent".equalsIgnoreCase(subtype)) {
            addUniqueStrings(props, "relatedTarget");
        }
        if ("WheelEvent".equalsIgnoreCase(subtype)) {
            addUniqueStrings(props, "deltaX", "deltaY", "deltaZ", "deltaMode");
        }
        if ("TouchEvent".equalsIgnoreCase(subtype)) {
            addUniqueStrings(props, "touches", "targetTouches", "changedTouches",
                    "altKey", "ctrlKey", "shiftKey", "metaKey");
        }
        if ("DragEvent".equalsIgnoreCase(subtype)) {
            addUniqueStrings(props, "dataTransfer", "clientX", "clientY", "screenX", "screenY");
        }
        if ("ClipboardEvent".equalsIgnoreCase(subtype)) {
            addUniqueStrings(props, "clipboardData");
        }
        if ("MessageEvent".equalsIgnoreCase(subtype)) {
            addUniqueStrings(props, "data", "origin", "lastEventId", "source", "ports");
        }
        if ("StorageEvent".equalsIgnoreCase(subtype)) {
            addUniqueStrings(props, "key", "oldValue", "newValue", "url", "storageArea");
        }
        if ("ErrorEvent".equalsIgnoreCase(subtype)) {
            addUniqueStrings(props, "message", "filename", "lineno", "colno", "error");
        }
        if ("CustomEvent".equalsIgnoreCase(subtype)) {
            addUniqueStrings(props, "detail");
        }

        String eventOwner = !subtype.isEmpty() ? subtype : "Event";
        for (String p : props) {
            CompletionItem ci = new CompletionItem(p, p, "", CompletionItem.Type.VALUE, 0);
            CompletionPresentationNormalizer.applyOrigin(ci, null, eventOwner);
            ci.setProximityBoost("target".equals(p) || "currentTarget".equals(p) ? 160 : 140);
            ci.setReplaceLength(word != null ? word.length() : 0);
            items.add(ci);
        }

        List<String> methods = new ArrayList<>();
        addUniqueStrings(methods, "preventDefault", "stopPropagation", "stopImmediatePropagation", "composedPath");
        if ("KeyboardEvent".equalsIgnoreCase(subtype) || "MouseEvent".equalsIgnoreCase(subtype)
                || "PointerEvent".equalsIgnoreCase(subtype)) {
            addUniqueStrings(methods, "getModifierState");
        }
        for (String m : methods) {
            CompletionItem ci = new CompletionItem(m, m + "()", "", CompletionItem.Type.FUNCTION, m.length() + 1);
            CompletionPresentationNormalizer.applyOrigin(ci, "()", eventOwner);
            ci.setProximityBoost(140);
            ci.setReplaceLength(word != null ? word.length() : 0);
            items.add(ci);
        }
        return CompletionRanker.filterAndRank(items, word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
    }

    public static List<CompletionItem> buildDataTransferMembers(String word) {
        String[] members = {"files", "types", "items", "dropEffect", "effectAllowed",
                "getData", "setData", "clearData", "setDragImage"};
        return buildMemberList("DataTransfer", members, word, CompletionItem.Type.VALUE);
    }

    public static List<CompletionItem> buildTouchListMembers(String word) {
        String[] members = {"length", "item"};
        return buildMemberList("TouchList", members, word, CompletionItem.Type.VALUE);
    }

    private static void addUniqueStrings(List<String> out, String... vals) {
        for (String v : vals) {
            if (!out.contains(v)) out.add(v);
        }
    }

    public static List<String> extractObjectKeys(String text, boolean allowEquals) {
        List<String> keys = new ArrayList<>();
        if (text == null || text.isEmpty()) return keys;
        int len = text.length();
        int i = 0;
        while (i < len) {
            char c = text.charAt(i);
            if (Character.isLetter(c) || c == '_' || c == '$') {
                int start = i;
                while (i < len && (Character.isLetterOrDigit(text.charAt(i)) || text.charAt(i) == '_' || text.charAt(i) == '$')) {
                    i++;
                }
                String id = text.substring(start, i);
                while (i < len && Character.isWhitespace(text.charAt(i))) i++;
                if (i < len) {
                    char next = text.charAt(i);
                    if ((next == ':' || (allowEquals && next == '=')) && !keys.contains(id)) {
                        keys.add(id);
                    }
                }
            } else if (c == '"' || c == '\'' || c == '`') {
                char quote = c;
                i++;
                while (i < len && text.charAt(i) != quote) {
                    if (text.charAt(i) == '\\' && i + 1 < len) i++;
                    i++;
                }
                if (i < len) i++;
            } else {
                i++;
            }
        }
        return keys;
    }

    public static List<CompletionItem> buildMemberList(String ns, String[] methods, String word, CompletionItem.Type defaultType) {
        if (methods == null) return new ArrayList<>();
        List<CompletionItem> items = new ArrayList<>();
        JsSpecification spec = StaticCompletionLoader.getJsSpecification();
        for (String rawMethod : methods) {
            String m = rawMethod.trim();
            if (m.isEmpty()) continue;
            JsSpecification.PropertyMemberInfo propInfo = spec != null ? spec.getLspProperty(ns, m) : null;
            boolean isProp = propInfo != null
                    || (spec != null && spec.isKnownPropertyName(m))
                    || KNOWN_PROPERTY_NAMES.contains(m);
            boolean isConstant = isProp || m.equals(m.toUpperCase()) || "length".equals(m) || "size".equals(m)
                    || Character.isUpperCase(m.charAt(0));

            JsStandardLibrary.SignatureInfo sig = isProp ? null
                    : JsStandardLibrary.getBuiltinSignature(ns != null ? ns + "." + m : m, ns);
            if (!isProp && sig == null) {
                sig = JsStandardLibrary.getBuiltinSignature(m, ns);
            }

            String owner = formatOwnerName(ns);
            String insert;
            CompletionItem.Type type;
            String inlineParams = null;
            String doc = "";

            if (isConstant) {
                insert = m;
                type = CompletionItem.Type.VALUE;
                if (propInfo != null && !propInfo.doc.isEmpty()) {
                    doc = propInfo.doc;
                }
            } else if (sig != null && sig.getSnippetTemplate() != null && !sig.getSnippetTemplate().isEmpty()) {
                insert = sig.getSnippetTemplate();
                type = CompletionItem.Type.SNIPPET;
                inlineParams = CompletionPresentationNormalizer.extractInlineParams(sig.detail, m);
                if (inlineParams.isEmpty()) inlineParams = "()";
                doc = sig.doc;
            } else {
                insert = m + "()";
                type = CompletionItem.Type.SNIPPET;
                inlineParams = (sig != null && sig.detail != null)
                        ? CompletionPresentationNormalizer.extractInlineParams(sig.detail, m)
                        : "()";
                if (inlineParams.isEmpty()) inlineParams = "()";
                if (sig != null) doc = sig.doc;
            }

            CompletionItem ci = new CompletionItem(m, insert, "", type, 0);
            CompletionPresentationNormalizer.applyOrigin(ci, inlineParams, owner);
            if (type == CompletionItem.Type.SNIPPET || TextMateSnippetParser.containsSnippetSyntax(insert)) {
                ci.setSnippet(true);
                ci.setInsertTextFormat(InsertTextFormat.SNIPPET);
            }
            String richDoc = JsDocumentationProvider.resolveMemberDoc(ns, m, "javascript");
            if (richDoc != null && !richDoc.isEmpty()) {
                doc = richDoc;
            }
            boolean isDeprecated = (propInfo != null && propInfo.deprecated)
                    || (spec != null && spec.isDeprecatedMember(ns, m));
            if (isDeprecated) {
                if (doc == null || doc.isEmpty()) {
                    doc = "@deprecated";
                } else if (!doc.contains("@deprecated")) {
                    doc = "@deprecated\n\n" + doc;
                }
                ci.setProximityBoost(-1000);
            } else {
                ci.setProximityBoost(("length".equals(m) || "size".equals(m)) ? 160 : 140);
            }
            if (doc != null && !doc.isEmpty()) {
                ci.setDocumentation(doc);
                StreamingCompletionReader.registerDocumentation("js_member", m, doc);
            }
            ci.setReplaceLength(word != null ? word.length() : 0);
            items.add(ci);
        }

        String owner = formatOwnerName(ns);
        if (ns != null && ("array".equalsIgnoreCase(ns) || "string".equalsIgnoreCase(ns))) {
            ensurePropertyPresent(items, "length", owner, word);
        } else if (ns != null && ("map".equalsIgnoreCase(ns) || "set".equalsIgnoreCase(ns))) {
            ensurePropertyPresent(items, "size", owner, word);
        }

        if (word == null || word.isEmpty()) {
            return items;
        }
        List<CompletionItem> filtered = CompletionRanker.filterAndRank(items, word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
        for (CompletionItem ci : filtered) {
            ci.setReplaceLength(word.length());
        }
        return filtered;
    }

    private static void ensurePropertyPresent(List<CompletionItem> items, String propName, String owner, String word) {
        for (CompletionItem ci : items) {
            if (propName.equals(ci.getLabel())) return;
        }
        CompletionItem prop = new CompletionItem(propName, propName, "", CompletionItem.Type.VALUE, 0);
        CompletionPresentationNormalizer.applyOrigin(prop, null, owner);
        prop.setProximityBoost(160);
        prop.setReplaceLength(word != null ? word.length() : 0);
        items.add(0, prop);
    }

    private static String formatOwnerName(String ns) {
        if (ns == null || ns.isEmpty()) return "";
        String lower = ns.toLowerCase(java.util.Locale.ROOT);
        switch (lower) {
            case "array": return "Array";
            case "string": return "String";
            case "number": return "Number";
            case "boolean": return "Boolean";
            case "promise": return "Promise";
            case "object": return "Object";
            case "map": return "Map";
            case "set": return "Set";
            case "date": return "Date";
            case "regexp": return "RegExp";
            case "document": return "Document";
            case "window": return "Window";
            case "element": return "Element";
            case "event": return "Event";
            case "cssstyle": return "CSSStyle";
            case "math": return "Math";
            case "json": return "JSON";
            default: return ns;
        }
    }
}
