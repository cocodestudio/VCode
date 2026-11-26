package com.cocode.vcode.ide.ui.preview;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.console.VCodeConsoleBridge;
import com.cocode.vcode.ide.core.lsp.resolution.PackageManifestCache;
import com.cocode.vcode.ide.core.preview.PreviewServer;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem;
import com.cocode.vcode.ide.utils.LocalWebServer;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.mockito.Mockito;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class PreviewRequestHandlerTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private DefaultVirtualFileSystem vfs;
    private DocumentStore docStore;

    @Before
    public void setUp() {
        vfs = DefaultVirtualFileSystem.getInstance();
        vfs.clearCache();
        vfs.setSafContentPort(new com.cocode.vcode.ide.platform.AndroidSafContentPort(RuntimeEnvironment.getApplication()));
        docStore = DocumentStore.getInstance();
        docStore.clear();
        LocalWebServer.clearImportMapCache();
        PackageManifestCache.getInstance().clear();
        PreviewSafProvider.backingFile = null;
        PreviewSafProvider.displayName = "saf_preview.html";
    }

    @After
    public void tearDown() {
        if (docStore != null) {
            docStore.clear();
        }
        if (vfs != null) {
            vfs.clearCache();
            vfs.setSafContentPort(null);
        }
        LocalWebServer.clearImportMapCache();
        PackageManifestCache.getInstance().clear();
        PreviewSafProvider.backingFile = null;
    }

    @Test
    public void testBareImportRewriting() {
        PreviewRequestHandler.NodeModulesRequestHandler handler =
                new PreviewRequestHandler.NodeModulesRequestHandler();

        String originalCode = "import axios from 'axios';\n"
                + "import { useState, useEffect } from \"react\";\n"
                + "import Header from './Header.js';\n"
                + "import utils from '../utils/math.js';\n"
                + "import cdn from 'https://cdn.jsdelivr.net/npm/vue@3';\n";

        String rewritten = handler.rewriteBareImports(originalCode);

        assertTrue(rewritten.contains("import axios from '/__modules__/axios';"));
        assertTrue(rewritten.contains("import { useState, useEffect } from \"/__modules__/react\";"));
        assertTrue(rewritten.contains("import Header from './Header.js';"));
        assertTrue(rewritten.contains("import utils from '../utils/math.js';"));
        assertTrue(rewritten.contains("import cdn from 'https://cdn.jsdelivr.net/npm/vue@3';"));
    }

    @Test
    public void testModuleResolutionFromNodeModules() throws Exception {
        File projectRoot = tempFolder.newFolder("web_project");
        File pkgDir = new File(projectRoot, "node_modules/my-lib");
        pkgDir.mkdirs();

        File pkgJson = new File(pkgDir, "package.json");
        try (FileWriter writer = new FileWriter(pkgJson)) {
            writer.write("{\"name\":\"my-lib\",\"module\":\"dist/index.mjs\"}");
        }

        File distDir = new File(pkgDir, "dist");
        distDir.mkdirs();
        File entryFile = new File(distDir, "index.mjs");
        try (FileWriter writer = new FileWriter(entryFile)) {
            writer.write("export const hello = () => 'world';");
        }

        PreviewRequestHandler.NodeModulesRequestHandler handler =
                new PreviewRequestHandler.NodeModulesRequestHandler();

        WebResourceResponse response = handler.resolveModulePackage("my-lib", projectRoot);
        assertNotNull(response);
        assertEquals("application/javascript", response.getMimeType());
        assertHasCacheBustingHeaders(response);

        BufferedReader reader = new BufferedReader(new InputStreamReader(response.getData(), StandardCharsets.UTF_8));
        String content = reader.readLine();
        assertEquals("export const hello = () => 'world';", content);
    }

    @Test
    public void testSyntheticModuleFallbackWhenMissing() throws Exception {
        PreviewRequestHandler.NodeModulesRequestHandler handler =
                new PreviewRequestHandler.NodeModulesRequestHandler();

        WebResourceResponse response = handler.resolveModulePackage("non-existent-pkg", null);
        assertNotNull(response);
        assertEquals("application/javascript", response.getMimeType());
        assertHasCacheBustingHeaders(response);

        String body = readResponseUtf8(response);
        assertTrue(body.contains("Synthetic module for: non-existent-pkg"));
        assertTrue(body.contains("export default syntheticModule;"));
    }

    @Test
    public void testPreviewServerDevUrlManagement() throws Exception {
        File projectRoot = tempFolder.newFolder("vite_project");
        PreviewServer server = PreviewServer.getInstance();
        server.clear();

        assertFalse(server.isDevServerActive(projectRoot));
        assertNull(server.getDevServerUrl(projectRoot));

        server.setDevServerUrl(projectRoot, "http://localhost:5173");
        assertTrue(server.isDevServerActive(projectRoot));
        assertEquals("http://localhost:5173", server.getDevServerUrl(projectRoot));

        server.setDevServerUrl(projectRoot, null);
        assertFalse(server.isDevServerActive(projectRoot));
    }

    @Test
    public void testLiveDocumentStoreSnapshotOverridesDiskForHtmlAndJs() throws Exception {
        File projectRoot = tempFolder.newFolder("live_edit_project");
        File htmlFile = new File(projectRoot, "index.html");
        try (FileWriter w = new FileWriter(htmlFile)) {
            w.write("<html><head><title>Disk</title></head><body><h1>From Disk</h1></body></html>");
        }

        File pkgDir = new File(projectRoot, "node_modules/lodash");
        pkgDir.mkdirs();
        try (FileWriter w = new FileWriter(new File(pkgDir, "package.json"))) {
            w.write("{\"name\":\"lodash\",\"module\":\"lodash.es.js\",\"main\":\"lodash.js\"}");
        }
        try (FileWriter w = new FileWriter(new File(pkgDir, "lodash.es.js"))) {
            w.write("export function noop() {}");
        }

        String unsavedHtml = "<html><head><title>Unsaved</title></head><body><h1>Unsaved Buffer</h1></body></html>";
        docStore.openDocument(htmlFile.getAbsolutePath(), "html", 2, unsavedHtml);

        PreviewRequestHandler.NodeModulesRequestHandler handler =
                new PreviewRequestHandler.NodeModulesRequestHandler();

        WebResourceRequest req = mockRequest(Uri.fromFile(htmlFile));
        assertTrue(handler.canHandle(req, projectRoot));

        WebResourceResponse resp = handler.handleRequest(req, projectRoot);
        assertNotNull(resp);
        assertEquals("text/html", resp.getMimeType());
        assertHasCacheBustingHeaders(resp);

        String body = readResponseUtf8(resp);
        assertTrue("Expected live unsaved buffer content", body.contains("<h1>Unsaved Buffer</h1>"));
        assertFalse("Must not serve stale disk HTML when DocumentStore has edits", body.contains("From Disk"));
        assertTrue(body.contains("<script type=\"importmap\">"));
        assertTrue(body.contains("\"lodash\": \"/node_modules/lodash/lodash.es.js\""));
        assertTrue(body.contains(VCodeConsoleBridge.INJECTION_SCRIPT));

        // Verify injection happens immediately after <head> and before <title>
        int headEnd = body.indexOf("<head>") + "<head>".length();
        int importMapPos = body.indexOf("<script type=\"importmap\">");
        int bridgePos = body.indexOf(VCodeConsoleBridge.INJECTION_SCRIPT);
        int titlePos = body.indexOf("<title>Unsaved</title>");
        assertTrue(importMapPos >= headEnd && importMapPos < bridgePos);
        assertTrue(bridgePos < titlePos);
    }

    @Test
    public void testHtmlInjectionWithoutHeadPlacesScriptsAtTopIgnoringHeaderDecoy() throws Exception {
        File projectRoot = tempFolder.newFolder("no_head_project");
        File htmlFile = new File(projectRoot, "fragment.html");
        try (FileWriter w = new FileWriter(htmlFile)) {
            w.write("<header>Banner</header><script>console.log('first');</script>");
        }

        PreviewRequestHandler.NodeModulesRequestHandler handler =
                new PreviewRequestHandler.NodeModulesRequestHandler();

        WebResourceResponse resp = handler.handleRequest(mockRequest(Uri.fromFile(htmlFile)), projectRoot);
        assertNotNull(resp);
        assertHasCacheBustingHeaders(resp);

        String body = readResponseUtf8(resp);
        int bridgePos = body.indexOf(VCodeConsoleBridge.INJECTION_SCRIPT);
        int headerPos = body.indexOf("<header>Banner</header>");
        int userScriptPos = body.indexOf("console.log('first')");
        assertTrue("Bridge must inject at top when <head> is absent", bridgePos >= 0 && bridgePos < headerPos);
        assertTrue("Bridge must run before first line of user script", bridgePos < userScriptPos);
    }

    @Test
    public void testSafContentUriServesPersistedAndLiveUnsavedEdits() throws Exception {
        Robolectric.buildContentProvider(PreviewSafProvider.class).create("com.cocode.vcode.test.saf");

        File backing = tempFolder.newFile("saf_doc.html");
        try (FileOutputStream fos = new FileOutputStream(backing)) {
            fos.write("<html><head></head><body><p>SAF Disk</p></body></html>".getBytes(StandardCharsets.UTF_8));
        }
        PreviewSafProvider.backingFile = backing;
        PreviewSafProvider.displayName = "saf_doc.html";

        Uri safUri = Uri.parse("content://com.cocode.vcode.test.saf/document/primary%3Asaf_doc.html");
        PreviewRequestHandler.NodeModulesRequestHandler handler =
                new PreviewRequestHandler.NodeModulesRequestHandler();

        WebResourceRequest req = mockRequest(safUri);
        assertTrue(handler.canHandle(req, null));

        WebResourceResponse diskResp = handler.handleRequest(req, null);
        assertNotNull(diskResp);
        assertEquals("text/html", diskResp.getMimeType());
        assertHasCacheBustingHeaders(diskResp);
        String diskBody = readResponseUtf8(diskResp);
        assertTrue(diskBody.contains("<p>SAF Disk</p>"));
        assertTrue(diskBody.contains(VCodeConsoleBridge.INJECTION_SCRIPT));

        // Now open unsaved edit in DocumentStore for the SAF URI
        docStore.openDocument(safUri.toString(), "html", 3, "<html><head></head><body><p>SAF Live Edit</p></body></html>");
        WebResourceResponse liveResp = handler.handleRequest(req, null);
        assertNotNull(liveResp);
        assertHasCacheBustingHeaders(liveResp);
        String liveBody = readResponseUtf8(liveResp);
        assertTrue(liveBody.contains("<p>SAF Live Edit</p>"));
        assertFalse(liveBody.contains("SAF Disk"));
    }

    @Test
    public void testDirectJsRequestRewritesInstalledPackagesToNodeModules() throws Exception {
        File projectRoot = tempFolder.newFolder("module_rewrite_project");
        File pkgDir = new File(projectRoot, "node_modules/nanoid");
        pkgDir.mkdirs();
        try (FileWriter w = new FileWriter(new File(pkgDir, "package.json"))) {
            w.write("{\"name\":\"nanoid\",\"module\":\"index.browser.js\"}");
        }
        try (FileWriter w = new FileWriter(new File(pkgDir, "index.browser.js"))) {
            w.write("export const nanoid = () => 'id';");
        }

        File appJs = new File(projectRoot, "app.js");
        try (FileWriter w = new FileWriter(appJs)) {
            w.write("import { nanoid } from 'nanoid';\nimport missing from 'missing-pkg';\n");
        }

        PreviewRequestHandler.NodeModulesRequestHandler handler =
                new PreviewRequestHandler.NodeModulesRequestHandler();

        WebResourceResponse resp = handler.handleRequest(mockRequest(Uri.fromFile(appJs)), projectRoot);
        assertNotNull(resp);
        assertEquals("application/javascript", resp.getMimeType());
        assertHasCacheBustingHeaders(resp);

        String code = readResponseUtf8(resp);
        assertTrue(code.contains("'/node_modules/nanoid/index.browser.js'"));
        assertTrue(code.contains("'/__modules__/missing-pkg'"));
    }

    @Test
    public void testAndroidAssetsNotInterceptedAndDispatchAddsHeadersToCustomHandlers() throws Exception {
        PreviewRequestHandler.NodeModulesRequestHandler handler =
                new PreviewRequestHandler.NodeModulesRequestHandler();
        assertFalse(handler.canHandle(mockRequest(Uri.parse("file:///android_asset/sample_error.html")), null));
        assertFalse(handler.canHandle(mockRequest(Uri.parse("file:///android_res/raw/data.json")), null));

        PreviewRequestHandler custom = new PreviewRequestHandler() {
            @Override
            public boolean canHandle(@NonNull WebResourceRequest request, @Nullable File projectRoot) {
                return "https://custom.local/test.json".equals(request.getUrl().toString());
            }

            @Override
            public WebResourceResponse handleRequest(@NonNull WebResourceRequest request, @Nullable File projectRoot) {
                JSONObject json = new JSONObject();
                try {
                    json.put("ok", true);
                } catch (Exception ignored) {
                }
                return new WebResourceResponse(
                        "application/json",
                        "UTF-8",
                        new java.io.ByteArrayInputStream(json.toString().getBytes(StandardCharsets.UTF_8)));
            }
        };

        PreviewRequestHandler.registerHandler(custom);
        try {
            WebResourceResponse dispatched = PreviewRequestHandler.dispatch(
                    mockRequest(Uri.parse("https://custom.local/test.json")), null);
            assertNotNull(dispatched);
            assertHasCacheBustingHeaders(dispatched);
        } finally {
            PreviewRequestHandler.unregisterHandler(custom);
        }
    }

    @Test
    public void testSubpathBareImportRewritingWithTrailingSlashMapping() throws Exception {
        File projectRoot = tempFolder.newFolder("subpath_rewrite_project");
        File pkgDir = new File(projectRoot, "node_modules/lodash");
        pkgDir.mkdirs();
        try (FileWriter w = new FileWriter(new File(pkgDir, "package.json"))) {
            w.write("{\"name\":\"lodash\",\"module\":\"lodash.es.js\",\"main\":\"lodash.js\",\"exports\":{\".\":\"./lodash.es.js\",\"./*\":\"./*\"}}");
        }
        try (FileWriter w = new FileWriter(new File(pkgDir, "lodash.es.js"))) {
            w.write("export default {};");
        }
        try (FileWriter w = new FileWriter(new File(pkgDir, "debounce.js"))) {
            w.write("export function debounce() {}");
        }

        PreviewRequestHandler.NodeModulesRequestHandler handler =
                new PreviewRequestHandler.NodeModulesRequestHandler();

        String code = "import debounce from 'lodash/debounce.js';\nimport root from 'lodash';\n";
        String rewritten = handler.rewriteBareImports(code, projectRoot);

        assertTrue(rewritten.contains("import debounce from '/node_modules/lodash/debounce.js';"));
        assertTrue(rewritten.contains("import root from '/node_modules/lodash/lodash.es.js';"));
    }

    @Test
    public void testCommonJsModuleWrappingInPreviewRequestHandler() throws Exception {
        File projectRoot = tempFolder.newFolder("cjs_preview_project");
        File pkgDir = new File(projectRoot, "node_modules/math-cjs");
        pkgDir.mkdirs();
        try (FileWriter w = new FileWriter(new File(pkgDir, "package.json"))) {
            w.write("{\"name\":\"math-cjs\",\"main\":\"index.js\"}");
        }
        String cjsSource = "function add(a, b) { return a + b; }\n"
                + "exports.add = add;\n"
                + "exports.PI = 3.14;\n"
                + "module.exports.multiply = function(a, b) { return a * b; };\n";
        File indexJs = new File(pkgDir, "index.js");
        try (FileWriter w = new FileWriter(indexJs)) {
            w.write(cjsSource);
        }

        PreviewRequestHandler.NodeModulesRequestHandler handler =
                new PreviewRequestHandler.NodeModulesRequestHandler();

        // 1. Resolve via resolveModulePackage
        WebResourceResponse resp = handler.resolveModulePackage("math-cjs", projectRoot);
        assertNotNull(resp);
        assertEquals("application/javascript", resp.getMimeType());
        assertHasCacheBustingHeaders(resp);

        String body = readResponseUtf8(resp);
        assertTrue(body.contains("const __vcode_module = { exports: {} };"));
        assertTrue(body.contains("const __vcode_exports = __vcode_module.exports;"));
        assertTrue(body.contains("function __vcode_require(id) { return undefined; }"));
        assertTrue(body.contains("(function(module, exports, require, process) {"));
        assertTrue(body.contains("exports.add = add;"));
        assertTrue(body.contains("})(__vcode_module, __vcode_exports, __vcode_require, { env: { NODE_ENV: 'development' } });"));
        assertTrue(body.contains("export default __vcode_module.exports;"));
        assertTrue(body.contains("export const add = (__vcode_module.exports != null ? __vcode_module.exports.add : undefined);"));
        assertTrue(body.contains("export const PI = (__vcode_module.exports != null ? __vcode_module.exports.PI : undefined);"));
        assertTrue(body.contains("export const multiply = (__vcode_module.exports != null ? __vcode_module.exports.multiply : undefined);"));

        // 2. Direct request via file:// URL
        WebResourceResponse directResp = handler.handleRequest(mockRequest(Uri.fromFile(indexJs)), projectRoot);
        assertNotNull(directResp);
        assertEquals("application/javascript", directResp.getMimeType());
        String directBody = readResponseUtf8(directResp);
        assertTrue(directBody.contains("export const add = (__vcode_module.exports != null ? __vcode_module.exports.add : undefined);"));
    }

    @Test
    public void testLongestPrefixMappingSubpathRewrite() throws Exception {
        File projectRoot = tempFolder.newFolder("longest_prefix_project");
        File pkgDir = new File(projectRoot, "node_modules/multi-prefix");
        pkgDir.mkdirs();
        try (FileWriter w = new FileWriter(new File(pkgDir, "package.json"))) {
            w.write("{\"name\":\"multi-prefix\",\"main\":\"index.js\",\"exports\":{\".\":\"./index.js\",\"./*\":\"./fallback/*\",\"./special/*\":\"./special-dist/*\"}}");
        }
        File subFile = new File(pkgDir, "special-dist/tool.js");
        subFile.getParentFile().mkdirs();
        try (FileWriter w = new FileWriter(subFile)) {
            w.write("export const tool = 1;");
        }

        PreviewRequestHandler.NodeModulesRequestHandler handler =
                new PreviewRequestHandler.NodeModulesRequestHandler();

        String code = "import tool from 'multi-prefix/special/tool.js';\nimport generic from 'multi-prefix/other.js';\n";
        String rewritten = handler.rewriteBareImports(code, projectRoot);

        // Longest prefix 'multi-prefix/special/' matches instead of 'multi-prefix/'
        assertTrue(rewritten.contains("import tool from '/node_modules/multi-prefix/special-dist/tool.js';"));
        assertTrue(rewritten.contains("import generic from '/node_modules/multi-prefix/fallback/other.js';"));
    }

    private static WebResourceRequest mockRequest(Uri uri) {
        WebResourceRequest req = Mockito.mock(WebResourceRequest.class);
        Mockito.when(req.getUrl()).thenReturn(uri);
        Mockito.when(req.getRequestHeaders()).thenReturn(new HashMap<>());
        return req;
    }

    private static void assertHasCacheBustingHeaders(WebResourceResponse response) {
        Map<String, String> headers = response.getResponseHeaders();
        assertNotNull("Expected response headers to be set", headers);
        assertEquals(
                "no-store, no-cache, must-revalidate, max-age=0",
                headers.get(LocalWebServer.HEADER_CACHE_CONTROL));
        assertEquals("no-cache", headers.get(LocalWebServer.HEADER_PRAGMA));
    }

    private static String readResponseUtf8(WebResourceResponse response) throws IOException {
        try (InputStream is = response.getData()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    public static class PreviewSafProvider extends ContentProvider {
        static File backingFile;
        static String displayName = "saf_preview.html";

        @Override
        public boolean onCreate() {
            return true;
        }

        @Nullable
        @Override
        public Cursor query(@NonNull Uri uri,
                            @Nullable String[] projection,
                            @Nullable String selection,
                            @Nullable String[] selectionArgs,
                            @Nullable String sortOrder) {
            if (backingFile == null || !backingFile.exists()) {
                return null;
            }
            MatrixCursor cursor = new MatrixCursor(new String[]{
                    OpenableColumns.DISPLAY_NAME,
                    OpenableColumns.SIZE
            });
            cursor.addRow(new Object[]{displayName, backingFile.length()});
            return cursor;
        }

        @Nullable
        @Override
        public ParcelFileDescriptor openFile(@NonNull Uri uri, @NonNull String mode) throws FileNotFoundException {
            if (backingFile == null || !backingFile.exists()) {
                throw new FileNotFoundException("No backing SAF file");
            }
            return ParcelFileDescriptor.open(backingFile, ParcelFileDescriptor.MODE_READ_ONLY);
        }

        @Nullable
        @Override
        public String getType(@NonNull Uri uri) {
            return "text/html";
        }

        @Nullable
        @Override
        public Uri insert(@NonNull Uri uri, @Nullable ContentValues values) {
            return null;
        }

        @Override
        public int delete(@NonNull Uri uri, @Nullable String selection, @Nullable String[] selectionArgs) {
            return 0;
        }

        @Override
        public int update(@NonNull Uri uri, @Nullable ContentValues values, @Nullable String selection, @Nullable String[] selectionArgs) {
            return 0;
        }
    }
}

