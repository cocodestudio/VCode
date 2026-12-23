package com.cocode.vcode.ide.core.language.js;

import com.cocode.vcode.ide.core.completion.staticdata.JsSpecification;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;


import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Standard library definitions and built-in objects for JavaScript autocompletion and linting.
 * Delegates to unified {@link JsSpecification} loaded via {@link StaticCompletionLoader}.
 */
public class JsStandardLibrary {

    public static final Map<String, String[]> PROTOTYPE_METHODS = new HashMap<>();
    public static final Map<String, String> CHAIN_RETURN_TYPES = new HashMap<>();
    public static final Set<String> PROMISE_FUNCTIONS = new HashSet<>();
    public static final Map<String, Map<String, SignatureInfo>> SIGNATURES_BY_CONTAINER = new HashMap<>();
    public static final Map<String, SignatureInfo> GLOBAL_SIGNATURES = new HashMap<>();
    public static final Map<String, SignatureInfo> PROTOTYPE_SIGNATURES_BY_NAME = new HashMap<>();
    private static final Object lock = new Object();
    public static String[][] DOT_METHODS;
    public static String[] EVENT_NAMES;
    private static volatile boolean loaded = false;

    static {
        ensureLoaded();
    }

    public static void ensureLoaded() {
        if (loaded) return;
        synchronized (lock) {
            if (loaded) return;
            loadFromAssets();
            loaded = true;
        }
    }

    public static void reloadForTest() {
        synchronized (lock) {
            loaded = false;
            ensureLoaded();
        }
    }

    private static void loadFromAssets() {
        PROTOTYPE_METHODS.clear();
        CHAIN_RETURN_TYPES.clear();
        PROMISE_FUNCTIONS.clear();
        SIGNATURES_BY_CONTAINER.clear();
        GLOBAL_SIGNATURES.clear();
        PROTOTYPE_SIGNATURES_BY_NAME.clear();

        JsSpecification spec = StaticCompletionLoader.getJsSpecification();
        if (spec != null) {
            DOT_METHODS = spec.dotMethods;
            EVENT_NAMES = spec.eventNames;
            PROTOTYPE_METHODS.putAll(spec.prototypeMethods);
            CHAIN_RETURN_TYPES.putAll(spec.chainReturnTypes);
            PROMISE_FUNCTIONS.addAll(spec.promiseFunctions);
            SIGNATURES_BY_CONTAINER.putAll(spec.signaturesByContainer);
            GLOBAL_SIGNATURES.putAll(spec.globalSignatures);
            PROTOTYPE_SIGNATURES_BY_NAME.putAll(spec.prototypeSignaturesByName);
        } else {
            DOT_METHODS = new String[0][0];
            EVENT_NAMES = new String[0];
        }
    }

    /**
     * Determines whether a parameter name or descriptor represents an optional parameter.
     * Recognizes TypeScript/JSDoc conventions ('?', '=', '[]') as well as standard JavaScript
     * APIs where trailing context/options/indices are universally optional.
     */
    public static boolean isOptionalParameter(String param) {
        if (param == null) return false;
        String p = param.trim();
        if (p.isEmpty()) return true;
        if (p.contains("?") || p.contains("=") || p.contains("[") || p.contains("]")) {
            return true;
        }
        int colonIdx = p.indexOf(':');
        String name = colonIdx >= 0 ? p.substring(0, colonIdx).trim() : p;
        if (name.endsWith("?")) {
            return true;
        }
        String lower = name.toLowerCase(java.util.Locale.US);
        return lower.equals("thisarg")
                || lower.equals("thisargument")
                || lower.equals("initialvalue")
                || lower.equals("fromindex")
                || lower.equals("position")
                || lower.equals("comparefn")
                || lower.equals("separator")
                || lower.equals("depth")
                || lower.equals("options")
                || lower.equals("start")
                || lower.equals("end")
                || lower.equals("deletecount")
                || lower.equals("init")
                || lower.equals("timeout")
                || lower.equals("locales")
                || lower.equals("digits")
                || lower.equals("pseudoelt")
                || lower.equals("aligntotop")
                || lower.equals("force")
                || lower.equals("deep")
                || lower.equals("replacer")
                || lower.equals("space")
                || lower.equals("reviver")
                || lower.equals("radix")
                || lower.equals("fractiondigits")
                || lower.equals("length")
                || lower.equals("limit")
                || lower.equals("padstring")
                || lower.equals("onrejected")
                || lower.startsWith("opt_");
    }

    /**
     * Resolves built-in signature info for a function or method invocation.
     *
     * @param funcName     full function or member expression string (e.g. "console.log", "fetch", "arr.push")
     * @param receiverType optional inferred receiver type (e.g. "@ARRAY", "@STRING", "element")
     * @return matching SignatureInfo or null if not found
     */
    public static SignatureInfo getBuiltinSignature(String funcName, String receiverType) {
        if (funcName == null || funcName.isEmpty()) return null;
        ensureLoaded();

        int dotIdx = funcName.lastIndexOf('.');
        if (dotIdx >= 0) {
            String container = funcName.substring(0, dotIdx);
            String method = funcName.substring(dotIdx + 1);

            if ("this".equals(container) || "super".equals(container)) {
                return null;
            }

            // Never expose non-callable properties (e.g. document.body, Math.PI, Symbol.dispose) as signatures
            JsSpecification spec = StaticCompletionLoader.getJsSpecification();
            if (spec != null && spec.getLspProperty(container, method) != null) {
                return null;
            }

            // Look up direct container object (e.g. console, Math, document, JSON, URL)
            Map<String, SignatureInfo> cMap = SIGNATURES_BY_CONTAINER.get(container);
            if (cMap != null && cMap.containsKey(method)) {
                return cMap.get(method);
            }

            // Look up inferred receiver type FIRST to avoid cross-type collisions (e.g. at/slice/includes)
            if (receiverType != null && !receiverType.isEmpty()) {
                String protoContainer = mapTypeToContainer(receiverType);
                if (protoContainer != null) {
                    if (spec != null && spec.getLspProperty(protoContainer, method) != null) {
                        return null;
                    }
                    Map<String, SignatureInfo> pMap = SIGNATURES_BY_CONTAINER.get(protoContainer);
                    if (pMap != null && pMap.containsKey(method)) {
                        return pMap.get(method);
                    }
                    return null;
                }
                // Known non-builtin type (user class, interface, type alias): never collide with built-in prototypes
                return null;
            }

            // Fallback to standard prototype method by name (e.g. push, slice, replace, addEventListener)
            SignatureInfo protoSig = PROTOTYPE_SIGNATURES_BY_NAME.get(method);
            if (protoSig != null) {
                return protoSig;
            }

            // Check global identifiers when container is window
            if ("window".equals(container)) {
                return GLOBAL_SIGNATURES.get(method);
            }

            return null;
        } else {
            // Standalone function or constructor call (e.g. "fetch", "setTimeout", "Promise", "Date")
            SignatureInfo globalSig = GLOBAL_SIGNATURES.get(funcName);
            if (globalSig != null) {
                return globalSig;
            }
            // Fallback to prototype method (e.g. if invoked directly or bound)
            return PROTOTYPE_SIGNATURES_BY_NAME.get(funcName);
        }
    }

    public static boolean isDeprecatedGlobal(String name) {
        JsSpecification spec = StaticCompletionLoader.getJsSpecification();
        return spec != null && spec.isDeprecatedGlobal(name);
    }

    public static boolean isDeprecatedMember(String container, String memberName) {
        JsSpecification spec = StaticCompletionLoader.getJsSpecification();
        return spec != null && spec.isDeprecatedMember(container, memberName);
    }

    public static JsSpecification.PropertyMemberInfo getPropertyMember(String container, String memberName) {
        JsSpecification spec = StaticCompletionLoader.getJsSpecification();
        return spec != null ? spec.getLspProperty(container, memberName) : null;
    }

    private static String mapTypeToContainer(String type) {
        if (type == null) return null;
        String upper = type.toUpperCase(Locale.ROOT);
        switch (upper) {
            case "@ARRAY":
            case "@ARRAY_OF_STRING":
            case "ARRAY":
                return "__array__";
            case "@STRING":
            case "STRING":
                return "__string__";
            case "@NUMBER":
            case "NUMBER":
                return "__number__";
            case "@BOOLEAN":
            case "BOOLEAN":
                return "__boolean__";
            case "@PROMISE":
            case "PROMISE":
                return "__promise__";
            case "@MAP":
            case "MAP":
                return "__map__";
            case "@SET":
            case "SET":
                return "__set__";
            case "@DATE":
            case "DATE":
                return "__date__";
            case "@REGEXP":
            case "REGEXP":
                return "__regexp__";
            case "@DOM_ELEMENT":
            case "ELEMENT":
            case "HTMLELEMENT":
                return "__element__";
            case "@NODE_LIST":
            case "NODELIST":
                return "__nodelist__";
            case "@RESPONSE":
            case "RESPONSE":
                return "__response__";
            case "@EVENT":
            case "EVENT":
                return "__event__";
            case "@DOM_TOKEN_LIST":
            case "CLASSLIST":
            case "DOMTOKENLIST":
                return "__classlist__";
            case "@CSS_STYLE_DECL":
            case "STYLE":
            case "CSSSTYLEDECLARATION":
                return "__style__";
            case "CANVASCONTEXT":
            case "CANVASRENDERINGCONTEXT2D":
                return "__canvascontext__";
            case "@BLOB":
            case "BLOB":
                return "__blob__";
            case "@FILE":
            case "FILE":
                return "__file__";
            case "FILEREADER":
                return "__filereader__";
            case "@URLSEARCHPARAMS":
            case "URLSEARCHPARAMS":
                return "__urlsearchparams__";
            case "@HEADERS":
            case "HEADERS":
                return "__headers__";
            case "@REQUEST":
            case "REQUEST":
                return "__request__";
            case "@ABORT_CONTROLLER":
            case "ABORTCONTROLLER":
                return "__abortcontroller__";
            case "@ABORT_SIGNAL":
            case "ABORTSIGNAL":
                return "__abortsignal__";
            case "@TYPED_ARRAY":
            case "TYPEDARRAY":
            case "UINT8ARRAY":
            case "INT8ARRAY":
            case "UINT8CLAMPEDARRAY":
            case "INT16ARRAY":
            case "UINT16ARRAY":
            case "INT32ARRAY":
            case "UINT32ARRAY":
            case "FLOAT16ARRAY":
            case "FLOAT32ARRAY":
            case "FLOAT64ARRAY":
            case "BIGINT64ARRAY":
            case "BIGUINT64ARRAY":
                return "__typedarray__";
            case "@BIGINT":
            case "BIGINT":
                return "__bigint__";
            case "@SYMBOL":
            case "SYMBOL":
                return "__symbol__";
            case "@FUNCTION":
            case "FUNCTION":
                return "__function__";
            case "@ITERATOR":
            case "ITERATOR":
                return "__iterator__";
            default:
                return null;
        }
    }

    public static final class SignatureInfo {
        public final String name;
        public final String detail;
        public final String doc;
        public final java.util.List<String> parameters;
        public final String snippetTemplate;

        public SignatureInfo(String name, String detail, String doc, java.util.List<String> parameters) {
            this(name, detail, doc, parameters, null);
        }

        public SignatureInfo(String name, String detail, String doc, java.util.List<String> parameters, String snippetTemplate) {
            this.name = name;
            this.detail = detail != null ? detail : name;
            this.doc = doc != null ? doc : "";
            this.parameters = parameters != null ? Collections.unmodifiableList(parameters) : Collections.emptyList();
            this.snippetTemplate = (snippetTemplate != null && !snippetTemplate.isEmpty())
                    ? snippetTemplate
                    : generateSnippetTemplate(name, this.parameters);
        }

        public String getSnippetTemplate() {
            return snippetTemplate;
        }

        private static String generateSnippetTemplate(String name, java.util.List<String> parameters) {
            if (name == null || name.isEmpty()) return "";
            if (parameters == null || parameters.isEmpty()) {
                return name + "()";
            }
            StringBuilder sb = new StringBuilder();
            sb.append(name).append('(');
            int tabstop = 1;
            for (int i = 0; i < parameters.size(); i++) {
                String p = parameters.get(i);
                if (tabstop > 1) {
                    sb.append(", ");
                }
                String clean = cleanParam(p);
                sb.append("${").append(tabstop++).append(':').append(clean).append('}');
            }
            sb.append(')');
            return sb.toString();
        }

        private static String cleanParam(String p) {
            if (p == null) return "arg";
            String s = p.trim();
            if (s.startsWith("...")) s = s.substring(3).trim();
            int colon = s.indexOf(':');
            if (colon >= 0) s = s.substring(0, colon).trim();
            int eq = s.indexOf('=');
            if (eq >= 0) s = s.substring(0, eq).trim();
            s = s.replace("?", "").replace("[", "").replace("]", "").trim();
            return s.isEmpty() ? "arg" : s;
        }
    }
}
