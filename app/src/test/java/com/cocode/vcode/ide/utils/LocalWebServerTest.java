package com.cocode.vcode.ide.utils;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.console.VCodeConsoleBridge;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class LocalWebServerTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private DefaultVirtualFileSystem vfs;
    private DocumentStore docStore;
    private File projectRoot;
    private LocalWebServer server;

    @Before
    public void setUp() throws Exception {
        vfs = DefaultVirtualFileSystem.getInstance();
        vfs.clearCache();
        vfs.setApplicationContext(RuntimeEnvironment.getApplication());
        docStore = DocumentStore.getInstance();
        docStore.clear();
        ServerSafProvider.backingFile = null;
        ServerSafProvider.displayName = "saf_index.html";
        projectRoot = tempFolder.newFolder("web_project");
    }

    @After
    public void tearDown() {
        if (server != null && server.isRunning()) {
            server.stop();
        }
        if (docStore != null) {
            docStore.clear();
        }
        if (vfs != null) {
            vfs.clearCache();
            vfs.setApplicationContext(null);
        }
        ServerSafProvider.backingFile = null;
    }

    @Test
    public void testAllResponsesContainCacheBustingHeadersIncludingErrors() throws Exception {
        File css = new File(projectRoot, "style.css");
        try (FileWriter w = new FileWriter(css)) {
            w.write("body { color: #fff; }");
        }
        // Create sibling folder to verify canonical prefix traversal check catches /../web_project2/
        File siblingDir = tempFolder.newFolder("web_project2");
        try (FileWriter w = new FileWriter(new File(siblingDir, "secret.txt"))) {
            w.write("top-secret");
        }

        server = new LocalWebServer(projectRoot);
        server.start();
        assertTrue(server.isRunning());

        // 200 OK (including query string cache-buster like PreviewActivity's CSS hot reload)
        HttpResponse okResp = httpGet(server.getUrl("style.css?t=123456789"));
        assertEquals(200, okResp.statusCode);
        assertEquals("body { color: #fff; }", okResp.body);
        assertEquals("no-store, no-cache, must-revalidate, max-age=0", okResp.cacheControl);
        assertEquals("no-cache", okResp.pragma);

        // 404 Not Found
        HttpResponse missingResp = httpGet(server.getUrl("does_not_exist.js"));
        assertEquals(404, missingResp.statusCode);
        assertEquals("no-store, no-cache, must-revalidate, max-age=0", missingResp.cacheControl);
        assertEquals("no-cache", missingResp.pragma);

        // 403 Forbidden on raw socket traversal (Java URL normalizes '..' before sending)
        String rawTraversalResp = rawHttpGet(server.getPort(), "/../web_project2/secret.txt");
        assertTrue(rawTraversalResp.startsWith("HTTP/1.1 403 Forbidden"));
        assertTrue(rawTraversalResp.contains("Cache-Control: no-store, no-cache, must-revalidate, max-age=0"));
        assertTrue(rawTraversalResp.contains("Pragma: no-cache"));
        assertFalse(rawTraversalResp.contains("top-secret"));
    }

    @Test
    public void testServesLiveDocumentStoreSnapshotsAndUnsavedNewFiles() throws Exception {
        File diskAppJs = new File(projectRoot, "app.js");
        try (FileWriter w = new FileWriter(diskAppJs)) {
            w.write("console.log('disk');");
        }
        File diskHtml = new File(projectRoot, "index.html");
        try (FileWriter w = new FileWriter(diskHtml)) {
            w.write("<html><head></head><body>Disk HTML</body></html>");
        }

        // Open unsaved edits in DocumentStore overriding disk files
        docStore.openDocument(diskAppJs.getAbsolutePath(), "javascript", 2, "console.log('unsaved-edit');");
        docStore.openDocument(diskHtml.getAbsolutePath(), "html", 2, "<html><head></head><body>Live Unsaved HTML</body></html>");

        // Open brand-new in-memory file that does not exist on disk at all
        File unsavedNew = new File(projectRoot, "scratch.mjs");
        docStore.openDocument(unsavedNew.getAbsolutePath(), "javascript", 1, "export const x = 99;");

        server = new LocalWebServer(projectRoot);
        server.start();

        HttpResponse jsResp = httpGet(server.getUrl("app.js"));
        assertEquals(200, jsResp.statusCode);
        assertEquals("console.log('unsaved-edit');", jsResp.body);

        HttpResponse htmlResp = httpGet(server.getUrl(""));
        assertEquals(200, htmlResp.statusCode);
        assertTrue(htmlResp.body.contains("Live Unsaved HTML"));
        assertFalse(htmlResp.body.contains("Disk HTML"));

        HttpResponse mjsResp = httpGet(server.getUrl("scratch.mjs"));
        assertEquals(200, mjsResp.statusCode);
        assertTrue(mjsResp.contentType.startsWith("application/javascript"));
        assertEquals("export const x = 99;", mjsResp.body);
    }

    @Test
    public void testHtmlInjectsImportMapAndConsoleBridgeInHeadAndAtTopWhenHeadMissing() throws Exception {
        // Populate node_modules with standard, scoped, main-only, and @types packages
        createPackage(projectRoot, "lodash", "{\"name\":\"lodash\",\"module\":\"lodash.es.js\",\"main\":\"lodash.js\"}", "lodash.es.js");
        createPackage(projectRoot, "legacy-pkg", "{\"name\":\"legacy-pkg\",\"main\":\"./lib/index.js\"}", "lib/index.js");
        createPackage(projectRoot, "@acme/ui", "{\"name\":\"@acme/ui\",\"exports\":{\".\":{\"import\":\"./esm/ui.mjs\",\"default\":\"./cjs/ui.js\"}}}", "esm/ui.mjs");
        // @types only has .d.ts -> must not appear in importmap
        File typesPkg = new File(projectRoot, "node_modules/@types/node");
        typesPkg.mkdirs();
        try (FileWriter w = new FileWriter(new File(typesPkg, "package.json"))) {
            w.write("{\"name\":\"@types/node\",\"types\":\"index.d.ts\"}");
        }

        File withHead = new File(projectRoot, "with_head.html");
        try (FileWriter w = new FileWriter(withHead)) {
            w.write("<!DOCTYPE html><html><HEAD lang=\"en\"><script type=\"module\">console.log('user');</script></HEAD><body></body></html>");
        }

        File withoutHead = new File(projectRoot, "no_head.html");
        try (FileWriter w = new FileWriter(withoutHead)) {
            w.write("<!-- <head> ignored comment --><header>Top</header><script>console.log('first');</script>");
        }

        server = new LocalWebServer(projectRoot);
        server.start();

        HttpResponse headResp = httpGet(server.getUrl("with_head.html"));
        assertEquals(200, headResp.statusCode);
        assertEquals(headResp.body.getBytes(StandardCharsets.UTF_8).length, headResp.contentLength);

        int headTagEnd = headResp.body.indexOf("<HEAD lang=\"en\">") + "<HEAD lang=\"en\">".length();
        int importMapStart = headResp.body.indexOf("<script type=\"importmap\">");
        int importMapEnd = headResp.body.indexOf("</script>", importMapStart) + "</script>".length();
        int bridgeStart = headResp.body.indexOf(VCodeConsoleBridge.INJECTION_SCRIPT);
        int userScriptStart = headResp.body.indexOf("console.log('user')");

        assertTrue(importMapStart >= headTagEnd);
        assertTrue(importMapEnd <= bridgeStart);
        assertTrue(bridgeStart < userScriptStart);

        String importMapBody = headResp.body.substring(
                importMapStart + "<script type=\"importmap\">".length(),
                headResp.body.indexOf("</script>", importMapStart)).trim();
        JSONObject imports = new JSONObject(importMapBody).getJSONObject("imports");
        assertEquals("/node_modules/lodash/lodash.es.js", imports.getString("lodash"));
        assertEquals("/node_modules/legacy-pkg/lib/index.js", imports.getString("legacy-pkg"));
        assertEquals("/node_modules/@acme/ui/esm/ui.mjs", imports.getString("@acme/ui"));
        assertFalse(imports.has("@types/node"));

        HttpResponse noHeadResp = httpGet(server.getUrl("no_head.html"));
        assertEquals(200, noHeadResp.statusCode);
        assertTrue(noHeadResp.body.startsWith("<script type=\"importmap\">"));
        int noHeadBridgePos = noHeadResp.body.indexOf(VCodeConsoleBridge.INJECTION_SCRIPT);
        int commentPos = noHeadResp.body.indexOf("<!-- <head> ignored comment -->");
        assertTrue(noHeadBridgePos >= 0 && noHeadBridgePos < commentPos);
    }

    @Test
    public void testSafContentUriPreviewViaQueryAndOpenDocumentStore() throws Exception {
        Robolectric.buildContentProvider(ServerSafProvider.class).create("com.cocode.vcode.test.serversaf");

        File backing = tempFolder.newFile("saf_disk.html");
        try (FileOutputStream fos = new FileOutputStream(backing)) {
            fos.write("<html><head></head><body>From SAF Provider</body></html>".getBytes(StandardCharsets.UTF_8));
        }
        ServerSafProvider.backingFile = backing;
        ServerSafProvider.displayName = "saf_disk.html";

        String safUri = "content://com.cocode.vcode.test.serversaf/document/primary%3Asaf_disk.html";

        server = new LocalWebServer(projectRoot);
        server.start();

        // Direct query-param preview reads persisted SAF provider through VFS
        HttpResponse safDiskResp = httpGet(server.getUrl("?uri=" + Uri.encode(safUri)));
        assertEquals(200, safDiskResp.statusCode);
        assertTrue(safDiskResp.body.contains("From SAF Provider"));
        assertTrue(safDiskResp.body.contains(VCodeConsoleBridge.INJECTION_SCRIPT));
        assertEquals("no-store, no-cache, must-revalidate, max-age=0", safDiskResp.cacheControl);

        // Opening unsaved SAF buffer in DocumentStore takes precedence cleanly
        docStore.openDocument(safUri, "html", 2, "<html><head></head><body>From SAF Live Snapshot</body></html>");
        HttpResponse safLiveResp = httpGet(server.getUrl("content://" + safUri.substring("content://".length())));
        assertEquals(200, safLiveResp.statusCode);
        assertTrue(safLiveResp.body.contains("From SAF Live Snapshot"));
        assertFalse(safLiveResp.body.contains("From SAF Provider"));
    }

    private static void createPackage(File projectRoot, String name, String pkgJson, String entryRelPath) throws IOException {
        File pkgDir = new File(projectRoot, "node_modules/" + name);
        pkgDir.mkdirs();
        try (FileWriter w = new FileWriter(new File(pkgDir, "package.json"))) {
            w.write(pkgJson);
        }
        File entry = new File(pkgDir, entryRelPath);
        if (entry.getParentFile() != null) {
            entry.getParentFile().mkdirs();
        }
        try (FileWriter w = new FileWriter(entry)) {
            w.write("export default {};");
        }
    }

    private static HttpResponse httpGet(String urlStr) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(3000);
        conn.setRequestMethod("GET");
        int code = conn.getResponseCode();
        InputStream stream = code < 400 ? conn.getInputStream() : conn.getErrorStream();
        String body = stream != null ? readUtf8(stream) : "";
        return new HttpResponse(
                code,
                conn.getContentType(),
                conn.getHeaderField(LocalWebServer.HEADER_CACHE_CONTROL),
                conn.getHeaderField(LocalWebServer.HEADER_PRAGMA),
                conn.getContentLength(),
                body);
    }

    private static String rawHttpGet(int port, String rawPath) throws IOException {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(3000);
            OutputStream out = socket.getOutputStream();
            out.write(("GET " + rawPath + " HTTP/1.1\r\nHost: localhost\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            return readUtf8(socket.getInputStream());
        }
    }

    private static String readUtf8(InputStream is) throws IOException {
        try (InputStream in = is) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static final class HttpResponse {
        final int statusCode;
        final String contentType;
        final String cacheControl;
        final String pragma;
        final int contentLength;
        final String body;

        HttpResponse(int statusCode,
                     String contentType,
                     String cacheControl,
                     String pragma,
                     int contentLength,
                     String body) {
            this.statusCode = statusCode;
            this.contentType = contentType;
            this.cacheControl = cacheControl;
            this.pragma = pragma;
            this.contentLength = contentLength;
            this.body = body;
        }
    }

    public static class ServerSafProvider extends ContentProvider {
        static File backingFile;
        static String displayName = "saf_index.html";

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
                throw new FileNotFoundException("Missing SAF backing file");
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

