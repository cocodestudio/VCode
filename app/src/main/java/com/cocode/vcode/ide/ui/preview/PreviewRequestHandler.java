package com.cocode.vcode.ide.ui.preview;

import android.net.Uri;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.lsp.UriNormalizer;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem;
import com.cocode.vcode.ide.core.vfs.VirtualFile;
import com.cocode.vcode.ide.platform.AndroidUriBridge;
import com.cocode.vcode.ide.utils.LocalWebServer;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Service Provider Interface (SPI) for intercepting and handling WebView URL requests
 * during live preview. Resolves workspace files through {@link DefaultVirtualFileSystem}
 * and {@link DocumentStore}, rewrites/maps bare ES module imports, injects preview scripts
 * into HTML documents, and enforces cache-busting headers on every response.
 */
public interface PreviewRequestHandler {

    String MODULE_PREFIX = "/__modules__/";

    /**
     * Checks if this handler can process the given WebView request.
     */
    boolean canHandle(@NonNull WebResourceRequest request, @Nullable File projectRoot);

    /**
     * Processes the request and returns a synthesized or proxied {@link WebResourceResponse}.
     */
    @Nullable
    WebResourceResponse handleRequest(@NonNull WebResourceRequest request, @Nullable File projectRoot);

    // --- Static SPI Registry ---

    List<PreviewRequestHandler> HANDLERS = new CopyOnWriteArrayList<>();

    static void registerHandler(@NonNull PreviewRequestHandler handler) {
        if (!HANDLERS.contains(handler)) {
            HANDLERS.add(handler);
        }
    }

    static void unregisterHandler(@NonNull PreviewRequestHandler handler) {
        HANDLERS.remove(handler);
    }

    @NonNull
    static List<PreviewRequestHandler> getHandlers() {
        return HANDLERS;
    }

    /**
     * Attaches strict no-cache headers so Chromium WebView never serves stale edited preview assets.
     */
    @Nullable
    static WebResourceResponse withCacheBustingHeaders(@Nullable WebResourceResponse response) {
        if (response == null) {
            return null;
        }
        Map<String, String> existing = response.getResponseHeaders();
        Map<String, String> headers = existing != null ? new HashMap<>(existing) : new HashMap<>();
        headers.put(LocalWebServer.HEADER_CACHE_CONTROL, LocalWebServer.CACHE_CONTROL_NO_CACHE);
        headers.put(LocalWebServer.HEADER_PRAGMA, LocalWebServer.PRAGMA_NO_CACHE);
        response.setResponseHeaders(headers);
        return response;
    }

    /**
     * Dispatches the request through all registered handlers.
     */
    @Nullable
    static WebResourceResponse dispatch(@NonNull WebResourceRequest request, @Nullable File projectRoot) {
        for (PreviewRequestHandler handler : HANDLERS) {
            try {
                if (handler.canHandle(request, projectRoot)) {
                    WebResourceResponse response = handler.handleRequest(request, projectRoot);
                    if (response != null) {
                        return withCacheBustingHeaders(response);
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    /**
     * Default built-in handler that serves project files via {@link DefaultVirtualFileSystem}
     * and {@link DocumentStore}, injects import maps and console interception into HTML,
     * and resolves bare ES module imports and local {@code node_modules} packages.
     */
    class NodeModulesRequestHandler implements PreviewRequestHandler {

        private static final Pattern BARE_IMPORT_PATTERN = Pattern.compile(
                "(?m)(import\\s+(?:[\\w*\\s{},$]+from\\s+)?['\"])((?![./]|https?://|data:|blob:|/__modules__/)[^'\"]+)(['\"])");

        @Override
        public boolean canHandle(@NonNull WebResourceRequest request, @Nullable File projectRoot) {
            Uri uri = request.getUrl();
            if (uri == null) return false;

            // Leave byte-range streaming media requests to WebView's native range handler.
            Map<String, String> reqHeaders = request.getRequestHeaders();
            if (reqHeaders != null) {
                for (String key : reqHeaders.keySet()) {
                    if ("Range".equalsIgnoreCase(key)) {
                        return false;
                    }
                }
            }

            String scheme = uri.getScheme();
            String path = uri.getPath();

            if ("file".equalsIgnoreCase(scheme) && path != null
                    && (path.startsWith("/android_asset/") || path.startsWith("/android_res/"))) {
                return false;
            }

            // Handle synthetic module requests and node_modules package requests across schemes.
            if (path != null && (path.contains(MODULE_PREFIX) || path.contains("/node_modules/"))) {
                return true;
            }

            // Handle SAF content:// URIs so live unsaved snapshots and SAF assets preview directly.
            if ("content".equalsIgnoreCase(scheme)) {
                return true;
            }

            // Handle local file:// workspace/open files via VFS and DocumentStore.
            if ("file".equalsIgnoreCase(scheme) && path != null) {
                String canonicalKey = UriNormalizer.normalize(path);
                if (canonicalKey != null && DocumentStore.getInstance().isDocumentOpen(canonicalKey)) {
                    return true;
                }
                return isPreviewSupportedExtension(path);
            }

            return false;
        }

        @Nullable
        @Override
        public WebResourceResponse handleRequest(@NonNull WebResourceRequest request, @Nullable File projectRoot) {
            Uri uri = request.getUrl();
            if (uri == null) return null;

            String scheme = uri.getScheme();
            String path = uri.getPath();

            // 1. Resolve synthetic module requests: /__modules__/<package_name>
            if (path != null && path.contains(MODULE_PREFIX)) {
                int idx = path.indexOf(MODULE_PREFIX) + MODULE_PREFIX.length();
                String moduleName = path.substring(idx);
                return withCacheBustingHeaders(resolveModulePackage(moduleName, projectRoot));
            }

            // 2. Direct node_modules file requests (resolved via VFS/DocumentStore with traversal guard)
            if (path != null && path.contains("/node_modules/") && projectRoot != null) {
                int idx = path.indexOf("/node_modules/") + "/node_modules/".length();
                String subPath = path.substring(idx);
                WebResourceResponse nodeModResp = serveNodeModuleSubpath(subPath, projectRoot);
                if (nodeModResp != null) {
                    return withCacheBustingHeaders(nodeModResp);
                }
            }

            // 3. Resolve SAF content:// and file:// requests via DocumentStore & DefaultVirtualFileSystem
            if ("content".equalsIgnoreCase(scheme) || "file".equalsIgnoreCase(scheme)) {
                return withCacheBustingHeaders(serveUriViaVfsAndStore(uri, projectRoot));
            }

            return null;
        }

        /**
         * Rewrites bare imports:
         * {@code import axios from 'axios';} -> {@code import axios from '/__modules__/axios';}
         */
        public String rewriteBareImports(String code) {
            return rewriteBareImports(code, null);
        }

        /**
         * Rewrites bare ES module imports, pointing installed packages to their resolved
         * {@code /node_modules/...} entries when {@code projectRoot} is available and falling back
         * to {@code /__modules__/<specifier>} otherwise.
         */
        @NonNull
        public String rewriteBareImports(@Nullable String code, @Nullable File projectRoot) {
            if (code == null || code.isEmpty()) return "";
            Map<String, String> importMap = projectRoot != null
                    ? LocalWebServer.scanNodeModulesImportMap(projectRoot)
                    : java.util.Collections.emptyMap();

            Matcher matcher = BARE_IMPORT_PATTERN.matcher(code);
            StringBuffer sb = new StringBuffer();
            while (matcher.find()) {
                String prefix = matcher.group(1);
                String moduleName = matcher.group(2);
                String suffix = matcher.group(3);
                String replacementTarget = resolveBareRewriteTarget(moduleName, projectRoot, importMap);
                matcher.appendReplacement(sb, Matcher.quoteReplacement(prefix + replacementTarget + suffix));
            }
            matcher.appendTail(sb);
            return sb.toString();
        }

        @NonNull
        private String resolveBareRewriteTarget(@NonNull String moduleName,
                                                @Nullable File projectRoot,
                                                @NonNull Map<String, String> importMap) {
            if (importMap.containsKey(moduleName)) {
                return importMap.get(moduleName);
            }
            // Check trailing-slash prefix mappings (e.g. "lodash/": "/node_modules/lodash/")
            // Longer prefix matches take precedence per WHATWG Import Maps spec
            String bestPrefix = null;
            String bestTarget = null;
            for (Map.Entry<String, String> entry : importMap.entrySet()) {
                String prefix = entry.getKey();
                if (prefix.endsWith("/") && moduleName.startsWith(prefix)) {
                    if (bestPrefix == null || prefix.length() > bestPrefix.length()) {
                        bestPrefix = prefix;
                        bestTarget = entry.getValue();
                    }
                }
            }
            if (bestPrefix != null && bestTarget != null) {
                return bestTarget + moduleName.substring(bestPrefix.length());
            }

            if (projectRoot != null) {
                File nodeModules = new File(projectRoot, "node_modules");
                File resolved = resolveModuleSubpathFile(nodeModules, moduleName);
                if (resolved != null) {
                    String rel = getRelativeSubpath(nodeModules, resolved);
                    if (rel != null) {
                        return "/node_modules/" + rel;
                    }
                }
            }
            return MODULE_PREFIX + moduleName;
        }

        /**
         * Resolves a package name from local {@code <projectRoot>/node_modules} via
         * {@link DefaultVirtualFileSystem} and {@link DocumentStore}, or creates a synthetic fallback.
         */
        @NonNull
        public WebResourceResponse resolveModulePackage(String moduleSpecifier, @Nullable File projectRoot) {
            if (projectRoot != null && moduleSpecifier != null) {
                String cleaned = moduleSpecifier.replace('\\', '/');
                while (cleaned.startsWith("/")) {
                    cleaned = cleaned.substring(1);
                }
                if (!cleaned.isEmpty()) {
                    File nodeModules = new File(projectRoot, "node_modules");
                    File pkgDir = new File(nodeModules, cleaned);

                    if (isWithinDirectory(nodeModules, pkgDir) && pkgDir.isDirectory()) {
                        String entryRelPath = LocalWebServer.resolvePackageEntryRelativePath(pkgDir);
                        if (entryRelPath != null) {
                            File entryFile = new File(pkgDir, entryRelPath);
                            if (isWithinDirectory(pkgDir, entryFile)) {
                                byte[] bytes = readVfsOrStoreBytes(entryFile);
                                if (bytes != null) {
                                    return withCacheBustingHeaders(
                                            serveScriptBytes(bytes, entryFile, entryFile.getName(), projectRoot));
                                }
                            }
                        }
                    }

                    // Check direct subpath file (e.g. "axios/dist/axios.js" or extensionless subpath)
                    File directFile = resolveModuleSubpathFile(nodeModules, cleaned);
                    if (directFile != null) {
                        byte[] bytes = readVfsOrStoreBytes(directFile);
                        if (bytes != null) {
                            String mime = LocalWebServer.getMimeType(directFile.getName());
                            if ("application/javascript".equals(mime)) {
                                return withCacheBustingHeaders(
                                        serveScriptBytes(bytes, directFile, directFile.getName(), projectRoot));
                            }
                            return withCacheBustingHeaders(buildResponse(
                                    mime,
                                    LocalWebServer.isUtf8TextMime(mime) ? "UTF-8" : null,
                                    bytes));
                        }
                    }
                }
            }

            // Synthetic ES module fallback stub so the browser does not crash on missing modules.
            String safeCommentName = moduleSpecifier != null ? moduleSpecifier.replace("*/", "* /") : "";
            String syntheticCode = "/* Synthetic module for: " + safeCommentName + " */\n"
                    + "const syntheticModule = new Proxy({}, { get: (target, prop) => () => {} });\n"
                    + "export default syntheticModule;\n";
            return withCacheBustingHeaders(buildResponse(
                    "application/javascript",
                    "UTF-8",
                    syntheticCode.getBytes(StandardCharsets.UTF_8)));
        }

        @Nullable
        private WebResourceResponse serveNodeModuleSubpath(@NonNull String subPath, @NonNull File projectRoot) {
            File nodeModules = new File(projectRoot, "node_modules");
            File target = resolveModuleSubpathFile(nodeModules, subPath);
            if (target == null) {
                return null;
            }
            byte[] bytes = readVfsOrStoreBytes(target);
            if (bytes == null) {
                return null;
            }
            String mimeType = LocalWebServer.getMimeType(target.getName());
            if ("application/javascript".equals(mimeType)) {
                return serveScriptBytes(bytes, target, target.getName(), projectRoot);
            }
            return buildResponse(
                    mimeType,
                    LocalWebServer.isUtf8TextMime(mimeType) ? "UTF-8" : null,
                    bytes);
        }

        @Nullable
        private WebResourceResponse serveUriViaVfsAndStore(@NonNull Uri uri, @Nullable File projectRoot) {
            DocumentStore docStore = DocumentStore.getInstance();
            DefaultVirtualFileSystem vfs = DefaultVirtualFileSystem.getInstance();

            boolean isContentScheme = "content".equalsIgnoreCase(uri.getScheme());
            TextSnapshot snapshot = null;
            VirtualFile vf;

            if (isContentScheme) {
                String rawUri = uri.toString();
                snapshot = docStore.getSnapshot(rawUri);
                Uri lookupUri = uri;
                if (snapshot == null && (uri.getQuery() != null || uri.getFragment() != null)) {
                    String baseUri = uri.buildUpon().clearQuery().fragment(null).build().toString();
                    snapshot = docStore.getSnapshot(baseUri);
                    if (snapshot != null) {
                        lookupUri = Uri.parse(baseUri);
                    }
                }
                vf = vfs.findFileByUri(AndroidUriBridge.toVfsUri(lookupUri));
            } else {
                String localPath = uri.getPath();
                String normalizedKey = localPath != null
                        ? UriNormalizer.normalize(localPath)
                        : UriNormalizer.normalize(uri.toString());
                snapshot = normalizedKey != null ? docStore.getSnapshot(normalizedKey) : null;
                vf = normalizedKey != null ? vfs.findFile(normalizedKey) : null;
            }

            byte[] rawBytes;
            if (snapshot != null) {
                rawBytes = snapshot.getText().toString().getBytes(StandardCharsets.UTF_8);
            } else if (vf != null && !vf.isDirectory() && vfs.exists(vf)) {
                rawBytes = vfs.readBytes(vf);
            } else {
                return null;
            }

            String fileName = vf != null ? vf.getName() : null;
            String pathHint = uri.getPath() != null ? uri.getPath() : uri.toString();
            String languageId = snapshot != null ? snapshot.getLanguageId() : null;

            String mimeType = isContentScheme
                    ? LocalWebServer.resolveContentMimeType(fileName, uri.toString(), languageId)
                    : LocalWebServer.resolveSnapshotMimeType(fileName, pathHint, languageId);

            if (LocalWebServer.isHtmlDocument(fileName, pathHint, languageId)
                    || "text/html".equalsIgnoreCase(mimeType)) {
                String html = new String(rawBytes, StandardCharsets.UTF_8);
                String injected = LocalWebServer.injectPreviewScripts(html, projectRoot);
                return buildResponse("text/html", "UTF-8", injected.getBytes(StandardCharsets.UTF_8));
            }

            if (isScriptDocument(fileName, pathHint, languageId, mimeType)) {
                File targetFile = vf != null && vf.toJavaFile() != null ? vf.toJavaFile()
                        : (projectRoot != null ? new File(projectRoot, pathHint) : null);
                return serveScriptBytes(rawBytes, targetFile, fileName != null ? fileName : pathHint, projectRoot);
            }

            return buildResponse(
                    mimeType,
                    LocalWebServer.isUtf8TextMime(mimeType) ? "UTF-8" : null,
                    rawBytes);
        }

        @NonNull
        public WebResourceResponse serveScriptBytes(@NonNull byte[] rawBytes,
                                                    @Nullable File file,
                                                    @Nullable String pathHint,
                                                    @Nullable File projectRoot) {
            String code = new String(rawBytes, StandardCharsets.UTF_8);
            boolean inNodeModules = (file != null && LocalWebServer.isNodeModulesJsPath(file.getAbsolutePath()))
                    || LocalWebServer.isNodeModulesJsPath(pathHint);

            if (inNodeModules && LocalWebServer.isCommonJsModule(code, file, projectRoot)) {
                code = LocalWebServer.wrapCommonJsToEsm(code);
            }

            String rewritten = projectRoot != null
                    ? rewriteBareImports(code, projectRoot)
                    : rewriteBareImports(code);
            return buildResponse(
                    "application/javascript",
                    "UTF-8",
                    rewritten.getBytes(StandardCharsets.UTF_8));
        }

        @NonNull
        public WebResourceResponse serveScriptBytes(@NonNull byte[] rawBytes,
                                                    @Nullable String fileName,
                                                    @Nullable File projectRoot) {
            File f = projectRoot != null && fileName != null ? new File(projectRoot, fileName) : null;
            return serveScriptBytes(rawBytes, f, fileName, projectRoot);
        }

        @NonNull
        private static WebResourceResponse buildResponse(@NonNull String mimeType,
                                                           @Nullable String encoding,
                                                           @NonNull byte[] bytes) {
            InputStream is = new ByteArrayInputStream(bytes);
            return withCacheBustingHeaders(new WebResourceResponse(mimeType, encoding, is));
        }

        @Nullable
        private static byte[] readVfsOrStoreBytes(@NonNull File file) {
            String key = UriNormalizer.normalize(file.getAbsolutePath());
            if (key == null) {
                return null;
            }
            TextSnapshot snap = DocumentStore.getInstance().getSnapshot(key);
            if (snap != null) {
                return snap.getText().toString().getBytes(StandardCharsets.UTF_8);
            }
            DefaultVirtualFileSystem vfs = DefaultVirtualFileSystem.getInstance();
            VirtualFile vf = vfs.findFile(key);
            if (vf != null && !vf.isDirectory() && vfs.exists(vf)) {
                return vfs.readBytes(vf);
            }
            return null;
        }

        @Nullable
        private static File resolveModuleSubpathFile(@NonNull File nodeModulesRoot, @NonNull String subPath) {
            String cleaned = subPath.replace('\\', '/');
            while (cleaned.startsWith("/")) {
                cleaned = cleaned.substring(1);
            }
            if (cleaned.isEmpty()) {
                return null;
            }

            String[] probes = new String[]{
                    cleaned,
                    cleaned + ".mjs",
                    cleaned + ".js",
                    cleaned + "/index.mjs",
                    cleaned + "/index.js"
            };
            for (String probe : probes) {
                File candidate = new File(nodeModulesRoot, probe);
                if (!isWithinDirectory(nodeModulesRoot, candidate)) {
                    return null;
                }
                if (isFileOrOpenInStore(candidate)) {
                    return candidate;
                }
            }
            return null;
        }

        private static boolean isFileOrOpenInStore(@NonNull File file) {
            String key = UriNormalizer.normalize(file.getAbsolutePath());
            if (key != null && DocumentStore.getInstance().isDocumentOpen(key)) {
                return true;
            }
            return file.isFile();
        }

        private static boolean isWithinDirectory(@NonNull File root, @NonNull File target) {
            try {
                String rootCanonical = root.getCanonicalPath();
                String targetCanonical = target.getCanonicalPath();
                String prefix = rootCanonical.endsWith(File.separator)
                        ? rootCanonical
                        : (rootCanonical + File.separator);
                return targetCanonical.equals(rootCanonical) || targetCanonical.startsWith(prefix);
            } catch (Exception e) {
                return false;
            }
        }

        @Nullable
        private static String getRelativeSubpath(@NonNull File root, @NonNull File target) {
            try {
                String rootCanonical = root.getCanonicalPath();
                String targetCanonical = target.getCanonicalPath();
                String prefix = rootCanonical.endsWith(File.separator)
                        ? rootCanonical
                        : (rootCanonical + File.separator);
                if (targetCanonical.startsWith(prefix)) {
                    return targetCanonical.substring(prefix.length()).replace('\\', '/');
                }
            } catch (Exception ignored) {
            }
            return null;
        }

        private static boolean isScriptDocument(@Nullable String fileName,
                                                @Nullable String pathHint,
                                                @Nullable String languageId,
                                                @Nullable String mimeType) {
            if ("javascript".equalsIgnoreCase(languageId) || "typescript".equalsIgnoreCase(languageId)) {
                return true;
            }
            if ("application/javascript".equalsIgnoreCase(mimeType)
                    || "text/javascript".equalsIgnoreCase(mimeType)) {
                return true;
            }
            return hasScriptExtension(fileName) || hasScriptExtension(pathHint);
        }

        private static boolean hasScriptExtension(@Nullable String nameOrPath) {
            if (nameOrPath == null) return false;
            String lower = nameOrPath.toLowerCase(Locale.ROOT);
            return lower.endsWith(".js")
                    || lower.endsWith(".mjs")
                    || lower.endsWith(".cjs")
                    || lower.endsWith(".ts");
        }

        private static boolean isPreviewSupportedExtension(@NonNull String path) {
            String lower = path.toLowerCase(Locale.ROOT);
            return lower.endsWith(".html")
                    || lower.endsWith(".htm")
                    || lower.endsWith(".js")
                    || lower.endsWith(".mjs")
                    || lower.endsWith(".cjs")
                    || lower.endsWith(".ts")
                    || lower.endsWith(".css")
                    || lower.endsWith(".json")
                    || lower.endsWith(".svg")
                    || lower.endsWith(".png")
                    || lower.endsWith(".jpg")
                    || lower.endsWith(".jpeg")
                    || lower.endsWith(".gif")
                    || lower.endsWith(".webp")
                    || lower.endsWith(".wasm")
                    || lower.endsWith(".map");
        }
    }
}

