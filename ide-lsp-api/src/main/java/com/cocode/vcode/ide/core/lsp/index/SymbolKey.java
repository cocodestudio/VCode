package com.cocode.vcode.ide.core.lsp.index;

import java.util.Locale;

/**
 * Deterministic namespace keys for indexing and querying code symbols in flat-memory segments.
 */
public final class SymbolKey {

    public static final String PREFIX_CSS_CLASS = "css:cls:";
    public static final String PREFIX_CSS_CLASS_SCOPED = "css:class:";
    public static final String PREFIX_CSS_ID = "css:id:";
    public static final String PREFIX_HTML_ID = "html:id:";
    public static final String PREFIX_HTML_TAG = "html:tag:";
    public static final String PREFIX_JS_EXPORT = "js:exp:";
    public static final String PREFIX_JS_EXPORT_SCOPED = "js:export:";
    public static final String PREFIX_JS_CLASS = "js:cls:";
    public static final String PREFIX_JS_MODULE = "js:mod:";
    public static final String PREFIX_CSS_VARIABLE = "css:var:";
    public static final String PREFIX_JS_GLOBAL = "js:glb:";
    public static final String PREFIX_TS_TYPE = "ts:typ:";
    public static final String PREFIX_JS_MEMBER = "js:mem:";
    public static final String PREFIX_JS_SYMBOL = "js:sym:";
    public static final String PREFIX_JSON_KEY = "json:key:";

    private SymbolKey() {
    }

    public static String cssClass(String className) {
        return PREFIX_CSS_CLASS + (className != null ? className.trim() : "");
    }

    public static String cssId(String idName) {
        return PREFIX_CSS_ID + (idName != null ? idName.trim() : "");
    }

    public static String htmlId(String idName) {
        return PREFIX_HTML_ID + (idName != null ? idName.trim() : "");
    }

    public static String htmlTag(String tagName) {
        return PREFIX_HTML_TAG + (tagName != null ? tagName.trim() : "");
    }

    public static String jsExport(String relativePath, String exportName) {
        String cleanPath = relativePath != null ? relativePath.replace('\\', '/') : "";
        String cleanName = exportName != null ? exportName.trim() : "";
        return PREFIX_JS_EXPORT + cleanPath + "#" + cleanName;
    }

    public static String jsClassMember(String className, String memberName) {
        String cleanClass = className != null ? className.trim() : "";
        String cleanMember = memberName != null ? memberName.trim() : "";
        return PREFIX_JS_CLASS + cleanClass + "." + cleanMember;
    }

    public static String jsClassPrefix(String className) {
        String cleanClass = className != null ? className.trim() : "";
        return PREFIX_JS_CLASS + cleanClass + ".";
    }

    public static String jsExportPathPrefix(String relativePath) {
        String cleanPath = relativePath != null ? relativePath.replace('\\', '/') : "";
        return PREFIX_JS_EXPORT + cleanPath + "#";
    }

    public static String cssVar(String varName) {
        return PREFIX_CSS_VARIABLE + (varName != null ? varName.trim() : "");
    }

    public static String jsGlobal(String relativePath, String name) {
        String cleanPath = relativePath != null ? relativePath.replace('\\', '/') : "";
        String cleanName = name != null ? name.trim() : "";
        return PREFIX_JS_GLOBAL + cleanPath + "#" + cleanName;
    }

    public static String tsType(String relativePath, String typeName) {
        String cleanPath = relativePath != null ? relativePath.replace('\\', '/') : "";
        String cleanName = typeName != null ? typeName.trim() : "";
        return PREFIX_TS_TYPE + cleanPath + "#" + cleanName;
    }

    public static String jsMember(String relativePath, String ownerName, String memberName) {
        String cleanPath = relativePath != null ? relativePath.replace('\\', '/') : "";
        String cleanOwner = ownerName != null ? ownerName.trim() : "";
        String cleanMember = memberName != null ? memberName.trim() : "";
        return PREFIX_JS_MEMBER + cleanPath + "#" + cleanOwner + "." + cleanMember;
    }

    public static String jsMemberPrefix(String relativePath, String ownerName) {
        String cleanPath = relativePath != null ? relativePath.replace('\\', '/') : "";
        String cleanOwner = ownerName != null ? ownerName.trim() : "";
        return PREFIX_JS_MEMBER + cleanPath + "#" + cleanOwner + ".";
    }

    public static String jsSymbolGlobalLookup(String symbolName, String relativePath) {
        String cleanName = symbolName != null ? symbolName.trim().toLowerCase(Locale.ROOT) : "";
        String cleanPath = relativePath != null ? relativePath.replace('\\', '/') : "";
        return PREFIX_JS_SYMBOL + cleanName + "#" + cleanPath;
    }

    public static String jsExportScoped(String symbolName, String relativePath) {
        String cleanName = symbolName != null ? symbolName.trim().toLowerCase(Locale.ROOT) : "";
        String cleanPath = relativePath != null ? relativePath.replace('\\', '/') : "";
        return PREFIX_JS_EXPORT_SCOPED + cleanName + "#" + cleanPath;
    }

    public static String jsGlobalSymbol(String symbolName, String relativePath) {
        return jsSymbolGlobalLookup(symbolName, relativePath);
    }

    public static String htmlIdScoped(String idName, String relativePath) {
        String cleanName = idName != null ? idName.trim().toLowerCase(Locale.ROOT) : "";
        String cleanPath = relativePath != null ? relativePath.replace('\\', '/') : "";
        return PREFIX_HTML_ID + cleanName + "#" + cleanPath;
    }

    public static String cssClassScoped(String className, String relativePath) {
        String cleanName = className != null ? className.trim().toLowerCase(Locale.ROOT) : "";
        String cleanPath = relativePath != null ? relativePath.replace('\\', '/') : "";
        return PREFIX_CSS_CLASS_SCOPED + cleanName + "#" + cleanPath;
    }

    public static String jsonKey(String relativePath, String keyPath) {
        String cleanPath = relativePath != null ? relativePath.replace('\\', '/') : "";
        String cleanKey = keyPath != null ? keyPath.trim() : "";
        return PREFIX_JSON_KEY + cleanPath + "#" + cleanKey;
    }

    public static String extractName(String key) {
        if (key == null) return "";
        if (key.startsWith(PREFIX_CSS_CLASS_SCOPED)) {
            int hashIdx = key.indexOf('#');
            return hashIdx >= 0 ? key.substring(PREFIX_CSS_CLASS_SCOPED.length(), hashIdx) : key.substring(PREFIX_CSS_CLASS_SCOPED.length());
        } else if (key.startsWith(PREFIX_CSS_CLASS)) {
            return key.substring(PREFIX_CSS_CLASS.length());
        } else if (key.startsWith(PREFIX_CSS_ID)) {
            return key.substring(PREFIX_CSS_ID.length());
        } else if (key.startsWith(PREFIX_CSS_VARIABLE)) {
            return key.substring(PREFIX_CSS_VARIABLE.length());
        } else if (key.startsWith(PREFIX_HTML_ID)) {
            int hashIdx = key.indexOf('#');
            return hashIdx >= 0 ? key.substring(PREFIX_HTML_ID.length(), hashIdx) : key.substring(PREFIX_HTML_ID.length());
        } else if (key.startsWith(PREFIX_HTML_TAG)) {
            return key.substring(PREFIX_HTML_TAG.length());
        } else if (key.startsWith(PREFIX_JS_EXPORT_SCOPED)) {
            int hashIdx = key.indexOf('#');
            return hashIdx >= 0 ? key.substring(PREFIX_JS_EXPORT_SCOPED.length(), hashIdx) : key.substring(PREFIX_JS_EXPORT_SCOPED.length());
        } else if (key.startsWith(PREFIX_JS_EXPORT) || key.startsWith(PREFIX_JS_GLOBAL) || key.startsWith(PREFIX_TS_TYPE) || key.startsWith(PREFIX_JSON_KEY)) {
            int hashIdx = key.indexOf('#');
            return hashIdx >= 0 && hashIdx + 1 < key.length() ? key.substring(hashIdx + 1) : key;
        } else if (key.startsWith(PREFIX_JS_CLASS)) {
            int dotIdx = key.indexOf('.');
            return dotIdx >= 0 && dotIdx + 1 < key.length() ? key.substring(dotIdx + 1) : key;
        } else if (key.startsWith(PREFIX_JS_MEMBER)) {
            int dotIdx = key.lastIndexOf('.');
            return dotIdx >= 0 && dotIdx + 1 < key.length() ? key.substring(dotIdx + 1) : key;
        } else if (key.startsWith(PREFIX_JS_SYMBOL)) {
            int hashIdx = key.indexOf('#');
            return hashIdx >= 0 ? key.substring(PREFIX_JS_SYMBOL.length(), hashIdx) : key.substring(PREFIX_JS_SYMBOL.length());
        }
        return key;
    }

    public static String extractPath(String key) {
        if (key == null) return "";
        if (key.startsWith(PREFIX_JS_SYMBOL) || key.startsWith(PREFIX_JS_EXPORT_SCOPED)
                || key.startsWith(PREFIX_CSS_CLASS_SCOPED) || key.startsWith(PREFIX_HTML_ID)) {
            int hashIdx = key.indexOf('#');
            return hashIdx >= 0 && hashIdx + 1 < key.length() ? key.substring(hashIdx + 1) : "";
        } else if (key.startsWith(PREFIX_JS_EXPORT) || key.startsWith(PREFIX_JS_GLOBAL)
                || key.startsWith(PREFIX_TS_TYPE) || key.startsWith(PREFIX_JS_MEMBER) || key.startsWith(PREFIX_JSON_KEY)) {
            int firstColon = key.indexOf(':');
            int secondColon = firstColon >= 0 ? key.indexOf(':', firstColon + 1) : -1;
            int prefixLen = secondColon >= 0 ? secondColon + 1 : -1;
            int hashIdx = key.indexOf('#');
            if (prefixLen > 0 && hashIdx > prefixLen) {
                return key.substring(prefixLen, hashIdx);
            }
        }
        return "";
    }
}
