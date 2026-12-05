package com.cocode.vcode.ide.utils;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import org.json.JSONObject;

import java.io.File;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Detects CommonJS packages in {@code node_modules/} and wraps them into browser-safe
 * ES modules with null-safe named export extraction.
 */
public final class CjsToEsmTransformer {

    private static final Pattern ESM_EXPORT_PATTERN = Pattern.compile("(?m)^\\s*export(?:\\s+|\\{|\\*)");
    private static final Pattern ESM_IMPORT_PATTERN = Pattern.compile("(?m)^\\s*import(?:\\s+|\\{|\\*|['\"])");
    private static final Pattern CJS_EXPORTS_INDICATOR_PATTERN = Pattern.compile("\\b(?:module\\.exports|exports\\.)");
    private static final Pattern STATIC_NAMED_EXPORT_PATTERN =
            Pattern.compile("(?:^|[^\\w$.])(?:module\\.)?exports\\.([a-zA-Z_$][a-zA-Z0-9_$]*)\\s*=(?!=)");
    private static final Pattern OBJECT_LITERAL_EXPORTS_PATTERN =
            Pattern.compile("(?:^|[^\\w$.])(?:module\\.)?exports\\s*=\\s*\\{([^}]+)\\}");
    private static final Pattern OBJECT_KEY_PATTERN =
            Pattern.compile("(?:^|[,{\\s])(?:([a-zA-Z_$][a-zA-Z0-9_$]*)|['\"]([a-zA-Z_$][a-zA-Z0-9_$]*)['\"])\\s*(?::|(?=[,}])|\\()");

    private static final Set<String> RESERVED_JS_WORDS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "break", "case", "catch", "class", "const", "continue", "debugger", "default",
            "delete", "do", "else", "export", "extends", "finally", "for", "function",
            "if", "import", "in", "instanceof", "new", "return", "super", "switch",
            "this", "throw", "try", "typeof", "var", "void", "while", "with", "yield",
            "enum", "implements", "interface", "let", "package", "private", "protected",
            "public", "static", "await", "abstract", "boolean", "byte", "char", "double",
            "final", "float", "goto", "int", "long", "native", "short", "synchronized",
            "throws", "transient", "volatile", "null", "true", "false", "NaN", "undefined"
    )));

    private CjsToEsmTransformer() {
    }

    public static boolean isCommonJsModule(@NonNull String code,
                                           @Nullable File jsFile,
                                           @Nullable File projectRoot) {
        if (jsFile != null) {
            String fileName = jsFile.getName().toLowerCase(Locale.ROOT);
            if (fileName.endsWith(".mjs")) {
                return false;
            }
            File pkgJson = findEnclosingPackageJson(jsFile, projectRoot);
            if (pkgJson != null && pkgJson.isFile()) {
                String pkgText = ImportMapResolver.readPackageJsonText(pkgJson);
                if (pkgText != null && !pkgText.trim().isEmpty()) {
                    try {
                        JSONObject json = new JSONObject(pkgText);
                        if ("module".equalsIgnoreCase(json.optString("type", null))) {
                            return false;
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
        }
        if (ESM_EXPORT_PATTERN.matcher(code).find() || ESM_IMPORT_PATTERN.matcher(code).find()) {
            return false;
        }
        return CJS_EXPORTS_INDICATOR_PATTERN.matcher(code).find();
    }

    @Nullable
    public static File findEnclosingPackageJson(@NonNull File target, @Nullable File projectRoot) {
        File dir = target.isDirectory() ? target : target.getParentFile();
        while (dir != null) {
            File candidate = new File(dir, "package.json");
            if (candidate.isFile()) return candidate;
            if ("node_modules".equals(dir.getName())) break;
            if (projectRoot != null && dir.equals(projectRoot)) break;
            dir = dir.getParentFile();
        }
        return null;
    }

    @NonNull
    public static String wrapCommonJsToEsm(@NonNull String cjsCode) {
        Set<String> namedExports = findStaticNamedExports(cjsCode);
        StringBuilder sb = new StringBuilder(cjsCode.length() + 512);
        sb.append("const __vcode_module = { exports: {} };\n");
        sb.append("const __vcode_exports = __vcode_module.exports;\n");
        sb.append("function __vcode_require(id) { return undefined; }\n");
        sb.append("(function(module, exports, require, process) {\n");
        sb.append(cjsCode);
        if (!cjsCode.endsWith("\n")) {
            sb.append('\n');
        }
        sb.append("})(__vcode_module, __vcode_exports, __vcode_require, { env: { NODE_ENV: 'development' } });\n");
        sb.append("export default __vcode_module.exports;\n");
        for (String named : namedExports) {
            sb.append("export const ")
                    .append(named)
                    .append(" = (__vcode_module.exports != null ? __vcode_module.exports.")
                    .append(named)
                    .append(" : undefined);\n");
        }
        return sb.toString();
    }

    @NonNull
    public static Set<String> findStaticNamedExports(@NonNull String code) {
        Set<String> names = new LinkedHashSet<>();
        Matcher directMatcher = STATIC_NAMED_EXPORT_PATTERN.matcher(code);
        while (directMatcher.find()) {
            String name = directMatcher.group(1);
            if (name != null && !name.isEmpty() && !RESERVED_JS_WORDS.contains(name)) {
                names.add(name);
            }
        }
        Matcher objMatcher = OBJECT_LITERAL_EXPORTS_PATTERN.matcher(code);
        while (objMatcher.find()) {
            String body = objMatcher.group(1);
            if (body != null) {
                Matcher keyMatcher = OBJECT_KEY_PATTERN.matcher(body);
                while (keyMatcher.find()) {
                    String name = keyMatcher.group(1);
                    if (name == null || name.isEmpty()) name = keyMatcher.group(2);
                    if (name != null && !name.isEmpty() && !RESERVED_JS_WORDS.contains(name)) {
                        names.add(name);
                    }
                }
            }
        }
        return names;
    }

    public static boolean isNodeModulesJsPath(@Nullable String path) {
        if (path == null) return false;
        String lower = path.replace('\\', '/').toLowerCase(Locale.ROOT);
        return (lower.contains("/node_modules/") || lower.startsWith("node_modules/"))
                && (lower.endsWith(".js") || lower.endsWith(".cjs"));
    }
}
